"""In-process Python runner for local hermetic unit testing of ReachGraph / GraphSpec v2 workflows."""
from __future__ import annotations

import asyncio
import copy
import inspect
import json
import math
import re
import uuid
from collections import deque
from dataclasses import dataclass, field
from typing import Any, Callable

from .workflow import ReachGraph, _invalid_node_field, _validate_variable_assign, _variable_target

_MAX_STEPS = 256
_WHILE_HARD_MAX_ITERATIONS = 50
_PLACEHOLDER_RE = re.compile(r"\{\{\s*([^}]+?)\s*}}")
_ARITHMETIC_RE = re.compile(r"^\s*([A-Za-z0-9_.\[\]-]+)\s*([+\-*/])\s*([A-Za-z0-9_.\[\]-]+)\s*$")
_INDEX_RE = re.compile(r"\[(\d+)]")

PLATFORM_ONLY_TYPES = frozenset(
    {
        "HUMAN_APPROVAL",
        "INTERACTION",
        "HTTP_REQUEST",
        "KNOWLEDGE_WRITE",
        "PAGE_ACTION",
        "MCP_CALL",
        "SUB_WORKFLOW",
    }
)

_NEGATIVE_ROUTES = frozenset({"reject", "rejected", "deny", "timeout", "cancel"})
_PATH_LOCAL_KEYS = frozenset(
    {"lastOutput", "previousOutput", "route", "lastRoute", "input", "userInput", "message"}
)


@dataclass(frozen=True)
class LocalToolCall:
    id: str
    name: str
    arguments: dict[str, Any] = field(default_factory=dict)


@dataclass(frozen=True)
class LocalLlmTurn:
    content: str = ""
    tool_calls: list[LocalToolCall] = field(default_factory=list)

    @classmethod
    def text(cls, content: str) -> LocalLlmTurn:
        return cls(content=content, tool_calls=[])

    @classmethod
    def call_tools(cls, tool_calls: list[LocalToolCall]) -> LocalLlmTurn:
        return cls(content="", tool_calls=list(tool_calls))


@dataclass(frozen=True)
class StepCheckpoint:
    checkpoint_id: str
    step_index: int
    node_id: str
    node_type: str
    phase: str
    next_node_id: str | None
    context: dict[str, Any]


@dataclass(frozen=True)
class SuspendedCheckpoint:
    spec: dict[str, Any]
    waiting_node_id: str
    interaction_id: str
    context: dict[str, Any]
    visited_node_ids: list[str]
    progress_events: list[dict[str, Any]]
    breakpoint_phase: str | None = None
    next_node_id: str | None = None
    step_checkpoints: list[StepCheckpoint] = field(default_factory=list)


@dataclass
class LocalGraphRunResult:
    run_id: str
    success: bool
    code: str
    answer: str | None = None
    waiting: bool = False
    waiting_node_id: str | None = None
    interaction_id: str | None = None
    ui_request: dict[str, Any] | None = None
    node_outputs: dict[str, Any] = field(default_factory=dict)
    visited_node_ids: list[str] = field(default_factory=list)
    progress_events: list[dict[str, Any]] = field(default_factory=list)
    error_message: str | None = None
    checkpoint: SuspendedCheckpoint | None = None
    step_checkpoints: list[StepCheckpoint] = field(default_factory=list)


@dataclass
class _SubpathResult:
    success: bool
    code: str
    answer: str | None = None
    output: Any = None
    waiting: bool = False
    waiting_node_id: str | None = None
    interaction_id: str | None = None
    ui_request: dict[str, Any] | None = None
    error_message: str | None = None
    breakpoint_phase: str | None = None
    next_node_id: str | None = None


async def _maybe_await(val: Any) -> Any:
    if inspect.isawaitable(val):
        return await val
    return val


class LocalGraphRunner:
    """Hermetic in-process GraphSpec v2 unit-test runner for Python."""

    def __init__(
        self,
        *,
        read_only_tools: dict[str, Callable[[dict[str, Any]], Any]] | None = None,
        llm_bridge: Callable[[str | None, str, str, dict[str, Any]], Any] | None = None,
        tool_aware_llm_bridge: Callable[[str | None, list[dict[str, Any]], list[str], dict[str, Any]], Any] | None = None,
        knowledge_bridge: Callable[[str, str, int, float | None], Any] | None = None,
        mock_http: Callable[[str, str, dict[str, str], dict[str, str], Any], Any] | None = None,
        mock_mcp: Callable[[str, str, dict[str, Any]], Any] | None = None,
        sub_workflows: dict[str, ReachGraph | dict[str, Any]] | None = None,
        mock_sub_workflow: Callable[[str, int | None, dict[str, Any]], Any] | None = None,
        code_runner: Callable[[str, str, dict[str, Any]], Any] | None = None,
        allow_python_code: bool = False,
        enable_interactive_testing: bool = False,
    ) -> None:
        self.read_only_tools = dict(read_only_tools or {})
        self.llm_bridge = llm_bridge
        self.tool_aware_llm_bridge = tool_aware_llm_bridge
        self.knowledge_bridge = knowledge_bridge
        self.mock_http = mock_http
        self.mock_mcp = mock_mcp
        self.sub_workflows: dict[str, dict[str, Any]] = {}
        for wf_id, wf_obj in (sub_workflows or {}).items():
            self.sub_workflows[wf_id] = wf_obj.to_dict() if isinstance(wf_obj, ReachGraph) else copy.deepcopy(wf_obj)
        self.mock_sub_workflow = mock_sub_workflow
        self.code_runner = code_runner
        self.allow_python_code = allow_python_code
        self.enable_interactive_testing = enable_interactive_testing

    def run_sync(
        self,
        graph: ReachGraph | dict[str, Any],
        params: dict[str, Any] | None = None,
        *,
        interrupt_before: list[str] | set[str] | None = None,
        interrupt_after: list[str] | set[str] | None = None,
    ) -> LocalGraphRunResult:
        return asyncio.run(self.run(graph, params, interrupt_before=interrupt_before, interrupt_after=interrupt_after))

    def resume_sync(
        self,
        waiting_result: LocalGraphRunResult,
        action: str = "submit",
        values: dict[str, Any] | None = None,
        *,
        interrupt_before: list[str] | set[str] | None = None,
        interrupt_after: list[str] | set[str] | None = None,
    ) -> LocalGraphRunResult:
        return asyncio.run(
            self.resume(waiting_result, action, values, interrupt_before=interrupt_before, interrupt_after=interrupt_after)
        )

    def fork_and_replay_sync(
        self,
        graph: ReachGraph | dict[str, Any],
        checkpoint: StepCheckpoint,
        patch_vars: dict[str, Any] | None = None,
        *,
        override_start_node_id: str | None = None,
        interrupt_before: list[str] | set[str] | None = None,
        interrupt_after: list[str] | set[str] | None = None,
    ) -> LocalGraphRunResult:
        return asyncio.run(
            self.fork_and_replay(
                graph,
                checkpoint,
                patch_vars,
                override_start_node_id=override_start_node_id,
                interrupt_before=interrupt_before,
                interrupt_after=interrupt_after,
            )
        )

    async def run(
        self,
        graph: ReachGraph | dict[str, Any],
        params: dict[str, Any] | None = None,
        *,
        interrupt_before: list[str] | set[str] | None = None,
        interrupt_after: list[str] | set[str] | None = None,
    ) -> LocalGraphRunResult:
        run_id = str(uuid.uuid4())
        spec = graph.to_dict() if isinstance(graph, ReachGraph) else copy.deepcopy(graph)
        nodes = spec.get("nodes") if isinstance(spec, dict) else None
        entry_id = str(spec.get("entryNodeId") or "").strip() if isinstance(spec, dict) else ""
        if not isinstance(nodes, list) or not nodes or not entry_id:
            return LocalGraphRunResult(
                run_id=run_id,
                success=False,
                code="LOCAL_GRAPH_INVALID",
                error_message="GraphSpec requires nodes and entryNodeId",
            )
        if invalid := _validate_node_configs(run_id, spec):
            return invalid
        by_id = {str(n["id"]).strip(): n for n in nodes if isinstance(n, dict) and str(n.get("id") or "").strip()}
        exits = {str(e).strip() for e in (spec.get("exitNodeIds") or []) if str(e or "").strip()}

        param_map = copy.deepcopy(params) if isinstance(params, dict) else {}
        context: dict[str, Any] = {
            "params": param_map,
            "var": {},
            "conversation": {},
            "nodeOutput": {},
        }
        for cv in spec.get("conversationVariables") or []:
            if isinstance(cv, dict) and cv.get("name") and "defaultValue" in cv:
                context["conversation"][str(cv["name"])] = copy.deepcopy(cv["defaultValue"])
        if isinstance(param_map.get("conversation"), dict):
            context["conversation"].update(copy.deepcopy(param_map["conversation"]))
        if isinstance(spec.get("env"), dict):
            context["env"] = copy.deepcopy(spec["env"])
        if "input" in param_map:
            context["input"] = param_map["input"]
        elif "message" in param_map:
            context["input"] = param_map["message"]

        visited: list[str] = []
        progress_events: list[dict[str, Any]] = []
        step_checkpoints: list[StepCheckpoint] = []
        res = await self._execute_subpath(
            spec=spec,
            by_id=by_id,
            global_exits=exits,
            allowed_node_ids=None,
            start_node_id=entry_id,
            stop_after_node_ids=exits,
            stop_before_node_id=None,
            context=context,
            visited=visited,
            progress_events=progress_events,
            step_checkpoints=step_checkpoints,
            interrupt_before=set(interrupt_before or ()),
            interrupt_after=set(interrupt_after or ()),
        )
        return self._finalize_result(run_id, spec, res, context, visited, progress_events, step_checkpoints)

    async def resume(
        self,
        waiting_result: LocalGraphRunResult,
        action: str = "submit",
        values: dict[str, Any] | None = None,
        *,
        interrupt_before: list[str] | set[str] | None = None,
        interrupt_after: list[str] | set[str] | None = None,
    ) -> LocalGraphRunResult:
        if not waiting_result.waiting or waiting_result.checkpoint is None:
            raise ValueError("LocalGraphRunResult is not in waiting state")
        cp = waiting_result.checkpoint
        spec = copy.deepcopy(cp.spec)
        if invalid := _validate_node_configs(waiting_result.run_id, spec):
            return invalid
        by_id = {str(n["id"]).strip(): n for n in spec.get("nodes", []) if isinstance(n, dict) and n.get("id")}
        exits = {str(e).strip() for e in (spec.get("exitNodeIds") or []) if str(e or "").strip()}
        context = copy.deepcopy(cp.context)
        if isinstance(values, dict) and values and cp.breakpoint_phase:
            for k, v in values.items():
                if str(k).strip():
                    _write_target_var(context, str(k).strip(), v)
        if cp.breakpoint_phase == "BEFORE":
            context["__localSkipBreakpointBefore"] = cp.waiting_node_id
            start_node: str | None = cp.waiting_node_id
        elif cp.breakpoint_phase == "AFTER":
            start_node = cp.next_node_id
        else:
            context["__localResume"] = {
                "nodeId": cp.waiting_node_id,
                "interactionId": cp.interaction_id,
                "action": (action or "submit").strip(),
                "values": copy.deepcopy(values) if isinstance(values, dict) else {},
            }
            start_node = cp.waiting_node_id
        visited = list(cp.visited_node_ids)
        progress_events = list(cp.progress_events)
        step_checkpoints = list(cp.step_checkpoints)
        if start_node:
            res = await self._execute_subpath(
                spec=spec,
                by_id=by_id,
                global_exits=exits,
                allowed_node_ids=None,
                start_node_id=start_node,
                stop_after_node_ids=exits,
                stop_before_node_id=None,
                context=context,
                visited=visited,
                progress_events=progress_events,
                step_checkpoints=step_checkpoints,
                interrupt_before=set(interrupt_before or ()),
                interrupt_after=set(interrupt_after or ()),
            )
        else:
            res = _SubpathResult(
                success=True,
                code="LOCAL_GRAPH_EXECUTED",
                answer=_first_text(context.get("lastOutput"), ""),
                output=context.get("lastOutput"),
            )
        return self._finalize_result(waiting_result.run_id, spec, res, context, visited, progress_events, step_checkpoints)

    async def fork_and_replay(
        self,
        graph: ReachGraph | dict[str, Any],
        checkpoint: StepCheckpoint,
        patch_vars: dict[str, Any] | None = None,
        *,
        override_start_node_id: str | None = None,
        interrupt_before: list[str] | set[str] | None = None,
        interrupt_after: list[str] | set[str] | None = None,
    ) -> LocalGraphRunResult:
        run_id = str(uuid.uuid4())
        spec = graph.to_dict() if isinstance(graph, ReachGraph) else copy.deepcopy(graph)
        if invalid := _validate_node_configs(run_id, spec):
            return invalid
        by_id = {str(n["id"]).strip(): n for n in spec.get("nodes", []) if isinstance(n, dict) and n.get("id")}
        exits = {str(e).strip() for e in (spec.get("exitNodeIds") or []) if str(e or "").strip()}
        context = copy.deepcopy(checkpoint.context)
        if isinstance(patch_vars, dict):
            for k, v in patch_vars.items():
                if str(k).strip():
                    _write_target_var(context, str(k).strip(), v)
        start_node = (
            override_start_node_id.strip()
            if override_start_node_id and override_start_node_id.strip()
            else (checkpoint.node_id if checkpoint.phase == "BEFORE" else checkpoint.next_node_id)
        )
        if checkpoint.phase == "BEFORE" and start_node == checkpoint.node_id:
            context["__localSkipBreakpointBefore"] = start_node
        visited: list[str] = []
        progress_events: list[dict[str, Any]] = []
        step_checkpoints: list[StepCheckpoint] = []
        if start_node:
            res = await self._execute_subpath(
                spec=spec,
                by_id=by_id,
                global_exits=exits,
                allowed_node_ids=None,
                start_node_id=start_node,
                stop_after_node_ids=exits,
                stop_before_node_id=None,
                context=context,
                visited=visited,
                progress_events=progress_events,
                step_checkpoints=step_checkpoints,
                interrupt_before=set(interrupt_before or ()),
                interrupt_after=set(interrupt_after or ()),
            )
        else:
            res = _SubpathResult(
                success=True,
                code="LOCAL_GRAPH_EXECUTED",
                answer=_first_text(context.get("lastOutput"), ""),
                output=context.get("lastOutput"),
            )
        return self._finalize_result(run_id, spec, res, context, visited, progress_events, step_checkpoints)

    def _finalize_result(
        self,
        run_id: str,
        spec: dict[str, Any],
        res: _SubpathResult,
        context: dict[str, Any],
        visited: list[str],
        progress_events: list[dict[str, Any]],
        step_checkpoints: list[StepCheckpoint],
    ) -> LocalGraphRunResult:
        outputs = copy.deepcopy(context.get("nodeOutput") or {})
        if res.waiting:
            cp = SuspendedCheckpoint(
                spec=copy.deepcopy(spec),
                waiting_node_id=res.waiting_node_id or "",
                interaction_id=res.interaction_id or "",
                context=copy.deepcopy(context),
                visited_node_ids=list(visited),
                progress_events=list(progress_events),
                breakpoint_phase=res.breakpoint_phase,
                next_node_id=res.next_node_id,
                step_checkpoints=list(step_checkpoints),
            )
            return LocalGraphRunResult(
                run_id=run_id,
                success=False,
                waiting=True,
                code=res.code or "LOCAL_GRAPH_WAITING_INTERACTION",
                waiting_node_id=res.waiting_node_id,
                interaction_id=res.interaction_id,
                ui_request=res.ui_request,
                node_outputs=outputs,
                visited_node_ids=list(visited),
                progress_events=list(progress_events),
                checkpoint=cp,
                step_checkpoints=list(step_checkpoints),
            )
        if not res.success:
            return LocalGraphRunResult(
                run_id=run_id,
                success=False,
                code=res.code,
                node_outputs=outputs,
                visited_node_ids=list(visited),
                progress_events=list(progress_events),
                error_message=res.error_message,
                step_checkpoints=list(step_checkpoints),
            )
        return LocalGraphRunResult(
            run_id=run_id,
            success=True,
            code="LOCAL_GRAPH_EXECUTED",
            answer=res.answer,
            node_outputs=outputs,
            visited_node_ids=list(visited),
            progress_events=list(progress_events),
            step_checkpoints=list(step_checkpoints),
        )

    def _is_mock_enabled(self, node_type: str) -> bool:
        if node_type == "HTTP_REQUEST":
            return self.mock_http is not None
        if node_type == "MCP_CALL":
            return self.mock_mcp is not None
        if node_type == "SUB_WORKFLOW":
            return self.mock_sub_workflow is not None or bool(self.sub_workflows)
        if node_type in ("INTERACTION", "HUMAN_APPROVAL"):
            return self.enable_interactive_testing
        return False

    async def _execute_subpath(
        self,
        *,
        spec: dict[str, Any],
        by_id: dict[str, dict[str, Any]],
        global_exits: set[str],
        allowed_node_ids: set[str] | None,
        start_node_id: str,
        stop_after_node_ids: set[str] | None,
        stop_before_node_id: str | None,
        context: dict[str, Any],
        visited: list[str],
        progress_events: list[dict[str, Any]],
        step_checkpoints: list[StepCheckpoint] | None = None,
        interrupt_before: set[str] | None = None,
        interrupt_after: set[str] | None = None,
    ) -> _SubpathResult:
        current_id: str | None = start_node_id
        last_answer = ""
        last_output: Any = None
        bp_before = interrupt_before or set()
        bp_after = interrupt_after or set()

        for _ in range(_MAX_STEPS):
            if not current_id:
                return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer=last_answer, output=last_output)
            if stop_before_node_id and current_id == stop_before_node_id:
                return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer=last_answer, output=last_output)
            if allowed_node_ids is not None and current_id not in allowed_node_ids:
                return _SubpathResult(
                    success=False,
                    code="LOCAL_GRAPH_NODE_FAILED",
                    error_message=f"Subgraph execution escaped allowed boundary at node: {current_id}",
                )
            node = by_id.get(current_id)
            if node is None:
                return _SubpathResult(
                    success=False, code="LOCAL_GRAPH_NODE_MISSING", error_message=f"Node not found: {current_id}"
                )
            node_id = str(node["id"]).strip()
            node_type = str(node.get("type") or "").strip().upper()
            cfg = node.get("config") if isinstance(node.get("config"), dict) else {}
            # Market HTTP is resolved by the platform. Never send it to the generic HTTP mock.
            if (node_type == "HTTP_REQUEST" and "httpConfig" in cfg) or (
                node_type in PLATFORM_ONLY_TYPES and not self._is_mock_enabled(node_type)
            ):
                return _SubpathResult(
                    success=False,
                    code="LOCAL_GRAPH_PLATFORM_GOVERNANCE_REQUIRED",
                    error_message=f"Node '{node_id}' ({node_type}) requires platform execution governance",
                )
            skip_before = context.pop("__localSkipBreakpointBefore", None)
            if step_checkpoints is not None and node_id in bp_before and skip_before != node_id:
                step_checkpoints.append(
                    StepCheckpoint(
                        checkpoint_id=f"cp_{len(step_checkpoints) + 1}",
                        step_index=len(step_checkpoints) + 1,
                        node_id=node_id,
                        node_type=node_type,
                        phase="BEFORE",
                        next_node_id=node_id,
                        context=copy.deepcopy(context),
                    )
                )
                return _SubpathResult(
                    success=False,
                    waiting=True,
                    code="LOCAL_GRAPH_INTERRUPTED_BEFORE",
                    waiting_node_id=node_id,
                    interaction_id=f"bp_before_{node_id}",
                    ui_request={"type": "BREAKPOINT", "phase": "BEFORE", "nodeId": node_id},
                    breakpoint_phase="BEFORE",
                    next_node_id=node_id,
                )
            visited.append(node_id)
            route: str | None = None
            forced_next: str | None = None
            stop_after_answer = False

            try:
                if node_type == "USER_INPUT":
                    output = self._exec_user_input(cfg, context)
                elif node_type == "VARIABLE_ASSIGN":
                    output = self._exec_variable_assign(cfg, context)
                elif node_type == "VARIABLE_AGGREGATOR":
                    output = self._exec_variable_aggregator(cfg, context)
                elif node_type == "IF_ELSE":
                    route = self._exec_if_else(cfg, context)
                    output = {"route": route}
                elif node_type == "TEMPLATE":
                    tpl = _text(cfg.get("template"))
                    output = _render(tpl, context)
                elif node_type == "ANSWER":
                    tpl = _first_text(cfg.get("template"), cfg.get("answer"), cfg.get("content"))
                    output = _render(tpl, context) if tpl else _first_text(context.get("input"), "")
                    last_answer = str(output)
                    stop_after_answer = not bool(cfg.get("continueAfterAnswer"))
                elif node_type == "LIST_OPERATOR":
                    output = self._exec_list_operator(cfg, context)
                elif node_type == "CODE":
                    code_res = await self._exec_code(node_id, cfg, context, progress_events)
                    if isinstance(code_res, _SubpathResult):
                        return code_res
                    output = code_res
                elif node_type == "HTTP_REQUEST":
                    output = await self._exec_mock_http(cfg, context)
                elif node_type == "MCP_CALL":
                    output = await self._exec_mock_mcp(node, cfg, context)
                elif node_type == "SUB_WORKFLOW":
                    output = await self._exec_mock_sub_workflow(cfg, context)
                elif node_type == "INTERACTION":
                    ix_res = self._exec_interaction(node, cfg, context)
                    if ix_res.waiting or not ix_res.success:
                        return ix_res
                    output = ix_res.output
                    if isinstance(output, dict) and output.get("route"):
                        route = str(output["route"])
                elif node_type == "HUMAN_APPROVAL":
                    ap_res = self._exec_human_approval(node, cfg, context)
                    if ap_res.waiting or not ap_res.success:
                        return ap_res
                    output = ap_res.output
                    if isinstance(output, dict) and output.get("route"):
                        route = str(output["route"])
                elif node_type == "DOCUMENT_EXTRACT":
                    src_expr = cfg["sourceExpression"]
                    raw_doc = _resolve_input_value(src_expr, context)
                    if _is_platform_file_ref(raw_doc):
                        return _SubpathResult(
                            success=False,
                            code="LOCAL_GRAPH_PLATFORM_GOVERNANCE_REQUIRED",
                            error_message=f"DOCUMENT_EXTRACT node '{node_id}' references a platform-managed file",
                        )
                    output = self._exec_document_extract(cfg, raw_doc)
                elif node_type == "PARAMETER_EXTRACT":
                    mode = cfg["extractMode"]
                    if mode == "llm":
                        if self.llm_bridge is None:
                            return _SubpathResult(
                                success=False,
                                code="LOCAL_GRAPH_LLM_BRIDGE_REQUIRED",
                                error_message=f"PARAMETER_EXTRACT node '{node_id}' requires llm_bridge",
                            )
                        sys_p = _render(str(cfg.get("systemPrompt") or ""), context)
                        usr_p = _render(
                            _first_text(
                                cfg.get("userPrompt"),
                                "{{" + _first_text(cfg.get("inputExpression"), "input") + "}}",
                            ),
                            context,
                        )
                        raw_json = await _maybe_await(
                            self.llm_bridge(cfg.get("modelInstanceId"), sys_p, usr_p, copy.deepcopy(context))
                        )
                        output = _parse_json_or_raw(str(raw_json or ""))
                    else:
                        output = self._exec_parameter_extract(cfg, context)
                elif node_type == "INTENT_CLASSIFIER":
                    strategy = _first_text(cfg.get("strategy"), "KEYWORD").upper()
                    if strategy == "LLM" and self.llm_bridge is None:
                        return _SubpathResult(
                            success=False,
                            code="LOCAL_GRAPH_LLM_BRIDGE_REQUIRED",
                            error_message=f"INTENT_CLASSIFIER node '{node_id}' requires llm_bridge",
                        )
                    route, output = await self._exec_intent_classifier(cfg, strategy, context)
                elif node_type == "LOOP":
                    loop_res = await self._exec_loop(
                        spec, by_id, global_exits, node, cfg, context, visited, progress_events
                    )
                    if not loop_res.success:
                        return loop_res
                    output = loop_res.output
                elif node_type == "PARALLEL":
                    par_res, join_id = await self._exec_parallel(
                        spec, by_id, global_exits, node, cfg, context, visited, progress_events
                    )
                    if not par_res.success:
                        return par_res
                    output = par_res.output
                    forced_next = join_id
                elif node_type == "TOOL":
                    output = await self._exec_tool(node, cfg, context)
                elif node_type == "LLM":
                    if self.llm_bridge is None and self.tool_aware_llm_bridge is None:
                        return _SubpathResult(
                            success=False,
                            code="LOCAL_GRAPH_LLM_BRIDGE_REQUIRED",
                            error_message=f"LLM node '{node_id}' requires llm_bridge or tool_aware_llm_bridge",
                        )
                    output = await self._exec_llm(node, cfg, context, progress_events)
                elif node_type == "KNOWLEDGE_RETRIEVAL":
                    policy = cfg.get("evidencePolicy")
                    if policy not in ("REQUIRED", "OPTIONAL"):
                        return _SubpathResult(success=False, code="LOCAL_GRAPH_INVALID", error_message=f"Invalid evidencePolicy for {node_id}")
                    if policy == "REQUIRED":
                        for branch in ("evidence", "no_evidence"):
                            if _resolve_next_edge(spec.get("edges") or [], node_id, branch, require_match=True) is None:
                                return _SubpathResult(success=False, code="LOCAL_GRAPH_INVALID", error_message=f"Missing route:{branch} for {node_id}")
                    if self.knowledge_bridge is None:
                        return _SubpathResult(
                            success=False,
                            code="LOCAL_GRAPH_KNOWLEDGE_BRIDGE_REQUIRED",
                            error_message=f"KNOWLEDGE_RETRIEVAL node '{node_id}' requires knowledge_bridge",
                        )
                    codes = _resolve_kb_codes(cfg)
                    query = _resolve_input_string(_first_text(cfg.get("query"), "{{ input }}"), context)
                    top_k = int(cfg.get("topK") or 5)
                    parts = [await _maybe_await(self.knowledge_bridge(c, query, top_k, cfg.get("similarityThreshold"))) for c in codes]
                    if len(parts) == 1:
                        output = parts[0]
                    elif all(isinstance(p, list) for p in parts):
                        output = [item for sub in parts for item in sub]
                    else:
                        output = parts
                    if policy == "REQUIRED":
                        route = "no_evidence" if all(_is_empty_value(part) for part in parts) else "evidence"
                else:
                    return _SubpathResult(
                        success=False,
                        code="LOCAL_GRAPH_NODE_UNSUPPORTED",
                        error_message=f"Node type '{node_type}' is not supported in LocalGraphRunner",
                    )
            except Exception as exc:
                return _SubpathResult(success=False, code="LOCAL_GRAPH_NODE_FAILED", error_message=str(exc))

            context.setdefault("nodeOutput", {})[node_id] = output
            last_output = output
            alias = _text(cfg.get("outputAlias"))
            if alias and not (node_type == "USER_INPUT" and alias == "params"):
                context.setdefault("var", {})[alias] = output
            if node_type not in ("IF_ELSE", "INTENT_CLASSIFIER"):
                context["lastOutput"] = output
                if output is not None and node_type != "ANSWER":
                    last_answer = str(output)
            if stop_after_answer or (stop_after_node_ids is not None and node_id in stop_after_node_ids):
                if step_checkpoints is not None:
                    step_checkpoints.append(
                        StepCheckpoint(
                            checkpoint_id=f"cp_{len(step_checkpoints) + 1}",
                            step_index=len(step_checkpoints) + 1,
                            node_id=node_id,
                            node_type=node_type,
                            phase="AFTER",
                            next_node_id=None,
                            context=copy.deepcopy(context),
                        )
                    )
                return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer=last_answer, output=last_output)
            if forced_next is not None:
                next_id: str | None = forced_next
            else:
                matched_edge = _resolve_next_edge(spec.get("edges") or [], node_id, route)
                if matched_edge is not None and matched_edge.get("allowLoop") is True:
                    max_trav = max(1, min(32, int(matched_edge.get("maxTraversals") or 5)))
                    counts = context.setdefault("__edgeTraversalCounts", {})
                    edge_key = f"{matched_edge.get('from')}->{matched_edge.get('to')}"
                    used = int(counts.get(edge_key, 0)) + 1
                    if used > max_trav:
                        return _SubpathResult(
                            success=False,
                            code="GRAPH_LOOP_LIMIT_EXCEEDED",
                            error_message=f"Controlled cyclic edge {edge_key} exceeded maxTraversals ({max_trav})",
                        )
                    counts[edge_key] = used
                next_id = str(matched_edge["to"]).strip() if matched_edge else None
            if step_checkpoints is not None:
                step_checkpoints.append(
                    StepCheckpoint(
                        checkpoint_id=f"cp_{len(step_checkpoints) + 1}",
                        step_index=len(step_checkpoints) + 1,
                        node_id=node_id,
                        node_type=node_type,
                        phase="AFTER",
                        next_node_id=next_id,
                        context=copy.deepcopy(context),
                    )
                )
                if node_id in bp_after and next_id:
                    return _SubpathResult(
                        success=False,
                        waiting=True,
                        code="LOCAL_GRAPH_INTERRUPTED_AFTER",
                        waiting_node_id=node_id,
                        interaction_id=f"bp_after_{node_id}",
                        ui_request={"type": "BREAKPOINT", "phase": "AFTER", "nodeId": node_id},
                        breakpoint_phase="AFTER",
                        next_node_id=next_id,
                    )
            current_id = next_id

        if stop_before_node_id and current_id == stop_before_node_id:
            return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer=last_answer, output=last_output)
        return _SubpathResult(
            success=False,
            code="LOCAL_GRAPH_STEP_LIMIT_EXCEEDED",
            error_message=f"Exceeded local step limit: {_MAX_STEPS}",
        )

    def _exec_user_input(self, cfg: dict[str, Any], context: dict[str, Any]) -> str:
        params = context.setdefault("params", {})
        raw_input = _first_text(context.get("input"), params.get("input"), params.get("message"), "")
        if raw_input and "input" not in context:
            context["input"] = raw_input
        for field_def in cfg.get("fields") or []:
            if not isinstance(field_def, dict):
                continue
            name = _first_text(field_def.get("name"), field_def.get("key"))
            if not name:
                continue
            source = _text(field_def.get("source"))
            default_val = field_def.get("defaultValue", field_def.get("default"))
            if name in params and (not source or source in ("input.message", f"input.{name}")):
                continue
            resolved = None
            if source and source not in ("input", "input.message", f"input.{name}"):
                resolved = _resolve_input_value(source, context)
            elif isinstance(context.get("input"), dict) and name in context["input"]:
                resolved = context["input"][name]
            if resolved is None and default_val is not None and default_val != "":
                resolved = default_val
            if resolved is not None:
                params[name] = resolved
            elif field_def.get("required") and name not in params:
                params[name] = raw_input if (not source or source in ("input", "input.message")) else ""
        return raw_input

    def _exec_variable_assign(self, cfg: dict[str, Any], context: dict[str, Any]) -> dict[str, Any]:
        # Plain writes read the original snapshot. Publish only when every expression succeeds.
        working = {**context, "var": dict(context.get("var") or {}), "conversation": dict(context.get("conversation") or {})}
        if cfg.get("operations"):
            for op in cfg["operations"]:
                target = _variable_target(op["target"])
                operator = _first_text(op.get("operator"), "set").lower()
                current = _resolve_path(target, working)
                value = None if operator == "clear" else _resolve_assigned_value(op.get("value"), working)
                _write_assignment(working, target, _apply_assignment(operator, current, value))
        else:
            for target, expr in cfg["assignments"].items():
                _write_assignment(working, _variable_target(target), _resolve_assigned_value(expr, context))
        context["var"] = working["var"]
        context["conversation"] = working["conversation"]
        return copy.deepcopy(working["var"])

    def _exec_variable_aggregator(self, cfg: dict[str, Any], context: dict[str, Any]) -> Any:
        mode = _first_text(cfg.get("aggregateMode"), "object").lower()
        items = cfg.get("items") if isinstance(cfg.get("items"), list) else []
        resolved_map: dict[str, Any] = {}
        resolved_list: list[Any] = []
        for idx, item in enumerate(items):
            if isinstance(item, dict):
                name = _first_text(item.get("name"), f"item_{idx}")
                src = _first_text(item.get("source"), item.get("expression"))
                val = _resolve_assigned_value(src, context) if src else None
                resolved_map[name] = val
                resolved_list.append(val)
            elif isinstance(item, str):
                val = _resolve_assigned_value(item, context)
                resolved_map[f"item_{idx}"] = val
                resolved_list.append(val)
        if mode in ("array", "list"):
            return [v for v in resolved_list if v is not None]
        if mode in ("first", "first_non_null", "first_non_empty"):
            for v in resolved_list:
                if not _is_empty_value(v):
                    return v
            return None
        if mode in ("text", "template"):
            tpl = _text(cfg.get("template"))
            if tpl:
                merged_ctx = dict(context)
                merged_ctx.update(resolved_map)
                return _render(tpl, merged_ctx)
            return "\n".join(str(v) for v in resolved_list if v is not None)
        return resolved_map

    def _exec_if_else(self, cfg: dict[str, Any], context: dict[str, Any]) -> str:
        default_route = _first_text(cfg.get("defaultRoute"), "else")
        groups = cfg.get("conditionGroups", [])
        if isinstance(groups, list):
            for grp in groups:
                if not isinstance(grp, dict):
                    continue
                gid = _first_text(grp.get("id"), "true")
                logic = _first_text(grp.get("logic"), "AND").upper()
                conds = grp.get("conditions")
                if isinstance(conds, list) and conds and _eval_conditions(conds, logic, context, False):
                    return gid

        return default_route

    def _exec_list_operator(self, cfg: dict[str, Any], context: dict[str, Any]) -> dict[str, Any]:
        src = _first_text(cfg.get("source"), "lastOutput")
        raw_list = _resolve_input_value(src, context)
        items = list(raw_list) if isinstance(raw_list, list) else ([] if raw_list is None else [raw_list])
        for op in cfg.get("operations") or []:
            if not isinstance(op, dict):
                continue
            op_type = _first_text(op.get("type"), op.get("operator")).lower()
            if op_type == "filter":
                logic = _first_text(op.get("logic"), "AND").upper()
                conds = op.get("conditions") if isinstance(op.get("conditions"), list) else [op]
                filtered = []
                for elem in items:
                    item_ctx = dict(context)
                    item_ctx["item"] = elem
                    if _eval_conditions(conds, logic, item_ctx, True):
                        filtered.append(elem)
                items = filtered
            elif op_type == "sort":
                fld = _text(op.get("field"))
                reverse = _first_text(op.get("order"), "asc").lower() == "desc"
                items = sorted(
                    items,
                    key=lambda x: _sort_key(_extract_item_field(x, fld) if fld else x),
                    reverse=reverse,
                )
            elif op_type == "unique":
                fld = _text(op.get("field"))
                seen: set[Any] = set()
                uniq = []
                for elem in items:
                    key_val = _extract_item_field(elem, fld) if fld else elem
                    norm = json.dumps(key_val, sort_keys=True, ensure_ascii=False) if isinstance(key_val, (dict, list)) else key_val
                    if norm not in seen:
                        seen.add(norm)
                        uniq.append(elem)
                items = uniq
            elif op_type == "offset":
                cnt = max(0, int(op.get("count") or 0))
                items = items[cnt:]
            elif op_type == "limit":
                cnt = max(0, int(op.get("count") or 0))
                items = items[:cnt]
            elif op_type == "pluck":
                fld = _text(op.get("field"))
                if fld:
                    items = [_extract_item_field(elem, fld) for elem in items]
        return {
            "items": items,
            "count": len(items),
            "first": items[0] if items else None,
            "last": items[-1] if items else None,
        }

    async def _exec_code(
        self,
        node_id: str,
        cfg: dict[str, Any],
        context: dict[str, Any],
        progress_events: list[dict[str, Any]],
    ) -> Any:
        raw_lang = _text(cfg.get("language"))
        lang = raw_lang.lower() if raw_lang else "expression"
        if lang == "expression":
            out: dict[str, Any] = {}
            outputs_cfg = cfg.get("outputs") if isinstance(cfg.get("outputs"), dict) else {}
            for key, expr in outputs_cfg.items():
                out[str(key)] = _eval_expression(str(expr), context)
            return out

        code_inputs: dict[str, Any] = {}
        if isinstance(cfg.get("inputs"), dict):
            for k, v in cfg["inputs"].items():
                code_inputs[str(k)] = _resolve_assigned_value(v, context)

        code_src = str(cfg.get("code") or "")
        if self.code_runner is not None:
            raw_out = await _maybe_await(self.code_runner(lang, code_src, code_inputs))
        elif lang == "python" and self.allow_python_code:
            namespace: dict[str, Any] = {}
            exec(code_src, namespace)  # Controlled local pytest opt-in only
            main_fn = namespace.get("main")
            if not callable(main_fn):
                raise ValueError(f"Python CODE node '{node_id}' must define def main(inputs):")
            sig = inspect.signature(main_fn)
            raw_out = await _maybe_await(main_fn(code_inputs) if len(sig.parameters) >= 1 else main_fn())
        else:
            return _SubpathResult(
                success=False,
                code="LOCAL_GRAPH_PLATFORM_SANDBOX_REQUIRED",
                error_message=f"CODE node '{node_id}' ({lang}) requires platform sandbox or allow_python_code/code_runner",
            )

        if isinstance(raw_out, dict) and "__progress" in raw_out:
            cleaned = dict(raw_out)
            prog = cleaned.pop("__progress", None)
            if isinstance(prog, list):
                for item in prog:
                    ev = dict(item) if isinstance(item, dict) else {"message": str(item)}
                    ev.setdefault("nodeId", node_id)
                    ev.setdefault("nodeType", "CODE")
                    progress_events.append(ev)
            return cleaned
        return raw_out

    async def _exec_mock_http(self, cfg: dict[str, Any], context: dict[str, Any]) -> Any:
        assert self.mock_http is not None
        method = _first_text(cfg.get("method"), "GET").upper()
        url = _render(_first_text(cfg.get("url"), ""), context)
        headers = {str(k): _render(str(v), context) for k, v in (cfg.get("headers") or {}).items()}
        query = {str(k): _render(str(v), context) for k, v in (cfg.get("queryParams") or {}).items()}
        body = cfg.get("body")
        if isinstance(body, str):
            rendered = _render(body, context)
            body = _parse_json_or_raw(rendered) if str(cfg.get("bodyType") or "").lower() == "json" and rendered else rendered
        return await _maybe_await(self.mock_http(method, url, headers, query, body))

    async def _exec_mock_mcp(self, node: dict[str, Any], cfg: dict[str, Any], context: dict[str, Any]) -> Any:
        assert self.mock_mcp is not None
        server_url = _text(cfg.get("serverUrl"))
        server = _render(server_url, context) if server_url else _first_text(cfg.get("serverRef"), "")
        ref_name = node.get("ref", {}).get("name") if isinstance(node.get("ref"), dict) else None
        tool_name = _first_text(cfg.get("toolName"), ref_name, "")
        args = {k: _resolve_assigned_value(v, context) for k, v in cfg.get("inputMapping", {}).items()}
        return await _maybe_await(self.mock_mcp(server, tool_name, args))

    async def _exec_mock_sub_workflow(self, cfg: dict[str, Any], context: dict[str, Any]) -> Any:
        wf_id = cfg["workflowId"].strip()
        ver_id = int(cfg["versionId"]) if cfg.get("versionId") is not None else None
        inputs = {k: _resolve_assigned_value(v, context) for k, v in cfg.get("inputs", {}).items()}
        if wf_id in self.sub_workflows:
            if ver_id is not None and self.sub_workflows[wf_id].get("versionId") != ver_id:
                raise ValueError("SUB_WORKFLOW versionId mismatch")
            child_res = await self.run(self.sub_workflows[wf_id], inputs)
            if not child_res.success:
                raise RuntimeError(f"Mock SUB_WORKFLOW '{wf_id}' failed: {child_res.error_message or child_res.code}")
            return {"answer": child_res.answer or "", "nodeOutputs": child_res.node_outputs}
        if self.mock_sub_workflow is not None:
            return await _maybe_await(self.mock_sub_workflow(wf_id, ver_id, inputs))
        raise RuntimeError(f"No mock registered for SUB_WORKFLOW '{wf_id}'")

    def _exec_interaction(self, node: dict[str, Any], cfg: dict[str, Any], context: dict[str, Any]) -> _SubpathResult:
        node_id = str(node["id"]).strip()
        ix_type = _first_text(cfg.get("interactionType"), "COLLECT_INPUT").replace("-", "_").upper()
        if ix_type not in ("COLLECT_INPUT", "CONFIRM_ACTION", "USER_CHOICE", "REVIEW_EDIT", "PRESENT_OUTPUT"):
            return _SubpathResult(
                success=False, code="LOCAL_GRAPH_NODE_FAILED", error_message=f"Unsupported interaction type: {ix_type}"
            )
        data_expr = _text(cfg.get("dataExpression"))
        data_obj = _resolve_interaction_data(data_expr, context) if data_expr else context.get("lastOutput")

        if ix_type == "PRESENT_OUTPUT":
            out: dict[str, Any] = {"interactionType": ix_type, "acknowledged": True}
            if data_obj is not None:
                out["data"] = data_obj
            return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer=str(data_obj or ""), output=out)

        prefilled = _build_interaction_prefilled(ix_type, cfg, data_obj, context)
        resume_env = context.get("__localResume")
        if isinstance(resume_env, dict) and resume_env.get("nodeId") == node_id:
            context.pop("__localResume", None)
            raw_action = _first_text(resume_env.get("action"), "submit").lower()
            raw_values = dict(resume_env.get("values") or {}) if isinstance(resume_env.get("values"), dict) else {}

            if ix_type == "CONFIRM_ACTION":
                negative = raw_action in ("reject", "rejected", "cancel", "deny") or raw_values.get("confirmed") is False
                route = "reject" if negative else "confirm"
                out = {
                    "interactionType": ix_type,
                    "action": route,
                    "confirmed": not negative,
                    "route": route,
                    "values": raw_values,
                }
                return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer=route, output=out)

            if ix_type == "USER_CHOICE":
                selected = _first_text(
                    raw_values.get("choice"),
                    raw_values.get("value"),
                    raw_values.get("selected"),
                    raw_action if raw_action != "submit" else None,
                )
                if not selected:
                    return _SubpathResult(
                        success=False,
                        code="LOCAL_GRAPH_NODE_FAILED",
                        error_message=f"USER_CHOICE interaction '{node_id}' requires a selected option",
                    )
                route = selected
                for opt in cfg.get("options") or []:
                    if isinstance(opt, dict):
                        opt_val = _first_text(opt.get("value"), opt.get("id"))
                        if opt_val and opt_val.lower() == selected.lower():
                            route = _first_text(opt.get("route"), opt_val)
                            selected = opt_val
                            break
                out = {
                    "interactionType": ix_type,
                    "action": "submit",
                    "choice": selected,
                    "value": selected,
                    "route": route,
                    "values": raw_values,
                }
                return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer=selected, output=out)

            if ix_type == "REVIEW_EDIT" and raw_action in ("reject", "rejected", "cancel", "deny"):
                out = {
                    "interactionType": ix_type,
                    "action": "reject",
                    "approved": False,
                    "route": "reject",
                    "values": raw_values,
                }
                return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer="reject", output=out)

            merged_vals = dict(prefilled)
            merged_vals.update(raw_values)
            for f in cfg.get("fields") or []:
                if not isinstance(f, dict):
                    continue
                key = _first_text(f.get("key"), f.get("name"))
                if not key:
                    continue
                if key not in merged_vals and f.get("defaultValue") is not None:
                    merged_vals[key] = f["defaultValue"]
                val = merged_vals.get(key)
                if f.get("required") and (val is None or (isinstance(val, str) and not val.strip())):
                    return _SubpathResult(
                        success=False,
                        code="LOCAL_GRAPH_NODE_FAILED",
                        error_message=f"Required interaction field '{key}' is missing on node '{node_id}'",
                    )
                if val is not None:
                    _write_target_var(context, _first_text(f.get("targetPath"), f"var.{key}"), val)

            out = dict(merged_vals)
            out["interactionType"] = ix_type
            out["action"] = "submit"
            out["values"] = merged_vals
            if ix_type == "REVIEW_EDIT":
                out["approved"] = True
                out["route"] = "submit"
                out["data"] = merged_vals
            return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer=str(merged_vals), output=out)

        ui_req: dict[str, Any] = {
            "type": "INTERACTION",
            "interactionType": ix_type,
            "nodeId": node_id,
            "title": _first_text(cfg.get("title"), node.get("name"), node_id),
        }
        msg = _first_text(cfg.get("message"), cfg.get("prompt"))
        if msg:
            ui_req["message"] = _render(msg, context)
        if isinstance(cfg.get("fields"), list):
            ui_req["fields"] = copy.deepcopy(cfg["fields"])
        if isinstance(cfg.get("options"), list):
            ui_req["options"] = copy.deepcopy(cfg["options"])
        if data_obj is not None:
            ui_req["data"] = copy.deepcopy(data_obj)
        if ix_type == "REVIEW_EDIT" or prefilled:
            ui_req["prefilled"] = prefilled
        return _SubpathResult(
            success=False,
            waiting=True,
            code="LOCAL_GRAPH_WAITING_INTERACTION",
            waiting_node_id=node_id,
            interaction_id=f"ix_local_{node_id}",
            ui_request=ui_req,
        )

    def _exec_human_approval(self, node: dict[str, Any], cfg: dict[str, Any], context: dict[str, Any]) -> _SubpathResult:
        node_id = str(node["id"]).strip()
        resume_env = context.get("__localResume")
        if isinstance(resume_env, dict) and resume_env.get("nodeId") == node_id:
            context.pop("__localResume", None)
            raw_action = _first_text(resume_env.get("action"), "approved").lower()
            if raw_action in ("approved", "approve", "confirm", "submit"):
                route, approved = "approved", True
            elif raw_action == "timeout":
                route, approved = "timeout", False
            else:
                route, approved = "rejected", False
            vals = dict(resume_env.get("values") or {}) if isinstance(resume_env.get("values"), dict) else {}
            out = {"action": route, "route": route, "approved": approved, "values": vals}
            return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer=route, output=out)

        ui_req = {
            "type": "HUMAN_APPROVAL",
            "nodeId": node_id,
            "title": _first_text(cfg.get("title"), node.get("name"), node_id),
            "prompt": _render(_first_text(cfg.get("prompt"), ""), context),
        }
        return _SubpathResult(
            success=False,
            waiting=True,
            code="LOCAL_GRAPH_WAITING_INTERACTION",
            waiting_node_id=node_id,
            interaction_id=f"ap_local_{node_id}",
            ui_request=ui_req,
        )

    def _exec_document_extract(self, cfg: dict[str, Any], raw: Any) -> dict[str, Any]:
        fmt = _first_text(cfg.get("format"), "text").lower()
        raw_text = "" if raw is None else str(raw)
        max_chars = int(cfg["maxChars"]) if cfg.get("maxChars") and int(cfg["maxChars"]) > 0 else None

        if fmt == "json":
            parsed = raw if isinstance(raw, (dict, list)) else (json.loads(raw_text) if raw_text.strip() else {})
            serialized = raw_text.strip() if isinstance(raw, str) else json.dumps(parsed, ensure_ascii=False)
            if max_chars is not None:
                serialized = serialized[:max_chars]
            out: dict[str, Any] = {"text": serialized, "charCount": len(serialized)}
            if isinstance(cfg.get("fields"), list):
                extracted: dict[str, Any] = {}
                for f in cfg["fields"]:
                    if isinstance(f, dict) and f.get("name"):
                        name = str(f["name"])
                        val = _extract_item_field(parsed, _first_text(f.get("source"), name))
                        if val is not None:
                            extracted[name] = val
                            out.setdefault(name, val)
                out["fields"] = extracted
            return out

        cleaned = re.sub(r"(?is)<(script|style)[^>]*>.*?</\1>", "", raw_text)
        cleaned = re.sub(r"(?i)<br\s*/?>", "\n", cleaned)
        cleaned = re.sub(r"(?i)</(p|div|li|h[1-6])>", "\n", cleaned)
        cleaned = re.sub(r"(?s)<[^>]+>", "", cleaned).strip()
        if max_chars is not None:
            cleaned = cleaned[:max_chars]
        out = {"text": cleaned, "charCount": len(cleaned)}
        if isinstance(cfg.get("fields"), list):
            extracted = {}
            for f in cfg["fields"]:
                if isinstance(f, dict) and f.get("name") and f.get("source"):
                    name = str(f["name"])
                    m = re.search(str(f["source"]), cleaned)
                    if m:
                        matched = m.group(1) if m.lastindex and m.lastindex >= 1 else m.group(0)
                        extracted[name] = matched
                        out.setdefault(name, matched)
            out["fields"] = extracted
        return out

    def _exec_parameter_extract(self, cfg: dict[str, Any], context: dict[str, Any]) -> dict[str, Any]:
        out: dict[str, Any] = {}
        for f in cfg.get("fields") or []:
            if not isinstance(f, dict) or not f.get("name"):
                continue
            name = str(f["name"])
            src = _text(f.get("source"))
            val = (
                _resolve_input_value(src, context)
                if src
                else (_resolve_path(f"params.{name}", context) or _resolve_path(f"input.{name}", context))
            )
            if val is None:
                val = f.get("defaultValue")
            out[name] = val
        return out

    async def _exec_intent_classifier(
        self, cfg: dict[str, Any], strategy: str, context: dict[str, Any]
    ) -> tuple[str, dict[str, Any]]:
        default_route = _first_text(cfg.get("defaultRoute"), "else")
        input_text = _resolve_input_string(_first_text(cfg.get("inputExpression"), "input"), context)
        lower_in = input_text.lower()
        classes = cfg.get("classes") if isinstance(cfg.get("classes"), list) else []

        if strategy != "LLM":
            for cls in classes:
                if not isinstance(cls, dict) or not cls.get("id"):
                    continue
                cid = str(cls["id"])
                for kw in cls.get("keywords") or []:
                    if kw and str(kw).lower() in lower_in:
                        return cid, {"classId": cid, "route": cid, "matchedBy": "KEYWORD"}

        if strategy in ("HYBRID", "LLM") and self.llm_bridge is not None:
            reply = str(
                await _maybe_await(
                    self.llm_bridge(
                        cfg.get("modelInstanceId"),
                        _first_text(cfg.get("llmPrompt"), "Classify intent id"),
                        input_text,
                        copy.deepcopy(context),
                    )
                )
                or ""
            ).strip()
            for cls in classes:
                if isinstance(cls, dict) and cls.get("id"):
                    cid = str(cls["id"])
                    if reply.lower() == cid.lower() or cid in reply:
                        return cid, {"classId": cid, "route": cid, "matchedBy": "LLM"}
        return default_route, {"classId": default_route, "route": default_route, "matchedBy": "DEFAULT"}

    async def _exec_tool(self, node: dict[str, Any], cfg: dict[str, Any], context: dict[str, Any]) -> Any:
        ref = node.get("ref") if isinstance(node.get("ref"), dict) else {}
        qn = _first_text(ref.get("qualifiedName"), ref.get("name"))
        handler = self.read_only_tools.get(qn) if qn else None
        if handler is None:
            raise ValueError(f"Unbound read-only TOOL '{qn or node.get('id')}' in LocalGraphRunner")
        args: dict[str, Any] = {}
        mapping = cfg.get("inputMapping")
        if not isinstance(mapping, dict) or not mapping:
            mapping = cfg.get("args")
        if isinstance(mapping, dict):
            for k, v in mapping.items():
                if isinstance(v, str):
                    resolved = _render(v, context) if "{{" in v else _resolve_path(v, context)
                    args[str(k)] = v if resolved is None else resolved
                else:
                    args[str(k)] = v
        return await _maybe_await(handler(args))

    async def _exec_llm(
        self,
        node: dict[str, Any],
        cfg: dict[str, Any],
        context: dict[str, Any],
        progress_events: list[dict[str, Any]],
    ) -> Any:
        node_id = str(node["id"]).strip()
        model_id = _text(cfg.get("modelInstanceId"))
        messages: list[dict[str, Any]] = []
        for message in cfg.get("messages") or []:
            if not isinstance(message, dict) or message.get("enabled") is False:
                continue
            content = _render(str(message.get("content") or ""), context)
            if content:
                messages.append({"role": message.get("role") or "user", "content": content})
        if not any(m["role"] == "user" for m in messages):
            messages.append({"role": "user", "content": _render("{{ input }}", context)})
        sys_prompt = "\n".join(m["content"] for m in messages if m["role"] == "system")
        user_prompt = "\n".join(m["content"] for m in messages if m["role"] == "user")

        allowed_tools: list[str] = []
        for t in cfg.get("agentTools") or []:
            if isinstance(t, str) and t.strip():
                allowed_tools.append(t.strip())
            elif isinstance(t, dict):
                qn = _first_text(t.get("qualifiedName"), t.get("name"))
                if qn:
                    allowed_tools.append(qn)

        raw_reply = await self._run_llm_turns(
            node_id, model_id, sys_prompt, user_prompt, messages, allowed_tools, cfg, context, progress_events
        )

        output_schema = cfg.get("outputSchema") if isinstance(cfg.get("outputSchema"), list) else []
        structured = bool(cfg.get("structuredOutput")) or str(cfg.get("outputFormat") or "").lower() == "json" or bool(output_schema)
        if not structured:
            return raw_reply

        max_repairs = (
            max(0, min(2, int(cfg["schemaRepairRetries"])))
            if cfg.get("schemaRepairRetries") is not None
            else (1 if output_schema else 0)
        )
        candidate = raw_reply
        for attempt in range(max_repairs + 1):
            err: str | None = None
            parsed: dict[str, Any] | None = None
            try:
                loaded = json.loads(candidate or "")
                if not isinstance(loaded, dict):
                    err = "Expected JSON object"
                else:
                    parsed = loaded
                    if output_schema:
                        err = _validate_output_schema(output_schema, parsed)
            except Exception as exc:
                err = f"Invalid JSON: {exc}"
            if err is None and parsed is not None:
                return parsed
            if attempt >= max_repairs:
                if output_schema or cfg.get("strictJsonSchema"):
                    raise ValueError(f"LLM node '{node_id}' structured output validation failed: {err}")
                return _parse_json_or_raw(candidate)
            progress_events.append(
                {
                    "nodeId": node_id,
                    "nodeType": "LLM",
                    "phase": "schema_repair.retry",
                    "attempt": attempt + 1,
                    "reason": err,
                }
            )
            repair_prompt = f"Your previous JSON output failed schema validation: {err}. Return ONLY a valid JSON object."
            messages.append({"role": "assistant", "content": candidate or ""})
            messages.append({"role": "user", "content": repair_prompt})
            if self.tool_aware_llm_bridge is not None:
                turn = await _maybe_await(
                    self.tool_aware_llm_bridge(model_id, copy.deepcopy(messages), [], copy.deepcopy(context))
                )
                candidate = turn.content if isinstance(turn, LocalLlmTurn) else str(turn or "")
            else:
                assert self.llm_bridge is not None
                candidate = str(
                    await _maybe_await(
                        self.llm_bridge(model_id, sys_prompt, f"{user_prompt}\n\n{repair_prompt}", copy.deepcopy(context))
                    )
                    or ""
                )
        return _parse_json_or_raw(candidate)

    async def _run_llm_turns(
        self,
        node_id: str,
        model_id: str | None,
        sys_prompt: str,
        user_prompt: str,
        messages: list[dict[str, Any]],
        allowed_tools: list[str],
        cfg: dict[str, Any],
        context: dict[str, Any],
        progress_events: list[dict[str, Any]],
    ) -> str:
        if allowed_tools and self.tool_aware_llm_bridge is not None:
            max_iter = max(1, min(6, int(cfg.get("maxToolIterations") or 4)))
            for iter_idx in range(max_iter):
                turn = await _maybe_await(
                    self.tool_aware_llm_bridge(model_id, copy.deepcopy(messages), list(allowed_tools), copy.deepcopy(context))
                )
                if not isinstance(turn, LocalLlmTurn):
                    return str(turn or "")
                if not turn.tool_calls:
                    return turn.content or ""
                messages.append(
                    {
                        "role": "assistant",
                        "content": turn.content or "",
                        "toolCalls": [
                            {"id": tc.id or f"call_{iter_idx}", "name": tc.name, "arguments": dict(tc.arguments)}
                            for tc in turn.tool_calls
                        ],
                    }
                )
                for tc in turn.tool_calls:
                    handler = self._resolve_agent_tool(tc.name, allowed_tools)
                    if handler is None:
                        raise ValueError(f"Unbound or unauthorized agentTool '{tc.name}' in LocalGraphRunner")
                    progress_events.append(
                        {"nodeId": node_id, "nodeType": "LLM", "phase": "tool_call.started", "tool": tc.name}
                    )
                    tool_res = await _maybe_await(handler(dict(tc.arguments)))
                    progress_events.append(
                        {"nodeId": node_id, "nodeType": "LLM", "phase": "tool_call.completed", "tool": tc.name, "status": "SUCCESS"}
                    )
                    serialized = tool_res if isinstance(tool_res, str) else json.dumps(tool_res, ensure_ascii=False)
                    messages.append(
                        {
                            "role": "tool",
                            "toolCallId": tc.id or f"call_{iter_idx}",
                            "name": tc.name,
                            "content": serialized,
                        }
                    )
            final_turn = await _maybe_await(
                self.tool_aware_llm_bridge(model_id, copy.deepcopy(messages), [], copy.deepcopy(context))
            )
            return final_turn.content if isinstance(final_turn, LocalLlmTurn) else str(final_turn or "")

        if self.llm_bridge is not None:
            return str(await _maybe_await(self.llm_bridge(model_id, sys_prompt, user_prompt, copy.deepcopy(context))) or "")
        assert self.tool_aware_llm_bridge is not None
        single = await _maybe_await(
            self.tool_aware_llm_bridge(model_id, copy.deepcopy(messages), list(allowed_tools), copy.deepcopy(context))
        )
        return single.content if isinstance(single, LocalLlmTurn) else str(single or "")

    def _resolve_agent_tool(self, requested: str, allowed_tools: list[str]) -> Callable[[dict[str, Any]], Any] | None:
        matches = [name for name in allowed_tools
                   if name == requested or re.sub(r"[^A-Za-z0-9_-]", "_", name) == requested]
        return self.read_only_tools.get(matches[0]) if len(matches) == 1 else None

    async def _exec_loop(
        self,
        spec: dict[str, Any],
        by_id: dict[str, dict[str, Any]],
        global_exits: set[str],
        node: dict[str, Any],
        cfg: dict[str, Any],
        context: dict[str, Any],
        visited: list[str],
        progress_events: list[dict[str, Any]],
    ) -> _SubpathResult:
        node_id = str(node["id"]).strip()
        mode = _first_text(cfg.get("mode"), "FOREACH").upper()
        body_entry = _text(cfg.get("bodyEntry"))
        body_exit = _first_text(cfg.get("bodyExit"), body_entry)
        body_ids = {str(x).strip() for x in (cfg.get("bodyNodeIds") or []) if str(x or "").strip()}
        if body_entry:
            body_ids.add(body_entry)
        if body_exit:
            body_ids.add(body_exit)
        if not body_entry:
            return _SubpathResult(success=False, code="LOCAL_GRAPH_NODE_FAILED", error_message=f"LOOP '{node_id}' missing bodyEntry")

        item_alias = _first_text(cfg.get("itemAlias"), "item")
        index_alias = _first_text(cfg.get("indexAlias"), "index")
        body_output_expr = _first_text(cfg.get("bodyOutput"), "lastOutput")
        results: list[Any] = []

        if mode == "WHILE":
            max_iter = min(_WHILE_HARD_MAX_ITERATIONS, max(1, int(cfg.get("maxIterations") or 10)))
            break_logic = _first_text(cfg.get("breakLogic"), "AND").upper()
            break_conds = cfg.get("breakConditions") if isinstance(cfg.get("breakConditions"), list) else []
            for lv in cfg.get("loopVariables") or []:
                if isinstance(lv, dict) and lv.get("name"):
                    _write_target_var(context, str(lv["name"]), _resolve_assigned_value(lv.get("value"), context))
            for idx in range(max_iter):
                context.setdefault("var", {})[index_alias] = idx
                if break_conds and _eval_conditions(break_conds, break_logic, context, False):
                    break
                sub = await self._execute_subpath(
                    spec=spec,
                    by_id=by_id,
                    global_exits=global_exits,
                    allowed_node_ids=body_ids,
                    start_node_id=body_entry,
                    stop_after_node_ids={body_exit},
                    stop_before_node_id=None,
                    context=context,
                    visited=visited,
                    progress_events=progress_events,
                )
                if not sub.success:
                    return sub
                results.append(_resolve_input_value(body_output_expr, context))
                progress_events.append(
                    {"nodeId": node_id, "nodeType": "LOOP", "phase": "loop.iteration.completed", "iteration": idx + 1}
                )
                if break_conds and _eval_conditions(break_conds, break_logic, context, False):
                    break
        else:
            raw_col = _resolve_input_value(_first_text(cfg.get("collection"), "lastOutput"), context)
            items = list(raw_col) if isinstance(raw_col, list) else ([] if raw_col is None else [raw_col])
            max_iter = max(1, int(cfg.get("maxIterations") or 100))
            for idx, elem in enumerate(items[:max_iter]):
                context.setdefault("var", {})[item_alias] = elem
                context.setdefault("var", {})[index_alias] = idx
                context["item"] = elem
                sub = await self._execute_subpath(
                    spec=spec,
                    by_id=by_id,
                    global_exits=global_exits,
                    allowed_node_ids=body_ids,
                    start_node_id=body_entry,
                    stop_after_node_ids={body_exit},
                    stop_before_node_id=None,
                    context=context,
                    visited=visited,
                    progress_events=progress_events,
                )
                if not sub.success:
                    mode = _first_text(cfg.get("errorMode"), "TERMINATE").upper()
                    if sub.waiting or sub.code != "LOCAL_GRAPH_NODE_FAILED" or mode == "TERMINATE":
                        return sub
                    if mode == "KEEP":
                        results.append({"index": idx, "error": sub.code, "message": "Loop item failed"})
                    continue
                results.append(_resolve_input_value(body_output_expr, context))
                progress_events.append(
                    {"nodeId": node_id, "nodeType": "LOOP", "phase": "loop.iteration.completed", "iteration": idx + 1}
                )
            context.pop("item", None)

        alias = _first_text(cfg.get("outputAlias"), f"{node_id}_results")
        context.setdefault("var", {})[alias] = results
        return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer=str(results), output=results)

    async def _exec_parallel(
        self,
        spec: dict[str, Any],
        by_id: dict[str, dict[str, Any]],
        global_exits: set[str],
        node: dict[str, Any],
        cfg: dict[str, Any],
        context: dict[str, Any],
        visited: list[str],
        progress_events: list[dict[str, Any]],
    ) -> tuple[_SubpathResult, str | None]:
        node_id = str(node["id"]).strip()
        edges = spec.get("edges") or []
        branch_entries = [
            str(e["to"]).strip()
            for e in edges
            if isinstance(e, dict)
            and str(e.get("from") or "").strip() == node_id
            and str(e.get("to") or "").strip()
            and e.get("allowLoop") is not True
        ]
        if not branch_entries:
            return _SubpathResult(success=True, code="LOCAL_GRAPH_EXECUTED", answer="0/0", output={"branches": []}), None

        adj = _build_main_adjacency(by_id, edges)
        mode = _first_text(cfg.get("mode"), "").upper()
        if mode in ("DYNAMIC_MAP", "SEND") or _text(cfg.get("itemsExpression")):
            return await self._exec_dynamic_map_parallel(
                spec, by_id, global_exits, node_id, cfg, branch_entries, adj, context, visited, progress_events
            )
        reach_sets = [_reachable_from(entry, adj) for entry in branch_entries]
        common = set.intersection(*reach_sets) if len(reach_sets) > 1 else set()
        join_node_id: str | None = None
        if common:
            # Pick the first common node encountered in BFS from branch_entries[0]
            q: deque[str] = deque([branch_entries[0]])
            seen: set[str] = set()
            while q:
                cur = q.popleft()
                if cur in seen:
                    continue
                seen.add(cur)
                if cur in common:
                    join_node_id = cur
                    break
                for nxt in adj.get(cur, []):
                    q.append(nxt)

        baseline = copy.deepcopy(context)
        failure_mode = _first_text(cfg.get("failureMode"), "FAIL_FAST").upper()
        summaries: list[dict[str, Any]] = []
        succeeded = 0
        for entry in branch_entries:
            branch_ctx = copy.deepcopy(baseline)
            res = await self._execute_subpath(
                spec=spec,
                by_id=by_id,
                global_exits=global_exits,
                allowed_node_ids=None,
                start_node_id=entry,
                stop_after_node_ids=global_exits if join_node_id is None else None,
                stop_before_node_id=join_node_id,
                context=branch_ctx,
                visited=visited,
                progress_events=progress_events,
            )
            if res.success:
                succeeded += 1
                _merge_scoped_context(spec, context, baseline, branch_ctx, set())
                summaries.append({"entryNodeId": entry, "success": True, "output": res.output})
            else:
                summaries.append({"entryNodeId": entry, "success": False, "error": res.error_message})
                if failure_mode == "FAIL_FAST":
                    return res, join_node_id

        out = {"branches": summaries, "succeeded": succeeded, "failed": len(branch_entries) - succeeded}
        return _SubpathResult(
            success=True, code="LOCAL_GRAPH_EXECUTED", answer=f"{succeeded}/{len(branch_entries)}", output=out
        ), join_node_id

    async def _exec_dynamic_map_parallel(
        self,
        spec: dict[str, Any],
        by_id: dict[str, dict[str, Any]],
        global_exits: set[str],
        node_id: str,
        cfg: dict[str, Any],
        branch_entries: list[str],
        adj: dict[str, list[str]],
        context: dict[str, Any],
        visited: list[str],
        progress_events: list[dict[str, Any]],
    ) -> tuple[_SubpathResult, str | None]:
        items_expr = _text(cfg.get("itemsExpression"))
        if not items_expr or len(branch_entries) != 1:
            return _SubpathResult(
                success=False,
                code="LOCAL_GRAPH_NODE_FAILED",
                error_message=f"DYNAMIC_MAP PARALLEL '{node_id}' requires itemsExpression and exactly 1 worker entry",
            ), None
        worker_entry = branch_entries[0]
        join_node_id = _text(cfg.get("joinNodeId"))
        if not join_node_id:
            targets = adj.get(worker_entry, [])
            if len(targets) == 1:
                join_node_id = targets[0]
        raw_items = _resolve_input_value(items_expr, context)
        if isinstance(raw_items, str) and raw_items.strip().startswith("["):
            try:
                raw_items = json.loads(raw_items)
            except Exception:
                pass
        if not isinstance(raw_items, list):
            return _SubpathResult(
                success=False,
                code="LOCAL_GRAPH_NODE_FAILED",
                error_message=f"DYNAMIC_MAP itemsExpression '{items_expr}' did not resolve to a list",
            ), join_node_id
        max_items = max(1, min(64, int(cfg.get("maxItems") or 32)))
        if len(raw_items) > max_items:
            return _SubpathResult(
                success=False,
                code="LOCAL_GRAPH_NODE_FAILED",
                error_message=f"DYNAMIC_MAP items count {len(raw_items)} exceeds maxItems {max_items}",
            ), join_node_id

        item_alias = _first_text(cfg.get("itemAlias"), "item")
        index_alias = _first_text(cfg.get("indexAlias"), "index")
        failure_mode = _first_text(cfg.get("failureMode"), "FAIL_FAST").upper()
        baseline = copy.deepcopy(context)
        item_summaries: list[dict[str, Any]] = []
        succeeded = 0
        for idx, elem in enumerate(raw_items):
            branch_ctx = copy.deepcopy(baseline)
            branch_ctx[item_alias] = elem
            branch_ctx[index_alias] = idx
            branch_ctx.setdefault("var", {})[item_alias] = elem
            branch_ctx.setdefault("var", {})[index_alias] = idx
            res = await self._execute_subpath(
                spec=spec,
                by_id=by_id,
                global_exits=global_exits,
                allowed_node_ids=None,
                start_node_id=worker_entry,
                stop_after_node_ids=global_exits if join_node_id is None else None,
                stop_before_node_id=join_node_id,
                context=branch_ctx,
                visited=visited,
                progress_events=progress_events,
            )
            if res.success:
                succeeded += 1
                _merge_scoped_context(spec, context, baseline, branch_ctx, {item_alias, index_alias})
                item_summaries.append({"index": idx, "item": elem, "status": "SUCCESS", "output": res.output})
            else:
                item_summaries.append({"index": idx, "item": elem, "status": "FAILED", "error": res.error_message})
                if failure_mode == "FAIL_FAST":
                    return res, join_node_id

        out = {
            "mode": "DYNAMIC_MAP",
            "items": item_summaries,
            "succeeded": succeeded,
            "failed": len(raw_items) - succeeded,
            "total": len(raw_items),
        }
        return _SubpathResult(
            success=True, code="LOCAL_GRAPH_EXECUTED", answer=f"{succeeded}/{len(raw_items)}", output=out
        ), join_node_id


_RETIRED_CONFIG_FIELDS = {
    "USER_INPUT": "userInputConfig", "VARIABLE_AGGREGATOR": "aggregateConfig", "IF_ELSE": "conditionConfig",
    "ANSWER": "answerConfig", "LIST_OPERATOR": "listConfig", "CODE": "codeConfig",
    "HTTP_REQUEST": "httpConfig", "MCP_CALL": ("mcpConfig", "arguments", "args"), "SUB_WORKFLOW": ("subWorkflowConfig", "workflowCode", "inputMapping"),
    "INTERACTION": ("mode", "type", "renderer", "actionKey", "interactionConfig"), "DOCUMENT_EXTRACT": "documentExtractConfig",
    "HUMAN_APPROVAL": "approvalConfig",
    "PARAMETER_EXTRACT": "parameterConfig", "INTENT_CLASSIFIER": "classifierConfig",
    "LOOP": ("itemExpression", "loopKey", "loopConfig"),
    "PARALLEL": "parallelConfig", "TOOL": ("qualifiedName", "ref", "toolName", "arguments", "toolConfig"),
    "LLM": ("llmConfig", "systemPrompt", "userPrompt", "prompt", "options", "temperature", "maxTokens", "topP"),
    "KNOWLEDGE_RETRIEVAL": ("knowledgeConfig", "knowledgeBaseGroupId", "knowledgeBaseId"), "FILE_INPUT": "fileConfig", "FILE_OUTPUT": "fileConfig",
    "SKILL": "skillConfig", "PAGE_ACTION": ("route", "confirmRequired", "pageActionConfig"),
    "KNOWLEDGE_WRITE": "knowledgeWriteConfig",
}


def _validate_node_configs(run_id: str, spec: dict[str, Any]) -> LocalGraphRunResult | None:
    for node in spec.get("nodes") or []:
        if not isinstance(node, dict):
            continue
        cfg = node.get("config")
        node_type = str(node.get("type") or "").strip().upper()
        if node_type == "VARIABLE_ASSIGN":
            try:
                _validate_variable_assign(cfg)
            except ValueError as error:
                return LocalGraphRunResult(
                    run_id=run_id, success=False, code="LOCAL_GRAPH_INVALID",
                    error_message=f"Node '{node.get('id')}': {error}",
                )
        if not isinstance(cfg, dict):
            cfg = {}
        fields = _RETIRED_CONFIG_FIELDS.get(node_type)
        field = next((k for k in fields if k in cfg), None) if isinstance(fields, tuple) else fields
        if node_type == "HTTP_REQUEST":
            if "marketRef" in cfg:
                field = "marketRef"
            elif "marketBinding" in cfg:
                field = "marketBinding"
            elif isinstance(cfg.get("httpConfig"), dict) and "marketBinding" in cfg["httpConfig"]:
                continue
        if node_type == "HUMAN_APPROVAL" and cfg.get("onTimeout", "fail") not in ("fail", "route_timeout"):
            field = "onTimeout"
        if node_type == "PAGE_ACTION":
            if "confirm" in cfg and not isinstance(cfg["confirm"], bool):
                field = "confirm"
            if "routePattern" in cfg and not isinstance(cfg["routePattern"], str):
                field = "routePattern"
        if node_type == "INTERACTION" and "interactionType" in cfg and not isinstance(cfg["interactionType"], str):
            field = "interactionType"
        if node_type in ("TOOL", "PAGE_ACTION"):
            if "inputMapping" in cfg and not isinstance(cfg["inputMapping"], dict):
                field = "inputMapping"
            if "args" in cfg and not isinstance(cfg["args"], dict):
                field = "args"
        if field not in cfg:
            field = None
        field = field or _invalid_node_field(node_type, cfg)
        if not field and node_type == "LOOP" and _first_text(cfg.get("errorMode"), "TERMINATE").upper() not in (
                "TERMINATE", "SKIP", "KEEP"):
            field = "errorMode"
        if not field and node_type == "MCP_CALL" and not isinstance(cfg.get("inputMapping", {}), dict):
            field = "inputMapping"
        if not field and node_type == "SUB_WORKFLOW":
            if not isinstance(cfg.get("workflowId"), str) or not cfg["workflowId"].strip():
                field = "workflowId"
            elif cfg.get("versionId") is not None and (type(cfg["versionId"]) is not int or cfg["versionId"] < 1):
                field = "versionId"
            elif not isinstance(cfg.get("inputs", {}), dict):
                field = "inputs"
        if field:
            return LocalGraphRunResult(
                run_id=run_id,
                success=False,
                code="LOCAL_GRAPH_INVALID",
                error_message=f"Node '{node.get('id')}' uses unsupported config.{field}",
            )
    return None


def _text(val: Any) -> str | None:
    if val is None:
        return None
    s = str(val).strip()
    return s if s else None


def _first_text(*vals: Any) -> str:
    for v in vals:
        t = _text(v)
        if t:
            return t
    return ""


def _resolve_path(expr: str | None, context: dict[str, Any]) -> Any:
    if not expr or not expr.strip():
        return None
    clean = _INDEX_RE.sub(r".\1", expr.strip())
    if clean.startswith("{{") and clean.endswith("}}"):
        clean = clean[2:-2].strip()
    cur: Any = context
    for seg in clean.split("."):
        if not seg:
            continue
        if isinstance(cur, dict):
            cur = cur.get(seg)
        elif isinstance(cur, list) and seg.isdigit():
            idx = int(seg)
            cur = cur[idx] if 0 <= idx < len(cur) else None
        else:
            return None
        if cur is None:
            return None
    return cur


def _render(template: str | None, context: dict[str, Any]) -> str:
    if not template:
        return ""

    def _sub(match: re.Match[str]) -> str:
        raw_expr = match.group(1).split("|", 1)[0].strip()
        val = _resolve_path(raw_expr, context)
        if val is None:
            return ""
        if isinstance(val, (dict, list)):
            return json.dumps(val, ensure_ascii=False)
        return str(val)

    return _PLACEHOLDER_RE.sub(_sub, template)


def _resolve_assigned_value(raw: Any, context: dict[str, Any]) -> Any:
    if not isinstance(raw, str):
        return raw
    if "{{" in raw:
        return _render(raw, context)
    trimmed = raw.strip()
    if trimmed.startswith(("params.", "var.", "env.", "nodeOutput.", "conversation.", "item.")) or trimmed in (
        "lastOutput",
        "input",
    ):
        resolved = _resolve_path(trimmed, context)
        if resolved is not None:
            return resolved
    return raw


def _resolve_input_value(raw: Any, context: dict[str, Any]) -> Any:
    if not isinstance(raw, str):
        return raw
    if "{{" in raw:
        return _render(raw, context)
    resolved = _resolve_path(raw, context)
    return resolved if resolved is not None else raw


def _resolve_input_string(raw: str, context: dict[str, Any]) -> str:
    if not raw:
        return ""
    if "{{" in raw:
        return _render(raw, context)
    resolved = _resolve_path(raw, context)
    if resolved is not None:
        return str(resolved)
    if raw.strip() == "input.message":
        fb = _resolve_path("input", context)
        if fb is not None:
            return str(fb)
    return raw


def _write_assignment(context: dict[str, Any], target: str, value: Any) -> None:
    path = target.split(".")
    cursor = context[path[0]]
    for key in path[1:-1]:
        child = cursor.get(key)
        cursor[key] = dict(child) if isinstance(child, dict) else {}
        cursor = cursor[key]
    cursor[path[-1]] = value


def _apply_assignment(operator: str, current: Any, value: Any) -> Any:
    if operator == "set":
        return value
    if operator == "clear":
        if isinstance(current, list):
            return []
        if isinstance(current, dict):
            return {}
        return "" if isinstance(current, str) else None
    if operator in ("append", "extend"):
        items = list(current) if isinstance(current, list) else ([] if current is None else [current])
        if operator == "append":
            items.append(value)
        elif isinstance(value, list):
            items.extend(value)
        elif value is not None:
            items.append(value)
        return items
    left = 0.0 if current is None else _to_float(current, math.nan)
    unit_default = operator not in ("multiply", "divide")
    right = 1.0 if value is None and unit_default else _to_float(value, math.nan)
    if not math.isfinite(left) or not math.isfinite(right):
        raise ValueError("VARIABLE_ASSIGN requires numeric values")
    if operator == "increment":
        result = left + right
    elif operator == "decrement":
        result = left - right
    elif operator == "multiply":
        result = left * right
    elif operator == "divide":
        if right == 0.0:
            raise ValueError("Division by zero in VARIABLE_ASSIGN")
        result = left / right
    else:
        raise ValueError(f"Invalid VARIABLE_ASSIGN operator: {operator}")
    if not math.isfinite(result):
        raise ValueError("VARIABLE_ASSIGN result must be finite")
    return int(result) if operator != "divide" and result.is_integer() else result


def _write_target_var(context: dict[str, Any], target: str, value: Any) -> None:
    if target.startswith("conversation."):
        context.setdefault("conversation", {})[target[len("conversation.") :]] = value
        return
    key = target[4:] if target.startswith("var.") else target
    context.setdefault("var", {})[key] = value


def _eval_expression(expr: str, context: dict[str, Any]) -> Any:
    if "{{" in expr:
        return _render(expr, context)
    m = _ARITHMETIC_RE.match(expr)
    if m:
        left_raw, op, right_raw = m.group(1), m.group(2), m.group(3)
        lv = _to_float(_resolve_operand(left_raw, context), 0.0)
        rv = _to_float(_resolve_operand(right_raw, context), 0.0)
        if op == "+":
            res = lv + rv
        elif op == "-":
            res = lv - rv
        elif op == "*":
            res = lv * rv
        else:
            if rv == 0.0:
                raise ValueError("Division by zero in CODE expression")
            res = lv / rv
        return int(res) if op != "/" and res == int(res) else res
    return _resolve_operand(expr.strip(), context)


def _resolve_operand(token: str, context: dict[str, Any]) -> Any:
    try:
        return int(token) if "." not in token else float(token)
    except ValueError:
        pass
    resolved = _resolve_path(token, context)
    return resolved if resolved is not None else token


def _eval_conditions(conds: list[Any], logic: str, context: dict[str, Any], item_default: bool) -> bool:
    or_mode = logic.upper() == "OR"
    for c in conds:
        if not isinstance(c, dict):
            continue
        ok = _eval_single_condition(c, context, item_default)
        if or_mode and ok:
            return True
        if not or_mode and not ok:
            return False
    return not or_mode


def _eval_single_condition(cond: dict[str, Any], context: dict[str, Any], item_default: bool) -> bool:
    left = _first_text(cond.get("left"), cond.get("variable"))
    if not left and cond.get("field"):
        fld = str(cond["field"]).strip()
        left = f"item.{fld}" if item_default and not fld.startswith("item.") else fld
    op = _first_text(cond.get("operator"), "equals").lower()
    raw_right = cond.get("right") if "right" in cond else cond.get("value")
    expected = _resolve_assigned_value(raw_right, context)
    actual = _resolve_path(left, context)
    return _matches_condition(actual, op, expected)


def _matches_condition(actual: Any, op: str, expected: Any) -> bool:
    a = "" if actual is None else str(actual).strip()
    e = "" if expected is None else str(expected).strip()
    if op in ("equals", "eq", "=="):
        if isinstance(actual, bool) or isinstance(expected, bool):
            return a.lower() == e.lower()
        return a == e
    if op in ("not_equals", "ne", "!="):
        return a != e
    if op == "contains":
        return (expected in actual) if isinstance(actual, list) else (e in a)
    if op == "not_contains":
        return (expected not in actual) if isinstance(actual, list) else (e not in a)
    if op == "starts_with":
        return a.startswith(e)
    if op == "ends_with":
        return a.endswith(e)
    if op in ("empty", "is_empty"):
        return _is_empty_value(actual)
    if op in ("not_empty", "is_not_empty"):
        return not _is_empty_value(actual)
    if op in ("exists", "not_null"):
        return actual is not None
    if op in ("not_exists", "is_null"):
        return actual is None
    if op == "is_true":
        return actual is True or a.lower() == "true"
    if op == "is_false":
        return actual is False or a.lower() == "false"
    if op == "in":
        opts = expected if isinstance(expected, list) else [x.strip() for x in str(expected or "").split(",")]
        return a in [str(x).strip() for x in opts]
    if op == "not_in":
        opts = expected if isinstance(expected, list) else [x.strip() for x in str(expected or "").split(",")]
        return a not in [str(x).strip() for x in opts]
    if op in ("gt", ">"):
        return _to_float(actual, float("nan")) > _to_float(expected, float("nan"))
    if op in ("gte", ">="):
        return _to_float(actual, float("nan")) >= _to_float(expected, float("nan"))
    if op in ("lt", "<"):
        return _to_float(actual, float("nan")) < _to_float(expected, float("nan"))
    if op in ("lte", "<="):
        return _to_float(actual, float("nan")) <= _to_float(expected, float("nan"))
    return False


def _extract_item_field(item: Any, path: str | None) -> Any:
    if not path or item is None:
        return item
    clean = _INDEX_RE.sub(r".\1", path.strip())
    if clean.startswith("item."):
        clean = clean[5:]
    cur = item
    for seg in clean.split("."):
        if not seg:
            continue
        if isinstance(cur, dict):
            cur = cur.get(seg)
        elif isinstance(cur, list) and seg.isdigit():
            idx = int(seg)
            cur = cur[idx] if 0 <= idx < len(cur) else None
        else:
            return None
        if cur is None:
            return None
    return cur


def _sort_key(val: Any) -> tuple[int, Any]:
    if val is None:
        return (2, "")
    if isinstance(val, (int, float)) and not isinstance(val, bool):
        return (0, float(val))
    try:
        return (0, float(str(val).strip()))
    except ValueError:
        return (1, str(val))


def _to_float(val: Any, fallback: float) -> float:
    if isinstance(val, (int, float)) and not isinstance(val, bool):
        return float(val)
    if val is None:
        return fallback
    try:
        return float(str(val).strip())
    except ValueError:
        return fallback


def _is_empty_value(val: Any) -> bool:
    if val is None:
        return True
    if isinstance(val, str):
        return not val.strip()
    if isinstance(val, (list, tuple, set)):
        return len(val) == 0
    if isinstance(val, dict):
        if not val or val.get("empty") is True:
            return True
        if isinstance(val.get("hits"), list) and len(val["hits"]) == 0:
            return True
    return False


def _is_platform_file_ref(raw: Any) -> bool:
    if isinstance(raw, str):
        s = raw.strip()
        return s.startswith("file://") or s.startswith("wf_file_")
    if isinstance(raw, dict):
        return "fileId" in raw and "text" not in raw and "content" not in raw
    return False


def _parse_json_or_raw(raw: str) -> Any:
    if not raw or not raw.strip():
        return {}
    try:
        return json.loads(raw)
    except Exception:
        return raw


def _resolve_kb_codes(cfg: dict[str, Any]) -> list[str]:
    values = cfg.get("knowledgeBaseCodes")
    if not isinstance(values, list) or any(not isinstance(code, str) or not code.strip() for code in values):
        return []
    return list(dict.fromkeys(code.strip() for code in values))


def _resolve_interaction_data(expr: str, context: dict[str, Any]) -> Any:
    if "{{" in expr:
        return _render(expr, context)
    direct = _resolve_path(expr, context)
    if direct is not None:
        return direct
    if expr.startswith("params."):
        return _resolve_path(expr[len("params.") :], context)
    return None


def _build_interaction_prefilled(
    ix_type: str, cfg: dict[str, Any], data_obj: Any, context: dict[str, Any]
) -> dict[str, Any]:
    prefilled: dict[str, Any] = {}
    if ix_type == "REVIEW_EDIT" and isinstance(data_obj, dict):
        prefilled.update(copy.deepcopy(data_obj))
    for f in cfg.get("fields") or []:
        if not isinstance(f, dict):
            continue
        key = _first_text(f.get("key"), f.get("name"))
        if not key:
            continue
        src = _text(f.get("source"))
        if src:
            resolved = _resolve_interaction_data(src, context)
            if resolved is not None:
                prefilled[key] = resolved
                continue
        if key not in prefilled and f.get("defaultValue") is not None:
            prefilled[key] = f["defaultValue"]
    return prefilled


def _validate_output_schema(fields: list[Any], parsed: dict[str, Any]) -> str | None:
    for f in fields:
        if not isinstance(f, dict) or not f.get("name"):
            continue
        name = str(f["name"])
        val = parsed.get(name)
        if f.get("required") and val is None:
            return f"Missing required field '{name}'"
        if val is not None:
            exp = _first_text(f.get("type"), "string").lower()
            ok = True
            if exp == "string":
                ok = isinstance(val, str)
            elif exp == "number":
                ok = isinstance(val, (int, float)) and not isinstance(val, bool)
            elif exp == "integer":
                ok = isinstance(val, int) and not isinstance(val, bool)
            elif exp == "boolean":
                ok = isinstance(val, bool)
            elif exp == "array":
                ok = isinstance(val, list)
            elif exp == "object":
                ok = isinstance(val, dict)
            if not ok:
                return f"Field '{name}' expected {exp} but got {type(val).__name__}"
    return None


def _resolve_next_edge(edges: list[Any], from_id: str, route: str | None, *, require_match: bool = False) -> dict[str, Any] | None:
    outgoing = [
        e
        for e in edges
        if isinstance(e, dict) and str(e.get("from") or "").strip() == from_id and str(e.get("to") or "").strip()
    ]
    outgoing.sort(key=lambda e: int(e["priority"]) if e.get("priority") is not None else 2**31 - 1)
    if route:
        for e in outgoing:
            cond = _text(e.get("condition"))
            if not cond:
                continue
            expected = cond[6:].strip() if cond.lower().startswith("route:") else cond
            if expected.lower() == route.lower():
                return e
        if require_match or route.strip().lower() in _NEGATIVE_ROUTES:
            return None
    for e in outgoing:
        cond = _text(e.get("condition"))
        if not cond or cond.lower() in ("always", "success"):
            return e
    return None


def _build_main_adjacency(by_id: dict[str, dict[str, Any]], edges: list[Any]) -> dict[str, list[str]]:
    loop_bodies: set[str] = set()
    for n in by_id.values():
        if str(n.get("type") or "").upper() == "LOOP":
            lc = n.get("config") if isinstance(n.get("config"), dict) else {}
            for bid in lc.get("bodyNodeIds") or []:
                if bid:
                    loop_bodies.add(str(bid).strip())
    adj: dict[str, list[str]] = {}
    for e in edges:
        if not isinstance(e, dict) or e.get("allowLoop") is True:
            continue
        frm, to = _text(e.get("from")), _text(e.get("to"))
        if not frm or not to or frm not in by_id or to not in by_id:
            continue
        if frm in loop_bodies or to in loop_bodies:
            continue
        targets = adj.setdefault(frm, [])
        if to not in targets:
            targets.append(to)
    return adj


def _reachable_from(start: str, adj: dict[str, list[str]]) -> set[str]:
    visited: set[str] = set()
    q: deque[str] = deque([start])
    while q:
        cur = q.popleft()
        if cur in visited:
            continue
        visited.add(cur)
        for nxt in adj.get(cur, []):
            if nxt not in visited:
                q.append(nxt)
    return visited


def _extract_state_reducers(spec: dict[str, Any]) -> dict[str, str]:
    schema = spec.get("stateSchema")
    if not isinstance(schema, dict):
        return {}
    out: dict[str, str] = {}
    raw_reducers = schema.get("reducers")
    if isinstance(raw_reducers, dict):
        for k, v in raw_reducers.items():
            if k and v:
                out[str(k).strip()] = str(v).strip().lower()
    props = schema.get("properties")
    if isinstance(props, dict):
        for k, v in props.items():
            if k and isinstance(v, dict) and v.get("reducer"):
                out.setdefault(str(k).strip(), str(v["reducer"]).strip().lower())
    return out


def _resolve_reducer(reducers: dict[str, str], namespace: str | None, name: str) -> str | None:
    if not reducers:
        return None
    if namespace and f"{namespace}.{name}" in reducers:
        return reducers[f"{namespace}.{name}"]
    return reducers.get(name)


def _extract_list_delta(baseline: Any, incoming: Any) -> list[Any]:
    if isinstance(incoming, list):
        if isinstance(baseline, list) and len(incoming) >= len(baseline) and incoming[: len(baseline)] == baseline:
            return list(incoming[len(baseline) :])
        return list(incoming)
    return [] if incoming is None else [incoming]


def _apply_reducer(strategy: str, current: Any, baseline: Any, incoming: Any) -> Any:
    if strategy in ("append", "concat_list"):
        merged = list(current) if isinstance(current, list) else ([] if current is None else [current])
        merged.extend(_extract_list_delta(baseline, incoming))
        return merged
    if strategy == "add_messages":
        merged = list(current) if isinstance(current, list) else ([] if current is None else [current])
        for item in _extract_list_delta(baseline, incoming):
            item_id = _text(item.get("id")) if isinstance(item, dict) else None
            if item_id:
                replaced = False
                for i, existing in enumerate(merged):
                    if isinstance(existing, dict) and _text(existing.get("id")) == item_id:
                        merged[i] = item
                        replaced = True
                        break
                if not replaced:
                    merged.append(item)
            else:
                merged.append(item)
        return merged
    if strategy == "sum":
        base_num = _to_float(baseline, 0.0)
        cur_num = _to_float(current, base_num)
        in_num = _to_float(incoming, 0.0)
        res = cur_num + (in_num - base_num)
        return int(res) if res == int(res) else res
    if strategy == "min":
        if current is None:
            return incoming
        if incoming is None:
            return current
        return incoming if _to_float(incoming, float("inf")) < _to_float(current, float("inf")) else current
    if strategy == "max":
        if current is None:
            return incoming
        if incoming is None:
            return current
        return incoming if _to_float(incoming, float("-inf")) > _to_float(current, float("-inf")) else current
    if strategy in ("merge_dict", "deep_merge"):
        merged_dict = dict(current) if isinstance(current, dict) else {}
        if isinstance(incoming, dict):
            for k, v in incoming.items():
                if strategy == "deep_merge" and isinstance(merged_dict.get(k), dict) and isinstance(v, dict):
                    merged_dict[k] = _apply_reducer("deep_merge", merged_dict[k], None, v)
                else:
                    merged_dict[k] = v
        return merged_dict
    return incoming


def _merge_scoped_context(
    spec: dict[str, Any],
    target: dict[str, Any],
    baseline: dict[str, Any],
    branch: dict[str, Any],
    ignored_var_keys: set[str],
) -> None:
    reducers = _extract_state_reducers(spec)
    for map_key in ("nodeOutput", "var", "conversation"):
        branch_sub = branch.get(map_key)
        if not isinstance(branch_sub, dict):
            continue
        base_sub = baseline.get(map_key) if isinstance(baseline.get(map_key), dict) else {}
        target_sub = target.setdefault(map_key, {})
        for k, v in branch_sub.items():
            if map_key == "var" and k in ignored_var_keys and k not in base_sub:
                continue
            if k in base_sub and base_sub[k] == v:
                continue
            strategy = None if map_key == "nodeOutput" else _resolve_reducer(reducers, map_key, k)
            target_sub[k] = _apply_reducer(strategy, target_sub.get(k), base_sub.get(k), v) if strategy else v
    for k, v in branch.items():
        if k in _PATH_LOCAL_KEYS or k in ignored_var_keys or k.startswith("__") or k in (
            "nodeOutput",
            "var",
            "conversation",
            "params",
            "env",
        ):
            continue
        if baseline.get(k) != v:
            strategy = _resolve_reducer(reducers, None, k)
            target[k] = _apply_reducer(strategy, target.get(k), baseline.get(k), v) if strategy else v

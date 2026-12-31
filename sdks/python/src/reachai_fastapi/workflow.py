"""Signed ReachAI Workflow client and GraphSpec v2 fluent builder for Python."""
from __future__ import annotations

import asyncio
import hashlib
import hmac
import json
import re
import time
import uuid
from dataclasses import dataclass, field
from typing import Any, AsyncIterator
from urllib.parse import quote

from ._project_client import _ProjectClient
from .protocol import body_signature

_EXECUTION_ID_RE = re.compile(r"^[A-Za-z0-9_-]{4,96}$")


@dataclass
class WorkflowRunOptions:
    version_id: int | None = None
    message: str | None = None
    timeout_ms: int | None = None
    actor_id: str | None = None
    idempotency_key: str | None = None
    business_key: str | None = None
    callback_url: str | None = None
    callback_secret: str | None = field(default=None, repr=False)
    webhook_format: str | None = None
    conversation_id: str | None = None
    interrupt_before: list[str] | None = None
    interrupt_after: list[str] | None = None


@dataclass
class WorkflowExecutionResult:
    execution_id: str
    trace_id: str | None = None
    project_code: str | None = None
    workflow_id: str | None = None
    workflow_code: str | None = None
    version_id: int | None = None
    status: str = ""
    success: bool = False
    waiting: bool = False
    code: str | None = None
    answer: str | None = None
    structured_output: Any = None
    node_id: str | None = None
    node_type: str | None = None
    interaction_id: str | None = None
    ui_request: Any = None
    error_message: str | None = None
    idempotency_key: str | None = None
    business_key: str | None = None
    conversation_id: str | None = None
    conversation_variables: dict[str, Any] | None = None
    raw: dict[str, Any] = field(default_factory=dict)

    @property
    def is_terminal(self) -> bool:
        return self.status in ("COMPLETED", "FAILED", "CANCELLED")

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> WorkflowExecutionResult:
        conv_vars = data.get("conversationVariables")
        return cls(
            execution_id=str(data.get("executionId", "")),
            trace_id=data.get("traceId"),
            project_code=data.get("projectCode"),
            workflow_id=data.get("workflowId"),
            workflow_code=data.get("workflowCode"),
            version_id=data.get("versionId"),
            status=str(data.get("status", "")),
            success=bool(data.get("success", False)),
            waiting=bool(data.get("waiting", False)),
            code=data.get("code"),
            answer=data.get("answer"),
            structured_output=data.get("structuredOutput"),
            node_id=data.get("nodeId"),
            node_type=data.get("nodeType"),
            interaction_id=data.get("interactionId"),
            ui_request=data.get("uiRequest"),
            error_message=data.get("errorMessage"),
            idempotency_key=data.get("idempotencyKey"),
            business_key=data.get("businessKey"),
            conversation_id=data.get("conversationId"),
            conversation_variables=dict(conv_vars) if isinstance(conv_vars, dict) else None,
            raw=dict(data),
        )


@dataclass
class WorkflowStreamEvent:
    event: str
    data: dict[str, Any]
    text: str | None = None
    reasoning: str | None = None
    progress: dict[str, Any] | None = None
    result: WorkflowExecutionResult | None = None


@dataclass
class BatchItemResult:
    index: int
    success: bool
    result: WorkflowExecutionResult | None = None
    error_message: str | None = None


def verify_webhook_signature(secret: str, timestamp: str, raw_body: str | bytes, signature_header: str) -> bool:
    """Verify X-ReachAI-Webhook-Signature in constant time."""
    if not secret or not timestamp or not signature_header:
        return False
    header = signature_header.strip()
    if not header.startswith("sha256="):
        return False
    provided = header[7:].lower()
    body_text = raw_body.decode("utf-8") if isinstance(raw_body, bytes) else raw_body
    expected = hmac.new(secret.encode("utf-8"), f"{timestamp}\n{body_text}".encode("utf-8"), hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, provided)


class ReachWorkflowClient(_ProjectClient):
    """Async HMAC-signed client for driving published ReachAI Workflows from Python services."""

    def _base_path(self) -> str:
        return f"/api/project-workflows/{quote(self.project_code, safe='')}"

    def _sign_headers(self, method: str, path: str, body: bytes) -> dict[str, str]:
        timestamp = str(int(time.time() * 1000))
        nonce = str(uuid.uuid4())
        digest = hashlib.sha256(body).hexdigest()
        sig = body_signature(method, path, self.project_code, self._app_key, timestamp, nonce, body, self._app_secret)
        headers = {
            "X-ReachAI-App-Key": self._app_key,
            "X-ReachAI-Timestamp": timestamp,
            "X-ReachAI-Nonce": nonce,
            "X-ReachAI-Body-SHA256": digest,
            "X-ReachAI-Signature": sig,
        }
        if method != "GET":
            headers["Content-Type"] = "application/json"
        return headers

    @staticmethod
    def _build_run_body(workflow_code: str, inputs: dict[str, Any] | None, options: WorkflowRunOptions | None) -> dict[str, Any]:
        if not workflow_code or not workflow_code.strip():
            raise ValueError("workflow_code is required")
        opts = options or WorkflowRunOptions()
        body: dict[str, Any] = {"workflowCode": workflow_code.strip()}
        if opts.version_id is not None:
            body["versionId"] = opts.version_id
        if opts.message:
            body["message"] = opts.message.strip()
        if inputs is not None:
            body["inputs"] = inputs
        if opts.timeout_ms is not None:
            body["timeoutMs"] = opts.timeout_ms
        if opts.actor_id:
            body["actorId"] = opts.actor_id.strip()
        if opts.idempotency_key:
            body["idempotencyKey"] = opts.idempotency_key.strip()
        if opts.business_key:
            body["businessKey"] = opts.business_key.strip()
        if opts.callback_url:
            body["callbackUrl"] = opts.callback_url.strip()
        if opts.callback_secret:
            body["callbackSecret"] = opts.callback_secret.strip()
        if opts.webhook_format:
            body["webhookFormat"] = opts.webhook_format.strip()
        if opts.conversation_id:
            body["conversationId"] = opts.conversation_id.strip()
        if opts.interrupt_before:
            body["interruptBefore"] = [str(n).strip() for n in opts.interrupt_before if str(n).strip()]
        if opts.interrupt_after:
            body["interruptAfter"] = [str(n).strip() for n in opts.interrupt_after if str(n).strip()]
        return body

    async def _request_json(self, method: str, suffix: str, payload: dict[str, Any] | None = None) -> Any:
        path = self._base_path() + suffix
        raw = b"" if method == "GET" else json.dumps(payload or {}, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        headers = self._sign_headers(method, path, raw)
        response = await self.http.request(
            method, self.registry_url + path, headers=headers, content=raw if method != "GET" else None
        )
        response.raise_for_status()
        envelope = response.json()
        if not isinstance(envelope, dict) or envelope.get("code") != 200 or "data" not in envelope:
            msg = envelope.get("message", "workflow request failed") if isinstance(envelope, dict) else "invalid response"
            raise RuntimeError(f"ReachAI workflow request failed: {msg}")
        return envelope["data"]

    async def run(
        self,
        workflow_code: str,
        inputs: dict[str, Any] | None = None,
        options: WorkflowRunOptions | None = None,
    ) -> WorkflowExecutionResult:
        data = await self._request_json("POST", "/run", self._build_run_body(workflow_code, inputs, options))
        return WorkflowExecutionResult.from_dict(data)

    async def start(
        self,
        workflow_code: str,
        inputs: dict[str, Any] | None = None,
        options: WorkflowRunOptions | None = None,
    ) -> WorkflowExecutionResult:
        data = await self._request_json("POST", "/start", self._build_run_body(workflow_code, inputs, options))
        return WorkflowExecutionResult.from_dict(data)

    async def stream(
        self,
        workflow_code: str,
        inputs: dict[str, Any] | None = None,
        options: WorkflowRunOptions | None = None,
    ) -> AsyncIterator[WorkflowStreamEvent]:
        path = self._base_path() + "/stream"
        raw = json.dumps(self._build_run_body(workflow_code, inputs, options), ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        headers = self._sign_headers("POST", path, raw)
        headers["Accept"] = "text/event-stream"
        async with self.http.stream("POST", self.registry_url + path, headers=headers, content=raw) as response:
            response.raise_for_status()
            event_name = "message"
            data_lines: list[str] = []
            async for line in response.aiter_lines():
                if not line:
                    if data_lines:
                        yield self._parse_sse(event_name, "\n".join(data_lines))
                        data_lines.clear()
                    event_name = "message"
                    continue
                if line.startswith(":"):
                    continue
                if line.startswith("event:"):
                    event_name = line[6:].strip()
                elif line.startswith("data:"):
                    piece = line[5:]
                    data_lines.append(piece[1:] if piece.startswith(" ") else piece)
            if data_lines:
                yield self._parse_sse(event_name, "\n".join(data_lines))

    @staticmethod
    def _parse_sse(event_name: str, raw_data: str) -> WorkflowStreamEvent:
        parsed = json.loads(raw_data) if raw_data.strip() else {}
        if not isinstance(parsed, dict):
            parsed = {"raw": parsed}
        text = parsed.get("text") if event_name in ("message.delta", "node.output.delta") else None
        reasoning = parsed.get("text") if event_name == "node.reasoning.delta" else None
        progress = dict(parsed) if event_name == "node.progress" else None
        result = (
            WorkflowExecutionResult.from_dict(parsed)
            if event_name in ("execution.completed", "execution.waiting", "execution.cancelled", "execution.failed")
            else None
        )
        return WorkflowStreamEvent(
            event=event_name,
            data=parsed,
            text=text,
            reasoning=reasoning,
            progress=progress,
            result=result,
        )

    async def get(self, execution_id: str) -> WorkflowExecutionResult:
        if not _EXECUTION_ID_RE.fullmatch(execution_id):
            raise ValueError("invalid execution_id")
        data = await self._request_json("GET", f"/executions/{execution_id}")
        return WorkflowExecutionResult.from_dict(data)

    async def list_by_business_key(self, business_key: str, limit: int = 20) -> list[WorkflowExecutionResult]:
        if not business_key or not business_key.strip():
            raise ValueError("business_key is required")
        data = await self._request_json(
            "POST", "/executions/query", {"businessKey": business_key.strip(), "limit": max(1, min(100, limit))}
        )
        items = data.get("items", []) if isinstance(data, dict) else []
        return [WorkflowExecutionResult.from_dict(item) for item in items if isinstance(item, dict)]

    async def get_trace(self, execution_id: str) -> dict[str, Any]:
        if not _EXECUTION_ID_RE.fullmatch(execution_id):
            raise ValueError("invalid execution_id")
        data = await self._request_json("GET", f"/executions/{execution_id}/trace")
        return data if isinstance(data, dict) else {}

    async def list_checkpoints(self, execution_id: str) -> list[dict[str, Any]]:
        if not _EXECUTION_ID_RE.fullmatch(execution_id):
            raise ValueError("invalid execution_id")
        data = await self._request_json("GET", f"/executions/{execution_id}/checkpoints")
        items = data.get("items") if isinstance(data, dict) else None
        if not isinstance(items, list) or any(not isinstance(item, dict) for item in items):
            raise RuntimeError("Expected workflow items")
        return items

    async def get_checkpoint(self, execution_id: str, checkpoint_id: str) -> dict[str, Any]:
        if not _EXECUTION_ID_RE.fullmatch(execution_id) or not _EXECUTION_ID_RE.fullmatch(checkpoint_id):
            raise ValueError("invalid execution_id or checkpoint_id")
        data = await self._request_json("GET", f"/executions/{execution_id}/checkpoints/{checkpoint_id}")
        return data if isinstance(data, dict) else {}

    async def update_state(
        self,
        execution_id: str,
        *,
        checkpoint_id: str | None = None,
        as_node: str | None = None,
        resume_node_id: str | None = None,
        actor_id: str | None = None,
        values: dict[str, Any] | None = None,
        conversation_variables: dict[str, Any] | None = None,
        node_outputs: dict[str, Any] | None = None,
        fork_and_run: bool = False,
        allow_side_effect_replay: bool = False,
        interrupt_before: list[str] | None = None,
        interrupt_after: list[str] | None = None,
    ) -> dict[str, Any]:
        if not _EXECUTION_ID_RE.fullmatch(execution_id):
            raise ValueError("invalid execution_id")
        body: dict[str, Any] = {
            "forkAndRun": bool(fork_and_run),
            "allowSideEffectReplay": bool(allow_side_effect_replay),
        }
        if checkpoint_id:
            body["checkpointId"] = checkpoint_id
        if as_node:
            body["asNode"] = as_node
        if resume_node_id:
            body["resumeNodeId"] = resume_node_id
        if actor_id:
            body["actorId"] = actor_id
        if values is not None:
            body["values"] = dict(values)
        if conversation_variables is not None:
            body["conversationVariables"] = dict(conversation_variables)
        if node_outputs is not None:
            body["nodeOutputs"] = dict(node_outputs)
        if interrupt_before:
            body["interruptBefore"] = list(interrupt_before)
        if interrupt_after:
            body["interruptAfter"] = list(interrupt_after)
        data = await self._request_json("POST", f"/executions/{execution_id}/state", body)
        result = dict(data) if isinstance(data, dict) else {}
        if isinstance(result.get("forkedExecution"), dict):
            result["forked_execution"] = WorkflowExecutionResult.from_dict(result["forkedExecution"])
        return result

    async def recover(
        self,
        execution_id: str,
        *,
        checkpoint_id: str | None = None,
        actor_id: str | None = None,
        allow_side_effect_replay: bool = False,
        interrupt_before: list[str] | None = None,
        interrupt_after: list[str] | None = None,
    ) -> WorkflowExecutionResult:
        if not _EXECUTION_ID_RE.fullmatch(execution_id):
            raise ValueError("invalid execution_id")
        body: dict[str, Any] = {"allowSideEffectReplay": bool(allow_side_effect_replay)}
        if checkpoint_id:
            body["checkpointId"] = checkpoint_id
        if actor_id:
            body["actorId"] = actor_id
        if interrupt_before:
            body["interruptBefore"] = list(interrupt_before)
        if interrupt_after:
            body["interruptAfter"] = list(interrupt_after)
        data = await self._request_json("POST", f"/executions/{execution_id}/recover", body)
        return WorkflowExecutionResult.from_dict(data)

    async def submit_feedback(
        self,
        execution_id: str,
        key: str,
        *,
        score: float | None = None,
        value: str | None = None,
        comment: str | None = None,
        source: str | None = None,
        actor_id: str | None = None,
        correction: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        if not _EXECUTION_ID_RE.fullmatch(execution_id):
            raise ValueError("invalid execution_id")
        if not key or not key.strip():
            raise ValueError("feedback key is required")
        body: dict[str, Any] = {"key": key.strip()}
        if score is not None:
            body["score"] = float(score)
        if value is not None:
            body["value"] = value
        if comment is not None:
            body["comment"] = comment
        if source is not None:
            body["source"] = source
        if actor_id is not None:
            body["actorId"] = actor_id
        if correction is not None:
            body["correction"] = dict(correction)
        data = await self._request_json("POST", f"/executions/{execution_id}/feedback", body)
        return data if isinstance(data, dict) else {}

    async def list_feedback(self, execution_id: str) -> list[dict[str, Any]]:
        if not _EXECUTION_ID_RE.fullmatch(execution_id):
            raise ValueError("invalid execution_id")
        data = await self._request_json("GET", f"/executions/{execution_id}/feedback")
        items = data.get("items") if isinstance(data, dict) else None
        if not isinstance(items, list) or any(not isinstance(item, dict) for item in items):
            raise RuntimeError("Expected workflow items")
        return items

    async def append_client_spans(self, execution_id: str, spans: list[dict[str, Any]]) -> dict[str, Any]:
        if not _EXECUTION_ID_RE.fullmatch(execution_id):
            raise ValueError("invalid execution_id")
        if not spans or len(spans) > 64:
            raise ValueError("spans must contain 1..64 items")
        data = await self._request_json("POST", f"/executions/{execution_id}/spans", {"spans": list(spans)})
        return data if isinstance(data, dict) else {}

    async def signal(
        self,
        execution_id: str,
        action: str = "submit",
        values: dict[str, Any] | None = None,
        message: str | None = None,
        idempotency_key: str | None = None,
        actor_id: str | None = None,
    ) -> WorkflowExecutionResult:
        if not _EXECUTION_ID_RE.fullmatch(execution_id):
            raise ValueError("invalid execution_id")
        body: dict[str, Any] = {"action": action}
        if values is not None:
            body["values"] = values
        if message:
            body["message"] = message
        if idempotency_key:
            body["idempotencyKey"] = idempotency_key
        if actor_id:
            body["actorId"] = actor_id
        data = await self._request_json("POST", f"/executions/{execution_id}/signal", body)
        return WorkflowExecutionResult.from_dict(data)

    async def approve(
        self, execution_id: str, values: dict[str, Any] | None = None, message: str | None = None,
        idempotency_key: str | None = None, actor_id: str | None = None,
    ) -> WorkflowExecutionResult:
        return await self.signal(execution_id, "approved", values, message, idempotency_key, actor_id)

    async def reject(
        self, execution_id: str, values: dict[str, Any] | None = None, message: str | None = None,
        idempotency_key: str | None = None, actor_id: str | None = None,
    ) -> WorkflowExecutionResult:
        return await self.signal(execution_id, "rejected", values, message, idempotency_key, actor_id)

    async def cancel(self, execution_id: str) -> WorkflowExecutionResult:
        if not _EXECUTION_ID_RE.fullmatch(execution_id):
            raise ValueError("invalid execution_id")
        data = await self._request_json("POST", f"/executions/{execution_id}/cancel", {})
        return WorkflowExecutionResult.from_dict(data)

    async def await_completion(
        self, execution_id: str, poll_interval_sec: float = 0.5, timeout_sec: float = 120.0
    ) -> WorkflowExecutionResult:
        deadline = time.monotonic() + max(0.05, timeout_sec)
        interval = max(0.02, poll_interval_sec)
        while True:
            current = await self.get(execution_id)
            if current.is_terminal or current.waiting:
                return current
            if time.monotonic() >= deadline:
                raise TimeoutError(f"Workflow execution {execution_id} did not finish within {timeout_sec}s")
            await asyncio.sleep(interval)

    async def run_batch(
        self,
        workflow_code: str,
        batch_inputs: list[dict[str, Any]],
        max_concurrency: int = 4,
        base_options: WorkflowRunOptions | None = None,
    ) -> list[BatchItemResult]:
        if not batch_inputs:
            return []
        sem = asyncio.Semaphore(max(1, min(16, max_concurrency)))

        async def _run_one(index: int, item_input: dict[str, Any]) -> BatchItemResult:
            opts = WorkflowRunOptions(
                version_id=base_options.version_id if base_options else None,
                message=base_options.message if base_options else None,
                timeout_ms=base_options.timeout_ms if base_options else None,
                actor_id=base_options.actor_id if base_options else None,
                idempotency_key=f"{base_options.idempotency_key}#{index}" if base_options and base_options.idempotency_key else None,
                business_key=f"{base_options.business_key}#{index}" if base_options and base_options.business_key else None,
                callback_url=base_options.callback_url if base_options else None,
                callback_secret=base_options.callback_secret if base_options else None,
                webhook_format=base_options.webhook_format if base_options else None,
                conversation_id=base_options.conversation_id if base_options else None,
                interrupt_before=list(base_options.interrupt_before) if base_options and base_options.interrupt_before else None,
                interrupt_after=list(base_options.interrupt_after) if base_options and base_options.interrupt_after else None,
            )
            async with sem:
                try:
                    res = await self.run(workflow_code, item_input, opts)
                    return BatchItemResult(index=index, success=res.success, result=res, error_message=res.error_message)
                except Exception as exc:
                    return BatchItemResult(index=index, success=False, result=None, error_message=str(exc))

        return list(await asyncio.gather(*(_run_one(i, item) for i, item in enumerate(batch_inputs))))


_UNSET = object()


def _normalize_condition_groups(raw_items: list[dict[str, Any]] | None) -> list[dict[str, Any]]:
    if not raw_items:
        return []
    groups: list[dict[str, Any]] = []
    for idx, item in enumerate(raw_items):
        if not isinstance(item, dict) or not isinstance(item.get("conditions"), list):
            raise ValueError("Expected condition_groups")
        gid = str(item.get("id") or f"branch_{idx + 1}").strip()
        groups.append({
            "id": gid,
            "label": str(item.get("label") or gid).strip(),
            "logic": str(item.get("logic") or "AND").strip().upper(),
            "conditions": list(item["conditions"]),
        })
    return groups


_VARIABLE_RESERVED = frozenset({
    "input", "message", "params", "sys", "env", "conversation", "nodeOutput", "lastOutput",
    "previousOutput", "route", "lastRoute", "var",
})
_VARIABLE_OPERATORS = frozenset({
    "set", "clear", "append", "extend", "increment", "decrement", "multiply", "divide",
})


def _variable_target(raw: Any) -> str:
    if not isinstance(raw, str):
        raise ValueError("VARIABLE_ASSIGN target must be a string")
    target = raw.strip().removeprefix("$.")
    root = "conversation." if target.startswith("conversation.") else "var."
    path = target.removeprefix(root)
    for part in path.split("."):
        if not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", part) or part.startswith("__") or part in _VARIABLE_RESERVED:
            raise ValueError(f"Invalid VARIABLE_ASSIGN target: {target}")
    return root + path


_RETIRED_NODE_FIELDS = {
    "TEMPLATE": ("content",),
    "VARIABLE_AGGREGATOR": ("mode",),
    "IF_ELSE": ("groups", "cases", "conditions"),
    "PARAMETER_EXTRACT": ("parameters", "mode", "input"),
    "INTENT_CLASSIFIER": ("categories", "input"),
    "DOCUMENT_EXTRACT": ("source",),
    "KNOWLEDGE_RETRIEVAL": ("knowledgeBaseCode", "minScore"),
    "KNOWLEDGE_WRITE": ("title", "content", "writeMode", "mode", "tags"),
    "HUMAN_APPROVAL": ("assigneeMode", "approvers", "approverUserIds", "approverRoleCodes", "timeoutAction"),
}


def _invalid_node_field(node_type: str, cfg: dict[str, Any]) -> str | None:
    for key in _RETIRED_NODE_FIELDS.get(node_type, ()):
        if key in cfg:
            return key
    if node_type == "PARAMETER_EXTRACT" and cfg.get("extractMode") not in ("expression", "llm"):
        return "extractMode"
    if node_type == "DOCUMENT_EXTRACT" and (
            not isinstance(cfg.get("sourceExpression"), str) or not cfg["sourceExpression"].strip()):
        return "sourceExpression"
    if node_type == "CODE" and "language" in cfg and (
            not isinstance(cfg["language"], str) or cfg["language"].strip().lower() not in ("javascript", "python", "expression")):
        return "language"
    if node_type == "KNOWLEDGE_RETRIEVAL":
        codes = cfg.get("knowledgeBaseCodes")
        if not isinstance(codes, list) or not codes or any(not isinstance(c, str) or not c.strip() for c in codes):
            return "knowledgeBaseCodes"
        value = cfg.get("similarityThreshold")
        if value is not None and (type(value) not in (int, float) or not 0 <= value <= 1):
            return "similarityThreshold"
    return None


def _validate_node_fields(node_type: str, cfg: dict[str, Any]) -> None:
    if field := _invalid_node_field(node_type, cfg):
        hint = " Use knowledge_base_codes and similarity_threshold." if node_type == "KNOWLEDGE_RETRIEVAL" else ""
        raise ValueError(f"{node_type} invalid config.{field}.{hint}")


def _validate_variable_assign(config: Any) -> None:
    """Validate both SDK-authored nodes and raw JSON before executing any step."""
    if not isinstance(config, dict):
        raise ValueError("VARIABLE_ASSIGN requires a config object")
    assignments = config.get("assignments", {})
    operations = config.get("operations", [])
    if not isinstance(assignments, dict) or not isinstance(operations, list):
        raise ValueError("VARIABLE_ASSIGN requires an assignments object or operations array")
    if bool(assignments) == bool(operations):
        raise ValueError("VARIABLE_ASSIGN requires exactly one non-empty assignments or operations")
    if len({_variable_target(key) for key in assignments}) != len(assignments):
        raise ValueError("Repeated VARIABLE_ASSIGN target requires operations")
    for step in operations:
        if not isinstance(step, dict):
            raise ValueError("Invalid VARIABLE_ASSIGN operation")
        _variable_target(step.get("target"))
        operator = step.get("operator", "set")
        if not isinstance(operator, str) or operator.strip().lower() not in _VARIABLE_OPERATORS:
            raise ValueError(f"Invalid VARIABLE_ASSIGN operator: {operator}")


class ReachGraph:
    """Fluent GraphSpec v2 builder for authoring ReachAI Workflows in Python."""

    def __init__(self, code: str, name: str | None = None, description: str | None = None) -> None:
        self.workflow_code = code
        self.name = name or code
        self.description = description or ""
        self._source_revision = 1
        self._entry_node_id: str | None = None
        self._exit_node_ids: list[str] = []
        self._input_fields: list[dict[str, Any]] = []
        self._explicit_input_schema: dict[str, Any] | None = None
        self._state_reducers: dict[str, str] = {}
        self._env: dict[str, Any] = {}
        self._conversation_variables: list[dict[str, Any]] = []
        self._nodes: list[dict[str, Any]] = []
        self._edges: list[dict[str, Any]] = []

    @classmethod
    def workflow(cls, code: str, name: str | None = None, description: str | None = None) -> ReachGraph:
        return cls(code, name, description)

    def revision(self, source_revision: int) -> ReachGraph:
        if type(source_revision) is not int or not 0 < source_revision <= 2**63 - 1:
            raise ValueError("source_revision must be a positive integer")
        self._source_revision = source_revision
        return self

    def entry(self, node_id: str) -> ReachGraph:
        self._entry_node_id = node_id
        return self

    def exits(self, *node_ids: str) -> ReachGraph:
        self._exit_node_ids = [nid for nid in node_ids if nid]
        return self

    def env(self, key: str, value: Any) -> ReachGraph:
        self._env[key] = value
        return self

    def input_schema(self, schema: dict[str, Any]) -> ReachGraph:
        self._explicit_input_schema = dict(schema)
        return self

    def input_field(
        self,
        name: str,
        field_type: str = "string",
        required: bool = True,
        description: str | None = None,
        default_value: Any = _UNSET,
    ) -> ReachGraph:
        field_def: dict[str, Any] = {"name": name, "type": field_type, "required": required}
        if description:
            field_def["description"] = description
        if default_value is not _UNSET and default_value is not None:
            field_def["default"] = default_value
        self._input_fields.append(field_def)
        return self

    def conversation_var(
        self,
        name: str,
        var_type: str = "string",
        default_value: Any = _UNSET,
        description: str | None = None,
    ) -> ReachGraph:
        var_name = name.strip()
        if not var_name:
            raise ValueError("conversation variable name is required")
        item: dict[str, Any] = {"name": var_name, "type": var_type or "string"}
        if default_value is not _UNSET and default_value is not None:
            item["defaultValue"] = default_value
        if description and description.strip():
            item["description"] = description.strip()
        for idx, existing in enumerate(self._conversation_variables):
            if existing.get("name") == var_name:
                self._conversation_variables[idx] = item
                return self
        self._conversation_variables.append(item)
        return self

    def _add_node(
        self,
        node_id: str,
        node_type: str,
        config: dict[str, Any],
        name: str | None = None,
        ref: dict[str, Any] | None = None,
    ) -> ReachGraph:
        _validate_node_fields(node_type, config)
        if self._entry_node_id is None:
            self._entry_node_id = node_id
        node: dict[str, Any] = {"id": node_id, "type": node_type, "name": name or node_id, "config": config}
        if ref:
            node["ref"] = ref
        self._nodes.append(node)
        return self

    def node(
        self,
        node_id: str,
        node_type: str,
        config: dict[str, Any] | None = None,
        *,
        name: str | None = None,
        ref: dict[str, Any] | None = None,
    ) -> ReachGraph:
        return self._add_node(node_id, node_type.strip().upper(), dict(config) if config else {}, name=name, ref=ref)

    def _require_current_node(self) -> dict[str, Any]:
        if not self._nodes:
            raise RuntimeError("No current node. Call a node builder method first.")
        return self._nodes[-1]

    def node_name(self, name: str) -> ReachGraph:
        node = self._require_current_node()
        if name and name.strip():
            node["name"] = name.strip()
        return self

    def node_description(self, description: str) -> ReachGraph:
        node = self._require_current_node()
        if description and description.strip():
            node["description"] = description.strip()
        return self

    def output_alias(self, alias: str) -> ReachGraph:
        node = self._require_current_node()
        if alias and alias.strip():
            node["config"]["outputAlias"] = alias.strip()
        return self

    def config(self, key: str, value: Any) -> ReachGraph:
        if not key or not key.strip():
            raise ValueError("config key is required")
        node = self._require_current_node()
        _validate_node_fields(node["type"], {**node["config"], key.strip(): value})
        node["config"][key.strip()] = value
        return self

    def retry(self, max_attempts: int = 2, backoff_ms: int = 500) -> ReachGraph:
        node = self._require_current_node()
        node["retry"] = {
            "enabled": True,
            "maxAttempts": int(max_attempts),
            "backoffMs": int(backoff_ms),
        }
        return self

    def timeout_ms(self, timeout_ms: int) -> ReachGraph:
        node = self._require_current_node()
        policy = dict(node.get("errorPolicy") or {})
        policy["timeoutMs"] = int(timeout_ms)
        node["errorPolicy"] = policy
        return self

    def error_policy(
        self,
        strategy: str,
        fallback_node_id: str | None = None,
        default_output: dict[str, Any] | None = None,
    ) -> ReachGraph:
        if not strategy or not strategy.strip():
            raise ValueError("error_policy strategy is required")
        node = self._require_current_node()
        policy = dict(node.get("errorPolicy") or {})
        policy["strategy"] = strategy.strip().upper()
        if fallback_node_id and fallback_node_id.strip():
            policy["fallbackNodeId"] = fallback_node_id.strip()
        if default_output is not None:
            policy["defaultOutput"] = dict(default_output)
        node["errorPolicy"] = policy
        return self

    def error_continue(self, default_output: dict[str, Any] | None = None) -> ReachGraph:
        return self.error_policy("CONTINUE", default_output=default_output if default_output is not None else {})

    def error_fallback(self, fallback_node_id: str) -> ReachGraph:
        if not fallback_node_id or not fallback_node_id.strip():
            raise ValueError("fallback_node_id is required")
        return self.error_policy("FALLBACK", fallback_node_id=fallback_node_id.strip())

    def file_input(
        self,
        node_id: str,
        source_expression: str = "params.file",
        *,
        output_alias: str | None = None,
        name: str | None = None,
        **extra_config: Any,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"sourceExpression": source_expression or "params.file"}
        for key, val in extra_config.items():
            if val is not None:
                cfg[key] = val
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "FILE_INPUT", cfg, name=name)

    def file_output(
        self,
        node_id: str,
        file_name: str = "report.txt",
        source_expression: str = "lastOutput",
        *,
        output_alias: str | None = None,
        name: str | None = None,
        **extra_config: Any,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "fileName": file_name or "report.txt",
            "sourceExpression": source_expression or "lastOutput",
        }
        for key, val in extra_config.items():
            if val is not None:
                cfg[key] = val
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "FILE_OUTPUT", cfg, name=name)

    def user_input(
        self,
        node_id: str,
        fields: list[dict[str, Any]] | None = None,
        output_alias: str = "params",
        *,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "outputAlias": output_alias or "params",
            "fields": list(fields) if fields else [],
        }
        return self._add_node(node_id, "USER_INPUT", cfg, name=name)

    def llm(
        self,
        node_id: str,
        user_prompt: str = "{{ input }}",
        *,
        system_prompt: str | None = None,
        model_instance_id: str | None = None,
        vision_inputs: list[str] | None = None,
        output_schema: list[dict[str, Any]] | None = None,
        structured_output: bool | None = None,
        strict_json_schema: bool = False,
        schema_repair_retries: int | None = None,
        stream_reasoning: bool | None = None,
        memory_enabled: bool | None = None,
        memory_window_size: int | None = None,
        prompt_template_mode: str | None = None,
        messages: list[dict[str, Any]] | None = None,
        output_alias: str | None = None,
        context_variables: list[str] | None = None,
        agent_tools: list[str | dict[str, Any]] | None = None,
        max_tool_iterations: int | None = None,
        model_params: dict[str, Any] | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        ordered = [{"role": "system", "content": system_prompt}] if system_prompt else []
        ordered.append({"role": "user", "content": user_prompt})
        cfg: dict[str, Any] = {"messages": ordered}
        if model_instance_id:
            cfg["modelInstanceId"] = model_instance_id
        if vision_inputs:
            cfg["visionEnabled"] = True
            cfg["visionInputs"] = list(vision_inputs)
        if output_schema:
            cfg["outputFormat"] = "json"
            cfg["structuredOutput"] = True
            cfg["strictJsonSchema"] = bool(strict_json_schema)
            cfg["outputSchema"] = list(output_schema)
        elif structured_output is not None:
            cfg["structuredOutput"] = structured_output
            if structured_output:
                cfg["outputFormat"] = "json"
                cfg["strictJsonSchema"] = bool(strict_json_schema)
            elif strict_json_schema:
                cfg["strictJsonSchema"] = True
        if schema_repair_retries is not None:
            cfg["schemaRepairRetries"] = max(0, min(2, int(schema_repair_retries)))
        if stream_reasoning is not None:
            cfg["streamReasoning"] = bool(stream_reasoning)
        if memory_enabled is not None:
            cfg["memoryEnabled"] = bool(memory_enabled)
        if memory_enabled is not False and memory_window_size is not None:
            cfg["memoryWindowSize"] = max(1, min(20, int(memory_window_size)))
        if prompt_template_mode:
            cfg["promptTemplateMode"] = "simple" if prompt_template_mode.strip().lower() == "simple" else "messages"
        if messages:
            cfg["messages"] = [dict(m) for m in messages if isinstance(m, dict)]
            if "promptTemplateMode" not in cfg:
                cfg["promptTemplateMode"] = "messages"
        if output_alias:
            cfg["outputAlias"] = output_alias
        if context_variables:
            cfg["contextVariables"] = list(context_variables)
        if agent_tools:
            cfg["agentTools"] = list(agent_tools)
            if max_tool_iterations is not None:
                cfg["maxToolIterations"] = max_tool_iterations
        if model_params:
            cfg["modelParams"] = dict(model_params)
        return self._add_node(node_id, "LLM", cfg, name=name)

    def retrieve(
        self,
        node_id: str,
        knowledge_base_codes: list[str] | str,
        query: str = "{{ input }}",
        top_k: int | None = None,
        *,
        similarity_threshold: float | None = None,
        search_mode: str | None = None,
        rerank_enabled: bool | None = None,
        evidence_policy: str | None = None,
        metadata_filters: list[dict[str, Any]] | None = None,
        metadata_filter_logic: str | None = None,
        context_window_chunks: int | None = None,
        query_rewrite_enabled: bool | None = None,
        max_rewrite_queries: int | None = None,
        query_rewrite_model_instance_id: str | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        requested = [knowledge_base_codes] if isinstance(knowledge_base_codes, str) else knowledge_base_codes
        if not isinstance(requested, list) or not requested or any(not isinstance(c, str) or not c.strip() for c in requested):
            raise ValueError("Expected knowledge_base_codes")
        codes = [c.strip() for c in requested]
        cfg: dict[str, Any] = {"knowledgeBaseCodes": codes, "query": query}
        if top_k is not None:
            cfg["topK"] = top_k
        if similarity_threshold is not None:
            cfg["similarityThreshold"] = similarity_threshold
        if search_mode:
            cfg["searchMode"] = search_mode
        if rerank_enabled is not None:
            cfg["rerankEnabled"] = rerank_enabled
        policy = "REQUIRED" if evidence_policy is None else evidence_policy.upper()
        if policy not in ("REQUIRED", "OPTIONAL"):
            raise ValueError("evidence_policy must be REQUIRED or OPTIONAL")
        cfg["evidencePolicy"] = policy
        if metadata_filters:
            cfg["metadataFilters"] = list(metadata_filters)
        if metadata_filter_logic:
            cfg["metadataFilterLogic"] = metadata_filter_logic.upper()
        if context_window_chunks is not None:
            if context_window_chunks < 0 or context_window_chunks > 3:
                raise ValueError("context_window_chunks must be between 0 and 3")
            cfg["contextWindowChunks"] = int(context_window_chunks)
        if query_rewrite_enabled is not None:
            cfg["queryRewriteEnabled"] = bool(query_rewrite_enabled)
        if max_rewrite_queries is not None:
            if max_rewrite_queries < 1 or max_rewrite_queries > 4:
                raise ValueError("max_rewrite_queries must be between 1 and 4")
            cfg["maxRewriteQueries"] = int(max_rewrite_queries)
        if query_rewrite_model_instance_id and query_rewrite_model_instance_id.strip():
            cfg["queryRewriteModelInstanceId"] = query_rewrite_model_instance_id.strip()
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "KNOWLEDGE_RETRIEVAL", cfg, name=name)

    def knowledge_write(
        self,
        node_id: str,
        knowledge_base_code: str,
        title: str = "工作流写入",
        content: str = "lastOutput",
        *,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "knowledgeBaseCode": knowledge_base_code,
            "titleExpression": title,
            "contentExpression": content,
        }
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "KNOWLEDGE_WRITE", cfg, name=name)

    def tool(
        self,
        node_id: str,
        capability_name: str,
        input_mapping: dict[str, Any] | None = None,
        name: str | None = None,
        *,
        credential_ref: str | None = None,
        output_alias: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"inputMapping": dict(input_mapping or {})}
        cap = capability_name.strip()
        ref: dict[str, Any] = {"kind": "TOOL", "name": cap}
        if "." in cap or ":" in cap:
            ref["qualifiedName"] = cap
        if credential_ref:
            cfg["credentialRef"] = credential_ref
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "TOOL", cfg, name=name, ref=ref)

    def http_request(
        self,
        node_id: str,
        method: str,
        url: str,
        headers: dict[str, str] | None = None,
        body: Any = None,
        name: str | None = None,
        *,
        query_params: dict[str, str] | None = None,
        body_type: str | None = None,
        timeout_ms: int | None = None,
        credential_ref: str | None = None,
        retry_allow_non_idempotent: bool | None = None,
        output_alias: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"method": method.upper(), "url": url}
        if query_params:
            cfg["queryParams"] = dict(query_params)
        if headers:
            cfg["headers"] = dict(headers)
        if body_type:
            cfg["bodyType"] = body_type.lower()
        elif body is not None:
            cfg["bodyType"] = "json"
        if body is not None:
            cfg["body"] = body
        if timeout_ms is not None:
            cfg["timeoutMs"] = timeout_ms
        if credential_ref:
            cfg["credentialRef"] = credential_ref
        if retry_allow_non_idempotent is not None:
            cfg["retryAllowNonIdempotent"] = retry_allow_non_idempotent
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "HTTP_REQUEST", cfg, name=name)

    def mcp_call(
        self,
        node_id: str,
        server_url: str,
        tool_name: str,
        input_mapping: dict[str, Any] | None = None,
        *,
        server_ref: str | None = None,
        headers: dict[str, str] | None = None,
        timeout_ms: int | None = None,
        credential_ref: str | None = None,
        retry_allow_non_idempotent: bool | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "serverUrl": server_url,
            "toolName": tool_name,
            "inputMapping": dict(input_mapping or {}),
        }
        if server_ref:
            cfg["serverRef"] = server_ref
        if headers:
            cfg["headers"] = dict(headers)
        if timeout_ms is not None:
            cfg["timeoutMs"] = timeout_ms
        if credential_ref:
            cfg["credentialRef"] = credential_ref
        if retry_allow_non_idempotent is not None:
            cfg["retryAllowNonIdempotent"] = retry_allow_non_idempotent
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "MCP_CALL", cfg, name=name)

    def document_extract(
        self,
        node_id: str,
        source_expression: str,
        format: str = "text",
        fields: list[dict[str, Any]] | None = None,
        name: str | None = None,
        *,
        max_chars: int | None = None,
        output_alias: str | None = None,
    ) -> ReachGraph:
        if not source_expression or not source_expression.strip():
            raise ValueError("Expected source_expression")
        cfg: dict[str, Any] = {"sourceExpression": source_expression, "format": format}
        if fields:
            cfg["fields"] = list(fields)
        if max_chars is not None:
            cfg["maxChars"] = max_chars
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "DOCUMENT_EXTRACT", cfg, name=name)

    def parameter_extract(
        self,
        node_id: str,
        fields: list[dict[str, Any]] | None = None,
        extract_mode: str = "expression",
        input_expression: str = "input",
        *,
        model_instance_id: str | None = None,
        system_prompt: str | None = None,
        user_prompt: str | None = None,
        model_params: dict[str, Any] | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "extractMode": extract_mode.lower(),
            "inputExpression": input_expression,
            "fields": list(fields) if fields else [],
        }
        if model_instance_id:
            cfg["modelInstanceId"] = model_instance_id
        if system_prompt:
            cfg["systemPrompt"] = system_prompt
        if user_prompt:
            cfg["userPrompt"] = user_prompt
        if model_params:
            cfg["modelParams"] = dict(model_params)
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "PARAMETER_EXTRACT", cfg, name=name)

    def intent_classifier(
        self,
        node_id: str,
        classes: list[dict[str, Any]] | None = None,
        strategy: str = "KEYWORD",
        input_expression: str = "input",
        default_route: str = "else",
        *,
        model_instance_id: str | None = None,
        confidence_threshold: float | None = None,
        llm_prompt: str | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "strategy": strategy.upper(),
            "inputExpression": input_expression,
            "classes": list(classes) if classes else [],
            "defaultRoute": default_route,
        }
        if model_instance_id:
            cfg["modelInstanceId"] = model_instance_id
        if confidence_threshold is not None:
            cfg["confidenceThreshold"] = confidence_threshold
        if llm_prompt:
            cfg["llmPrompt"] = llm_prompt
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "INTENT_CLASSIFIER", cfg, name=name)

    def if_else(
        self,
        node_id: str,
        condition_groups: list[dict[str, Any]] | None = None,
        default_route: str = "else",
        name: str | None = None,
        *,
        output_alias: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "conditionGroups": _normalize_condition_groups(condition_groups),
            "defaultRoute": default_route,
        }
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "IF_ELSE", cfg, name=name)

    def variable_assign(
        self,
        node_id: str,
        assignments: dict[str, Any] | None = None,
        operations: list[dict[str, Any]] | None = None,
        name: str | None = None,
        *,
        output_alias: str | None = None,
    ) -> ReachGraph:
        """Use assignments for snapshot writes, or operations for ordered writes including set."""
        cfg: dict[str, Any] = {}
        _validate_variable_assign({
            "assignments": {} if assignments is None else assignments,
            "operations": [] if operations is None else operations,
        })
        if assignments:
            cfg["assignments"] = dict(assignments)
        if operations:
            cfg["operations"] = list(operations)
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "VARIABLE_ASSIGN", cfg, name=name)

    def variable_aggregator(
        self,
        node_id: str,
        items: list[dict[str, Any]] | None = None,
        aggregate_mode: str = "object",
        *,
        template: str | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "aggregateMode": aggregate_mode.lower(),
            "items": list(items) if items else [],
        }
        if template:
            cfg["template"] = template
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "VARIABLE_AGGREGATOR", cfg, name=name)

    def template(
        self,
        node_id: str,
        template: str,
        name: str | None = None,
        *,
        output_alias: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"template": template}
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "TEMPLATE", cfg, name=name)

    def code(
        self,
        node_id: str,
        code: str = "",
        language: str = "javascript",
        *,
        name: str | None = None,
        inputs: dict[str, str] | None = None,
        outputs: dict[str, Any] | None = None,
        timeout_ms: int | None = None,
        output_alias: str | None = None,
    ) -> ReachGraph:
        norm_lang = language.strip().lower()
        if norm_lang not in ("javascript", "python", "expression"):
            raise ValueError("Invalid CODE language")
        cfg: dict[str, Any] = {"language": norm_lang}
        if code or norm_lang != "expression":
            cfg["code"] = code
        if inputs is not None:
            cfg["inputs"] = dict(inputs)
        if outputs is not None:
            cfg["outputs"] = dict(outputs)
        if timeout_ms is not None:
            cfg["timeoutMs"] = timeout_ms
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "CODE", cfg, name=name)

    def list_operator(
        self,
        node_id: str,
        source: str = "lastOutput",
        operations: list[dict[str, Any]] | None = None,
        *,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "source": source,
            "operations": list(operations) if operations else [],
        }
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "LIST_OPERATOR", cfg, name=name)

    def loop(
        self,
        node_id: str,
        *,
        mode: str = "FOREACH",
        collection: str | None = None,
        body_entry: str = "",
        body_exit: str | None = None,
        body_node_ids: list[str] | None = None,
        item_alias: str = "item",
        index_alias: str = "index",
        body_output: str = "lastOutput",
        parallelism: int = 1,
        error_mode: str = "TERMINATE",
        break_conditions: list[dict[str, Any]] | None = None,
        break_logic: str = "AND",
        loop_variables: list[dict[str, Any]] | dict[str, Any] | None = None,
        max_iterations: int | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        norm_mode = "WHILE" if mode.strip().upper() == "WHILE" else "FOREACH"
        resolved_exit = body_exit or body_entry
        ids: list[str] = []
        for candidate in [body_entry, *(body_node_ids or []), resolved_exit]:
            if candidate and candidate not in ids:
                ids.append(candidate)
        cfg: dict[str, Any] = {
            "mode": norm_mode,
            "itemAlias": item_alias,
            "indexAlias": index_alias,
            "outputAlias": output_alias or f"{node_id}_results",
            "bodyOutput": body_output,
            "bodyEntry": body_entry,
            "bodyExit": resolved_exit,
            "bodyNodeIds": ids,
            "maxIterations": max_iterations if max_iterations is not None else (10 if norm_mode == "WHILE" else 100),
        }
        if norm_mode == "FOREACH":
            if collection is not None:
                cfg["collection"] = collection
            cfg["parallelism"] = parallelism
            if error_mode.upper() not in ("TERMINATE", "SKIP", "KEEP"):
                raise ValueError("Invalid loop error_mode")
            cfg["errorMode"] = error_mode.upper()
        else:
            cfg["breakLogic"] = break_logic.upper()
            cfg["breakConditions"] = list(break_conditions) if break_conditions else []
            if loop_variables is not None:
                if isinstance(loop_variables, dict):
                    cfg["loopVariables"] = [{"name": k, "value": v} for k, v in loop_variables.items()]
                else:
                    cfg["loopVariables"] = list(loop_variables)
        return self._add_node(node_id, "LOOP", cfg, name=name)

    def loop_foreach(
        self,
        node_id: str,
        collection: str,
        body_entry: str,
        body_exit: str | None = None,
        body_node_ids: list[str] | None = None,
        **kwargs: Any,
    ) -> ReachGraph:
        return self.loop(
            node_id,
            mode="FOREACH",
            collection=collection,
            body_entry=body_entry,
            body_exit=body_exit or body_entry,
            body_node_ids=body_node_ids,
            **kwargs,
        )

    def loop_while(
        self,
        node_id: str,
        body_entry: str,
        body_exit: str | None = None,
        body_node_ids: list[str] | None = None,
        *,
        break_conditions: list[dict[str, Any]] | None = None,
        break_logic: str = "AND",
        loop_variables: list[dict[str, Any]] | dict[str, Any] | None = None,
        **kwargs: Any,
    ) -> ReachGraph:
        return self.loop(
            node_id,
            mode="WHILE",
            body_entry=body_entry,
            body_exit=body_exit or body_entry,
            body_node_ids=body_node_ids,
            break_conditions=break_conditions,
            break_logic=break_logic,
            loop_variables=loop_variables,
            **kwargs,
        )

    def parallel(
        self,
        node_id: str,
        max_concurrency: int = 4,
        failure_mode: str = "FAIL_FAST",
        *,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "maxConcurrency": max_concurrency,
            "failureMode": failure_mode.upper(),
        }
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "PARALLEL", cfg, name=name)

    def dynamic_parallel(
        self,
        node_id: str,
        items_expression: str,
        *,
        item_alias: str = "item",
        index_alias: str = "index",
        max_items: int = 32,
        max_concurrency: int = 4,
        failure_mode: str = "FAIL_FAST",
        join_node_id: str | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "mode": "DYNAMIC_MAP",
            "itemsExpression": items_expression,
            "itemAlias": item_alias,
            "indexAlias": index_alias,
            "maxItems": max(1, min(64, int(max_items))),
            "maxConcurrency": max(1, min(8, int(max_concurrency))),
            "failureMode": failure_mode.upper(),
        }
        if join_node_id:
            cfg["joinNodeId"] = join_node_id
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "PARALLEL", cfg, name=name)

    def state_reducer(self, field_name: str, reducer: str) -> ReachGraph:
        if not field_name or not field_name.strip():
            raise ValueError("field_name is required")
        if not reducer or not reducer.strip():
            raise ValueError("reducer is required")
        self._state_reducers[field_name.strip()] = reducer.strip().lower()
        return self

    def sub_workflow(
        self,
        node_id: str,
        target_workflow_id: str,
        inputs: dict[str, Any] | None = None,
        name: str | None = None,
        *,
        version_id: int | None = None,
        allow_pause: bool = False,
        output_alias: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"workflowId": target_workflow_id, "inputs": dict(inputs) if inputs else {}}
        if version_id is not None:
            cfg["versionId"] = version_id
        if allow_pause:
            cfg["allowPause"] = True
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "SUB_WORKFLOW", cfg, name=name)

    def human_approval(
        self,
        node_id: str,
        title: str,
        prompt: str,
        *,
        name: str | None = None,
        approver_mode: str | None = None,
        approver_users: list[str | dict[str, Any]] | None = None,
        approver_roles: list[str] | None = None,
        allow_runner_approve: bool | None = None,
        timeout_seconds: int | None = None,
        on_timeout: str | None = None,
        default_route: str | None = None,
        notify_webhook_format: str | None = None,
        notify_webhook_url: str | None = None,
        notify_webhook_secret: str | None = None,
        output_alias: str | None = None,
    ) -> ReachGraph:
        users = list(approver_users) if approver_users else []
        roles = list(approver_roles) if approver_roles else []
        resolved_mode = (
            approver_mode.strip().upper()
            if approver_mode and approver_mode.strip()
            else ("ASSIGNED" if (users or roles) else None)
        )
        cfg: dict[str, Any] = {"title": title, "prompt": prompt}
        if resolved_mode:
            cfg["approverMode"] = resolved_mode
        if users:
            cfg["approverUsers"] = users
        if roles:
            cfg["approverRoles"] = roles
        if allow_runner_approve is not None:
            cfg["allowRunnerApprove"] = allow_runner_approve
        if timeout_seconds is not None:
            cfg["timeoutSeconds"] = timeout_seconds
        if on_timeout is not None:
            if on_timeout not in ("fail", "route_timeout"):
                raise ValueError("on_timeout must be fail or route_timeout")
            cfg["onTimeout"] = on_timeout
        if default_route and default_route.strip():
            cfg["defaultRoute"] = default_route.strip()
        if notify_webhook_format:
            cfg["notifyWebhookFormat"] = notify_webhook_format.lower()
        if notify_webhook_url:
            cfg["notifyWebhookUrl"] = notify_webhook_url
        if notify_webhook_secret:
            cfg["notifyWebhookSecret"] = notify_webhook_secret
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "HUMAN_APPROVAL", cfg, name=name)

    def interaction(
        self,
        node_id: str,
        interaction_type: str = "COLLECT_INPUT",
        *,
        title: str | None = None,
        message: str | None = None,
        component: str | None = None,
        fields: list[dict[str, Any]] | None = None,
        options: list[Any] | None = None,
        actions: list[Any] | None = None,
        protected_action: str | None = None,
        data_expression: str | None = None,
        binding: dict[str, Any] | None = None,
        data_sources: dict[str, Any] | None = None,
        render_schema: dict[str, Any] | None = None,
        blocking: bool | None = None,
        presentation_mode: str | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"interactionType": interaction_type.strip().replace("-", "_").upper() or "COLLECT_INPUT"}
        if title:
            cfg["title"] = title
        if message:
            cfg["message"] = message
        if component:
            cfg["component"] = component
        if fields:
            cfg["fields"] = list(fields)
        if options:
            cfg["options"] = list(options)
        if actions:
            cfg["actions"] = list(actions)
        if protected_action:
            cfg["protectedAction"] = protected_action
        if data_expression:
            cfg["dataExpression"] = data_expression
        if binding:
            cfg["binding"] = dict(binding)
        if data_sources:
            cfg["dataSources"] = dict(data_sources)
        if render_schema:
            cfg["renderSchema"] = dict(render_schema)
        if blocking is not None:
            cfg["behavior"] = {"blocking": blocking}
        if presentation_mode:
            cfg["presentation"] = {"mode": presentation_mode}
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "INTERACTION", cfg, name=name)

    def review_edit(
        self,
        node_id: str,
        title: str,
        data_expression: str | None = None,
        fields: list[dict[str, Any]] | None = None,
        *,
        message: str | None = None,
        blocking: bool | None = None,
        presentation_mode: str | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        """Declares an INTERACTION(REVIEW_EDIT) form pre-populated from data_expression."""
        return self.interaction(
            node_id,
            "REVIEW_EDIT",
            title=title,
            message=message,
            fields=fields,
            data_expression=data_expression,
            blocking=blocking,
            presentation_mode=presentation_mode,
            output_alias=output_alias,
            name=name,
        )

    def page_action(
        self,
        node_id: str,
        action_key: str,
        *,
        page_key: str | None = None,
        project_code: str | None = None,
        route_pattern: str | None = None,
        title: str | None = None,
        confirm: bool | None = None,
        args: dict[str, Any] | None = None,
        input_mapping: dict[str, Any] | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"actionKey": action_key}
        if page_key:
            cfg["pageKey"] = page_key
        if project_code:
            cfg["projectCode"] = project_code
        if route_pattern:
            cfg["routePattern"] = route_pattern
        if title:
            cfg["title"] = title
        if confirm is not None:
            cfg["confirm"] = confirm
        if args is not None:
            cfg["args"] = dict(args)
        if input_mapping is not None:
            cfg["inputMapping"] = dict(input_mapping)
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "PAGE_ACTION", cfg, name=name)

    def answer(
        self,
        node_id: str,
        template: str = "{{ lastOutput }}",
        continue_after_answer: bool = False,
        name: str | None = None,
        *,
        direct_answer: bool = False,
        output_alias: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"template": template}
        if continue_after_answer:
            cfg["continueAfterAnswer"] = True
        if direct_answer:
            cfg["directAnswer"] = True
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "ANSWER", cfg, name=name)

    def edge(
        self,
        src: str,
        dst: str,
        condition: str = "always",
        priority: int | None = None,
        *,
        allow_loop: bool = False,
        max_traversals: int | None = None,
    ) -> ReachGraph:
        item: dict[str, Any] = {"from": src, "to": dst, "condition": condition}
        if priority is not None:
            item["priority"] = priority
        if condition.startswith("route:"):
            item["sourceHandle"] = condition[6:]
        if allow_loop:
            item["allowLoop"] = True
            if max_traversals is not None:
                item["maxTraversals"] = max(1, min(32, int(max_traversals)))
        self._edges.append(item)
        return self

    def cyclic_edge(self, src: str, dst: str, condition: str = "always", max_traversals: int = 5) -> ReachGraph:
        return self.edge(src, dst, condition, allow_loop=True, max_traversals=max_traversals)

    def on_route(self, src: str, route: str, dst: str) -> ReachGraph:
        return self.edge(src, dst, f"route:{route}")

    def _infer_exit_node_ids(self) -> list[str]:
        if self._exit_node_ids:
            return list(self._exit_node_ids)
        if not self._nodes:
            return []
        loop_bodies: set[str] = set()
        for n in self._nodes:
            if n.get("type") == "LOOP":
                raw_ids = n.get("config", {}).get("bodyNodeIds", [])
                if isinstance(raw_ids, list):
                    loop_bodies.update(str(bid) for bid in raw_ids if bid)
        for n in reversed(self._nodes):
            if n["id"] not in loop_bodies:
                return [n["id"]]
        return [self._nodes[-1]["id"]]

    def to_dict(self) -> dict[str, Any]:
        for node in self._nodes:
            _validate_node_fields(node["type"], node["config"])
            if node["type"] == "VARIABLE_ASSIGN":
                _validate_variable_assign(node["config"])
        exits = self._infer_exit_node_ids()
        spec: dict[str, Any] = {
            "schemaVersion": 2,
            "entryNodeId": self._entry_node_id or "",
            "exitNodeIds": exits,
            "nodes": list(self._nodes),
            "edges": list(self._edges),
        }
        if self._explicit_input_schema is not None:
            spec["inputSchema"] = dict(self._explicit_input_schema)
        elif self._input_fields:
            properties: dict[str, Any] = {}
            required_list: list[str] = []
            for field_def in self._input_fields:
                prop: dict[str, Any] = {"type": field_def["type"]}
                if "description" in field_def:
                    prop["description"] = field_def["description"]
                if "default" in field_def:
                    prop["default"] = field_def["default"]
                properties[field_def["name"]] = prop
                if field_def.get("required", False):
                    required_list.append(field_def["name"])
            schema_obj: dict[str, Any] = {
                "type": "object",
                "properties": properties,
            }
            if required_list:
                schema_obj["required"] = required_list
            spec["inputSchema"] = schema_obj
        if self._env:
            spec["env"] = dict(self._env)
        if self._conversation_variables:
            spec["conversationVariables"] = [dict(v) for v in self._conversation_variables]
        if self._state_reducers:
            spec["stateSchema"] = {"reducers": dict(self._state_reducers)}
        return spec

    def to_json(self, indent: int = 2) -> str:
        return json.dumps(self.to_dict(), ensure_ascii=False, indent=indent)

    def to_definition_dict(
        self,
        *,
        model_instance_id: str | None = None,
        metadata: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        """Builds the ReachAgentGraph registration payload for /api/registry/projects/{projectCode}/agent-graphs/sync."""
        payload: dict[str, Any] = {
            "code": self.workflow_code,
            "name": self.name or self.workflow_code,
            "description": self.description or None,
            "executionEngine": "GRAPH_SPEC",
            "sourceRevision": self._source_revision,
            "graphSpec": self.to_dict(),
        }
        if model_instance_id:
            payload["modelInstanceId"] = model_instance_id
        if metadata:
            payload["metadata"] = dict(metadata)
        return payload

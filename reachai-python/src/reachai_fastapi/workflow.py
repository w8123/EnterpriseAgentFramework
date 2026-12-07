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
from urllib.parse import quote, urlsplit

import httpx

from .protocol import body_signature

_PROJECT_CODE_RE = re.compile(r"^[a-z0-9][a-z0-9_-]{0,95}$")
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
    raw: dict[str, Any] = field(default_factory=dict)

    @property
    def is_terminal(self) -> bool:
        return self.status in ("COMPLETED", "FAILED", "CANCELLED")

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> WorkflowExecutionResult:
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
            raw=dict(data),
        )


@dataclass
class WorkflowStreamEvent:
    event: str
    data: dict[str, Any]
    text: str | None = None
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


class ReachWorkflowClient:
    """Async HMAC-signed client for driving published ReachAI Workflows from Python services."""

    def __init__(
        self,
        registry_url: str,
        project_code: str,
        app_key: str,
        app_secret: str,
        http: httpx.AsyncClient | None = None,
    ) -> None:
        parts = urlsplit(registry_url)
        if parts.scheme not in ("http", "https") or not parts.hostname or parts.username or parts.password:
            raise ValueError("registry_url must be a valid HTTP(S) URL without embedded credentials")
        if not _PROJECT_CODE_RE.fullmatch(project_code):
            raise ValueError("project_code must be lowercase alphanumeric with _ or -")
        if not app_key or not app_secret:
            raise ValueError("app_key and app_secret are required")
        self.registry_url = registry_url.rstrip("/")
        self.project_code = project_code
        self._app_key = app_key
        self._app_secret = app_secret
        self.http = http or httpx.AsyncClient(timeout=120.0, follow_redirects=False, trust_env=False)
        self._owns_http = http is None

    async def close(self) -> None:
        if self._owns_http:
            await self.http.aclose()

    async def __aenter__(self) -> ReachWorkflowClient:
        return self

    async def __aexit__(self, *_: Any) -> None:
        await self.close()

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
        result = (
            WorkflowExecutionResult.from_dict(parsed)
            if event_name in ("execution.completed", "execution.waiting", "execution.cancelled", "execution.failed")
            else None
        )
        return WorkflowStreamEvent(event=event_name, data=parsed, text=text, result=result)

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
        if not isinstance(item, dict):
            continue
        if isinstance(item.get("conditions"), list):
            gid = str(item.get("id") or f"branch_{idx + 1}").strip()
            groups.append({
                "id": gid,
                "label": str(item.get("label") or gid).strip(),
                "logic": str(item.get("logic") or "AND").strip().upper(),
                "conditions": list(item["conditions"]),
            })
        else:
            route = str(item.get("route") or item.get("id") or ("true" if idx == 0 else f"branch_{idx + 1}")).strip()
            cond: dict[str, Any] = {
                "left": item.get("left") or item.get("variable") or item.get("field") or "",
                "operator": item.get("operator") or "equals",
            }
            right = item.get("right", item.get("value", _UNSET))
            if right is not _UNSET and right is not None:
                cond["right"] = right
            groups.append({
                "id": route,
                "label": route,
                "logic": "AND",
                "conditions": [cond],
            })
    return groups


class ReachGraph:
    """Fluent GraphSpec v2 builder for authoring ReachAI Workflows in Python."""

    def __init__(self, code: str, name: str | None = None, description: str | None = None) -> None:
        self.workflow_code = code
        self.name = name or code
        self.description = description or ""
        self._entry_node_id: str | None = None
        self._exit_node_ids: list[str] = []
        self._input_fields: list[dict[str, Any]] = []
        self._explicit_input_schema: dict[str, Any] | None = None
        self._env: dict[str, Any] = {}
        self._conversation_variables: list[dict[str, Any]] = []
        self._nodes: list[dict[str, Any]] = []
        self._edges: list[dict[str, Any]] = []

    @classmethod
    def workflow(cls, code: str, name: str | None = None, description: str | None = None) -> ReachGraph:
        return cls(code, name, description)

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
        if self._entry_node_id is None:
            self._entry_node_id = node_id
        node: dict[str, Any] = {"id": node_id, "type": node_type, "name": name or node_id, "config": config}
        if ref:
            node["ref"] = ref
        self._nodes.append(node)
        return self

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
        user_prompt: str,
        *,
        system_prompt: str | None = None,
        model_instance_id: str | None = None,
        vision_inputs: list[str] | None = None,
        output_schema: list[dict[str, Any]] | None = None,
        structured_output: bool | None = None,
        strict_json_schema: bool = False,
        output_alias: str | None = None,
        context_variables: list[str] | None = None,
        agent_tools: list[str | dict[str, Any]] | None = None,
        max_tool_iterations: int | None = None,
        model_params: dict[str, Any] | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"userPrompt": user_prompt}
        if system_prompt:
            cfg["systemPrompt"] = system_prompt
        if model_instance_id:
            cfg["modelInstanceId"] = model_instance_id
        if vision_inputs:
            cfg["visionEnabled"] = True
            cfg["visionInputs"] = list(vision_inputs)
        if output_schema:
            cfg["outputFormat"] = "json"
            cfg["structuredOutput"] = True
            cfg["strictJsonSchema"] = strict_json_schema
            cfg["outputSchema"] = list(output_schema)
        elif structured_output is not None:
            cfg["structuredOutput"] = structured_output
            if structured_output:
                cfg["outputFormat"] = "json"
            if strict_json_schema:
                cfg["strictJsonSchema"] = True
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
        knowledge_base_codes: list[str] | str | None = None,
        query: str = "{{ input }}",
        top_k: int | None = None,
        *,
        knowledge_base_id: str | None = None,
        similarity_threshold: float | None = None,
        search_mode: str | None = None,
        rerank_enabled: bool | None = None,
        evidence_policy: str | None = None,
        metadata_filters: list[dict[str, Any]] | None = None,
        metadata_filter_logic: str | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        codes: list[str] = []
        if isinstance(knowledge_base_codes, str) and knowledge_base_codes.strip():
            codes.append(knowledge_base_codes.strip())
        elif isinstance(knowledge_base_codes, list):
            codes.extend(str(c).strip() for c in knowledge_base_codes if str(c).strip())
        if not codes and knowledge_base_id and knowledge_base_id.strip():
            codes.append(knowledge_base_id.strip())
        cfg: dict[str, Any] = {"knowledgeBaseCodes": codes, "query": query}
        if top_k is not None:
            cfg["topK"] = top_k
        if similarity_threshold is not None:
            cfg["similarityThreshold"] = similarity_threshold
        if search_mode:
            cfg["searchMode"] = search_mode
        if rerank_enabled is not None:
            cfg["rerankEnabled"] = rerank_enabled
        if evidence_policy:
            cfg["evidencePolicy"] = evidence_policy.upper()
        if metadata_filters:
            cfg["metadataFilters"] = list(metadata_filters)
            if metadata_filter_logic:
                cfg["metadataFilterLogic"] = metadata_filter_logic.upper()
        elif metadata_filter_logic:
            cfg["metadataFilterLogic"] = metadata_filter_logic.upper()
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "KNOWLEDGE_RETRIEVAL", cfg, name=name)

    def knowledge_write(
        self,
        node_id: str,
        knowledge_base_code: str,
        title: str = "工作流写入",
        content: str = "lastOutput",
        mode: str = "draft",
        *,
        tags: list[str] | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {
            "knowledgeBaseCode": knowledge_base_code,
            "titleExpression": title,
            "contentExpression": content,
            "mode": mode,
        }
        if tags:
            cfg["tags"] = list(tags)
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
        arguments: dict[str, Any] | None = None,
        args: dict[str, Any] | None = None,
        credential_ref: str | None = None,
        output_alias: str | None = None,
    ) -> ReachGraph:
        resolved_map = input_mapping if input_mapping is not None else (arguments if arguments is not None else (args or {}))
        cfg: dict[str, Any] = {"inputMapping": dict(resolved_map)}
        cap = capability_name.strip()
        ref: dict[str, Any] = {"kind": "TOOL"}
        if "." in cap or ":" in cap:
            ref["qualifiedName"] = cap
            ref["name"] = cap.rsplit(".", 1)[-1]
            cfg["qualifiedName"] = cap
        else:
            ref["name"] = cap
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
        arguments: dict[str, Any] | None = None,
        server_ref: str | None = None,
        headers: dict[str, str] | None = None,
        timeout_ms: int | None = None,
        credential_ref: str | None = None,
        retry_allow_non_idempotent: bool | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        resolved_map = input_mapping if input_mapping is not None else (arguments or {})
        cfg: dict[str, Any] = {
            "serverUrl": server_url,
            "toolName": tool_name,
            "inputMapping": dict(resolved_map),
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
        conditions: list[dict[str, Any]] | None = None,
        output_alias: str | None = None,
    ) -> ReachGraph:
        raw = condition_groups if condition_groups is not None else conditions
        cfg: dict[str, Any] = {
            "conditionGroups": _normalize_condition_groups(raw),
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
        cfg: dict[str, Any] = {}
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
        input_variables: list[str] | None = None,
        name: str | None = None,
        *,
        inputs: dict[str, str] | None = None,
        outputs: dict[str, Any] | None = None,
        timeout_ms: int | None = None,
        output_alias: str | None = None,
    ) -> ReachGraph:
        norm_lang = language.strip().lower() if language else "javascript"
        if norm_lang in ("python3", "py"):
            norm_lang = "python"
        elif norm_lang == "js":
            norm_lang = "javascript"
        cfg: dict[str, Any] = {"language": norm_lang}
        if code:
            cfg["code"] = code
        elif norm_lang != "expression":
            cfg["code"] = code
        if inputs is not None:
            cfg["inputs"] = dict(inputs)
        elif input_variables:
            cfg["inputs"] = {var_name: var_name for var_name in input_variables if var_name}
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

    def sub_workflow(
        self,
        node_id: str,
        target_workflow_id: str,
        inputs: dict[str, Any] | None = None,
        name: str | None = None,
        *,
        version_id: int | None = None,
        output_alias: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"workflowId": target_workflow_id, "inputs": dict(inputs) if inputs else {}}
        if version_id is not None:
            cfg["versionId"] = version_id
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "SUB_WORKFLOW", cfg, name=name)

    def human_approval(
        self,
        node_id: str,
        title: str,
        prompt: str,
        assignees: list[str] | None = None,
        name: str | None = None,
        *,
        approver_mode: str | None = None,
        approver_users: list[str | dict[str, Any]] | None = None,
        approver_roles: list[str] | None = None,
        allow_runner_approve: bool | None = None,
        timeout_seconds: int | None = None,
        on_timeout: str | None = None,
        notify_webhook_format: str | None = None,
        notify_webhook_url: str | None = None,
        output_alias: str | None = None,
    ) -> ReachGraph:
        users = list(approver_users) if approver_users else (list(assignees) if assignees else [])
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
        if on_timeout:
            cfg["onTimeout"] = on_timeout
        if notify_webhook_format:
            cfg["notifyWebhookFormat"] = notify_webhook_format.lower()
        if notify_webhook_url:
            cfg["notifyWebhookUrl"] = notify_webhook_url
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "HUMAN_APPROVAL", cfg, name=name)

    def interaction(
        self,
        node_id: str,
        interaction_type: str = "PRESENT_OUTPUT",
        *,
        title: str | None = None,
        message: str | None = None,
        component: str | None = None,
        fields: list[dict[str, Any]] | None = None,
        options: list[Any] | None = None,
        actions: list[Any] | None = None,
        protected_action: str | None = None,
        data_expression: str | None = None,
        render_schema: dict[str, Any] | None = None,
        blocking: bool | None = None,
        presentation_mode: str | None = None,
        output_alias: str | None = None,
        name: str | None = None,
    ) -> ReachGraph:
        cfg: dict[str, Any] = {"interactionType": interaction_type.upper()}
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
        if render_schema:
            cfg["renderSchema"] = dict(render_schema)
        if blocking is not None:
            cfg["behavior"] = {"blocking": blocking}
        if presentation_mode:
            cfg["presentation"] = {"mode": presentation_mode}
        if output_alias:
            cfg["outputAlias"] = output_alias
        return self._add_node(node_id, "INTERACTION", cfg, name=name)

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
        if args:
            cfg["args"] = dict(args)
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

    def edge(self, src: str, dst: str, condition: str = "always", priority: int | None = None) -> ReachGraph:
        item: dict[str, Any] = {"from": src, "to": dst, "condition": condition}
        if priority is not None:
            item["priority"] = priority
        if condition.startswith("route:"):
            item["sourceHandle"] = condition[6:]
        self._edges.append(item)
        return self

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
        return spec

    def to_json(self, indent: int = 2) -> str:
        return json.dumps(self.to_dict(), ensure_ascii=False, indent=indent)

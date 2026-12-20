"""HMAC-signed project resource client (chat, streaming, structured output, embed, rerank, knowledge) and unified ReachAiClient."""
from __future__ import annotations

import hashlib
import inspect
import json
import re
import time
import uuid
from dataclasses import dataclass, field
import base64
from typing import Any, AsyncIterator, Callable, TypeVar, overload
from urllib.parse import quote, urlsplit

import httpx
from pydantic import BaseModel, TypeAdapter

from .agent import ReachAgent
from .protocol import body_signature
from .workflow import (
    ReachGraph,
    ReachWorkflowClient,
    WorkflowExecutionResult,
    WorkflowRunOptions,
    WorkflowStreamEvent,
)

_PROJECT_CODE_RE = re.compile(r"^[a-z0-9][a-z0-9_-]{0,95}$")
_ALIAS_RE = re.compile(r"^[a-z][a-z0-9_-]{0,63}$")
_STORE_SEGMENT_RE = re.compile(r"^[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}$")
_STORE_KEY_RE = re.compile(r"^[A-Za-z0-9_][A-Za-z0-9_.:@-]{0,127}$")


def _normalize_store_namespace(
    namespace: list[str] | tuple[str, ...] | str | None, *, allow_empty: bool = False
) -> list[str]:
    if namespace is None:
        if allow_empty:
            return []
        raise ValueError("Store namespace is required")
    if isinstance(namespace, str):
        stripped = namespace.strip().strip("/")
        if not stripped:
            if allow_empty:
                return []
            raise ValueError("Store namespace must not be empty")
        raw_parts = stripped.split("/")
    elif isinstance(namespace, (list, tuple)):
        if not namespace:
            if allow_empty:
                return []
            raise ValueError("Store namespace must not be empty")
        raw_parts = [str(p) for p in namespace]
    else:
        raise ValueError("Store namespace must be a list of strings or '/' path")
    if len(raw_parts) > 6:
        raise ValueError("Store namespace depth cannot exceed 6")
    out: list[str] = []
    for part in raw_parts:
        seg = part.strip()
        if not _STORE_SEGMENT_RE.fullmatch(seg) or ".." in seg:
            raise ValueError(f"Invalid store namespace segment: {part!r}")
        out.append(seg)
    return out


def _require_store_key(key: str) -> str:
    if not key or not _STORE_KEY_RE.fullmatch(key.strip()):
        raise ValueError(f"Invalid store key: {key!r}")
    return key.strip()

ModelT = TypeVar("ModelT", bound=BaseModel)


def _require_alias(alias: str) -> str:
    if not alias or not _ALIAS_RE.fullmatch(alias.strip()):
        raise ValueError(f"Invalid ReachAI resource alias: {alias!r}")
    return alias.strip()


@dataclass(frozen=True)
class ToolCall:
    id: str | None
    name: str
    arguments: str = "{}"
    type: str = "function"

    def parse_arguments(self) -> dict[str, Any]:
        parsed = json.loads(self.arguments or "{}")
        if not isinstance(parsed, dict):
            raise ValueError("ToolCall arguments must be a JSON object")
        return parsed

    def to_openai_dict(self) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "type": self.type or "function",
            "function": {"name": self.name, "arguments": self.arguments or "{}"},
        }
        if self.id is not None:
            payload["id"] = self.id
        return payload


@dataclass(frozen=True)
class ToolDefinition:
    name: str
    description: str = ""
    parameters: dict[str, Any] = field(default_factory=lambda: {"type": "object", "properties": {}})

    def __post_init__(self) -> None:
        if not self.name or not self.name.strip():
            raise ValueError("ToolDefinition name is required")
        object.__setattr__(self, "name", self.name.strip())

    @classmethod
    def from_pydantic(cls, name: str, model_cls: type[BaseModel], description: str = "") -> ToolDefinition:
        schema = dict(model_cls.model_json_schema())
        return cls(name=name, description=description or (model_cls.__doc__ or "").strip(), parameters=schema)

    @classmethod
    def from_callable(cls, func: Callable[..., Any], *, name: str | None = None, description: str | None = None) -> ToolDefinition:
        sig = inspect.signature(func)
        properties: dict[str, Any] = {}
        required: list[str] = []
        for param_name, param in sig.parameters.items():
            if param.kind in (inspect.Parameter.VAR_POSITIONAL, inspect.Parameter.VAR_KEYWORD):
                continue
            ann = param.annotation if param.annotation is not inspect.Parameter.empty else Any
            try:
                prop_schema = TypeAdapter(ann).json_schema()
            except Exception:
                prop_schema = {"type": "string"}
            properties[param_name] = prop_schema
            if param.default is inspect.Parameter.empty:
                required.append(param_name)
        params_schema: dict[str, Any] = {"type": "object", "properties": properties}
        if required:
            params_schema["required"] = required
        return cls(
            name=name or func.__name__,
            description=description if description is not None else (inspect.getdoc(func) or ""),
            parameters=params_schema,
        )

    def to_openai_dict(self) -> dict[str, Any]:
        fn: dict[str, Any] = {"name": self.name, "parameters": dict(self.parameters)}
        if self.description:
            fn["description"] = self.description
        return {"type": "function", "function": fn}


@dataclass(frozen=True)
class ChatMessage:
    role: str
    content: str | None = None
    reasoning_content: str | None = None
    tool_calls: tuple[ToolCall, ...] = ()
    tool_call_id: str | None = None
    name: str | None = None
    image_urls: tuple[str, ...] = ()

    @classmethod
    def system(cls, content: str) -> ChatMessage:
        return cls(role="system", content=content)

    @classmethod
    def user(cls, content: str, *, image_urls: list[str] | tuple[str, ...] = ()) -> ChatMessage:
        return cls(role="user", content=content, image_urls=tuple(image_urls))

    @classmethod
    def user_with_images(cls, content: str, image_urls: list[str] | tuple[str, ...]) -> ChatMessage:
        return cls(role="user", content=content, image_urls=tuple(image_urls))

    @classmethod
    def assistant(
        cls,
        content: str | None = "",
        *,
        tool_calls: list[ToolCall] | tuple[ToolCall, ...] = (),
        reasoning_content: str | None = None,
    ) -> ChatMessage:
        return cls(
            role="assistant",
            content=content,
            reasoning_content=reasoning_content,
            tool_calls=tuple(tool_calls),
        )

    @classmethod
    def tool_result(cls, tool_call_id: str, name: str | None, content: str | dict[str, Any] | list[Any]) -> ChatMessage:
        serialized = content if isinstance(content, str) else json.dumps(content, ensure_ascii=False)
        return cls(role="tool", content=serialized, tool_call_id=tool_call_id, name=name)

    def to_wire_dict(self) -> dict[str, Any]:
        payload: dict[str, Any] = {"role": self.role}
        if self.content is not None:
            payload["content"] = self.content
        if self.reasoning_content is not None:
            payload["reasoningContent"] = self.reasoning_content
        if self.tool_calls:
            payload["toolCalls"] = [tc.to_openai_dict() for tc in self.tool_calls]
        if self.tool_call_id is not None:
            payload["toolCallId"] = self.tool_call_id
        if self.name is not None:
            payload["name"] = self.name
        if self.image_urls:
            payload["imageUrls"] = list(self.image_urls)
        return payload


@dataclass(frozen=True)
class TokenUsage:
    prompt_tokens: int = 0
    completion_tokens: int = 0
    total_tokens: int = 0
    reasoning_tokens: int | None = None

    @classmethod
    def from_dict(cls, data: dict[str, Any] | None) -> TokenUsage | None:
        if not isinstance(data, dict):
            return None
        rt = data.get("reasoningTokens")
        return cls(
            prompt_tokens=int(data.get("promptTokens", 0) or 0),
            completion_tokens=int(data.get("completionTokens", 0) or 0),
            total_tokens=int(data.get("totalTokens", 0) or 0),
            reasoning_tokens=int(rt) if rt is not None else None,
        )


@dataclass
class ChatOptions:
    temperature: float | None = None
    top_p: float | None = None
    max_tokens: int | None = None
    seed: int | None = None
    stop: list[str] | None = None
    tools: list[ToolDefinition] | None = None
    tool_choice: Any = None
    response_format: str | None = None
    json_schema: dict[str, Any] | None = None
    strict_json_schema: bool | None = None
    schema_repair_retries: int | None = None
    fallback_aliases: list[str] | None = None


@dataclass(frozen=True)
class ChatCompletion:
    content: str = ""
    structured_output: Any = None
    reasoning_content: str | None = None
    finish_reason: str | None = None
    model: str | None = None
    provider: str | None = None
    usage: TokenUsage | None = None
    tool_calls: tuple[ToolCall, ...] = ()
    schema_repair_attempts: int = 0

    @property
    def has_tool_calls(self) -> bool:
        return len(self.tool_calls) > 0

    def structured_as(self, model_cls: type[ModelT]) -> ModelT:
        if self.structured_output is not None:
            return model_cls.model_validate(self.structured_output)
        return model_cls.model_validate_json(self.content)

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> ChatCompletion:
        raw_calls = data.get("toolCalls")
        calls: list[ToolCall] = []
        if isinstance(raw_calls, list):
            for item in raw_calls:
                if not isinstance(item, dict):
                    continue
                fn = item.get("function") if isinstance(item.get("function"), dict) else {}
                calls.append(
                    ToolCall(
                        id=item.get("id"),
                        type=str(item.get("type") or "function"),
                        name=str(fn.get("name") or item.get("name") or ""),
                        arguments=str(fn.get("arguments") or item.get("arguments") or "{}"),
                    )
                )
        return cls(
            content=str(data.get("content") or ""),
            structured_output=data.get("structuredOutput"),
            reasoning_content=data.get("reasoningContent"),
            finish_reason=data.get("finishReason"),
            model=data.get("model"),
            provider=data.get("provider"),
            usage=TokenUsage.from_dict(data.get("usage")),
            tool_calls=tuple(calls),
            schema_repair_attempts=int(data.get("schemaRepairAttempts", 0) or 0),
        )


@dataclass(frozen=True)
class ChatStreamEvent:
    type: str
    text: str | None = None
    tool_call: dict[str, Any] | None = None
    usage: TokenUsage | None = None
    finish_reason: str | None = None
    error_code: str | None = None
    error_message: str | None = None
    raw: dict[str, Any] = field(default_factory=dict)


@dataclass(frozen=True)
class EmbeddingResult:
    model: str | None
    provider: str | None
    dimension: int
    embeddings: list[list[float]]


@dataclass(frozen=True)
class RerankItem:
    index: int
    score: float
    document: str | None = None


@dataclass(frozen=True)
class KnowledgeEvidence:
    chunk_id: str | None = None
    file_id: str | None = None
    title: str | None = None
    score: float | None = None
    content: str | None = None
    section_path: str | None = None
    parent_context: str | None = None

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> KnowledgeEvidence:
        raw_score = data.get("score")
        return cls(
            chunk_id=data.get("chunkId"),
            file_id=data.get("fileId"),
            title=data.get("title"),
            score=float(raw_score) if raw_score is not None else None,
            content=data.get("content"),
            section_path=data.get("sectionPath"),
            parent_context=data.get("parentContext"),
        )


@dataclass(frozen=True)
class PromptTemplateView:
    id: str | None = None
    project_code: str | None = None
    prompt_key: str = ""
    name: str | None = None
    description: str | None = None
    version: int | None = None
    version_no: int | None = None
    resolved_label: str | None = None
    label: str | None = None
    labels: dict[str, int] | None = None
    model_alias: str | None = None
    model_options: dict[str, Any] | None = None
    system_template: str | None = None
    system_prompt: str | None = None
    user_template: str | None = None
    user_prompt: str | None = None
    messages_template: tuple[dict[str, str], ...] = ()
    variables_schema: dict[str, Any] | None = None
    output_schema: dict[str, Any] | None = None
    commit_message: str | None = None
    content_digest: str | None = None
    digest: str | None = None
    created_by: str | None = None
    created_at: str | None = None

    def __post_init__(self) -> None:
        ver = self.version if self.version is not None else self.version_no
        object.__setattr__(self, "version", ver)
        object.__setattr__(self, "version_no", ver)
        lbl = self.resolved_label if self.resolved_label is not None else self.label
        object.__setattr__(self, "resolved_label", lbl)
        object.__setattr__(self, "label", lbl)
        sys_tpl = self.system_template if self.system_template is not None else self.system_prompt
        object.__setattr__(self, "system_template", sys_tpl)
        object.__setattr__(self, "system_prompt", sys_tpl)
        usr_tpl = self.user_template if self.user_template is not None else self.user_prompt
        object.__setattr__(self, "user_template", usr_tpl)
        object.__setattr__(self, "user_prompt", usr_tpl)
        dig = self.content_digest if self.content_digest is not None else self.digest
        object.__setattr__(self, "content_digest", dig)
        object.__setattr__(self, "digest", dig)

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> PromptTemplateView:
        raw_ver = data.get("version") if data.get("version") is not None else data.get("versionNo")
        raw_lbl = data.get("resolvedLabel") if data.get("resolvedLabel") is not None else data.get("label")
        raw_sys = data.get("systemTemplate") if data.get("systemTemplate") is not None else data.get("systemPrompt")
        raw_usr = data.get("userTemplate") if data.get("userTemplate") is not None else data.get("userPrompt")
        raw_dig = data.get("contentDigest") if data.get("contentDigest") is not None else data.get("digest")
        raw_msgs = data.get("messagesTemplate")
        msgs_tuple = (
            tuple(
                {"role": str(m.get("role") or "user"), "content": str(m.get("content") or "")}
                for m in raw_msgs
                if isinstance(m, dict) and m.get("role")
            )
            if isinstance(raw_msgs, list)
            else ()
        )
        raw_labels = data.get("labels")
        labels_dict = {str(k): int(v) for k, v in raw_labels.items()} if isinstance(raw_labels, dict) else None
        return cls(
            id=data.get("id"),
            project_code=data.get("projectCode"),
            prompt_key=str(data.get("promptKey") or ""),
            name=data.get("name"),
            description=data.get("description"),
            version=int(raw_ver) if raw_ver is not None else None,
            resolved_label=raw_lbl,
            labels=labels_dict,
            model_alias=data.get("modelAlias"),
            model_options=dict(data["modelOptions"]) if isinstance(data.get("modelOptions"), dict) else None,
            system_template=raw_sys,
            user_template=raw_usr,
            messages_template=msgs_tuple,
            variables_schema=dict(data["variablesSchema"]) if isinstance(data.get("variablesSchema"), dict) else None,
            output_schema=dict(data["outputSchema"]) if isinstance(data.get("outputSchema"), dict) else None,
            commit_message=data.get("commitMessage"),
            content_digest=raw_dig,
            created_by=data.get("createdBy"),
            created_at=data.get("createdAt"),
        )


@dataclass(frozen=True)
class StoreItem:
    project_code: str
    namespace: tuple[str, ...]
    namespace_path: str
    key: str
    value: dict[str, Any]
    content_digest: str | None = None
    embedding_model: str | None = None
    expires_at: str | None = None
    created_at: str | None = None
    updated_at: str | None = None

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> StoreItem:
        ns = data.get("namespace")
        ns_tuple = tuple(str(s) for s in ns) if isinstance(ns, list) else tuple(str(data.get("namespacePath") or "").split("/"))
        val = data.get("value")
        return cls(
            project_code=str(data.get("projectCode") or ""),
            namespace=ns_tuple,
            namespace_path=str(data.get("namespacePath") or "/".join(ns_tuple)),
            key=str(data.get("key") or ""),
            value=dict(val) if isinstance(val, dict) else {},
            content_digest=data.get("contentDigest"),
            embedding_model=data.get("embeddingModel"),
            expires_at=data.get("expiresAt"),
            created_at=data.get("createdAt"),
            updated_at=data.get("updatedAt"),
        )


@dataclass(frozen=True)
class StoreSearchHit:
    namespace: tuple[str, ...]
    namespace_path: str
    key: str
    value: dict[str, Any]
    score: float
    match_type: str | None = None
    content_digest: str | None = None
    expires_at: str | None = None
    created_at: str | None = None
    updated_at: str | None = None

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> StoreSearchHit:
        ns = data.get("namespace")
        ns_tuple = tuple(str(s) for s in ns) if isinstance(ns, list) else tuple(str(data.get("namespacePath") or "").split("/"))
        val = data.get("value")
        return cls(
            namespace=ns_tuple,
            namespace_path=str(data.get("namespacePath") or "/".join(ns_tuple)),
            key=str(data.get("key") or ""),
            value=dict(val) if isinstance(val, dict) else {},
            score=float(data.get("score", 0.0) or 0.0),
            match_type=data.get("matchType"),
            content_digest=data.get("contentDigest"),
            expires_at=data.get("expiresAt"),
            created_at=data.get("createdAt"),
            updated_at=data.get("updatedAt"),
        )


@dataclass(frozen=True)
class StoreNamespaceSummary:
    namespace: tuple[str, ...]
    namespace_path: str
    item_count: int
    latest_updated_at: str | None = None

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> StoreNamespaceSummary:
        ns = data.get("namespace")
        ns_tuple = tuple(str(s) for s in ns) if isinstance(ns, list) else tuple(str(data.get("namespacePath") or "").split("/"))
        return cls(
            namespace=ns_tuple,
            namespace_path=str(data.get("namespacePath") or "/".join(ns_tuple)),
            item_count=int(data.get("itemCount", 0) or 0),
            latest_updated_at=data.get("latestUpdatedAt"),
        )


@dataclass(frozen=True)
class RenderedPrompt:
    project_code: str | None = None
    prompt_key: str = ""
    version: int | None = None
    version_no: int | None = None
    resolved_label: str | None = None
    label: str | None = None
    model_alias: str | None = None
    model_options: dict[str, Any] | None = None
    system_prompt: str | None = None
    user_prompt: str | None = None
    messages: tuple[dict[str, str], ...] = ()
    resolved_variables: dict[str, Any] | None = None
    output_schema: dict[str, Any] | None = None
    content_digest: str | None = None
    digest: str | None = None

    def __post_init__(self) -> None:
        ver = self.version if self.version is not None else self.version_no
        object.__setattr__(self, "version", ver)
        object.__setattr__(self, "version_no", ver)
        lbl = self.resolved_label if self.resolved_label is not None else self.label
        object.__setattr__(self, "resolved_label", lbl)
        object.__setattr__(self, "label", lbl)
        dig = self.content_digest if self.content_digest is not None else self.digest
        object.__setattr__(self, "content_digest", dig)
        object.__setattr__(self, "digest", dig)

    def to_chat_messages(self) -> list[ChatMessage]:
        if self.messages:
            multi: list[ChatMessage] = []
            for item in self.messages:
                role = str(item.get("role") or "").strip() if isinstance(item, dict) else ""
                if role:
                    content = item.get("content")
                    multi.append(ChatMessage(role=role, content="" if content is None else str(content)))
            if multi:
                return multi
        msgs: list[ChatMessage] = []
        if self.system_prompt and self.system_prompt.strip():
            msgs.append(ChatMessage.system(self.system_prompt))
        if self.user_prompt and self.user_prompt.strip():
            msgs.append(ChatMessage.user(self.user_prompt))
        return msgs

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> RenderedPrompt:
        raw_ver = data.get("version") if data.get("version") is not None else data.get("versionNo")
        raw_lbl = data.get("resolvedLabel") if data.get("resolvedLabel") is not None else data.get("label")
        raw_dig = data.get("contentDigest") if data.get("contentDigest") is not None else data.get("digest")
        raw_msgs = data.get("messages")
        msgs_tuple = (
            tuple(
                {"role": str(m.get("role") or ""), "content": "" if m.get("content") is None else str(m.get("content"))}
                for m in raw_msgs
                if isinstance(m, dict) and str(m.get("role") or "").strip()
            )
            if isinstance(raw_msgs, list)
            else ()
        )
        return cls(
            project_code=data.get("projectCode"),
            prompt_key=str(data.get("promptKey") or ""),
            version=int(raw_ver) if raw_ver is not None else None,
            resolved_label=raw_lbl,
            model_alias=data.get("modelAlias"),
            model_options=dict(data["modelOptions"]) if isinstance(data.get("modelOptions"), dict) else None,
            system_prompt=data.get("systemPrompt"),
            user_prompt=data.get("userPrompt"),
            messages=msgs_tuple,
            resolved_variables=dict(data["resolvedVariables"]) if isinstance(data.get("resolvedVariables"), dict) else None,
            output_schema=dict(data["outputSchema"]) if isinstance(data.get("outputSchema"), dict) else None,
            content_digest=raw_dig,
        )


class ReachAiResources:
    """Async HMAC-signed client for project-scoped model, embedding, reranker, and knowledge resources."""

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

    async def __aenter__(self) -> ReachAiResources:
        return self

    async def __aexit__(self, *_: Any) -> None:
        await self.close()

    def _resource_path(self, operation: str) -> str:
        return f"/api/project-resources/{quote(self.project_code, safe='')}/{operation}"

    def _sign_headers(self, method: str, path: str, body: bytes) -> dict[str, str]:
        timestamp = str(int(time.time() * 1000))
        nonce = str(uuid.uuid4())
        digest = hashlib.sha256(body).hexdigest()
        sig = body_signature(method, path, self.project_code, self._app_key, timestamp, nonce, body, self._app_secret)
        return {
            "Content-Type": "application/json",
            "X-ReachAI-App-Key": self._app_key,
            "X-ReachAI-Timestamp": timestamp,
            "X-ReachAI-Nonce": nonce,
            "X-ReachAI-Body-SHA256": digest,
            "X-ReachAI-Signature": sig,
        }

    async def _invoke(self, operation: str, payload: dict[str, Any]) -> Any:
        path = self._resource_path(operation)
        raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")
        headers = self._sign_headers("POST", path, raw)
        response = await self.http.post(self.registry_url + path, headers=headers, content=raw)
        response.raise_for_status()
        envelope = response.json()
        if not isinstance(envelope, dict) or envelope.get("code") != 200 or envelope.get("data") is None:
            msg = envelope.get("message", "resource request failed") if isinstance(envelope, dict) else "invalid response"
            raise RuntimeError(f"ReachAI resource request failed: {msg}")
        return envelope["data"]

    async def list_available_models(self, alias: str | None = None) -> list[dict[str, Any]]:
        return await self._invoke("model/capabilities", {"alias": _require_alias(alias)} if alias else {})

    async def upload_model_file(self, alias: str, data: bytes, mime_type: str) -> str:
        result = await self._invoke("model/files", {"alias": _require_alias(alias), "mimeType": mime_type,
                                                    "data": base64.b64encode(data).decode("ascii")})
        return str(result["fileRef"])

    async def media(self, alias: str, operation: str, **options: Any) -> dict[str, Any]:
        return await self._invoke("model/media", {**options, "alias": _require_alias(alias), "operation": operation})

    async def ocr(self, alias: str, file_ref: str) -> dict[str, Any]:
        return await self.media(alias, "OCR", fileRef=file_ref)

    async def transcribe(self, alias: str, file_ref: str) -> dict[str, Any]:
        return await self.media(alias, "ASR", fileRef=file_ref)

    async def synthesize_speech(self, alias: str, text: str, voice: str | None = None) -> bytes:
        result = await self.media(alias, "TTS", text=text, voice=voice)
        return base64.b64decode(result["data"], validate=True)

    async def generate(self, model_alias: str, prompt: str) -> str:
        data = await self._invoke("model/generate", {"alias": _require_alias(model_alias), "prompt": prompt, "format": "text"})
        if not isinstance(data, str):
            raise RuntimeError("Expected text response from model/generate")
        return data

    @overload
    async def generate_json(self, model_alias: str, prompt: str, response_model: type[ModelT]) -> ModelT: ...

    @overload
    async def generate_json(self, model_alias: str, prompt: str, response_model: None = None) -> dict[str, Any]: ...

    async def generate_json(
        self, model_alias: str, prompt: str, response_model: type[ModelT] | None = None
    ) -> ModelT | dict[str, Any]:
        data = await self._invoke("model/generate", {"alias": _require_alias(model_alias), "prompt": prompt, "format": "json"})
        if not isinstance(data, dict):
            raise RuntimeError("Expected JSON object response from model/generate")
        return response_model.model_validate(data) if response_model is not None else data

    @staticmethod
    def _normalize_messages(messages: list[ChatMessage | dict[str, Any]]) -> list[dict[str, Any]]:
        if not messages:
            raise ValueError("messages must not be empty")
        wire: list[dict[str, Any]] = []
        for item in messages:
            if isinstance(item, ChatMessage):
                wire.append(item.to_wire_dict())
            elif isinstance(item, dict):
                wire.append(dict(item))
            else:
                raise TypeError("Each message must be a ChatMessage or dict")
        return wire

    @classmethod
    def _build_chat_payload(
        cls,
        model_alias: str,
        messages: list[ChatMessage | dict[str, Any]],
        options: ChatOptions | None,
    ) -> dict[str, Any]:
        opts = options or ChatOptions()
        body: dict[str, Any] = {
            "alias": _require_alias(model_alias),
            "messages": cls._normalize_messages(messages),
        }
        if opts.temperature is not None:
            body["temperature"] = opts.temperature
        if opts.top_p is not None:
            body["topP"] = opts.top_p
        if opts.max_tokens is not None:
            body["maxTokens"] = opts.max_tokens
        if opts.seed is not None:
            body["seed"] = opts.seed
        if opts.stop:
            body["stop"] = list(opts.stop)
        if opts.tools:
            body["tools"] = [t.to_openai_dict() for t in opts.tools]
        if opts.tool_choice is not None:
            body["toolChoice"] = opts.tool_choice
        if opts.response_format:
            body["responseFormat"] = opts.response_format
        if opts.json_schema is not None:
            body["jsonSchema"] = dict(opts.json_schema)
            if "responseFormat" not in body:
                body["responseFormat"] = "json_schema"
        if opts.strict_json_schema is not None:
            body["strictJsonSchema"] = opts.strict_json_schema
        if opts.schema_repair_retries is not None:
            body["schemaRepairRetries"] = opts.schema_repair_retries
        if opts.fallback_aliases:
            body["fallbackAliases"] = [_require_alias(a) for a in opts.fallback_aliases if a and a.strip()]
        return body

    async def chat(
        self,
        model_alias: str,
        messages: list[ChatMessage | dict[str, Any]],
        options: ChatOptions | None = None,
    ) -> ChatCompletion:
        data = await self._invoke("model/chat", self._build_chat_payload(model_alias, messages, options))
        if not isinstance(data, dict):
            raise RuntimeError("Expected chat completion object")
        return ChatCompletion.from_dict(data)

    @overload
    async def chat_structured(
        self,
        model_alias: str,
        messages: list[ChatMessage | dict[str, Any]],
        schema_or_model: type[ModelT],
        options: ChatOptions | None = None,
    ) -> ModelT: ...

    @overload
    async def chat_structured(
        self,
        model_alias: str,
        messages: list[ChatMessage | dict[str, Any]],
        schema_or_model: dict[str, Any],
        options: ChatOptions | None = None,
    ) -> dict[str, Any]: ...

    async def chat_structured(
        self,
        model_alias: str,
        messages: list[ChatMessage | dict[str, Any]],
        schema_or_model: type[ModelT] | dict[str, Any],
        options: ChatOptions | None = None,
    ) -> ModelT | dict[str, Any]:
        is_pydantic = isinstance(schema_or_model, type) and issubclass(schema_or_model, BaseModel)
        schema = dict(schema_or_model.model_json_schema()) if is_pydantic else dict(schema_or_model)
        base = options or ChatOptions()
        effective = ChatOptions(
            temperature=base.temperature,
            top_p=base.top_p,
            max_tokens=base.max_tokens,
            seed=base.seed,
            stop=base.stop,
            tools=base.tools,
            tool_choice=base.tool_choice,
            response_format="json_schema",
            json_schema=schema,
            strict_json_schema=True if base.strict_json_schema is None else base.strict_json_schema,
            schema_repair_retries=1 if base.schema_repair_retries is None else base.schema_repair_retries,
            fallback_aliases=list(base.fallback_aliases) if base.fallback_aliases else None,
        )
        completion = await self.chat(model_alias, messages, effective)
        if is_pydantic:
            return completion.structured_as(schema_or_model)
        if isinstance(completion.structured_output, dict):
            return dict(completion.structured_output)
        parsed = json.loads(completion.content)
        if not isinstance(parsed, dict):
            raise RuntimeError("Expected structured JSON object")
        return parsed

    async def stream_chat(
        self,
        model_alias: str,
        messages: list[ChatMessage | dict[str, Any]],
        options: ChatOptions | None = None,
    ) -> AsyncIterator[ChatStreamEvent]:
        path = self._resource_path("model/chat/stream")
        payload = self._build_chat_payload(model_alias, messages, options)
        raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")
        headers = self._sign_headers("POST", path, raw)
        headers["Accept"] = "text/event-stream"
        async with self.http.stream("POST", self.registry_url + path, headers=headers, content=raw) as response:
            response.raise_for_status()
            event_name = "message"
            data_lines: list[str] = []
            async for line in response.aiter_lines():
                if not line:
                    if data_lines:
                        yield self._parse_chat_sse(event_name, "\n".join(data_lines))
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
                yield self._parse_chat_sse(event_name, "\n".join(data_lines))

    @staticmethod
    def _parse_chat_sse(event_name: str, raw_data: str) -> ChatStreamEvent:
        parsed = json.loads(raw_data) if raw_data.strip() else {}
        if not isinstance(parsed, dict):
            parsed = {"raw": parsed}
        ev_type = str(parsed.get("type") or event_name)
        return ChatStreamEvent(
            type=ev_type,
            text=parsed.get("text") if ev_type in ("content.delta", "reasoning.delta") else None,
            tool_call=parsed.get("toolCall") if isinstance(parsed.get("toolCall"), dict) else None,
            usage=TokenUsage.from_dict(parsed.get("usage")) if ev_type == "usage" else None,
            finish_reason=parsed.get("finishReason") if ev_type == "completed" else None,
            error_code=parsed.get("code") if ev_type == "error" else None,
            error_message=parsed.get("message") if ev_type == "error" else None,
            raw=parsed,
        )

    async def embed(
        self, model_alias: str, texts: list[str], *, fallback_aliases: list[str] | None = None
    ) -> EmbeddingResult:
        if not texts:
            raise ValueError("texts must not be empty")
        payload: dict[str, Any] = {"alias": _require_alias(model_alias), "texts": list(texts)}
        if fallback_aliases:
            payload["fallbackAliases"] = [_require_alias(a) for a in fallback_aliases if a and a.strip()]
        data = await self._invoke("model/embed", payload)
        if not isinstance(data, dict) or not isinstance(data.get("embeddings"), list):
            raise RuntimeError("Invalid embedding response")
        vectors = [[float(x) for x in vec] for vec in data["embeddings"] if isinstance(vec, list)]
        return EmbeddingResult(
            model=data.get("model"),
            provider=data.get("provider"),
            dimension=int(data.get("dimension") or (len(vectors[0]) if vectors else 0)),
            embeddings=vectors,
        )

    async def embed_one(self, model_alias: str, text: str) -> list[float]:
        res = await self.embed(model_alias, [text])
        if not res.embeddings:
            raise RuntimeError("Embedding response contained no vectors")
        return res.embeddings[0]

    async def rerank(
        self,
        model_alias: str,
        query: str,
        documents: list[str],
        top_n: int | None = None,
        *,
        fallback_aliases: list[str] | None = None,
    ) -> list[RerankItem]:
        if not query or not query.strip():
            raise ValueError("query is required")
        if not documents:
            raise ValueError("documents must not be empty")
        payload: dict[str, Any] = {
            "alias": _require_alias(model_alias),
            "query": query,
            "documents": list(documents),
        }
        if top_n is not None:
            payload["topN"] = top_n
        if fallback_aliases:
            payload["fallbackAliases"] = [_require_alias(a) for a in fallback_aliases if a and a.strip()]
        data = await self._invoke("model/rerank", payload)
        results = data.get("results") if isinstance(data, dict) else None
        if not isinstance(results, list):
            raise RuntimeError("Expected rerank results array")
        return [
            RerankItem(
                index=int(item.get("index", 0)),
                score=float(item.get("score", 0.0)),
                document=item.get("document"),
            )
            for item in results
            if isinstance(item, dict)
        ]

    async def get_prompt(
        self, prompt_key: str, *, version: int | None = None, label: str | None = None
    ) -> PromptTemplateView:
        if not prompt_key or not prompt_key.strip():
            raise ValueError("prompt_key is required")
        payload: dict[str, Any] = {"promptKey": prompt_key.strip()}
        if version is not None:
            payload["version"] = int(version)
        if label:
            payload["label"] = label.strip()
        data = await self._invoke("prompts/get", payload)
        if not isinstance(data, dict):
            raise RuntimeError("Expected prompt template object")
        return PromptTemplateView.from_dict(data)

    async def render_prompt(
        self,
        prompt_key: str,
        variables: dict[str, Any] | None = None,
        *,
        version: int | None = None,
        label: str | None = None,
    ) -> RenderedPrompt:
        if not prompt_key or not prompt_key.strip():
            raise ValueError("prompt_key is required")
        payload: dict[str, Any] = {"promptKey": prompt_key.strip()}
        if version is not None:
            payload["version"] = int(version)
        if label:
            payload["label"] = label.strip()
        if variables is not None:
            payload["variables"] = dict(variables)
        data = await self._invoke("prompts/render", payload)
        if not isinstance(data, dict):
            raise RuntimeError("Expected rendered prompt object")
        return RenderedPrompt.from_dict(data)

    async def search_knowledge(
        self,
        knowledge_alias: str,
        query: str,
        top_k: int = 5,
        *,
        queries: list[str] | None = None,
        context_window_chunks: int | None = None,
    ) -> list[KnowledgeEvidence]:
        payload: dict[str, Any] = {
            "alias": _require_alias(knowledge_alias),
            "query": query,
            "topK": top_k,
        }
        if queries:
            payload["queries"] = [q for q in queries if q and q.strip()]
        if context_window_chunks is not None:
            payload["contextWindowChunks"] = int(context_window_chunks)
        data = await self._invoke("knowledge/search", payload)
        if not isinstance(data, list):
            raise RuntimeError("Expected knowledge evidence list")
        return [KnowledgeEvidence.from_dict(item) for item in data if isinstance(item, dict)]

    async def search(self, knowledge_alias: str, query: str, top_k: int = 5) -> list[KnowledgeEvidence]:
        return await self.search_knowledge(knowledge_alias, query, top_k)

    async def store_put(
        self,
        namespace: list[str] | tuple[str, ...] | str,
        key: str,
        value: dict[str, Any],
        *,
        index_text: str | None = None,
        embedding_alias: str | None = None,
        ttl_seconds: int | None = None,
    ) -> StoreItem:
        if not isinstance(value, dict):
            raise ValueError("Store value must be a dictionary")
        payload: dict[str, Any] = {
            "namespace": _normalize_store_namespace(namespace, allow_empty=False),
            "key": _require_store_key(key),
            "value": dict(value),
        }
        if index_text is not None:
            payload["indexText"] = index_text
        if embedding_alias is not None:
            payload["embeddingAlias"] = _require_alias(embedding_alias)
        if ttl_seconds is not None:
            payload["ttlSeconds"] = int(ttl_seconds)
        data = await self._invoke("store/put", payload)
        if not isinstance(data, dict):
            raise RuntimeError("Expected store item object")
        return StoreItem.from_dict(data)

    async def store_get(
        self, namespace: list[str] | tuple[str, ...] | str, key: str
    ) -> StoreItem | None:
        payload = {
            "namespace": _normalize_store_namespace(namespace, allow_empty=False),
            "key": _require_store_key(key),
        }
        data = await self._invoke("store/get", payload)
        if not isinstance(data, dict) or not data.get("found") or not isinstance(data.get("item"), dict):
            return None
        return StoreItem.from_dict(data["item"])

    async def store_delete(self, namespace: list[str] | tuple[str, ...] | str, key: str) -> bool:
        payload = {
            "namespace": _normalize_store_namespace(namespace, allow_empty=False),
            "key": _require_store_key(key),
        }
        data = await self._invoke("store/delete", payload)
        return bool(isinstance(data, dict) and data.get("deleted"))

    async def store_search(
        self,
        namespace_prefix: list[str] | tuple[str, ...] | str | None = None,
        *,
        query: str | None = None,
        filter: dict[str, Any] | None = None,
        embedding_alias: str | None = None,
        limit: int = 10,
    ) -> list[StoreSearchHit]:
        payload: dict[str, Any] = {"limit": int(limit)}
        ns_prefix = _normalize_store_namespace(namespace_prefix, allow_empty=True)
        if ns_prefix:
            payload["namespacePrefix"] = ns_prefix
        if query and query.strip():
            payload["query"] = query.strip()
        if filter:
            payload["filter"] = dict(filter)
        if embedding_alias:
            payload["embeddingAlias"] = _require_alias(embedding_alias)
        data = await self._invoke("store/search", payload)
        if not isinstance(data, list):
            raise RuntimeError("Expected store search hit list")
        return [StoreSearchHit.from_dict(item) for item in data if isinstance(item, dict)]

    async def store_namespaces(
        self,
        prefix: list[str] | tuple[str, ...] | str | None = None,
        *,
        max_depth: int | None = None,
        limit: int = 50,
    ) -> list[StoreNamespaceSummary]:
        payload: dict[str, Any] = {"limit": int(limit)}
        ns_prefix = _normalize_store_namespace(prefix, allow_empty=True)
        if ns_prefix:
            payload["prefix"] = ns_prefix
        if max_depth is not None:
            payload["maxDepth"] = int(max_depth)
        data = await self._invoke("store/namespaces", payload)
        if not isinstance(data, list):
            raise RuntimeError("Expected store namespace summary list")
        return [StoreNamespaceSummary.from_dict(item) for item in data if isinstance(item, dict)]


class ReachAiClient:
    """Unified async SDK entry point for project resources, published workflows, and code-defined asset sync."""

    def __init__(
        self,
        registry_url: str,
        project_code: str,
        app_key: str,
        app_secret: str,
        http: httpx.AsyncClient | None = None,
    ) -> None:
        self._http = http or httpx.AsyncClient(timeout=120.0, follow_redirects=False, trust_env=False)
        self._owns_http = http is None
        self.resources = ReachAiResources(registry_url, project_code, app_key, app_secret, http=self._http)
        self.workflows = ReachWorkflowClient(registry_url, project_code, app_key, app_secret, http=self._http)
        self.registry_url = self.resources.registry_url
        self.project_code = project_code
        self._app_key = app_key
        self._app_secret = app_secret

    async def close(self) -> None:
        if self._owns_http:
            await self._http.aclose()

    async def __aenter__(self) -> ReachAiClient:
        return self

    async def __aexit__(self, *_: Any) -> None:
        await self.close()

    async def list_available_models(self, alias: str | None = None) -> list[dict[str, Any]]:
        return await self.resources.list_available_models(alias)

    async def upload_model_file(self, alias: str, data: bytes, mime_type: str) -> str:
        return await self.resources.upload_model_file(alias, data, mime_type)

    async def ocr(self, alias: str, file_ref: str) -> dict[str, Any]:
        return await self.resources.ocr(alias, file_ref)

    async def transcribe(self, alias: str, file_ref: str) -> dict[str, Any]:
        return await self.resources.transcribe(alias, file_ref)

    async def synthesize_speech(self, alias: str, text: str, voice: str | None = None) -> bytes:
        return await self.resources.synthesize_speech(alias, text, voice)

    async def generate(self, model_alias: str, prompt: str) -> str:
        return await self.resources.generate(model_alias, prompt)

    async def generate_json(
        self, model_alias: str, prompt: str, response_model: type[ModelT] | None = None
    ) -> ModelT | dict[str, Any]:
        return await self.resources.generate_json(model_alias, prompt, response_model)

    async def chat(
        self,
        model_alias: str,
        messages: list[ChatMessage | dict[str, Any]],
        options: ChatOptions | None = None,
    ) -> ChatCompletion:
        return await self.resources.chat(model_alias, messages, options)

    async def chat_structured(
        self,
        model_alias: str,
        messages: list[ChatMessage | dict[str, Any]],
        schema_or_model: type[ModelT] | dict[str, Any],
        options: ChatOptions | None = None,
    ) -> ModelT | dict[str, Any]:
        return await self.resources.chat_structured(model_alias, messages, schema_or_model, options)

    def stream_chat(
        self,
        model_alias: str,
        messages: list[ChatMessage | dict[str, Any]],
        options: ChatOptions | None = None,
    ) -> AsyncIterator[ChatStreamEvent]:
        return self.resources.stream_chat(model_alias, messages, options)

    async def embed(
        self, model_alias: str, texts: list[str], *, fallback_aliases: list[str] | None = None
    ) -> EmbeddingResult:
        return await self.resources.embed(model_alias, texts, fallback_aliases=fallback_aliases)

    async def embed_one(self, model_alias: str, text: str) -> list[float]:
        return await self.resources.embed_one(model_alias, text)

    async def rerank(
        self,
        model_alias: str,
        query: str,
        documents: list[str],
        top_n: int | None = None,
        *,
        fallback_aliases: list[str] | None = None,
    ) -> list[RerankItem]:
        return await self.resources.rerank(model_alias, query, documents, top_n, fallback_aliases=fallback_aliases)

    async def get_prompt(
        self, prompt_key: str, *, version: int | None = None, label: str | None = None
    ) -> PromptTemplateView:
        return await self.resources.get_prompt(prompt_key, version=version, label=label)

    async def render_prompt(
        self,
        prompt_key: str,
        variables: dict[str, Any] | None = None,
        *,
        version: int | None = None,
        label: str | None = None,
    ) -> RenderedPrompt:
        return await self.resources.render_prompt(prompt_key, variables, version=version, label=label)

    async def search_knowledge(
        self,
        knowledge_alias: str,
        query: str,
        top_k: int = 5,
        *,
        queries: list[str] | None = None,
        context_window_chunks: int | None = None,
    ) -> list[KnowledgeEvidence]:
        return await self.resources.search_knowledge(
            knowledge_alias, query, top_k, queries=queries, context_window_chunks=context_window_chunks
        )

    async def store_put(
        self,
        namespace: list[str] | tuple[str, ...] | str,
        key: str,
        value: dict[str, Any],
        *,
        index_text: str | None = None,
        embedding_alias: str | None = None,
        ttl_seconds: int | None = None,
    ) -> StoreItem:
        return await self.resources.store_put(
            namespace, key, value, index_text=index_text, embedding_alias=embedding_alias, ttl_seconds=ttl_seconds
        )

    async def store_get(self, namespace: list[str] | tuple[str, ...] | str, key: str) -> StoreItem | None:
        return await self.resources.store_get(namespace, key)

    async def store_delete(self, namespace: list[str] | tuple[str, ...] | str, key: str) -> bool:
        return await self.resources.store_delete(namespace, key)

    async def store_search(
        self,
        namespace_prefix: list[str] | tuple[str, ...] | str | None = None,
        *,
        query: str | None = None,
        filter: dict[str, Any] | None = None,
        embedding_alias: str | None = None,
        limit: int = 10,
    ) -> list[StoreSearchHit]:
        return await self.resources.store_search(
            namespace_prefix, query=query, filter=filter, embedding_alias=embedding_alias, limit=limit
        )

    async def store_namespaces(
        self,
        prefix: list[str] | tuple[str, ...] | str | None = None,
        *,
        max_depth: int | None = None,
        limit: int = 50,
    ) -> list[StoreNamespaceSummary]:
        return await self.resources.store_namespaces(prefix, max_depth=max_depth, limit=limit)

    async def run_workflow(
        self,
        workflow_code: str,
        inputs: dict[str, Any] | None = None,
        options: WorkflowRunOptions | None = None,
    ) -> WorkflowExecutionResult:
        return await self.workflows.run(workflow_code, inputs, options)

    async def start_workflow(
        self,
        workflow_code: str,
        inputs: dict[str, Any] | None = None,
        options: WorkflowRunOptions | None = None,
    ) -> WorkflowExecutionResult:
        return await self.workflows.start(workflow_code, inputs, options)

    def stream_workflow(
        self,
        workflow_code: str,
        inputs: dict[str, Any] | None = None,
        options: WorkflowRunOptions | None = None,
    ) -> AsyncIterator[WorkflowStreamEvent]:
        return self.workflows.stream(workflow_code, inputs, options)

    async def signal_workflow(
        self,
        execution_id: str,
        action: str = "submit",
        values: dict[str, Any] | None = None,
        message: str | None = None,
        idempotency_key: str | None = None,
        actor_id: str | None = None,
    ) -> WorkflowExecutionResult:
        return await self.workflows.signal(execution_id, action, values, message, idempotency_key, actor_id)

    async def sync_workflows(self, graphs: list[ReachGraph | dict[str, Any]], *, apply: bool = True) -> dict[str, Any]:
        items = [g.to_definition_dict() if isinstance(g, ReachGraph) else dict(g) for g in graphs]
        return await self._sync_registry_definitions("agent-graphs", "graphs", items, apply=apply)

    async def sync_agents(self, agents: list[ReachAgent | dict[str, Any]], *, apply: bool = True) -> dict[str, Any]:
        items = [a.to_dict() if isinstance(a, ReachAgent) else dict(a) for a in agents]
        return await self._sync_registry_definitions("agents", "agents", items, apply=apply)

    async def _sync_registry_definitions(
        self, resource: str, collection_key: str, items: list[dict[str, Any]], *, apply: bool
    ) -> dict[str, Any]:
        path = f"/api/registry/projects/{quote(self.project_code, safe='')}/{resource}/sync"
        body = {
            "syncId": str(uuid.uuid4()),
            "source": "SDK",
            "apply": bool(apply),
            collection_key: items,
        }
        raw = json.dumps(body, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")
        headers = self.resources._sign_headers("POST", path, raw)
        response = await self._http.post(self.registry_url + path, headers=headers, content=raw)
        response.raise_for_status()
        result = response.json()
        if not isinstance(result, dict) or ("code" in result and str(result["code"]) != "200"):
            raise RuntimeError(f"ReachAI {resource}/sync failed")
        return result.get("data", result) if isinstance(result.get("data"), dict) else result

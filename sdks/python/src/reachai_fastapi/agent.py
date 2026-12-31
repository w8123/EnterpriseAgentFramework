"""Project-owned Agent definition DSL for Python services."""
from __future__ import annotations

import re
from copy import deepcopy
from dataclasses import dataclass, field
from types import MappingProxyType
from typing import Any, Mapping

from .workflow import ReachGraph

_AGENT_CODE_RE = re.compile(r"^[a-z0-9][a-z0-9_-]{0,95}$")
_SKILL_RE = re.compile(r"^[a-z0-9._-]+/[a-z0-9-]+$")


def _required_text(raw: str | None, label: str, limit: int) -> str:
    if raw is None or not raw.strip() or len(raw.strip()) > limit:
        raise ValueError(f"Invalid Agent {label}")
    return raw.strip()


@dataclass(frozen=True)
class ReachAgent:
    """Immutable code-defined ReachAI Agent declaration."""

    code: str
    instructions: str
    model: str
    revision: int = 1
    name: str = ""
    description: str = ""
    managed_executor: str | None = None
    workflows: tuple[str, ...] = ()
    skills: Mapping[str, str] = field(default_factory=lambda: MappingProxyType({}))
    handoff_agents: tuple[str, ...] = ()
    middleware: Mapping[str, Any] = field(default_factory=lambda: MappingProxyType({}))

    business_discovery: Mapping[str, Any] | None = None
    market_tools: tuple[Mapping[str, Any], ...] = ()

    def __post_init__(self) -> None:
        if self.business_discovery is not None:
            sources = deepcopy(dict(self.business_discovery))
            if sources.get("sourceVersion") != 2 or not isinstance(sources.get("ownerEnabled"), bool):
                raise ValueError("Invalid businessDiscovery sourceVersion or ownerEnabled")
            object.__setattr__(self, "business_discovery", MappingProxyType(sources))
        if len(self.market_tools) > 16:
            raise ValueError("At most 16 API Market references")
        seen: set[int] = set()
        for tool in self.market_tools:
            if (any(type(tool.get(k)) is not int or tool[k] <= 0
                    for k in ("connectionId", "connectionRevision", "operationId"))
                    or not isinstance(tool.get("sourceRevision"), str)
                    or not re.fullmatch(r"[a-f0-9]{64}", tool["sourceRevision"])):
                raise ValueError("Invalid API Market reference")
            if tool["connectionId"] in seen:
                raise ValueError("Duplicate API Market connection")
            seen.add(tool["connectionId"])
        object.__setattr__(self, "market_tools", tuple(MappingProxyType(dict(t)) for t in self.market_tools))
        if not _AGENT_CODE_RE.fullmatch(self.code or ""):
            raise ValueError("Agent code must be a lowercase project-local identifier")
        if isinstance(self.revision, bool) or not isinstance(self.revision, int) or self.revision < 1:
            raise ValueError("Agent revision must be positive")
        resolved_name = _required_text(self.name or self.code, "name", 128)
        object.__setattr__(self, "name", resolved_name)
        desc = (self.description or "").strip()
        if desc and len(desc) > 512:
            raise ValueError("Invalid Agent description")
        object.__setattr__(self, "description", desc)
        object.__setattr__(self, "instructions", _required_text(self.instructions, "instructions", 32768))
        object.__setattr__(self, "model", _required_text(self.model, "project model alias", 128))
        if self.managed_executor is not None:
            if not _AGENT_CODE_RE.fullmatch(self.managed_executor):
                raise ValueError("Invalid managed executor alias")
        wf_list: list[str] = []
        for wf in self.workflows:
            ref = _required_text(wf, "workflow code", 128)
            if ref in wf_list:
                raise ValueError(f"Duplicate workflow: {ref}")
            wf_list.append(ref)
        object.__setattr__(self, "workflows", tuple(wf_list))
        skill_map: dict[str, str] = {}
        for qn, ver in dict(self.skills).items():
            if not _SKILL_RE.fullmatch(qn or ""):
                raise ValueError("Skill name must be publisher/name")
            if qn in skill_map:
                raise ValueError(f"Duplicate Skill: {qn}")
            skill_map[qn] = _required_text(ver, "Skill version", 64)
        object.__setattr__(self, "skills", MappingProxyType(skill_map))
        handoffs: list[str] = []
        for target in self.handoff_agents:
            ref = _required_text(target, "handoff agent", 128)
            if ref == self.code:
                raise ValueError(f"Agent cannot handoff to itself: {ref}")
            if ref not in handoffs:
                handoffs.append(ref)
        object.__setattr__(self, "handoff_agents", tuple(handoffs))
        object.__setattr__(self, "middleware", MappingProxyType(dict(self.middleware or {})))

    @classmethod
    def define(cls, code: str) -> ReachAgentBuilder:
        return ReachAgentBuilder(code)

    def to_dict(self) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "code": self.code,
            "revision": self.revision,
            "name": self.name,
            "description": self.description,
            "instructions": self.instructions,
            "model": self.model,
            "workflows": list(self.workflows),
            "skills": dict(self.skills),
        }
        if self.managed_executor is not None:
            payload["managedExecutor"] = self.managed_executor
        if self.handoff_agents:
            payload["handoffAgents"] = list(self.handoff_agents)
        if self.business_discovery is not None:
            payload["businessDiscovery"] = deepcopy(dict(self.business_discovery))
        if self.market_tools:
            payload["marketTools"] = [dict(tool) for tool in self.market_tools]
        if self.middleware:
            payload["middleware"] = dict(self.middleware)
        return payload


class ReachAgentBuilder:
    """Fluent builder producing an immutable :class:`ReachAgent`."""

    def __init__(self, code: str) -> None:
        if not _AGENT_CODE_RE.fullmatch(code or ""):
            raise ValueError("Agent code must be a lowercase project-local identifier")
        self._code = code
        self._revision = 1
        self._name = code
        self._description = ""
        self._instructions: str | None = None
        self._model: str | None = None
        self._managed_executor: str | None = None
        self._workflows: list[str] = []
        self._business_discovery: Mapping[str, Any] | None = None
        self._market_tools: tuple[Mapping[str, Any], ...] = ()
        self._skills: dict[str, str] = {}
        self._handoff_agents: list[str] = []
        self._middleware: dict[str, Any] = {}

    def revision(self, value: int) -> ReachAgentBuilder:
        if isinstance(value, bool) or value < 1:
            raise ValueError("Agent revision must be positive")
        self._revision = value
        return self

    def name(self, value: str) -> ReachAgentBuilder:
        self._name = _required_text(value, "name", 128)
        return self

    def description(self, value: str) -> ReachAgentBuilder:
        self._description = "" if not value or not value.strip() else _required_text(value, "description", 512)
        return self

    def instructions(self, value: str) -> ReachAgentBuilder:
        self._instructions = value
        return self

    def model(self, project_model_alias: str) -> ReachAgentBuilder:
        self._model = project_model_alias
        return self

    def managed_executor(self, project_alias: str) -> ReachAgentBuilder:
        if not _AGENT_CODE_RE.fullmatch(project_alias or ""):
            raise ValueError("Invalid managed executor alias")
        self._managed_executor = project_alias
        return self

    def workflow(self, workflow_or_code: str | ReachGraph) -> ReachAgentBuilder:
        code = workflow_or_code.workflow_code if isinstance(workflow_or_code, ReachGraph) else workflow_or_code
        ref = _required_text(code, "workflow code", 128)
        if ref in self._workflows:
            raise ValueError(f"Duplicate workflow: {ref}")
        self._workflows.append(ref)
        return self

    def skill(self, qualified_name: str, version: str) -> ReachAgentBuilder:
        if not _SKILL_RE.fullmatch(qualified_name or ""):
            raise ValueError("Skill name must be publisher/name")
        if qualified_name in self._skills:
            raise ValueError(f"Duplicate Skill: {qualified_name}")
        self._skills[qualified_name] = _required_text(version, "Skill version", 64)
        return self

    def handoff(self, agent_or_code: str | ReachAgent) -> ReachAgentBuilder:
        target = agent_or_code.code if isinstance(agent_or_code, ReachAgent) else agent_or_code
        ref = _required_text(target, "handoff agent", 128)
        if ref == self._code:
            raise ValueError(f"Agent cannot handoff to itself: {ref}")
        if ref not in self._handoff_agents:
            self._handoff_agents.append(ref)
        return self

    def context_prompt_template(self, template: str) -> ReachAgentBuilder:
        self._middleware["contextPromptTemplate"] = _required_text(template, "contextPromptTemplate", 8000)
        return self

    def deny_tools(self, *tool_names: str) -> ReachAgentBuilder:
        cleaned = [t.strip() for t in tool_names if t and t.strip()]
        if cleaned:
            self._middleware["deniedTools"] = cleaned
        return self

    def allow_tools_for_role(self, role_code: str, *tool_names: str) -> ReachAgentBuilder:
        role = _required_text(role_code, "role_code", 64)
        by_role = self._middleware.setdefault("allowedToolsByRole", {})
        by_role[role] = [t.strip() for t in tool_names if t and t.strip()]
        return self

    def before_model_capability(self, qualified_name: str) -> ReachAgentBuilder:
        self._middleware["beforeModelCapability"] = _required_text(qualified_name, "beforeModelCapability", 192)
        return self

    def after_model_capability(self, qualified_name: str) -> ReachAgentBuilder:
        self._middleware["afterModelCapability"] = _required_text(qualified_name, "afterModelCapability", 192)
        return self

    def redact_pii(self, *pii_types: str) -> ReachAgentBuilder:
        cleaned = [t.strip().upper() for t in pii_types if t and t.strip()]
        if cleaned:
            self._middleware["redactPii"] = cleaned
        return self

    def output_blocked_keywords(self, *keywords: str) -> ReachAgentBuilder:
        cleaned = [k.strip() for k in keywords if k and k.strip()]
        if cleaned:
            self._middleware["blockedKeywords"] = cleaned
        return self

    def output_blocked_regexes(self, *regexes: str) -> ReachAgentBuilder:
        cleaned = [r.strip() for r in regexes if r and r.strip()]
        if cleaned:
            self._middleware["blockedRegexes"] = cleaned
        return self

    def output_block_message(self, message: str) -> ReachAgentBuilder:
        self._middleware["blockMessage"] = _required_text(message, "blockMessage", 512)
        return self

    def business_discovery(self, config: Mapping[str, Any]) -> ReachAgentBuilder:
        self._business_discovery = config
        return self

    def market_tools(self, references: list[Mapping[str, Any]]) -> ReachAgentBuilder:
        self._market_tools = tuple(references)
        return self

    def build(self) -> ReachAgent:
        return ReachAgent(
            code=self._code,
            revision=self._revision,
            name=self._name,
            description=self._description,
            instructions=self._instructions or "",
            model=self._model or "",
            managed_executor=self._managed_executor,
            workflows=tuple(self._workflows),
            skills=dict(self._skills),
            handoff_agents=tuple(self._handoff_agents),
            middleware=dict(self._middleware),
            business_discovery=self._business_discovery,
            market_tools=self._market_tools,
        )

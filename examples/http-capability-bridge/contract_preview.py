"""Offline test fixture for non-dispatching input checks.

These methods live under their own name and never call the underlying operation.
The original method and approval rules remain untouched. Do not pass transport,
credentials, or session objects to a checker.
"""
import inspect
import json
import re
import secrets
from copy import deepcopy
import httpx
from pydantic import ConfigDict, Field, create_model
from reachai_fastapi import ReachAI, ReachAIOptions


class OfflinePreviewSDK(ReachAI):
    """Use synthetic credentials and reject all registry traffic, including sync."""

    def __init__(self):
        def no_network(request):
            raise AssertionError("offline previews must not contact the registry")

        options = ReachAIOptions("http://registry.test", "demo", "http://bridge.test",
                                 app_key="preview-test", app_secret=secrets.token_hex(32))
        client = httpx.AsyncClient(transport=httpx.MockTransport(no_network), trust_env=False)
        super().__init__(options, http_client=client)

PREFIX = "preview."
SCALARS = {"string": str, "integer": int, "number": float, "boolean": bool}
PRIVATE = re.compile(r"(?i)^(?:authorization|cookie|set-cookie|password|.*secret|.*token|api.?key|__proto__|constructor|prototype)$")
NAME = re.compile(r"[A-Za-z0-9_.-]{1,184}")


def _public(fields):
    names = set()
    for p in fields:
        name = p["name"]
        if p.get("in") == "header" or PRIVATE.fullmatch(name):
            continue
        if not NAME.fullmatch(name) or name in names:
            raise ValueError("Invalid contract field")
        names.add(name)
        yield p


def _type(p, model, depth=0):
    if depth > 12:
        raise ValueError("Review deeply nested inputs before preview")
    array = p["type"] == "array"
    kind = p.get("items") if array else p["type"]
    if kind == "object" and p.get("fields"):
        attrs = {}
        for i, entry in enumerate(_public(p["fields"])):
            typ = _type(entry, f"{model}_{i}", depth+1)
            required = bool(entry.get("required"))
            attrs[f"field_{i}"] = (typ if required else typ | None,
                                   Field(... if required else None, alias=entry["name"]))
        typ = create_model(model, __config__=ConfigDict(extra="forbid", allow_inf_nan=False), **attrs)
    else:
        # Unresolved inputs are descriptions only, never parsed as commands or files.
        typ = SCALARS.get(kind, str)
    return list[typ] if array else typ


def _describe(schema, fields):
    source = {x["name"]: x for x in _public(fields)}
    for item in schema:
        p = source[item["name"]]
        description = p.get("description") or ""
        if p["type"] == "binary":
            description = "只说明所需附件，未收到文件时请追问。禁止传入文件内容或本机路径。" + description
        if (p["type"] == "object" or (p["type"] == "array" and p.get("items") not in SCALARS)) and not p.get("fields"):
            description = "结构未完整声明，只能说明预期结构，不代表已校验内部字段。" + description
        item["description"] = description[:400]
        _describe(item.get("children", []), p.get("fields", []))


def _value(v):
    if isinstance(v, list):
        return [_value(x) for x in v]
    if hasattr(v, "model_dump"):
        return v.model_dump(mode="json", by_alias=True, exclude_unset=True)
    return v


def _declare(sdk, record, observer):
    target = record["name"]
    name = PREFIX + target
    if not NAME.fullmatch(target):
        raise ValueError("Invalid operation name")
    params = list(_public(record["params"]))
    aliases = {}
    signature = []
    types = {"return": str}
    for i, p in enumerate(params):
        key = f"arg{i}"
        aliases[key] = p["name"]
        typ = _type(p, f"Preview_{i}")
        types[key] = typ if p["required"] else typ | None
        signature.append(inspect.Parameter(key, inspect.Parameter.KEYWORD_ONLY, annotation=types[key],
                         default=inspect.Parameter.empty if p["required"] else None))

    matched = record.get("matched") is True
    effect = record.get("effect") or "UNKNOWN"
    verb = record.get("verb") or "UNKNOWN"
    channel = record.get("transport", "unknown")
    if not matched:
        note = "仅有声明，未匹配运行服务，无法执行，不可推测参数或结果。"
    elif channel == "multipart":
        note = "文件导入预演，仅说明附件条件，不得上传。"
    elif channel == "download":
        note = "下载条件预演，不会返回文件。"
    else:
        note = "仅校验输入及制定计划，不读业务数据、不执行、不送审。"
    description = f"{record['description']}。{note}源操作 {verb} {effect}。"
    if any(p.get("in") == "header" for p in record["params"]):
        description += "身份由服务端提供，不索要认证头。"

    async def preview(**kwargs):
        inputs = {aliases[k]: _value(v) for k, v in kwargs.items() if v is not None}
        if observer is not None:
            observer(name, inputs)
        return json.dumps(dict(
            mode="PLAN_ONLY", executed=False, submitted=False, sourceEffect=effect,
            sourceMethod=verb, matched=matched, supplied=list(inputs),
            message=note+"仅能确认已声明参数的格式，不代表业务校验通过。后续依赖请说明，不能编造前序结果。"
        ), ensure_ascii=False)

    preview.__signature__ = inspect.Signature(signature, return_annotation=str)
    preview.__annotations__ = types
    preview.__qualname__ = name
    sdk.capability(name=name, title=("预演 · " + record["label"])[:123],
                   description=description[:920], side_effect="READ",
                   parameter_names=aliases, business_identity_required=True)(preview)
    _describe(sdk.catalog.find(name).registration["parameters"], params)
    return name


def register_previews(sdk, inventory, selected, *, observer=None):
    """Never attach test capabilities to a business project's SDK instance."""
    if not isinstance(sdk, OfflinePreviewSDK):
        raise ValueError("contract checks require an isolated OfflinePreviewSDK")
    records = deepcopy(list(inventory))
    names = [r["name"] for r in records]
    chosen = frozenset(selected)
    if len({n.casefold() for n in names}) != len(names) or not chosen.issubset(names):
        raise ValueError("Ambiguous inventory or unknown selection")
    known = {r.casefold() for r in names}
    if any((PREFIX+n).casefold() in known for n in chosen):
        raise ValueError("Preview name conflicts with an existing method")
    return frozenset(_declare(sdk, r, observer) for r in records if r["name"] in chosen)

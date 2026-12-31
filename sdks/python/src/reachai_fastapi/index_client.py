"""Signed business-index operations. Only the host can authorize business rows."""
from __future__ import annotations

import inspect
import json
import math
import re
from typing import Any, Awaitable, Callable, Mapping, TypeVar

Body = dict[str, Any]
T = TypeVar("T")


def _text(value: Any) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _integer(value: Any, minimum: int = 0) -> bool:
    return type(value) is int and minimum <= value <= 2**63 - 1


async def _resolve(value: Any) -> Any:
    return await value if inspect.isawaitable(value) else value


class IndexWriteError(RuntimeError):
    """No checkpoint was advanced. Inspect receipt.items before replaying a page."""

    def __init__(self, receipt: Body):
        super().__init__("Business index write rejected or incomplete")
        self.receipt = receipt


class BusinessIndex:
    def __init__(self, project: str, code: str, post: Callable[[str, Body], Awaitable[Body]]):
        if not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,95}", project) or not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{1,62}", code):
            raise ValueError("invalid business index path")
        self._path = f"/api/knowledge-ingress/projects/{project}/biz-index/{code}/"
        self._code = code
        self._post = post

    async def _send(self, operation: str, body: Body) -> Body:
        reply = await self._post(self._path + operation, body)
        if not isinstance(reply, dict) or reply.get("code") != 200 or not isinstance(reply.get("data"), dict):
            raise RuntimeError("Invalid business index response")
        return reply["data"]

    async def declare(self, definition: Body) -> Body:
        schema = definition["fieldSchema"]
        if isinstance(schema, dict):
            definition = {**definition, "fieldSchema": json.dumps(schema, ensure_ascii=False, allow_nan=False)}
        data = await self._send("declare", definition)
        if data.get("indexCode") != self._code or data.get("status") not in ("PENDING", "ACTIVE", "CONFLICT"):
            raise RuntimeError("Invalid index declaration response")
        return data

    async def _write(self, operation: str, records: list[Body]) -> Body:
        if not 1 <= len(records) <= 500:
            raise ValueError("Expected 1..500 records")
        expected = []
        for record in records:
            key, rev = record.get("bizId"), record.get("revision")
            if not _text(key) or not _integer(rev, 1) or (operation != "delete" and not isinstance(record.get("fields"), dict)):
                raise ValueError("Expected bizId, positive integer revision and upsert fields")
            expected.append((key, rev))
        data = await self._send(operation, {"items": records} if operation == "batch" else records[0])
        items = data.get("items")
        if not isinstance(items, list) or len(items) != len(expected):
            raise IndexWriteError(data)
        accepted = 0
        for row, (key, rev) in zip(items, expected):
            if (not isinstance(row, dict) or row.get("bizId") != key or not _integer(row.get("revision"), 1)
                    or row["revision"] != rev or row.get("status") not in ("ACCEPTED", "UNCHANGED")):
                raise IndexWriteError(data)
            accepted += int(row["status"] == "ACCEPTED")
        counts = {"received": len(items), "accepted": accepted, "unchanged": len(items) - accepted, "failed": 0}
        if any(not _integer(data.get(k)) or data[k] != v for k, v in counts.items()):
            raise IndexWriteError(data)
        return data

    async def upsert(self, record: Body) -> Body:
        return await self._write("upsert", [record])

    async def batch_upsert(self, records: list[Body]) -> Body:
        return await self._write("batch", records)

    async def delete(self, biz_id: str, revision: int) -> Body:
        return await self._write("delete", [{"bizId": biz_id, "revision": revision}])

    async def deliver(self, event: Body) -> Body:
        """Replay the original committed change, preserving its revision and content."""
        record = event["record"]
        if event["operation"] == "UPSERT":
            return await self.upsert(record)
        if event["operation"] == "DELETE":
            return await self.delete(record["bizId"], record["revision"])
        raise ValueError("Expected UPSERT or DELETE")

    async def initialize(self, cursor: str | None, load_page: Callable, checkpoint: Callable) -> int:
        count = 0
        seen = {cursor}
        while True:
            page = await _resolve(load_page(cursor))
            items = page["items"]
            if not isinstance(items, list):
                raise ValueError("Expected an items array")
            if not items:
                return count
            next_cursor = page.get("nextCursor")
            if not _text(next_cursor) or next_cursor in seen:
                raise ValueError("Page cursor did not advance")
            await self.batch_upsert(items)
            await _resolve(checkpoint(next_cursor))
            seen.add(next_cursor)
            cursor = next_cursor
            count += len(items)

    async def status(self, *biz_ids: str) -> list[Body]:
        if not 1 <= len(biz_ids) <= 100 or not all(map(_text, biz_ids)):
            raise ValueError("Expected 1..100 IDs")
        items = (await self._send("status", {"bizIds": list(biz_ids)})).get("items")
        if not isinstance(items, list) or len(items) != len(biz_ids):
            raise RuntimeError("Incomplete index status")
        for row, key in zip(items, biz_ids):
            if (not isinstance(row, dict) or row.get("bizId") != key
                    or row.get("status") not in ("PENDING", "READY", "FAILED", "DELETED", "MISSING")
                    or (row["status"] != "MISSING" and not _integer(row.get("revision"), 1))):
                raise RuntimeError("Invalid index status")
        return items

    async def search(self, query: Body) -> list[Body]:
        limit = query.get("topK", 10)
        if (not _integer(limit, 1) or limit > 50
                or _text(query.get("query")) == _text(query.get("similarBizId"))):
            raise ValueError("Expected query or similarBizId and topK in 1..50")
        data = await self._send("search", {**query, "topK": limit})
        rows = data.get("results")
        if not _integer(data.get("costMs")) or not isinstance(rows, list) or len(rows) > limit:
            raise RuntimeError("Invalid search response")
        candidates = []
        for row in rows:
            if (not isinstance(row, dict) or not _text(row.get("bizId")) or not _text(row.get("sourceVersion"))
                    or type(row.get("score")) not in (int, float) or not math.isfinite(row["score"])):
                raise RuntimeError("Invalid index candidate")
            candidates.append({k: row[k] for k in ("bizId", "score", "sourceVersion")})
        return candidates

    async def similar(self, biz_id: str, top_k: int = 10) -> list[Body]:
        return await self.search({"similarBizId": biz_id, "topK": top_k})

    async def search_visible(self, query: Body,
                             load_visible: Callable[[list[str]], Mapping[str, T] | Awaitable[Mapping[str, T]]]) -> list[T]:
        """Load each candidate at most once, returning only rows explicitly allowed by the host."""
        target = limit = query.get("topK", 10)
        seen: set[str] = set()
        result: list[T] = []
        for _ in range(3):
            hits = await self.search({**query, "topK": limit})
            ids = list(dict.fromkeys(hit["bizId"] for hit in hits if hit["bizId"] not in seen))
            if ids:
                seen.update(ids)
                rows = await _resolve(load_visible(ids.copy()))
                if not isinstance(rows, Mapping):
                    raise TypeError("Expected an ID to authorized row mapping")
                result.extend(rows[k] for k in ids if k in rows and rows[k] is not None)
            if len(result) >= target or len(hits) < limit or limit == 50:
                break
            limit = min(limit * 2, 50)
        return result[:target]

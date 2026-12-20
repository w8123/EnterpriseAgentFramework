"""P2 developer-platform tests for Python SDK: ReachStore cross-session entity store and advanced RAG options."""
from __future__ import annotations

import json
import httpx
import pytest

from reachai_fastapi import ReachAiClient


@pytest.mark.anyio
async def test_python_sdk_store_and_advanced_knowledge_search() -> None:
    seen: list[tuple[str, dict]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content.decode("utf-8"))
        path = request.url.path
        seen.append((path, body))
        if path.endswith("/store/put"):
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": {
                        "projectCode": "crm-service",
                        "namespace": ["customer", "cust_1024"],
                        "namespacePath": "customer/cust_1024",
                        "key": "prefs",
                        "value": {"tier": "VIP"},
                        "contentDigest": "digest_1",
                        "embeddingModel": "bge-m3",
                    },
                },
            )
        if path.endswith("/store/get"):
            if body.get("key") == "missing":
                return httpx.Response(200, json={"code": 200, "data": {"found": False, "item": None}})
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": {
                        "found": True,
                        "item": {
                            "projectCode": "crm-service",
                            "namespace": ["customer", "cust_1024"],
                            "namespacePath": "customer/cust_1024",
                            "key": "prefs",
                            "value": {"tier": "VIP"},
                        },
                    },
                },
            )
        if path.endswith("/store/search"):
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": [
                        {
                            "namespace": ["customer", "cust_1024"],
                            "namespacePath": "customer/cust_1024",
                            "key": "prefs",
                            "value": {"tier": "VIP"},
                            "score": 0.91,
                            "matchType": "HYBRID",
                        }
                    ],
                },
            )
        if path.endswith("/store/namespaces"):
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": [{"namespace": ["customer"], "namespacePath": "customer", "itemCount": 2}],
                },
            )
        if path.endswith("/store/delete"):
            return httpx.Response(200, json={"code": 200, "data": {"deleted": True}})
        if path.endswith("/knowledge/search"):
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": [
                        {
                            "chunkId": "c1",
                            "fileId": "f1",
                            "title": "Policy",
                            "score": 0.85,
                            "content": "clause",
                            "sectionPath": "3.2",
                            "parentContext": "expanded parent section",
                        }
                    ],
                },
            )
        return httpx.Response(404)

    transport = httpx.MockTransport(handler)
    async with httpx.AsyncClient(transport=transport) as http:
        client = ReachAiClient("https://reach.example.com", "crm-service", "ak", "sk", http=http)

        item = await client.store_put(
            ["customer", "cust_1024"],
            "prefs",
            {"tier": "VIP"},
            embedding_alias="default_embed",
            ttl_seconds=1800,
        )
        assert item.namespace == ("customer", "cust_1024")
        assert item.value["tier"] == "VIP"

        got = await client.store_get("customer/cust_1024", "prefs")
        assert got is not None and got.key == "prefs"
        assert await client.store_get("customer/cust_1024", "missing") is None

        hits = await client.store_search(
            ["customer"],
            query="VIP",
            filter={"tier": "VIP"},
            embedding_alias="default_embed",
            limit=5,
        )
        assert len(hits) == 1
        assert hits[0].match_type == "HYBRID"

        ns = await client.store_namespaces(prefix="customer", max_depth=1, limit=10)
        assert len(ns) == 1 and ns[0].item_count == 2

        assert await client.store_delete(["customer", "cust_1024"], "prefs") is True

        ev = await client.search_knowledge(
            "kb_policy",
            "refund",
            top_k=3,
            queries=["cold chain refund"],
            context_window_chunks=1,
        )
        assert len(ev) == 1
        assert ev[0].parent_context == "expanded parent section"
        assert seen[-1][1]["contextWindowChunks"] == 1

        with pytest.raises(ValueError):
            await client.store_get("customer/../secret", "prefs")

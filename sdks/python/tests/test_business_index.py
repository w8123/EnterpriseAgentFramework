import hashlib
import json

import httpx
import pytest

from reachai_fastapi import IndexWriteError, ReachAiClient, ReachAI, ReachAIOptions
from reachai_fastapi.protocol import body_signature


@pytest.mark.asyncio
async def test_signed_index_writes_match_exact_sent_bytes():
    observed = []
    async def upstream(request):
        observed.append(request)
        return httpx.Response(200, json={'code': 200, 'data': receipt("订单一")})
    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as http:
        sdk = ReachAI(ReachAIOptions('http://registry', 'demo', 'http://host', app_key='key', app_secret='secret'), http_client=http)
        await sdk.business_index('orders').upsert({'bizId': '订单一', 'revision': 1, 'fields': {'value': 4}})
        req = observed[0]
        assert req.headers['X-ReachAI-Body-SHA256'] == hashlib.sha256(req.content).hexdigest()
        assert req.headers['X-ReachAI-Signature'] == body_signature('POST', req.url.path, 'demo', 'key', req.headers['X-ReachAI-Timestamp'], req.headers['X-ReachAI-Nonce'], req.content, 'secret')
        assert 'X-ReachAI-Body-Signature' not in req.headers


def receipt(key, status="ACCEPTED"):
    return {"received": 1, "accepted": int(status == "ACCEPTED"), "unchanged": int(status == "UNCHANGED"),
            "failed": int(status == "STALE"), "items": [{"bizId": key, "revision": 1, "status": status}]}


@pytest.mark.asyncio
async def test_signed_search_visible_and_replay():
    batches, checkpoints = [], []
    replies = [receipt("1", "UNCHANGED"), receipt("1", "STALE"), {"received": 1}, receipt("other"), {}]

    def upstream(request):
        body = json.loads(request.content)
        if request.url.path.endswith("/search"):
            hits = [{"bizId": str(k), "score": 0.8, "sourceVersion": "1", "text": "private"}
                    for k in range(body["topK"])]
            return httpx.Response(200, json={"code": 200, "data": {"results": hits, "costMs": 10}})
        return httpx.Response(200, json={"code": 200, "data": replies.pop(0)})

    async def visible(ids):
        batches.append(ids)
        return {"3": "three", "2": "two", "extra": "forbidden"}

    record = {"bizId": "1", "revision": 1, "fields": {"name": "采购订单"}}
    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as http:
        client = ReachAiClient("http://registry", "orders", "key", "secret", http)
        index = client.business_index("orders")
        assert await index.search_visible({"query": "采购", "topK": 2}, visible) == ["two", "three"]
        assert batches == [["0", "1"], ["2", "3"]]
        assert "text" not in (await index.similar("abc", 1))[0]
        assert await index.search_visible({"query": "采购", "topK": 1}, lambda ids: {}) == []
        assert (await index.deliver({"operation": "UPSERT", "record": record}))["unchanged"] == 1
        for _ in range(4):
            with pytest.raises(IndexWriteError):
                await index.initialize(None, lambda cursor: {"items": [record], "nextCursor": "1"}, checkpoints.append)
        assert not checkpoints
        with pytest.raises(ValueError):
            await index.delete("1", 0)

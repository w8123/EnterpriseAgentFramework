"""Run the sample as a host through the SDK's verified FastAPI invocation route."""
from pathlib import Path

import httpx
import pytest

from reachai_fastapi import ReachAIOptions
from test_integration import make_token


@pytest.mark.asyncio
async def test_index_example_scopes_read_to_signed_employee_and_committed_snapshot(monkeypatch):
    monkeypatch.syspath_prepend(str(Path(__file__).resolve().parents[1] / "examples"))
    from business_index import DemoPlatform, Orders, mount_orders

    orders, platform = Orders(), DemoPlatform()
    options = ReachAIOptions("http://registry.invalid", "demo", "http://host.invalid", app_key="key", app_secret="secret")
    async with httpx.AsyncClient(transport=httpx.MockTransport(platform)) as upstream:
        app, index = mount_orders(options, orders, upstream)
        assert await index.initialize(None, orders.page, orders.checkpoint) == 4
        assert await index.initialize(orders.cursor, orders.page, orders.checkpoint) == 0
        assert all("owner" not in row and "tenant" not in row for row in platform.records.values())
        orders.commit_rename("O-3", "采购新订单")
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://host.invalid") as host:
            async def call(user, tenant, query="采购", **extra):
                token = make_token(user=user, tenant=tenant, capability="orders.search")
                return await host.post("/reachai/capabilities/orders.search/invoke",
                                       headers={"X-ReachAI-Invocation-Token": token}, json={"query": query, **extra})

            assert (await call("", "a")).status_code == 401
            assert (await call("alice", "outside")).status_code == 403
            assert (await call("bob", "a", userId="alice")).status_code == 400
            assert (await call("alice", "a", "新订单")).json() == []
            # An outdated index may suggest O-3. The employee sees the current authorized business value.
            assert (await call("alice", "a")).json() == [
                {"id": "O-3", "name": "采购新订单"}, {"id": "O-4", "name": "采购单四"}]
            assert (await call("alice", "b")).json() == [{"id": "O-2", "name": "采购单二"}]
            assert (await call("bob", "a")).json() == [{"id": "O-1", "name": "采购单一"}]
            await orders.deliver_committed(index)
            assert not orders.outbox and platform.records["O-3"]["revision"] == 2
            assert (await call("alice", "a", "新订单")).json() == [{"id": "O-3", "name": "采购新订单"}]

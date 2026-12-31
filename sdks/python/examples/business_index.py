"""可直接运行的订单索引示例。仅使用内存订单和模拟平台，不读取环境凭据。"""
from __future__ import annotations

import asyncio
import json
from dataclasses import dataclass, replace

import httpx
from fastapi import FastAPI
from pydantic import BaseModel
from reachai_fastapi import BusinessIndex, ReachAI, ReachAIOptions, current_invocation


class OrderView(BaseModel):
    id: str
    name: str


@dataclass(frozen=True)
class Order:
    id: str
    tenant: str
    owner: str
    name: str
    revision: int = 1

    def projection(self) -> dict:
        return {"bizId": self.id, "revision": self.revision, "fields": {"name": self.name}}


class Orders:
    """生产接入时用宿主业务库、权限服务、持久化断点和事务内事件表替换。"""

    def __init__(self):
        self.members = {("a", "alice"), ("a", "bob"), ("b", "alice")}
        self.rows = {
            "O-1": Order("O-1", "a", "bob", "采购单一"),
            "O-2": Order("O-2", "b", "alice", "采购单二"),
            "O-3": Order("O-3", "a", "alice", "采购单三"),
            "O-4": Order("O-4", "a", "alice", "采购单四"),
        }
        self.cursor = None
        self.outbox = []

    def page(self, cursor: str | None) -> dict:
        keys = [key for key in sorted(self.rows) if cursor is None or key > cursor][:2]
        return {"items": [self.rows[key].projection() for key in keys], "nextCursor": keys[-1] if keys else None}

    def checkpoint(self, cursor: str) -> None:
        self.cursor = cursor

    def commit_rename(self, key: str, name: str) -> None:
        # 在同一业务事务中保存更新与对应事件。这里仅模拟事务提交的结果。
        old = self.rows[key]
        new = replace(old, name=name, revision=old.revision + 1)
        self.rows[key] = new
        self.outbox.append({"operation": "UPSERT", "record": new.projection()})

    async def deliver_committed(self, index: BusinessIndex) -> None:
        while self.outbox:
            await index.deliver(self.outbox[0])
            self.outbox.pop(0)  # 失败时保持原修订号和内容，留给宿主任务重试。

    def load_visible(self, tenant: str, user: str, ids: list[str]) -> dict[str, OrderView]:
        # 实际宿主用一条带租户、行权限和 ID 集合条件的查询，只投影可展示的字段。
        return {key: OrderView(id=key, name=row.name) for key, row in self.rows.items()
                if key in ids and row.tenant == tenant and row.owner == user}


def mount_orders(options: ReachAIOptions, orders: Orders, http: httpx.AsyncClient) -> tuple[FastAPI, BusinessIndex]:
    async def bridge(identity, call_next):
        if (identity.tenant_id, identity.external_user_id) not in orders.members:
            raise PermissionError("Unknown employee")
        return await call_next()

    reach = ReachAI(options, security_bridge=bridge, http_client=http)
    index = reach.business_index("orders")

    @reach.capability(name="orders.search", title="查询我的订单", side_effect="READ", business_identity_required=True)
    async def search(query: str) -> list[OrderView]:
        identity = current_invocation.get()
        if not identity or not identity.tenant_id or not identity.external_user_id:
            raise PermissionError("Verified employee required")
        return await index.search_visible(
            {"query": query, "topK": 2},
            lambda ids: orders.load_visible(identity.tenant_id, identity.external_user_id, ids),
        )

    app = FastAPI()
    reach.mount(app)
    return app, index


class DemoPlatform:
    """模拟索引已获授权，写入后立即可查。仅用于本文件演示。"""

    def __init__(self):
        self.records = {}

    def __call__(self, request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        op = request.url.path.split("/")[-1]
        if op == "search":
            hits = [{"bizId": key, "score": 1, "sourceVersion": str(row["revision"])}
                    for key, row in self.records.items() if body["query"] in row["fields"]["name"]]
            data = {"results": hits[:body["topK"]], "costMs": 1}
        elif op in ("upsert", "batch"):
            items = []
            for row in body.get("items", [body]):
                key = row["bizId"]
                previous = self.records.get(key)
                if previous == row:
                    status = "UNCHANGED"
                elif previous and row["revision"] <= previous["revision"]:
                    status = "STALE"
                else:
                    self.records[key] = row
                    status = "ACCEPTED"
                items.append({"bizId": key, "revision": row["revision"], "status": status})
            data = {"items": items, "received": len(items), "accepted": sum(i["status"] == "ACCEPTED" for i in items),
                    "unchanged": sum(i["status"] == "UNCHANGED" for i in items),
                    "failed": sum(i["status"] == "STALE" for i in items)}
        else:
            return httpx.Response(404)
        return httpx.Response(200, json={"code": 200, "data": data})


async def main():
    orders = Orders()
    options = ReachAIOptions("http://registry.invalid", "demo", "http://host.invalid",
                             app_key="fixture", app_secret="fixture-only")
    async with httpx.AsyncClient(transport=httpx.MockTransport(DemoPlatform())) as http:
        app, index = mount_orders(options, orders, http)
        total = await index.initialize(orders.cursor, orders.page, orders.checkpoint)
        orders.commit_rename("O-3", "采购单三（已更新）")
        await orders.deliver_committed(index)
        print(f"已初始化 {total} 条订单，断点 {orders.cursor}。已挂载 orders.search 只读能力。")
        # 模拟宿主已确认的登录用户。Agent 和 Workflow 调用则由上面的签名身份桥提供用户。
        rows = await index.search_visible({"query": "采购", "topK": 2}, lambda ids: orders.load_visible("a", "alice", ids))
        print([row.model_dump() for row in rows])


if __name__ == "__main__":
    asyncio.run(main())

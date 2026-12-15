"""Tests for Python ReachAiResources, ReachAiClient, ReachAgent, and LocalGraphRunner."""
from __future__ import annotations

import hashlib
import json

import httpx
import pytest
from pydantic import BaseModel

from reachai_fastapi import (
    ChatMessage,
    ChatOptions,
    LocalGraphRunner,
    LocalLlmTurn,
    LocalToolCall,
    ReachAgent,
    ReachAiClient,
    ReachGraph,
    ToolDefinition,
    WorkflowRunOptions,
)
from reachai_fastapi.protocol import body_signature


class OrderSummary(BaseModel):
    summary: str
    refund_amount: float


def lookup_order(order_id: str, include_items: bool = False) -> dict:
    """Query an ERP order by ID."""
    return {"order_id": order_id, "include_items": include_items}


@pytest.mark.asyncio
async def test_reachai_client_resources_streaming_workflows_and_definition_sync():
    captured_paths: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        body = request.content
        captured_paths.append(request.url.path)
        expected = body_signature(
            request.method,
            request.url.path,
            "erp",
            "app_k1",
            request.headers["x-reachai-timestamp"],
            request.headers["x-reachai-nonce"],
            body,
            "sec_123",
        )
        assert request.headers["x-reachai-signature"] == expected
        assert request.headers["x-reachai-body-sha256"] == hashlib.sha256(body).hexdigest()
        payload = json.loads(body.decode("utf-8")) if body else {}

        if request.url.path == "/api/project-resources/erp/model/generate":
            if payload.get("format") == "json":
                return httpx.Response(200, json={"code": 200, "data": {"summary": "JSON摘要", "refund_amount": 12.5}})
            return httpx.Response(200, json={"code": 200, "data": "纯文本摘要"})

        if request.url.path == "/api/project-resources/erp/model/chat":
            if payload.get("responseFormat") == "json_schema":
                assert payload["schemaRepairRetries"] == 1
                assert "summary" in payload["jsonSchema"]["properties"]
                return httpx.Response(
                    200,
                    json={
                        "code": 200,
                        "data": {
                            "content": '{"summary":"退款核准","refund_amount":88.5}',
                            "structuredOutput": {"summary": "退款核准", "refund_amount": 88.5},
                            "schemaRepairAttempts": 1,
                            "finishReason": "stop",
                        },
                    },
                )
            assert payload["tools"][0]["function"]["name"] == "lookup_order"
            assert payload["messages"][1]["imageUrls"] == ["https://img.internal/1.png"]
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": {
                        "content": "",
                        "finishReason": "tool_calls",
                        "toolCalls": [
                            {
                                "id": "tc_1",
                                "type": "function",
                                "function": {"name": "lookup_order", "arguments": '{"order_id":"ORD-88"}'},
                            }
                        ],
                        "usage": {"promptTokens": 15, "completionTokens": 9, "totalTokens": 24},
                    },
                },
            )

        if request.url.path == "/api/project-resources/erp/model/chat/stream":
            sse = (
                'data: {"type":"reasoning.delta","text":"先核对条款"}\n\n'
                'data: {"type":"content.delta","text":"已通过"}\n\n'
                'data: {"type":"usage","usage":{"promptTokens":8,"completionTokens":3,"totalTokens":11}}\n\n'
                'data: {"type":"completed","finishReason":"stop"}\n\n'
            )
            return httpx.Response(200, content=sse.encode("utf-8"), headers={"content-type": "text/event-stream"})

        if request.url.path == "/api/project-resources/erp/model/embed":
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": {"model": "bge-m3", "provider": "local", "dimension": 3, "embeddings": [[0.25, -0.5, 0.75]]},
                },
            )

        if request.url.path == "/api/project-resources/erp/model/rerank":
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": {
                        "model": "bge-reranker",
                        "results": [
                            {"index": 1, "score": 0.96, "document": "七天无理由新规"},
                            {"index": 0, "score": 0.22, "document": "历史旧规"},
                        ],
                    },
                },
            )

        if request.url.path == "/api/project-resources/erp/knowledge/search":
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": [{"chunkId": "c1", "fileId": "f1", "title": "售后规范", "score": 0.91, "content": "支持极速退款"}],
                },
            )

        if request.url.path == "/api/project-workflows/erp/stream":
            assert payload.get("conversationId") == "conv_py_99"
            sse = (
                "event: node.reasoning.delta\n"
                'data: {"nodeId":"llm_1","nodeType":"LLM","text":"分析订单"}\n\n'
                "event: node.progress\n"
                'data: {"nodeId":"llm_1","nodeType":"LLM","phase":"tool_call.started","tool":"orders.query"}\n\n'
                "event: message.delta\n"
                'data: {"text":"处理完毕"}\n\n'
                "event: execution.completed\n"
                'data: {"executionId":"wfe_1","status":"COMPLETED","success":true,"answer":"处理完毕","conversationId":"conv_py_99"}\n\n'
            )
            return httpx.Response(200, content=sse.encode("utf-8"), headers={"content-type": "text/event-stream"})

        if request.url.path in ("/api/registry/projects/erp/agent-graphs/sync", "/api/registry/projects/erp/agents/sync"):
            return httpx.Response(200, json={"code": 200, "data": {"received": 1, "status": "OK"}})

        raise AssertionError(f"Unexpected path: {request.url.path}")

    transport = httpx.MockTransport(handler)
    async with httpx.AsyncClient(transport=transport) as http:
        client = ReachAiClient("https://reachai.internal", "erp", "app_k1", "sec_123", http=http)

        assert await client.generate("default", "你好") == "纯文本摘要"
        gen_typed = await client.generate_json("default", "摘要", OrderSummary)
        assert gen_typed.summary == "JSON摘要"
        assert gen_typed.refund_amount == 12.5

        tool_def = ToolDefinition.from_callable(lookup_order)
        turn = await client.chat(
            "assistant",
            [
                ChatMessage.system("你是售后助手"),
                ChatMessage.user_with_images("查询 ORD-88", ["https://img.internal/1.png"]),
            ],
            ChatOptions(temperature=0.1, tools=[tool_def]),
        )
        assert turn.has_tool_calls
        assert turn.tool_calls[0].name == "lookup_order"
        assert turn.tool_calls[0].parse_arguments() == {"order_id": "ORD-88"}

        structured = await client.chat_structured(
            "assistant",
            [ChatMessage.user("输出退款结果")],
            OrderSummary,
        )
        assert structured.summary == "退款核准"
        assert structured.refund_amount == 88.5

        chat_events = [ev async for ev in client.stream_chat("assistant", [ChatMessage.user("流式测试")])]
        assert [ev.type for ev in chat_events] == ["reasoning.delta", "content.delta", "usage", "completed"]
        assert chat_events[0].text == "先核对条款"
        assert chat_events[1].text == "已通过"
        assert chat_events[2].usage is not None and chat_events[2].usage.total_tokens == 11

        vec = await client.embed_one("embedder", "退货")
        assert vec == [0.25, -0.5, 0.75]

        reranked = await client.rerank("reranker", "退货政策", ["历史旧规", "七天无理由新规"], top_n=2)
        assert reranked[0].index == 1
        assert reranked[0].document == "七天无理由新规"

        hits = await client.search_knowledge("policy_kb", "极速退款", top_k=2)
        assert len(hits) == 1
        assert hits[0].content == "支持极速退款"

        wf_events = [
            ev
            async for ev in client.stream_workflow(
                "refund-flow",
                {"orderId": "ORD-88"},
                WorkflowRunOptions(conversation_id="conv_py_99"),
            )
        ]
        assert wf_events[0].reasoning == "分析订单"
        assert wf_events[1].progress is not None and wf_events[1].progress["phase"] == "tool_call.started"
        assert wf_events[2].text == "处理完毕"
        assert wf_events[3].result is not None and wf_events[3].result.conversation_id == "conv_py_99"

        wf = ReachGraph.workflow("refund-flow", "退款流").answer("done", "ok")
        agent = (
            ReachAgent.define("refund-agent")
            .name("售后智能体")
            .instructions("处理售后退款请求")
            .model("assistant")
            .workflow(wf)
            .skill("reachai/order-policy", "1.0.0")
            .build()
        )
        assert agent.to_dict()["workflows"] == ["refund-flow"]
        assert (await client.sync_workflows([wf]))["received"] == 1
        assert (await client.sync_agents([agent]))["received"] == 1


@pytest.mark.asyncio
async def test_local_graph_runner_fail_closed_review_edit_pause_resume_and_mocks():
    # 1. Fail-closed defaults
    default_runner = LocalGraphRunner()
    gov_graph = ReachGraph.workflow("gov-only").human_approval("ap", "审批", "请审批")
    assert (await default_runner.run(gov_graph)).code == "LOCAL_GRAPH_PLATFORM_GOVERNANCE_REQUIRED"

    py_graph = ReachGraph.workflow("py-only").code("py", "def main(inputs): return {'x': 1}", language="python")
    assert (await default_runner.run(py_graph)).code == "LOCAL_GRAPH_PLATFORM_SANDBOX_REQUIRED"

    # 2. REVIEW_EDIT + HUMAN_APPROVAL pause/resume
    review_graph = (
        ReachGraph.workflow("review-flow")
        .review_edit(
            "review_step",
            "审阅退款金额",
            data_expression="params.draft",
            fields=[
                {"key": "orderId", "type": "string", "required": True},
                {"key": "amount", "type": "number", "required": True},
            ],
            output_alias="reviewed",
        )
        .human_approval("mgr_gate", "主管审批", "审批 {{ var.reviewed.orderId }}={{ var.reviewed.amount }}")
        .answer("ok_ans", "DONE={{ var.reviewed.orderId }}:{{ var.reviewed.amount }}")
        .answer("rej_review", "REVIEW_REJECTED")
        .answer("rej_mgr", "MGR_REJECTED")
        .edge("review_step", "mgr_gate")
        .on_route("review_step", "reject", "rej_review")
        .edge("mgr_gate", "ok_ans")
        .on_route("mgr_gate", "rejected", "rej_mgr")
        .exits("ok_ans", "rej_review", "rej_mgr")
    )

    ix_runner = LocalGraphRunner(enable_interactive_testing=True)
    paused1 = await ix_runner.run(review_graph, {"draft": {"orderId": "ORD-701", "amount": 100.0}})
    assert paused1.waiting
    assert paused1.waiting_node_id == "review_step"
    assert paused1.ui_request is not None
    assert paused1.ui_request["prefilled"] == {"orderId": "ORD-701", "amount": 100.0}

    # Strict reject route without falling through unconditional edge
    rejected1 = await ix_runner.resume(paused1, "reject", {})
    assert rejected1.success
    assert rejected1.answer == "REVIEW_REJECTED"

    # Edit amount -> pauses at mgr_gate -> approve
    paused2 = await ix_runner.resume(paused1, "submit", {"amount": 75.5})
    assert paused2.waiting
    assert paused2.waiting_node_id == "mgr_gate"
    assert paused2.ui_request is not None
    assert paused2.ui_request["prompt"] == "审批 ORD-701=75.5"

    done = await ix_runner.resume(paused2, "approved", {})
    assert done.success
    assert done.answer == "DONE=ORD-701:75.5"

    # 3. Python CODE + agentTools ReAct loop + structured schema repair + HTTP/MCP/SubWorkflow mocks
    child = (
        ReachGraph.workflow("tax-child")
        .code(
            "py_tax",
            "def main(inputs):\n    return {'tax': inputs['amount'] * 0.1, '__progress': ['tax_ok']}\n",
            language="python",
            inputs={"amount": "params.amount"},
        )
        .answer("child_done", "{{ nodeOutput.py_tax.tax }}")
        .edge("py_tax", "child_done")
    )

    parent = (
        ReachGraph.workflow("full-suite")
        .http_request("fx", "GET", "https://fx.internal/rate", query_params={"ccy": "{{ params.ccy }}"})
        .mcp_call("stock", "https://mcp.internal/rpc", "stock.check", {"sku": "params.sku"})
        .sub_workflow("sub_tax", "tax-child", {"amount": "params.amount"}, version_id=1)
        .llm(
            "agent_llm",
            "核算 {{ params.orderId }}",
            model_instance_id="m-1",
            agent_tools=["erp:order.detail"],
            max_tool_iterations=3,
            output_schema=[
                {"name": "summary", "type": "string", "required": True},
                {"name": "total", "type": "number", "required": True},
            ],
            schema_repair_retries=1,
            stream_reasoning=True,
        )
        .answer(
            "ans",
            "{{ nodeOutput.agent_llm.summary }}|{{ nodeOutput.agent_llm.total }}|TAX={{ nodeOutput.sub_tax.answer }}|FX={{ nodeOutput.fx.rate }}|MCP={{ nodeOutput.stock.ok }}",
        )
        .edge("fx", "stock")
        .edge("stock", "sub_tax")
        .edge("sub_tax", "agent_llm")
        .edge("agent_llm", "ans")
    )

    turns = 0

    def mock_llm(model_id, messages, tools, ctx):
        nonlocal turns
        turns += 1
        if turns == 1:
            return LocalLlmTurn.call_tools([LocalToolCall("tc_1", "erp_order_detail", {"orderId": "ORD-900"})])
        if turns == 2:
            # Missing required 'total' triggers local schema repair retry
            return LocalLlmTurn.text('{"summary":"缺少total"}')
        return LocalLlmTurn.text('{"summary":"ORD-900核算完成","total":220}')

    full_runner = LocalGraphRunner(
        allow_python_code=True,
        read_only_tools={"erp:order.detail": lambda args: {"orderId": args["orderId"], "amount": 200}},
        tool_aware_llm_bridge=mock_llm,
        mock_http=lambda m, u, h, q, b: {"rate": 7.2 if q.get("ccy") == "USD" else 1.0},
        mock_mcp=lambda s, t, a: {"ok": True, "sku": a["sku"]},
        sub_workflows={"tax-child": child},
    )

    res = await full_runner.run(parent, {"orderId": "ORD-900", "ccy": "USD", "sku": "SKU-1", "amount": 200})
    assert res.success, res.error_message
    assert turns == 3
    assert res.answer == "ORD-900核算完成|220|TAX=20.0|FX=7.2|MCP=True"
    phases = [ev.get("phase") for ev in res.progress_events if "phase" in ev]
    assert "tool_call.started" in phases
    assert "tool_call.completed" in phases
    assert "schema_repair.retry" in phases

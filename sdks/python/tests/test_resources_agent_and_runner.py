"""Tests for Python ReachAiResources, ReachAiClient, ReachAgent, and LocalGraphRunner."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path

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


@pytest.mark.asyncio
async def test_project_clients_close_only_their_own_http_pool():
    args = ("https://control.example.com/", "erp", "example", "fixture")
    async with ReachAiClient(*args) as client:
        pool = client.resources.http
        assert pool is client.workflows.http
        await client.resources.close()
        await client.workflows.close()
        assert not pool.is_closed
    assert pool.is_closed

    async with httpx.AsyncClient() as external:
        async with ReachAiClient(*args, http=external) as client:
            assert client.resources.http is client.workflows.http is external
        assert not external.is_closed


def test_invalid_project_is_rejected_before_creating_http_pool(monkeypatch):
    monkeypatch.setattr(httpx, "AsyncClient", lambda **kwargs: pytest.fail("unexpected HTTP pool"))
    with pytest.raises(ValueError, match="project_code"):
        ReachAiClient("https://control.example.com", "INVALID", "example", "fixture")


@pytest.mark.asyncio
async def test_graph_registration_and_evidence_routes_are_explicit():
    builder = ReachGraph.workflow("faq").revision(3).retrieve("kb", "faq", "params.query")
    runner = LocalGraphRunner(knowledge_bridge=lambda kb, query, top_k, threshold: ["hit"] if query == "known" else [])
    assert (await runner.run(builder, {"query": "known"})).code == "LOCAL_GRAPH_INVALID"
    graph = (builder.answer("yes", "found").answer("no", "missing")
             .edge("kb", "yes", "route:evidence").edge("kb", "no", "route:no_evidence").exits("yes", "no"))
    assert graph.to_definition_dict()["sourceRevision"] == 3
    with pytest.raises(ValueError):
        graph.revision(0)
    assert (await runner.run(graph, {"query": "known"})).answer == "found"
    assert (await runner.run(graph, {"query": "unknown"})).answer == "missing"
    llm = ReachGraph.workflow("chat").llm("text", "old", messages=[{"role": "user", "content": "new"}])
    assert llm.to_definition_dict()["sourceRevision"] == 1
    cfg = llm.to_dict()["nodes"][0]["config"]
    assert cfg["messages"] == [{"role": "user", "content": "new"}]
    assert "userPrompt" not in cfg and "systemPrompt" not in cfg


class OrderSummary(BaseModel):
    summary: str
    refund_amount: float


def lookup_order(order_id: str, include_items: bool = False) -> dict:
    """Query an ERP order by ID."""
    return {"order_id": order_id, "include_items": include_items}


@pytest.mark.asyncio
async def test_reject_retired_config_before_execution_and_keep_market_http_on_platform():
    calls = []
    runner = LocalGraphRunner(mock_http=lambda *args: calls.append(args))
    first = {"id": "first", "type": "HTTP_REQUEST", "config": {"url": "https://example.invalid"}}
    last = {"id": "last", "type": "ANSWER", "config": {"template": "current", "answerConfig": {"template": "old"}}}
    invalid = await runner.run({"entryNodeId": "first", "nodes": [first, last]})
    assert invalid.code == "LOCAL_GRAPH_INVALID"
    assert invalid.visited_node_ids == []
    assert "answerConfig" in invalid.error_message

    first["config"] = {"httpConfig": {"url": "https://example.invalid"}}
    spec = {"entryNodeId": "first", "nodes": [first]}
    assert (await runner.run(spec)).code == "LOCAL_GRAPH_INVALID"
    binding = {"connectionId": 1, "connectionRevision": 2, "operationId": 3, "sourceRevision": "a" * 64}
    first["config"] = {"httpConfig": {"marketBinding": binding}}
    assert (await runner.run(spec)).code == "LOCAL_GRAPH_PLATFORM_GOVERNANCE_REQUIRED"
    assert not calls


@pytest.mark.asyncio
async def test_reject_unsupported_node_fields_on_run_resume_and_replay():
    runner = LocalGraphRunner()
    graph = {"entryNodeId": "one", "nodes": [{"id": "one", "type": "ANSWER", "config": {"template": "current"}}]}
    paused = await runner.run(graph, interrupt_before=["one"])
    spec = paused.checkpoint.spec
    for node_type, fields in {
        "LOOP": ("itemExpression", "loopKey", "errorMode"),
        "KNOWLEDGE_RETRIEVAL": ("knowledgeBaseId", "knowledgeBaseGroupId", "knowledgeBaseCodes", "knowledgeBaseCode", "minScore"),
        "CODE": ("language",), "DOCUMENT_EXTRACT": ("source",), "IF_ELSE": ("conditions", "groups", "cases"),
        "TEMPLATE": ("content",), "VARIABLE_AGGREGATOR": ("mode",), "INTENT_CLASSIFIER": ("categories", "input"),
        "PARAMETER_EXTRACT": ("parameters", "mode", "input", "extractMode"),
        "MCP_CALL": ("arguments", "args"), "SUB_WORKFLOW": ("workflowCode", "inputMapping"),
        "INTERACTION": ("type", "mode", "renderer", "actionKey"),
        "TOOL": ("qualifiedName", "ref", "toolName", "arguments"),
        "PAGE_ACTION": ("route", "confirmRequired", "confirm", "inputMapping", "args"),
        "KNOWLEDGE_WRITE": ("mode", "tags"),
        "HUMAN_APPROVAL": ("assigneeMode", "approvers", "approverUserIds", "approverRoleCodes", "timeoutAction"),
    }.items():
        for field in fields:
            current = {
                "TEMPLATE": {"template": "current"}, "VARIABLE_AGGREGATOR": {"aggregateMode": "object"},
                "IF_ELSE": {"conditionGroups": []}, "INTENT_CLASSIFIER": {"classes": [], "inputExpression": "params.question"},
                "PARAMETER_EXTRACT": {"extractMode": "expression", "fields": [], "inputExpression": "input"},
                "KNOWLEDGE_RETRIEVAL": {"knowledgeBaseCodes": ["faq"], "similarityThreshold": 0.4},
                "KNOWLEDGE_WRITE": {"knowledgeBaseCode": "faq", "contentExpression": "input"},
                "HUMAN_APPROVAL": {"approverUsers": ["alice"], "approverRoles": ["OWNER"]},
            }
            spec["nodes"][0] = {"id": "one", "type": node_type, "config": {**current.get(node_type, {}), field: "old"}}
            for result in (
                await runner.run(spec),
                await runner.resume(paused),
                await runner.fork_and_replay(spec, paused.step_checkpoints[0]),
            ):
                assert result.code == "LOCAL_GRAPH_INVALID", field
                assert "config." + field in result.error_message
                assert not result.visited_node_ids


@pytest.mark.asyncio
async def test_tool_uses_only_declared_ref_and_a_single_argument_source():
    calls = []
    runner = LocalGraphRunner(read_only_tools={"query": calls.append})
    ref = {"qualifiedName": "erp:query", "name": "query"}
    config = {"inputMapping": {"n": "params.n"}, "args": {"extra": True}}
    graph = {"entryNodeId": "one", "nodes": [{"id": "one", "type": "TOOL", "ref": ref, "config": config}]}
    assert not (await runner.run(graph)).success
    assert not calls
    del ref["qualifiedName"]
    assert (await runner.run(graph, {"n": 0})).success
    config["inputMapping"] = {}
    assert (await runner.run(graph)).success
    assert calls == [{"n": 0}, {"extra": True}]


@pytest.mark.asyncio
async def test_reachai_client_resources_streaming_workflows_and_definition_sync():
    captured_paths: list[str] = []
    received_agents: list[dict] = []
    invalid_receipt = None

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
            assert ("apply" in payload) == ("graphs" in payload)
            if invalid_receipt:
                return httpx.Response(200, json=invalid_receipt)
            if "graphs" in payload:
                return httpx.Response(200, json={"received": 1, "items": [{"graphCode": "refund-flow"}]})
            received_agents.extend(payload["agents"])
            return httpx.Response(200, json={"items": [
                {"code": a["code"], "revision": a["revision"], "status": "CREATED" if a["revision"] == 1 else "UPDATED"}
                for a in payload["agents"]
            ]})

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
                ChatMessage.user("查询 ORD-88", image_urls=["https://img.internal/1.png"]),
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
        for kind, config in (
            ("KNOWLEDGE_WRITE", {"mode": "draft"}), ("KNOWLEDGE_WRITE", {"tags": []}),
            ("HUMAN_APPROVAL", {"approverUsers": ["alice"], "approvers": []}),
        ):
            definition = wf.to_definition_dict()
            definition["graphSpec"]["nodes"][0] = {"id": "one", "type": kind, "config": config}
            with pytest.raises(ValueError, match="invalid config"):
                await client.sync_workflows([definition])
        with pytest.raises(TypeError):
            await client.sync_agents([agent], apply=False)
        assert (await client.sync_agents([agent]))["items"][0]["status"] == "CREATED"
        dependencies = {
            "businessDiscovery": {
                "sourceVersion": 2, "ownerEnabled": False,
                "systems": [{"projectId": 8, "projectCode": "orders",
                             "scope": {"projectCode": "orders", "mode": "ALL", "follow": "READ"}}],
                "writeRequests": [{"projectId": 8, "projectCode": "orders",
                                   "sourceKind": "CAPABILITY", "sourceRef": "orders.refund"}],
            },
            "marketTools": [{"connectionId": 11, "connectionRevision": 2,
                             "operationId": 13, "sourceRevision": "a" * 64}],
        }
        next_revision = {**agent.to_dict(), "revision": 2, "skills": {}, **dependencies}
        assert (await client.sync_agents([next_revision]))["items"][0]["revision"] == 2
        builder = (ReachAgent.define("refund-agent").name("售后智能体").instructions("处理售后退款请求")
                   .model("assistant").workflow(wf).revision(2).business_discovery(dependencies["businessDiscovery"])
                   .market_tools(dependencies["marketTools"]))
        built = builder.build()
        assert built.to_dict() == next_revision
        await client.sync_agents([built])
        assert received_agents == [agent.to_dict(), next_revision, next_revision]
        with pytest.raises(ValueError, match="Duplicate"):
            builder.market_tools(dependencies["marketTools"] * 2).build()
        invalid_receipt = {"code": 200, "data": {"received": 1, "items": []}}
        with pytest.raises(RuntimeError, match="sync response"):
            await client.sync_workflows([wf])
        with pytest.raises(RuntimeError, match="sync response"):
            await client.sync_agents([agent])
        invalid_receipt = {"items": [{"code": agent.code, "revision": 1, "status": "UPDATED"}]}
        with pytest.raises(RuntimeError, match="Agent receipt"):
            await client.sync_agents([built])
        invalid_receipt = {"items": [{"code": agent.code, "revision": 3, "status": "SUPERSEDED"}]}
        assert (await client.sync_agents([built]))["items"][0]["revision"] == 3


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
        sub_workflows={"tax-child": {**child.to_dict(), "versionId": 1}},
    )

    res = await full_runner.run(parent, {"orderId": "ORD-900", "ccy": "USD", "sku": "SKU-1", "amount": 200})
    assert res.success, res.error_message
    assert turns == 3
    assert res.answer == "ORD-900核算完成|220|TAX=20.0|FX=7.2|MCP=True"
    phases = [ev.get("phase") for ev in res.progress_events if "phase" in ev]
    assert "tool_call.started" in phases
    assert "tool_call.completed" in phases
    assert "schema_repair.retry" in phases


def test_cross_entry_workflow_contract():
    with pytest.raises(TypeError):
        ReachGraph.workflow("mcp").mcp_call("id", "https://example.invalid", "x", {}, arguments={})
    fixture = Path(__file__).resolve().parents[3] / "scripts/fixtures/workflow-contract.json"
    definition = (
        ReachGraph.workflow("policy").revision(3)
        .retrieve("kb", "faq", "params.query")
        .llm("llm", "question", system_prompt="one",
             model_params={"temperature": 0.2, "topP": 0.8, "maxTokens": 128})
        .human_approval("review", "Review", "Accept?", timeout_seconds=125, on_timeout="route_timeout")
        .tool("lookup", "demo:lookup", {"id": 42, "active": False, "info": {"flag": True}, "values": [1, 2]})
        .answer("stop", "stop")
        .edge("kb", "llm", "route:evidence").edge("kb", "stop", "route:no_evidence")
        .edge("llm", "review", "always")
        .edge("review", "lookup", "route:approved").edge("review", "stop", "route:rejected")
        .edge("review", "stop", "route:timeout").exits("lookup", "stop").to_definition_dict()
    )
    assert definition == json.loads(fixture.read_text(encoding="utf-8"))


@pytest.mark.asyncio
async def test_required_evidence_is_decided_per_knowledge_base():
    fixture = Path(__file__).resolve().parents[3] / "scripts/fixtures/workflow-evidence.json"
    for case in json.loads(fixture.read_text(encoding="utf-8")):
        results = {f"kb{i}": value for i, value in enumerate(case["results"])}
        def retrieve(kb, query, top_k, threshold):
            assert threshold == 0.75
            return results[kb]

        runner = LocalGraphRunner(knowledge_bridge=retrieve)
        graph = (ReachGraph.workflow("faq").retrieve("kb", list(results), "params.query", similarity_threshold=0.75)
                 .answer("yes", "HIT").answer("no", "MISS")
                 .edge("kb", "yes", "route:evidence").edge("kb", "no", "route:no_evidence").exits("yes", "no"))
        result = await runner.run(graph, {"query": "test"})
        assert result.success and result.answer == case["expected"], case["name"]


@pytest.mark.asyncio
async def test_invalid_resources_and_scoped_tools_never_call_local_handler():
    calls = []
    runner = LocalGraphRunner(
        knowledge_bridge=lambda *args: calls.append(args), code_runner=lambda *args: calls.append(args),
        read_only_tools={"lookup": calls.append},
        tool_aware_llm_bridge=lambda *_: LocalLlmTurn.call_tools([LocalToolCall("1", "erp_lookup", {})]),
        sub_workflows={"child": {"versionId": 2, **ReachGraph.workflow("child").answer("done", "ok").to_dict()}},
    )

    async def run(kind, config):
        return await runner.run({"entryNodeId": "one", "nodes": [{"id": "one", "type": kind, "config": config}]})

    for lang in ("js", "py", "python3"):
        assert (await run("CODE", {"language": lang})).code == "LOCAL_GRAPH_INVALID"
    for cfg in (None, {}, {"instruction": "extract", "modelInstanceId": "m"}, {"extractMode": "auto"}):
        assert (await run("PARAMETER_EXTRACT", cfg)).code == "LOCAL_GRAPH_INVALID"
    for cfg in (None, {"evidencePolicy": "OPTIONAL"}, {"knowledgeBaseCodes": "faq"},
                {"knowledgeBaseCodes": ["faq"], "similarityThreshold": 1.1}, {"knowledgeBaseCodes": ["faq"], "minScore": 0}):
        assert (await run("KNOWLEDGE_RETRIEVAL", cfg)).code == "LOCAL_GRAPH_INVALID"
    assert not (await run("SUB_WORKFLOW", {"workflowId": "child", "versionId": 1})).success
    assert not (await run("LLM", {"agentTools": ["erp:lookup"]})).success
    assert not calls


@pytest.mark.asyncio
async def test_foreach_preserves_failure_positions_and_propagates_governance_refusal():
    def step(args):
        if args["n"] < 0:
            raise ValueError("private data")
        return args["n"]

    runner = LocalGraphRunner(read_only_tools={"next": step})

    async def run(mode, kind="TOOL"):
        return await runner.run({"entryNodeId": "loop", "nodes": [
            {"id": "loop", "type": "LOOP", "config": {"collection": "params.items", "bodyEntry": "step", "errorMode": mode}},
            {"id": "step", "type": kind, "ref": {"name": "next"}, "config": {"inputMapping": {"n": "var.item"}}},
        ]}, {"items": [-1, 1, -2, 2]})

    assert (await run("CONTINUE")).code == "LOCAL_GRAPH_INVALID"
    assert not (await run("TERMINATE")).success
    assert (await run("SKIP")).node_outputs["loop"] == [1, 2]
    kept = (await run("KEEP")).node_outputs["loop"]
    assert [v["index"] if isinstance(v, dict) else v for v in kept] == [0, 1, 2, 2]
    assert kept[0]["error"] == "LOCAL_GRAPH_NODE_FAILED"
    assert "private data" not in str(kept)
    assert (await run("KEEP", "HUMAN_APPROVAL")).code == "LOCAL_GRAPH_PLATFORM_GOVERNANCE_REQUIRED"

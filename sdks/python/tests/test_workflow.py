"""Tests for Python ReachWorkflowClient, SSE streaming, batching, webhook verification, and ReachGraph."""
from __future__ import annotations

import hashlib
import hmac
import json

import httpx
import pytest

from reachai_fastapi import (
    ReachGraph,
    ReachWorkflowClient,
    WorkflowRunOptions,
    verify_webhook_signature,
)
from reachai_fastapi.protocol import body_signature


@pytest.mark.asyncio
async def test_workflow_client_run_stream_signal_query_trace_and_batch():
    seen: list[tuple[str, str, dict[str, str], bytes]] = []
    poll_count = 0

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal poll_count
        body = request.content
        seen.append((request.method, request.url.path, dict(request.headers), body))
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

        if request.url.path.endswith("/run"):
            payload = json.loads(body.decode("utf-8"))
            if payload.get("inputs", {}).get("fail"):
                return httpx.Response(200, json={"code": 500, "message": "boom"})
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": {
                        "executionId": "wfe_py_1",
                        "traceId": "trace_py_1",
                        "status": "COMPLETED",
                        "success": True,
                        "answer": "OK:" + str(payload.get("inputs", {}).get("id", "")),
                        "businessKey": payload.get("businessKey"),
                        "idempotencyKey": payload.get("idempotencyKey"),
                    },
                },
            )
        if request.url.path.endswith("/stream"):
            sse = (
                "event: node.started\n"
                'data: {"nodeId":"llm_1","nodeType":"LLM"}\n\n'
                "event: message.delta\n"
                'data: {"text":"Hello "}\n\n'
                "event: message.delta\n"
                'data: {"text":"World"}\n\n'
                "event: execution.completed\n"
                'data: {"executionId":"wfe_s1","status":"COMPLETED","success":true,"answer":"Hello World"}\n\n'
            )
            return httpx.Response(200, content=sse.encode("utf-8"), headers={"content-type": "text/event-stream"})
        if request.url.path.endswith("/start"):
            return httpx.Response(
                200,
                json={"code": 200, "data": {"executionId": "wfe_async", "status": "RUNNING", "success": True}},
            )
        if request.url.path.endswith("/executions/wfe_async"):
            poll_count += 1
            if poll_count == 1:
                return httpx.Response(
                    200,
                    json={"code": 200, "data": {"executionId": "wfe_async", "status": "RUNNING", "success": True}},
                )
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": {
                        "executionId": "wfe_async",
                        "status": "WAITING_INPUT",
                        "success": True,
                        "waiting": True,
                        "interactionId": "ix_1",
                    },
                },
            )
        if request.url.path.endswith("/executions/wfe_async/signal"):
            return httpx.Response(
                200,
                json={"code": 200, "data": {"executionId": "wfe_async", "status": "COMPLETED", "success": True, "answer": "approved"}},
            )
        if request.url.path.endswith("/executions/query"):
            return httpx.Response(
                200,
                json={
                    "code": 200,
                    "data": {
                        "items": [
                            {"executionId": "wfe_py_1", "status": "COMPLETED", "success": True, "businessKey": "ORD-9"}
                        ]
                    },
                },
            )
        if request.url.path.endswith("/executions/wfe_py_1/trace"):
            return httpx.Response(
                200,
                json={"code": 200, "data": {"resourceSpans": [{"scopeSpans": [{"spans": [{"traceId": "a" * 32}]}]}]}},
            )
        raise AssertionError(f"Unexpected path: {request.url.path}")

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        client = ReachWorkflowClient("https://control.example.com", "erp", "app_k1", "sec_123", http=http)

        res = await client.run(
            "refund-flow",
            {"id": "101"},
            WorkflowRunOptions(
                idempotency_key="idem-1",
                business_key="ORD-9",
                callback_url="https://erp.example.com/hook",
                callback_secret="whsec_1",
                webhook_format="feishu",
            ),
        )
        assert res.success and res.answer == "OK:101" and res.business_key == "ORD-9"

        deltas: list[str] = []
        terminal = None
        async for ev in client.stream("refund-flow", {"id": "101"}):
            if ev.text:
                deltas.append(ev.text)
            if ev.result:
                terminal = ev.result
        assert "".join(deltas) == "Hello World"
        assert terminal is not None and terminal.execution_id == "wfe_s1"

        started = await client.start("refund-flow", {"id": "202"})
        waited = await client.await_completion(started.execution_id, poll_interval_sec=0.02, timeout_sec=5.0)
        assert waited.waiting and waited.interaction_id == "ix_1"
        resumed = await client.approve(waited.execution_id, message="ok", actor_id="mgr-1")
        assert resumed.is_terminal and resumed.answer == "approved"

        found = await client.list_by_business_key("ORD-9")
        assert len(found) == 1 and found[0].execution_id == "wfe_py_1"

        trace = await client.get_trace("wfe_py_1")
        assert "resourceSpans" in trace

        batch = await client.run_batch(
            "refund-flow",
            [{"id": "a"}, {"id": "b", "fail": True}, {"id": "c"}],
            max_concurrency=2,
            base_options=WorkflowRunOptions(idempotency_key="batch", business_key="BIZ"),
        )
        assert [b.success for b in batch] == [True, False, True]
        assert batch[2].result is not None and batch[2].result.business_key == "BIZ#2"


def test_python_reach_graph_builder_and_webhook_signature():
    graph = (
        ReachGraph.workflow("invoice-flow", name="发票审核流")
        .input_field("doc", "string", required=True)
        .document_extract("extract", "params.doc", format="markdown", fields=[{"name": "invoiceNo", "type": "string", "source": "INV-(\\d+)"}])
        .llm("audit", "审核 {{ nodeOutput.extract.invoiceNo }}", model_instance_id="m-1", vision_inputs=["params.photoUrl"])
        .human_approval("approve", "财务审批", "确认通过？", assignees=["finance"])
        .answer("done", "完成：{{ nodeOutput.audit }}")
        .edge("extract", "audit")
        .edge("audit", "approve")
        .on_route("approve", "approved", "done")
        .exits("done")
    )
    spec = graph.to_dict()
    assert spec["schemaVersion"] == 2
    assert spec["entryNodeId"] == "extract"
    assert spec["exitNodeIds"] == ["done"]
    assert spec["inputSchema"] == {
        "type": "object",
        "properties": {"doc": {"type": "string"}},
        "required": ["doc"],
    }
    assert [n["type"] for n in spec["nodes"]] == ["DOCUMENT_EXTRACT", "LLM", "HUMAN_APPROVAL", "ANSWER"]
    assert spec["nodes"][1]["config"]["visionEnabled"] is True
    assert spec["nodes"][2]["config"]["approverMode"] == "ASSIGNED"
    assert spec["nodes"][2]["config"]["approverUsers"] == ["finance"]
    assert spec["edges"][2]["condition"] == "route:approved"

    ts = "1733456789"
    raw = '{"event":"workflow.completed"}'
    sig = "sha256=" + hmac.new(b"whsec_py", f"{ts}\n{raw}".encode("utf-8"), hashlib.sha256).hexdigest()
    assert verify_webhook_signature("whsec_py", ts, raw, sig)
    assert not verify_webhook_signature("wrong", ts, raw, sig)


def test_python_reach_graph_all_23_node_types_input_schema_and_conversation_vars():
    graph = (
        ReachGraph.workflow("all-nodes-py", name="全23节点Python流", description="Parity test")
        .input_field("orderId", "string", required=True, description="订单号")
        .input_field("amount", "number", required=False, description="金额")
        .env("REGION", "cn-east")
        .conversation_var("turnCount", "integer", default_value=0, description="对话轮次")
        # 1. USER_INPUT
        .user_input("n_input", fields=[{"name": "orderId", "type": "string", "required": True}])
        # 2. LLM
        .llm(
            "n_llm",
            "{{ params.orderId }}",
            system_prompt="Sys",
            model_instance_id="qwen-max",
            agent_tools=["orders.getOrder"],
            max_tool_iterations=4,
        )
        # 3. KNOWLEDGE_RETRIEVAL
        .retrieve(
            "n_kb",
            knowledge_base_codes=["kb_orders", "kb_policy"],
            query="{{ params.orderId }}",
            top_k=5,
            similarity_threshold=0.7,
            search_mode="hybrid",
            rerank_enabled=True,
            evidence_policy="REQUIRED",
            metadata_filters=[{"field": "fileType", "operator": "equals", "value": "pdf"}],
            metadata_filter_logic="OR",
        )
        # 4. KNOWLEDGE_WRITE
        .knowledge_write("n_kbw", "kb_audit", title="Audit", content="lastOutput", mode="publish", tags=["v1"])
        # 5. TOOL
        .tool("n_tool", "orders.getOrder", input_mapping={"id": "params.orderId"}, credential_ref="erp-cred")
        # 6. HTTP_REQUEST
        .http_request(
            "n_http",
            "POST",
            "https://api.example.com/hook",
            query_params={"v": "1"},
            headers={"X-Env": "prod"},
            body_type="json",
            body="{}",
            timeout_ms=5000,
            credential_ref="http-cred",
            retry_allow_non_idempotent=True,
        )
        # 7. MCP_CALL
        .mcp_call(
            "n_mcp",
            "https://mcp.example.com/v1",
            "stock.check",
            input_mapping={"id": "params.orderId"},
            headers={"X-Trace": "1"},
            timeout_ms=8000,
            credential_ref="mcp-cred",
        )
        # 8. DOCUMENT_EXTRACT
        .document_extract(
            "n_doc",
            "params.file",
            format="json",
            fields=[{"name": "total", "type": "number"}],
            max_chars=50000,
        )
        # 9. PARAMETER_EXTRACT
        .parameter_extract(
            "n_param",
            fields=[{"name": "sku", "type": "string"}],
            extract_mode="llm",
            input_expression="input",
            model_instance_id="qwen-plus",
        )
        # 10. INTENT_CLASSIFIER
        .intent_classifier(
            "n_cls",
            classes=[{"id": "refund", "label": "退款", "keywords": ["退"]}],
            strategy="HYBRID",
            input_expression="input",
            default_route="else",
            confidence_threshold=0.6,
        )
        # 11. IF_ELSE
        .if_else(
            "n_if",
            condition_groups=[
                {"id": "big", "logic": "AND", "conditions": [{"left": "params.amount", "operator": "gt", "right": 100}]}
            ],
            default_route="else",
        )
        # 12. VARIABLE_ASSIGN
        .variable_assign("n_var", operations=[{"target": "conversation.turnCount", "operator": "increment", "value": 1}])
        # 13. VARIABLE_AGGREGATOR
        .variable_aggregator("n_agg", items=[{"name": "a", "source": "lastOutput"}], aggregate_mode="first_non_empty")
        # 14. TEMPLATE
        .template("n_tpl", "Order {{ params.orderId }}", output_alias="tpl_out")
        # 15. CODE
        .code(
            "n_code",
            "def main(inputs):\n    return {'ok': True}",
            language="python",
            inputs={"x": "params.orderId"},
            outputs={"ok": "boolean"},
            timeout_ms=3000,
        )
        # 16. LIST_OPERATOR
        .list_operator("n_list", "var.items", operations=[{"type": "limit", "count": 5}])
        # 17. LOOP (FOREACH helper)
        .loop_foreach("n_loop", "var.items", "n_tpl", "n_tpl", ["n_tpl"], parallelism=2, error_mode="KEEP")
        # 18. PARALLEL
        .parallel("n_par", max_concurrency=3, failure_mode="CONTINUE")
        # 19. SUB_WORKFLOW
        .sub_workflow("n_sub", "wf-child", version_id=42, inputs={"orderId": "params.orderId"})
        # 20. HUMAN_APPROVAL
        .human_approval(
            "n_app",
            "主管审批",
            "请审批",
            approver_mode="ASSIGNED",
            approver_users=[{"username": "alice"}],
            approver_roles=["MANAGER"],
            allow_runner_approve=True,
            timeout_seconds=1800,
            on_timeout="route_timeout",
            notify_webhook_format="feishu",
            notify_webhook_url="https://open.feishu.cn/hook/1",
        )
        # 21. INTERACTION
        .interaction(
            "n_int",
            "USER_CHOICE",
            title="选择方案",
            message="请选择处理方式",
            options=[{"value": "fast", "label": "加急", "route": "fast_track"}],
            render_schema={"layout": "compact"},
        )
        # 22. PAGE_ACTION
        .page_action(
            "n_page",
            "orders.refresh",
            page_key="orders.detail",
            project_code="erp",
            route_pattern="/orders/:id",
            title="刷新订单",
            confirm=True,
            args={"id": "params.orderId"},
        )
        # 23. ANSWER
        .answer("n_answer", "完成", direct_answer=True)
        .edge("n_input", "n_answer")
        .entry("n_input")
        .exits("n_answer")
    )

    spec = graph.to_dict()
    assert spec["inputSchema"] == {
        "type": "object",
        "properties": {
            "orderId": {"type": "string", "description": "订单号"},
            "amount": {"type": "number", "description": "金额"},
        },
        "required": ["orderId"],
    }
    assert spec["conversationVariables"] == [
        {"name": "turnCount", "type": "integer", "defaultValue": 0, "description": "对话轮次"}
    ]
    assert len(spec["nodes"]) == 23
    types = {n["type"] for n in spec["nodes"]}
    assert len(types) == 23

    by_id = {n["id"]: n for n in spec["nodes"]}
    assert by_id["n_kb"]["config"]["knowledgeBaseCodes"] == ["kb_orders", "kb_policy"]
    assert by_id["n_kb"]["config"]["evidencePolicy"] == "REQUIRED"
    assert by_id["n_kb"]["config"]["metadataFilterLogic"] == "OR"
    assert by_id["n_tool"]["config"]["inputMapping"] == {"id": "params.orderId"}
    assert "arguments" not in by_id["n_tool"]["config"]
    assert by_id["n_code"]["config"]["language"] == "python"
    assert by_id["n_code"]["config"]["inputs"] == {"x": "params.orderId"}
    assert by_id["n_if"]["config"]["conditionGroups"][0]["id"] == "big"
    assert by_id["n_if"]["config"]["defaultRoute"] == "else"
    assert by_id["n_sub"]["config"]["versionId"] == 42
    assert by_id["n_doc"]["config"]["maxChars"] == 50000
    assert by_id["n_app"]["config"]["approverMode"] == "ASSIGNED"
    assert by_id["n_app"]["config"]["approverRoles"] == ["MANAGER"]
    assert by_id["n_app"]["config"]["onTimeout"] == "route_timeout"
    assert by_id["n_app"]["config"]["notifyWebhookFormat"] == "feishu"
    assert by_id["n_llm"]["config"]["agentTools"] == ["orders.getOrder"]
    assert by_id["n_llm"]["config"]["maxToolIterations"] == 4

    # Verify loop_while and legacy kwargs compatibility too
    compat = (
        ReachGraph.workflow("compat-py")
        .tool("legacy_tool", "my_cap", arguments={"k": "v"})
        .if_else("legacy_if", conditions=[{"left": "params.x", "operator": "eq", "right": 1, "route": "yes"}])
        .code("legacy_code", "function main(i){return {};}", input_variables=["a", "b"])
        .loop_while(
            "w_loop",
            "legacy_code",
            break_conditions=[{"left": "var.done", "operator": "equals", "right": True}],
            loop_variables=[{"name": "done", "value": False}],
        )
        .to_dict()
    )
    compat_by_id = {n["id"]: n for n in compat["nodes"]}
    assert compat_by_id["legacy_tool"]["config"]["inputMapping"] == {"k": "v"}
    assert compat_by_id["legacy_if"]["config"]["conditionGroups"][0]["id"] == "yes"
    assert compat_by_id["legacy_code"]["config"]["inputs"] == {"a": "a", "b": "b"}
    assert compat_by_id["w_loop"]["config"]["mode"] == "WHILE"
    assert compat["exitNodeIds"] == ["w_loop"]

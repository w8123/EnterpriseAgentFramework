"""S4 tests for Python ReachGraph FILE_INPUT/FILE_OUTPUT, node resilience modifiers, LLM nested schema/memory/messages, MCP_CALL, INTERACTION, and HUMAN_APPROVAL."""
from __future__ import annotations

import pytest

from reachai_fastapi import ReachGraph


def test_python_reach_graph_file_nodes_and_resilience_modifiers():
    graph = (
        ReachGraph.workflow("s4-py-flow", name="S4 Python 闭环测试")
        .file_input("file_in", "params.uploadFile", output_alias="raw_file")
        .node_name("读取上传文件")
        .node_description("解析员工上传附件")
        .llm(
            "analyze_llm",
            "分析 {{ nodeOutput.file_in }}",
            system_prompt="输出嵌套 JSON",
            model_instance_id="qwen-max",
            output_schema=[
                {
                    "name": "summary",
                    "type": "object",
                    "required": True,
                    "properties": [{"name": "title", "type": "string", "required": True}],
                },
                {
                    "name": "rows",
                    "type": "array",
                    "required": True,
                    "itemType": "object",
                    "itemProperties": [{"name": "sku", "type": "string", "required": True}],
                },
            ],
            strict_json_schema=True,
            schema_repair_retries=5,  # clamped to 2
            memory_enabled=True,
            memory_window_size=12,
            prompt_template_mode="messages",
            messages=[
                {"id": "m1", "role": "system", "content": "输出嵌套 JSON", "enabled": True},
                {"id": "m2", "role": "user", "content": "分析 {{ nodeOutput.file_in }}", "enabled": True},
            ],
            model_params={"temperature": 0.2},
        )
        .node_name("结构化提取")
        .retry(3, 800)
        .timeout_ms(20000)
        .error_continue({"summary": {"title": "fallback"}, "rows": []})
        .mcp_call(
            "mcp_lookup",
            "https://mcp.example.com/rpc",
            "inventory.batchCheck",
            input_mapping={"rows": "nodeOutput.analyze_llm.rows"},
            server_ref="erp-mcp",
            retry_allow_non_idempotent=True,
        )
        .retry(2, 600)
        .timeout_ms(10000)
        .error_fallback("file_out")
        .parameter_extract(
            "param_llm",
            fields=[{"name": "warehouse", "type": "string", "required": True}],
            extract_mode="llm",
            input_expression="nodeOutput.mcp_lookup",
            model_instance_id="qwen-plus",
            model_params={"temperature": 0.1},
        )
        .interaction(
            "review_card",
            "REVIEW_EDIT",
            title="人工复核",
            actions=[{"id": "confirm", "label": "确认"}],
            protected_action="orders.commit",
            binding={"sourceKind": "TOOL", "qualifiedName": "erp:order.commit"},
            data_sources={"warehouses": "nodeOutput.mcp_lookup"},
            blocking=True,
            presentation_mode="text_and_card",
        )
        .human_approval(
            "final_approval",
            "财务放行",
            "是否确认导出？",
            approver_mode="RUNNER",
            default_route="rejected",
            notify_webhook_format="feishu",
            notify_webhook_url="https://open.feishu.cn/hook/s4",
            notify_webhook_secret="env_secret_val",
        )
        .file_output("file_out", "inventory-report.xlsx", "nodeOutput.analyze_llm.rows", output_alias="report_ref")
        .node_name("生成报表文件")
        .edge("file_in", "analyze_llm")
        .edge("analyze_llm", "mcp_lookup")
        .edge("mcp_lookup", "param_llm")
        .edge("param_llm", "review_card")
        .edge("review_card", "final_approval")
        .on_route("final_approval", "approved", "file_out")
        .entry("file_in")
        .exits("file_out")
    )

    spec = graph.to_dict()
    assert spec["entryNodeId"] == "file_in"
    assert spec["exitNodeIds"] == ["file_out"]

    by_id = {n["id"]: n for n in spec["nodes"]}

    assert by_id["file_in"]["type"] == "FILE_INPUT"
    assert by_id["file_in"]["name"] == "读取上传文件"
    assert by_id["file_in"]["description"] == "解析员工上传附件"
    assert by_id["file_in"]["config"]["sourceExpression"] == "params.uploadFile"
    assert by_id["file_in"]["config"]["outputAlias"] == "raw_file"

    llm = by_id["analyze_llm"]
    assert llm["name"] == "结构化提取"
    assert llm["retry"] == {"enabled": True, "maxAttempts": 3, "backoffMs": 800}
    assert llm["errorPolicy"] == {
        "timeoutMs": 20000,
        "strategy": "CONTINUE",
        "defaultOutput": {"summary": {"title": "fallback"}, "rows": []},
    }
    assert llm["config"]["strictJsonSchema"] is True
    assert llm["config"]["schemaRepairRetries"] == 2
    assert llm["config"]["memoryEnabled"] is True
    assert llm["config"]["memoryWindowSize"] == 12
    assert llm["config"]["promptTemplateMode"] == "messages"
    assert len(llm["config"]["messages"]) == 2
    assert llm["config"]["outputSchema"][1]["itemType"] == "object"
    assert llm["config"]["outputSchema"][1]["itemProperties"][0]["name"] == "sku"

    mcp = by_id["mcp_lookup"]
    assert mcp["config"]["serverRef"] == "erp-mcp"
    assert mcp["config"]["retryAllowNonIdempotent"] is True
    assert mcp["errorPolicy"] == {
        "timeoutMs": 10000,
        "strategy": "FALLBACK",
        "fallbackNodeId": "file_out",
    }

    param = by_id["param_llm"]
    assert param["config"]["modelInstanceId"] == "qwen-plus"
    assert param["config"]["modelParams"] == {"temperature": 0.1}

    inter = by_id["review_card"]
    assert inter["config"]["behavior"] == {"blocking": True}
    assert inter["config"]["presentation"] == {"mode": "text_and_card"}
    assert inter["config"]["binding"]["sourceKind"] == "TOOL"
    assert inter["config"]["dataSources"] == {"warehouses": "nodeOutput.mcp_lookup"}

    app = by_id["final_approval"]
    assert app["config"]["defaultRoute"] == "rejected"
    assert app["config"]["notifyWebhookSecret"] == "env_secret_val"

    file_out = by_id["file_out"]
    assert file_out["type"] == "FILE_OUTPUT"
    assert file_out["name"] == "生成报表文件"
    assert file_out["config"]["fileName"] == "inventory-report.xlsx"
    assert file_out["config"]["sourceExpression"] == "nodeOutput.analyze_llm.rows"
    assert file_out["config"]["outputAlias"] == "report_ref"


def test_python_reach_graph_modifier_requires_current_node():
    g = ReachGraph.workflow("empty")
    with pytest.raises(RuntimeError, match="No current node"):
        g.node_name("invalid")

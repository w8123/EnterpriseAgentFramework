package com.enterprise.ai.reach.sdk.graph;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReachGraphDslTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void rejectsRetiredCodeLanguagesAndIgnoredAnswerInputs() {
        for (String field : Arrays.asList("knowledgeBaseCode", "minScore")) {
            assertThrows(IllegalArgumentException.class, () ->
                    ReachGraph.workflow("bad").retrieve("kb", "faq", "input").config(field, "old"));
        }
        for (String language : Arrays.asList("js", "py", "python3")) {
            assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("test").code("c", "x").language(language));
            assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("test").code("c", "x").config("language", language));
        }
        assertThrows(IllegalStateException.class, () -> ReachGraph.workflow("test").answer("done").from("var.answer"));
    }

    @Test
    void rejectsUnimplementedWriteAndApprovalFieldsEvenWhenEmpty() {
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad")
                .knowledgeWrite("w", "kb", "t", "input").config("mode", "draft"));
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad")
                .knowledgeWrite("w", "kb", "t", "input").config("tags", Collections.emptyList()));
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad")
                .humanApproval("h", "t", "p").approverUsers("alice").config("approvers", Collections.emptyList()));
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad")
                .humanApproval("h", "t", "p").approverRoles("OWNER").config("approverRoleCodes", Collections.emptyList()));
    }

    @Test
    void emitsExplicitExtractModeAndRejectsConflictingNodeOptions() {
        ReachGraphSpec spec = ReachGraph.workflow("extract").parameterExtract("e", null, "input")
                .config("instruction", "not a mode").config("modelInstanceId", "model").build().getGraphSpec();
        assertEquals("expression", findNode(spec, "e").getConfig().get("extractMode"));
        for (String field : Arrays.asList("mode", "parameters", "input")) {
            assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad")
                    .parameterExtract("e", "expression", "input").config(field, "old"));
        }
        ReachGraphSpec classifier = ReachGraph.workflow("route").intentClassifier("i", "KEYWORD", "params.question")
                .build().getGraphSpec();
        assertEquals("params.question", findNode(classifier, "i").getConfig().get("inputExpression"));
        for (String field : Arrays.asList("categories", "input")) {
            assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad")
                    .intentClassifier("i", "KEYWORD", "params.question").config(field, "old"));
        }
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad").parameterExtract("e", "auto", "input"));
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad").template("t", "x").config("content", "y"));
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad").variableAggregator("v", "text").config("mode", "object"));
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad").documentExtract("d", "input", "text").config("source", "x"));
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad").retrieve("k", "faq", "q").config("knowledgeBaseCodes", "faq"));
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad").retrieve("k", "faq", "q").similarityThreshold(Double.NaN).build());
    }

    @Test
    void variableAssignmentsKeepSnapshotsOrPromoteRepeatedAndMixedCallsInOrder() {
        ReachGraphSpec spec = ReachGraph.workflow("ordered-writes")
                .variableAssign("plain").assign("n", 10).assign("previous", "var.n")
                .variableAssign("ordered").assign("n", 10).assign("var.n", 7)
                .assignOp("n", "increment", 2).assign("after", "var.n")
                .answer("done", "ok").edge("plain", "ordered").edge("ordered", "done").build().getGraphSpec();
        Map<String, Object> plain = findNode(spec, "plain").getConfig();
        assertFalse(plain.containsKey("operations"));
        assertEquals(2, ((Map<?, ?>) plain.get("assignments")).size());
        Map<String, Object> ordered = findNode(spec, "ordered").getConfig();
        assertFalse(ordered.containsKey("assignments"));
        List<?> ops = (List<?>) ordered.get("operations");
        assertEquals(4, ops.size());
        assertEquals(10, ((Map<?, ?>) ops.get(0)).get("value"));
        assertEquals(7, ((Map<?, ?>) ops.get(1)).get("value"));
        assertEquals("increment", ((Map<?, ?>) ops.get(2)).get("operator"));
        assertEquals("set", ((Map<?, ?>) ops.get(3)).get("operator"));
        assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad")
                .variableAssign("bad").assign("n", 10)
                .config("operations", Collections.singletonList(Collections.singletonMap("target", "other"))).build());
        for (String alias : Arrays.asList("overwrite", "add", "subtract")) {
            assertThrows(IllegalArgumentException.class, () -> ReachGraph.workflow("bad")
                    .variableAssign("bad").assignOp("n", alias, 2).build());
        }
    }

    @Test
    void buildsFullFeaturedWorkflowWithStructuredLlmBranchingApprovalAndPolicies() throws Exception {
        Map<String, Object> defaultHttp = new LinkedHashMap<String, Object>();
        defaultHttp.put("statusCode", Integer.valueOf(200));
        defaultHttp.put("body", "cached");

        ReachAgentGraph graph = ReachGraph.workflow("order-refund-flow")
                .name("订单退款审批流")
                .description("支持结构化 LLM、条件分支、循环、人工确认和中间回复")
                .modelInstanceId("qwen-max")
                .env("refundLimit", Integer.valueOf(500))
                .userInput("start_input")
                .nodeName("订单入参")
                .inputField("orderId", "string", true, "订单号")
                .inputField("amount", "number", true, "退款金额", Integer.valueOf(0))
                .llm("assess")
                .nodeName("风控评估")
                .systemPrompt("请输出结构化风控评估 JSON")
                .userPrompt("订单 {{ params.orderId }} 金额 {{ params.amount }}")
                .outputSchemaField("riskLevel", "string", true, "风险等级")
                .outputSchemaField("approved", "boolean", true, "是否建议放行")
                .strictJsonSchema(true)
                .contextVariable(ReachVars.params("orderId"))
                .modelParam("temperature", Double.valueOf(0.1))
                .retry(2, 500L)
                .timeoutMs(15000L)
                .variableAssign("track")
                .assign("summary", ReachVars.nodeOutputPath("assess", "riskLevel"))
                .assignOp("tags", "append", "refund")
                .assignOp("attempts", "increment", Integer.valueOf(1))
                .ifElse("risk_gate")
                .when("high_risk", ReachVars.nodeOutputPath("assess", "riskLevel"), "equals", "HIGH")
                .whenGroup("large_amount", "大额退款", "AND", Arrays.asList(
                        ReachGraph.cond(ReachVars.params("amount"), "gt", ReachVars.env("refundLimit")),
                        ReachGraph.cond(ReachVars.params("orderId"), "not_empty")))
                .defaultRoute("else")
                .answer("progress_reply", "正在为您提交高风险退款人工审核...")
                .continueAfterAnswer(true)
                .humanApproval("manager_confirm", "高风险退款确认", "确认退款订单 {{ params.orderId }}？")
                .approverRoles("FINANCE_LEAD")
                .timeoutSeconds(7200L)
                .httpRequest("notify_erp", "GET", "https://erp.internal/orders/{{ params.orderId }}")
                .header("Accept", "application/json")
                .queryParam("mode", "sync")
                .credentialRef("erp-prod")
                .httpTimeoutMs(5000)
                .retry(2, 300L)
                .errorContinue(defaultHttp)
                .answer("approved_reply", "退款已受理：{{ nodeOutput.notify_erp.body }}")
                .answer("rejected_reply", "退款申请已被拒绝")
                .edge(ReachGraph.START, "start_input")
                .edge("start_input", "assess")
                .edge("assess", "track")
                .edge("track", "risk_gate")
                .routeEdge("risk_gate", "high_risk", "progress_reply")
                .routeEdge("risk_gate", "large_amount", "progress_reply")
                .elseEdge("risk_gate", "notify_erp")
                .edge("progress_reply", "manager_confirm")
                .routeEdge("manager_confirm", "approved", "notify_erp")
                .routeEdge("manager_confirm", "rejected", "rejected_reply")
                .edge("notify_erp", "approved_reply")
                .exit("approved_reply", "rejected_reply")
                .build();

        ReachGraphSpec spec = graph.getGraphSpec();
        assertEquals(Integer.valueOf(2), spec.getSchemaVersion());
        assertEquals("start_input", spec.getEntryNodeId());
        assertEquals(Arrays.asList("approved_reply", "rejected_reply"), spec.getExitNodeIds());
        assertEquals(Integer.valueOf(500), spec.getEnv().get("refundLimit"));

        ReachGraphSpec.Node assess = findNode(spec, "assess");
        assertEquals("json", assess.getConfig().get("outputFormat"));
        assertEquals(Boolean.TRUE, assess.getConfig().get("structuredOutput"));
        assertEquals(Boolean.TRUE, assess.getConfig().get("strictJsonSchema"));
        assertEquals(2, ((List<?>) assess.getConfig().get("outputSchema")).size());
        assertEquals(Collections.singletonList("params.orderId"), assess.getConfig().get("contextVariables"));
        assertEquals(Integer.valueOf(2), assess.getRetry().getMaxAttempts());
        assertEquals(Long.valueOf(15000L), assess.getErrorPolicy().getTimeoutMs());

        ReachGraphSpec.Node track = findNode(spec, "track");
        assertFalse(track.getConfig().containsKey("assignments"));
        List<?> operations = (List<?>) track.getConfig().get("operations");
        assertEquals(3, operations.size());
        assertEquals("set", ((Map<?, ?>) operations.get(0)).get("operator"));
        assertEquals("summary", ((Map<?, ?>) operations.get(0)).get("target"));
        assertEquals(ReachVars.nodeOutputPath("assess", "riskLevel"), ((Map<?, ?>) operations.get(0)).get("value"));

        ReachGraphSpec.Node progress = findNode(spec, "progress_reply");
        assertEquals(Boolean.TRUE, progress.getConfig().get("continueAfterAnswer"));

        ReachGraphSpec.Node approval = findNode(spec, "manager_confirm");
        assertEquals("ASSIGNED", approval.getConfig().get("approverMode"));
        assertEquals(Collections.singletonList("FINANCE_LEAD"), approval.getConfig().get("approverRoles"));

        ReachGraphSpec.Node http = findNode(spec, "notify_erp");
        assertEquals("CONTINUE", http.getErrorPolicy().getStrategy());
        assertEquals(defaultHttp, http.getErrorPolicy().getDefaultOutput());

        // Verify JSON serialization omits nulls and keeps Platform GraphSpec v2 fields
        String json = ReachGraphSerializer.toJson(spec);
        Map<String, Object> parsed = mapper.readValue(json, new TypeReference<Map<String, Object>>() {
        });
        assertTrue(parsed.containsKey("env"));
        assertTrue(json.contains("\"timeoutMs\":15000"));
        assertTrue(json.contains("\"continueAfterAnswer\":true"));
        assertTrue(json.contains("\"condition\":\"route:high_risk\""));
        assertTrue(json.contains("\"sourceHandle\":\"high_risk\""));
    }

    @Test
    void buildsComputeLoopParallelClassifierAndSubWorkflowNodes() {
        ReachAgentGraph graph = ReachGraph.workflow("batch-analyzer")
                .modelInstanceId("qwen-plus")
                .intentClassifier("route_intent", "HYBRID", "input")
                .intentClass("batch", "批量分析", "处理数组", "批量", "列表")
                .confidenceThreshold(0.6)
                .listOperator("filter_items", ReachVars.params("items"))
                .listFilter("item.score", "gte", Integer.valueOf(60))
                .listSort("score", "desc")
                .listLimit(10)
                .listPluck("title")
                .loopForEach("run_each", ReachVars.nodeOutputPath("filter_items", "items"), "body_code", "body_code", "body_code")
                .parallelism(2)
                .maxIterations(20)
                .loopErrorMode("KEEP")
                .bodyOutput(ReachVars.nodeOutputPath("body_code", "upper"))
                .code("body_code", "function main(inputs) { return { upper: String(inputs.val).toUpperCase() }; }")
                .codeInput("val", ReachVars.item())
                .codeOutput("upper", "string")
                .codeTimeoutMs(2000)
                .parallel("fan_out", 2, "FAIL_FAST")
                .subWorkflow("call_sub", "wf_child_1", 3L)
                .input("query", ReachVars.params("topic"))
                .template("fmt_b", "结果：{{ var.run_each_results | join:', ' }}")
                .variableAggregator("merge_all", "object")
                .aggregateItem("child", ReachVars.nodeOutputPath("call_sub"))
                .aggregateItem("formatted", ReachVars.nodeOutputPath("fmt_b"))
                .answer("done", "{{ nodeOutput.merge_all | json }}")
                .answer("fallback", "未识别的请求")
                .edge(ReachGraph.START, "route_intent")
                .routeEdge("route_intent", "batch", "filter_items")
                .elseEdge("route_intent", "fallback")
                .edge("filter_items", "run_each")
                .edge("run_each", "fan_out")
                .edge("fan_out", "call_sub")
                .edge("fan_out", "fmt_b")
                .edge("call_sub", "merge_all")
                .edge("fmt_b", "merge_all")
                .edge("merge_all", "done")
                .edge("done", ReachGraph.END)
                .edge("fallback", ReachGraph.END)
                .build();

        ReachGraphSpec spec = graph.getGraphSpec();
        assertEquals("route_intent", spec.getEntryNodeId());
        assertEquals(Arrays.asList("done", "fallback"), spec.getExitNodeIds());

        ReachGraphSpec.Node loop = findNode(spec, "run_each");
        assertEquals("FOREACH", loop.getConfig().get("mode"));
        assertEquals(Collections.singletonList("body_code"), loop.getConfig().get("bodyNodeIds"));
        assertEquals(Integer.valueOf(2), loop.getConfig().get("parallelism"));

        ReachGraphSpec.Node sub = findNode(spec, "call_sub");
        assertEquals("wf_child_1", sub.getConfig().get("workflowId"));
        assertEquals(Long.valueOf(3L), sub.getConfig().get("versionId"));
        assertEquals("params.topic", ((Map<?, ?>) sub.getConfig().get("inputs")).get("query"));

        ReachGraphSpec.Node agg = findNode(spec, "merge_all");
        assertEquals("object", agg.getConfig().get("aggregateMode"));
        assertFalse(agg.getConfig().containsKey("mode"));
        assertEquals(2, ((List<?>) agg.getConfig().get("items")).size());
    }

    @Test
    void autoExitInferenceSkipsLoopBodyNodesWhenDeclaredLast() {
        ReachAgentGraph graph = ReachGraph.workflow("loop-exit-check")
                .loopWhile("retry_loop", "step_body", "step_body", "step_body")
                .breakCondition("var.done", "equals", Boolean.TRUE)
                .loopVariable("done", Boolean.FALSE)
                .maxIterations(5)
                .code("step_body", "function main(inputs) { return { done: true }; }")
                .build();

        ReachGraphSpec spec = graph.getGraphSpec();
        assertEquals("retry_loop", spec.getEntryNodeId());
        assertEquals(Collections.singletonList("retry_loop"), spec.getExitNodeIds());
    }

    @Test
    void enforcesNodeTypeSafetyOnSpecializedModifiers() {
        IllegalStateException ex = assertThrows(IllegalStateException.class, () ->
                ReachGraph.workflow("bad")
                        .answer("a", "hi")
                        .outputSchemaField("x", "string", true, "bad"));
        assertTrue(ex.getMessage().contains("expected LLM"));
    }

    @Test
    void reachVarsProvidesCanonicalPathsAndTemplateHelpers() {
        assertEquals("params.orderId", ReachVars.params("orderId"));
        assertEquals("env.region", ReachVars.env("region"));
        assertEquals("sys.userId", ReachVars.sys("userId"));
        assertEquals("var.total", ReachVars.varPath("total"));
        assertEquals("nodeOutput.search.hits.0.content", ReachVars.nodeOutputPath("search", "hits", "0", "content"));
        assertEquals("var.item", ReachVars.item());
        assertEquals("var.item.id", ReachVars.item("id"));
        assertEquals("var.index", ReachVars.index());
        assertEquals("{{ params.name | default:'匿名' }}", ReachVars.expr("params.name | default:'匿名'"));
    }

    @Test
    void buildsVisionLlmAndDocumentExtractNodes() {
        ReachAgentGraph graph = ReachGraph.workflow("multimodal-audit")
                .modelInstanceId("qwen-vl")
                .documentExtract("parse_doc", ReachVars.params("rawHtml"), "markdown")
                .extractDocField("invoiceNo", "string", "INV-([0-9]+)")
                .llm("inspect_img")
                .userPrompt("结合文档 {{ nodeOutput.parse_doc.text }} 核对图片")
                .vision(ReachVars.params("photoUrl"))
                .edge(ReachGraph.START, "parse_doc")
                .edge("parse_doc", "inspect_img")
                .edge("inspect_img", ReachGraph.END)
                .build();

        ReachGraphSpec spec = graph.getGraphSpec();
        ReachGraphSpec.Node doc = findNode(spec, "parse_doc");
        assertEquals("DOCUMENT_EXTRACT", doc.getType());
        assertEquals("markdown", doc.getConfig().get("format"));
        assertEquals(1, ((List<?>) doc.getConfig().get("fields")).size());

        ReachGraphSpec.Node vlm = findNode(spec, "inspect_img");
        assertEquals(Boolean.TRUE, vlm.getConfig().get("visionEnabled"));
        assertEquals(Collections.singletonList("params.photoUrl"), vlm.getConfig().get("visionInputs"));
    }

    @Test
    void buildsAllTwentyThreeNodeTypesAndConversationVariablesIntoValidGraphSpecJson() throws Exception {
        Map<String, Object> filterItem = new LinkedHashMap<String, Object>();
        filterItem.put("field", "fileType");
        filterItem.put("operator", "in");
        filterItem.put("value", "pdf,md");

        Map<String, Object> renderSchema = new LinkedHashMap<String, Object>();
        renderSchema.put("layout", "compact");

        ReachAgentGraph graph = ReachGraph.workflow("all-23-nodes-parity")
                .name("23节点全量GraphSpec契约校验")
                .modelInstanceId("qwen-max")
                .env("REGION", "cn-east")
                .conversationVar("sessionTopic", "string")
                .conversationVar("retryBudget", "integer", Integer.valueOf(3))
                .conversationVar("turnCount", "integer", Integer.valueOf(0), "多轮计数")
                // 1. USER_INPUT
                .userInput("n_user_input")
                .inputField("orderId", "string", true, "订单号")
                // 2. LLM
                .llm("n_llm")
                .userPrompt("分析 {{ params.orderId }}")
                .agentTools(4, "erp:order.lookup", "erp:stock.check")
                // 3. KNOWLEDGE_RETRIEVAL
                .retrieve("n_retrieve", "kb_orders", "params.orderId")
                .knowledgeBase("kb_policy")
                .topK(5)
                .similarityThreshold(0.65)
                .searchMode("hybrid")
                .rerankEnabled(true)
                .evidencePolicy("REQUIRED")
                .metadataFilters(Arrays.<Object>asList(filterItem))
                .metadataFilterLogic("OR")
                // 4. KNOWLEDGE_WRITE
                .knowledgeWrite("n_kb_write", "kb_audit", "审计标题", "lastOutput")
                // 5. TOOL
                .tool("n_tool")
                .qualifiedName("erp:order.getDetail")
                .credentialRef("erp-cred")
                .input("orderId", "params.orderId")
                // 6. HTTP_REQUEST
                .httpRequest("n_http", "POST", "https://erp.example.com/api/orders")
                .header("X-Trace", "1")
                .body("json", "{\"id\":\"{{ params.orderId }}\"}")
                .retryAllowNonIdempotent(true)
                // 7. MCP_CALL
                .mcpCall("n_mcp", "https://mcp.example.com/rpc", "inventory.lookup")
                .serverRef("erp-mcp")
                .credentialRef("mcp-cred")
                .mcpTimeoutMs(15000)
                .header("X-Env", "prod")
                .mcpInput("sku", "params.orderId")
                .retryAllowNonIdempotent(true)
                // 8. DOCUMENT_EXTRACT
                .documentExtract("n_doc", "params.rawDoc", "markdown")
                .extractDocField("orderNo", "string", "ORD-([0-9]+)")
                .maxChars(50000)
                // 9. PARAMETER_EXTRACT
                .parameterExtract("n_param", "expression", "input")
                .extractField("sku", "string", true, "params.orderId", "SKU", "DEFAULT_SKU")
                // 10. INTENT_CLASSIFIER
                .intentClassifier("n_intent", "KEYWORD", "input")
                .intentClass("refund", "退款", "申请退款", "退", "refund")
                // 11. IF_ELSE
                .ifElse("n_if")
                .when("ok", "params.orderId", "not_empty")
                // 12. VARIABLE_ASSIGN
                .variableAssign("n_assign")
                .assignOp("conversation.turnCount", "increment", Integer.valueOf(1))
                // 13. VARIABLE_AGGREGATOR
                .variableAggregator("n_agg", "first_non_empty")
                .aggregateItem("primary", "nodeOutput.n_tool")
                // 14. TEMPLATE
                .template("n_tpl", "订单={{ params.orderId }}")
                // 15. CODE (Python)
                .code("n_code", "def main(inputs):\n    return {'ok': True}")
                .language("python")
                .codeInput("orderId", "params.orderId")
                .codeOutput("ok", "boolean")
                // 16. LIST_OPERATOR
                .listOperator("n_list", "var.items")
                .listLimit(5)
                // 17. LOOP
                .loopForEach("n_loop", "nodeOutput.n_list.items", "n_tpl", "n_tpl", "n_tpl")
                // 18. PARALLEL
                .parallel("n_parallel", 2, "FAIL_FAST")
                // 19. SUB_WORKFLOW
                .subWorkflow("n_sub", "wf_child", 12L)
                .input("orderId", "params.orderId")
                // 20. HUMAN_APPROVAL
                .humanApproval("n_approval", "主管审批", "是否放行？")
                .approverMode("ASSIGNED")
                .approverUsers("alice", "bob")
                .approverRoles("MANAGER")
                .allowRunnerApprove(true)
                .timeoutSeconds(1800L)
                .onTimeout("route_timeout")
                .notifyWebhookFormat("feishu")
                .notifyWebhookUrl("https://open.feishu.cn/hook/abc")
                // 21. INTERACTION
                .interaction("n_interaction", "USER_CHOICE", "选择方案")
                .interactionMessage("请选择处理渠道")
                .interactionComponent("CARD")
                .interactionField("channel", "string", true, "渠道")
                .interactionOption("standard", "标准")
                .interactionOption("express", "加急", "express_route")
                .renderSchema(renderSchema)
                // 22. PAGE_ACTION
                .pageAction("n_page", "orders.detail", "orders.openDrawer", "打开详情抽屉")
                .projectCode("erp")
                .routePattern("/orders/:id")
                .confirm(true)
                .arg("orderId", "params.orderId")
                .outputAlias("drawer_res")
                // 23. ANSWER
                .answer("n_answer", "处理完成：{{ params.orderId }}")
                .directAnswer(true)
                .edge("n_user_input", "n_answer")
                .entry("n_user_input")
                .exit("n_answer")
                .build();

        ReachGraphSpec spec = graph.getGraphSpec();
        assertEquals(23, spec.getNodes().size());
        assertNotNull(spec.getConversationVariables());
        assertEquals(3, spec.getConversationVariables().size());
        assertEquals("turnCount", spec.getConversationVariables().get(2).get("name"));
        assertEquals(Integer.valueOf(0), spec.getConversationVariables().get(2).get("defaultValue"));
        assertEquals("多轮计数", spec.getConversationVariables().get(2).get("description"));

        ReachGraphSpec.Node retrieve = findNode(spec, "n_retrieve");
        assertEquals(Boolean.TRUE, retrieve.getConfig().get("rerankEnabled"));
        assertEquals("OR", retrieve.getConfig().get("metadataFilterLogic"));
        assertEquals(1, ((List<?>) retrieve.getConfig().get("metadataFilters")).size());

        ReachGraphSpec.Node kbWrite = findNode(spec, "n_kb_write");
        assertEquals(3, kbWrite.getConfig().size());
        assertEquals("kb_audit", kbWrite.getConfig().get("knowledgeBaseCode"));
        assertEquals("审计标题", kbWrite.getConfig().get("titleExpression"));
        assertEquals("lastOutput", kbWrite.getConfig().get("contentExpression"));
        assertFalse(kbWrite.getConfig().containsKey("tags"));
        assertFalse(kbWrite.getConfig().containsKey("mode"));

        ReachGraphSpec.Node http = findNode(spec, "n_http");
        assertEquals(Boolean.TRUE, http.getConfig().get("retryAllowNonIdempotent"));

        assertEquals("erp:order.getDetail", findNode(spec, "n_tool").getRef().getName());
        ReachGraphSpec.Node mcp = findNode(spec, "n_mcp");
        assertEquals("https://mcp.example.com/rpc", mcp.getConfig().get("serverUrl"));
        assertEquals("inventory.lookup", mcp.getConfig().get("toolName"));
        assertEquals("mcp-cred", mcp.getConfig().get("credentialRef"));
        assertEquals(Integer.valueOf(15000), mcp.getConfig().get("timeoutMs"));
        assertEquals(Boolean.TRUE, mcp.getConfig().get("retryAllowNonIdempotent"));
        assertEquals("params.orderId", ((Map<?, ?>) mcp.getConfig().get("inputMapping")).get("sku"));
        assertEquals("prod", ((Map<?, ?>) mcp.getConfig().get("headers")).get("X-Env"));

        ReachGraphSpec.Node code = findNode(spec, "n_code");
        assertEquals("python", code.getConfig().get("language"));

        ReachGraphSpec.Node approval = findNode(spec, "n_approval");
        assertEquals("ASSIGNED", approval.getConfig().get("approverMode"));
        assertEquals(Arrays.asList("alice", "bob"), approval.getConfig().get("approverUsers"));
        assertEquals(Collections.singletonList("MANAGER"), approval.getConfig().get("approverRoles"));
        assertEquals(Boolean.TRUE, approval.getConfig().get("allowRunnerApprove"));
        assertEquals("route_timeout", approval.getConfig().get("onTimeout"));
        assertEquals("feishu", approval.getConfig().get("notifyWebhookFormat"));
        assertEquals("https://open.feishu.cn/hook/abc", approval.getConfig().get("notifyWebhookUrl"));

        ReachGraphSpec.Node interaction = findNode(spec, "n_interaction");
        assertEquals("请选择处理渠道", interaction.getConfig().get("message"));
        assertEquals(1, ((List<?>) interaction.getConfig().get("fields")).size());
        assertEquals(2, ((List<?>) interaction.getConfig().get("options")).size());
        assertEquals(renderSchema, interaction.getConfig().get("renderSchema"));

        ReachGraphSpec.Node pageAction = findNode(spec, "n_page");
        assertEquals("orders.detail", pageAction.getConfig().get("pageKey"));
        assertEquals("orders.openDrawer", pageAction.getConfig().get("actionKey"));
        assertEquals("打开详情抽屉", pageAction.getConfig().get("title"));
        assertEquals("/orders/:id", pageAction.getConfig().get("routePattern"));
        assertEquals(Boolean.TRUE, pageAction.getConfig().get("confirm"));
        assertEquals("drawer_res", pageAction.getConfig().get("outputAlias"));
        assertEquals("params.orderId", ((Map<?, ?>) pageAction.getConfig().get("args")).get("orderId"));

        String json = ReachGraphSerializer.toJson(spec);
        Map<String, Object> parsed = mapper.readValue(json, new TypeReference<Map<String, Object>>() {
        });
        assertEquals(Integer.valueOf(2), parsed.get("schemaVersion"));
        assertEquals(3, ((List<?>) parsed.get("conversationVariables")).size());
        List<?> serializedNodes = (List<?>) parsed.get("nodes");
        assertEquals(23, serializedNodes.size());
    }

    @Test
    void buildsFileInputOutputNestedLlmSchemaMemoryMessagesInteractionExtrasAndWebhookSecret() throws Exception {
        Map<String, Object> subProp = new LinkedHashMap<String, Object>();
        subProp.put("name", "sku");
        subProp.put("type", "string");
        subProp.put("required", Boolean.TRUE);

        Map<String, Object> nestedArrayField = new LinkedHashMap<String, Object>();
        nestedArrayField.put("name", "items");
        nestedArrayField.put("type", "array");
        nestedArrayField.put("required", Boolean.TRUE);
        nestedArrayField.put("itemType", "object");
        nestedArrayField.put("itemProperties", Collections.<Object>singletonList(subProp));

        Map<String, Object> msgSys = new LinkedHashMap<String, Object>();
        msgSys.put("id", "sys_1");
        msgSys.put("role", "system");
        msgSys.put("content", "你是审计专家");
        msgSys.put("enabled", Boolean.TRUE);

        Map<String, Object> msgUser = new LinkedHashMap<String, Object>();
        msgUser.put("id", "usr_1");
        msgUser.put("role", "user");
        msgUser.put("content", "核查 {{ nodeOutput.f_in }}");
        msgUser.put("enabled", Boolean.TRUE);

        Map<String, Object> actionBtn = new LinkedHashMap<String, Object>();
        actionBtn.put("id", "submit");
        actionBtn.put("label", "确认提交");

        Map<String, Object> binding = new LinkedHashMap<String, Object>();
        binding.put("sourceKind", "TOOL");
        binding.put("qualifiedName", "erp:order.confirm");

        Map<String, Object> dataSources = new LinkedHashMap<String, Object>();
        dataSources.put("warehouses", "nodeOutput.mcp_sync");

        ReachAgentGraph graph = ReachGraph.workflow("s4-file-and-nested-llm")
                .fileInput("f_in", "params.contractFile")
                .nodeName("上传合同")
                .outputAlias("contract_text")
                .llm("llm_nested")
                .outputSchema(Collections.<Object>singletonList(nestedArrayField))
                .strictJsonSchema(true)
                .schemaRepairRetries(2)
                .memory(true, 10)
                .promptTemplateMode("messages")
                .messages(Arrays.<Object>asList(msgSys, msgUser))
                .mcpCall("mcp_sync", "https://mcp.example.com/v1", "warehouse.list")
                .serverRef("erp-mcp")
                .retryAllowNonIdempotent(true)
                .retry(3, 800L)
                .dynamicParallel("dyn_par", "params.topics", "topic", "idx", 16, 4, "ui_review")
                .failureMode("CONTINUE")
                .interaction("ui_review", "REVIEW_EDIT", "复核清单")
                .interactionActions(Collections.<Object>singletonList(actionBtn))
                .interactionProtectedAction("orders.forceConfirm")
                .interactionBinding(binding)
                .interactionDataSources(dataSources)
                .humanApproval("app_null_secret", "空环境变量测试", "确认？")
                .defaultRoute("rejected")
                .notifyWebhookUrl("https://hook.example.com/1")
                .notifyWebhookSecret(null)
                .humanApproval("app_with_secret", "带密钥测试", "确认？")
                .notifyWebhookSecret("env-injected-secret")
                .fileOutput("f_out", "audit-report.xlsx", "nodeOutput.llm_nested")
                .nodeName("导出审计表")
                .outputAlias("report_file")
                .customNode("ext_future", "FUTURE_CUSTOM")
                .config("customKey", "customVal")
                .edge("f_in", "llm_nested")
                .edge("llm_nested", "mcp_sync")
                .edge("mcp_sync", "dyn_par")
                .edge("dyn_par", "ui_review")
                .edge("ui_review", "app_null_secret")
                .routeEdge("app_null_secret", "approved", "app_with_secret")
                .routeEdge("app_with_secret", "approved", "f_out")
                .edge("f_out", "ext_future")
                .entry("f_in")
                .exit("f_out", "ext_future")
                .build();

        ReachGraphSpec spec = graph.getGraphSpec();
        assertEquals("f_in", spec.getEntryNodeId());
        assertEquals(Arrays.asList("f_out", "ext_future"), spec.getExitNodeIds());

        ReachGraphSpec.Node fileIn = findNode(spec, "f_in");
        assertEquals("FILE_INPUT", fileIn.getType());
        assertEquals("上传合同", fileIn.getName());
        assertEquals("params.contractFile", fileIn.getConfig().get("sourceExpression"));
        assertEquals("contract_text", fileIn.getConfig().get("outputAlias"));

        ReachGraphSpec.Node llm = findNode(spec, "llm_nested");
        assertEquals(Integer.valueOf(2), llm.getConfig().get("schemaRepairRetries"));
        assertEquals(Boolean.TRUE, llm.getConfig().get("memoryEnabled"));
        assertEquals(Integer.valueOf(10), llm.getConfig().get("memoryWindowSize"));
        assertEquals("messages", llm.getConfig().get("promptTemplateMode"));
        assertEquals(2, ((List<?>) llm.getConfig().get("messages")).size());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> savedSchema = (List<Map<String, Object>>) llm.getConfig().get("outputSchema");
        assertEquals("object", savedSchema.get(0).get("itemType"));
        assertEquals(1, ((List<?>) savedSchema.get(0).get("itemProperties")).size());

        ReachGraphSpec.Node dynPar = findNode(spec, "dyn_par");
        assertEquals("CONTINUE", dynPar.getConfig().get("failureMode"));

        ReachGraphSpec.Node interaction = findNode(spec, "ui_review");
        assertEquals("orders.forceConfirm", interaction.getConfig().get("protectedAction"));
        assertEquals(1, ((List<?>) interaction.getConfig().get("actions")).size());
        assertEquals("TOOL", ((Map<?, ?>) interaction.getConfig().get("binding")).get("sourceKind"));
        assertEquals("nodeOutput.mcp_sync", ((Map<?, ?>) interaction.getConfig().get("dataSources")).get("warehouses"));

        ReachGraphSpec.Node appNull = findNode(spec, "app_null_secret");
        assertEquals("rejected", appNull.getConfig().get("defaultRoute"));
        assertFalse(appNull.getConfig().containsKey("notifyWebhookSecret"));

        ReachGraphSpec.Node appWithSecret = findNode(spec, "app_with_secret");
        assertEquals("env-injected-secret", appWithSecret.getConfig().get("notifyWebhookSecret"));

        ReachGraphSpec.Node fileOut = findNode(spec, "f_out");
        assertEquals("FILE_OUTPUT", fileOut.getType());
        assertEquals("audit-report.xlsx", fileOut.getConfig().get("fileName"));
        assertEquals("nodeOutput.llm_nested", fileOut.getConfig().get("sourceExpression"));
        assertEquals("report_file", fileOut.getConfig().get("outputAlias"));

        ReachGraphSpec.Node ext = findNode(spec, "ext_future");
        assertEquals("FUTURE_CUSTOM", ext.getType());
        assertEquals("customVal", ext.getConfig().get("customKey"));
    }

    private static ReachGraphSpec.Node findNode(ReachGraphSpec spec, String id) {
        for (ReachGraphSpec.Node node : spec.getNodes()) {
            if (id.equals(node.getId())) {
                return node;
            }
        }
        assertNotNull(null, "Missing node: " + id);
        return null;
    }
}

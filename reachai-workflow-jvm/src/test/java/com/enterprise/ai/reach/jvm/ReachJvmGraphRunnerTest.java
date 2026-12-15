package com.enterprise.ai.reach.jvm;

import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraph;
import com.enterprise.ai.reach.sdk.graph.ReachVars;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReachJvmGraphRunnerTest {

    @Test
    void runsReachGraphBranchingExtractReadOnlyToolAndBridgedLlmLocally() {
        ReachAgentGraph def = ReachGraph.workflow("invoice-local-test")
                .name("本地单测发票流")
                .documentExtract("doc", "params.html", "text")
                .extractDocField("invoiceNo", "string", "INV-([0-9]+)")
                .ifElse("route_vip")
                .when("vip", "params.tier", "equals", "VIP")
                .defaultRoute("normal")
                .tool("lookup_order")
                .qualifiedName("erp:order.query")
                .input("invoiceNo", "{{ nodeOutput.doc.invoiceNo }}")
                .llm("summarize", "m-1", "总结：{{ nodeOutput.lookup_order }}")
                .answer("vip_ans", "VIP={{ nodeOutput.summarize }}")
                .answer("normal_ans", "NORMAL={{ nodeOutput.doc.invoiceNo }}")
                .edge("doc", "route_vip")
                .routeEdge("route_vip", "vip", "lookup_order")
                .routeEdge("route_vip", "normal", "normal_ans")
                .edge("lookup_order", "summarize")
                .edge("summarize", "vip_ans")
                .exit("vip_ans")
                .exit("normal_ans")
                .build();

        ReachJvmGraphRunner runner = ReachJvmGraphRunner.builder()
                .readOnlyTool("erp:order.query", args -> "ORDER#" + args.get("invoiceNo"))
                .llmBridge((modelId, sys, user, ctx) -> "[" + modelId + "]" + user)
                .build();

        ReachJvmGraphRunner.GraphRunResult vip = runner.run(def, Map.of(
                "html", "<p>发票号：INV-5501</p>",
                "tier", "VIP"));
        assertTrue(vip.success(), vip.errorMessage());
        assertEquals("VIP=[m-1]总结：ORDER#5501", vip.answer());

        ReachJvmGraphRunner.GraphRunResult normal = runner.run(def, Map.of(
                "html", "<p>发票号：INV-5502</p>",
                "tier", "STANDARD"));
        assertTrue(normal.success(), normal.errorMessage());
        assertEquals("NORMAL=5502", normal.answer());
    }

    @Test
    void supportsRetrieveWithKnowledgeBaseCodesAndEvidenceRouting() {
        ReachAgentGraph graph = ReachGraph.workflow("kb-retrieve-local")
                .retrieve("kb_lookup", "kb_orders", "params.question")
                .knowledgeBase("kb_policy")
                .topK(3)
                .evidencePolicy("REQUIRED")
                .answer("with_ev", "HITS={{ nodeOutput.kb_lookup }}")
                .answer("no_ev", "NO_EVIDENCE")
                .routeEdge("kb_lookup", "evidence", "with_ev")
                .routeEdge("kb_lookup", "no_evidence", "no_ev")
                .exit("with_ev", "no_ev")
                .build();

        List<String> queriedKbs = new ArrayList<>();
        ReachJvmGraphRunner runner = ReachJvmGraphRunner.builder()
                .knowledgeBridge((kbId, query, topK) -> {
                    queriedKbs.add(kbId + ":" + query + ":" + topK);
                    return "miss".equals(query) ? List.of() : List.of(kbId + "-hit");
                })
                .build();

        ReachJvmGraphRunner.GraphRunResult hit = runner.run(graph, Map.of("question", "refund"));
        assertTrue(hit.success(), hit.errorMessage());
        assertEquals(List.of("kb_orders:refund:3", "kb_policy:refund:3"), queriedKbs);
        assertEquals("HITS=[kb_orders-hit, kb_policy-hit]", hit.answer());

        ReachJvmGraphRunner.GraphRunResult miss = runner.run(graph, Map.of("question", "miss"));
        assertTrue(miss.success(), miss.errorMessage());
        assertEquals("NO_EVIDENCE", miss.answer());
    }

    @Test
    void runsUserInputListOperatorLoopsParallelAggregatorAndCodeExpressionDeterministically() {
        ReachAgentGraph graph = ReachGraph.workflow("deterministic-compute-flow")
                .conversationVar("turnCount", "integer", 1, "轮次")
                .userInput("start_input")
                .inputField("items", "array", true, "待处理列表")
                .inputField("multiplier", "number", false, "倍数", 10)
                .listOperator("list_ops", "params.items")
                .listFilter("item.active", "equals", true)
                .listSort("score", "desc")
                .listUnique("code")
                .listOffset(1)
                .listLimit(2)
                .listPluck("score")
                .loopForEach("foreach_mul", "nodeOutput.list_ops.items", "mul_expr", "mul_expr", "mul_expr")
                .bodyOutput("nodeOutput.mul_expr.scaled")
                .codeExpression("mul_expr")
                .codeOutput("scaled", "var.item * params.multiplier")
                .loopWhile("while_counter", "inc_step", "inc_step", "inc_step")
                .loopVariable("counter", 0)
                .breakCondition("var.counter", "gte", 3)
                .maxIterations(10)
                .variableAssign("inc_step")
                .assignOp("var.counter", "increment", 1)
                .parallel("fan_out", 2, "FAIL_FAST")
                .template("branch_a", "SCALED={{ var.foreach_mul_results }}")
                .variableAssign("branch_b")
                .assignOp("conversation.turnCount", "increment", 1)
                .assign("finalCounter", "var.counter")
                .variableAggregator("agg_join", "text")
                .aggregateItem("a", "nodeOutput.branch_a")
                .aggregateItem("b", "var.finalCounter")
                .aggregateItem("turn", "conversation.turnCount")
                .template("{{ a }}|CNT={{ b }}|TURN={{ turn }}")
                .answer("done", "{{ nodeOutput.agg_join }}")
                .edge("start_input", "list_ops")
                .edge("list_ops", "foreach_mul")
                .edge("foreach_mul", "while_counter")
                .edge("while_counter", "fan_out")
                .edge("fan_out", "branch_a")
                .edge("fan_out", "branch_b")
                .edge("branch_a", "agg_join")
                .edge("branch_b", "agg_join")
                .edge("agg_join", "done")
                .entry("start_input")
                .exit("done")
                .build();

        List<Map<String, Object>> rawItems = List.of(
                Map.of("code", "A", "score", 95, "active", true),
                Map.of("code", "A", "score", 95, "active", true),
                Map.of("code", "B", "score", 80, "active", true),
                Map.of("code", "C", "score", 70, "active", false),
                Map.of("code", "D", "score", 60, "active", true),
                Map.of("code", "E", "score", 50, "active", true));

        ReachJvmGraphRunner runner = ReachJvmGraphRunner.builder().build();
        ReachJvmGraphRunner.GraphRunResult res = runner.run(graph, Map.of("items", rawItems));
        assertTrue(res.success(), res.errorMessage());
        assertEquals("SCALED=[800, 600]|CNT=3|TURN=2", res.answer(),
                () -> "visited=" + res.visitedNodeIds() + ", outputs=" + res.nodeOutputs());
    }

    @Test
    void rejectsPlatformGovernedApprovalAndUnboundToolsFailClosed() {
        ReachJvmGraphRunner runner = ReachJvmGraphRunner.builder().build();

        ReachAgentGraph approvalGraph = ReachGraph.workflow("approval-only")
                .humanApproval("approve", "审批", "请审批")
                .answer("done", "ok")
                .edge("approve", "done")
                .build();
        ReachJvmGraphRunner.GraphRunResult approvalRejected = runner.run(approvalGraph, Map.of());
        assertFalse(approvalRejected.success());
        assertEquals("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED", approvalRejected.code());

        ReachAgentGraph mcpGraph = ReachGraph.workflow("mcp-only")
                .mcpCall("mcp", "https://mcp.example.com/rpc", "stock.check")
                .build();
        assertEquals("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED", runner.run(mcpGraph, Map.of()).code());

        ReachAgentGraph pageGraph = ReachGraph.workflow("page-only")
                .pageAction("pa", "orders.detail", "orders.refresh")
                .build();
        assertEquals("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED", runner.run(pageGraph, Map.of()).code());

        ReachAgentGraph kbWriteGraph = ReachGraph.workflow("kbw-only")
                .knowledgeWrite("kbw", "kb_1", "Title", "lastOutput")
                .build();
        assertEquals("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED", runner.run(kbWriteGraph, Map.of()).code());

        ReachAgentGraph subWfGraph = ReachGraph.workflow("sub-only")
                .subWorkflow("sub", "wf_child", 1L)
                .build();
        assertEquals("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED", runner.run(subWfGraph, Map.of()).code());

        ReachAgentGraph fileDocGraph = ReachGraph.workflow("doc-file-only")
                .documentExtract("doc", ReachVars.params("fileRef"), "text")
                .build();
        assertEquals("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED",
                runner.run(fileDocGraph, Map.of("fileRef", "wf_file_12345")).code());

        ReachAgentGraph pyCodeGraph = ReachGraph.workflow("py-sandbox-only")
                .code("py", "def main(inputs):\n    return {'ok': True}")
                .language("python")
                .build();
        assertEquals("JVM_GRAPH_PLATFORM_SANDBOX_REQUIRED", runner.run(pyCodeGraph, Map.of()).code());
    }

    @Test
    void supportsOptInInteractiveTestingWithReviewEditAndHumanApprovalPauseResume() {
        ReachAgentGraph graph = ReachGraph.workflow("review-and-approve")
                .reviewEdit("review_draft", "审阅退款方案", "params.draft")
                .interactionField("orderId", "string", true, "订单号")
                .interactionField("refundAmount", "number", true, "退款金额")
                .outputAlias("reviewed")
                .humanApproval("manager_gate", "主管终审", "请审批 {{ var.reviewed.orderId }} 金额 {{ var.reviewed.refundAmount }}")
                .answer("approved_done", "APPROVED={{ var.reviewed.orderId }}:{{ var.reviewed.refundAmount }}")
                .answer("review_rejected", "REVIEW_REJECTED")
                .answer("manager_rejected", "MANAGER_REJECTED")
                .edge("review_draft", "manager_gate")
                .routeEdge("review_draft", "reject", "review_rejected")
                .edge("manager_gate", "approved_done")
                .routeEdge("manager_gate", "rejected", "manager_rejected")
                .exit("approved_done", "review_rejected", "manager_rejected")
                .build();

        ReachJvmGraphRunner runner = ReachJvmGraphRunner.builder()
                .enableInteractiveTesting()
                .build();

        ReachJvmGraphRunner.GraphRunResult pausedReview = runner.run(graph, Map.of(
                "draft", Map.of("orderId", "ORD-301", "refundAmount", 88.0)));
        assertTrue(pausedReview.waiting());
        assertEquals("review_draft", pausedReview.waitingNodeId());
        @SuppressWarnings("unchecked")
        Map<String, Object> prefilled = (Map<String, Object>) pausedReview.uiRequest().get("prefilled");
        assertEquals("ORD-301", prefilled.get("orderId"));
        assertEquals(88.0, ((Number) prefilled.get("refundAmount")).doubleValue(), 0.001);

        // Reject directly from REVIEW_EDIT -> routes strictly to review_rejected without falling through always edge
        ReachJvmGraphRunner.GraphRunResult reviewRej = runner.resume(pausedReview, "reject", Map.of());
        assertTrue(reviewRej.success(), reviewRej.errorMessage());
        assertEquals("REVIEW_REJECTED", reviewRej.answer());

        // Submit edited refundAmount -> advances to HUMAN_APPROVAL and pauses again
        ReachJvmGraphRunner.GraphRunResult pausedManager = runner.resume(
                pausedReview, "submit", Map.of("refundAmount", 66.5));
        assertTrue(pausedManager.waiting());
        assertEquals("manager_gate", pausedManager.waitingNodeId());
        assertEquals("请审批 ORD-301 金额 66.5", pausedManager.uiRequest().get("prompt"));

        // Approve at manager_gate -> completes workflow with edited value
        ReachJvmGraphRunner.GraphRunResult completed = runner.resume(pausedManager, "approved", Map.of());
        assertTrue(completed.success(), completed.errorMessage());
        assertEquals("APPROVED=ORD-301:66.5", completed.answer());

        // Reject at manager_gate -> routes to manager_rejected
        ReachJvmGraphRunner.GraphRunResult mgrRej = runner.resume(pausedManager, "rejected", Map.of());
        assertTrue(mgrRej.success(), mgrRej.errorMessage());
        assertEquals("MANAGER_REJECTED", mgrRej.answer());
    }

    @Test
    void supportsLocalAgentToolsLoopStructuredRepairAndOptInExternalMocks() {
        ReachAgentGraph childGraph = ReachGraph.workflow("tax-child")
                .code("calc_tax", "def main(inputs): return {'tax': inputs['amount'] * 0.1}")
                .language("python")
                .codeInput("amount", "params.amount")
                .answer("child_ans", "{{ nodeOutput.calc_tax.tax }}")
                .edge("calc_tax", "child_ans")
                .exit("child_ans")
                .build();

        ReachAgentGraph parentGraph = ReachGraph.workflow("full-mock-suite")
                .httpRequest("fetch_fx", "GET", "https://fx.internal/rate")
                .queryParam("currency", "{{ params.currency }}")
                .mcpCall("mcp_stock", "https://mcp.internal/rpc", "stock.reserve")
                .mcpInput("sku", "params.sku")
                .subWorkflow("sub_tax", "tax-child", 1L)
                .input("amount", "params.amount")
                .llm("agent_calc", "m-pro", "核算订单 {{ params.orderId }}")
                .agentTools(3, "erp:order.detail")
                .outputSchemaField("summary", "string", true, "摘要")
                .outputSchemaField("total", "number", true, "总额")
                .schemaRepairRetries(1)
                .answer("done", "{{ nodeOutput.agent_calc.summary }}|TOTAL={{ nodeOutput.agent_calc.total }}|TAX={{ nodeOutput.sub_tax.answer }}|FX={{ nodeOutput.fetch_fx.rate }}|MCP={{ nodeOutput.mcp_stock.reserved }}")
                .edge("fetch_fx", "mcp_stock")
                .edge("mcp_stock", "sub_tax")
                .edge("sub_tax", "agent_calc")
                .edge("agent_calc", "done")
                .exit("done")
                .build();

        java.util.concurrent.atomic.AtomicInteger llmTurns = new java.util.concurrent.atomic.AtomicInteger();
        ReachJvmGraphRunner runner = ReachJvmGraphRunner.builder()
                .mockHttpHandler((method, url, headers, query, body) -> Map.of("rate", "USD".equals(query.get("currency")) ? 7.2 : 1.0))
                .mockMcpHandler((server, tool, args) -> Map.of("reserved", true, "sku", args.get("sku")))
                .mockSubWorkflow("tax-child", childGraph)
                .codeRunner((lang, code, inputs) -> {
                    double amt = ((Number) inputs.get("amount")).doubleValue();
                    return Map.of("tax", amt * 0.1, "__progress", List.of("tax_computed"));
                })
                .readOnlyTool("erp:order.detail", args -> Map.of("orderId", args.get("orderId"), "base", 200))
                .toolAwareLlmBridge((modelId, messages, tools, ctx) -> {
                    int turn = llmTurns.incrementAndGet();
                    if (turn == 1) {
                        return ReachJvmGraphRunner.LocalLlmTurn.callTools(List.of(
                                new ReachJvmGraphRunner.LocalToolCall("tc_1", "erp_order_detail", Map.of("orderId", "ORD-500"))));
                    }
                    if (turn == 2) {
                        // Missing required 'total' field -> triggers automatic local schema repair turn 3!
                        return ReachJvmGraphRunner.LocalLlmTurn.text("{\"summary\":\"缺少总额\"}");
                    }
                    return ReachJvmGraphRunner.LocalLlmTurn.text("{\"summary\":\"订单ORD-500已核算\",\"total\":220}");
                })
                .build();

        ReachJvmGraphRunner.GraphRunResult res = runner.run(parentGraph, Map.of(
                "orderId", "ORD-500",
                "currency", "USD",
                "sku", "SKU-9",
                "amount", 200));
        assertTrue(res.success(), res.errorMessage());
        assertEquals(3, llmTurns.get());
        assertEquals("订单ORD-500已核算|TOTAL=220|TAX=20.0|FX=7.2|MCP=true", res.answer());
    }
}

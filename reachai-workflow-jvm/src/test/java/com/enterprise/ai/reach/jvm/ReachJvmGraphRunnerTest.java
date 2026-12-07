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
}

package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallRequest;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallResult;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.SearchRequest;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.SearchResult;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.enterprise.ai.common.page.AssistantPageContract.*;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantPageClient;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SupervisorProjectCapabilityToolboxTest {

    private final RuntimeAssistantCapabilityClient client = mock(RuntimeAssistantCapabilityClient.class);
    private final SupervisorProjectCapabilityToolbox toolbox =
            new SupervisorProjectCapabilityToolbox(client, new ObjectMapper());
    private final RecordingHost host = new RecordingHost();
    private final WorkflowExecutionIdentity employee =
            WorkflowExecutionIdentity.fromEmbedSession("default", 1L, "yudao-erp", "1");

    @Test
    void opensOnlyForAVerifiedBusinessEmployeeOnAConfigurationThatAllowsIt() {
        assertNotNull(toolbox.open(config("PROJECT_CAPABILITIES"), employee, false, host));
        assertNull(toolbox.open(config("ALLOW_LIST"), employee, false, host));
        assertNull(toolbox.open(config("PROJECT_CAPABILITIES"), employee, true, host));
        assertNull(toolbox.open(config("PROJECT_CAPABILITIES"),
                WorkflowExecutionIdentity.fromAgent("default", 1L, "yudao-erp", "console-admin"), false, host));
        assertNull(toolbox.open(config("PROJECT_CAPABILITIES"),
                WorkflowExecutionIdentity.fromAutomation("default", 1L, "yudao-erp", "job-1"), false, host));
        assertNull(toolbox.open(config("PROJECT_CAPABILITIES"), null, false, host));
    }

    @Test
    void evaluationUsesTheDesignatedAccountAndNeverCallsAWrite() {
        assertNull(toolbox.openEvaluation(config("ALLOW_LIST"), "yudao-erp", null, "eval", host));
        assertNull(toolbox.openEvaluation(config("PROJECT_CAPABILITIES"), "yudao-erp", null, " ", host));
        when(client.search(any())).thenReturn(new SearchResult(true, null, 2, List.of(
                Map.of("name", "erpSaleOrderPage", "riskLevel", "READ"),
                Map.of("name", "erpCustomerCreate", "riskLevel", "WRITE"))));
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of("total", 2), null, null, null, null));
        var session = toolbox.openEvaluation(config("PROJECT_CAPABILITIES"), "yudao-erp", "1", "eval-01", host);
        assertTrue(session.evaluationReadOnly());
        assertEquals("", session.prompt(java.util.Set.of()));
        String discovery = session.prompt(java.util.Set.of(SupervisorProjectCapabilityToolbox.SEARCH_TOOL));
        assertTrue(discovery.contains("discovery only"));
        assertFalse(discovery.contains(SupervisorProjectCapabilityToolbox.CALL_TOOL));
        assertTrue(session.prompt(java.util.Set.of(SupervisorProjectCapabilityToolbox.SEARCH_TOOL,
                SupervisorProjectCapabilityToolbox.CALL_TOOL)).contains("only for READ"));

        session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "订单"));
        ToolResultBlock write = session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "erpCustomerCreate", "arguments", Map.of("name", "x")));
        ToolResultBlock read = session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "erpSaleOrderPage"));

        assertTrue(text(write).contains("read-only"));
        assertFalse(text(read).contains("read-only"));
        ArgumentCaptor<SearchRequest> search = ArgumentCaptor.forClass(SearchRequest.class);
        verify(client).search(search.capture());
        assertEquals("eval-01", search.getValue().externalUserId());
        assertEquals(Boolean.TRUE, search.getValue().readOnly());
        ArgumentCaptor<CallRequest> call = ArgumentCaptor.forClass(CallRequest.class);
        verify(client, times(1)).call(call.capture());
        assertEquals("erpSaleOrderPage", call.getValue().toolName());
        assertEquals(Boolean.TRUE, call.getValue().readOnly());
        assertEquals(List.of("erpSaleOrderPage"), session.calledNames());
    }

    @Test
    void searchAndCallUseTheVerifiedEmployeeNeverModelSuppliedIdentity() {
        when(client.search(any())).thenReturn(new SearchResult(true, null, 4, List.of(
                Map.of("name", "erpSaleOrderPage", "description", "分页查询销售订单", "riskLevel", "READ"))));
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of("total", 2), null, null, "9", "mcp_t"));
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, false, host);

        ToolResultBlock found = session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL,
                Map.of("query", "销售订单", "externalUserId", "2", "projectCode", "other"));
        ToolResultBlock called = session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "erpSaleOrderPage", "arguments", Map.of("pageNo", 1)));

        assertTrue(text(found).contains("erpSaleOrderPage"));
        assertTrue(text(called).contains("\"total\":2"));
        ArgumentCaptor<SearchRequest> search = ArgumentCaptor.forClass(SearchRequest.class);
        verify(client).search(search.capture());
        assertEquals("1", search.getValue().externalUserId());
        assertEquals("yudao-erp", search.getValue().projectCode());
        ArgumentCaptor<CallRequest> call = ArgumentCaptor.forClass(CallRequest.class);
        verify(client).call(call.capture());
        assertEquals("1", call.getValue().externalUserId());
        assertEquals(Map.of("pageNo", 1), call.getValue().arguments());
        assertEquals(1, session.searchCount());
        assertEquals(1, session.callCount());
        assertEquals(List.of("erpSaleOrderPage"), session.calledNames());
        // The trace keeps the capability and argument names, never argument values.
        assertEquals(List.of("find_business_capabilities", "erpSaleOrderPage"), host.tracedTools);
        assertFalse(host.tracedInputs.toString().contains("pageNo=1"));
    }

    @Test
    void aWriteWaitingForApprovalIsReportedAsPendingNotDone() {
        when(client.call(any())).thenReturn(new CallResult(true, true,
                Map.of("approvalId", 5, "approvalStatus", "PENDING"), null, null, null, null));
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, false, host);

        ToolResultBlock result = session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "erpCustomerCreate", "arguments", Map.of("name", "某公司")));

        assertTrue(text(result).contains("\"approvalPending\":true"));
        assertEquals(1, session.approvalPendingCount());
    }

    @Test
    void aFailedWriteIsNeverRetriedButAFailedReadMayBe() {
        when(client.search(any())).thenReturn(new SearchResult(true, null, 2, List.of(
                Map.of("name", "erpStockPage", "riskLevel", "READ"),
                Map.of("name", "erpCustomerCreate", "riskLevel", "WRITE"))));
        when(client.call(any())).thenThrow(new IllegalStateException("timeout"));
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, false, host);
        session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "库存 客户"));

        session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL, Map.of("name", "erpCustomerCreate"));
        ToolResultBlock secondWrite = session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "erpCustomerCreate"));
        session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL, Map.of("name", "erpStockPage"));
        session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL, Map.of("name", "erpStockPage"));

        assertTrue(text(secondWrite).contains("do not retry"));
        // One write attempt and two read attempts reached Control; the repeated write did not.
        verify(client, times(3)).call(any());
    }

    @Test
    void nothingRunsWhileAnotherActionWaitsForTheUser() {
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, false, host);
        host.blocked = "An execution tool is waiting for user confirmation; do not call another tool";

        ToolResultBlock result = session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "erpStockPage"));

        assertTrue(text(result).contains("waiting for user confirmation"));
        verify(client, times(0)).call(any());
    }

    @Test
    void callsAndSearchesAreBounded() {
        when(client.search(any())).thenReturn(new SearchResult(true, null, 0, List.of()));
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of(), null, null, null, null));
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, false, host);

        for (int index = 0; index < SupervisorProjectCapabilityToolbox.MAX_SEARCHES + 2; index++) {
            session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "q" + index));
        }
        for (int index = 0; index < SupervisorProjectCapabilityToolbox.MAX_CALLS + 2; index++) {
            session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL, Map.of("name", "erpStockPage"));
        }

        verify(client, times(SupervisorProjectCapabilityToolbox.MAX_SEARCHES)).search(any());
        verify(client, times(SupervisorProjectCapabilityToolbox.MAX_CALLS)).call(any());
    }

    @Test
    void pagesAreOptInUsePerTurnRefsAndRejectAChangedDraftValue() throws Exception {
        var pages = mock(RuntimeAssistantPageClient.class);
        toolbox.setPageClient(pages);
        var old = toolbox.open(config("PROJECT_CAPABILITIES"), employee, false, host);
        old.bindPages("s", "agent", List.of(), "打开客户", "t");
        assertEquals(2, old.tools().size());
        var cfg = RuntimeAgentConfigSnapshot.builder().toolCatalogMode("PROJECT_CAPABILITIES").configJson("""
                {"businessDiscovery":{"interfaces":false,"pages":true,"actions":true,"limit":3,"embeddingModelInstanceId":"emb"}}
                """).build();
        assertNull(toolbox.openEvaluation(cfg, "p", "tenant", "eval", host));
        var session = toolbox.open(cfg, employee, false, host);
        session.bindPages("s", "agent", List.of(), "填写客户 姓名：张三", "t");
        assertEquals(4, session.tools().size());
        var pin = new Pin("customer", "fill", 1L, 2, "hash");
        when(pages.search(any())).thenReturn(List.of(new Candidate(pin, "客户", "填写", "客户",
                "PAGE_LOCAL_DRAFT", Map.of("name", "姓名"), null)));
        var found = text(session.invoke("find_page_actions", Map.of("query", "客户", "agentId", "spoof")));
        assertFalse(found.contains("hash"));
        var ref = new ObjectMapper().readTree(found).at("/matches/0/ref").asText();
        assertTrue(ref.startsWith("action-"));
        session.invoke("navigate_to_page", Map.of("ref", ref));
        session.invoke("execute_page_action", Map.of("ref", ref, "arguments", Map.of("name", "李四")));
        verify(pages, times(0)).call(any());
        when(pages.call(any())).thenReturn(new Result(true, "PAGE_BRIDGE_COMPLETED", Map.of()));
        var args = Map.<String,Object>of("ref", ref, "arguments", Map.of("name", "张三"), "route", "spoof");
        session.invoke("execute_page_action", args);
        session.invoke("execute_page_action", args);
        assertTrue(session.pageExecuted());
        var capture = ArgumentCaptor.forClass(Call.class);
        verify(pages).call(capture.capture());
        assertEquals(pin, capture.getValue().pin());
        assertEquals("agent", capture.getValue().caller().agentId());
        assertEquals(Map.of("name", "张三"), capture.getValue().arguments());
        var search = ArgumentCaptor.forClass(Search.class);
        verify(pages).search(search.capture());
        assertEquals(3, search.getValue().limit());
        assertEquals("emb", search.getValue().embeddingModelInstanceId());
    }

    @Test void explicitNavigationDoesNotAcceptQuestionsOrNegation() {
        assertTrue(TrustedPageDraftIntent.explicitPageRequest("打开库存页面", "库存", "物料", true));
        for (String message : List.of("不要打开库存", "如何打开库存", "查询库存", "打开其他页面"))
            assertFalse(TrustedPageDraftIntent.explicitPageRequest(message, "库存", "物料", true));
    }

    private RuntimeAgentConfigSnapshot scoped(int threshold) {
        return RuntimeAgentConfigSnapshot.builder().toolCatalogMode("PROJECT_CAPABILITIES").configJson("""
                {"businessDiscovery":{"scope":{"projectCode":"yudao-erp","mode":"CUSTOM",
                "include":["CAPABILITY:yudao-erp:orders"]},"strategy":"AUTO","threshold":%d}}
                """.formatted(threshold)).build();
    }

    @Test void smallAuthorizedCatalogCanCallWithoutSearchAndRejectsInventedNames() {
        var session = toolbox.open(scoped(1), employee, false, host);
        when(client.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(Map.of(
                "name", "orders", "description", "查询订单", "riskLevel", "READ", "revision", "100",
                "inputSchema", Map.of("type", "object")))));
        session.prepare(name -> true);
        assertEquals("FULL", session.loadingDecision());
        assertEquals(1, session.tools().size());
        assertTrue(session.tools().get(0).getDescription().contains("查询订单"));
        assertFalse(session.prompt(java.util.Set.of("call_business_capability")).contains("find_business_capabilities"));
        session.invoke("call_business_capability", Map.of("name", "notAllowed"));
        verify(client, times(0)).call(any());
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of(), null, null, null, null));
        session.invoke("call_business_capability", Map.of("name", "orders"));
        var request = ArgumentCaptor.forClass(CallRequest.class);
        verify(client).call(request.capture());
        assertEquals("100", request.getValue().revision());
        assertEquals("CUSTOM", request.getValue().scope().mode());
        assertEquals(0, session.searchCount());
    }

    @Test void fallsBackWithoutPartialDescriptionsOrBypassingMiddleware() {
        var session = toolbox.open(scoped(1), employee, false, host);
        session.prepare(name -> !name.startsWith("find_"));
        verify(client, times(0)).search(any());
        when(client.search(any())).thenReturn(new SearchResult(true, null, 2, List.of()),
                new SearchResult(true, null, 1, List.of(Map.of("name", "huge", "description", "大".repeat(7000)))));
        session.prepare(name -> true);
        assertEquals("THRESHOLD", session.loadingDecision());
        assertEquals(2, session.tools().size());
        session.prepare(name -> true);
        assertEquals("BUDGET", session.loadingDecision());
        assertEquals(0, session.loadedCount());
        assertEquals(0, session.searchCount());
    }

    @Test void countIncludesInterfaceAndPageCandidatesTogetherAndFallbackDoesNotTrustGuessedNames() {
        var pages = mock(RuntimeAssistantPageClient.class);
        toolbox.setPageClient(pages);
        var cfg = RuntimeAgentConfigSnapshot.builder().toolCatalogMode("PROJECT_CAPABILITIES").configJson("""
                {"businessDiscovery":{"interfaces":true,"pages":true,"strategy":"AUTO","threshold":1}}
                """).build();
        var session = toolbox.open(cfg, employee, false, host);
        session.bindPages("s", "agent", List.of(), "打开库存页面", "t");
        when(client.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(Map.of(
                "name", "stock", "riskLevel", "READ", "revision", "100"))));
        when(pages.search(any())).thenReturn(List.of(new Candidate(new Pin("stock", "read", 1L, 2, "hash"),
                "库存", "查询", "库存", "PAGE_READ", Map.of(), null)));
        session.prepare(name -> true);
        assertEquals("THRESHOLD", session.loadingDecision());
        assertEquals(0, session.loadedCount());
        session.invoke("call_business_capability", Map.of("name", "stock"));
        verify(client, times(0)).call(any());
        session.invoke("find_business_capabilities", Map.of("query", "库存"));
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of(), null, null, null, null));
        session.invoke("call_business_capability", Map.of("name", "stock"));
        verify(client).call(any());
    }

    @Test void fullPageCatalogUsesOnlyThisTurnsReviewedReferences() throws Exception {
        var pages = mock(RuntimeAssistantPageClient.class);
        toolbox.setPageClient(pages);
        var cfg = RuntimeAgentConfigSnapshot.builder().toolCatalogMode("PROJECT_CAPABILITIES").configJson("""
                {"businessDiscovery":{"interfaces":false,"pages":true,"strategy":"FULL"}}
                """).build();
        var session = toolbox.open(cfg, employee, false, host);
        session.bindPages("s", "agent", List.of(), "打开库存页面", "t");
        var pin = new Pin("stock", "read", 1L, 2, "hash");
        when(pages.search(any())).thenReturn(List.of(new Candidate(pin, "库存", "查询", "库存", "PAGE_READ", Map.of(), null)));
        session.prepare(name -> true);
        assertEquals("navigate_to_page", session.tools().get(0).getName());
        String description = session.tools().get(0).getDescription();
        assertFalse(description.contains("hash"));
        String ref = new ObjectMapper().readTree(description.substring(description.indexOf('['))).get(0).get("ref").asText();
        when(pages.call(any())).thenReturn(new Result(true, "PAGE_BRIDGE_COMPLETED", Map.of()));
        session.invoke("navigate_to_page", Map.of("ref", ref));
        session.invoke("navigate_to_page", Map.of("ref", ref));
        verify(pages).call(any());
    }

    private static RuntimeAgentConfigSnapshot config(String mode) {
        return RuntimeAgentConfigSnapshot.builder().id(1L).toolCatalogMode(mode).build();
    }

    private static String text(ToolResultBlock result) {
        StringBuilder text = new StringBuilder();
        for (var block : result.getOutput()) {
            if (block instanceof TextBlock textBlock) {
                text.append(textBlock.getText());
            }
        }
        return text.toString();
    }

    private static final class RecordingHost implements SupervisorProjectCapabilityToolbox.Host {
        private String blocked;
        private final List<String> tracedTools = new ArrayList<>();
        private final List<Map<String, Object>> tracedInputs = new ArrayList<>();

        @Override public String blockedReason() { return blocked; }
        @Override public void throwIfCancelled() { }
        @Override public void phase(String stepId, String name, String state, String title, String detail) { }
        @Override public void trace(String toolName, Map<String, Object> input, Map<String, Object> outcome,
                                    boolean success, String code, long elapsedMs) {
            tracedTools.add(toolName);
            tracedInputs.add(input);
        }
    }
}

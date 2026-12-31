package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient;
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
    @Test
    void omitsOnlyExactRepeatedContractsInTheSameTurnAndKeepsServerPins() throws Exception {
        var mapper = new ObjectMapper();
        var row = Map.<String,Object>of("name", "orders", "sourceRef", "private:orders",
                "revision", "23", "version", "opaque-pin", "riskLevel", "READ", "requiresApproval", false,
                "description", "订单", "inputSchema", Map.of("required", List.of("month")),
                "semanticCard", Map.of("coveredMetrics", List.of("总额")));
        var updated = new java.util.LinkedHashMap<>(row);
        updated.put("revision", "24");
        var first = new SearchResult(true, null, 1, List.of(row));
        var changed = new SearchResult(true, null, 1, List.of(updated));
        when(client.search(any())).thenReturn(first, first, first, changed, changed);
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        var query = Map.<String,Object>of("query", "订单");
        var one = mapper.readTree(text(session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, query))).at("/tools/0");
        assertTrue(one.has("inputSchema") && one.has("semanticCard"));
        assertFalse(one.has("revision") || one.has("version") || one.has("sourceRef"));
        var two = mapper.readTree(text(session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, query))).at("/tools/0");
        assertTrue(two.path("previouslyShown").asBoolean());
        assertFalse(two.has("inputSchema") || two.has("semanticCard"));
        assertEquals("READ", two.path("riskLevel").asText());
        assertEquals("23", session.readRevision("orders"));
        var restore = Map.<String,Object>of("query", "订单", "includeRepeatedSchemas", true);
        assertEquals(one, mapper.readTree(text(session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, restore))).at("/tools/0"));
        assertEquals(one, mapper.readTree(text(session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, query))).at("/tools/0"));
        assertEquals("24", session.readRevision("orders"));
        var next = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        assertEquals(one, mapper.readTree(text(next.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, query))).at("/tools/0"));
        verify(client, times(5)).search(any());
    }

    private final RuntimeAssistantCapabilityClient client = mock(RuntimeAssistantCapabilityClient.class);
    private final SupervisorProjectCapabilityToolbox toolbox =
            new SupervisorProjectCapabilityToolbox(client, new ObjectMapper());
    private final RecordingHost host = new RecordingHost();
    private final WorkflowExecutionIdentity employee =
            WorkflowExecutionIdentity.fromEmbedSession("default", 1L, "yudao-erp", "1");

    @Test
    void sendsOnlyTrustedDefaultsForPinnedReadAndReportsWhatWasActuallySent() {
        host.defaults = new RuntimeAssistantCapabilityClient.InputDefaults(1, "EMBED_SESSION", true, "ag", "s", "turn");
        when(client.search(any())).thenReturn(new SearchResult(true, null, 3, List.of(
                Map.of("name", "listItems", "riskLevel", "READ", "revision", "47"),
                Map.of("name", "createItem", "riskLevel", "WRITE", "revision", "32"),
                Map.of("name", "preview", "riskLevel", "READ"))));
        when(client.call(any())).thenReturn(new CallResult(false, false, Map.of(), "UNAVAILABLE",
                "service unavailable", null, null, "READ", "METHOD", "item", null, List.of("排序方式")));
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "items"));
        for (String name : List.of("listItems", "createItem", "preview")) {
            session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                    Map.of("name", name, "arguments", Map.of(), "inputDefaults", Map.of("agentId", "forged")));
        }
        var calls = ArgumentCaptor.forClass(CallRequest.class);
        // An unpinned target is rejected before dispatch, even when the model supplies a default claim.
        verify(client, times(2)).call(calls.capture());
        assertEquals(host.defaults, calls.getAllValues().get(0).inputDefaults());
        assertEquals(Boolean.TRUE, calls.getAllValues().get(0).readOnly());
        assertNull(calls.getAllValues().get(1).inputDefaults());
        assertEquals(List.of("排序方式/false"), host.receipts);
    }

    @Test
    void unavailableDefaultsRequireExplicitInputOnThePinnedRead() {
        host.defaults = new RuntimeAssistantCapabilityClient.InputDefaults(2, "EMBED_SESSION", false, "ag", "s", "turn");
        when(client.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(
                Map.of("name", "listItems", "riskLevel", "READ", "revision", "47"))));
        when(client.call(any())).thenReturn(new CallResult(false, false, Map.of(), "INPUT_DEFAULT_RECONFIRM",
                "请明确查询范围", null, null, "READ", "METHOD", "item", null, List.of("范围")));
        var session = toolbox.openReadOnly(config("PROJECT_CAPABILITIES"), employee, host);
        session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "items"));
        var result = session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL, Map.of(
                "name", "listItems", "arguments", Map.of(), "inputDefaults", Map.of("memoryRead", true)));
        var retry = session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "listItems", "arguments", Map.of("category", "other")));
        assertTrue(text(retry).contains("INPUT_DEFAULT_RECONFIRM"));
        var call = ArgumentCaptor.forClass(CallRequest.class);
        verify(client).call(call.capture());
        assertEquals(host.defaults, call.getValue().inputDefaults());
        assertEquals(Boolean.TRUE, call.getValue().readOnly());
        assertEquals("47", call.getValue().revision());
        assertTrue(text(result).contains("INPUT_DEFAULT_RECONFIRM"));
        assertTrue(host.receipts.isEmpty());
    }

    @Test
    void uiResumeRetainsOnlyTheAuthorizedReadRevisionAndUsesCurrentIdentity() {
        host.defaults = new RuntimeAssistantCapabilityClient.InputDefaults(1, "EMBED_SESSION", true, "ag", "s", "turn");
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant", 8L, "spaces", "staff-8");
        when(client.search(any())).thenReturn(new SearchResult(true, null, 3, List.of(
                Map.of("name", "listAvailability", "riskLevel", "READ", "revision", "23"),
                Map.of("name", "reserve", "riskLevel", "WRITE", "revision", "13"),
                Map.of("name", "lookup", "riskLevel", "READ"))));
        var initial = toolbox.open(config("PROJECT_CAPABILITIES", "spaces"), actor, host);
        initial.pinnedRead("listAvailability", "23", Map.of(), false);
        verify(client, times(0)).call(any());
        initial.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "会议室"));
        initial.pinnedRead("listAvailability", "24", Map.of(), false);
        initial.pinnedRead("reserve", "13", Map.of(), false);
        verify(client, times(0)).call(any());
        assertEquals("23", initial.readRevision("listAvailability"));
        assertNull(initial.readRevision("reserve"));
        assertNull(initial.readRevision("lookup"));
        assertNull(initial.readRevision("unlisted"));

        var resumed = toolbox.open(config("PROJECT_CAPABILITIES", "spaces"), actor, host);
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of("count", 3), null, null, null, null,
                        "READ", "CAPABILITY", "listAvailability", null, List.of()));
        resumed.pinnedRead("listAvailability", "23", Map.of("seats", 4), true);
        var request = ArgumentCaptor.forClass(CallRequest.class);
        verify(client).call(request.capture());
        assertEquals(Boolean.TRUE, request.getValue().readOnly());
        assertNull(request.getValue().inputDefaults());
        assertEquals("23", request.getValue().revision());
        assertEquals("staff-8", request.getValue().externalUserId());
        assertEquals("spaces", request.getValue().projectCode());
        assertEquals(Map.of("seats", 4), request.getValue().arguments());
    }

    @Test
    void opensOnlyForAVerifiedBusinessEmployeeOnAConfigurationThatAllowsIt() {
        assertNotNull(toolbox.open(config("PROJECT_CAPABILITIES"), employee, host));
        assertNull(toolbox.open(config("ALLOW_LIST"), employee, host));
        assertNull(toolbox.open(config("PROJECT_CAPABILITIES"),
                WorkflowExecutionIdentity.fromAgent("default", 1L, "yudao-erp", "console-admin"), host));
        assertNull(toolbox.open(config("PROJECT_CAPABILITIES"),
                WorkflowExecutionIdentity.fromAutomation("default", 1L, "yudao-erp", "job-1"), host));
        assertNull(toolbox.open(config("PROJECT_CAPABILITIES"), null, host));
    }

    @Test
    void readOnlyPlannerUsesTheVerifiedEmployeeAndNeverCallsAWrite() {
        when(client.search(any())).thenReturn(new SearchResult(true, null, 2, List.of(
                Map.of("name", "erpSaleOrderPage", "riskLevel", "READ", "revision", "14"),
                Map.of("name", "erpCustomerCreate", "riskLevel", "WRITE", "revision", "14"))));
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of("total", 2), null, null, null, null,
                        "READ", "CAPABILITY", "erpSaleOrderPage", null, List.of()));
        var session = toolbox.openReadOnly(config("PROJECT_CAPABILITIES"), employee, host);
        assertTrue(session.readOnlySession());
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
        assertEquals(employee.userId(), search.getValue().externalUserId());
        assertEquals(Boolean.TRUE, search.getValue().readOnly());
        ArgumentCaptor<CallRequest> call = ArgumentCaptor.forClass(CallRequest.class);
        verify(client, times(1)).call(call.capture());
        assertEquals("erpSaleOrderPage", call.getValue().toolName());
        assertEquals(Boolean.TRUE, call.getValue().readOnly());
        assertEquals(List.of("erpSaleOrderPage"), session.calledNames());
    }

    @Test
    void unscopedDraftSearchCannotCallGuessedNames() {
        var draft = config("PROJECT_CAPABILITIES").toBuilder().status("DRAFT")
                .configJson("""
                        {"businessDiscovery":{"interfaces":true,"strategy":"SEARCH"}}
                        """).build();
        var session = toolbox.open(draft, employee, host);
        when(client.search(any())).thenReturn(new SearchResult(true, null, 4, List.of(
                Map.of("name", "visible", "riskLevel", "READ", "revision", "14"))));
        assertTrue(text(session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "visible"))).contains("authorized catalog"));
        session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "订单"));
        assertTrue(text(session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "hidden"))).contains("authorized catalog"));
        verify(client, org.mockito.Mockito.never()).call(any());
        assertEquals(0, session.callCount());
    }

    @Test
    void searchAndCallUseTheVerifiedEmployeeNeverModelSuppliedIdentity() {
        when(client.search(any())).thenReturn(new SearchResult(true, null, 4, List.of(
                Map.of("name", "erpSaleOrderPage", "description", "分页查询销售订单", "riskLevel", "READ", "revision", "14"))));
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of("total", 2), null, null, "9", "mcp_t",
                        "READ", "CAPABILITY", "erpSaleOrderPage", null, List.of()));
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);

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

    @Test void draftCannotExecuteWritesAndPublishedSearchAndCallOnlyForwardTheFrozenSnapshot() {
        String key = "CAPABILITY:yudao-erp:list";
        String seal = "a".repeat(64);
        var config = config("PROJECT_CAPABILITIES").toBuilder().status("DRAFT").configJson("""
                {"businessDiscovery":{"scope":{"projectCode":"yudao-erp","mode":"ALL",
                  "pins":{"CAPABILITY:yudao-erp:list":["%s"]}}}}
                """.formatted(seal)).build();
        when(client.search(any())).thenReturn(new SearchResult(true, null, 2, List.of(
                Map.of("name", "list", "riskLevel", "READ", "revision", "10"),
                Map.of("name", "cancel", "riskLevel", "WRITE", "revision", "10"))));
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of(), null, null, null, null,
                        "READ", "CAPABILITY", "list", null, List.of()));
        var draft = toolbox.open(config, employee, host);
        draft.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "订单"));
        assertTrue(text(draft.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL, Map.of("name", "cancel"))).contains("read-only"));
        var active = toolbox.open(config.toBuilder().status("ACTIVE").build(), employee, host);
        active.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "订单"));
        active.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL, Map.of("name", "list"));
        var search = ArgumentCaptor.forClass(SearchRequest.class);
        verify(client, times(2)).search(search.capture());
        assertTrue(search.getAllValues().get(0).readOnly());
        var call = ArgumentCaptor.forClass(CallRequest.class);
        verify(client).call(call.capture());
        assertEquals("10", call.getValue().revision());
        assertEquals(search.getValue().scope(), call.getValue().scope());
        assertEquals("CUSTOM", call.getValue().scope().mode());
        assertEquals(List.of(seal), call.getValue().scope().pins().get(key));
        assertTrue(call.getValue().scope().include().isEmpty());
    }

    @Test
    void aWriteWaitingForApprovalIsReportedAsPendingNotDone() {
        when(client.call(any())).thenReturn(new CallResult(true, true,
                Map.of("approvalId", 5, "approvalStatus", "PENDING"), null, null, null, null,
                        "WRITE", "CAPABILITY", "erpCustomerCreate", null, List.of()));
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);

        when(client.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(
                Map.of("name", "erpCustomerCreate", "riskLevel", "WRITE", "revision", "14"))));
        session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "客户"));
        ToolResultBlock result = session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "erpCustomerCreate", "arguments", Map.of("name", "某公司")));

        assertTrue(text(result).contains("\"approvalPending\":true"));
        assertEquals(1, session.approvalPendingCount());
    }

    @Test
    void aFailedWriteIsNeverRetriedButAFailedReadMayBe() {
        when(client.search(any())).thenReturn(new SearchResult(true, null, 2, List.of(
                Map.of("name", "erpStockPage", "riskLevel", "READ", "revision", "14"),
                Map.of("name", "erpCustomerCreate", "riskLevel", "WRITE", "revision", "14"))));
        when(client.call(any())).thenThrow(new IllegalStateException("timeout"));
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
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
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        host.blocked = "An execution tool is waiting for user confirmation; do not call another tool";

        ToolResultBlock result = session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                Map.of("name", "erpStockPage"));

        assertTrue(text(result).contains("waiting for user confirmation"));
        verify(client, times(0)).call(any());
    }

    @Test
    void callsAndSearchesAreBounded() {
        when(client.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(
                Map.of("name", "erpStockPage", "riskLevel", "READ", "revision", "14"))));
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of(), null, null, null, null,
                        "READ", "CAPABILITY", "erpStockPage", null, List.of()));
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);

        for (int index = 0; index < SupervisorProjectCapabilityToolbox.MAX_SEARCHES + 2; index++) {
            session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "q" + index));
        }
        for (int index = 0; index < SupervisorProjectCapabilityToolbox.MAX_CALLS + 2; index++) {
            session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,
                    Map.of("name", "erpStockPage", "arguments", Map.of("page", index + 1)));
        }

        verify(client, times(SupervisorProjectCapabilityToolbox.MAX_SEARCHES)).search(any());
        verify(client, times(SupervisorProjectCapabilityToolbox.MAX_CALLS)).call(any());
    }

    @Test void repeatedDiscoveryStopsWithoutHidingIndependentTopicsOrRestoredSchemas() {
        var session = stockSession();
        String tool = SupervisorProjectCapabilityToolbox.SEARCH_TOOL;
        assertTrue(text(session.invoke(tool, Map.of("query", "库存量"))).contains("_retryNotice"));
        assertTrue(text(session.invoke(tool, Map.of("query", "在库数量"))).contains("_retryNotice"));
        assertTrue(text(session.invoke(tool, Map.of("query", "库存"))).contains("DISCOVERY_NO_PROGRESS"));
        assertEquals(3, session.searchCount());
        assertTrue(text(session.invoke(tool, Map.of("query", "库存", "includeRepeatedSchemas", true))).contains("stock"));
        when(client.search(any())).thenReturn(new SearchResult(true, null, 1,
                List.of(operation("orders", "READ", Map.of(), Map.of()))));
        assertTrue(text(session.invoke(tool, Map.of("queries", List.of("库存", "采购")))).contains("orders"));
        assertTrue(text(session.invoke(tool, Map.of("query", "库存"))).contains("orders"));
        verify(client, times(6)).search(any());
    }

    @Test void duplicateReadsStopWithoutDiscardingZeroOrBlockingAnotherPage() throws Exception {
        var session = stockSession();
        when(client.call(any())).thenReturn(read("stock", Map.of("count", 0)));
        var first = Map.of("arguments", Map.of("page", 1, "status", "OPEN"));
        assertEquals(0, call(session, "stock", first).at("/output/count").intValue());
        assertTrue(call(session, "stock", first).has("_retryNotice"));
        var stopped = call(session, "stock", first);
        assertEquals("READ_NO_PROGRESS", stopped.path("code").asText());
        assertTrue(stopped.has("dispatched") && !stopped.path("dispatched").asBoolean());
        assertTrue(call(session, "stock", Map.of("arguments", Map.of("page", 2, "status", "OPEN"))).has("output"));
        assertTrue(call(session, "stock", Map.of("arguments", Map.of("page", 1, "status", "CLOSED"))).has("output"));
        assertEquals(4, session.callCount());
        verify(client, times(4)).call(any());
    }

    @Test
    void pagesAreOptInUsePerTurnRefsAndRejectAChangedDraftValue() throws Exception {
        var pages = mock(RuntimeAssistantPageClient.class);
        toolbox.setPageClient(pages);
        var old = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        old.bindPages("s", "agent", List.of(), "打开客户", "t");
        assertEquals(3, old.tools().size());
        var cfg = RuntimeAgentConfigSnapshot.builder().status("DRAFT").toolCatalogMode("PROJECT_CAPABILITIES").configJson("""
                {"businessDiscovery":{"interfaces":false,"pages":true,"actions":true,"limit":3,"embeddingModelInstanceId":"emb"}}
                """).build();
        assertNull(toolbox.openReadOnly(cfg, employee, host));
        var session = toolbox.open(cfg, employee, host);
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
        return RuntimeAgentConfigSnapshot.builder().status("DRAFT").toolCatalogMode("PROJECT_CAPABILITIES").configJson("""
                {"businessDiscovery":{"scope":{"projectCode":"yudao-erp","mode":"CUSTOM",
                "include":["CAPABILITY:yudao-erp:orders"]},"strategy":"AUTO","threshold":%d}}
                """.formatted(threshold)).build();
    }

    private static RuntimeAgentConfigSnapshot published(String strategy, String... keys) {
        String pins = java.util.Arrays.stream(keys)
                .map(key -> "\"%s\":[\"%s\"]".formatted(key, "a".repeat(64)))
                .collect(java.util.stream.Collectors.joining(","));
        return config("PROJECT_CAPABILITIES").toBuilder().configJson("""
                {"businessDiscovery":{"interfaces":true,"pages":true,"actions":true,"strategy":"%s",
                  "scope":{"projectCode":"yudao-erp","mode":"ALL","pins":{%s}}}}
                """.formatted(strategy, pins)).build();
    }

    @Test void emptyPublicationHasNoDiscoveryToolsButTheDraftRetainsItsSwitches() {
        var pages = mock(RuntimeAssistantPageClient.class);
        toolbox.setPageClient(pages);
        var empty = published("AUTO");
        assertNull(toolbox.open(empty, employee, host));
        assertNull(toolbox.openReadOnly(empty, employee, host));
        org.mockito.Mockito.verifyNoInteractions(client, pages);

        var draft = toolbox.open(empty.toBuilder().status("DRAFT").build(), employee, host);
        draft.bindPages("s", "agent", List.of(), "查询订单", "t");
        assertEquals(7, draft.tools().size());
    }

    @Test void interfaceOnlyPublicationDoesNotLoseAutoLoadingWhenThePageDirectoryIsClosed() {
        var pages = mock(RuntimeAssistantPageClient.class);
        toolbox.setPageClient(pages);
        when(pages.search(any())).thenThrow(new IllegalStateException("Page directory unavailable"));
        when(client.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(Map.of(
                "name", "orders", "riskLevel", "READ", "revision", "100"))));
        var session = toolbox.open(published("AUTO", "CAPABILITY:orders"), employee, host);
        session.bindPages("s", "agent", List.of(), "查询订单", "t");
        session.prepare(name -> true);
        assertEquals("FULL", session.loadingDecision());
        assertEquals(List.of("call_business_capability"), session.tools().stream().map(tool -> tool.getName()).toList());
        verify(client).search(any());
        org.mockito.Mockito.verifyNoInteractions(pages);
    }

    @Test void publishedSearchAndDispatchRequireAPinInTheMatchingCategory() {
        var pages = mock(RuntimeAssistantPageClient.class);
        toolbox.setPageClient(pages);
        var categories = Map.of(
                "HTTP_API:orders", List.of("find_business_capabilities", "call_business_capability", "analyze_business_metrics"),
                "PAGE:orders", List.of("find_business_pages", "navigate_to_page"),
                "ACTION:6:orders:read", List.of("find_page_actions", "execute_page_action"));
        for (var category : categories.entrySet()) {
            var config = published("SEARCH", category.getKey());
            var session = toolbox.open(config, employee, host);
            session.bindPages("s", "agent", List.of(), "查询订单", "t");
            session.prepare(name -> true);
            assertEquals(category.getValue(), session.tools().stream().map(tool -> tool.getName()).toList());
            for (var other : categories.values()) {
                if (category.getValue().equals(other)) continue;
                session.invoke(other.get(0), Map.of("query", "订单"));
            }
            assertEquals(0, session.searchCount());
        }
        org.mockito.Mockito.verifyNoInteractions(client, pages);
    }

    @Test void smallAuthorizedCatalogCanCallWithoutSearchAndRejectsInventedNames() {
        var session = toolbox.open(scoped(1), employee, host);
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
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of(), null, null, null, null,
                        "READ", "CAPABILITY", "orders", null, List.of()));
        session.invoke("call_business_capability", Map.of("name", "orders"));
        var request = ArgumentCaptor.forClass(CallRequest.class);
        verify(client).call(request.capture());
        assertEquals("100", request.getValue().revision());
        assertEquals("CUSTOM", request.getValue().scope().mode());
        assertEquals(0, session.searchCount());
    }

    @Test void fallsBackWithoutPartialDescriptionsOrBypassingMiddleware() {
        var session = toolbox.open(scoped(1), employee, host);
        session.prepare(name -> !name.startsWith("find_"));
        verify(client, times(0)).search(any());
        when(client.search(any())).thenReturn(new SearchResult(true, null, 2, List.of()),
                new SearchResult(true, null, 1, List.of(Map.of("name", "huge", "description", "大".repeat(7000)))));
        session.prepare(name -> true);
        assertEquals("THRESHOLD", session.loadingDecision());
        assertEquals(3, session.tools().size());
        session.prepare(name -> true);
        assertEquals("BUDGET", session.loadingDecision());
        assertEquals(0, session.loadedCount());
        assertEquals(0, session.searchCount());
    }

    @Test void countIncludesInterfaceAndPageCandidatesTogetherAndFallbackDoesNotTrustGuessedNames() {
        var pages = mock(RuntimeAssistantPageClient.class);
        toolbox.setPageClient(pages);
        var cfg = RuntimeAgentConfigSnapshot.builder().status("DRAFT").toolCatalogMode("PROJECT_CAPABILITIES").configJson("""
                {"businessDiscovery":{"interfaces":true,"pages":true,"strategy":"AUTO","threshold":1}}
                """).build();
        var session = toolbox.open(cfg, employee, host);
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
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of(), null, null, null, null,
                        "READ", "CAPABILITY", "stock", null, List.of()));
        session.invoke("call_business_capability", Map.of("name", "stock"));
        verify(client).call(any());
    }

    @Test void fullPageCatalogUsesOnlyThisTurnsReviewedReferences() throws Exception {
        var pages = mock(RuntimeAssistantPageClient.class);
        toolbox.setPageClient(pages);
        var cfg = RuntimeAgentConfigSnapshot.builder().status("DRAFT").toolCatalogMode("PROJECT_CAPABILITIES").configJson("""
                {"businessDiscovery":{"interfaces":false,"pages":true,"strategy":"FULL"}}
                """).build();
        var session = toolbox.open(cfg, employee, host);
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

    @Test void multiQueryShowsMapOnceAndSubsequentSearchesOnlySendNewGlossaryAndDecisions() throws Exception {
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        var mapper = new ObjectMapper();
        var schema = mapper.valueToTree(session.tools().get(0).getParameters());
        assertEquals(5, schema.at("/properties/queries/maxItems").asInt());
        assertEquals("string", schema.at("/properties/query/type").asText());
        assertEquals(2, schema.path("anyOf").size());
        var domains = List.of(Map.of("name", "采购", "status", "CONNECTED"), Map.of("name", "财务", "status", "UNCONNECTED"));
        var definition = Map.of("key", "a", "term", "库龄");
        var decision = Map.of("id", "d1", "resolutionNote", "含当日");
        var card = Map.of("coveredMetrics", List.of("周转率"), "pageLocations", List.of(Map.of("cardTitle", "库龄统计")));
        var tools = List.of(Map.<String, Object>of("name", "orders", "semanticCard", card, "revision", "5"));
        var first = new SearchResult(true, null, 3, tools, Map.of("domains", domains, "glossary", List.of(definition),
                "disputes", List.of(decision)));
        var more = new SearchResult(true, null, 3, tools, Map.of("domains", domains,
                "glossary", List.of(definition, Map.of("key", "b", "term", "周转率")),
                "disputes", List.of(decision, Map.of("id", "d2", "resolutionNote", "仅在库"))));
        when(client.search(any())).thenReturn(first, more, more);
        var topics = List.of("采购", "库存", "结算", "合同", "物流");
        var found = mapper.readTree(text(session.invoke("find_business_capabilities", Map.of("queries", topics, "limit", 12))));
        assertEquals(2, found.at("/projectSemantics/domains").size());
        assertEquals("库龄统计", found.at("/tools/0/semanticCard/pageLocations/0/cardTitle").asText());
        var sent = ArgumentCaptor.forClass(SearchRequest.class);
        verify(client).search(sent.capture());
        assertEquals(topics, sent.getValue().queries());
        assertNull(sent.getValue().query());
        assertEquals(12, sent.getValue().limit());
        assertEquals(1, session.searchCount());
        var delta = mapper.readTree(text(session.invoke("find_business_capabilities", Map.of("query", "周转"))));
        assertTrue(delta.at("/projectSemantics/domains").isMissingNode());
        assertEquals(1, delta.at("/projectSemantics/glossary").size());
        assertEquals("b", delta.at("/projectSemantics/glossary/0/key").asText());
        assertEquals("d2", delta.at("/projectSemantics/disputes/0/id").asText());
        var next = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        assertTrue(text(next.invoke("find_business_capabilities", Map.of("query", "采购"))).contains("UNCONNECTED"));
        var prompt = SupervisorProjectCapabilityToolbox.systemPrompt();
        for (var hint : List.of("queries", "semanticCard", "projectSemantics", "caveats", "数据位置", "percentage-point"))
            assertTrue(prompt.contains(hint));
    }

    @Test void malformedTopicListsNeverSpendTheBudgetOrReachControl() {
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        for (Object topics : List.of(List.of(), List.of("a", "b", "c", "d", "e", "f"),
                List.of("x", " "), List.of(123), List.of("x".repeat(201)), "text")) {
            session.invoke("find_business_capabilities", Map.of("queries", topics));
        }
        session.invoke("find_business_capabilities", Map.of());
        assertEquals(0, session.searchCount());
        verify(client, times(0)).search(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void confirmedFiltersReachOnlyTheModelEnvelopeEvenWhenBusinessResultsAreTruncated(boolean large) throws Exception {
        var mapper = new ObjectMapper();
        host.defaults = new RuntimeAssistantCapabilityClient.InputDefaults(1, "EMBED_SESSION", true, "ag", "s", "turn");
        var output = Map.<String, Object>of("count", 4, "_defaultFiltersApplied", false,
                "rows", large ? "字".repeat(80_000) : "ok");
        var applied = new CallResult(true, false, output, null, null, null, null,
                "READ", null, null, null, List.of("PRIVATE_LABEL"));
        when(client.call(any())).thenReturn(applied);
        var session = stockSession();
        var body = text(session.invoke("call_business_capability", Map.of("name", "stock")));
        var observation = mapper.readTree(body);
        assertTrue(observation.path("_defaultFiltersApplied").asBoolean());
        assertTrue(observation.path("_queryScopeNotice").asText().contains("已使用默认筛选条件"));
        assertTrue(body.indexOf("_queryScopeNotice") < body.indexOf("\"output\""));
        assertTrue(body.length() <= 64_000);
        assertFalse(body.contains("PRIVATE_LABEL"));
        assertEquals(large, observation.path("truncated").asBoolean());
        if (!large) assertEquals(mapper.valueToTree(output), observation.get("output"));
        assertEquals(List.of("PRIVATE_LABEL/true"), host.receipts);
        assertTrue(SupervisorProjectCapabilityToolbox.systemPrompt().contains("top-level _defaultFiltersApplied=true"));
    }

    @Test void filtersAreNeverInferredFromArgumentsBusinessOutputOrUnsuccessfulCalls() throws Exception {
        var mapper = new ObjectMapper();
        host.defaults = new RuntimeAssistantCapabilityClient.InputDefaults(1, "EMBED_SESSION", true, "ag", "s", "turn");
        var session = stockSession();
        when(client.call(any())).thenReturn(
                new CallResult(true, false, Map.of("_defaultFiltersApplied", true), null, null, null, null,
                        "READ", "CAPABILITY", "stock", null, List.of()),
                new CallResult(false, false, Map.of(), "FAILED", null, null, null, "READ", null, null, null, List.of("label")),
                new CallResult(true, true, Map.of(), null, null, null, null, "READ", null, null, null, List.of("label")));
        for (int i = 0; i < 3; i++) {
            var observed = mapper.readTree(text(session.invoke("call_business_capability",
                    Map.of("name", "stock", "_defaultFiltersApplied", true))).replaceFirst("^Error: ", ""));
            assertFalse(observed.has("_defaultFiltersApplied") || observed.has("_queryScopeNotice"));
            if (i == 0) assertTrue(observed.at("/output/_defaultFiltersApplied").asBoolean());
        }
        assertEquals(List.of("label/false"), host.receipts);
    }

    @Test void readOnlyPlannerReceivesNoFilterMetadataOrLabels() {
        host.defaults = new RuntimeAssistantCapabilityClient.InputDefaults(1, "EMBED_SESSION", true, "ag", "s", "turn");
        when(client.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(
                Map.of("name", "stock", "riskLevel", "READ", "revision", "14"))));
        when(client.call(any())).thenReturn(new CallResult(true, false, Map.of("count", 4),
                null, null, null, null, "READ", null, null, null, List.of("PRIVATE_LABEL")));
        var session = toolbox.openReadOnly(config("PROJECT_CAPABILITIES"), employee, host);
        session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "库存"));
        var body = text(session.pinnedRead("stock", "14", Map.of(), false));
        assertFalse(body.contains("_defaultFiltersApplied") || body.contains("_queryScopeNotice") || body.contains("PRIVATE_LABEL"));
        assertEquals(List.of("PRIVATE_LABEL/true"), host.receipts);
    }

    @Test void anEmptyFilteredReadPromptsScopeReviewWithoutAutomaticallyBroadeningOrRetrying() throws Exception {
        var mapper = new ObjectMapper();
        var rows = Map.of("items", List.of(), "total", 0);
        when(client.call(any())).thenReturn(mapper.convertValue(Map.of("success", true, "output", rows), CallResult.class));
        var session = stockSession();
        var reply = mapper.readTree(text(session.invoke("call_business_capability", Map.of("name", "stock",
                "arguments", Map.of("category", "food", "keyword", "milk")))));
        assertFalse(mapper.valueToTree(session.tools().stream().filter(t -> "call_business_capability".equals(t.getName()))
                .findFirst().orElseThrow().getParameters()).at("/properties/name").has("enum"));
        assertEquals(mapper.valueToTree(rows), reply.path("output"));
        assertTrue(reply.path("_emptyReadNotice").asText().contains("保留用户限定"));
        assertTrue(session.reviewFirstEmptySearch());
        assertFalse(session.reviewFirstEmptySearch());
        assertEquals(1, session.callCount());
        var other = mapper.readTree(text(session.invoke("call_business_capability", Map.of("name", "stock"))));
        assertFalse(other.has("_emptyReadNotice"));
    }

    @Test void singleHttpDataEnvelopeHasTheSameReadHintsAsADirectPage() {
        Map<String, Object> schema = Map.of("properties", Map.of("record_type", Map.of()));
        var args = Map.<String, Object>of("keyword", "travel");
        var reply = new java.util.LinkedHashMap<String,Object>();
        var empty = Map.of("total", 0, "items", List.of());
        BusinessReadScope.describeReadScope(reply, Map.of("data", empty), schema, args);
        assertTrue(reply.containsKey("_emptyReadNotice"));
        reply.clear();
        var page = Map.of("total", 2, "items", List.of(Map.of("record_no", "O-1", "record_type", "ORDER"),
                Map.of("record_no", "R-2", "record_type", "RETURN")));
        BusinessReadScope.describeReadScope(reply, Map.of("data", page), schema, args);
        assertTrue(reply.containsKey("_pageTypeMembership"));
        assertEquals(Map.of("record_type", Map.of("ORDER", 1, "RETURN", 1)), reply.get("_pageTypeCounts"));
        reply.clear();
        BusinessReadScope.describeReadScope(reply, Map.of("data", empty, "items", List.of()), schema, args);
        BusinessReadScope.describeReadScope(reply, Map.of("data", Map.of("data", empty)), schema, args);
        assertTrue(reply.isEmpty());
    }

    @Test void mixedTypesAreCountedOnlyForDeclaredFiltersAndNeverOverIncompleteRows() {
        Map<String, Object> schema = Map.of("properties", Map.of("record_type", Map.of(), "owner", Map.of()));
        var first = Map.of("record_type", "ORDER", "owner", "USER_A", "kind", "A");
        var second = Map.of("record_type", "RETURN", "owner", "USER_B", "kind", "B");
        var reply = new java.util.LinkedHashMap<String,Object>();
        BusinessReadScope.describeReadScope(reply,
                Map.of("total", 200, "items", List.of(first, second, first)), schema, Map.of());
        assertEquals(Map.of("record_type", Map.of("ORDER", 2, "RETURN", 1)), reply.get("_pageTypeCounts"));
        for (Object records : List.of(List.of(first, first), List.of(first, second, Map.of()),
                List.of(first, second, Map.of("record_type", "free text")), java.util.Collections.nCopies(49, first))) {
            reply.clear();
            BusinessReadScope.describeReadScope(reply, Map.of("items", records), schema, Map.of());
            assertTrue(reply.isEmpty());
        }
    }

    @Test void showOnlyUnambiguousNumbersForEachTypeOnTheReturnedPage() {
        Map<String, Object> schema = Map.of("properties", Map.of("record_type", Map.of()));
        var first = Map.of("record_type", "ORDER", "record_no", "O-1", "title", "Same topic");
        var second = Map.of("record_type", "RETURN", "record_no", "R-1", "title", "Same topic");
        var third = Map.of("record_type", "ORDER", "record_no", "O-2");
        var reply = new java.util.LinkedHashMap<String,Object>();
        BusinessReadScope.describeReadScope(reply,
                Map.of("total", 200, "items", List.of(first, second, third)), schema, Map.of());
        assertEquals(Map.of("field", "record_no", "groups", Map.of("record_type",
                Map.of("ORDER", List.of("O-1", "O-2"), "RETURN", List.of("R-1")))), reply.get("_pageTypeMembership"));
        for (var extra : List.of(first, Map.of("record_type", "ORDER"),
                Map.of("record_type", "ORDER", "record_no", "O-3", "lineNo", "x"),
                Map.of("record_type", "ORDER", "record_no", "untrusted content"))) {
            reply.clear();
            BusinessReadScope.describeReadScope(reply, Map.of("items", List.of(extra, second, first)), schema, Map.of());
            assertFalse(reply.containsKey("_pageTypeMembership"));
            assertTrue(reply.containsKey("_pageTypeCounts"));
        }
    }

    @Test void normalBusinessOutputIsIntactAndCanHaveItsOwnSemanticContextKey() throws Exception {
        var mapper = new ObjectMapper();
        var original = new java.util.LinkedHashMap<String, Object>();
        original.put("data", List.of(Map.of("items", "字".repeat(32000))));
        original.put("empty", null);
        original.put("_semanticContext", "business value");
        original.put("tail", "末尾证据");
        var context = Map.of("fieldSemantics", List.of(Map.of("unit", "百分点")), "pageLocations", List.of("仓储"));
        var wire = mapper.writeValueAsString(Map.of("success", true, "output", original, "_semanticContext", context));
        when(client.call(any())).thenReturn(mapper.readValue(wire, CallResult.class));
        var session = stockSession();
        var response = mapper.readTree(text(session.invoke("call_business_capability", Map.of("name", "stock"))));
        assertEquals(mapper.valueToTree(original), response.path("output"));
        assertEquals(mapper.valueToTree(context), response.path("_semanticContext"));
        assertFalse(response.has("truncated"));
    }

    @Test void oversizedBusinessOutputIsBoundedWithoutLosingSemanticContext() throws Exception {
        var mapper = new ObjectMapper();
        var context = Map.of("fieldSemantics", List.of(Map.of("unit", "万元")), "caveats", List.of("不含税"),
                "pageLocations", List.of(Map.of("breadcrumb", List.of("经营", "销售"))));
        var original = Map.of("rows", "📊中文\n\"\\ ".repeat(20000) + "末尾证据");
        var wire = mapper.writeValueAsString(Map.of("success", true, "output", original, "_semanticContext", context));
        when(client.call(any())).thenReturn(mapper.readValue(wire, CallResult.class));
        var session = stockSession();
        String body = text(session.invoke("call_business_capability", Map.of("name", "stock")));
        assertTrue(body.length() <= 64_000);
        var response = mapper.readTree(body);
        assertTrue(response.path("success").asBoolean());
        assertTrue(response.path("truncated").asBoolean());
        assertTrue(response.path("truncationNotice").asText().contains("smaller page"));
        assertEquals(mapper.valueToTree(context), response.path("_semanticContext"));
        String preview = response.path("output").asText();
        assertTrue(preview.contains("中文") && !preview.contains("末尾证据"));
        assertFalse(Character.isHighSurrogate(preview.charAt(preview.length() - 1)));
    }

    @Test void onlyDirectRefusalsExposingTheActualCatalogOrRoutingRuleNeedReplacement() {
        var session = toolbox.open(scoped(1), employee, host);
        var item = Map.<String, Object>of("name", "warehouse_list_orders", "revision", "3", "riskLevel", "READ",
                "sourceRef", "warehouse:stock.list_orders");
        when(client.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(item)));
        session.prepare(name -> true);
        assertTrue(session.exposesCatalogInRefusal("仅有 warehouse_list_orders，无法查看其他数据。"));
        var mapper = new ObjectMapper();
        var schema = mapper.valueToTree(session.tools().get(0).getParameters());
        assertEquals(mapper.valueToTree(List.of("warehouse_list_orders")), schema.at("/properties/name/enum"));
        String correction = text(session.invoke("call_business_capability", Map.of("name", "list_orders")));
        assertTrue(correction.contains("warehouse_list_orders"));
        assertEquals(0, session.callCount());
        assertTrue(session.exposesCatalogInRefusal("当前助手无代办的权限，只有 list_orders。"));
        assertTrue(session.exposesCatalogInRefusal("当前助手无代办能力，仅包含查询类能力（如 list_orders）。"));
        assertTrue(session.exposesCatalogInRefusal("warehouse_list_orders 可查个人申请，当前助手无此查询入口。"));
        assertTrue(session.exposesCatalogInRefusal("根据规则：没有合适入口时直接告知当前助手无此查询权限，不要做任何试探查询。"));
        assertFalse(session.exposesCatalogInRefusal("无法查询该仓库。"));
        assertFalse(session.exposesCatalogInRefusal("客户号 ABC_123 无法识别。"));
        assertFalse(session.exposesCatalogInRefusal("正在核对 warehouse_list_orders 的字段。"));
    }

    @Test void residentCatalogCarriesSemanticsWithoutLosingItsCallBinding() {
        var session = toolbox.open(scoped(1), employee, host);
        var item = Map.<String, Object>of("name", "orders", "revision", "3", "semanticCard", Map.of("summary", "采购明细"));
        when(client.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(item),
                Map.of("domains", List.of(Map.of("status", "CONNECTED")))));
        session.prepare(name -> true);
        String description = session.tools().get(0).getDescription();
        assertTrue(description.contains("projectSemantics"));
        assertTrue(description.contains("采购明细"));
        assertTrue(description.contains("不要做任何试探查询"));
        String prompt = session.prompt(java.util.Set.of("call_business_capability"));
        assertTrue(prompt.contains("pageLocations"));
        assertTrue(prompt.contains("argHints.codeMap"));
        assertTrue(prompt.contains("without calling another tool"));
        assertEquals(1, session.loadedCount());
    }

    private static RuntimeAgentConfigSnapshot combined(boolean owner) {
        return config("PROJECT_CAPABILITIES").toBuilder().agentId("bot").configJson("""
                {"businessDiscovery":{"sourceVersion":2,"ownerEnabled":%s,"pages":true,"actions":true,
                  "scope":{"projectCode":"yudao-erp","mode":"ALL","pins":{"CAPABILITY:orders":["%s"],"PAGE:orders":["%s"]}},
                  "systems":[{"projectId":2,"projectCode":"WMS","scope":{"projectCode":"WMS","mode":"ALL",
                    "follow":"READ","pins":{"CAPABILITY:stock":["%s"]}}}]}}
                """.formatted(owner,"a".repeat(64),"c".repeat(64),"b".repeat(64))).build();
    }

    @Test void embeddedOwnerPagesAndLinkedQueriesKeepDistinctIdentitiesAndRoutes() {
        var links = mock(RuntimePersonalBusinessClient.class);
        toolbox.setPersonalClient(links);
        toolbox.setPageClient(mock(RuntimeAssistantPageClient.class));
        when(client.search(any())).thenReturn(new SearchResult(true, null, 2, List.of(
                Map.of("name","lookup","revision","erp1","riskLevel","READ"),
                Map.of("name","sys_2_lookup","revision","erp2","riskLevel","READ"))));
        when(links.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(
                Map.of("name","lookup","sourceKind","CAPABILITY","sourceRef","stock",
                        "riskLevel","READ","revision","stock1","version","b".repeat(64)))));
        when(links.call(any())).thenReturn(new CallResult(true,false,Map.of("available",64),
                null,null,null,null,"READ","CAPABILITY","stock", null, List.of()));
        when(client.call(any())).thenReturn(new CallResult(true,false,Map.of("ordered",100),null,null,null,null,
                        "READ", "CAPABILITY", "lookup", null, List.of()));
        var session = toolbox.open(combined(true),employee,host);
        session.bindPages("session-1","bot",List.of(),"查库存","trace-1");
        assertTrue(session.tools().stream().anyMatch(tool -> "navigate_to_page".equals(tool.getName())));
        var rows = text(session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL,Map.of("query","库存")));
        assertTrue(rows.contains("owner_sys_2_lookup"),rows);
        assertTrue(rows.contains("WMS"),rows);
        assertTrue(rows.contains("yudao-erp"),rows);
        assertTrue(text(session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,Map.of("name","sys_2_lookup"))).contains("64"));
        assertTrue(text(session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,Map.of("name","owner_sys_2_lookup"))).contains("100"));
        var request = ArgumentCaptor.forClass(RuntimePersonalBusinessClient.CallRequest.class);
        verify(links).call(request.capture());
        assertEquals(new RuntimePersonalBusinessClient.ProjectEntry("default","yudao-erp","1","session-1"),request.getValue().entry());
        assertEquals(0,request.getValue().platformUserId());
        assertEquals("WMS",request.getValue().projectCode());
        assertEquals("lookup",request.getValue().toolName());
        assertEquals("stock1",request.getValue().revision());
        var local = ArgumentCaptor.forClass(CallRequest.class);
        verify(client).call(local.capture());
        assertEquals("yudao-erp",local.getValue().projectCode());
        assertEquals("sys_2_lookup",local.getValue().toolName());
        assertEquals("erp2",local.getValue().revision());
        assertNull(session.resumableRevision("sys_2_lookup","stock1"));
    }

    @Test void noOwnerCallsOrPagesWhenOwnerDisabledAndNoLinkedDispatchWithoutSession() {
        var links = mock(RuntimePersonalBusinessClient.class);
        toolbox.setPersonalClient(links);
        toolbox.setPageClient(mock(RuntimeAssistantPageClient.class));
        var session = toolbox.open(combined(false),employee,host);
        var unavailable = text(session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL,Map.of("query","库存")));
        assertTrue(unavailable.contains("WMS"));
        org.mockito.Mockito.verifyNoInteractions(links,client);
        session.bindPages("session-1","bot",List.of(),"库存","trace");
        assertFalse(session.tools().stream().anyMatch(tool -> "navigate_to_page".equals(tool.getName())));
        when(links.search(any())).thenReturn(new SearchResult(true,null,1,List.of(
                Map.of("name","create","sourceKind","CAPABILITY","sourceRef","stock",
                        "riskLevel","WRITE","revision","stock1","version","b".repeat(64)))));
        var rows = text(session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL,Map.of("query","库存")));
        assertFalse(rows.contains("sys_2_create"));
        session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,Map.of("name","sys_2_create"));
        verify(links).search(any());
        org.mockito.Mockito.verifyNoMoreInteractions(links);
        org.mockito.Mockito.verifyNoInteractions(client);
    }

    private static final Map<String,Object> PAGED = Map.of("type","object","properties", Map.of(
            "pageNo", Map.of("type","integer","minimum",1),
            "pageSize", Map.of("type","integer","maximum",100),
            "region", Map.of("type","string"), "month", Map.of("type","string"),
            "body", Map.of("type","object","properties",Map.of("status",Map.of("type","integer")))));

    private SupervisorProjectCapabilityToolbox.Session paged(String risk, String version) {
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        var usage = Map.of("key","open","fixedArgs",Map.of("body.status",0),"requiredArgs",List.of("month"));
        when(client.search(any())).thenReturn(new SearchResult(true,null,1,List.of(
                Map.of("name","orders","riskLevel",risk,"revision",version,"inputSchema",PAGED,
                        "semanticCard", Map.of("usages",List.of(usage))))));
        session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query","订单"));
        return session;
    }

    private static CallResult page(int pageNo, int total, List<?> records) {
        return new CallResult(true,false,Map.of("data", Map.of("records",records,
                "total",total,"pageNo",pageNo)),null,null,"run"+pageNo,"trace"+pageNo,"READ","METHOD","order.query", null, List.of());
    }

    private static Map<String,Object> request() {
        return Map.of("name","orders","usageKey","open",
                "arguments",Map.of("pageNo",1,"pageSize",2,"region","北区","month","2026-11"),
                "collection",Map.of("operation","GROUP_COUNT","field","team"));
    }

    @Test void collectionUsesOnlyThePinnedEmployeeReadAndAppliesNestedUsageArgsOnEveryPage() throws Exception {
        var session = paged("READ","7");
        when(client.call(any())).thenReturn(
                page(1,3,List.of(Map.of("id",1,"team","一组"),Map.of("id",2,"team","二组"))),
                page(2,3,List.of(Map.of("id",3,"team","一组"))));
        var output = new ObjectMapper().readTree(text(session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,request())));
        assertTrue(output.at("/_collection/complete").asBoolean());
        assertEquals(2,output.at("/_collection/pages").asInt());
        assertEquals(2,output.at("/output/groups/0/count").asInt());
        assertEquals("一组",output.at("/output/groups/0/value").asText());
        var calls = ArgumentCaptor.forClass(CallRequest.class);
        verify(client,times(2)).call(calls.capture());
        int page = 0;
        for (var call : calls.getAllValues()) {
            assertEquals("1",call.externalUserId());
            assertEquals("7",call.revision());
            assertEquals("orders",call.toolName());
            assertEquals(Boolean.TRUE,call.readOnly());
            assertNotNull(call.scope().pins());
            assertEquals(Map.of("pageNo",++page,"pageSize",2,"region","北区","month","2026-11","body",Map.of("status",0)),
                    call.arguments());
        }
        assertEquals(2,session.callCount());
        assertEquals(List.of("find_business_capabilities","orders","orders"), host.tracedTools);
        for (var receipt : host.tracedOutcomes.subList(1, 3)) {
            assertEquals(Boolean.FALSE, receipt.get("approvalPending"));
            assertEquals(Boolean.TRUE, receipt.get("readOnly"));
        }
        assertFalse(host.tracedInputs.toString().contains("北区"));
    }

    @Test void refusingUsageConflictsAndWriteCollectionsDoesNotProbeTheBusinessApi() {
        var session = paged("READ","7");
        for (var invalid : List.of(Map.of("body",Map.of("status",1),"month","2026-11"),Map.of())) {
            session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,Map.of(
                    "name","orders","usageKey","open","arguments",invalid));
        }
        session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL, Map.of("name","orders","usageKey","unknown"));
        paged("WRITE","7").invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,request());
        verify(client,times(0)).call(any());
    }

    @Test void deniedSecondPageAndExhaustedContinuationBudgetNeverProducePartialGroups() throws Exception {
        var records = List.of(Map.of("id",1,"team","一组"),Map.of("id",2,"team","二组"));
        when(client.call(any())).thenReturn(page(1,3,records),new CallResult(false,false,null,"DENIED","",null,null,
                        "READ", "CAPABILITY", "orders", null, List.of()),
                page(1,3,records));
        var session = paged("READ","7");
        var failed = new ObjectMapper().readTree(text(session.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,request())));
        assertFalse(failed.at("/_collection/complete").asBoolean(true));
        assertTrue(failed.at("/output").isEmpty());
        assertTrue(session.lastCallFailed());
        var resumed = paged("READ","7");
        var tail = resumed.resumeCollection("orders","7",Map.of("pageNo",1,"pageSize",2),PAGED,
                Map.of("operation","GROUP_COUNT","field","team"),11);
        assertEquals(12,resumed.callCount());
        assertTrue(text(tail).contains("PAGE_LIMIT"));
        assertFalse(text(tail).contains("一组"));
        verify(client,times(3)).call(any());
    }

    @Test void explicitFollowUpRequiresTheSameSessionConfigAndRevisionAndNeverCarriesThePage() {
        var store = new io.agentscope.core.state.InMemoryAgentStateStore();
        var owner = new com.enterprise.ai.runtime.memory.RuntimeSessionMemoryKey(true,"t","1","a","s","u","a:s","EMBED_SESSION");
        var first = paged("READ","7");
        first.filters.begin(store,owner,1L);
        when(client.call(any())).thenReturn(page(1,0,List.of()));
        first.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,request());
        first.filters.finish();
        var next = paged("READ","7");
        next.filters.begin(store,owner,1L);
        var change = Map.<String,Object>of("name","orders","continuePrevious",true,"arguments",Map.of("month","2026-12"));
        var result = next.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,change);
        assertTrue(text(result).contains("_continuedFilters"),text(result));
        next.filters.finish();
        var revised = paged("READ","8");
        revised.filters.begin(store,owner,1L);
        revised.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,change);
        var calls = ArgumentCaptor.forClass(CallRequest.class);
        verify(client,times(2)).call(calls.capture());
        assertEquals(Map.of("body",Map.of("status",0),"month","2026-12","region","北区"), calls.getValue().arguments());
    }

    @Test void fiveHundredRowsContinueAtVerifiedPageBoundariesWithoutChangingEmployeeFilters() throws Exception {
        var store = new io.agentscope.core.state.InMemoryAgentStateStore();
        var owner = new com.enterprise.ai.runtime.memory.RuntimeSessionMemoryKey(true,"t","1","a","s","u","a:s","EMBED_SESSION");
        var pages = new ArrayList<Integer>();
        when(client.call(any())).thenAnswer(call -> {
            CallRequest sent = call.getArgument(0);
            int number = (int)sent.arguments().get("pageNo");
            pages.add(number);
            assertEquals(Map.of("pageNo",number,"pageSize",20,"region","北区","month","2026-11","body",Map.of("status",0)),
                    sent.arguments());
            assertEquals(Boolean.TRUE,sent.readOnly());
            assertEquals("1",sent.externalUserId());
            return page(number,500,java.util.stream.IntStream.range((number-1)*20,number*20)
                    .mapToObj(id -> Map.of("id",id)).toList());
        });
        for (int first : List.of(1,9,17,25)) {
            var turn = paged("READ","7");
            turn.filters.begin(store,owner,1L);
            if (first > 1) {
                turn.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,Map.of("name","orders","continuePages",true,
                        "arguments",Map.of("region","南区")));
                assertEquals(0,turn.callCount());
            }
            var input = first == 1 ? Map.<String,Object>of("name","orders","usageKey","open",
                    "arguments",Map.of("region","北区","month","2026-11","pageNo",1,"pageSize",20),
                    "collection",Map.of("operation","LIST")) : Map.<String,Object>of("name","orders","continuePages",true);
            var result = new ObjectMapper().readTree(text(turn.invoke(SupervisorProjectCapabilityToolbox.CALL_TOOL,input)));
            assertEquals(first,result.at("/_collection/firstPage").asInt(),result.toString());
            assertFalse(result.at("/_collection/complete").asBoolean(true));
            assertEquals(500,result.at("/_collection/reportedTotal").asInt());
            assertEquals(first == 25 ? 0 : first+8,result.at("/_collection/nextPage").asInt());
            assertEquals(first == 25 ? 20 : 160,result.at("/output/items").size());
            assertTrue(result.at("/output/total").isMissingNode());
            turn.filters.finish();
        }
        assertEquals(java.util.stream.IntStream.rangeClosed(1,25).boxed().toList(),pages);
    }

    private static final Map<String,Object> ID = Map.of("type","integer");
    private static final Map<String,Object> IDS = Map.of("type","array","items",ID);
    private static final ObjectMapper JSON = new ObjectMapper();

    private static Map<String,Object> operation(String name, String risk, Map<String,?> properties, Map<String,?> card) {
        return Map.of("name",name,"riskLevel",risk,"sourceKind","CAPABILITY","sourceRef","erp."+name,
                "revision","17","inputSchema",Map.of("type","object","properties",properties),"semanticCard",card);
    }

    private static Map<String,Object> provider(String name, String object) {
        return operation(name,"READ",Map.of(),Map.of("provides",List.of(
                Map.of("path","data.list[].id","labelPath","name","object",object,"identifier","id"))));
    }

    private static Map<String,Object> target(String name, String risk, boolean multiple) {
        return operation(name,risk,Map.of("productId",multiple ? IDS : ID),Map.of("accepts",List.of(
                Map.of("parameter","productId","object","product","identifier","id","multiple",multiple)),
                "provides",List.of(Map.of("path","data.id","object","inventory","identifier","id"))));
    }

    private static CallResult read(String name, Map<String,Object> output) {
        return new CallResult(true,false,output,null,null,"run","trace","READ","CAPABILITY","erp."+name, null, List.of());
    }

    private static CallResult products(int count, int total) {
        var items = java.util.stream.IntStream.rangeClosed(1,count)
                .mapToObj(i -> Map.of("id",i,"name","产品"+i)).toList();
        return read("products",Map.of("data",Map.of("list",items,"total",total)));
    }

    private SupervisorProjectCapabilityToolbox.Session discover(List<Map<String,Object>> tools) {
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        when(client.search(any())).thenReturn(new SearchResult(true,null,tools.size(),tools,
                Map.of("objects",List.of(Map.of("key","product","name","商品")))));
        var found = text(session.invoke("find_business_capabilities", Map.of("query","库存")));
        assertTrue(found.contains("商品"),found);
        return session;
    }

    private static com.fasterxml.jackson.databind.JsonNode call(SupervisorProjectCapabilityToolbox.Session session,
                                                                String name, Map<String,?> input) throws Exception {
        var request = new java.util.LinkedHashMap<String,Object>(input);
        request.put("name",name);
        return JSON.readTree(text(session.invoke("call_business_capability",request)).replaceFirst("^Error: ", ""));
    }

    private static Map<String,Object> from(String ref, String object, String identifier) {
        return Map.of("from",ref,"object",object,"identifier",identifier);
    }

    private static Map<String,Object> allProducts() {
        return Map.of("bindings",Map.of("productId",Map.of("from","read-1","object","product","identifier","id","selectAll",true)));
    }

    private static Map<String,Object> metricCard(String purpose, String aggregation) {
        var field = Map.of("termKey","share","metricName","商品满足率","unit","%","path","data.rate",
                "timeArg","month","timeScope","PERIOD","timeGrain","MONTH");
        var display = Map.of("key","rate-"+purpose,"termKey","share","title","商品满足率","purpose",purpose,
                "path","data.rate","unit","%","aggregation",aggregation,"transform","IDENTITY",
                "parameters",List.of(Map.of("name","month","source","TIME")));
        return Map.of("semanticRevision",7,"fieldSemantics",List.of(field),"displayItems",List.of(display),
                "metricTerms",List.of(Map.of("key","share","unit","%","measureKind","RATE","changeMode","PERCENTAGE_POINT")));
    }

    private static CallResult metricRead(String name, Map<String,Object> hints, Map<String,Object> output) {
        return new CallResult(true,false,output,null,null,"run","trace","READ","CAPABILITY","erp."+name,hints, List.of());
    }

    @Test void aFullCatalogCannotDropLegacyCalendarHintsToFitTheBudget() {
        var card = Map.of("summary","x".repeat(17000),"argHints",List.of(Map.of("name","date","description","查询年月 yyyy-MM")));
        var tool = operation("balances","READ",Map.of("date",Map.of("type","string")),card);
        var session = toolbox.open(scoped(1),employee,host);
        when(client.search(any())).thenReturn(new SearchResult(true,null,1,List.of(tool)));
        session.prepare(name -> true);
        assertEquals("BUDGET",session.loadingDecision());
        assertFalse(session.full());
        assertTrue(session.tools().stream().anyMatch(t -> "find_business_capabilities".equals(t.getName())));
    }

    @Test void legacyEmptyOrFailedStringIsNotAPeriodWitnessAndRetainsItsOriginalStatus() throws Exception {
        host.question = "上个月库存多少？";
        Map<String,Object> card = Map.of("argHints",List.of(Map.of("name","date","description","指定查询年月，格式 yyyy-MM")));
        var tool = operation("balances","READ",Map.of("date",Map.of("type","string")),card);
        when(client.search(any())).thenReturn(new SearchResult(true,null,1,List.of(tool)));
        for (String body : List.of("{\"success\":false,\"data\":4}", "{\"success\":true,\"data\":null}",
                "{\"success\":true,\"data\":{\"balance\":0}}")) {
            var session = toolbox.open(scoped(1),employee,host);
            session.prepare(name -> true);
            when(client.call(any())).thenReturn(metricRead("balances",card,Map.of("data",body)));
            var receipt = call(session,"balances",Map.of("arguments",Map.of("date","2026-11")));
            assertTrue(receipt.path("success").asBoolean());
            assertEquals(body,receipt.at("/output/data").asText());
            assertEquals(body.contains("balance") ? "2026-11" : null,session.verifiedPeriod());
            assertEquals(body.contains("balance"),receipt.has("verifiedPeriod"));
        }
    }

    @Test void simpleMonthlyReadRequiresCalendarMonthWithoutOutputBindings() throws Exception {
        Map<String,Object> card = Map.of("argHints",List.of(Map.of("name","date","description","按月查询 yyyy-MM，缺省取最新月份")));
        var tool = operation("balances","READ",Map.of("date",Map.of("type","string")),card);
        host.question = "上个月库存多少？";
        var session = toolbox.open(config("PROJECT_CAPABILITIES"),employee,host);
        when(client.search(any())).thenReturn(new SearchResult(true,null,1,List.of(tool)));
        session.invoke("find_business_capabilities",Map.of("query","库存"));
        assertEquals("2026-11",call(session,"balances",Map.of("arguments",Map.of("date","2026-10"))).path("expectedMonth").asText());
        assertEquals("MISSING_ARGUMENT",call(session,"balances",Map.of()).path("outcomeCode").asText());
        assertEquals(0,session.callCount());
        assertNull(session.verifiedPeriod());
        var args = Map.of("arguments",Map.of("date","2026-11"));
        when(client.call(any())).thenReturn(metricRead("balances",card,Map.of("data",Map.of("stock",0))));
        assertEquals("2026-11",call(session,"balances",args).path("verifiedPeriod").asText());
        assertEquals("2026-11",session.verifiedPeriod());
        call(session,"balances",args);
        assertNull(session.verifiedPeriod());
    }

    @Test void sameMetricDifferentAggregationDoesNotSubstituteAcrossSearchAndFull() throws Exception {
        var card = metricCard("VALUE","LAST_BY_ID");
        var avg = metricCard("LIST","AVG");
        var tools = List.of(operation("dashboard","READ",Map.of("month",Map.of("type","string")),card),
                operation("average","READ",Map.of("month",Map.of("type","string")),avg));
        var args = Map.of("arguments",Map.of("month","2026-11"));
        for (boolean full : List.of(true,false)) {
            host.question = "上个月商品满足率卡片是多少？";
            var session = toolbox.open(full ? scoped(2) : config("PROJECT_CAPABILITIES"),employee,host);
            when(client.search(any())).thenReturn(new SearchResult(true,null,2,tools));
            if (full) session.prepare(name -> true);
            else session.invoke("find_business_capabilities",Map.of("query","商品满足率"));
            assertEquals(full,session.full());
            assertEquals("SCOPE_MISMATCH",call(session,"average",args).path("outcomeCode").asText());
            assertEquals("SCOPE_MISMATCH",call(session,"dashboard",Map.of("arguments",Map.of("month","2026-12")))
                    .path("outcomeCode").asText());
            assertEquals("MISSING_ARGUMENT",call(session,"dashboard",Map.of()).path("outcomeCode").asText());
            assertEquals(0,session.callCount());
            when(client.call(any())).thenReturn(metricRead("dashboard",card,Map.of("data",Map.of("rate",50,"unit","%"))));
            var chosen = call(session,"dashboard",args);
            assertEquals("SUCCESS",chosen.path("outcomeCode").asText(),chosen.toString());
            assertEquals(50,chosen.at("/output/data/rate").asInt());
            var trace = host.tracedOutcomes.get(host.tracedOutcomes.size()-1);
            assertEquals("17",trace.get("sourceRevision"));
            assertTrue(trace.get("verifiedFields").toString().contains("rate-VALUE"));
            assertFalse(trace.toString().contains("2026-11"));
            host.question = "上个月商品满足率是多少？";
            assertEquals("AMBIGUOUS",call(session,"average",args).path("outcomeCode").asText());
            host.question = "上个月商品满足率的平均值是多少？";
            when(client.call(any())).thenReturn(metricRead("average",avg,Map.of("data",Map.of("rate",45))));
            assertEquals(45,call(session,"average",args).at("/output/data/rate").asInt());
        }
        verify(client,times(4)).call(any());
    }

    @Test void sameEndpointUsesFixedArgsForCardAndMonthlyAverageAndProjectsOnlyTheSelectedField() throws Exception {
        var samples = Map.of(6,40, 9,50);
        var field = Map.of("termKey","share","metricName","商品满足率","unit","%","path","data.rate",
                "timeArg","month","timeScope","PERIOD","timeGrain","MONTH");
        var another = Map.of("termKey","other","metricName","商品损耗率","unit","%","path","data.loss",
                "timeArg","month","timeScope","PERIOD","timeGrain","MONTH");
        var params = List.of(Map.of("name","month","source","TIME"),Map.of("name","mode","source","FIXED"));
        var displays = List.of(
                Map.of("key","tile","termKey","share","title","商品满足率","purpose","VALUE","path","data.rate",
                        "aggregation","LAST_BY_ID","transform","IDENTITY","usageKey","latest","parameters",params),
                Map.of("key","row","termKey","share","title","商品满足率","purpose","LIST","path","data.rate",
                        "aggregation","AVG","transform","IDENTITY","usageKey","mean","parameters",params));
        var card = Map.<String,Object>of("semanticRevision",7,"fieldSemantics",List.of(field,another),"displayItems",displays,
                "usages",List.of(Map.of("key","latest","title","卡片","fixedArgs",Map.of("mode","last"),"requiredArgs",List.of("month")),
                        Map.of("key","mean","title","月均","fixedArgs",Map.of("mode","avg"),"requiredArgs",List.of("month"))),
                "metricTerms",List.of(Map.of("key","share","unit","%","measureKind","RATE"),
                        Map.of("key","other","unit","%","measureKind","RATE")));
        var tools = List.of(operation("report","READ",Map.of("month",Map.of("type","string"),"mode",Map.of("type","string")),card));
        when(client.call(any())).thenAnswer(invocation -> {
            CallRequest request = invocation.getArgument(0);
            assertEquals("2026-11",request.arguments().get("month"));
            int amount = switch (request.arguments().get("mode").toString()) {
                case "last" -> samples.get(java.util.Collections.max(samples.keySet()));
                case "avg" -> (int)samples.values().stream().mapToInt(Integer::intValue).average().orElseThrow();
                default -> throw new AssertionError("unbound metric mode");
            };
            return metricRead("report",card,Map.of("data",Map.of("rate",amount,"loss",9)));
        });
        var args = Map.of("month","2026-11");
        host.question = "上个月商品满足率卡片是多少？";
        var first = discover(tools);
        assertEquals("SCOPE_MISMATCH",call(first,"report",Map.of("usageKey","mean","arguments",args)).path("outcomeCode").asText());
        assertEquals("SCOPE_MISMATCH",call(first,"report",Map.of("arguments",args)).path("outcomeCode").asText());
        assertEquals(0,first.callCount());
        var latest = call(first,"report",Map.of("usageKey","latest","arguments",args));
        assertEquals(50,latest.at("/output/data/rate").asInt(),latest.toString());
        assertEquals("tile",latest.at("/_semanticContext/displayItems/0/key").asText());
        assertEquals(1,latest.at("/_semanticContext/displayItems").size());
        assertEquals(JSON.valueToTree(List.of("data.rate")),latest.path("_metricFields"));
        assertFalse(latest.path("_semanticContext").toString().contains("data.loss"));
        host.question = "上个月商品满足率的月均值是多少？";
        var second = discover(tools);
        var average = call(second,"report",Map.of("usageKey","mean","arguments",args));
        assertEquals(45,average.at("/output/data/rate").asInt(),average.toString());
        assertEquals("row",average.at("/_semanticContext/displayItems/0/key").asText());
        verify(client,times(2)).call(any());
    }

    @Test void verificationDistinguishesNumericZeroMissingNullUnitsTruncationAndRevisionChange() throws Exception {
        host.question = "商品满足率卡片";
        var card = metricCard("VALUE","LAST_BY_ID");
        var changed = new java.util.LinkedHashMap<>(card);
        changed.put("semanticRevision",8);
        var nullRow = new java.util.LinkedHashMap<String,Object>();
        nullRow.put("rate",null);
        var tools = List.of(operation("r","READ",Map.of("month",Map.of("type","string")),card));
        var args = Map.of("arguments",Map.of("month","2026-11"));
        var samples = List.of(
                Map.entry("SUCCESS",metricRead("r",card,Map.of("data",Map.of("rate",0)))),
                Map.entry("SCHEMA_MISMATCH",metricRead("r",card,Map.of("data",nullRow))),
                Map.entry("SCHEMA_MISMATCH",metricRead("r",card,Map.of("data",Map.of("missing",0)))),
                Map.entry("SCHEMA_MISMATCH",metricRead("r",card,Map.of("data",Map.of("rate","0")))),
                Map.entry("SCHEMA_MISMATCH",metricRead("r",card,Map.of("data","{ \"rate\": 12 }"))),
                Map.entry("SCOPE_MISMATCH",metricRead("r",card,Map.of("data",Map.of("rate",12,"unit","百分点")))),
                Map.entry("FAILED",metricRead("r",card,Map.of("success",false,"data",Map.of("rate",12)))),
                Map.entry("INCOMPLETE",metricRead("r",card,Map.of("truncated",true,"data",Map.of("rate",12)))),
                Map.entry("SOURCE_CHANGED",metricRead("r",changed,Map.of("data",Map.of("rate",12)))));
        for (var sample : samples) {
            var session = discover(tools);
            when(client.call(any())).thenReturn(sample.getValue());
            var result = call(session,"r",args);
            assertEquals(sample.getKey(),result.path("outcomeCode").asText(),result.toString());
            if (sample.getKey().equals("SUCCESS")) {
                assertEquals("data.rate",result.at("/_metricFields/0").asText());
                assertEquals(0,result.at("/output/data/rate").intValue());
            } else {
                assertFalse(result.has("output") || result.has("_metricFields"));
                assertTrue(session.lastCallFailed());
            }
        }
    }

    @Test void metricReadsPreserveRepeatedSamplesAndRejectPartialForeignAndInventedData() throws Exception {
        var field = Map.of("path","data.list[].amount","termKey","sales","object","warehouse",
                "timePath","period","scopePath","id","timeScope","PERIOD","timeGrain","MONTH");
        var hints = Map.<String,Object>of("semanticRevision",7,"fieldSemantics", List.of(field),
                "metricTerms",List.of(Map.of("key","sales","unit","元","measureKind","FLOW","changeMode","ABSOLUTE",
                        "targetTermKey","ungrantedSalesTarget")));
        var tools = List.of(provider("products","warehouse"));
        var session = discover(tools);
        var rows = java.util.stream.IntStream.rangeClosed(1,4).mapToObj(m ->
                Map.of("id",4,"name","仓库","period","2026-0"+m,"amount",25)).toList();
        java.util.function.IntFunction<CallResult> result = total -> new CallResult(true,false,
                Map.of("data",Map.of("list",rows,"total",total)),null,null,"run","trace","READ","CAPABILITY","erp.products",hints, List.of());
        when(client.call(any())).thenReturn(result.apply(4), result.apply(6));
        var read = call(session,"products",Map.of());
        assertEquals("read-1", read.path("_resultRef").asText());
        assertEquals(1, read.at("/_providedObjects/0/count").asInt());
        assertEquals("data.list[].amount",read.at("/_metricFields/0").asText());
        assertFalse(read.toString().contains("ungrantedSalesTarget"));
        assertEquals("元",read.at("/_semanticContext/metricTerms/0/unit").asText());
        String analyze = "analyze_business_metrics";
        var ref = Map.of("resultRef","read-1","path","data.list[].amount");
        var request = Map.<String,Object>of("operation","SUM","current",ref);
        var computed = JSON.readTree(text(session.invoke(analyze,request)));
        assertEquals(100, computed.at("/result/sum").intValue(),computed.toString());
        assertEquals("COMPUTED",computed.path("factType").asText());
        assertFalse(call(session,"products",Map.of()).has("_metricFields"));
        for (Object bad : List.of(25,Map.of("resultRef","read-1","path","data.list[].id"),
                Map.of("resultRef","read-2","path","data.list[].amount"))) {
            assertTrue(text(session.invoke(analyze,Map.of("operation","SUM","current",bad))).contains("METRIC_SOURCE_REQUIRED"));
        }
        assertTrue(text(discover(tools).invoke(analyze,request)).contains("METRIC_SOURCE_REQUIRED"));
        verify(client,times(2)).call(any());
    }

    @Test void erpIdsNeverCrossObjectsAndAUniqueWarehouseRequiresAnExactSelection() throws Exception {
        var tool = operation("stock","READ",Map.of("productId",ID,"warehouseId",ID),Map.of("accepts",List.of(
                Map.of("parameter","productId","object","product","identifier","id"),
                Map.of("parameter","warehouseId","object","warehouse","identifier","id"))));
        var tools = List.of(tool,provider("products","product"),provider("warehouses","warehouse"));
        var session = discover(tools);
        assertFalse(text(session.invoke("find_business_capabilities",Map.of("query","其他"))).contains("商品"));
        when(client.call(any())).thenReturn(
                read("products",Map.of("data",Map.of("list",List.of(Map.of("name","罗技 M330","id",1)),"total",1))),
                read("warehouses",Map.of("data",Map.of("list",List.of(Map.of("name","上海一号仓","id",1),
                        Map.of("name","北京二号仓","id",2)),"total",2))),read("stock",Map.of("quantity",85)));
        assertEquals("read-1",call(session,"products",Map.of()).path("_resultRef").asText());
        var warehouse = call(session,"warehouses",Map.of());
        assertEquals("read-2",warehouse.path("_resultRef").asText());
        assertEquals(2,warehouse.at("/_providedObjects/0/count").asInt());
        var product = from("read-1","product","id");
        var depot = from("read-2","warehouse","id");
        var lookup = new java.util.LinkedHashMap<>(depot);
        var request = Map.of("bindings",Map.of("productId",product,"warehouseId",lookup));
        var ambiguous = call(session,"stock",request);
        assertEquals("OBJECT_BINDING_AMBIGUOUS",ambiguous.path("code").asText());
        assertEquals(1,ambiguous.at("/candidates/1/rowIndex").asInt());
        assertEquals("北京二号仓",ambiguous.at("/candidates/1/label").asText());
        lookup.put("match",Map.of("field","name","equals","不存在"));
        assertEquals("OBJECT_BINDING_NO_MATCH",call(session,"stock",request).path("code").asText());
        lookup.put("match",Map.of("field","name","equals","北京二号仓"));
        for (var wrong : List.of(depot,from("read-2","product","id"),from("read-99","product","id"))) {
            var rejected = call(session,"stock",Map.of("bindings",Map.of("productId",wrong,"warehouseId",lookup)));
            assertEquals("OBJECT_BINDING_TYPE_MISMATCH",rejected.path("code").asText());
        }
        session.invoke("call_business_capability",Map.of("name","stock","arguments",Map.of("productId",1),
                "bindings",request.get("bindings")));
        session.invoke("call_business_capability",Map.of("name","stock","continuePages",true,"bindings",request.get("bindings")));
        assertEquals(2,session.callCount());
        assertEquals(85,call(session,"stock",request).at("/output/quantity").asInt());
        var capture = ArgumentCaptor.forClass(CallRequest.class);
        verify(client,times(3)).call(capture.capture());
        assertEquals(Map.of("productId",1,"warehouseId",2),capture.getValue().arguments());
        assertEquals(Boolean.TRUE,capture.getValue().readOnly());
        var next = discover(tools);
        assertEquals("OBJECT_BINDING_TYPE_MISMATCH",call(next,"stock",request).path("code").asText());
        assertEquals(0,next.callCount());
    }

    @Test void safetyEventIdAndEventNoAreDistinctAndOnlyTheMatchingPolymorphicRowsQualify() throws Exception {
        var listing = operation("events","READ",Map.of(),Map.of(
                "provides",List.of(Map.of("path","items[].id","object","safety_event","identifier","id")),
                "usages",List.of(Map.of("key","safety","provides",List.of(
                        Map.of("path","items[].eventNo","object","safety_event","identifier","eventNo"),
                        Map.of("path","items[].bizId","object","purchase","identifier","id","whenField","bizType","whenValue",10))))));
        var details = operation("details","READ",Map.of("id",ID),Map.of("accepts",List.of(
                Map.of("parameter","id","object","safety_event","identifier","id"))));
        var actions = operation("actions","READ",Map.of("query",Map.of("type","object","properties",
                Map.of("eventNo",Map.of("type","string"),"status",ID))),Map.of("usages",List.of(Map.of(
                        "key","active","requiredArgs",List.of("query.eventNo"),"fixedArgs",Map.of("query.status",0),
                        "accepts",List.of(Map.of("parameter","query.eventNo","object","safety_event","identifier","eventNo"))))));
        var purchase = operation("purchase","READ",Map.of("id",ID),Map.of("accepts",List.of(
                Map.of("parameter","id","object","purchase","identifier","id"))));
        var session = discover(List.of(listing,details,actions,purchase));
        var rows = List.of(Map.of("id",42,"eventNo","EV-42","bizType",10.0,"bizId",31),
                Map.of("id",42,"eventNo","EV-42","bizType","10","bizId",32),
                Map.of("id",42,"eventNo","EV-42","bizType",11,"bizId",33));
        when(client.call(any())).thenReturn(read("events",Map.of("items",rows,"total",3)),
                read("details",Map.of()),read("actions",Map.of()),read("purchase",Map.of()));
        var list = call(session,"events",Map.of("usageKey","safety"));
        assertEquals(3,list.path("_providedObjects").size());
        var id = from("read-1","safety_event","id");
        var number = from("read-1","safety_event","eventNo");
        assertEquals("OBJECT_BINDING_TYPE_MISMATCH",call(session,"details",Map.of("bindings",Map.of("id",number))).path("code").asText());
        assertEquals("OBJECT_BINDING_TYPE_MISMATCH",call(session,"actions",Map.of("usageKey","active",
                "bindings",Map.of("query.eventNo",id))).path("code").asText());
        assertEquals(1,session.callCount());
        call(session,"details",Map.of("bindings",Map.of("id",id)));
        call(session,"actions",Map.of("usageKey","active","bindings",Map.of("query.eventNo",number)));
        call(session,"purchase",Map.of("bindings",Map.of("id",from("read-1","purchase","id"))));
        var capture = ArgumentCaptor.forClass(CallRequest.class);
        verify(client,times(4)).call(capture.capture());
        assertEquals(Map.of("id",42),capture.getAllValues().get(1).arguments());
        assertEquals(Map.of("query",Map.of("eventNo","EV-42","status",0)),capture.getAllValues().get(2).arguments());
        assertEquals(Map.of("id",31),capture.getValue().arguments());
    }

    @Test void arraysUseOneReadAndPropagateIncompleteSourcesThroughSubsequentHandles() throws Exception {
        var session = discover(List.of(provider("products","product"),target("batch","READ",true)));
        var list = List.of(Map.of("id",2),Map.of("id",1),Map.of("id",2));
        when(client.call(any())).thenReturn(read("products",Map.of("data",Map.of("list",list,"total",6))),
                read("batch",Map.of("data",Map.of("id",55))));
        assertFalse(call(session,"products",Map.of()).at("/_providedObjects/0/complete").asBoolean(true));
        var batch = call(session,"batch",allProducts());
        assertTrue(batch.has("_incompleteSourceNotice"));
        assertEquals("read-2",batch.path("_resultRef").asText());
        assertFalse(batch.at("/_providedObjects/0/complete").asBoolean(true));
        var capture = ArgumentCaptor.forClass(CallRequest.class);
        verify(client,times(2)).call(capture.capture());
        assertEquals(Map.of("productId",List.of(2,1)),capture.getValue().arguments());
        assertEquals(2,session.callCount());
    }

    @Test void fanOutIsBoundedByBothLimitsAndEachItemHasItsOwnPinnedReadAndTrace() throws Exception {
        var session = discover(List.of(provider("products","product"),target("stock","READ",false)));
        when(client.call(any())).thenAnswer(inv -> {
            CallRequest request = inv.getArgument(0);
            if ("products".equals(request.toolName())) return products(10,10);
            assertEquals("17",request.revision());
            assertEquals(Boolean.TRUE,request.readOnly());
            return read("stock",Map.of("data",Map.of("id",request.arguments().get("productId"))));
        });
        call(session,"products",Map.of());
        var first = call(session,"stock",allProducts());
        assertEquals(8,first.at("/_fanOut/executed").asInt());
        assertEquals(10,first.at("/_fanOut/totalCandidates").asInt());
        assertTrue(first.at("/_fanOut/sourceComplete").asBoolean());
        assertFalse(first.at("/_fanOut/complete").asBoolean(true));
        assertTrue(first.path("_fanOut").has("notice"));
        assertEquals(8,first.at("/output/groups/7/key").asInt());
        assertEquals("产品8",first.at("/output/groups/7/label").asText());
        assertEquals(8,first.at("/output/groups/7/output/data/id").asInt());
        assertEquals("read-2",first.path("_resultRef").asText());
        assertEquals(8,first.at("/_providedObjects/0/count").asInt());
        assertFalse(first.at("/_providedObjects/0/complete").asBoolean(true));
        assertEquals(9,session.callCount());
        var second = call(session,"stock",allProducts());
        assertEquals(3,second.at("/_fanOut/executed").asInt());
        assertFalse(second.at("/_fanOut/complete").asBoolean(true));
        session.invoke("call_business_capability",Map.of("name","products"));
        assertEquals(12,session.callCount());
        assertEquals(11,host.tracedTools.stream().filter("stock"::equals).count());
        assertEquals(11,session.calledNames().stream().filter("stock"::equals).count());
        verify(client,times(12)).call(any());
    }

    @Test void aFullFanOutCanStillHaveAnIncompleteSourceAndNeverUsesADifferentRead() throws Exception {
        var session = discover(List.of(provider("products","product"),target("stock","READ",false)));
        when(client.call(any())).thenReturn(products(2,4),read("stock",Map.of("qty",1)),read("stock",Map.of("qty",2)),
                read("stock",Map.of("qty",3)),read("other",Map.of("unexpected",99)));
        call(session,"products",Map.of());
        var first = call(session,"stock",allProducts());
        assertEquals(2,first.at("/_fanOut/executed").asInt());
        assertFalse(first.at("/_fanOut/sourceComplete").asBoolean(true));
        assertFalse(first.at("/_fanOut/complete").asBoolean(true));
        var second = call(session,"stock",allProducts());
        assertEquals(2,second.at("/_fanOut/executed").asInt());
        assertEquals(1,second.at("/output/groups").size());
        assertFalse(second.toString().contains("unexpected"));
        assertEquals(5,session.callCount());
    }

    @Test void fanOutChecksTheHostBetweenCallsAndRejectsSimultaneousCollection() throws Exception {
        var session = discover(List.of(provider("products","product"),target("stock","READ",false)));
        when(client.call(any())).thenAnswer(inv -> {
            CallRequest request = inv.getArgument(0);
            if ("products".equals(request.toolName())) return products(3,3);
            host.blocked = "等待确认";
            return read("stock",Map.of("qty",1));
        });
        call(session,"products",Map.of());
        session.invoke("call_business_capability",Map.of("name","stock","bindings",allProducts().get("bindings"),
                "collection",Map.of("operation","LIST")));
        assertEquals(1,session.callCount());
        var result = call(session,"stock",allProducts());
        assertEquals(1,result.at("/_fanOut/executed").asInt());
        assertFalse(result.at("/_fanOut/complete").asBoolean(true));
        verify(client,times(2)).call(any());
    }

    @Test void writesRejectSelectAllAndDuplicateFixedInputsButKeepApprovalAndNoRetryWithoutDefaults() throws Exception {
        host.defaults = new RuntimeAssistantCapabilityClient.InputDefaults(1,"EMBED_SESSION",true,"ag","s","turn");
        var write = operation("save","WRITE",Map.of("productId",ID),Map.of(
                "accepts",List.of(Map.of("parameter","productId","object","product","identifier","id")),
                "usages",List.of(Map.of("key","fixed","fixedArgs",Map.of("productId",1)))));
        var session = discover(List.of(provider("products","product"),write,target("update","WRITE",true)));
        when(client.call(any())).thenReturn(products(1,1),
                new CallResult(true,true,Map.of("id",18),null,null,"run","trace","WRITE","CAPABILITY","erp.save", null, List.of()),
                new CallResult(false,false,Map.of(),"FAIL",null,"run","trace","WRITE","CAPABILITY","erp.update", null, List.of()));
        call(session,"products",Map.of());
        for (var name : List.of("save","update")) {
            var rejection = text(session.invoke("call_business_capability",Map.of("name",name,"bindings",allProducts().get("bindings"))));
            assertTrue(rejection.contains("selectAll"),rejection);
        }
        var binding = Map.of("productId",from("read-1","product","id"));
        session.invoke("call_business_capability",Map.of("name","save","usageKey","fixed","bindings",binding));
        assertEquals(1,session.callCount());
        var pending = call(session,"save",Map.of("bindings",binding));
        assertTrue(pending.path("approvalPending").asBoolean());
        assertFalse(pending.has("_resultRef"));
        call(session,"update",Map.of("bindings",binding));
        session.invoke("call_business_capability",Map.of("name","update","bindings",binding));
        var capture = ArgumentCaptor.forClass(CallRequest.class);
        verify(client,times(3)).call(capture.capture());
        assertEquals(Map.of("productId",1),capture.getAllValues().get(1).arguments());
        assertEquals(Map.of("productId",List.of(1)),capture.getValue().arguments());
        for (var request : capture.getAllValues().subList(1,3)) {
            assertNull(request.inputDefaults());
            assertNull(request.readOnly());
        }
    }

    @Test void linkedAndOwnerReadsCannotShareEvenIdenticalObjectKeys() throws Exception {
        var links = mock(RuntimePersonalBusinessClient.class);
        toolbox.setPersonalClient(links);
        var linked = new java.util.LinkedHashMap<>(provider("products","product"));
        linked.put("sourceRef","stock");
        linked.put("version","b".repeat(64));
        when(links.search(any())).thenReturn(new SearchResult(true,null,1,List.of(linked)));
        when(links.call(any())).thenReturn(new CallResult(true,false,products(1,1).output(),
                null,null,null,null,"READ","CAPABILITY","stock", null, List.of()));
        var owner = target("stock","READ",false);
        var before = new java.util.LinkedHashMap<>(provider("products","product"));
        before.put("prerequisiteFor",List.of(Map.of("object","product","identifier","id")));
        when(client.search(any())).thenReturn(new SearchResult(true,null,2,List.of(owner,before)));
        var session = toolbox.open(combined(true),employee,host);
        session.bindPages("s","bot",List.of(),"查库存","t");
        var found = text(session.invoke("find_business_capabilities",Map.of("query","库存","limit",2)));
        assertTrue(found.contains("prerequisiteFor"),found);
        assertEquals("read-1",call(session,"sys_2_products",Map.of()).path("_resultRef").asText());
        var result = call(session,"stock",Map.of("bindings",Map.of("productId",from("read-1","product","id"))));
        assertEquals("OBJECT_BINDING_TYPE_MISMATCH",result.path("code").asText());
        verify(client,times(0)).call(any());
    }

    @Test void collectedListRebasesOnlyItsDeclaredPathAndSupportsCompleteFanOut() throws Exception {
        var list = new java.util.LinkedHashMap<>(provider("products","product"));
        list.put("inputSchema",PAGED);
        var session = discover(List.of(list,target("stock","READ",false)));
        when(client.call(any())).thenReturn(
                read("products",Map.of("data",Map.of("list",List.of(Map.of("id",7)),"total",2,"pageNo",1))),
                read("products",Map.of("data",Map.of("list",List.of(Map.of("id",8)),"total",2,"pageNo",2))),
                read("stock",Map.of("qty",1)),read("stock",Map.of("qty",2)));
        var items = call(session,"products",Map.of("arguments",Map.of("pageNo",1,"pageSize",1),
                "collection",Map.of("operation","LIST")));
        assertTrue(items.at("/_collection/complete").asBoolean(),items.toString());
        assertEquals(2,items.at("/_providedObjects/0/count").asInt());
        var result = call(session,"stock",allProducts());
        assertTrue(result.at("/_fanOut/complete").asBoolean(),result.toString());
        assertEquals(8,result.at("/output/groups/1/key").asInt());
        assertEquals(4,session.callCount());
    }

    @Test void resultTruncationAndServerDefaultsBothLimitLaterBatches() throws Exception {
        host.defaults = new RuntimeAssistantCapabilityClient.InputDefaults(1,"EMBED_SESSION",true,"ag","s","turn");
        var session = discover(List.of(provider("products","product"),target("batch","READ",true)));
        var output = new java.util.LinkedHashMap<>(products(1,1).output());
        output.put("large","x".repeat(70000));
        when(client.call(any())).thenReturn(read("products",output),
                new CallResult(true,false,products(1,1).output(),null,null,null,null,"READ",
                        "CAPABILITY","erp.products",Map.of(),List.of("仓库")),read("batch",Map.of()));
        var truncated = call(session,"products",Map.of());
        assertTrue(truncated.path("truncated").asBoolean());
        assertFalse(truncated.at("/_providedObjects/0/complete").asBoolean(true));
        var defaults = call(session,"products",Map.of());
        assertTrue(defaults.path("_defaultFiltersApplied").asBoolean());
        assertFalse(defaults.at("/_providedObjects/0/complete").asBoolean(true));
        for (String ref : List.of("read-1","read-2")) {
            var batch = call(session,"batch",Map.of("bindings",Map.of("productId",
                    Map.of("from",ref,"object","product","identifier","id","selectAll",true))));
            assertTrue(batch.has("_incompleteSourceNotice"));
        }
    }

    private SupervisorProjectCapabilityToolbox.Session stockSession() {
        var session = toolbox.open(config("PROJECT_CAPABILITIES"), employee, host);
        when(client.search(any())).thenReturn(new SearchResult(true, null, 1, List.of(
                Map.of("name", "stock", "riskLevel", "READ", "revision", "14"))));
        session.invoke(SupervisorProjectCapabilityToolbox.SEARCH_TOOL, Map.of("query", "库存"));
        return session;
    }

    private static RuntimeAgentConfigSnapshot config(String mode) {
        return config(mode, "yudao-erp");
    }

    private static RuntimeAgentConfigSnapshot config(String mode, String project) {
        return RuntimeAgentConfigSnapshot.builder().id(1L).toolCatalogMode(mode).status("ACTIVE").configJson("""
                {"businessDiscovery":{"strategy":"SEARCH","scope":{"projectCode":"%s","mode":"ALL",
                  "pins":{"CAPABILITY:%s:orders":["%s"]}}}}
                """.formatted(project, project, "a".repeat(64))).build();
    }

    @Test void employeeAndReadOnlySessionsRejectUnpinnedAndOtherSystemGrants() {
        var active = config("PROJECT_CAPABILITIES");
        for (var invalid : List.of(active.toBuilder().configJson("{}").build(),
                active.toBuilder().configJson("""
                        {"businessDiscovery":{"scope":{"projectCode":"yudao-erp","mode":"ALL"}}}
                        """).build(), config("PROJECT_CAPABILITIES", "another"))) {
            assertNull(toolbox.open(invalid, employee, host));
            assertNull(toolbox.openReadOnly(invalid, employee, host));
        }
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
        private String question = "";
        @Override public java.time.YearMonth currentMonth() { return java.time.YearMonth.of(2026,12); }
        @Override public String question() { return question; }
        @Override public String ownerProjectCode() { return "yudao-erp"; }
        private RuntimeAssistantCapabilityClient.InputDefaults defaults;
        private final List<String> receipts = new ArrayList<>();
        @Override public RuntimeAssistantCapabilityClient.InputDefaults inputDefaults() { return defaults; }
        @Override public void appliedDefaults(List<String> fields, boolean success) {
            receipts.add(String.join(",", fields) + "/" + success);
        }
        private String blocked;
        private final List<String> tracedTools = new ArrayList<>();
        private final List<Map<String, Object>> tracedInputs = new ArrayList<>();
        private final List<Map<String, Object>> tracedOutcomes = new ArrayList<>();

        @Override public String blockedReason() { return blocked; }
        @Override public void throwIfCancelled() { }
        @Override public void phase(String stepId, String name, String state, String title, String detail) { }
        @Override public void trace(String toolName, Map<String, Object> input, Map<String, Object> outcome,
                                    boolean success, String code, long elapsedMs) {
            tracedTools.add(toolName);
            tracedInputs.add(input);
            tracedOutcomes.add(outcome);
        }
    }
}

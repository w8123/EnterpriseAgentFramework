package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService;
import com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.Access;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentBusinessPublicationTest {
    private final ObjectMapper json = new ObjectMapper();
    private final EmployeeOperationService employees = mock(EmployeeOperationService.class);
    private final AgentCapabilityModulePort modules = mock(AgentCapabilityModulePort.class);
    private final AssistantCapabilityService interfaces = new AssistantCapabilityService(employees, json, null, modules, null);
    private final AgentPageCatalogPort pages = mock(AgentPageCatalogPort.class);
    private final AgentBusinessPublication publication = new AgentBusinessPublication(employees, interfaces, modules, pages, json);
    private final Access access = new Access(3L, "shop", "商城", true, 0L);
    private final McpToolProjection read = tool("orderList", "READ");
    private final McpToolProjection write = tool("cancelOrder", "WRITE");
    private static final String READ = "CAPABILITY:shop:orderList";
    private static final String WRITE = "CAPABILITY:shop:cancelOrder";
    private static final String MODULE = "project-module:m_orders";
    private static final String REV = "a".repeat(64);
    private static final String PAGE = "PAGE:order";
    private static final String ACTION = "ACTION:5:order:draft";

    @BeforeEach void prepare() {
        when(employees.assistantDirectory("shop")).thenReturn(Optional.of(
                new EmployeeOperationService.AssistantDirectory(access, 9L, List.of(read, write), true)));
        var group = Map.of(MODULE, "订单");
        when(modules.index(3L, "shop", false, Set.of(MODULE))).thenReturn(new AgentCapabilityModulePort.Index(
                Map.of(read.sourceRef(), group, write.sourceRef(), group), Map.of(), true, Map.of(PAGE, group)));
        when(pages.pageItems(any(), eq(3L), isNull(), anyMap(), isNull())).thenReturn(List.of(
                new AgentPageCatalogPort.Item(PAGE, "PAGE", "order", "订单", null, true, false, group, null, List.of(REV)),
                new AgentPageCatalogPort.Item(ACTION, "ACTION", "draft", "填草稿", null, false, false, group, null, List.of(REV))));
    }

    @Test void twoThousandReadsAreFrozenAndExistingPinDoesNotIncludeTheNextReadOrAnyWrite() throws Exception {
        var tools = new ArrayList<McpToolProjection>();
        for (int i = 0; i < 2000; i++) tools.add(tool("order" + i,"READ"));
        tools.add(write);
        when(employees.assistantDirectory("shop")).thenReturn(Optional.of(
                new EmployeeOperationService.AssistantDirectory(access, 9L, List.copyOf(tools), false)));
        var frozen = resolve(Map.of("projectCode","shop","mode","ALL","follow","READ")).scope().execution();
        assertEquals(2000,frozen.pins().size());
        assertFalse(frozen.pins().containsKey(WRITE));
        var firstKey = "CAPABILITY:shop:order0";
        var retained = new Access(3L,"shop","商城",true,0L,null,Map.of(firstKey,9));
        assertTrue(frozen.permits("shop",firstKey,true,List.of(),interfaces.version(retained,10L,tools.get(0))));
        var added = tool("newQuery","READ");
        assertFalse(frozen.permits("shop","CAPABILITY:shop:newQuery",true,List.of(),interfaces.version(access,10L,added)));
        assertFalse(frozen.permits("shop",firstKey,true,List.of(),interfaces.version(access,11L,tools.get(0))));
    }

    @Test void ownershipIsOnlyAnInputToPublicationAndWriteRequiresThatExactExplicitContract() throws Exception {
        Map<String, Object> rule = new LinkedHashMap<>(Map.of("projectCode", "shop", "mode", "CUSTOM",
                "modules", Map.of(MODULE, "ALL"), "include", List.of(WRITE)));
        var old = resolve(rule);
        assertEquals(Set.of(READ, PAGE, ACTION), old.scope().pins().keySet());
        assertEquals(List.of(WRITE), old.review().removed());
        assertTrue(old.review().writes().isEmpty());
        rule.put("writes", Map.of(WRITE, interfaces.version(access, 9L, write)));
        var reviewed = resolve(rule);
        assertEquals(Set.of(READ, WRITE, PAGE, ACTION), reviewed.scope().pins().keySet());
        assertEquals(1, reviewed.review().writes().size());
        assertNotEquals(old.review().digest(), reviewed.review().digest());
        reset(modules);
        var frozen = resolve(reviewed.scope());
        assertEquals(reviewed.scope(), frozen.scope());
        verifyNoInteractions(modules);
        when(employees.assistantDirectory("shop")).thenReturn(Optional.of(
                new EmployeeOperationService.AssistantDirectory(access, 10L, List.of(read, write), true)));
        var changed = resolve(reviewed.scope());
        assertEquals(Set.of(PAGE, ACTION), changed.scope().pins().keySet());
        assertTrue(changed.review().writes().isEmpty());
    }

    @Test void oldClassificationOrCheckpointCannotBePublishedEvenWithFormalRulesOrPins() {
        for (String key : List.of("group:3", "module:orders")) {
            var mixed = Map.of("projectCode", "shop", "mode", "CUSTOM", "follow", "ALL",
                    "modules", Map.of(MODULE, "READ", key, "ALL"));
            assertEquals(400, assertThrows(ResponseStatusException.class, () -> resolve(mixed)).getStatusCode().value());
            var pinned = new java.util.HashMap<String, Object>(mixed);
            pinned.put("pins", Map.of());
            assertEquals(400, assertThrows(ResponseStatusException.class,
                    () -> resolve(pinned)).getStatusCode().value());
        }
    }

    @Test void emptySnapshotCannotBecomeProjectAllAndMissingCatalogCannotProduceNewGrants() throws Exception {
        var fixed = new AgentCapabilityScope("shop", "ALL", "ALL", Map.of(), Set.of(), Set.of()).withPins(Map.of());
        assertTrue(resolve(fixed).scope().pins().isEmpty());
        when(employees.assistantDirectory("shop")).thenReturn(Optional.empty());
        assertTrue(resolve(fixed.withPins(null)).scope().pins().isEmpty());
        when(employees.assistantDirectory("shop")).thenReturn(Optional.of(
                new EmployeeOperationService.AssistantDirectory(
                        new Access(4L, "shop", "商城", true, 0L), 10L, List.of(read), true)));
        assertThrows(ResponseStatusException.class, () -> resolve(fixed.withPins(null)));
    }

    @Test void exclusionsAndReadRulesKeepTheirMeaningAndFailClosedWhenUnavailable() throws Exception {
        var readOnly = new AgentCapabilityScope("shop", "CUSTOM", "ALL", Map.of(MODULE, "READ"),
                Set.of(), Set.of(READ));
        assertEquals(Set.of(PAGE), resolve(readOnly).scope().pins().keySet());
        when(modules.index(3L, "shop", false, Set.of(MODULE))).thenReturn(
                new AgentCapabilityModulePort.Index(Map.of(), Map.of(), false));
        assertThrows(ResponseStatusException.class, () -> resolve(readOnly));
        when(modules.index(3L, "shop", false, Set.of(MODULE))).thenThrow(new IllegalStateException());
        assertEquals(503, assertThrows(ResponseStatusException.class, () -> resolve(readOnly)).getStatusCode().value());
    }

    @Test void independentPublicationRequiresAnExplicitV2ScopeWithoutOwnerAccess() {
        String config = """
                {"businessDiscovery":{"systems":[{"projectId":3,"projectCode":"shop","scope":{
                   "projectCode":"shop","mode":"ALL","follow":"READ"}}]}}
                """;
        for (var raw : List.of(config, config.replace("\"systems\"", "\"sourceVersion\":2,\"ownerEnabled\":true,\"systems\""))) {
            var context = Map.of("agentId", "bot", "revision", REV, "base", Map.of("agentId", "bot", "id", 4L,
                    "status", "DRAFT", "toolCatalogMode", "PROJECT_CAPABILITIES", "configJson", raw));
            assertEquals(400, assertThrows(ResponseStatusException.class,
                    () -> publication.resolve(null, null, "bot", 4L, REV, context)).getStatusCode().value());
        }
    }

    private AgentBusinessPublication.Selection resolve(Object scope) throws Exception {
        var jsonConfig = json.writeValueAsString(Map.of("businessDiscovery", Map.of("scope", scope, "pages", true, "actions", true)));
        return publication.resolve(3L, "shop", "bot", 4L, REV, Map.of("projectId", 3L, "projectCode", "shop",
                "agentId", "bot", "revision", REV, "base", Map.of("agentId", "bot", "id", 4L, "status", "DRAFT",
                        "toolCatalogMode", "PROJECT_CAPABILITIES", "configJson", jsonConfig)));
    }

    private static McpToolProjection tool(String name, String risk) {
        return new McpToolProjection(name, name, "{}", McpPublicationItemKind.CAPABILITY,
                "shop:" + name, null, risk, "c".repeat(64), risk, 1);
    }
}

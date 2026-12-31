package com.enterprise.ai.control.aiassist;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ControlProjectAgentProvisioningServiceTest {
    private final CapabilityProjectOnboardingClient projects = mock(CapabilityProjectOnboardingClient.class);
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final ControlModelCatalogClient models = mock(ControlModelCatalogClient.class);
    private final ControlProjectAgentProvisioningDraftGateway gateway = mock(ControlProjectAgentProvisioningDraftGateway.class);
    private final ControlProjectAgentProvisioningDraftGateway.Drafts drafts = mock(ControlProjectAgentProvisioningDraftGateway.Drafts.class);
    private final ControlProjectAgentProvisioningService service = new ControlProjectAgentProvisioningService(
            projects, runtime, models, gateway, new com.fasterxml.jackson.databind.ObjectMapper());
    @BeforeEach void setUp() {
        when(projects.getOnboardingProjectById(7L)).thenReturn(Map.of("id", 7L, "projectCode", "orders", "name", "Orders"));
        when(gateway.open(7L, "orders")).thenReturn(drafts);
        when(models.list(null, "LLM", null)).thenReturn(ResponseEntity.ok(Map.of("data", List.of(Map.of("id", "model-1", "status", "ACTIVE")))));
        when(runtime.listAgents(7L, "orders")).thenReturn(ResponseEntity.ok(List.of(Map.of(
                "id", "agent-1", "projectId", 7L, "projectCode", "orders", "keySlug", "orders-page-copilot"))));
    }
    @Test void newAssistantDefaultsToTheCheapestPricedActiveModel() {
        when(models.list(null, "LLM", null)).thenReturn(ResponseEntity.ok(Map.of("data", List.of(
                Map.of("id", "pro", "status", "ACTIVE"), Map.of("id", "flash", "status", "ACTIVE"),
                Map.of("id", "off", "status", "DISABLED"), Map.of("id", "unpriced", "status", "ACTIVE")))));
        assertEquals("pro", service.resolveSupervisorModelInstanceId(null));
        when(models.prices()).thenReturn(ResponseEntity.ok(Map.of("data", List.of(
                Map.of("modelInstanceId", "pro", "inputPricePerMillion", 4, "outputPricePerMillion", 16),
                Map.of("modelInstanceId", "flash", "inputPricePerMillion", "1", "outputPricePerMillion", "2"),
                Map.of("modelInstanceId", "off", "inputPricePerMillion", 0, "outputPricePerMillion", 0)))));
        assertEquals("flash", service.resolveSupervisorModelInstanceId(null));
        assertEquals("pro", service.resolveSupervisorModelInstanceId("pro"));
    }
    @Test void initialChatDoesNotPinAnyBusinessResourcesOrAlterAnExistingAssistant() {
        String revision = "a".repeat(64);
        String saved = "b".repeat(64);
        var active = Map.<String, Object>of("id", 20L, "agentId", "agent-1", "status", "ACTIVE");
        when(drafts.context("agent-1")).thenReturn(context(null, revision), context(active, saved));
        when(drafts.save(eq("agent-1"), eq(revision), anyMap())).thenReturn(context(Map.of("id", 20L), saved));
        when(drafts.publish("agent-1", saved, 20L)).thenReturn(context(active, saved));
        for (int i = 0; i < 2; i++) {
            assertEquals(active, service.provision(7L, Map.of("embeddedChatOnly", true)).get("supervisorConfig"));
        }
        verify(drafts).save(eq("agent-1"), eq(revision), argThat(body ->
                "ALLOW_LIST".equals(body.get("toolCatalogMode"))
                        && !body.containsKey("tools") && !body.get("configJson").toString().contains("businessDiscovery")));
        verify(drafts, times(2)).context("agent-1");
        verify(drafts).publish("agent-1", saved, 20L);
        verifyNoMoreInteractions(drafts);
    }
    @Test void existingUnpublishedDraftCannotBeOverwrittenOrPublishedByProvisioning() {
        when(drafts.context("agent-1")).thenReturn(context(Map.of("id", 21L, "status", "DRAFT"), "a".repeat(64)));
        when(drafts.versions("agent-1")).thenReturn(Map.of("versions", List.of()));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.provision(7L, Map.of())).getMessage().contains("unpublished draft"));
        verify(drafts).context("agent-1"); verify(drafts).versions("agent-1"); verifyNoMoreInteractions(drafts);
    }
    @Test void activeConfigIsReusedEvenWhenAnotherDraftExists() {
        var active = Map.<String, Object>of("id", 20L, "agentId", "agent-1", "status", "ACTIVE", "systemPrompt", "custom");
        when(drafts.context("agent-1")).thenReturn(context(Map.of("id", 21L, "status", "DRAFT"), "a".repeat(64)));
        when(drafts.versions("agent-1")).thenReturn(Map.of("versions", List.of(active)));
        assertEquals(active, service.provision(7L, Map.of()).get("supervisorConfig"));
        verify(drafts).context("agent-1"); verify(drafts).versions("agent-1"); verifyNoMoreInteractions(drafts);
    }
    @Test void provisioningReportsAnEmptyPublishedScopeWithoutExpandingItOrOverwritingOldRules() {
        String scope = "{\"businessDiscovery\":{\"scope\":{\"projectCode\":\"orders\",\"mode\":\"ALL\",\"pins\":%s}}}";
        String pin = "{\"PAGE:orders\":[\"" + "a".repeat(64) + "\"]}";
        var cases = Map.of("{}", "EMPTY", "invalid", "UNKNOWN", "null", "UNKNOWN",
                scope.formatted("{}"), "EMPTY", scope.formatted(pin), "PINNED",
                scope.formatted(pin).replace("\"orders\"", "\"other\""), "UNKNOWN",
                scope.formatted("{\"PAGE:orders\":[\"v1\"]}"), "UNKNOWN",
                scope.formatted(pin).replace("\"scope\"", "\"sourceVersion\":2,\"ownerEnabled\":false,\"scope\""), "EMPTY");
        for (var entry : cases.entrySet()) {
            var active = Map.<String, Object>of("id", 20L, "agentId", "agent-1", "status", "ACTIVE",
                    "toolCatalogMode", "PROJECT_CAPABILITIES", "configJson", entry.getKey());
            when(drafts.context("agent-1")).thenReturn(context(active, "a".repeat(64)));
            var result = service.provision(7L, Map.of());
            assertEquals(entry.getValue(), result.get("businessScopeStatus"));
            assertEquals("EMPTY".equals(entry.getValue()), result.containsKey("businessScopeNotice"));
            if ("EMPTY".equals(entry.getValue())) {
                assertEquals(0, result.get("businessScopeSize"));
                String notice = result.get("businessScopeNotice").toString();
                assertTrue(notice.contains("内部应用工具"));
                assertTrue(notice.contains("允许内部应用使用"));
                assertTrue(notice.contains("授权本系统助手"));
                assertTrue(notice.contains("按当前目录重新选择"));
            }
            assertEquals(active, result.get("supervisorConfig"));
        }
        verify(drafts, times(cases.size())).context("agent-1");
        verifyNoMoreInteractions(drafts);
    }
    @Test void concurrentEditConflictCannotRefreshRevisionAndRetryInitialization() {
        when(drafts.context("agent-1")).thenReturn(context(null, "a".repeat(64)));
        when(drafts.save(eq("agent-1"), eq("a".repeat(64)), anyMap())).thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT));
        assertThrows(ResponseStatusException.class, () -> service.provision(7L, Map.of()));
        verify(drafts, times(1)).context("agent-1"); verify(drafts, times(1)).save(eq("agent-1"), eq("a".repeat(64)), anyMap());
        verifyNoMoreInteractions(drafts);
    }
    @Test void deniedIdentityCannotCreateAgentOrReadModelCatalog() {
        when(gateway.open(7L, "orders")).thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN));
        assertThrows(ResponseStatusException.class, () -> service.provision(7L, Map.of())); verifyNoInteractions(runtime, models);
    }
    @Test void wrongProjectFromCapabilityCannotReachRuntime() {
        when(projects.getOnboardingProjectById(7L)).thenReturn(Map.of("id", 8L, "projectCode", "orders"));
        assertThrows(ResponseStatusException.class, () -> service.provision(7L, Map.of())); verifyNoInteractions(runtime, models, gateway);
    }
    @Test void foreignAgentInRuntimeListCannotReachDrafts() {
        when(runtime.listAgents(7L, "orders")).thenReturn(ResponseEntity.ok(List.of(Map.of(
                "id", "agent-foreign", "projectId", 8L, "projectCode", "billing", "keySlug", "orders-page-copilot"))));
        assertThrows(ResponseStatusException.class, () -> service.provision(7L, Map.of())); verifyNoInteractions(drafts);
    }
    private Map<String, Object> context(Object base, String revision) {
        var result = new java.util.LinkedHashMap<String, Object>(); result.put("base", base); result.put("revision", revision); return result;
    }
}

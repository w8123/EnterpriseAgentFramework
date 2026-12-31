package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigDraftRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftEditCommand;
import com.enterprise.ai.runtime.agent.RuntimeSdkAgentRegistrationService.Batch;
import com.enterprise.ai.runtime.agent.RuntimeSdkAgentRegistrationService.Definition;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketExecution;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeSdkAgentRegistrationServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RuntimeAgentMapper agents = mock(RuntimeAgentMapper.class);
    private final RuntimeAgentConfigService configs = mock(RuntimeAgentConfigService.class);
    private final RuntimeSdkAgentRegistrationService service = new RuntimeSdkAgentRegistrationService(agents, configs, json);

    private RuntimeAgentEntity registerOwner() {
        var agent = new RuntimeAgentEntity();
        agent.setId("a7");
        agent.setDefinitionAuthority("SDK");
        agent.setProjectId(7L);
        agent.setProjectCode("orders");
        agent.setSourceCode("buy");
        when(agents.lockByKeySlug("sdk-7-buy")).thenReturn(agent);
        return agent;
    }

    private static Batch declaration(Map<String, Object> sources, List<Map<String, Object>> market) {
        return new Batch(7L, List.of(new Definition("buy", 1L, "Buy", "", "Help", "model", "main",
                null, List.of(), List.of(), List.of(), null, sources, market)));
    }

    private AgentConfigDraftRequest draft() {
        var request = ArgumentCaptor.forClass(AgentConfigDraftRequest.class);
        verify(configs).writeDraft(eq("a7"), request.capture());
        return request.getValue();
    }

    private static Map<String, Object> write(String ref) {
        return Map.of("projectId", 8, "projectCode", "erp", "sourceKind", "CAPABILITY", "sourceRef", ref);
    }

    private static List<Map<String, Object>> market(int revision) {
        return List.of(Map.of("connectionId", 11, "connectionRevision", revision,
                "operationId", 14, "sourceRevision", "a".repeat(64)));
    }

    @Test void stagesProjectAndMarketTogetherWithoutImplicitOwnerAccess() throws Exception {
        registerOwner();
        var systems = List.of(Map.of("projectId", 8, "projectCode", "erp",
                "scope", Map.of("projectCode", "erp", "mode", "ALL", "follow", "READ")));
        var sources = Map.<String, Object>of("sourceVersion", 2, "systems", systems, "writeRequests", List.of(write("erp.buy")));
        var batch = json.readValue(json.writeValueAsBytes(declaration(sources, market(1))), Batch.class);
        assertEquals("CREATED", service.sync("orders", batch).get(0).status());
        var request = draft();
        assertEquals("PROJECT_CAPABILITIES", request.toolCatalogMode());
        var config = json.readTree(request.configJson());
        assertEquals("false", config.at("/businessDiscovery/ownerEnabled").asText());
        assertEquals(json.valueToTree(systems), config.at("/businessDiscovery/systems"));
        assertEquals("erp.buy", config.at("/businessDiscovery/writeRequests/0/sourceRef").asText());
        assertEquals(json.valueToTree(market(1)), config.path("marketTools"));
        assertEquals("UNCHANGED", service.sync("orders", declaration(sources, market(1))).get(0).status());
        assertThrows(RuntimeAgentConfigConflictException.class,
                () -> service.sync("orders", declaration(sources, market(2))));
        assertThrows(RuntimeAgentConfigConflictException.class, () -> service.sync("orders", declaration(
                Map.of("sourceVersion", 2, "systems", systems, "writeRequests", List.of(write("erp.update"))), market(1))));
    }

    @Test void writeOnlyStillRequiresProjectMode() {
        registerOwner();
        service.sync("orders", declaration(Map.of("sourceVersion", 2, "writeRequests", List.of(write("erp.buy"))), null));
        assertEquals("PROJECT_CAPABILITIES", draft().toolCatalogMode());
    }

    @Test void persistedSdkDraftRequiresReviewAndRechecksControlledMarketBeforeActivation() throws Exception {
        try (var db = new RuntimeQueryTestDatabase(List.of("runtime_agent", "runtime_agent_config_version",
                "runtime_agent_workflow_tool", "runtime_agent_skill_binding", "runtime_agent_remote_agent_binding"),
                RuntimeAgentMapper.class, RuntimeAgentConfigVersionMapper.class, RuntimeAgentWorkflowToolMapper.class,
                RuntimeAgentSkillBindingMapper.class, RuntimeAgentRemoteBindingMapper.class)) {
            var mapper = new ObjectMapper().findAndRegisterModules();
            var owners = db.mapper(RuntimeAgentMapper.class);
            var configService = new RuntimeAgentConfigService(db.mapper(RuntimeAgentConfigVersionMapper.class),
                    db.mapper(RuntimeAgentWorkflowToolMapper.class), db.mapper(RuntimeAgentSkillBindingMapper.class),
                    db.mapper(RuntimeAgentRemoteBindingMapper.class), owners, mock(RuntimeWorkflowToolCatalogQuery.class), mapper);
            configService.setDraftRevision(new RuntimeAgentDraftRevision(mapper, "fixture-revision-key-at-least-32-bytes"));
            var connections = mock(RuntimeMarketExecution.class);
            ReflectionTestUtils.setField(configService, "market", connections);
            var registry = new RuntimeSdkAgentRegistrationService(owners, configService, mapper);
            var sources = Map.<String, Object>of("sourceVersion", 2, "systems", List.of(Map.of(
                    "projectId", 8, "projectCode", "erp", "scope", Map.of("projectCode", "erp", "mode", "ALL", "follow", "READ"))),
                    "writeRequests", List.of(write("erp.buy")));
            var receipt = registry.sync("orders", declaration(sources, market(1))).get(0);
            var agent = receipt.agentId();
            var pin = new MarketBinding(11, 1, 14, "a".repeat(64));
            verify(connections).requireAgent(agent, pin, true);
            var draft = configService.readEditableDraft(new AgentDraftEditCommand(agent, 7L, "orders", null, null, null));
            var version = draft.base().id();
            assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.orders(configService, agent).projectPublish(version, "unreviewed"));
            var system = AgentBusinessSystem.read(mapper.valueToTree(sources)).get(0);
            var frozen = system.scope().withPins(Map.of("CAPABILITY:erp.stock", List.of("b".repeat(64))));
            var approved = new AgentDraftApprovedPublishCommand(agent, 7L, "orders", draft.revision(), version,
                    Map.of(), null, List.of(new AgentBusinessSystem(8, "erp", frozen)));
            when(connections.requireAgent(agent, pin, true)).thenThrow(new IllegalArgumentException("revoked"));
            assertThrows(IllegalArgumentException.class, () -> configService.publishApprovedDraft(approved, "reviewer"));
            assertTrue(configService.resolveActive(agent).isEmpty());
            reset(connections);
            var published = configService.publishApprovedDraft(approved, "reviewer").active();
            verify(connections, atLeastOnce()).requireAgent(agent, pin, true);
            assertEquals("ACTIVE", published.status());
            assertEquals("PROJECT_CAPABILITIES", published.toolCatalogMode());
            var config = mapper.readTree(published.configJson());
            assertEquals("b".repeat(64), config.at("/businessDiscovery/systems/0/scope/pins/CAPABILITY:erp.stock/0").asText());
            assertEquals("erp.buy", config.at("/businessDiscovery/writeRequests/0/sourceRef").asText());
        }
    }

    @Test void marketAloneDoesNotDiscoverTheOwnerCatalog() {
        registerOwner();
        service.sync("orders", declaration(null, market(1)));
        assertEquals("ALLOW_LIST", draft().toolCatalogMode());
    }

    @Test void omittedAndEmptyDependenciesHaveOneCanonicalDigest() {
        registerOwner();
        assertEquals("CREATED", service.sync("orders", declaration(null, null)).get(0).status());
        assertEquals("UNCHANGED", service.sync("orders", declaration(Map.of(), List.of())).get(0).status());
        assertEquals("UNCHANGED", service.sync("orders", declaration(Map.of("sourceVersion", 2,
                "ownerEnabled", false, "systems", List.of(), "writeRequests", List.of()), null)).get(0).status());
        verify(configs, times(1)).writeDraft(eq("a7"), any());
    }

    @Test void rejectsInjectedPinsPermissionsAndMarketParametersBeforeReservation() {
        var scope = Map.of("projectCode", "erp", "mode", "ALL", "follow", "READ", "pins", Map.of());
        var systems = List.of(Map.of("projectId", 8, "projectCode", "erp", "scope", scope));
        assertThrows(IllegalArgumentException.class, () -> service.sync("orders",
                declaration(Map.of("sourceVersion", 2, "systems", systems), null)));
        assertThrows(IllegalArgumentException.class, () -> service.sync("orders",
                declaration(Map.of("sourceVersion", 2, "writeGrants", List.of(write("erp.buy"))), null)));
        assertThrows(IllegalArgumentException.class, () -> service.sync("orders",
                declaration(Map.of("writeRequests", List.of(write("erp.buy"))), null)));
        assertThrows(IllegalArgumentException.class, () -> service.sync("orders",
                declaration(null, List.of(Map.of("connectionId", 11, "connectionRevision", 1, "operationId", 14,
                        "sourceRevision", "a".repeat(64), "fixedAgentParams", Map.of("query", "secret"))))));
        verifyNoInteractions(agents, configs);
    }
}

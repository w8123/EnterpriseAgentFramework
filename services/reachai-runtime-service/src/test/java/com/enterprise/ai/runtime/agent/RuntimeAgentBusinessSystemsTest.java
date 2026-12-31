package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionReader;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogReader;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowPublishedVersionView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeAgentBusinessSystemsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final WorkflowExecutionIdentity employee = WorkflowExecutionIdentity.personalAgent("platform-user:42", "bot", 3L);
    private final AgentBusinessSystem erp = source(1, "ERP");
    private final AgentBusinessSystem wms = source(2, "WMS");

    private AgentBusinessSystem source(long id, String code) {
        return new AgentBusinessSystem(id, code, new AgentCapabilityScope(code, "CUSTOM", "READ",
                Map.of("project-module:m_read", "READ"), Set.of("CAPABILITY:query"), Set.of("HTTP_API:private")));
    }

    private AgentBusinessSystem pin(AgentBusinessSystem source) {
        return new AgentBusinessSystem(source.projectId(), source.projectCode(), source.scope().withPins(
                Map.of("CAPABILITY:query", List.of((source == erp ? "a" : "b").repeat(64)))));
    }

    private RuntimeAgentConfigVersionEntity draft(AgentBusinessSystem... systems) throws Exception {
        var row = new RuntimeAgentConfigVersionEntity();
        row.setToolCatalogMode("PROJECT_CAPABILITIES");
        row.setConfigJson(json.writeValueAsString(Map.of("businessDiscovery", Map.of("sourceVersion", 2, "ownerEnabled", false, "systems", systems))));
        return row;
    }

    @Test void draftCannotMintPinsMixProjectCredentialsOrExposeEditedOperations() throws Exception {
        var owner = new RuntimeAgentEntity();
        owner.setId("bot");
        var row = draft(erp, wms);
        var invalidVersion = draft(erp);
        invalidVersion.setConfigJson(json.writeValueAsString(Map.of("businessDiscovery", Map.of("systems", List.of(erp)))));
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentBusinessSystems.draft(owner, invalidVersion, false));
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentBusinessSystems.draft(owner, invalidVersion, true));
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentBusinessSystems.pin(owner, invalidVersion, List.of(pin(erp)), true));
        RuntimeAgentBusinessSystems.draft(owner, row, false);
        RuntimeAgentConfigValidator.validateConfigJson(json, row.getConfigJson());
        assertThrows(RuntimeAgentDraftConflictException.class, () -> RuntimeAgentBusinessSystems.pin(owner, row,
                List.of(pin(wms), pin(erp)), true));
        assertThrows(RuntimeAgentDraftConflictException.class, () -> RuntimeAgentBusinessSystems.pin(owner, row,
                List.of(pin(erp)), true));
        assertThrows(IllegalArgumentException.class, () -> new AgentBusinessSystem(1L, "ERP",
                erp.scope().withPins(Map.of("HTTP_API:private", List.of("a".repeat(64))))));
        assertTrue(RuntimeAgentBusinessSystems.pin(owner, row, List.of(pin(erp), pin(wms)), true));
        assertEquals(List.of(pin(erp), pin(wms)), AgentBusinessSystem.read(json.readTree(row.getConfigJson()).path("businessDiscovery")));
        assertEquals(List.of(new RuntimeAgentView.MountedSystem(1, "ERP"), new RuntimeAgentView.MountedSystem(2, "WMS")),
                RuntimeAgentBusinessSystems.summary(row));
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentBusinessSystems.draft(owner, row, false));
        RuntimeAgentBusinessSystems.draft(owner, row, true);
        assertFalse(row.getConfigJson().contains("pins"));
        var invalid = draft(erp);
        invalid.setConfigJson(json.writeValueAsString(Map.of("businessDiscovery",
                Map.of("sourceVersion", 2, "ownerEnabled", true, "systems", List.of(erp)))));
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentBusinessSystems.draft(owner, invalid, false));
        owner.setProjectId(1L);
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentBusinessSystems.draft(owner, row, false));
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentBusinessSystems.mounted(draft(erp, erp).getConfigJson()));
        assertThrows(IllegalArgumentException.class, () -> new AgentBusinessSystem(1L, "ERP", wms.scope()));
        assertThrows(IllegalArgumentException.class, () -> new AgentBusinessSystem(1L, "ERP",
                new AgentCapabilityScope("ERP", "ALL", "ALL", Map.of(), Set.of(), Set.of())));
    }

    @Test void v2OwnerAndLinkedPinsAreIndependentAndBoundToAnActiveEmployeeSession() throws Exception {
        var owner = new RuntimeAgentEntity();
        owner.setId("bot");
        owner.setProjectId(1L);
        owner.setProjectCode("ERP");
        owner.setDefinitionAuthority("SDK");
        var row = draft(wms);
        var settings = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(row.getConfigJson()).get("businessDiscovery");
        settings.put("ownerEnabled", true).put("pages", true).put("actions", true);
        settings.set("scope", json.valueToTree(erp.scope()));
        row.setConfigJson(json.writeValueAsString(Map.of("businessDiscovery",settings)));
        RuntimeAgentConfigValidator.validateConfigJson(json, row.getConfigJson());
        RuntimeAgentBusinessSystems.draft(owner, row, false);
        assertThrows(RuntimeAgentDraftConflictException.class, () -> RuntimeAgentBusinessSystems.pin(owner, row, List.of(), true));
        assertTrue(RuntimeAgentBusinessSystems.pin(owner, row, List.of(pin(wms)), true));
        RuntimeAgentConfigValidator.pinBusinessScope(json, row, "ERP", pin(erp).scope());
        var pinned = json.readTree(row.getConfigJson()).path("businessDiscovery");
        assertEquals(pin(erp).scope(), AgentCapabilityScope.parse(pinned.path("scope")));
        assertEquals(List.of(pin(wms)), AgentBusinessSystem.read(pinned));
        assertTrue(pinned.get("pages").asBoolean());
        var active = new RuntimeAgentExecutionView("bot", 1L, "ERP", "bot","助手", null, null, null,
                true, 3L, null, null, "SDK");
        var ctx = new RuntimeAgentExecutionContext(active, context(row.getConfigJson(), "{}").config(),
                List.of(), List.of(), List.of(), List.of(), null);
        assertTrue(RuntimeAgentBusinessSystems.permitted(ctx, WorkflowExecutionIdentity.fromEmbedSession("default",1L,"ERP","u")));
        assertTrue(RuntimeAgentBusinessSystems.permitted(ctx, WorkflowExecutionIdentity.fromEmbedSession("default",null,null,"u")));
        assertFalse(RuntimeAgentBusinessSystems.permitted(ctx, WorkflowExecutionIdentity.fromEmbedSession("default",2L,"WMS","u")));
        assertFalse(RuntimeAgentBusinessSystems.permitted(ctx, employee));
        assertFalse(RuntimeAgentBusinessSystems.permitted(ctx, WorkflowExecutionIdentity.untrustedDebug()));
        assertFalse(RuntimeAgentBusinessSystems.permitted(ctx, WorkflowExecutionIdentity.fromAgent("default", 1L, "ERP", "u")));
        assertFalse(RuntimeAgentBusinessSystems.permitted(ctx, null));
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentBusinessSystems.draft(owner, row, false));
        RuntimeAgentBusinessSystems.draft(owner, row, true);
        assertNull(AgentBusinessSystem.read(json.readTree(row.getConfigJson()).get("businessDiscovery")).get(0).scope().pins());
        owner.setProjectId(2L);
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentBusinessSystems.draft(owner, row, true));
        settings.remove("sourceVersion");
        assertThrows(IllegalArgumentException.class, () -> AgentBusinessSystem.read(settings));
    }

    @Test void writeOnlyDeclarationsDoNotCreateReadAccessAndCannotClaimApproval() throws Exception {
        var settings = json.createObjectNode().put("sourceVersion",2).put("ownerEnabled",false);
        var item = settings.putArray("writeRequests").addObject().put("projectId",2)
                .put("projectCode","WMS").put("sourceKind","HTTP_API").put("sourceRef","create");
        var row = draft();
        row.setConfigJson(json.writeValueAsString(Map.of("businessDiscovery",settings)));
        var owner = new RuntimeAgentEntity();
        owner.setId("bot");
        RuntimeAgentConfigValidator.validateConfigJson(json,row.getConfigJson());
        RuntimeAgentBusinessSystems.draft(owner,row,false);
        assertFalse(RuntimeAgentBusinessSystems.mounted(row.getConfigJson()));
        assertFalse(RuntimeAgentBusinessSystems.ownerEnabled(row.getConfigJson()));
        assertTrue(RuntimeAgentBusinessSystems.requiresControlledMarket(row.getConfigJson()));
        assertTrue(AgentBusinessSystem.read(settings).isEmpty());
        assertEquals(1,AgentBusinessSystem.writeRequests(settings).size());
        String graph = "{\"nodes\":[{\"type\":\"ANSWER\",\"id\":\"answer\"}]}";
        var personal = context(row.getConfigJson(), graph);
        assertTrue(RuntimeAgentBusinessSystems.permitted(personal, employee));
        assertFalse(RuntimeAgentBusinessSystems.permitted(personal, null));
        assertFalse(RuntimeAgentBusinessSystems.permitted(context(row.getConfigJson(),
                graph.replace("ANSWER", "HTTP_REQUEST")), employee));
        var active = new RuntimeAgentExecutionView("bot", 1L, "ERP", "bot", "助手", null, null, null,
                true, 3L, null, null, "STUDIO");
        var ctx = new RuntimeAgentExecutionContext(active, personal.config(),
                List.of(), List.of(), List.of(), List.of(), null);
        assertTrue(RuntimeAgentBusinessSystems.permitted(ctx, WorkflowExecutionIdentity.fromEmbedSession("default", 1L, "ERP", "u")));
        assertFalse(RuntimeAgentBusinessSystems.permitted(ctx, WorkflowExecutionIdentity.fromAgent("default", 1L, "ERP", "u")));
        assertFalse(RuntimeAgentBusinessSystems.permitted(ctx, WorkflowExecutionIdentity.untrustedDebug()));
        owner.setProjectId(1L);
        owner.setProjectCode("ERP");
        RuntimeAgentBusinessSystems.draft(owner,row,false);
        assertFalse(RuntimeAgentBusinessSystems.pin(owner,row,List.of(),true));
        item.put("approved",true);
        assertThrows(IllegalArgumentException.class,()->AgentBusinessSystem.writeRequests(settings));
        item.remove("approved");
        item.put("sourceKind","PAGE");
        assertThrows(IllegalArgumentException.class,()->AgentBusinessSystem.writeRequests(settings));
        item.put("sourceKind","CAPABILITY");
        settings.withArray("writeRequests").add(item.deepCopy());
        assertThrows(IllegalArgumentException.class,()->AgentBusinessSystem.writeRequests(settings));
        settings.remove("sourceVersion");
        assertThrows(IllegalArgumentException.class,()->AgentBusinessSystem.writeRequests(settings));
    }

    @Test void projectMarketDoesNotEnableOtherOutboundFlowsOrPluginsWithoutAnyLinkedProject() {
        var owner = new RuntimeAgentExecutionView("bot", 1L, "ERP", "bot", "助手", null, null, null,
                true, 3L, null, null, "STUDIO");
        var identity = WorkflowExecutionIdentity.fromEmbedSession("default", 1L, "ERP", "u");
        var config = "{\"marketTools\":[{}]}";
        var local = "{\"nodes\":[{\"type\":\"ANSWER\",\"id\":\"answer\"}]}";
        java.util.function.Predicate<RuntimeAgentExecutionContext> allowed = ctx ->
                RuntimeAgentBusinessSystems.permitted(new RuntimeAgentExecutionContext(owner, ctx.config(), ctx.tools(),
                        List.of(), List.of(), ctx.resolvedTargets(), null), identity);
        assertTrue(allowed.test(context(config, local)));
        assertFalse(allowed.test(context(config, local.replace("ANSWER", "HTTP_REQUEST"))));
        assertFalse(allowed.test(context("{\"marketTools\":[{}],\"pluginBindings\":[{}]}", local)));
    }

    @Test void onlyLivePersonalRootMayUseFrozenReadsAndAProvenLocalReadOnlyFlow() throws Exception {
        var config = draft(pin(erp), pin(wms)).getConfigJson();
        String graph = json.writeValueAsString(Map.of("nodes", List.of(Map.of("type", "ANSWER", "id", "reply"))));
        var application = context(config, graph);
        assertTrue(RuntimeAgentBusinessSystems.permitted(application, employee));
        assertFalse(RuntimeAgentBusinessSystems.permitted(application, null));
        assertFalse(RuntimeAgentBusinessSystems.permitted(application, WorkflowExecutionIdentity.fromAgent("default", null, null, employee.userId())));
        assertFalse(RuntimeAgentBusinessSystems.permitted(application, WorkflowExecutionIdentity.personalAgent(employee.userId(), "bot", 2L)));
        assertFalse(RuntimeAgentBusinessSystems.permitted(application, employee.forWorkflow("other", 8L)));
        assertFalse(RuntimeAgentBusinessSystems.permitted(context(draft(erp).getConfigJson(), graph), employee));
        assertFalse(RuntimeAgentBusinessSystems.permitted(context(config, graph.replace("ANSWER", "HTTP_REQUEST")), employee));
        var root = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(config);
        root.putObject("middleware").put("afterModelCapability", "postResults");
        assertFalse(RuntimeAgentBusinessSystems.permitted(context(root.toString(), graph), employee));
        root.remove("middleware");
        root.putObject("sandbox").put("enabled", true);
        assertFalse(RuntimeAgentBusinessSystems.permitted(context(root.toString(), graph), employee));
    }

    @Test void pinnedChildrenAreInspectedForCatalogAndExecutionWithoutTreatingEveryChildAsBusinessData() throws Exception {
        var workflows = mock(RuntimeWorkflowDefinitionMapper.class);
        var versions = mock(RuntimeWorkflowVersionMapper.class);
        var parent = new RuntimeWorkflowDefinitionEntity();
        parent.setId("local");
        parent.setStatus("ACTIVE");
        var pin = new RuntimeWorkflowVersionEntity();
        pin.setId(9L);
        pin.setWorkflowId("local");
        pin.setStatus("ACTIVE");
        pin.setGraphSpecSnapshotJson("""
                {"nodes":[{"id":"call","type":"SUB_WORKFLOW","config":{"workflowId":"child","versionId":21}}]}
                """);
        var child = new RuntimeWorkflowVersionEntity();
        child.setId(21L);
        child.setWorkflowId("child");
        child.setStatus("RETIRED");
        child.setSnapshotJson(json.writeValueAsString(Map.of("id", "child", "defaultModelInstanceId", "")));
        child.setGraphSpecSnapshotJson("""
                {"nodes":[{"type":"ANSWER","id":"reply"}]}
                """);
        when(workflows.selectBatchIds(List.of("local"))).thenReturn(List.of(parent));
        when(versions.selectBatchIds(List.of(9L))).thenReturn(List.of(pin));
        when(versions.selectBatchIds(List.of(21L))).thenReturn(List.of(child));
        var catalog = new RuntimeWorkflowToolCatalogReader(workflows, versions, json);
        var reader = new RuntimeWorkflowExecutionReader(workflows, versions);
        var ref = new RuntimeWorkflowToolCatalogQuery.Reference("local", 9L);
        assertFalse(catalog.pinned(List.of(ref)).get(ref).version().businessMounted());
        assertTrue(RuntimeAgentBusinessSystems.permitted(resolved(reader, "{}"), null));
        assertTrue(RuntimeAgentBusinessSystems.permitted(resolved(reader, draft(pin(erp)).getConfigJson()), employee));

        child.setGraphSpecSnapshotJson("""
                {"nodes":[{"type":"TOOL","id":"query","config":{"businessBinding":{"projectId":1,"projectCode":"ERP",
                    "key":"CAPABILITY:query","version":"HASH"},"inputMapping":{}},
                    "ref":{"kind":"TOOL","projectCode":"ERP","qualifiedName":"internal-read:ERP:CAPABILITY:query",
                    "assetType":"INTERNAL_READ","contractHash":"HASH"}}]}
                """.replace("HASH", "a".repeat(64)));
        // The very same retired pin is no longer eligible when it carries protected business data.
        var retired = catalog.pinned(List.of(ref)).get(ref).version();
        assertTrue(retired.businessMounted());
        assertFalse(retired.localReadOnly());
        assertFalse(RuntimeAgentBusinessSystems.permitted(resolved(reader, "{}"), employee));
        child.setStatus("ACTIVE");
        pin.setStatus("RETIRED");
        assertFalse(catalog.pinned(List.of(ref)).get(ref).version().localReadOnly());
        assertThrows(RuntimeWorkflowExecutionQuery.LookupFailure.class, () -> resolved(reader, "{}"));
        pin.setStatus("ACTIVE");
        var mounted = catalog.pinned(List.of(ref)).get(ref).version();
        assertTrue(mounted.businessMounted());
        assertTrue(mounted.localReadOnly());
        assertFalse(RuntimeAgentBusinessSystems.permitted(resolved(reader, "{}"), null));
        assertTrue(RuntimeAgentBusinessSystems.permitted(resolved(reader, "{}"), employee));
        pin.setGraphSpecSnapshotJson(pin.getGraphSpecSnapshotJson().replace("21}", "21, \"allowPause\":true}"));
        assertFalse(RuntimeAgentBusinessSystems.permitted(resolved(reader, "{}"), employee));
        child.setWorkflowId("wrong-owner");
        assertFalse(RuntimeAgentBusinessSystems.permitted(resolved(reader, "{}"), null));
    }

    private RuntimeAgentExecutionContext resolved(RuntimeWorkflowExecutionReader reader, String config) {
        var ctx = context(config, "{}");
        var flow = reader.resolveOne("local", 9L);
        var target = new RuntimeResolvedWorkflowTarget(ctx.tools().get(0), flow.workflow(), flow.version());
        return new RuntimeAgentExecutionContext(ctx.agent(), ctx.config(), ctx.tools(), List.of(), List.of(), List.of(target), null);
    }

    private RuntimeAgentExecutionContext context(String raw, String graph) {
        var agent = new RuntimeAgentExecutionView("bot", null, null, "bot", "helper", null, null, null,
                true, 3L, null, null, "STUDIO");
        var config = RuntimeAgentConfigSnapshot.builder().agentId("bot").status("ACTIVE").id(3L)
                .toolCatalogMode("PROJECT_CAPABILITIES").configJson(raw).build();
        var tool = RuntimeAgentWorkflowToolSnapshot.builder().workflowId("local").enabled(true)
                .riskLevel("READ").readOnly(true).workflowVersionId(9L).build();
        var target = new RuntimeResolvedWorkflowTarget(tool, RuntimeWorkflowExecutionView.builder().id("local").build(),
                RuntimeWorkflowPublishedVersionView.builder().id(9L).workflowId("local").graphSpecSnapshotJson(graph).build());
        return new RuntimeAgentExecutionContext(agent, config, List.of(tool), List.of(), List.of(), List.of(target), null);
    }
}

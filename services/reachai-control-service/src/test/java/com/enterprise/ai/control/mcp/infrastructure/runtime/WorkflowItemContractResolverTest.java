package com.enterprise.ai.control.mcp.infrastructure.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.mcp.application.port.McpContractResolutionException;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkflowItemContractResolverTest {

    private static final String WORKFLOW_ID = "wf-order-sync";

    private RuntimeProxyClient runtimeProxyClient;
    private WorkflowItemContractResolver resolver;

    @Test
    void ownerRiskFloorCannotBeDowngradedAndUnclassifiedLegacyToolsFailClosed() {
        stubWorkflowLookup();
        Map<String, Object> version = version("ACTIVE", "{\"inputSchemaJson\":\"{}\",\"businessMethodRiskFloor\":\"WRITE\"}");
        version.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"tool\",\"ref\":{\"assetType\":\"BUSINESS_METHOD\",\"qualifiedName\":\"orders:create\"}}]}");
        stubVersions(version);
        McpToolProjection resolved = resolver.resolve(WORKFLOW_ID);
        assertEquals("WRITE", resolved.minimumRiskLevel());
        assertTrue(resolved.hasTrustedRiskContract());
        assertThrows(com.enterprise.ai.control.mcp.domain.McpDomainException.class,
                () -> new McpToolProjection(resolved.name(), resolved.description(), resolved.inputSchemaJson(),
                        resolved.sourceKind(), resolved.sourceRef(), resolved.workflowVersionId(), "READ", null,
                        resolved.minimumRiskLevel(), resolved.riskContractVersion()));
        version.put("snapshotJson", "{\"inputSchemaJson\":\"{}\"}");
        assertEquals("MCP_WORKFLOW_RISK_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());
    }

    @Test
    void typedProjectionsUseOnlyMatchingSdkOwnerAndSchemasFromThePinnedVersion() throws Exception {
        var json = new ObjectMapper();
        Map<String, Object> source = Map.of("sdkGraph", Map.of("source", "SDK", "graphCode", "quote", "projectCode", "orders"));
        Map<String, Object> input = Map.of("type", "object", "properties", Map.of("x", Map.of("type", "integer")));
        var snapshot = new LinkedHashMap<String, Object>(Map.of("definitionAuthority", "SDK", "creationChannel", "SDK_SYNC",
                "id", WORKFLOW_ID, "projectCode", "orders", "projectId", 3L, "extraJson", json.writeValueAsString(source),
                "inputSchemaJson", json.writeValueAsString(input), "outputSchemaJson", json.writeValueAsString(Map.of("type", "string", "nullable", true))));
        var version = version("ACTIVE", json.writeValueAsString(snapshot));
        version.put("graphSpecSnapshotJson", json.writeValueAsString(Map.of("nodes", List.of(), "inputSchema", input)));
        stubWorkflowLookup();
        stubVersions(version);
        var projected = resolver.resolve(WORKFLOW_ID);
        assertEquals("quote", projected.sdkWorkflow().workflowCode());
        assertEquals("orders", projected.sdkWorkflow().projectCode());
        assertEquals("4WsMDQzc5qSJrRrFu7dTTrPMpns60jgYpkDivOOXoUI", projected.sdkWorkflow().outputContract());
        assertEquals(projected, json.readValue(json.writeValueAsString(projected), McpToolProjection.class));
        snapshot.put("projectCode", "other");
        version.put("snapshotJson", json.writeValueAsString(snapshot));
        org.junit.jupiter.api.Assertions.assertNull(resolver.resolve(WORKFLOW_ID).sdkWorkflow());
        snapshot.put("projectCode", "orders");
        snapshot.remove("inputSchemaJson");
        version.put("snapshotJson", json.writeValueAsString(snapshot));
        org.junit.jupiter.api.Assertions.assertNull(resolver.resolve(WORKFLOW_ID).sdkWorkflow());
    }

    @Test
    void irreversibleFloorAndUnclassifiedSideEffectNodesFailClosed() {
        stubWorkflowLookup();
        Map<String, Object> version = version("ACTIVE", "{\"inputSchemaJson\":\"{}\",\"businessMethodRiskFloor\":\"IRREVERSIBLE\"}");
        version.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"TOOL\",\"ref\":{\"assetType\":\"BUSINESS_METHOD\",\"qualifiedName\":\"orders:delete\"}}]}");
        stubVersions(version);
        McpToolProjection resolved = resolver.resolve(WORKFLOW_ID);
        assertEquals("IRREVERSIBLE", resolved.minimumRiskLevel());
        assertThrows(com.enterprise.ai.control.mcp.domain.McpDomainException.class,
                () -> new McpToolProjection(resolved.name(), resolved.description(), resolved.inputSchemaJson(),
                        resolved.sourceKind(), resolved.sourceRef(), resolved.workflowVersionId(), "WRITE", null,
                        resolved.minimumRiskLevel(), resolved.riskContractVersion()));
        version.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"http\"}]}");
        assertEquals("MCP_WORKFLOW_HTTP_UNSUPPORTED", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());
    }

    @Test
    void httpReadNeedsOwnerClassificationAndWriteRetainsItsFloor() {
        stubWorkflowLookup();
        Map<String, Object> version = version("ACTIVE", "{\"inputSchemaJson\":\"{}\"}");
        version.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"TOOL\",\"ref\":{\"assetType\":\"HTTP_API\",\"qualifiedName\":\"http-api:orders:default:" + "b".repeat(64) + "\"}}]}");
        stubVersions(version);
        assertEquals("MCP_WORKFLOW_RISK_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());
        version.put("snapshotJson", "{\"inputSchemaJson\":\"{}\",\"httpApiRiskClassified\":true}");
        assertEquals("READ", resolver.resolve(WORKFLOW_ID).minimumRiskLevel());
        version.put("snapshotJson", "{\"inputSchemaJson\":\"{}\",\"httpApiRiskFloor\":\"WRITE\"}");
        assertEquals("WRITE", resolver.resolve(WORKFLOW_ID).minimumRiskLevel());
    }

    @Test
    void supportedCanvasAliasesAreClassifiedButUnclassifiedIntegrationAliasesAreNot() {
        stubWorkflowLookup();
        Map<String, Object> version = version("ACTIVE", "{\"inputSchemaJson\":\"{}\"}");
        version.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"condition\"},{\"type\":\"variable\"},{\"type\":\"knowledge\"}]}");
        stubVersions(version);
        assertEquals("READ", resolver.resolve(WORKFLOW_ID).minimumRiskLevel());
        version.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"mcp\"}]}");
        assertEquals("MCP_WORKFLOW_EXTERNAL_MCP_UNSUPPORTED", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());
    }

    @Test
    void onlyPresentOutputInteractionIsReadWhileBlockingInteractionsApprovalsPageActionsAndRawHttpAreRejected() {
        stubWorkflowLookup();
        Map<String, Object> version = version("ACTIVE", "{\"inputSchemaJson\":\"{}\"}");
        version.put("graphSpecSnapshotJson",
                "{\"nodes\":[{\"type\":\"INTERACTION\",\"config\":{\"interactionType\":\"PRESENT_OUTPUT\"}}]}");
        stubVersions(version);
        assertEquals("READ", resolver.resolve(WORKFLOW_ID).minimumRiskLevel());

        for (String blockingGraph : List.of(
                "{\"nodes\":[{\"type\":\"INTERACTION\",\"config\":{\"interactionConfig\":{\"interactionType\":\"present-output\"}}}]}",
                "{\"nodes\":[{\"type\":\"INTERACTION\",\"config\":{\"mode\":\"PRESENT_OUTPUT\"}}]}",
                "{\"nodes\":[{\"type\":\"INTERACTION\",\"config\":{\"type\":\"PRESENT_OUTPUT\"}}]}",
                "{\"nodes\":[{\"type\":\"INTERACTION\"}]}",
                "{\"nodes\":[{\"type\":\"INTERACTION\",\"config\":{\"interactionType\":\"CONFIRM_ACTION\"}}]}",
                "{\"nodes\":[{\"type\":\"INTERACTION\",\"config\":{\"interactionType\":\"COLLECT_INPUT\"}}]}",
                "{\"nodes\":[{\"type\":\"INTERACTION\",\"config\":{\"interactionType\":\"USER_CHOICE\"}}]}",
                "{\"nodes\":[{\"type\":\"INTERACTION\",\"config\":{\"interactionType\":\"CUSTOM\"}}]}",
                "{\"nodes\":[{\"type\":\"INTERACTION\",\"config\":{\"interactionType\":\"PRESENT_OUTPUT\",\"behavior\":{\"blocking\":true}}}]}",
                "{\"nodes\":[{\"type\":\"HUMAN_APPROVAL\"}]}",
                "{\"nodes\":[{\"type\":\"approval\"}]}")) {
            version.put("graphSpecSnapshotJson", blockingGraph);
            assertEquals("MCP_WORKFLOW_INTERACTION_UNSUPPORTED", assertThrows(McpContractResolutionException.class,
                    () -> resolver.resolve(WORKFLOW_ID), "Must reject " + blockingGraph).code());
        }

        version.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"PAGE_ACTION\"}]}");
        assertEquals("MCP_WORKFLOW_PAGE_ACTION_UNSUPPORTED", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());

        for (String rawHttpGraph : List.of(
                "{\"nodes\":[{\"type\":\"HTTP_REQUEST\",\"config\":{\"method\":\"GET\"}}]}",
                "{\"nodes\":[{\"type\":\"HTTP_REQUEST\",\"config\":{\"method\":\"POST\"}}]}")) {
            version.put("graphSpecSnapshotJson", rawHttpGraph);
            assertEquals("MCP_WORKFLOW_HTTP_UNSUPPORTED", assertThrows(McpContractResolutionException.class,
                    () -> resolver.resolve(WORKFLOW_ID)).code());
        }

        version.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"MCP_CALL\"}]}");
        assertEquals("MCP_WORKFLOW_EXTERNAL_MCP_UNSUPPORTED", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());

        version.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"TOTALLY_UNKNOWN_NODE\"}]}");
        assertEquals("MCP_WORKFLOW_RISK_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());
    }

    @Test
    void mixedGraphUsesHighestOwnerFloorEvenWhenHttpReferenceUsesName() {
        stubWorkflowLookup();
        Map<String, Object> version = version("ACTIVE", "{\"inputSchemaJson\":\"{}\",\"businessMethodRiskFloor\":\"READ\",\"httpApiRiskFloor\":\"WRITE\"}");
        version.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"TOOL\",\"ref\":{\"assetType\":\"BUSINESS_METHOD\",\"qualifiedName\":\"erp:read\"}},{\"type\":\"tool\",\"ref\":{\"assetType\":\"HTTP_API\",\"name\":\"http-api:orders:default:" + "b".repeat(64) + "\"}}]}");
        stubVersions(version);
        assertEquals("WRITE", resolver.resolve(WORKFLOW_ID).minimumRiskLevel());
    }

    @Test
    void subWorkflowMergesThePinnedChildRiskUpward() {
        stubWorkflowLookup();
        Map<String, Object> parent = version("ACTIVE", "{\"inputSchemaJson\":\"{}\"}");
        parent.put("graphSpecSnapshotJson", """
                {"nodes":[{"type":"LLM"},{"type":"SUB_WORKFLOW","config":{
                  "configVersion":2,"workflowId":"wf-child","versionId":7,
                  "inputs":{"q":"params.q","flag":false,"n":2,"ids":[1,2],"data":{"x":1},"nothing":null}
                }}]}
                """);
        stubVersions(parent);
        Map<String, Object> child = new LinkedHashMap<>();
        child.put("id", 7L);
        child.put("status", "RETIRED");
        child.put("snapshotJson", "{}");
        child.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"KNOWLEDGE_WRITE\"}]}");
        when(runtimeProxyClient.listWorkflowVersions("wf-child")).thenReturn(ResponseEntity.ok(List.of(child)));
        assertEquals("WRITE", resolver.resolve(WORKFLOW_ID).minimumRiskLevel());

        child.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"CODE\"}]}");
        assertEquals("READ", resolver.resolve(WORKFLOW_ID).minimumRiskLevel());

        child.put("status", "DRAFT");
        assertEquals("MCP_WORKFLOW_RISK_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());

        parent.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"SUB_WORKFLOW\",\"config\":{\"workflowId\":\"wf-child\"}}]}");
        assertEquals("MCP_WORKFLOW_RISK_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());
    }

    @Test
    void conflictingSubWorkflowPinsCannotPublishWithLowerRisk() {
        stubWorkflowLookup();
        Map<String, Object> parent = version("ACTIVE", "{\"inputSchemaJson\":\"{}\"}");
        parent.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"SUB_WORKFLOW\",\"config\":{" +
                "\"workflowId\":\"write-child\",\"versionId\":8," +
                "\"subWorkflowConfig\":{\"workflowId\":\"read-child\",\"versionId\":7}}}]}");
        stubVersions(parent);
        assertEquals("MCP_WORKFLOW_RISK_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());
    }

    @Test
    void retiredSubWorkflowConfigIsRejectedEvenWhenItAgreesWithTheTopLevelPin() {
        stubWorkflowLookup();
        for (String config : List.of(
                """
                {"subWorkflowConfig":{"workflowId":"wf-child","versionId":7}}
                """,
                """
                {"workflowId":"wf-child","versionId":7,"subWorkflowConfig":{"workflowId":"wf-child","versionId":7}}
                """,
                """
                {"workflowId":"wf-child","versionId":7,"workflowCode":"wf-child"}
                """,
                """
                {"workflowId":"wf-child","versionId":7,"inputMapping":{}}
                """)) {
            var parent = version("ACTIVE", "{\"inputSchemaJson\":\"{}\"}");
            parent.put("graphSpecSnapshotJson", """
                    {"nodes":[{"type":"SUB_WORKFLOW","config":%s}]}
                    """.formatted(config));
            stubVersions(parent);
            assertEquals("MCP_WORKFLOW_RISK_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                    () -> resolver.resolve(WORKFLOW_ID)).code());
        }
        org.mockito.Mockito.verify(runtimeProxyClient, org.mockito.Mockito.never()).listWorkflowVersions("wf-child");
    }

    @Test
    void activeVersionIdMustBeAnExactPositiveInteger() {
        stubWorkflowLookup();
        for (Object id : List.of(0L, -1L, 91.75, "91", new java.math.BigInteger("18446744073709551707"))) {
            var active = version("ACTIVE", "{\"inputSchemaJson\":\"{}\"}");
            active.put("id", id);
            stubVersions(active);
            assertEquals("MCP_WORKFLOW_VERSION_NOT_ACTIVE", assertThrows(McpContractResolutionException.class,
                    () -> resolver.resolve(WORKFLOW_ID)).code());
        }
    }

    @Test
    void malformedSubWorkflowVersionNeverResolvesToAnotherVersion() {
        stubWorkflowLookup();
        for (String id : List.of("0", "-1", "7.25", "18446744073709551623")) {
            var parent = version("ACTIVE", "{\"inputSchemaJson\":\"{}\"}");
            parent.put("graphSpecSnapshotJson", "{\"nodes\":[{\"type\":\"SUB_WORKFLOW\",\"config\":{"
                    + "\"workflowId\":\"wf-child\",\"versionId\":" + id + "}}]}");
            stubVersions(parent);
            assertEquals("MCP_WORKFLOW_RISK_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                    () -> resolver.resolve(WORKFLOW_ID)).code());
        }
        org.mockito.Mockito.verify(runtimeProxyClient, org.mockito.Mockito.never()).listWorkflowVersions("wf-child");
    }

    @BeforeEach
    void setUp() {
        runtimeProxyClient = mock(RuntimeProxyClient.class);
        resolver = new WorkflowItemContractResolver(runtimeProxyClient, new ObjectMapper());
    }

    private Map<String, Object> workflow() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", WORKFLOW_ID);
        body.put("keySlug", "order-sync");
        body.put("name", "订单同步");
        body.put("description", "同步订单到下游系统");
        body.put("status", "ACTIVE");
        return body;
    }

    private Map<String, Object> version(String status, String snapshotJson) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", 91L);
        body.put("workflowId", WORKFLOW_ID);
        body.put("version", "v1.2.0");
        body.put("status", status);
        body.put("snapshotJson", snapshotJson);
        body.put("graphSpecSnapshotJson", "{\"nodes\":[]}");
        return body;
    }

    private void stubWorkflowLookup() {
        when(runtimeProxyClient.getWorkflow(WORKFLOW_ID))
                .thenReturn(ResponseEntity.ok(workflow()));
    }

    private void stubVersions(Map<String, Object>... versions) {
        when(runtimeProxyClient.listWorkflowVersions(WORKFLOW_ID))
                .thenReturn(ResponseEntity.ok(List.of(versions)));
    }

    @Test
    void supportedKindIsWorkflow() {
        assertEquals(McpPublicationItemKind.WORKFLOW, resolver.supportedKind());
    }

    @Test
    void activeVersionSnapshotSchemaWinsAndVersionIdIsPinned() {
        stubWorkflowLookup();
        String snapshotJson = """
                {"inputSchemaJson":"{\\"type\\":\\"object\\",\\"properties\\":{\\"orderId\\":{\\"type\\":\\"string\\"}},\\"required\\":[\\"orderId\\"]}","riskLevel":"WRITE"}
                """;
        stubVersions(version("ACTIVE", snapshotJson));

        McpToolProjection projection = resolver.resolve(WORKFLOW_ID);

        assertEquals("order-sync", projection.name());
        assertEquals("同步订单到下游系统", projection.description());
        assertEquals(91L, projection.workflowVersionId());
        assertEquals(McpPublicationItemKind.WORKFLOW, projection.sourceKind());
        assertEquals(WORKFLOW_ID, projection.sourceRef());
        assertEquals("WRITE", projection.riskLevel());
        assertEquals("{\"type\":\"object\",\"properties\":{\"orderId\":{\"type\":\"string\"}},\"required\":[\"orderId\"]}",
                projection.inputSchemaJson());
    }

    @Test
    void graphSpecSnapshotSchemaIsUsedWhenSnapshotHasNoExplicitSchema() {
        stubWorkflowLookup();
        Map<String, Object> body = workflow();
        body.put("description", null);
        body.put("name", "订单同步");
        when(runtimeProxyClient.getWorkflow(WORKFLOW_ID)).thenReturn(ResponseEntity.ok(body));
        Map<String, Object> version = version("ACTIVE", "{}");
        version.put("graphSpecSnapshotJson", "{\"nodes\":[],\"inputSchema\":{\"type\":\"object\",\"properties\":{\"region\":{\"type\":\"string\"}}}}");
        stubVersions(version);

        McpToolProjection projection = resolver.resolve(WORKFLOW_ID);

        assertEquals("{\"type\":\"object\",\"properties\":{\"region\":{\"type\":\"string\"}}}",
                projection.inputSchemaJson());
        assertEquals("订单同步", projection.description());
    }

    @Test
    void nestedGraphCannotReplaceMissingPinnedGraphOrOverrideItsPublishedRisk() throws Exception {
        var body = workflow();
        body.put("riskLevel", "READ");
        when(runtimeProxyClient.getWorkflow(WORKFLOW_ID)).thenReturn(ResponseEntity.ok(body));
        var graph = "{\"nodes\":[],\"metadata\":{\"riskLevel\":\"WRITE\"},\"inputSchema\":{\"type\":\"object\"}}";
        var json = new ObjectMapper();
        var version = version("ACTIVE", json.writeValueAsString(Map.of("graphSpec", graph)));
        version.remove("graphSpecSnapshotJson");
        stubVersions(version);
        assertEquals("MCP_WORKFLOW_SCHEMA_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());
        version.put("snapshotJson", json.writeValueAsString(Map.of("graphSpec", graph, "inputSchemaJson", "{}")));
        assertEquals("MCP_WORKFLOW_RISK_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID)).code());
        version.put("graphSpecSnapshotJson", "{\"nodes\":[]}");
        body.put("riskLevel", "IRREVERSIBLE");
        assertEquals("READ", resolver.resolve(WORKFLOW_ID).riskLevel());
    }

    @Test
    void missingPublishedSchemaNeverFallsBackToTheWorkingCopy() {
        Map<String, Object> body = workflow();
        body.put("inputSchemaJson", "{\"type\":\"object\",\"properties\":{\"force\":{\"type\":\"boolean\"}}}");
        when(runtimeProxyClient.getWorkflow(WORKFLOW_ID)).thenReturn(ResponseEntity.ok(body));
        body.put("graphSpecJson", "{\"inputSchema\":{\"type\":\"object\",\"properties\":{\"draft\":{}}}}");
        stubVersions(version("ACTIVE", "{}"));
        assertEquals("MCP_WORKFLOW_SCHEMA_UNRESOLVABLE",
                assertThrows(McpContractResolutionException.class, () -> resolver.resolve(WORKFLOW_ID)).code());
    }

    @Test
    void explicitNoInputVersionIsIndependentOfDraftEdits() {
        Map<String, Object> body = workflow();
        when(runtimeProxyClient.getWorkflow(WORKFLOW_ID)).thenReturn(ResponseEntity.ok(body));
        var version = version("ACTIVE", "{}");
        version.put("graphSpecSnapshotJson", "{\"nodes\":[],\"inputSchema\":{\"type\":\"object\",\"properties\":{}}}");
        stubVersions(version);
        var before = resolver.resolve(WORKFLOW_ID);
        body.put("inputSchemaJson", "{\"type\":\"object\",\"properties\":{\"force\":{\"type\":\"boolean\"}}}");
        assertEquals(before.inputSchemaJson(), resolver.resolve(WORKFLOW_ID).inputSchemaJson());
        assertEquals(91L, before.workflowVersionId());
    }

    @Test
    void retiredVersionsOnlyFailsWithWorkflowIdInMessage() {
        stubWorkflowLookup();
        stubVersions(version("RETIRED", "{\"inputSchemaJson\":\"{}\"}"));

        McpContractResolutionException exception = assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID));
        assertEquals("MCP_WORKFLOW_VERSION_NOT_ACTIVE", exception.code());
        assertTrue(exception.getMessage().contains(WORKFLOW_ID));
    }

    @Test
    void emptyVersionListFailsWithWorkflowIdInMessage() {
        stubWorkflowLookup();
        when(runtimeProxyClient.listWorkflowVersions(WORKFLOW_ID))
                .thenReturn(ResponseEntity.ok(List.of()));

        McpContractResolutionException exception = assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID));
        assertEquals("MCP_WORKFLOW_VERSION_NOT_ACTIVE", exception.code());
        assertTrue(exception.getMessage().contains(WORKFLOW_ID));
    }

    @Test
    void workflowNotFoundFailsResolution() {
        feign.Request request = feign.Request.create(
                feign.Request.HttpMethod.GET,
                "/api/workflows/" + WORKFLOW_ID,
                Map.of(),
                null,
                java.nio.charset.StandardCharsets.UTF_8,
                null);
        when(runtimeProxyClient.getWorkflow(WORKFLOW_ID))
                .thenThrow(new feign.FeignException.NotFound("not found", request, null, Map.of()));

        McpContractResolutionException exception = assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID));
        assertEquals("MCP_WORKFLOW_NOT_FOUND", exception.code());
        assertTrue(exception.getMessage().contains(WORKFLOW_ID));
    }

    @Test
    void noResolvableSchemaAnywhereFailsWithWorkflowIdInMessage() {
        stubWorkflowLookup();
        stubVersions(version("ACTIVE", "{}"));

        McpContractResolutionException exception = assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(WORKFLOW_ID));
        assertEquals("MCP_WORKFLOW_SCHEMA_UNRESOLVABLE", exception.code());
        assertTrue(exception.getMessage().contains(WORKFLOW_ID));
    }

    @Test
    void missingKeySlugFallsBackToWorkflowId() {
        Map<String, Object> body = workflow();
        body.put("keySlug", null);
        when(runtimeProxyClient.getWorkflow(WORKFLOW_ID)).thenReturn(ResponseEntity.ok(body));
        stubVersions(version("ACTIVE", "{\"inputSchemaJson\":\"{}\"}"));

        assertEquals(WORKFLOW_ID, resolver.resolve(WORKFLOW_ID).name());
    }

    @Test
    void blankSourceRefFailsResolution() {
        McpContractResolutionException exception = assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve(" "));
        assertEquals("MCP_REQUIRED_FIELD", exception.code());
    }
}

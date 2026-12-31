package com.enterprise.ai.runtime.workflow;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuntimePublishedWorkflowSnapshotTest {
    @Test
    void sdkRetrievalRequiresBothTheExactKnowledgeBaseAndTheRewriteModel() {
        var source = new RuntimeWorkflowDefinitionEntity();
        source.setDefinitionAuthority("SDK");
        source.setProjectId(7L);
        source.setProjectCode("orders");
        String graph = """
                {"nodes":[{"type":"KNOWLEDGE_RETRIEVAL","config":{
                  "knowledgeBaseCodes":["manual"],
                  "sdkKnowledgeBindings":[{"baseId":17,"projectCode":"orders","code":"manual"}],
                  "queryRewriteEnabled":true,"queryRewriteModelInstanceId":"model-a",
                  "sdkResourceAccess":{"projectId":7,"projectCode":"orders","bindings":[
                    {"kind":"KNOWLEDGE","alias":"policy","target":"17"},
                    {"kind":"MODEL","alias":"rewrite","target":"model-a"}]}
                }}]}
                """;
        RuntimePublishedWorkflowSnapshot.requireSdkResourceBindings(source, graph);
        for (String mismatch : java.util.List.of(
                graph.replace("\"baseId\":17", "\"baseId\":19"),
                graph.replace("\"target\":\"model-a\"", "\"target\":\"other\""),
                graph.replace("\"queryRewriteModelInstanceId\":\"model-a\",", ""),
                graph.replace("\"kind\":\"MODEL\"", "\"kind\":\"MODEL_OCR\""))) {
            assertThrows(IllegalArgumentException.class,
                    () -> RuntimePublishedWorkflowSnapshot.requireSdkResourceBindings(source, mismatch));
        }
        source.setDefinitionAuthority("PLATFORM");
        RuntimePublishedWorkflowSnapshot.requireSdkResourceBindings(source,
                graph.replace("\"queryRewriteModelInstanceId\":\"model-a\",", ""));
    }

    @Test
    void oldSdkModelReleasesWithoutFixedResourceGrantsRequireRegistrationAndPublication() {
        var version = version("{\"id\":\"wf-orders\",\"definitionAuthority\":\"SDK\",\"projectId\":7,\"projectCode\":\"orders\",\"defaultModelInstanceId\":\"model-a\"}");
        version.setGraphSpecSnapshotJson("{\"nodes\":[{\"id\":\"classify\",\"type\":\"INTENT_CLASSIFIER\","
                + "\"config\":{\"strategy\":\"HYBRID\"}}],\"edges\":[]}");
        assertThrows(IllegalArgumentException.class, () -> RuntimePublishedWorkflowSnapshot.read(version));
        var source = new RuntimeWorkflowDefinitionEntity();
        source.setDefinitionAuthority("SDK"); source.setProjectId(7L); source.setProjectCode("orders");
        assertThrows(IllegalArgumentException.class, () -> RuntimePublishedWorkflowSnapshot.requireSdkResourceBindings(source,
                "{\"nodes\":[{\"id\":\"search\",\"type\":\"KNOWLEDGE_RETRIEVAL\",\"config\":{\"knowledgeBaseCodes\":[\"old\"]}}]}"));
    }
    @Test
    void explicitNullBlocksCallerRoutingWithoutMutatingBusinessInput() {
        var published = RuntimePublishedWorkflowSnapshot.read(version("{\"id\":\"wf-orders\",\"defaultModelInstanceId\":null}"));
        var caller = Map.<String, Object>of("workflowDefaultModelInstanceId", "forged", "orderId", 12);
        var input = published.executionInput(caller);
        assertTrue(input.containsKey("workflowDefaultModelInstanceId"));
        assertNull(input.get("workflowDefaultModelInstanceId"));
        assertEquals(12, input.get("orderId"));
        assertEquals(12, ((Map<?, ?>) input.get("params")).get("orderId"));
        assertFalse(((Map<?, ?>) input.get("params")).containsKey("workflowDefaultModelInstanceId"));
        assertEquals("forged", caller.get("workflowDefaultModelInstanceId"));
    }

    @Test
    void explicitAgentParamsKeepTheirOwnValues() {
        var published = RuntimePublishedWorkflowSnapshot.read(version("{\"id\":\"wf-orders\",\"defaultModelInstanceId\":null}"));
        var input = published.executionInput(Map.of("orderId", "root", "params", Map.of("orderId", "agent")));
        assertEquals("root", input.get("orderId"));
        assertEquals("agent", ((Map<?, ?>) input.get("params")).get("orderId"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "[]", "{}", "{\"defaultModelInstanceId\":null}", "{\"id\":\"wf-orders\",\"defaultModelInstanceId\":42}",
            "{\"id\":\"another-workflow\",\"defaultModelInstanceId\":null}",
            "{\"id\":\"wf-orders\",\"projectId\":1.5,\"defaultModelInstanceId\":null}"})
    void rejectsIncompleteOrInconsistentPublishedSnapshots(String json) {
        var error = assertThrows(IllegalArgumentException.class,
                () -> RuntimePublishedWorkflowSnapshot.read(version(json)));
        assertTrue(error.getMessage().startsWith("PUBLISHED_WORKFLOW_SNAPSHOT_INVALID:"));
    }

    @Test
    void onlyExecutableVersionsCanProvideDefaults() {
        var version = version("{\"id\":\"wf-orders\",\"defaultModelInstanceId\":\"published\"}");
        version.setStatus("DRAFT");
        assertThrows(IllegalArgumentException.class, () -> RuntimePublishedWorkflowSnapshot.read(version));
        version.setStatus("RETIRED");
        assertEquals("published", RuntimePublishedWorkflowSnapshot.read(version).defaultModelInstanceId());
    }

    private RuntimeWorkflowVersionEntity version(String snapshot) {
        var version = new RuntimeWorkflowVersionEntity();
        version.setId(44L);
        version.setWorkflowId("wf-orders");
        version.setStatus("ACTIVE");
        version.setSnapshotJson(snapshot);
        version.setGraphSpecSnapshotJson("{\"nodes\":[],\"edges\":[]}");
        return version;
    }
}

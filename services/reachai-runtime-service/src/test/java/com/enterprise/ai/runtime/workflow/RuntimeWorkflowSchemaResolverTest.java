package com.enterprise.ai.runtime.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class RuntimeWorkflowSchemaResolverTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void derivesInputSchemaFromPinnedPublishedGraphSpec() throws Exception {
        RuntimeWorkflowDefinitionEntity workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setInputSchemaJson("{\"type\":\"object\",\"properties\":{\"mutable\":{\"type\":\"boolean\"}}}");

        RuntimeWorkflowVersionEntity version = new RuntimeWorkflowVersionEntity();
        version.setSnapshotJson("{\"inputSchemaJson\":null}");
        version.setGraphSpecSnapshotJson("{\"schemaVersion\":2,\"inputSchema\":{\"type\":\"object\",\"properties\":{\"message\":{\"type\":\"string\"}}}}");

        JsonNode resolved = objectMapper.readTree(
                RuntimeWorkflowSchemaResolver.inputSchemaJson(objectMapper, workflow, version));

        assertEquals("string", resolved.at("/properties/message/type").asText());
        assertNull(resolved.at("/properties/mutable/type").textValue());
    }

    @Test
    void explicitPublishedSchemaWinsOverPublishedGraphSpec() throws Exception {
        RuntimeWorkflowDefinitionEntity workflow = new RuntimeWorkflowDefinitionEntity();
        RuntimeWorkflowVersionEntity version = new RuntimeWorkflowVersionEntity();
        version.setSnapshotJson("{\"inputSchemaJson\":\"{\\\"type\\\":\\\"object\\\",\\\"required\\\":[\\\"query\\\"]}\"}");
        version.setGraphSpecSnapshotJson("{\"inputSchema\":{\"type\":\"object\",\"required\":[\"message\"]}}");

        JsonNode resolved = objectMapper.readTree(
                RuntimeWorkflowSchemaResolver.inputSchemaJson(objectMapper, workflow, version));

        assertEquals("query", resolved.at("/required/0").asText());
    }

    @Test
    void usesExplicitOutputSchemaWhenNoVersionExists() throws Exception {
        RuntimeWorkflowDefinitionEntity workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setOutputSchemaJson("{\"type\":\"object\",\"properties\":{\"answer\":{\"type\":\"string\"}}}");

        JsonNode resolved = objectMapper.readTree(
                RuntimeWorkflowSchemaResolver.outputSchemaJson(objectMapper, workflow, null));

        assertEquals("string", resolved.at("/properties/answer/type").asText());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"null", "{}", "{\"type\":\"object\",\"properties\":{}}", "invalid",
            "{\"required\":[\"draft\"]}"})
    void emptyOrUnusableBindingDoesNotMaskThePinnedInputContract(String override) throws Exception {
        JsonNode resolved = objectMapper.readTree(RuntimeWorkflowSchemaResolver.publishedInputSchemaJson(
                objectMapper, publishedVersion(), override));

        assertEquals("string", resolved.at("/properties/published/type").asText());
        assertEquals("published", resolved.at("/required/0").asText());
    }

    @Test
    void explicitBindingPropertiesOverrideThePublishedContract() {
        String override = "{\"type\":\"object\",\"properties\":{\"bound\":{\"type\":\"integer\"}}}";

        assertEquals(override, RuntimeWorkflowSchemaResolver.publishedInputSchemaJson(
                objectMapper, publishedVersion(), override));
    }

    @Test
    void ignoresEmbeddedGraphAndDraftWhenThePublishedGraphIsMissing() {
        var version = new RuntimeWorkflowVersionEntity();
        version.setSnapshotJson("""
                {"graphSpec":{"inputSchema":{"properties":{"wrong":{}}}}}
                """);
        var draft = new RuntimeWorkflowDefinitionEntity();
        draft.setInputSchemaJson("{}");
        assertNull(RuntimeWorkflowSchemaResolver.inputSchemaJson(objectMapper, draft, version));
        version.setGraphSpecSnapshotJson("{\"outputSchema\":{\"type\":\"string\"}}");
        assertNull(RuntimeWorkflowSchemaResolver.outputSchemaJson(objectMapper, draft, version));
        assertEquals(new RuntimeWorkflowPersonalRisk(true, false),
                RuntimeWorkflowPersonalRisk.inspect(version.getGraphSpecSnapshotJson(), null));
    }

    private RuntimeWorkflowPublishedVersionView publishedVersion() {
        RuntimeWorkflowVersionEntity version = new RuntimeWorkflowVersionEntity();
        version.setSnapshotJson("{}");
        version.setGraphSpecSnapshotJson("""
                {"inputSchema":{"type":"object","properties":{"published":{"type":"string"}},
                  "required":["published"]}}
                """);
        return RuntimeWorkflowPublishedVersionView.fromEntity(version);
    }
}

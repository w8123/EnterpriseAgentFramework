package com.enterprise.ai.common.capability;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HttpApiMcpToolContractTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void mapsOnlyDeclaredHttpSideEffectsToReadRisk() {
        for (String value : List.of("NONE", "READ_ONLY")) {
            assertEquals("READ", HttpApiMcpToolContract.riskLevel(MAPPER.createObjectNode().put("sideEffect", value)));
        }
        for (String value : List.of("READ", "UNKNOWN", "")) {
            assertThrows(IllegalArgumentException.class,
                    () -> HttpApiMcpToolContract.riskLevel(MAPPER.createObjectNode().put("sideEffect", value)));
        }
        assertThrows(IllegalArgumentException.class, () -> HttpApiMcpToolContract.riskLevel(MAPPER.createObjectNode()));
    }

    @Test
    void projectsFlatSchemaAndBindsGetAndPostDtoArgumentsWithSchemaCoercion() throws Exception {
        JsonNode getContract = MAPPER.readTree("""
                {
                  "identity": {
                    "method": "GET",
                    "routeTemplate": "/api/quality/projects/{projectId}/issues",
                    "mappingConditions": { "consumes": [], "produces": ["application/json"], "conditions": [] }
                  },
                  "parameters": [
                    { "name": "projectId", "location": "PATH", "required": true, "schema": { "type": "integer" } },
                    { "name": "statuses", "location": "QUERY", "required": false, "schema": { "type": "array", "items": { "type": "string" } } },
                    { "name": "pageIndex", "location": "QUERY", "required": false, "schema": { "type": "integer" } },
                    { "name": "pageSize", "location": "QUERY", "required": false, "schema": { "type": "integer" } }
                  ],
                  "requestBody": null,
                  "responses": [
                    { "status": "200", "schema": { "type": "object" }, "contentTypes": ["application/json"] }
                  ],
                  "authentication": { "state": "UNKNOWN", "schemes": [], "requiredHeaderNames": [] },
                  "sideEffect": "READ_ONLY"
                }
                """);

        ObjectNode schema = HttpApiMcpToolContract.inputSchema(
                getContract, Map.of("projectId", "工程项目ID", "statuses", "问题状态编码"), MAPPER);
        assertEquals("object", schema.path("type").asText());
        assertEquals("工程项目ID", schema.at("/properties/projectId/description").asText());
        assertEquals("问题状态编码", schema.at("/properties/statuses/description").asText());
        assertEquals(List.of("projectId"), MAPPER.convertValue(schema.get("required"), List.class));
        assertEquals("READ", HttpApiMcpToolContract.riskLevel(getContract));

        String toolName = HttpApiMcpToolContract.defaultToolName(
                "GET", "/api/quality/projects/{projectId}/issues",
                "http-api:erp:default:8f4e2b91c01234567890abcdef1234567890abcdef1234567890abcdef123456");
        assertEquals("get_api_quality_projects_by_project_id_issues_8f4e2b91", toolName);

        // Single string for array query parameter + stringified integer for path parameter + automatic paired paging defaults
        HttpApiMcpToolContract.BoundInvocation bound = HttpApiMcpToolContract.bindArguments(
                getContract, Map.of("projectId", "42", "statuses", "OPEN"), true, MAPPER);
        assertEquals("/api/quality/projects/42/issues", bound.request().encodedRoute());
        assertEquals("OPEN", bound.request().queryParams().get("statuses"));
        assertEquals("1", bound.request().queryParams().get("pageIndex"));
        assertEquals("10", bound.request().queryParams().get("pageSize"));
        assertNull(bound.jsonBody());

        var mixed = HttpApiMcpToolContract.bindArguments(getContract, Map.of("pathParams", Map.of("projectId", 42),
                "queryParams.statuses", "OPEN", "pageSize", 20), true, MAPPER);
        assertEquals("20", mixed.request().queryParams().get("pageSize"));
        assertEquals("OPEN", mixed.request().queryParams().get("statuses"));
        for (var duplicate : List.<Map<String, Object>>of(
                Map.of("pathParams", Map.of("projectId", 42), "projectId", 42),
                Map.of("pathParams.projectId", 42, "projectId", 55),
                Map.of("projectId", 42, "queryParams", Map.of("statuses", "OPEN"), "queryParams.statuses", "CLOSED"),
                Map.of("projectId", 42, "queryParams", java.util.Collections.singletonMap("pageSize", null), "pageSize", 10))) {
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> HttpApiMcpToolContract.bindArguments(getContract, duplicate, true, MAPPER));
            assertTrue(failure.getMessage().contains("重复"));
        }
        assertThrows(IllegalArgumentException.class, () -> HttpApiMcpToolContract.bindArguments(
                getContract, Map.of("projectId", 42, "queryParams.undeclared", 1), false, MAPPER));
    }

    @Test
    void projectsFlatPostBodyFieldsAndInjectsPairedBodyPagingDefaultsWhenReadOnly() throws Exception {
        JsonNode postReadContract = MAPPER.readTree("""
                {
                  "identity": {
                    "method": "POST",
                    "routeTemplate": "/api/hr/staff/queryPage",
                    "mappingConditions": { "consumes": ["application/json"], "produces": ["application/json"], "conditions": [] }
                  },
                  "parameters": [],
                  "requestBody": {
                    "required": true,
                    "contentTypes": ["application/json"],
                    "schema": {
                      "type": "object",
                      "properties": {
                        "deptIds": { "type": "array", "items": { "type": "integer" } },
                        "pageNo": { "type": "integer" },
                        "pageSize": { "type": "integer" }
                      },
                      "required": ["deptIds"]
                    }
                  },
                  "responses": [
                    { "status": "200", "schema": { "type": "object" }, "contentTypes": ["application/json"] }
                  ],
                  "authentication": { "state": "UNKNOWN", "schemes": [], "requiredHeaderNames": [] },
                  "sideEffect": "READ_ONLY"
                }
                """);

        ObjectNode schema = HttpApiMcpToolContract.inputSchema(postReadContract, Map.of("deptIds", "部门ID列表"), MAPPER);
        assertTrue(schema.path("properties").has("deptIds"));
        assertEquals(List.of("deptIds"), MAPPER.convertValue(schema.get("required"), List.class));

        HttpApiMcpToolContract.BoundInvocation bound = HttpApiMcpToolContract.bindArguments(
                postReadContract, Map.of("deptIds", 101), true, MAPPER);
        assertEquals("POST", bound.request().method());
        assertEquals(Map.of("deptIds", List.of(101), "pageNo", 1, "pageSize", 10), bound.jsonBody());
        for (var duplicate : List.<Map<String, Object>>of(
                Map.of("body.deptIds", 1, "deptIds", 2),
                Map.of("body", Map.of("deptIds", 1), "body.deptIds", 2),
                Map.of("body", Map.of("deptIds", 1), "deptIds", 2))) {
            assertThrows(IllegalArgumentException.class,
                    () -> HttpApiMcpToolContract.bindArguments(postReadContract, duplicate, true, MAPPER));
        }
        var firstNull = new java.util.LinkedHashMap<String, Object>();
        firstNull.put("body.deptIds", null);
        firstNull.put("deptIds", 2);
        assertThrows(IllegalArgumentException.class,
                () -> HttpApiMcpToolContract.bindArguments(postReadContract, firstNull, true, MAPPER));
        var complete = Map.of("deptIds", List.of(101));
        var whole = HttpApiMcpToolContract.bindArguments(postReadContract, Map.of("body", complete), true, MAPPER);
        assertEquals(complete, whole.jsonBody());
        assertThrows(IllegalArgumentException.class, () -> HttpApiMcpToolContract.bindArguments(
                postReadContract, Map.of("body", complete, "body.pageNo", 2), true, MAPPER));
        assertThrows(IllegalArgumentException.class, () -> HttpApiMcpToolContract.bindArguments(
                postReadContract, Map.of("body", complete, "unknown", 1), true, MAPPER));

        ObjectNode reserved = postReadContract.deepCopy();
        ((ObjectNode) reserved.path("identity")).put("routeTemplate", "/api/hr/{body}/queryPage");
        reserved.putArray("parameters").addObject().put("name", "body").put("location", "PATH")
                .put("required", true).putObject("schema").put("type", "string");
        var separate = HttpApiMcpToolContract.bindArguments(reserved,
                Map.of("pathParams.body", "staff", "body", complete), true, MAPPER);
        assertEquals("/api/hr/staff/queryPage", separate.request().encodedRoute());
        assertEquals(complete, separate.jsonBody());
    }

    @Test
    void fallsBackToStructuredEnvelopeWhenPathAndQueryNamesCollide() throws Exception {
        JsonNode colliding = MAPPER.readTree("""
                {
                  "identity": {
                    "method": "PUT",
                    "routeTemplate": "/api/orders/{id}",
                    "mappingConditions": { "consumes": ["application/json"], "produces": ["application/json"], "conditions": [] }
                  },
                  "parameters": [
                    { "name": "id", "location": "PATH", "required": true, "schema": { "type": "string" } },
                    { "name": "id", "location": "QUERY", "required": false, "schema": { "type": "string" } }
                  ],
                  "requestBody": {
                    "required": true,
                    "contentTypes": ["application/json"],
                    "schema": {
                      "type": "array",
                      "items": { "type": "string" }
                    }
                  },
                  "responses": [
                    { "status": "200", "schema": { "type": "object" }, "contentTypes": ["application/json"] }
                  ],
                  "authentication": { "state": "UNKNOWN", "schemes": [], "requiredHeaderNames": [] },
                  "sideEffect": "WRITE"
                }
                """);

        ObjectNode schema = HttpApiMcpToolContract.inputSchema(colliding, Map.of(), MAPPER);
        assertTrue(schema.path("properties").has("pathParams"));
        assertTrue(schema.path("properties").has("queryParams"));
        assertTrue(schema.path("properties").has("body"));
        assertEquals("WRITE", HttpApiMcpToolContract.riskLevel(colliding));

        HttpApiMcpToolContract.BoundInvocation bound = HttpApiMcpToolContract.bindArguments(
                colliding,
                Map.of("pathParams", Map.of("id", "ord-1"), "queryParams", Map.of("id", "trace-9"), "body", "item-a"),
                true, MAPPER);
        assertEquals("/api/orders/ord-1", bound.request().encodedRoute());
        assertEquals("trace-9", bound.request().queryParams().get("id"));
        assertEquals(List.of("item-a"), bound.jsonBody());
        var independent = HttpApiMcpToolContract.bindArguments(colliding, Map.of("pathParams.id", "ord-1",
                "queryParams.id", "trace-9", "body", List.of("item-a")), false, MAPPER);
        assertEquals(bound, independent);
        assertThrows(IllegalArgumentException.class, () -> HttpApiMcpToolContract.bindArguments(
                colliding, Map.of("pathParams.id", "ord-1", "id", "ambiguous", "body", "item-a"), false, MAPPER));
    }

    @Test
    void agentCapabilityScopeAcceptsHttpApiKeysInIncludeExcludeWritesAndPins() {
        String key = "HTTP_API:http-api:erp:default:" + "a".repeat(64);
        String pin = "b".repeat(64);
        AgentCapabilityScope scope = new AgentCapabilityScope(
                "erp", "CUSTOM", "READ",
                Map.of("project-module:m_quality", "READ"),
                Set.of(key),
                Set.of(),
                Map.of(key, pin),
                Map.of(key, List.of(pin)));
        assertTrue(scope.permits("erp", key, false, Set.of("project-module:m_quality"), pin));
        assertFalse(scope.permits("erp", key, false, Set.of("project-module:m_quality"), "c".repeat(64)));
    }
}

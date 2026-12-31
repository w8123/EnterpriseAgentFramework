package com.enterprise.ai.control.mcp.infrastructure.runtime;

import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.mcp.application.port.McpContractResolutionException;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HttpApiItemContractResolverTest {

    private CapabilityProxyClient capabilityProxyClient;
    private ObjectMapper objectMapper;
    private HttpApiItemContractResolver resolver;

    @BeforeEach
    void setUp() {
        capabilityProxyClient = mock(CapabilityProxyClient.class);
        objectMapper = new ObjectMapper();
        resolver = new HttpApiItemContractResolver(capabilityProxyClient, objectMapper);
    }

    @Test
    void projectsAcceptedConfirmedHttpApiWithSemanticHintsAndFrozenContractHash() throws Exception {
        String qualifiedName = "http-api:erp:default:8f4e2b91c01234567890abcdef1234567890abcdef1234567890abcdef123456";
        JsonNode contract = objectMapper.readTree("""
                {
                  "identity": {
                    "method": "POST",
                    "routeTemplate": "/api/quality/defect/query",
                    "mappingConditions": { "consumes": ["application/json"], "produces": ["application/json"], "conditions": [] }
                  },
                  "parameters": [],
                  "requestBody": {
                    "required": false,
                    "contentTypes": ["application/json"],
                    "schema": {
                      "type": "object",
                      "properties": {
                        "orgId": { "type": "string" },
                        "pageIndex": { "type": "integer" }
                      }
                    }
                  },
                  "responses": [
                    { "status": "200", "schema": { "type": "object" }, "contentTypes": ["application/json"] }
                  ],
                  "authentication": { "state": "NONE", "schemes": [], "requiredHeaderNames": [] },
                  "sideEffect": "READ_ONLY"
                }
                """);
        String hash = "b".repeat(64);
        HttpApiConsoleContracts.McpContractView view = new HttpApiConsoleContracts.McpContractView(
                HttpApiConsoleContracts.VERSION,
                101L,
                qualifiedName,
                7L,
                "erp",
                "default",
                "POST",
                "/api/quality/defect/query",
                true,
                "ACCEPTED",
                null,
                hash,
                hash,
                "e".repeat(64),
                contract,
                true,
                null,
                true,
                "质量管理",
                "查询质量缺陷台账（支持按组织与分页过滤）",
                Map.of("orgId", "所属组织编码", "pageIndex", "页码，从 1 开始"));

        when(capabilityProxyClient.getHttpApiMcpContract(Map.of("qualifiedName", qualifiedName)))
                .thenReturn(ResponseEntity.ok(view));

        McpToolProjection projection = resolver.resolve(qualifiedName);

        assertEquals(McpPublicationItemKind.HTTP_API, projection.sourceKind());
        assertEquals(qualifiedName, projection.sourceRef());
        assertNull(projection.workflowVersionId());
        assertEquals("READ", projection.riskLevel());
        assertEquals("READ", projection.minimumRiskLevel());
        assertTrue(projection.hasTrustedRiskContract());
        assertEquals(hash, projection.capabilityContractHash());
        assertTrue(projection.name().startsWith("post_api_quality_defect_query_"));
        assertTrue(projection.description().contains("[质量管理] 查询质量缺陷台账"));
        assertTrue(projection.description().contains("POST /api/quality/defect/query"));

        JsonNode schema = objectMapper.readTree(projection.inputSchemaJson());
        assertEquals("所属组织编码", schema.at("/properties/orgId/description").asText());
        assertEquals("页码，从 1 开始", schema.at("/properties/pageIndex/description").asText());
    }

    @Test
    void rejectsUnacceptedOrDriftedOrUnconfirmedHttpApiContracts() throws Exception {
        String qualifiedName = "http-api:erp:default:1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef";
        JsonNode contract = objectMapper.readTree("""
                {
                  "identity": {
                    "method": "GET",
                    "routeTemplate": "/api/orders/{id}",
                    "mappingConditions": { "consumes": [], "produces": ["application/json"], "conditions": [] }
                  },
                  "parameters": [
                    { "name": "id", "location": "PATH", "required": true, "schema": { "type": "string" } }
                  ],
                  "requestBody": null,
                  "responses": [
                    { "status": "200", "schema": { "type": "object" }, "contentTypes": ["application/json"] }
                  ],
                  "authentication": { "state": "NONE", "schemes": [], "requiredHeaderNames": [] },
                  "sideEffect": "READ_ONLY"
                }
                """);

        // 1. OBSERVED (unaccepted)
        when(capabilityProxyClient.getHttpApiMcpContract(any())).thenReturn(ResponseEntity.ok(
                new HttpApiConsoleContracts.McpContractView(
                        HttpApiConsoleContracts.VERSION, 1L, qualifiedName, 7L, "erp", "default",
                        "GET", "/api/orders/{id}", true, "OBSERVED", "尚未接纳",
                        "c".repeat(64), null, "e".repeat(64), contract, true, null,
                        false, null, null, Map.of())));
        assertEquals("MCP_HTTP_API_SOURCE_NOT_READY",
                assertThrows(McpContractResolutionException.class, () -> resolver.resolve(qualifiedName)).code());

        // 2. Contract drift (candidateContractHash != acceptedContractHash)
        when(capabilityProxyClient.getHttpApiMcpContract(any())).thenReturn(ResponseEntity.ok(
                new HttpApiConsoleContracts.McpContractView(
                        HttpApiConsoleContracts.VERSION, 1L, qualifiedName, 7L, "erp", "default",
                        "GET", "/api/orders/{id}", true, "ACCEPTED", "契约已变化",
                        "b".repeat(64), "a".repeat(64), "e".repeat(64), contract, true, null,
                        false, null, null, Map.of())));
        assertEquals("MCP_HTTP_API_SOURCE_NOT_READY",
                assertThrows(McpContractResolutionException.class, () -> resolver.resolve(qualifiedName)).code());

        // 3. Unconfirmed source
        when(capabilityProxyClient.getHttpApiMcpContract(any())).thenReturn(ResponseEntity.ok(
                new HttpApiConsoleContracts.McpContractView(
                        HttpApiConsoleContracts.VERSION, 1L, qualifiedName, 7L, "erp", "default",
                        "GET", "/api/orders/{id}", false, "ACCEPTED", "来源待确认",
                        "a".repeat(64), "a".repeat(64), "e".repeat(64), contract, true, null,
                        false, null, null, Map.of())));
        assertEquals("MCP_HTTP_API_SOURCE_NOT_READY",
                assertThrows(McpContractResolutionException.class, () -> resolver.resolve(qualifiedName)).code());
    }
}

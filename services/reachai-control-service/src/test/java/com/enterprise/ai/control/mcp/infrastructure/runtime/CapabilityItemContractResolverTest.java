package com.enterprise.ai.control.mcp.infrastructure.runtime;

import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.mcp.application.port.McpContractResolutionException;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CapabilityItemContractResolverTest {

    private CapabilityProxyClient capabilityProxyClient;
    private CapabilityItemContractResolver resolver;

    @BeforeEach
    void setUp() {
        capabilityProxyClient = mock(CapabilityProxyClient.class);
        resolver = new CapabilityItemContractResolver(capabilityProxyClient, new ObjectMapper());
    }

    private Map<String, Object> definition(String qualifiedName,
                                           String title,
                                           String aiDescription,
                                           String parametersJson,
                                           String sideEffect) {
        Map<String, Object> body = new LinkedHashMap<>();
        String code = qualifiedName.substring(0, qualifiedName.indexOf(':'));
        body.put("projectId", "orders".equals(code) ? 7L : 8L);
        body.put("projectCode", code);
        body.put("assetId", 82L);
        body.put("assetType", "BUSINESS_METHOD");
        body.put("name", qualifiedName.replaceAll("[^A-Za-z0-9_]+", "_").replaceAll("_+", "_"));
        body.put("title", title);
        body.put("description", "raw description");
        body.put("aiDescription", aiDescription);
        body.put("parametersJson", parametersJson);
        body.put("contractHash", "a".repeat(64));
        body.put("sourceAvailability", "READY");
        body.put("sideEffect", sideEffect);
        body.put("enabled", Boolean.TRUE);
        body.put("qualifiedName", qualifiedName);
        return body;
    }

    @Test
    void supportedKindIsCapability() {
        assertEquals(McpPublicationItemKind.CAPABILITY, resolver.supportedKind());
    }

    @Test void externalSnapshotsRejectUnknownOwnershipAndMissingOrLossyIdentity() {
        for (String key : java.util.List.of("projectId", "projectCode", "assetId", "assetType", "qualifiedName")) {
            var body = definition("orders:list", "订单", "订单", "[]", "READ");
            body.remove(key);
            assertThrows(McpContractResolutionException.class, () -> resolver.project("orders:list", null, null, body));
        }
        var body = definition("orders:list", "订单", "订单", "[]", "READ");
        assertThrows(McpContractResolutionException.class, () -> resolver.project("erp:list", null, null, body));
        assertThrows(McpContractResolutionException.class, () -> resolver.project("orders:other", null, null, body));
        for (Object invalid : java.util.List.of(0, -2, "82", 82.1, new java.math.BigInteger("18446744073709551698"))) {
            body.put("assetId", invalid);
            assertThrows(McpContractResolutionException.class, () -> resolver.project("orders:list", null, null, body));
        }
    }

    @Test void externalSnapshotsPinAssetIdentityWithoutChangingInternalReleaseDigests() {
        var body = definition("orders:list", "订单", "订单", "[]", "READ");
        assertEquals(82L, resolver.project("orders:list", null, null, body).businessMethodAssetId());
        org.junit.jupiter.api.Assertions.assertNull(resolver.project("orders:list", 7L, "orders", body).businessMethodAssetId());
    }

    @Test
    void parameterArrayBecomesObjectSchemaWithPropertiesAndRequired() {
        String parametersJson = """
                [
                  {"name":"orderId","type":"string","description":"订单 ID","required":true},
                  {"name":"reason","type":"string"}
                ]
                """;
        when(capabilityProxyClient.getToolDefinition("orders:order.cancel"))
                .thenReturn(ResponseEntity.ok(definition("orders:order.cancel", "取消订单",
                        "AI 取消订单说明", parametersJson, "IRREVERSIBLE")));

        McpToolProjection projection = resolver.resolve("orders:order.cancel");

        assertEquals("orders_order_cancel", projection.name());
        assertEquals("AI 取消订单说明", projection.description());
        assertEquals("IRREVERSIBLE", projection.riskLevel());
        assertEquals("IRREVERSIBLE", projection.minimumRiskLevel());
        assertTrue(projection.hasTrustedRiskContract());
        assertEquals(McpPublicationItemKind.CAPABILITY, projection.sourceKind());
        assertEquals("orders:order.cancel", projection.sourceRef());
        assertTrue(projection.workflowVersionId() == null);
        String expectedSchema = """
                {"type":"object","properties":{"orderId":{"type":"string","description":"订单 ID"},"reason":{"type":"string"}},"required":["orderId"]}""";
        assertEquals(expectedSchema, projection.inputSchemaJson());
    }

    @Test
    void nestedParameterChildrenBecomeObjectProperties() {
        String parametersJson = """
                [
                  {"name":"query","type":"object","required":true,"children":[
                    {"name":"keyword","type":"string","required":true},
                    {"name":"limit","type":"integer"}
                  ]}
                ]
                """;
        when(capabilityProxyClient.getToolDefinition("orders:order.search"))
                .thenReturn(ResponseEntity.ok(definition("orders:order.search", "搜索订单", null,
                        parametersJson, "READ_ONLY")));

        McpToolProjection projection = resolver.resolve("orders:order.search");

        String expectedSchema = """
                {"type":"object","properties":{"query":{"type":"object","properties":{"keyword":{"type":"string"},"limit":{"type":"integer"}},"required":["keyword"]}},"required":["query"]}""";
        assertEquals(expectedSchema, projection.inputSchemaJson());
        assertEquals("READ", projection.riskLevel());
    }

    @Test
    void sdkDottedDtoFieldsAreNestedUnderTheirDeclaredObjectParameter() throws Exception {
        String parametersJson = """
                [
                  {"name":"pageReqVO.name","type":"string","description":"产品名称","required":true},
                  {"name":"pageReqVO","type":"object","required":true},
                  {"name":"pageReqVO.categoryId","type":"number"},
                  {"name":"tags","type":"array","metadata":{"itemsType":"string"}},
                  {"name":"legacy.key","type":"string"}
                ]
                """;
        when(capabilityProxyClient.getToolDefinition("erp:product.page"))
                .thenReturn(ResponseEntity.ok(definition("erp:product.page", "查询产品", null,
                        parametersJson, "READ")));

        var schema = new ObjectMapper().readTree(resolver.resolve("erp:product.page").inputSchemaJson());
        assertEquals("object", schema.path("properties").path("pageReqVO").path("type").asText());
        assertEquals("产品名称", schema.path("properties").path("pageReqVO")
                .path("properties").path("name").path("description").asText());
        assertEquals("name", schema.path("properties").path("pageReqVO").path("required").get(0).asText());
        assertTrue(schema.path("properties").path("pageReqVO").path("properties").has("categoryId"));
        assertTrue(!schema.path("properties").has("pageReqVO.name"));
        assertTrue(schema.path("properties").has("legacy.key"));
        assertEquals("string", schema.path("properties").path("tags").path("items").path("type").asText());
        assertEquals("pageReqVO", schema.path("required").get(0).asText());
    }

    @Test
    void arrayOfObjectParametersKeepsItsArrayShapeAndItemRequirements() throws Exception {
        String parametersJson = """
                [{"name":"items","type":"array","children":[
                  {"name":"productId","type":"number","required":true}
                ]}]
                """;
        when(capabilityProxyClient.getToolDefinition("erp:items"))
                .thenReturn(ResponseEntity.ok(definition("erp:items", "物品", null, parametersJson, "READ")));
        var items = new ObjectMapper().readTree(resolver.resolve("erp:items").inputSchemaJson())
                .path("properties").path("items");
        assertEquals("array", items.path("type").asText());
        assertEquals("object", items.path("items").path("type").asText());
        assertEquals("number", items.path("items").path("properties").path("productId").path("type").asText());
        assertEquals("productId", items.path("items").path("required").get(0).asText());
    }

    @Test
    void jsonSchemaObjectParametersPassThroughVerbatim() {
        String parametersJson = """
                {"type":"object","properties":{"amount":{"type":"number"}},"required":["amount"]}
                """;
        when(capabilityProxyClient.getToolDefinition("orders:order.refund"))
                .thenReturn(ResponseEntity.ok(definition("orders:order.refund", "退款", null,
                        parametersJson, "IDEMPOTENT_WRITE")));

        McpToolProjection projection = resolver.resolve("orders:order.refund");

        assertEquals("{\"type\":\"object\",\"properties\":{\"amount\":{\"type\":\"number\"}},\"required\":[\"amount\"]}",
                projection.inputSchemaJson());
        assertEquals("WRITE", projection.riskLevel());
    }

    @Test
    void missingAiDescriptionFallsBackToTitle() {
        when(capabilityProxyClient.getToolDefinition("orders:order.detail"))
                .thenReturn(ResponseEntity.ok(definition("orders:order.detail", "订单详情", null,
                        "[{\"name\":\"id\",\"type\":\"string\",\"required\":true}]", "NONE")));

        McpToolProjection projection = resolver.resolve("orders:order.detail");

        assertEquals("订单详情", projection.description());
        assertEquals("READ", projection.riskLevel());
    }

    @Test
    void missingAiDescriptionAndTitleFallsBackToRawDescription() {
        when(capabilityProxyClient.getToolDefinition("orders:order.note"))
                .thenReturn(ResponseEntity.ok(definition("orders:order.note", null, null,
                        "[{\"name\":\"id\",\"type\":\"string\",\"required\":true}]", "WRITE")));

        McpToolProjection projection = resolver.resolve("orders:order.note");

        assertEquals("raw description", projection.description());
    }

    @Test
    void blankSideEffectCannotEstablishTheRiskFloor() {
        when(capabilityProxyClient.getToolDefinition("orders:order.update"))
                .thenReturn(ResponseEntity.ok(definition("orders:order.update", "更新订单", null,
                        "[{\"name\":\"id\",\"type\":\"string\",\"required\":true}]", "")));

        assertEquals("MCP_CAPABILITY_RISK_UNRESOLVABLE", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve("orders:order.update")).code());
    }

    @Test
    void toolNameWithInvalidCharactersIsSanitized() {
        when(capabilityProxyClient.getToolDefinition("orders:team.memory.resolve"))
                .thenReturn(ResponseEntity.ok(definition("orders:team.memory.resolve", "团队记忆", null,
                        "[{\"name\":\"key\",\"type\":\"string\",\"required\":true}]", "READ_ONLY")));

        McpToolProjection projection = resolver.resolve("orders:team.memory.resolve");

        assertEquals("orders_team_memory_resolve", projection.name());
    }

    @Test
    void missingParametersJsonFailsResolution() {
        when(capabilityProxyClient.getToolDefinition("orders:order.broken"))
                .thenReturn(ResponseEntity.ok(definition("orders:order.broken", "坏契约", null, null, "WRITE")));

        McpContractResolutionException exception = assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve("orders:order.broken"));
        assertEquals("MCP_CAPABILITY_SCHEMA_UNRESOLVABLE", exception.code());
        assertEquals("orders:order.broken", exception.sourceRef());
    }

    @Test
    void disabledToolFailsResolution() {
        Map<String, Object> body = definition("orders:order.frozen", "冻结订单", null,
                "[{\"name\":\"id\",\"type\":\"string\"}]", "WRITE");
        body.put("enabled", Boolean.FALSE);
        when(capabilityProxyClient.getToolDefinition("orders:order.frozen"))
                .thenReturn(ResponseEntity.ok(body));

        McpContractResolutionException exception = assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve("orders:order.frozen"));
        assertEquals("MCP_CAPABILITY_TOOL_DISABLED", exception.code());
    }

    @Test
    void non2xxLookupResponseReportsToolNotFound() {
        when(capabilityProxyClient.getToolDefinition("orders:order.missing"))
                .thenReturn(ResponseEntity.status(404).build());

        McpContractResolutionException exception = assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve("orders:order.missing"));
        assertEquals("MCP_CAPABILITY_TOOL_NOT_FOUND", exception.code());
        assertTrue(exception.getMessage().contains("orders:order.missing"));
    }

    @Test
    void feignNotFoundReportsToolNotFound() {
        feign.Request request = feign.Request.create(
                feign.Request.HttpMethod.GET,
                "/internal/capability/tools/orders:order.missing",
                Map.of(),
                null,
                java.nio.charset.StandardCharsets.UTF_8,
                null);
        when(capabilityProxyClient.getToolDefinition(anyString()))
                .thenThrow(new feign.FeignException.NotFound("not found", request, null, Map.of()));

        McpContractResolutionException exception = assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve("orders:order.missing"));
        assertEquals("MCP_CAPABILITY_TOOL_NOT_FOUND", exception.code());
    }

    @Test
    void blankSourceRefFailsResolution() {
        McpContractResolutionException exception = assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve("  "));
        assertEquals("MCP_REQUIRED_FIELD", exception.code());
    }

    @Test void publicationFreezesOwnerHashAndRefusesSourceDrift() {
        Map<String, Object> body = definition("orders:read", "查询", "业务查询", "[]", "READ_ONLY");
        body.put("qualifiedName", "orders:read");
        when(capabilityProxyClient.getToolDefinition("orders:read")).thenReturn(ResponseEntity.ok(body));
        assertEquals("a".repeat(64), resolver.resolve("orders:read").capabilityContractHash());
        body.put("sourceAvailability", "CONTRACT_DRIFT");
        assertEquals("MCP_CAPABILITY_SOURCE_NOT_READY", assertThrows(McpContractResolutionException.class,
                () -> resolver.resolve("orders:read")).code());
    }
}

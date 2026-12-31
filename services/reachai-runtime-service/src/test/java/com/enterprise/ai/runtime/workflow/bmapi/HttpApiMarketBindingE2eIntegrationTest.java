package com.enterprise.ai.runtime.workflow.bmapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import static org.junit.jupiter.api.Assertions.*;

/** Catalog discovery never grants permission to create project HTTP API assets. */
class HttpApiMarketBindingE2eIntegrationTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules()
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    @Test void catalogOnlyExposesDiscoveryAndRefusesProjectIntegrationWrites() throws Exception {
        try (var fixture = new BusinessMethodWorkflowMcpE2eIntegrationTest.Fixture(json)) {
            fixture.start(); fixture.prepareMarketSurface();
            var entries = fixture.multiSourcePublicRequest("GET", "/api/api-market/entries?current=1&size=24", null);
            assertEquals(200, entries.statusCode());
            assertEquals(2, json.readTree(entries.body()).path("total").asInt(), "real catalog pagination total must match its two seeded entries");
            assertEquals(2, json.readTree(entries.body()).path("records").size());
            assertEquals(200, fixture.multiSourcePublicRequest("GET", "/api/api-market/entries/isolated-orders-alpha", null).statusCode());
            var integrated = fixture.multiSourcePublicRequest("POST", "/api/api-market/entries/isolated-orders-alpha/integrations",
                    Map.of("projectId", 41L, "projectCode", "orders", "environment", "DEVELOPMENT",
                            "versionId", 21L, "operationIds", List.of(31L)));
            assertTrue(integrated.statusCode() >= 400 && integrated.statusCode() < 500);
            assertTrue(assets(fixture).isEmpty());
            for (var command : List.<Map<String, Object>>of(Map.of("status", "READY"), Map.of("status", "READY", "verification", "VERIFIED"))) {
                var forged = fixture.multiSourcePublicRequest("PUT", "/api/api-market/integrations/1/status", command);
                assertTrue(forged.statusCode() >= 400 && forged.statusCode() < 500);
                assertTrue(assets(fixture).isEmpty());
            }
            assertEquals(0, fixture.marketEvidence().get("upstreamRequests"), "catalog intake must never dispatch");
        }
    }

    @Test void oldSelectionsAndForgedFactsCannotWriteOwners() throws Exception {
        try (var f = new BusinessMethodWorkflowMcpE2eIntegrationTest.Fixture(json)) {
            f.start(); f.prepareMarketSurface(); Map<String, Object> valid = selection(21L, 31L);
            List<Map<String, Object>> invalid = new java.util.ArrayList<>();
            for (var change : List.of(Map.of("projectId", 999999L), Map.of("projectCode", "foreign"),
                    Map.of("environment", "PRODUCTION"), Map.of("versionId", 22L), Map.of("operationIds", List.of(32L)),
                    Map.of("operationIds", List.of()), Map.of("operationIds", List.of(31L, 31L)),
                    Map.of("qualifiedName", "http-api:forged"), Map.of("origin", "http://forged.invalid"),
                    Map.of("authMode", "NONE"), Map.of("status", "READY"), Map.of("verification", Map.of("status", "VERIFIED")))) {
                var request = new LinkedHashMap<String, Object>(valid); request.putAll(change); invalid.add(request);
            }
            var missingVersion = new LinkedHashMap<>(valid); missingVersion.remove("versionId"); invalid.add(missingVersion);
            for (var request : invalid) {
                var response = f.multiSourcePublicRequest("POST", "/api/api-market/entries/isolated-orders-alpha/integrations", request);
                assertTrue(response.statusCode() >= 400 && response.statusCode() < 500, "invalid selection must reject: " + request.keySet());
                assertEquals(0, assets(f).size()); assertEquals(0, f.marketEvidence().get("upstreamRequests"));
            }
            var absent = f.multiSourcePublicRequest("POST", "/api/api-market/entries/not-present/integrations", valid);
            assertTrue(absent.statusCode() >= 400 && absent.statusCode() < 500);
        }
    }

    @Test void unboundMarketRefAndRetiredHttpConfigRejectBeforeUpstream() throws Exception {
        try (var f = new BusinessMethodWorkflowMcpE2eIntegrationTest.Fixture(json)) {
            f.start(); f.prepareMarketSurface();
            for (String placement : List.of("top", "nested")) {
                String rawGraph = f.marketSaveRawDraft(placement);
                boolean retiredConfig = "nested".equals(placement);
                if (!retiredConfig) {
                    String validation = json.writeValueAsString(f.marketValidate());
                    assertTrue(validation.contains("GRAPH_HTTP_API_MARKET_BINDING_REQUIRED"), validation);
                    assertTrue(((Number)f.marketPublishAttempt("v1.0.0").get("httpStatus")).intValue() >= 400);
                }
                // Send the original graph directly even if the working copy rejected it.
                String debug = json.writeValueAsString(f.marketRawDebug(rawGraph));
                assertTrue(debug.contains(retiredConfig
                        ? "RUNTIME_GRAPH_NODE_CONFIG_UNSUPPORTED" : "RUNTIME_HTTP_API_MARKET_BINDING_REQUIRED"), debug);
                assertEquals(0, f.marketEvidence().get("upstreamRequests"));
            }
            String ordinaryGraph = f.marketSaveRawDraft("ordinary");
            assertFalse(json.writeValueAsString(f.marketValidate()).contains("GRAPH_HTTP_API_MARKET_BINDING_REQUIRED"));
            String ordinary = json.writeValueAsString(f.marketRawDebug(ordinaryGraph));
            assertFalse(ordinary.contains("RUNTIME_HTTP_API_MARKET_BINDING_REQUIRED"));
            assertTrue(ordinary.contains("RUNTIME_GRAPH_EXECUTED"), ordinary);
            assertEquals(1, f.marketEvidence().get("upstreamRequests"), "ordinary raw HTTP retains its existing isolated upstream behavior");
            evidence("raw-market-ref-refusals", Map.of("upstreamRequests", f.marketEvidence().get("upstreamRequests")));
        }
    }

    private Map<String, Object> selection(long version, long operation) {
        return Map.of("projectId", 41L, "projectCode", "orders", "environment", "DEVELOPMENT", "versionId", version,
                "operationIds", List.of(operation), "note", "隔离市场来源选择");
    }
    @SuppressWarnings("unchecked") private List<Map<String, Object>> assets(BusinessMethodWorkflowMcpE2eIntegrationTest.Fixture f) { return (List<Map<String, Object>>)f.marketEvidence().get("assets"); }
    private void evidence(String name, Map<String, Object> value) throws Exception {
        String directory = System.getProperty("bmapi.market.evidence"); if (directory == null) return;
        Path path = Path.of(directory).toAbsolutePath().resolve(name + ".json"); Files.createDirectories(path.getParent());
        assertFalse(Files.exists(path), "never replace earlier evidence");
        Files.writeString(path, json.writerWithDefaultPrettyPrinter().writeValueAsString(value), StandardCharsets.UTF_8);
    }
}

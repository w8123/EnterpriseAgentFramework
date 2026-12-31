package com.enterprise.ai.capability.catalog.httpapi;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.common.capability.HttpApiRequestPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Manual HTTP API source on real H2/MyBatis: creation, confirmation, survival across scans and removal. */
class ManualHttpApiServicePersistenceTest {
    private final ObjectMapper json = new ObjectMapper();
    private JdbcTemplate jdbc;
    private HttpApiCatalogService catalog;
    private HttpApiAssetService assets;
    private HttpApiInventoryIntakeService intake;
    private ManualHttpApiService manual;
    private TransactionTemplate tx;
    private HttpApiDocumentImportService documents;

    @BeforeEach
    void database() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:manual_http_api_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source);
        for (String function : List.of("JSON_VALID:jsonValid", "JSON_TYPE:jsonType", "SHA2:sha2")) {
            String[] parts = function.split(":");
            jdbc.execute("CREATE ALIAS " + parts[0] + " FOR '" + HttpApiSqlTestFunctions.class.getName() + "." + parts[1] + "'");
        }
        for (String table : List.of("capability_scan_project",
                "capability_http_api_asset", "capability_http_api_source_binding", "capability_http_api_inventory_state",
                "capability_http_api_inventory_member", "capability_http_api_acceptance")) createTable(table);
        MybatisConfiguration config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        for (Class<?> mapper : List.of(ScanProjectMapper.class, HttpApiAssetMapper.class, HttpApiSourceBindingMapper.class,
                HttpApiInventoryStateMapper.class, HttpApiInventoryMemberMapper.class, HttpApiAcceptanceMapper.class)) config.addMapper(mapper);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        SqlSessionTemplate session = new SqlSessionTemplate(factory.getObject());
        var assetMapper = session.getMapper(HttpApiAssetMapper.class);
        var bindings = session.getMapper(HttpApiSourceBindingMapper.class);
        var inventories = session.getMapper(HttpApiInventoryStateMapper.class);
        var members = session.getMapper(HttpApiInventoryMemberMapper.class);
        var projects = session.getMapper(ScanProjectMapper.class);
        assets = new HttpApiAssetService(assetMapper, bindings, new HttpApiContractCanonicalizer(json), projects);
        var states = new HttpApiInventoryStateService(inventories, members);
        intake = new HttpApiInventoryIntakeService(assets, bindings, states);
        manual = new ManualHttpApiService(projects, assets, bindings, states, json);
        catalog = new HttpApiCatalogService(assetMapper, bindings, inventories, members,
                session.getMapper(HttpApiAcceptanceMapper.class), projects, json, new HttpApiContractCanonicalizer(json));
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        documents = new HttpApiDocumentImportService(json, projects, assetMapper, manual, new HttpApiDocumentFetcher(false));
        jdbc.update("INSERT INTO capability_scan_project (id, name, project_code, environment, base_url, context_path, status) "
                + "VALUES (41, 'orders', 'orders', 'dev', 'https://unused.invalid', '/admin-api', 'scanned')");
    }

    @Test
    void unresolvedEffectsCannotBeAcceptedEvenWithAnExplicitBatchOrAConflictingReadLabel() {
        var saved = tx.execute(status -> manual.save(41, new ManualHttpApiService.Request("GET",
                "/stock/deleteById", "READ_ONLY", "openapi", List.of(), null, null, null, null, null, null, null)));
        var detail = catalog.detail(saved.apiId());
        assertEquals("REVIEW_REQUIRED", detail.contract().path("sideEffect").asText());
        assertThrows(HttpApiCatalogService.Conflict.class,
                () -> catalog.accept(saved.apiId(), detail.summary().sourceSetRevision(), "actor-1"));
        var batch = catalog.batchAccept(41, new HttpApiCatalogService.BatchAcceptRequest(
                null, null, null, List.of(saved.apiId()), false, 100), "actor-1");
        assertEquals(0, batch.accepted());
        assertEquals(1, batch.skippedWriteProtected());
        assertNull(catalog.detail(saved.apiId()).acceptedContract());
        var corrected = tx.execute(status -> manual.save(41, new ManualHttpApiService.Request("GET",
                "/stock/deleteById", "IRREVERSIBLE", "openapi", List.of(), null, null, null, null, null, null, null)));
        assertEquals(saved.apiId(), corrected.apiId());
        assertEquals("IRREVERSIBLE", catalog.detail(saved.apiId()).contract().path("sideEffect").asText());
    }

    @Test
    void manualGetIsConfirmedAcceptableCallableAndSurvivesCompleteScans() {
        var result = tx.execute(status -> manual.save(41, new ManualHttpApiService.Request("get", "/erp/stock/{id}",
                "READ_ONLY", "curl", List.of(new ManualHttpApiService.Parameter("warehouseId", "QUERY", "integer", false, "仓库")),
                null, null, new ManualHttpApiService.Authentication("BEARER", null), List.of(), null, null, null)));
        assertNotNull(result);
        assertTrue(result.created());

        var detail = catalog.detail(result.apiId());
        assertEquals("/admin-api/erp/stock/{id}", detail.summary().routeTemplate());
        assertEquals("DISCOVERED", detail.summary().sourceStatus());
        assertTrue(detail.summary().sourceConfirmed(), detail.summary().sourceReason());
        assertEquals(List.of("MANUAL"), detail.summary().sourceKinds());
        assertEquals("粘贴 curl 添加", detail.sources().get(0).sourceLocation());

        var accepted = catalog.accept(result.apiId(), detail.summary().sourceSetRevision(), "actor-1");
        assertEquals("ACCEPTED", accepted.summary().sourceStatus());
        assertNull(HttpApiRequestPolicy.unsupportedReason(accepted.acceptedContract()));

        // A complete, empty OpenAPI inventory and Starter inventory never tombstone the manual source.
        var scope = new HttpApiServiceScope(41L, "orders", "dev");
        tx.execute(status -> intake.observe(scope, HttpApiSourceKind.OPENAPI_SCAN, true, true, List.of(), null));
        tx.execute(status -> intake.observe(scope, HttpApiSourceKind.STARTER_MVC, true, true, List.of(), null));
        assertEquals("ACCEPTED", catalog.detail(result.apiId()).summary().sourceStatus());

        assertEquals(Boolean.TRUE, tx.execute(status -> manual.remove(41, result.apiId())));
        assertEquals("SOURCE_MISSING", catalog.detail(result.apiId()).summary().sourceStatus());
        assertEquals(Boolean.FALSE, tx.execute(status -> manual.remove(41, result.apiId())));
    }

    @Test
    void savingTheSameRouteUpdatesInsteadOfDuplicatingAndWritesCarryABody() {
        var body = json.createObjectNode().put("type", "object");
        body.putObject("properties").putObject("name").put("type", "string");
        var first = tx.execute(status -> manual.save(41, new ManualHttpApiService.Request("POST", "erp/customer/create/",
                null, "form", List.of(), new ManualHttpApiService.RequestBody(null, null, body), null, null, List.of(), null, null, null)));
        var second = tx.execute(status -> manual.save(41, new ManualHttpApiService.Request("POST", "/erp/customer/create",
                "IRREVERSIBLE", "form", List.of(), new ManualHttpApiService.RequestBody("application/json", true, body), "object",
                new ManualHttpApiService.Authentication("API_KEY_HEADER", "X-Api-Key"), List.of(), null, null, null)));
        assertEquals(first.apiId(), second.apiId());
        assertFalse(second.created());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_source_binding WHERE source_kind='MANUAL'", Integer.class));
        var detail = catalog.detail(second.apiId());
        assertTrue(detail.summary().sourceConfirmed(), detail.summary().sourceReason());
        assertEquals("IRREVERSIBLE", detail.contract().path("sideEffect").asText());
        assertEquals("x-api-key", detail.contract().path("authentication").path("requiredHeaderNames").get(0).asText());
    }

    @Test
    void documentPreviewMarksExistingRoutesAndImportedItemsSaveWithTheirOrigin() {
        tx.execute(status -> manual.save(41, new ManualHttpApiService.Request("GET", "/erp/stock/page",
                null, "form", List.of(), null, null, null, List.of(), null, null, null)));
        String doc = """
                {"openapi":"3.0.1","info":{"title":"ERP","version":"1"},"servers":[{"url":"/admin-api"}],
                 "paths":{"/erp/stock/page":{"get":{"summary":"库存分页","tags":["库存"],"responses":{"200":{"description":"ok"}}}},
                          "/erp/stock/export":{"get":{"summary":"导出","parameters":[{"name":"x","in":"query","schema":{"type":"string"}},
                              {"name":"x","in":"query","schema":{"type":"string"}}],"responses":{"200":{"description":"ok"}}}}}}
                """;
        var preview = documents.preview(41, new HttpApiDocumentImportService.PreviewRequest(doc, null, null, null));
        assertEquals("/admin-api", preview.stripPrefix());
        var page = preview.candidates().stream().filter(c -> c.key().equals("GET /erp/stock/page")).findFirst().orElseThrow();
        assertTrue(page.existing());
        assertNull(page.unsupported());
        var export = preview.candidates().stream().filter(c -> c.key().equals("GET /erp/stock/export")).findFirst().orElseThrow();
        assertFalse(export.existing());

        var item = page.request();
        var request = new ManualHttpApiService.Request(item.httpMethod(), item.path(), item.sideEffect(), "openapi",
                item.parameters(), item.requestBody(), item.responseType(), item.authentication(), item.businessGroups(),
                item.summary(), item.description(), item.openApiMedia());
        var saved = tx.execute(status -> manual.save(41, request));
        assertFalse(saved.created());
        assertEquals("从 OpenAPI 文档导入 · 库存分页", catalog.detail(saved.apiId()).sources().get(0).sourceLocation());
        assertThrows(ManualHttpApiService.NotFound.class, () -> documents.preview(999,
                new HttpApiDocumentImportService.PreviewRequest(doc, null, null, null)));
    }

    @Test
    void reimportingTheScannedOpenApiReusesItsAssetAndStillDetectsConflictingInputs() throws Exception {
        var scope = new HttpApiServiceScope(41L, "orders", "dev");
        var media = List.of("application/json");
        var scanned = new HttpApiOperationContract("GET", "/admin-api", "/stock",
                new HttpApiOperationContract.MappingConditions(List.of(), media, List.of()),
                List.of(new HttpApiOperationContract.Parameter("sku", HttpApiParameterLocation.QUERY, true,
                        json.createObjectNode().put("type", "string"), List.of())),
                null, List.of(new HttpApiOperationContract.Response("200", json.createObjectNode().put("type", "object"), media)),
                new HttpApiOperationContract.AuthenticationRequirement(false, "UNKNOWN", List.of(), List.of()), "READ_ONLY");
        var observation = new HttpApiAssetService.ObserveRequest(scope, HttpApiSourceKind.OPENAPI_SCAN,
                "scan:/stock", "stock.json", "v1", scanned);
        tx.execute(status -> intake.observe(scope, HttpApiSourceKind.OPENAPI_SCAN, true, true, List.of(observation), null));
        String doc = """
                {"openapi":"3.0.3","info":{"title":"Stock","version":"1"},
                 "paths":{"/stock":{"get":{"x-reachai-side-effect":"READ_ONLY","parameters":[{"name":"sku","in":"query","required":true,"schema":{"type":"string"}}],
                  "responses":{"200":{"description":"ok","content":{"application/json":{"schema":{"type":"object"}}}}}}}}}
                """;
        var preview = documents.preview(41, new HttpApiDocumentImportService.PreviewRequest(doc, null, null, null));
        var candidate = preview.candidates().get(0);
        assertTrue(candidate.existing());
        var otherMedia = documents.preview(41, new HttpApiDocumentImportService.PreviewRequest(
                doc.replace("application/json", "application/vnd.stock+json"), null, null, null));
        assertNull(otherMedia.candidates().get(0).unsupported());
        assertFalse(otherMedia.candidates().get(0).existing());
        ObjectNode request = json.valueToTree(candidate.request());
        request.put("origin", "openapi");
        var fromUi = json.treeToValue(request, ManualHttpApiService.Request.class);
        var saved = tx.execute(status -> manual.save(41, fromUi));
        assertFalse(saved.created(), "A second API with an empty media mapping must not be created");
        var summary = catalog.detail(saved.apiId()).summary();
        assertEquals(2, summary.activeSourceCount());
        assertEquals("DISCOVERED", summary.sourceStatus());
        ((ObjectNode) request.path("parameters").get(0)).put("type", "integer");
        var changed = json.treeToValue(request, ManualHttpApiService.Request.class);
        var conflict = tx.execute(status -> manual.save(41, changed));
        assertEquals(saved.apiId(), conflict.apiId());
        assertEquals("CONFLICT", catalog.detail(saved.apiId()).summary().sourceStatus());
    }

    @Test
    void previewRejectsTheSameOverlongManualSourceAsSave() {
        String doc = """
                {"openapi":"3.0.1","paths":{"/%s":{"get":{"responses":{"200":{"description":"ok"}}}}}}
                """.formatted("x".repeat(250));
        var candidate = documents.preview(41, new HttpApiDocumentImportService.PreviewRequest(
                doc, null, null, null)).candidates().get(0);
        assertEquals("API 路径过长", candidate.unsupported());
        var error = assertThrows(IllegalArgumentException.class, () -> manual.save(41, candidate.request()));
        assertEquals(candidate.unsupported(), error.getMessage());
    }

    @Test
    void emptySelectionCannotExpandScopeAndWritesRequireExplicitOptInWithIds() {
        var saved = tx.execute(status -> manual.save(41, new ManualHttpApiService.Request(
                "POST", "/erp/apply", "WRITE", "form", List.of(), null, "object", null, List.of(), null, null, null)));
        assertThrows(IllegalArgumentException.class, () -> catalog.batchAccept(41,
                new HttpApiCatalogService.BatchAcceptRequest(null, null, null, List.of(), false, 100), "actor-1"));
        for (var request : List.of(
                new HttpApiCatalogService.BatchAcceptRequest(null, null, null, List.of(saved.apiId()), null, 100),
                new HttpApiCatalogService.BatchAcceptRequest(null, null, null, null, false, 100))) {
            var result = catalog.batchAccept(41, request, "actor-1");
            assertTrue(result.readOnlyOnly());
            assertEquals(1, result.skippedWriteProtected());
            assertEquals(0, result.accepted());
        }
        assertNull(catalog.detail(saved.apiId()).acceptedContract());
        var selected = tx.execute(status -> catalog.batchAccept(41, new HttpApiCatalogService.BatchAcceptRequest(
                null, null, null, List.of(saved.apiId()), false, 100), "actor-1"));
        assertFalse(selected.readOnlyOnly());
        assertEquals(List.of(saved.apiId()), selected.acceptedApiIds());
    }

    @Test
    void rejectsUnsafeOrMalformedInput() {
        for (var request : List.of(
                new ManualHttpApiService.Request("TRACE", "/a", null, null, null, null, null, null, null, null, null, null),
                new ManualHttpApiService.Request("GET", "https://erp.example.com/a", null, null, null, null, null, null, null, null, null, null),
                new ManualHttpApiService.Request("GET", "/a?b=1", null, null, null, null, null, null, null, null, null, null),
                new ManualHttpApiService.Request("GET", "/a/../b", null, null, null, null, null, null, null, null, null, null),
                new ManualHttpApiService.Request("GET", "/a", null, null,
                        List.of(new ManualHttpApiService.Parameter("x", "HEADER", "string", false, null)), null, null, null, null, null, null, null),
                new ManualHttpApiService.Request("GET", "/a", null, null, List.of(), new ManualHttpApiService.RequestBody(null, null,
                        json.createObjectNode().put("type", "object")), null, null, null, null, null, null),
                new ManualHttpApiService.Request("GET", "/a", null, null, null, null, null,
                        new ManualHttpApiService.Authentication("API_KEY_HEADER", "bad header"), null, null, null, null))) {
            assertThrows(IllegalArgumentException.class, () -> tx.execute(status -> manual.save(41, request)), request.toString());
        }
        assertThrows(ManualHttpApiService.NotFound.class, () -> tx.execute(status -> manual.save(999,
                new ManualHttpApiService.Request("GET", "/a", null, null, null, null, null, null, null, null, null, null))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_source_binding", Integer.class));
    }

    private void createTable(String table) throws Exception {
        String baseline = Files.readString(Path.of("../../sql/initV2.sql"));
        var match = Pattern.compile("(?is)CREATE TABLE(?: IF NOT EXISTS)? `?" + table + "`?\\s*\\(.*?;").matcher(baseline);
        assertTrue(match.find(), "baseline missing " + table);
        jdbc.execute(match.group().replaceAll("(?is)\\) ENGINE=.*?;", ");")
                .replaceAll("(?i)CHARACTER SET \\w+", "")
                .replaceAll("(?i)COLLATE \\w+", "")
                .replaceAll("(?i)(KEY\\s+)`([^`]+)`", "$1`" + table + "_$2`")
                .replaceAll("(?i)\\bJSON\\b", "LONGTEXT"));
    }
}

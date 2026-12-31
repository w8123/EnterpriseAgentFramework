package com.enterprise.ai.capability.semantic;

import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodDefinition;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodAssetEntity;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodRevisionEntity;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionParameter;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityRegistration;
import com.enterprise.ai.common.capability.HttpApiConsoleContracts.McpContractView;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectSemanticServiceTest {
    private final SchemaManager schema = new SchemaManager(DatabaseVendor.MYSQL);
    private final ObjectMapper json = new ObjectMapper();
    private ProjectSemanticService service;
    private TransactionTemplate tx;
    private JdbcTemplate db;
    private final BusinessMethodCatalogService methods = mock(BusinessMethodCatalogService.class);
    private final HttpApiCatalogService apis = mock(HttpApiCatalogService.class);

    @BeforeEach
    void database() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(source);
        db.execute(schema.mysqlTableDdl("capability_project_semantics"));
        db.execute(schema.mysqlTableDdl("capability_semantic_card"));
        db.execute("CREATE TABLE capability_scan_project(id BIGINT PRIMARY KEY, project_code VARCHAR(96))");
        db.execute("INSERT INTO capability_scan_project VALUES(1,'shop'),(2,'other')");
        db.execute("CREATE TABLE capability_business_method_asset(project_id BIGINT, qualified_name VARCHAR(320))");
        db.execute("CREATE TABLE capability_http_api_asset(project_id BIGINT, qualified_name VARCHAR(256))");
        db.execute("INSERT INTO capability_business_method_asset VALUES(1,'shop:list')");
        db.execute("ALTER TABLE capability_business_method_asset ADD status VARCHAR(32) DEFAULT 'ACCEPTED'");
        db.execute("INSERT INTO capability_http_api_asset VALUES(1,'shop:stock')");
        service = new ProjectSemanticService(new SemanticStore(new NamedParameterJdbcTemplate(db), json), json,
                new SemanticUsageContracts(methods, apis, json));
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    @Test void oldRemovedOwnersDoNotContributeToSemanticCountsOrSearch() throws Exception {
        save(report());
        db.update("UPDATE capability_business_method_asset SET status='REMOVED'");
        var result = service.get("shop",null,null,null,1,20);
        assertEquals(1, result.path("cardCount").asInt());
        assertEquals(1, result.path("total").asInt());
        assertEquals("shop:stock", result.at("/cards/0/qualifiedName").asText());
        assertEquals(0, service.directory("shop",null,null,"shop:list",1,20).path("total").asInt());
    }

    @Test void removalPrunesOnlyMethodReferencesAndInvalidatesSemanticRevision() throws Exception {
        save(report());
        var sql = new NamedParameterJdbcTemplate(db);
        var removal = new SemanticMethodRemoval(new SemanticStore(sql, json), sql);
        db.update("update capability_project_semantics set disputes_json=?,glossary_json=? where project_id=1",
                """
                [{"qualifiedNames":["shop:list","shop:stock"]},{"qualifiedNames":["shop:list"]},{"id":"other"}]
                """,
                """
                {"glossary":[],"objects":[],"displayItems":[{"status":"MAPPED","bindings":[{"qualifiedName":"shop:list"}]},
                {"status":"MAPPED","bindings":[{"qualifiedName":"shop:stock"}]}]}
                """);
        int old = db.queryForObject("select revision from capability_project_semantics where project_id=1", Integer.class);
        assertThrows(IllegalStateException.class, () -> removal.remove(2L, "shop:list"));
        tx.executeWithoutResult(status -> removal.remove(1L, "shop:list"));
        var project = new SemanticStore(sql, json).load("shop", false);
        assertEquals(old + 1, project.revision());
        assertEquals(0, db.queryForObject("select count(*) from capability_semantic_card where qualified_name='shop:list'", Integer.class));
        assertEquals(2, project.disputes().size());
        assertEquals("shop:stock", project.disputes().at("/0/qualifiedNames/0").asText());
        assertEquals("UNMAPPED", project.displayItems().at("/0/status").asText());
        assertTrue(project.displayItems().at("/0/bindings").isEmpty());
        assertEquals("MAPPED", project.displayItems().at("/1/status").asText());
        tx.executeWithoutResult(status -> removal.remove(1L, "shop:list"));
        assertEquals(project.revision(), new SemanticStore(sql, json).load("shop", false).revision());
    }

    @Test void formalModuleUsesAssetIdAndKindWithoutOverwritingHumanDomains() throws Exception {
        save(report());
        String orders = "m_" + "a".repeat(32), sales = "m_" + "b".repeat(32);
        db.execute("ALTER TABLE capability_business_method_asset ADD id BIGINT DEFAULT 7");
        db.execute("ALTER TABLE capability_business_method_asset ADD accepted_revision_id BIGINT DEFAULT 1");
        db.execute("ALTER TABLE capability_http_api_asset ADD id BIGINT DEFAULT 7");
        db.execute(schema.mysqlTableDdl("capability_project_module"));
        db.execute(schema.mysqlTableDdl("capability_module_assignment"));
        db.execute(schema.mysqlTableDdl("capability_module_reference"));
        for (String id : List.of(orders, sales)) {
            db.update("INSERT INTO capability_project_module VALUES(1, ?, ?, '', 'ACTIVE', 1, NULL, 1)",id,id);
        }
        db.update("INSERT INTO capability_module_assignment VALUES(1,'BUSINESS_METHOD',7,?,1,1,1,1)",orders);
        db.update("INSERT INTO capability_module_reference VALUES(1,'BUSINESS_METHOD',7,?)",sales);
        db.update("INSERT INTO capability_module_assignment VALUES(2,'HTTP_API',7,?,1,1,1,1)",orders);
        for (String scope : List.of("project-module:" + orders, "project-module:" + sales, "orders")) {
            var result = service.get("shop",null,scope,null,1,20);
            assertEquals(1, result.path("total").asInt());
            assertEquals("shop:list", result.at("/cards/0/qualifiedName").asText());
            var projection = service.directory("shop", null, scope, "交易", 1, 150);
            assertEquals(1, projection.path("total").asInt());
            assertEquals("shop:list", projection.at("/cards/0/qualifiedName").asText());
        }
        var loose = service.get("shop",null,"project-module:unclassified",null,1,20);
        assertEquals(1, loose.path("total").asInt());
        assertEquals("shop:stock", loose.at("/cards/0/qualifiedName").asText());
        assertEquals(0, service.get("shop",null,"project-module:"+orders,"仓库",1,20).path("total").asInt());
        db.update("UPDATE capability_project_module SET status='ARCHIVED' WHERE module_key=?",sales);
        assertEquals(0, service.get("shop",null,"project-module:"+sales,null,1,20).path("total").asInt());
        db.execute("UPDATE capability_business_method_asset SET status='UNACCEPTED'");
        assertEquals(0, service.get("shop",null,"project-module:"+orders,null,1,20).path("total").asInt());
        db.execute("UPDATE capability_business_method_asset SET status='ACCEPTED', accepted_revision_id=NULL");
        db.execute("DELETE FROM capability_module_assignment WHERE project_id=1");
        var remaining = service.get("shop",null,"project-module:unclassified",null,1,20);
        assertEquals(1, remaining.path("total").asInt());
        assertEquals("shop:stock", remaining.at("/cards/0/qualifiedName").asText());
        assertEquals(2, service.get("shop",null,null,null,1,20).path("total").asInt());
    }

    private ObjectNode report() throws Exception {
        return (ObjectNode) json.readTree("""
                {"source":"AI","domains":[{"key":"orders","name":"订单","status":"CONNECTED"}],
                 "glossary":[{"key":"paid","term":"已付","category":"STATUS","codeMapping":{"P":"已付"}}],
                 "cards":[{"qualifiedName":"shop:list","assetKind":"BUSINESS_METHOD","domainKey":"orders","summary":"交易明细"},
                          {"qualifiedName":"shop:stock","assetKind":"HTTP_API","summary":"仓库余量","humanLocked":true}],
                 "disputes":[{"id":"cutoff","module":"orders","title":"截止日","question":"是否包括当日？",
                   "options":[{"key":"Y","label":"是","effect":"含当日"},{"key":"N","label":"否"}]}]}
                """);
    }

    private ObjectNode save(ObjectNode body) {
        return tx.execute(status -> service.upsert("shop", body, 9L));
    }

    private void stockContract(String hash) throws Exception {
        when(apis.mcpContracts(1, "shop", List.of("shop:stock"))).thenReturn(Map.of(
                "shop:stock", stockApi("shop:stock", hash)));
    }

    private McpContractView stockApi(String name, String hash) throws Exception {
        var contract = json.readTree("""
                {"identity":{"method":"GET","routeTemplate":"/stock"},"sideEffect":"READ_ONLY",
                 "parameters":[{"name":"state","location":"QUERY","schema":{"type":"integer","enum":[0,1]}},
                               {"name":"monthly","location":"QUERY","schema":{"type":"boolean"}},
                               {"name":"month","location":"QUERY","schema":{"type":"string"}},
                               {"name":"ids","location":"QUERY","schema":{"type":"array","items":{"type":"integer"}}},
                               {"name":"privateId","location":"QUERY","schema":{"type":"integer","x-sensitive":true}}],
                 "authentication":{"state":"NONE"},"responses":[{"contentTypes":["application/json"],"schema":{"type":"object"}}]}
                """);
        return new McpContractView(1, 1L, name, 1L, "shop", "dev", "GET", "/stock", true,
                "ACCEPTED", null, hash, hash, "1", contract, true, null, false, null, null, Map.of());
    }

    private ObjectNode stockUses() throws Exception {
        return (ObjectNode) json.readTree("""
                {"source":"AI","cards":[{"qualifiedName":"shop:stock","assetKind":"HTTP_API",
                 "usages":[{"key":"empty","title":"缺货商品","fixedArgs":{"state":0,"monthly":false},
                            "aliases":["无库存"],"evidence":[{"path":"src/Stock.ts","symbol":"loadEmpty","lines":[42]}]},
                           {"key":"available","title":"有货商品","requiredArgs":["month"],"fixedArgs":{"state":1},
                            "evidence":["docs/stock.md#available"]}]}]}
                """);
    }

    private ObjectNode objectReport() throws Exception {
        return (ObjectNode) json.readTree("""
                {"source":"AI","objects":[{"key":"product","name":"产品","aliases":["商品"],
                  "identifiers":[{"key":"id","name":"内码"},{"key":"name","name":"名称","lookupOnly":true}]}],
                 "cards":[{"qualifiedName":"shop:stock","assetKind":"HTTP_API","evidence":["stock.ts"],
                  "fieldSemantics":[{"path":"qty","object":"product","granularity":"每个商品"}],
                  "accepts":[{"parameter":"ids","object":"product","identifier":"id","multiple":true}],
                  "provides":[{"path":"data.rows[].id","object":"product","identifier":"id","labelPath":"name",
                     "whenField":"bizType","whenValue":10,"evidence":["stock.ts:3"]}],
                  "usages":[{"key":"lookup","title":"按名称查询","requiredArgs":["month"],"evidence":["doc.md"],
                    "accepts":[{"parameter":"month","object":"product","identifier":"name","relation":"SCOPED_LINK"}],
                    "provides":[{"path":"data.id","object":"product","identifier":"id","evidence":["src/Item.java"]}]}]}]}
                """);
    }

    private ObjectNode metricReport() throws Exception {
        return (ObjectNode) json.readTree("""
                {"source":"AI","glossary":[
                  {"key":"fill","term":"满足率","category":"METRIC","unit":"%","measureKind":"RATIO",
                   "polarity":"HIGHER_BETTER","changeMode":"PERCENTAGE_POINT","objectKeys":["product"],
                   "targetTermKey":"goal","evidence":["docs/fulfilment.md#target"]},
                  {"key":"goal","term":"目标满足率","category":"METRIC","unit":"%","measureKind":"RATIO"}],
                 "objects":[{"key":"product","name":"商品","identifiers":[{"key":"id","name":"内码"}],
                   "perspectives":[{"key":"supply","name":"供应","aliases":["供货"],"metricKeys":["fill"],
                                    "evidence":["src/supply.ts"]}]}],
                 "cards":[{"qualifiedName":"shop:stock","assetKind":"HTTP_API",
                   "fieldSemantics":[{"path":"data.items[].rate","object":"product","termKey":"fill","unit":"%",
                     "timeGrain":"MONTH","timeScope":"PERIOD","timePath":"month","timeArg":"month",
                     "labelPath":"name","scopePath":"productNo","reasonPath":"review.reason",
                     "evidence":[{"path":"src/Report.java","lines":[42]}]},
                     {"path":"description","note":"说明"}]}]}
                """);
    }

    private ObjectNode scopeReport() throws Exception {
        var report = metricReport();
        ((ObjectNode) report.at("/cards/0/fieldSemantics/0")).remove("object");
        ((ObjectNode) report.at("/cards/0")).putArray("provides").addObject()
                .put("path","data.items[].productNo").put("object","product").put("identifier","id")
                .putArray("evidence").add("src/Stock.java");
        return report;
    }

    @Test void fillsOnlyTheMatchingExplicitScopeAndReportsEachFieldWithoutExposingEvidence() throws Exception {
        stockContract("a".repeat(64));
        var report = scopeReport();
        var card = (ObjectNode) report.at("/cards/0");
        ((ObjectNode) card.at("/fieldSemantics/0")).put("path","data.items[].kpi.rate");
        card.withArray("fieldSemantics").addObject().put("termKey","fill").put("path","data.total")
                .putArray("evidence").add("src/Total.java");
        var response = save(report);
        var checks = response.get("metricObjectChecks");
        assertEquals(1, checks.get("filledCount").asInt());
        assertEquals(1, checks.get("reviewCount").asInt());
        assertFalse(checks.get("truncated").asBoolean());
        assertEquals("VERIFY_SCOPE",checks.at("/items/0/action").asText());
        assertEquals("data.total",checks.at("/items/0/path").asText());
        assertFalse(checks.at("/items/0").has("object"));
        assertEquals("shop:stock",checks.at("/items/1/qualifiedName").asText());
        assertEquals("data.items[].kpi.rate",checks.at("/items/1/path").asText());
        assertEquals("fill",checks.at("/items/1/termKey").asText());
        assertEquals("FILLED",checks.at("/items/1/action").asText());
        assertEquals("product",checks.at("/items/1/object").asText());
        assertFalse(checks.toString().contains("src/"));
        assertFalse(save(report).get("changed").asBoolean());
        var fields = service.snapshot("shop",null,null).at("/cards/shop:stock/fieldSemantics");
        assertEquals("product",fields.at("/0/object").asText());
        assertFalse(fields.get(2).has("object"));
        var scalar = scopeReport();
        ((ObjectNode) scalar.at("/cards/0/fieldSemantics/0")).put("path","data.rate").put("scopePath","data.id");
        ((ObjectNode) scalar.at("/cards/0/provides/0")).put("path","data.id");
        assertEquals("FILLED",save(scalar).at("/metricObjectChecks/items/0/action").asText());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"conditions","otherRow","inputOnly","usageOnly",
            "conflict","outsideApplicability","conflictingUse","nestedArray","disputed"})
    void noObjectIsGuessedFromApplicabilityArgumentsConditionsOrAnotherRow(String scenario) throws Exception {
        stockContract("a".repeat(64));
        var body = scopeReport();
        var card = (ObjectNode) body.at("/cards/0");
        var output = (ObjectNode) card.at("/provides/0");
        body.withArray("objects").addObject().put("key","warehouse").put("name","仓")
                .putArray("identifiers").addObject().put("key","id").put("name","内码");
        switch (scenario) {
            case "conditions" -> output.put("whenField","type").put("whenValue",1);
            case "otherRow" -> output.put("path","other.items[].productNo");
            case "inputOnly" -> {
                card.putArray("provides");
                card.putArray("accepts").addObject().put("parameter","ids").put("object","product")
                        .put("identifier","id").put("multiple",true).putArray("evidence").add("src/Stock.java");
            }
            case "usageOnly", "conflictingUse" -> {
                var use = card.putArray("usages").addObject().put("key","one").put("title","用法");
                use.putArray("evidence").add("src/One.java");
                if ("usageOnly".equals(scenario)) use.set("provides",card.remove("provides"));
                else use.putArray("provides").add(output.deepCopy().put("object","warehouse"));
            }
            case "conflict" -> card.withArray("provides").add(output.deepCopy().put("object","warehouse"));
            case "outsideApplicability" -> output.put("object","warehouse");
            case "nestedArray" -> {
                ((ObjectNode) card.at("/fieldSemantics/0")).put("path","data[].items[].rate");
                output.put("path","data[].items[].productNo");
            }
            case "disputed" -> {
                body.set("disputes",report().get("disputes"));
                ((ObjectNode) body.at("/disputes/0")).putArray("qualifiedNames").add("shop:stock");
            }
        }
        var result = save(body);
        assertEquals("VERIFY_OBJECT",result.at("/metricObjectChecks/items/0/action").asText(),scenario);
        assertFalse(result.at("/metricObjectChecks/items/0").has("object"),scenario);
        var saved = service.get("shop",null,null,null,1,10).at("/cards/0/fieldSemantics/0");
        assertFalse(saved.has("object"),scenario);
    }

    @Test void objectChecksRespectHumanLocksContractPinsAndExplicitFieldUploads() throws Exception {
        stockContract("a".repeat(64));
        var body = scopeReport().put("source","CONSOLE");
        assertFalse(save(body).has("metricObjectChecks"));
        assertFalse(save(scopeReport()).has("metricObjectChecks"));
        var unlock = json.createObjectNode().put("source","CONSOLE");
        unlock.putArray("cards").addObject().put("qualifiedName","shop:stock").put("humanLocked",false);
        save(unlock);
        stockContract("b".repeat(64));
        var edit = json.createObjectNode().put("source","AI");
        edit.putArray("cards").addObject().put("qualifiedName","shop:stock").put("summary","月报");
        assertFalse(save(edit).has("metricObjectChecks"));
        var saved = service.snapshot("shop",null,null).at("/cards/shop:stock");
        assertEquals("a".repeat(64), saved.get("ioContractHash").asText());
        assertFalse(saved.at("/fieldSemantics/0").has("object"));
        var stale = scopeReport();
        ((ObjectNode) stale.at("/cards/0")).remove("provides");
        assertThrows(IllegalArgumentException.class, () -> save(stale));
        assertFalse(service.snapshot("shop",null,null).at("/cards/shop:stock/fieldSemantics/0").has("object"));
        assertEquals("FILLED",save(scopeReport()).at("/metricObjectChecks/items/0/action").asText());
    }

    @Test void metricCheckDetailsAreBoundedAndGlobalFieldsMayOmitTheObject() throws Exception {
        stockContract("a".repeat(64));
        var body = scopeReport();
        var card = (ObjectNode) body.at("/cards/0");
        var fields = card.putArray("fieldSemantics");
        card.putArray("evidence").add("src/Total.java");
        fields.addObject().put("path","overall").put("termKey","goal");
        assertFalse(save(body).has("metricObjectChecks"));
        for (int i=0; i<51; i++) fields.addObject().put("path","data.m"+i).put("termKey","fill");
        var checks = save(body).get("metricObjectChecks");
        assertEquals(51,checks.get("reviewCount").asInt());
        assertEquals(50,checks.get("items").size());
        assertTrue(checks.get("truncated").asBoolean());
        assertEquals(52,service.snapshot("shop",null,null).at("/cards/shop:stock/fieldSemantics").size());
    }

    private McpContractView structuredStock(String hash) throws Exception {
        var source = stockApi("shop:stock", hash);
        var schema = (ObjectNode) source.acceptedContract().at("/responses/0/schema");
        var fields = schema.putObject("properties").putObject("data").put("type", "object")
                .putObject("properties").putObject("items").put("type", "array")
                .putObject("items").put("type", "object").putObject("properties");
        for (int i = 0; i < 5; i++) fields.putObject(i == 0 ? "rate" : "rate" + i)
                .putArray("type").add("number").add("null");
        when(apis.mcpContracts(1, "shop", List.of("shop:stock"))).thenReturn(Map.of("shop:stock", source));
        return source;
    }

    private ObjectNode displayed() throws Exception {
        var body = metricReport();
        body.putArray("displayItems").add(json.readTree("""
            {"key":"supply-rate","title":"商品供货满足率","pageKey":"product","routePath":"/supply",
             "component":"stock-total","module":"supply","batch":"review-1","purpose":"VALUE","termKey":"fill",
             "object":"product","unit":"%","aggregation":"LAST","scope":"指定商品","sourceRevision":"rev1",
             "status":"MAPPED","evidence":[{"path":"app/supply.ts","lines":[23]}],
             "bindings":[{"qualifiedName":"shop:stock","path":"data.items[].rate",
                 "parameters":[{"name":"month","source":"TIME","description":"yyyy-MM"}]}]}
            """));
        return body;
    }

    private ObjectNode overview() {
        return service.get("shop", null, null, null, 1, null);
    }

    @Test void displayInventoryPreviewIsReadOnlyAndFiveTilesKeepFiveExactPaths() throws Exception {
        structuredStock("a".repeat(64));
        var request = displayed().put("preview", true).put("expectedRevision", 0);
        var items = request.withArray("displayItems");
        var fields = ((ObjectNode) request.at("/cards/0")).withArray("fieldSemantics");
        for (int i = 1; i < 5; i++) {
            String term = "metric" + i, path = "data.items[].rate" + i;
            request.withArray("glossary").addObject().put("key", term).put("term", "指标" + i)
                    .put("category", "METRIC").put("unit", "%");
            fields.add(((ObjectNode) fields.get(0)).deepCopy().put("termKey", term).put("path", path));
            var tile = ((ObjectNode) items.get(0)).deepCopy().put("key", "tile" + i).put("termKey",term)
                    .put("title","指标" + i).put("component","tile" + i);
            ((ObjectNode) tile.at("/bindings/0")).put("path", path);
            items.add(tile);
        }
        for (var status : List.of("UNMAPPED","COMPUTED","MOCK","STATIC","PENDING","CONFLICT"))
            items.addObject().put("key", status).put("title", "仅管理端" + status)
                    .put("purpose","VALUE").put("status", status);
        var preview = save(request);
        assertTrue(preview.path("changed").asBoolean());
        assertEquals(0,preview.path("revision").asInt());
        assertEquals(5,preview.at("/displayCoverage/mapped").asInt());
        assertFalse(overview().at("/displayCoverage/known").asBoolean());
        assertEquals(0,overview().path("cardCount").asInt());
        assertEquals(11,save(request.put("preview", false)).path("updatedDisplayKeys").size());
        assertThrows(IllegalArgumentException.class, () -> save(request));
        assertFalse(save(request.put("expectedRevision",1)).path("changed").asBoolean());
        var report = overview();
        assertEquals(11,report.at("/displayCoverage/total").asInt());
        assertEquals(5,report.at("/displayCoverage/distinctMetrics").asInt());
        assertEquals(1,report.at("/displayCoverage/conflicts").asInt());
        assertEquals(5,report.at("/displayIndex/byCapability/shop:stock").size());
        assertEquals("supply-rate", report.at("/displayIndex/byTerm/fill/0").asText());
        assertEquals(5,report.at("/displayIndex/byField/shop:stock").size());
        assertFalse(service.directory("shop", null,null,null,1,20).has("displayItems"));
        var live = service.snapshot("shop", null, null);
        assertFalse(live.has("displayItems"));
        assertFalse(live.toString().contains("仅管理端"));
        assertFalse(live.toString().contains("evidence"));
        var projected = live.at("/cards/shop:stock/displayItems");
        assertEquals(5,projected.size());
        for (var entry : projected) {
            assertEquals(entry.get("key"), report.at("/displayIndex/byField/shop:stock/"
                    + entry.get("path").asText() + "/0"));
            assertEquals("a".repeat(64), entry.get("contractHash").asText());
            assertFalse(entry.has("basisHash"));
            assertFalse(entry.has("sourceRevision"));
        }
        assertFalse(service.get("other",null,null,null,1,null).at("/displayCoverage/known").asBoolean());
    }

    @Test void displayLocksDeletionAndRecoveryUseFreshProjectRevisions() throws Exception {
        structuredStock("a".repeat(64));
        save(displayed());
        var update = json.createObjectNode().put("source","CONSOLE");
        var delta = update.putArray("displayItems").addObject().put("key","supply-rate");
        assertTrue(save(update).get("changed").asBoolean());
        assertTrue(overview().at("/displayItems/0/humanLocked").asBoolean());
        update.put("source","AI");
        delta.put("deleted",true);
        assertEquals("supply-rate",save(update).at("/skippedLockedDisplayItems/0").asText());
        assertEquals(2,overview().get("revision").asInt());
        update.put("source","CONSOLE");
        assertThrows(IllegalArgumentException.class, () -> save(update));
        delta.remove("deleted");
        delta.put("humanLocked",false);
        save(update.put("expectedRevision",2));
        var old = overview().at("/displayItems/0");
        delta.remove("humanLocked");
        delta.put("deleted",true);
        assertThrows(IllegalArgumentException.class, () -> save(update));
        assertEquals("supply-rate",save(update.put("expectedRevision",3)).at("/deletedDisplayKeys/0").asText());
        assertTrue(overview().path("displayItems").isEmpty());
        update.putArray("displayItems").add(old);
        save(update.put("expectedRevision",4));
        assertEquals(1,overview().at("/displayCoverage/mapped").asInt());
    }

    @Test void displayBindingsRejectMissingAmbiguousSensitiveAndNonNumericResponses() throws Exception {
        stockContract("a".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> save(displayed()));
        for (String invalid : List.of("{\"type\":\"string\"}", "{\"type\":\"number\",\"x-sensitive\":true}",
                "{\"type\":[\"string\",\"number\"]}", "{\"type\":\"boolean\"}", "{}")) {
            var api = structuredStock("a".repeat(64));
            var schema = (ObjectNode) api.acceptedContract().at("/responses/0/schema/properties/data/properties/items/items/properties");
            schema.set("rate",json.readTree(invalid));
            assertThrows(IllegalArgumentException.class, () -> save(displayed()));
        }
        var api = structuredStock("a".repeat(64));
        ((ObjectNode) api.acceptedContract()).put("sideEffect","WRITE");
        assertThrows(IllegalArgumentException.class, () -> save(displayed()));
        structuredStock("a".repeat(64));
        for (var patch : List.of("{\"unit\":\"件\"}", "{\"termKey\":\"goal\"}", "{\"transform\":\"PERCENT\"}",
                "{\"purpose\":\"TARGET\"}",
                "{\"verified\":true}", "{\"executable\":true}", "{\"status\":\"VERIFIED\"}", "{\"evidence\":[]}")) {
            var invalid = displayed();
            ((ObjectNode) invalid.at("/displayItems/0")).setAll((ObjectNode) json.readTree(patch));
            assertThrows(IllegalArgumentException.class, () -> save(invalid));
        }
        for (var name : List.of("unknown", "privateId", "constructor", "state")) {
            var invalid = displayed();
            ((ObjectNode)invalid.at("/displayItems/0/bindings/0/parameters/0")).put("name",name);
            assertThrows(IllegalArgumentException.class, () -> save(invalid));
        }
        assertEquals(0,overview().path("revision").asInt());
    }

    @Test void displaySourcesAndUsageDriftSuspendOnlyAffectedItemsEvenOnWarmReads() throws Exception {
        structuredStock("a".repeat(64));
        var input = displayed();
        ((ObjectNode) input.at("/cards/0")).set("usages",stockUses().at("/cards/0/usages"));
        var binding = ((ObjectNode) input.at("/displayItems/0/bindings/0")).put("usageKey","available");
        binding.withArray("parameters").addObject().put("name","state").put("source","FIXED");
        save(input);
        assertEquals(1,service.snapshot("shop",1L,1).at("/cards/shop:stock/displayItems").size());
        structuredStock("b".repeat(64));
        assertFalse(service.snapshot("shop",1L,1).at("/cards/shop:stock").has("displayItems"));
        assertEquals(1,overview().at("/displayCoverage/stale").asInt());
        assertEquals("supply-rate",overview().at("/displayIndex/byCapability/shop:stock/0").asText());
        var patch = json.createObjectNode().put("source","AI");
        patch.putArray("displayItems").addObject().put("key","supply-rate").put("title","商品满足率");
        save(patch);
        assertEquals("a".repeat(64),overview().at("/displayItems/0/bindings/0/contractHash").asText());
        assertEquals(1,overview().at("/displayCoverage/stale").asInt());
        structuredStock("a".repeat(64));
        assertEquals(1,overview().at("/displayCoverage/mapped").asInt());
        var usages = stockUses();
        ((ObjectNode) usages.at("/cards/0/usages/1/fixedArgs")).put("state",0);
        save(usages);
        assertEquals(1,overview().at("/displayCoverage/stale").asInt());
        assertFalse(service.snapshot("shop",null,null).at("/cards/shop:stock").has("displayItems"));
        save(input);
        var conflict = report();
        ((ObjectNode)conflict.at("/disputes/0")).putArray("qualifiedNames").add("shop:stock");
        conflict.remove(List.of("cards","domains","glossary"));
        save(conflict);
        assertEquals(1,overview().at("/displayCoverage/conflicts").asInt());
        assertFalse(service.snapshot("shop",null,null).at("/cards/shop:stock").has("displayItems"));
        service.resolve("shop","cutoff",json.createObjectNode().put("selectedOption","Y"),7L);
        assertEquals(1,overview().at("/displayCoverage/mapped").asInt());
    }

    @Test void displayMethodRequiresDeclaredStructuredResponseAndMatchingNestedPath() throws Exception {
        var asset = new BusinessMethodAssetEntity();
        asset.setQualifiedName("shop:list");
        var revision = new BusinessMethodRevisionEntity();
        revision.setInvocationHash("c".repeat(64));
        var input = displayed();
        ((ObjectNode)input.at("/cards/0")).put("qualifiedName","shop:list").put("assetKind","BUSINESS_METHOD");
        ((ObjectNode)input.at("/displayItems/0/bindings/0")).put("qualifiedName","shop:list");
        var month = new ToolDefinitionParameter("month","string","月份",true,"BODY",List.of(),Map.of());
        var schema = stockApi("shop:stock", "a".repeat(64)).acceptedContract().at("/responses/0/schema");
        var sample = structuredStock("a".repeat(64)).acceptedContract().at("/responses/0/schema");
        for (String type : List.of("string","<class 'str'>","missing","untyped","object")) {
            Map<String,Object> meta = type.equals("missing") ? Map.of()
                    : Map.of("resultSchema",type.equals("untyped") ? schema : sample);
            var method = new CapabilityRegistration("list","供货","商品供货情况","POST",null,null,null,null,type,
                    "READ",true,List.of(month),meta);
            when(methods.findByQualifiedNames(1,"shop",List.of("shop:list"))).thenReturn(List.of(
                    new BusinessMethodDefinition(asset,revision,method,"商店","READY",null)));
            if (!"object".equals(type)) assertThrows(IllegalArgumentException.class, () -> save(input));
            else save(input);
        }
        assertEquals(1,service.snapshot("shop",null,null).at("/cards/shop:list/displayItems").size());
        ((ObjectNode)sample.at("/properties/data/properties/items/items/properties")).remove("rate");
        assertEquals("STALE",overview().at("/displayItems/0/status").asText());
        assertFalse(service.snapshot("shop",1L,1).at("/cards/shop:list").has("displayItems"));
    }

    @Test void displayInventoryScalesAcrossPagesWithoutAnyInterface() throws Exception {
        var report = json.createObjectNode().put("source","AI");
        for (int offset = 0; offset < 1333; offset += 150) {
            var items = report.putArray("displayItems");
            for (int i = offset; i < Math.min(1333, offset + 150); i++)
                items.addObject().put("key","widget-" + i).put("title","库存展示" + i)
                        .put("component","tile" + i).put("purpose","VALUE").put("status","UNMAPPED")
                        .put("routePath","/supplier").put("batch","audit");
            save(report);
        }
        var result = overview();
        var dictionary = json.readTree(storedDictionary());
        assertEquals(json.createArrayNode(), dictionary.get("glossary"));
        assertEquals(json.createArrayNode(), dictionary.get("objects"));
        assertEquals(1333, dictionary.path("displayItems").size());
        assertEquals(1333,result.at("/displayCoverage/total").asInt());
        assertEquals(0,result.at("/displayCoverage/mapped").asInt());
        assertEquals(0,result.path("cardCount").asInt());
        assertFalse(save(report).path("changed").asBoolean());
        assertFalse(service.snapshot("shop",null,null).toString().contains("库存展示"));
        var first = (ObjectNode) report.at("/displayItems/0");
        first.put("key","another");
        assertThrows(IllegalArgumentException.class, () -> save(report));
        assertEquals(1333,overview().path("displayItems").size());
        verifyNoInteractions(apis, methods);
    }

    @Test void displayTargetIsSeparateFromActualAndSearchAliasesDoNotInvalidateTheValue() throws Exception {
        structuredStock("a".repeat(64));
        var input = displayed();
        var field = (ObjectNode)input.at("/cards/0/fieldSemantics/0");
        ((ObjectNode) input.at("/cards/0")).withArray("fieldSemantics").add(
                field.deepCopy().put("termKey","goal").put("path","data.items[].rate1"));
        var target = ((ObjectNode) input.at("/displayItems/0")).deepCopy().put("key","supply-goal")
                .put("component","goal").put("termKey","goal").put("title","目标满足率");
        ((ObjectNode)target.at("/bindings/0")).put("path","data.items[].rate1");
        input.withArray("displayItems").add(target);
        assertThrows(IllegalArgumentException.class, () -> save(input));
        target.put("purpose","TARGET");
        save(input);
        var change = json.createObjectNode().put("source","AI");
        change.putArray("glossary").addObject().put("key","fill").putArray("aliases").add("达成比例");
        save(change);
        var items = service.snapshot("shop", null, null).at("/cards/shop:stock/displayItems");
        assertEquals(2,items.size());
        assertEquals("VALUE",items.at("/0/purpose").asText());
        assertEquals("TARGET",items.at("/1/purpose").asText());
    }

    @Test void metricOnlyCardIsPinnedAndEvidenceIsPrivateEvenInTheDictionary() throws Exception {
        stockContract("a".repeat(64));
        assertTrue(save(metricReport()).path("changed").asBoolean());
        assertFalse(save(metricReport()).path("changed").asBoolean());
        var snapshot = service.snapshot("shop",null,null);
        assertFalse(snapshot.toString().contains("evidence"));
        assertEquals("goal", snapshot.at("/glossary/0/targetTermKey").asText());
        assertEquals("fill", snapshot.at("/objects/0/perspectives/0/metricKeys/0").asText());
        var card = snapshot.at("/cards/shop:stock");
        assertEquals("a".repeat(64), card.path("ioContractHash").asText());
        assertEquals("fill", card.at("/fieldSemantics/0/termKey").asText());
        assertEquals("review.reason", card.at("/fieldSemantics/0/reasonPath").asText());
        assertFalse(card.has("termKeys"));
        var directory = service.directory("shop", null, null, null, 1, 10);
        assertEquals("fill", directory.at("/cards/0/termKeys/0").asText());
        assertFalse(directory.toString().contains("evidence"));
        assertTrue(service.get("shop",null,null,null,1,10).at("/cards/0/fieldSemantics/0").has("evidence"));
        var patch = json.createObjectNode().put("source","AI");
        patch.putArray("glossary").addObject().put("key","fill").put("definition","按订单行统计");
        patch.putArray("objects").addObject().put("key","product").put("summary","在售商品");
        patch.putArray("cards").addObject().put("qualifiedName","shop:stock").put("summary","供货情况");
        stockContract("b".repeat(64));
        save(patch);
        var updated = service.snapshot("shop",null,null);
        assertEquals("goal", updated.at("/glossary/0/targetTermKey").asText());
        assertEquals("fill", updated.at("/objects/0/perspectives/0/metricKeys/0").asText());
        assertEquals("a".repeat(64), updated.at("/cards/shop:stock/ioContractHash").asText());
        assertEquals(card.get("fieldSemantics"), updated.at("/cards/shop:stock/fieldSemantics"));
        ((ObjectNode) patch.at("/cards/0")).putArray("accepts");
        assertThrows(IllegalArgumentException.class, () -> save(patch));
        save(metricReport());
        assertEquals("b".repeat(64),service.snapshot("shop",null,null).at("/cards/shop:stock/ioContractHash").asText());
        var conflicts = report();
        conflicts.remove("cards");
        ((ObjectNode) conflicts.at("/disputes/0")).putArray("qualifiedNames").add("shop:stock");
        save(conflicts);
        var blocked = service.snapshot("shop",null,null).at("/cards/shop:stock");
        assertFalse(blocked.has("ioContractHash"));
        assertEquals(1, blocked.path("fieldSemantics").size());
        assertEquals("description", blocked.at("/fieldSemantics/0/path").asText());
        service.resolve("shop", "cutoff", json.createObjectNode().put("selectedOption","Y"),9L);
        assertEquals(card.get("fieldSemantics"),service.snapshot("shop",null,null).at("/cards/shop:stock/fieldSemantics"));
    }

    @Test void editingSummaryCannotRepinMetricsAndChangedTargetsRequireFreshEvidence() throws Exception {
        stockContract("a".repeat(64));
        save(metricReport());
        stockContract("b".repeat(64));
        var console = metricReport().put("source","CONSOLE");
        console.remove(List.of("glossary","objects"));
        ((ObjectNode) console.at("/cards/0")).put("summary","本月供应").put("humanLocked",false);
        save(console);
        assertEquals("a".repeat(64), service.snapshot("shop",null,null).at("/cards/shop:stock/ioContractHash").asText());
        ((ObjectNode) console.at("/cards/0/fieldSemantics/0")).put("path","data.items[].newRate");
        assertThrows(IllegalArgumentException.class, () -> save(console));
        var patch = json.createObjectNode().put("source","AI");
        var term = patch.putArray("glossary").addObject().put("key","fill").putNull("targetTermKey");
        save(patch);
        assertFalse(service.snapshot("shop",null,null).at("/glossary/0").has("targetTermKey"));
        term.put("targetTermKey","goal");
        assertThrows(IllegalArgumentException.class, () -> save(patch));
        term.putArray("evidence").add("docs/revised-goal.md");
        save(patch);
        assertEquals("goal",service.snapshot("shop",null,null).at("/glossary/0/targetTermKey").asText());
    }

    @Test void validatesMetricReferencesLocksAndExistingCardsOnDictionaryOnlyChanges() throws Exception {
        stockContract("a".repeat(64));
        for (String target : List.of("fill","absent")) {
            var report = metricReport();
            ((ObjectNode) report.at("/glossary/0")).put("targetTermKey", target);
            assertThrows(IllegalArgumentException.class, () -> save(report));
        }
        var wrongObject = metricReport();
        ((ObjectNode) wrongObject.at("/glossary/0")).putArray("objectKeys").add("other");
        assertThrows(IllegalArgumentException.class, () -> save(wrongObject));
        var missingBasis = metricReport();
        ((ObjectNode) missingBasis.at("/glossary/0")).remove("evidence");
        assertThrows(IllegalArgumentException.class, () -> save(missingBasis));
        var cycle = metricReport();
        ((ObjectNode) cycle.at("/glossary/1")).put("targetTermKey", "fill").putArray("evidence").add("cycle.md");
        assertThrows(IllegalArgumentException.class, () -> save(cycle));
        var invalidView = metricReport();
        ((ObjectNode) invalidView.at("/objects/0/perspectives/0")).putArray("metricKeys").add("missing");
        assertThrows(IllegalArgumentException.class, () -> save(invalidView));
        var body = metricReport();
        body.set("disputes", report().get("disputes"));
        save(body);
        var lock = json.createObjectNode().put("source","CONSOLE");
        lock.putArray("cards").addObject().put("qualifiedName","shop:stock").put("humanLocked",true);
        save(lock);
        var changed = metricReport();
        for (var term : changed.path("glossary")) ((ObjectNode) term).put("unit","件");
        assertThrows(IllegalArgumentException.class, () -> save(changed));
        var decision = json.createObjectNode().put("selectedOption","Y");
        decision.putObject("glossaryEntry").put("key","goal").put("term","目标").put("category","RULE");
        assertThrows(IllegalArgumentException.class, () -> service.resolve("shop","cutoff",decision,9L));
        var manual = metricReport().put("source","CONSOLE");
        manual.remove("cards");
        save(manual);
        var ai = metricReport();
        ((ObjectNode) ai.at("/glossary/0")).put("term","覆盖");
        ((ObjectNode) ai.at("/objects/0")).putArray("perspectives");
        assertFalse(save(ai).path("changed").asBoolean());
    }

    @Test void rejectsAmbiguousPathsSensitiveTimeArgumentsAndWrites() throws Exception {
        stockContract("a".repeat(64));
        for (String argument : List.of("privateId","monthly","ids","unknown","query.constructor")) {
            var body = metricReport();
            ((ObjectNode) body.at("/cards/0/fieldSemantics/0")).put("timeArg",argument);
            assertThrows(IllegalArgumentException.class, () -> save(body),argument);
        }
        for (var invalid : Map.of("path","data.items[]","labelPath","rows[].name","scopePath","token",
                "timePath","a..b","reasonPath","notes[].cause","timeGrain","WEEK","timeScope","ALL",
                "termKey","unknown","unit","件").entrySet()) {
            var body = metricReport();
            ((ObjectNode) body.at("/cards/0/fieldSemantics/0")).put(invalid.getKey(),invalid.getValue());
            assertThrows(IllegalArgumentException.class, () -> save(body),invalid.getKey());
        }
        var body = metricReport();
        ((ObjectNode) body.at("/cards/0/fieldSemantics/0")).remove("evidence");
        assertThrows(IllegalArgumentException.class, () -> save(body));
        ((ObjectNode) body.at("/cards/0")).putArray("evidence").add("src/Stock.java");
        save(body);
        var api = stockApi("shop:stock","a".repeat(64));
        ((ObjectNode) api.acceptedContract()).put("sideEffect","WRITE");
        when(apis.mcpContracts(1,"shop",List.of("shop:stock"))).thenReturn(Map.of("shop:stock",api));
        assertThrows(IllegalArgumentException.class, () -> save(body));
    }

    @Test void methodMetricsPinNestedTimeParametersOnlyOnCurrentReadOnlyDefinitions() throws Exception {
        var asset = new BusinessMethodAssetEntity();
        asset.setQualifiedName("shop:list");
        var revision = new BusinessMethodRevisionEntity();
        revision.setInvocationHash("d".repeat(64));
        var param = new ToolDefinitionParameter("body","object","条件",true,"BODY",
                List.of(new ToolDefinitionParameter("yearMonth","string","月份",true,"BODY",List.of(),Map.of())));
        var body = metricReport();
        ((ObjectNode) body.at("/cards/0")).put("qualifiedName","shop:list").put("assetKind","BUSINESS_METHOD");
        var field = (ObjectNode) body.at("/cards/0/fieldSemantics/0");
        field.put("timeArg","body.yearMonth").remove("timePath");
        for (String effect : List.of("WRITE","READ")) {
            var declaration = new CapabilityRegistration("list","订单","订单列表","POST",null,null,null,null,null,
                    effect,true,List.of(param),Map.of());
            var method = new BusinessMethodDefinition(asset,revision,declaration,"商店","READY",null);
            when(methods.findByQualifiedNames(1, "shop", List.of("shop:list"))).thenReturn(List.of(method));
            if ("READ".equals(effect)) save(body);
            else assertThrows(IllegalArgumentException.class, () -> save(body));
        }
        assertEquals("d".repeat(64),service.snapshot("shop",null,null).at("/cards/shop:list/ioContractHash").asText());
        field.put("timeArg","body");
        assertThrows(IllegalArgumentException.class, () -> save(body));
    }

    private String storedDictionary() {
        return db.queryForObject("SELECT glossary_json FROM capability_project_semantics WHERE project_id=1", String.class);
    }

    @Test void emptyDictionaryStoresBothArrays() throws Exception {
        var input = report();
        input.remove("glossary");
        save(input);
        assertEquals(json.readTree("{\"glossary\":[],\"objects\":[]}"), json.readTree(storedDictionary()));
        assertTrue(service.snapshot("shop", 1L, 1).path("unchanged").asBoolean());
    }

    @Test void invalidStoredDictionariesCannotBeReadOrOverwritten() throws Exception {
        save(report());
        var terms = overview().get("glossary").toString();
        var update = json.createObjectNode().put("source", "AI");
        update.putArray("domains").addObject().put("key", "plans").put("name", "计划").put("status", "UNCONNECTED");
        for (var invalid : List.of(terms, "[]", "{\"objects\":[]}", "{\"glossary\":" + terms + "}",
                "{\"glossary\":null,\"objects\":[]}", "{\"glossary\":[],\"objects\":{}}",
                "{\"glossary\":[],\"objects\":[],\"displayItems\":null}")) {
            db.update("UPDATE capability_project_semantics SET glossary_json=? WHERE project_id=1", invalid);
            assertThrows(IllegalArgumentException.class, this::overview, invalid);
            assertThrows(IllegalArgumentException.class, () -> save(update), invalid);
            assertEquals(invalid, storedDictionary());
            assertEquals(1, db.queryForObject("SELECT revision FROM capability_project_semantics WHERE project_id=1", Integer.class));
        }
    }

    @Test void matchingRevisionCannotHideAnArrayDictionary() throws Exception {
        save(report());
        db.update("UPDATE capability_project_semantics SET glossary_json=? WHERE project_id=1",
                overview().get("glossary").toString());
        assertThrows(IllegalArgumentException.class, () -> service.snapshot("shop", 1L, 1));
    }

    @Test void dictionaryKeepsTermsAndManualLocksWhenFirstObjectIsAdded() throws Exception {
        save(report());
        var initial = overview();
        var dictionary = json.readTree(storedDictionary());
        assertEquals("已付", initial.at("/glossary/0/term").asText());
        assertEquals(initial.get("glossary"), dictionary.get("glossary"));
        assertEquals(json.createArrayNode(), dictionary.get("objects"));
        var patch = objectReport().put("source", "CONSOLE");
        patch.remove("cards");
        save(patch);
        var combined = json.readTree(storedDictionary());
        assertEquals(initial.get("glossary"), combined.get("glossary"));
        assertTrue(combined.at("/objects/0/humanLocked").asBoolean());
        ((ObjectNode) patch.at("/objects/0")).put("name", "覆盖");
        patch.withArray("objects").addObject().put("key","warehouse").put("name","仓库")
                .putArray("identifiers").addObject().put("key","id").put("name","主键");
        save(patch.put("source","AI"));
        assertFalse(save(patch).path("changed").asBoolean());
        var snapshot = service.snapshot("shop",null,null);
        assertEquals("产品", snapshot.at("/objects/0/name").asText());
        assertEquals("仓库", snapshot.at("/objects/1/name").asText());
        assertFalse(snapshot.at("/objects/1/humanLocked").asBoolean());
        ((ObjectNode) patch.at("/objects/1")).putArray("aliases").add("仓").add("仓");
        assertThrows(IllegalArgumentException.class, () -> save(patch));
    }

    @Test void bindingsArePinnedRetainedAndSuspendedOnlyWhileTheNamedDisputeIsOpen() throws Exception {
        stockContract("a".repeat(64));
        save(objectReport());
        var before = service.snapshot("shop",null,null).at("/cards/shop:stock");
        assertEquals("a".repeat(64), before.path("ioContractHash").asText());
        assertEquals("a".repeat(64), before.at("/usages/0/contractHash").asText());
        assertEquals("每个商品", before.at("/fieldSemantics/0/granularity").asText());
        assertFalse(before.toString().contains("evidence"));
        var patch = json.createObjectNode().put("source","CONSOLE");
        patch.putArray("cards").addObject().put("qualifiedName","shop:stock").put("summary","库存说明");
        save(patch);
        var edited = service.snapshot("shop",null,null).at("/cards/shop:stock");
        for (var key : List.of("accepts","provides","ioContractHash","usages"))
            assertEquals(before.get(key), edited.get(key));
        var disputes = report();
        disputes.remove("cards");
        ((ObjectNode) disputes.at("/disputes/0")).putArray("qualifiedNames").add("shop:stock");
        save(disputes);
        save(report());
        var blocked = service.snapshot("shop", null, null).at("/cards/shop:stock");
        assertEquals("lookup", blocked.at("/usages/0/key").asText());
        for (var key : List.of("accepts","provides")) {
            assertFalse(blocked.has(key));
            assertFalse(blocked.at("/usages/0").has(key));
        }
        var decision = json.createObjectNode().put("selectedOption","Y");
        var resolved = service.resolve("shop","cutoff",decision,7L);
        assertEquals(resolved.get("resolvedAtMs"), service.resolve("shop","cutoff",decision,7L).get("resolvedAtMs"));
        assertEquals(edited, service.snapshot("shop",null,null).at("/cards/shop:stock"));
        assertEquals(1, service.get("shop",null,null,null,1,null).path("objects").size());
    }

    @Test void validatesBindingsAtBothLevelsAndDoesNotRepinOmittedDirections() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> save(objectReport()));
        stockContract("a".repeat(64));
        for (String parameter : List.of("missing","monthly","privateId","ids","token","query.constructor")) {
            var body = objectReport();
            ((ObjectNode) body.at("/cards/0/usages/0/accepts/0")).put("parameter",parameter);
            assertThrows(IllegalArgumentException.class, () -> save(body), parameter);
        }
        for (String path : List.of("data.apiKey","_meta.id","data[].credentialValue","list[].prototype","a..b",
                "a.b.c.d.e.f.g","data[].toString","data[].choiceRef")) {
            var body = objectReport();
            ((ObjectNode) body.at("/cards/0/provides/0")).put("path",path);
            assertThrows(IllegalArgumentException.class, () -> save(body), path);
        }
        for (String path : List.of("/accepts/0","/fieldSemantics/0","/usages/0/provides/0","/provides/0")) {
            var body = objectReport();
            ((ObjectNode) body.at("/cards/0" + path)).put(path.contains("provides") ? "identifier" : "object","unknown");
            assertThrows(IllegalArgumentException.class, () -> save(body));
        }
        var invalid = objectReport();
        ((ObjectNode) invalid.at("/cards/0/accepts/0")).put("multiple",false);
        assertThrows(IllegalArgumentException.class, () -> save(invalid));
        ((ObjectNode) invalid.at("/cards/0/accepts/0")).put("multiple",true);
        ((ObjectNode) invalid.at("/cards/0")).remove("evidence");
        assertThrows(IllegalArgumentException.class, () -> save(invalid));
        save(objectReport());
        var dictionary = objectReport();
        dictionary.remove("cards");
        ((com.fasterxml.jackson.databind.node.ArrayNode) dictionary.at("/objects/0/identifiers")).remove(1);
        assertThrows(IllegalArgumentException.class, () -> save(dictionary));
        stockContract("b".repeat(64));
        var stale = objectReport();
        var card = (ObjectNode) stale.at("/cards/0");
        card.put("ioContractHash","a".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> save(stale));
        card.remove(List.of("provides","ioContractHash"));
        assertThrows(IllegalArgumentException.class, () -> save(stale));
        save(objectReport());
        assertEquals("b".repeat(64),service.snapshot("shop",null,null).at("/cards/shop:stock/ioContractHash").asText());
        card.putArray("accepts");
        card.putArray("provides");
        save(stale);
        assertFalse(service.snapshot("shop",null,null).at("/cards/shop:stock").has("ioContractHash"));
    }

    @Test void rejectsAmbiguousDefinitionsAndUnpairedDiscriminators() throws Exception {
        stockContract("a".repeat(64));
        for (String key : List.of("accepts","provides")) {
            var body = objectReport();
            var items = ((ObjectNode)body.at("/cards/0")).withArray(key);
            items.add(items.get(0).deepCopy());
            assertThrows(IllegalArgumentException.class, () -> save(body));
        }
        for (String key : List.of("whenField","whenValue")) {
            var body = objectReport();
            ((ObjectNode)body.at("/cards/0/provides/0")).remove(key);
            assertThrows(IllegalArgumentException.class, () -> save(body));
        }
        var body = objectReport();
        var usage = (ObjectNode)body.at("/cards/0/usages/0");
        usage.remove("requiredArgs");
        usage.putObject("fixedArgs").put("month","2026-12");
        assertThrows(IllegalArgumentException.class, () -> save(body));
        var dispute = report();
        ((ObjectNode)dispute.at("/disputes/0")).putArray("qualifiedNames").add("shop:list").add("shop:list");
        assertThrows(IllegalArgumentException.class, () -> save(dispute));
        assertEquals(0,service.snapshot("shop",null,null).path("revision").asInt());
    }

    @Test void oneApiRetainsIndependentUsesAndOnlyRepinsTheSubmittedKeys() throws Exception {
        save(report());
        String original = "a".repeat(64), changed = "b".repeat(64);
        stockContract(original);
        var result = save(stockUses());
        assertEquals("shop:stock", result.at("/updatedQualifiedNames/0").asText());
        assertFalse(save(stockUses()).path("changed").asBoolean());
        var snapshot = service.snapshot("shop", null, null);
        assertEquals("交易明细", snapshot.at("/cards/shop:list/summary").asText());
        assertEquals("仓库余量", snapshot.at("/cards/shop:stock/summary").asText());
        var uses = snapshot.at("/cards/shop:stock/usages");
        assertEquals(2, uses.size());
        assertEquals(original, uses.at("/1/contractHash").asText());
        assertTrue(uses.at("/0/fixedArgs/state").isInt());
        assertEquals(0, uses.at("/0/fixedArgs/state").intValue());
        assertEquals(json.getNodeFactory().booleanNode(false), uses.at("/0/fixedArgs/monthly"));
        assertFalse(uses.get(0).has("evidence"));
        assertFalse(service.directory("shop", List.of("shop:stock"), null, null, 1, 1).at("/cards/0").has("usages"));
        var detail = service.get("shop", List.of("shop:stock"), null, null, 1, null);
        assertEquals("src/Stock.ts", detail.at("/cards/0/usages/0/evidence/0/path").asText());
        stockContract(changed);
        var delta = stockUses();
        var card = (ObjectNode) delta.at("/cards/0");
        card.withArray("usages").remove(1);
        var first = (ObjectNode) card.at("/usages/0");
        first.put("contractHash", original);
        assertThrows(IllegalArgumentException.class, () -> save(delta));
        first.remove("contractHash");
        first.put("title", "待补货");
        save(delta);
        var after = service.snapshot("shop", 1L, snapshot.path("revision").intValue()).at("/cards/shop:stock/usages");
        assertEquals(changed, after.at("/0/contractHash").asText());
        assertEquals("待补货", after.at("/0/title").asText());
        assertEquals(original, after.at("/1/contractHash").asText());
        card.putArray("usages");
        assertFalse(save(delta).path("changed").asBoolean());
        card.putArray("removeUsageKeys").add("available");
        card.put("revision", detail.at("/cards/0/revision").asInt());
        assertThrows(IllegalArgumentException.class, () -> save(delta));
        card.put("revision", service.get("shop", List.of("shop:stock"), null, null, 1, null).at("/cards/0/revision").asInt());
        save(delta);
        assertEquals(1, service.snapshot("shop", null, null).at("/cards/shop:stock/usages").size());
    }

    @Test void rejectsInvalidOrUnverifiedUsesAtomicallyAndRespectsLocks() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> save(stockUses()));
        stockContract("a".repeat(64));
        for (String patch : List.of(
                "{\"evidence\":[]}", "{\"key\":\"available\"}", "{\"fixedArgs\":{\"missing\":1}}",
                "{\"fixedArgs\":{\"state\":2}}", "{\"fixedArgs\":{\"state\":\"0\"}}",
                "{\"fixedArgs\":{\"state\":null}}", "{\"fixedArgs\":{\"password\":\"ignored\"}}",
                "{\"requiredArgs\":[\"state\"]}", "{\"requiredArgs\":[\"missing\"]}", "{\"riskLevel\":\"READ\"}")) {
            var request = stockUses();
            ((ObjectNode) request.at("/cards/0/usages/0")).setAll((ObjectNode) json.readTree(patch));
            request.withArray("cards").add(report().at("/cards/0"));
            assertThrows(IllegalArgumentException.class, () -> save(request), patch);
        }
        assertEquals(0, service.snapshot("shop", null, null).path("revision").asInt());
        save(stockUses());
        var lock = json.createObjectNode().put("source", "CONSOLE");
        lock.putArray("cards").addObject().put("qualifiedName","shop:stock").put("summary","核准");
        save(lock);
        clearInvocations(apis);
        assertEquals("shop:stock", save(stockUses()).at("/skippedLockedCards/0").asText());
        verifyNoInteractions(apis);
        assertEquals(2, service.snapshot("shop", null, null).at("/cards/shop:stock/usages").size());
    }

    @Test void explicitRemovalCanRetireTheLastUsageOfAnOtherwiseEmptyCard() throws Exception {
        stockContract("a".repeat(64));
        save(stockUses());
        var request = json.createObjectNode().put("source", "AI");
        var card = request.putArray("cards").addObject().put("qualifiedName", "shop:stock").put("revision", 1);
        card.putArray("removeUsageKeys").add("empty").add("available");
        save(request);
        var detail = service.get("shop", List.of("shop:stock"), null, null, 1, 1);
        assertEquals(2, detail.at("/cards/0/revision").asInt());
        assertTrue(detail.at("/cards/0/usages").isArray());
        assertTrue(detail.at("/cards/0/usages").isEmpty());
    }

    @Test void methodBindingsRespectSdkItemTypesAndSensitiveParents() throws Exception {
        var asset = new BusinessMethodAssetEntity();
        asset.setQualifiedName("shop:list");
        var revision = new BusinessMethodRevisionEntity();
        revision.setInvocationHash("c".repeat(64));
        var id = new ToolDefinitionParameter("id","integer","产品内码",true,"BODY");
        var parameters = List.of(
                new ToolDefinitionParameter("query","object","条件",true,"BODY",List.of(id)),
                new ToolDefinitionParameter("ids","array","内码",true,"BODY",List.of(),Map.of("itemsType","integer")),
                new ToolDefinitionParameter("flags","array","标志",true,"BODY",List.of(),Map.of("itemsType","boolean")),
                new ToolDefinitionParameter("hidden","object","内部",false,"BODY",List.of(id),Map.of("sensitive",true)),
                new ToolDefinitionParameter("code","string","内部",false,"BODY",List.of(),Map.of("format","password")),
                new ToolDefinitionParameter("restricted","integer","内部",false,"BODY",List.of(),Map.of("writeOnly",true)));
        var declaration = new CapabilityRegistration("list","订单","明细","POST",null,null,null,null,null,
                "READ",true,parameters,Map.of());
        when(methods.findByQualifiedNames(1,"shop",List.of("shop:list"))).thenReturn(List.of(
                new BusinessMethodDefinition(asset,revision,declaration,"商店","READY",null)));
        var request = objectReport();
        var card = (ObjectNode)request.at("/cards/0");
        card.put("qualifiedName","shop:list").put("assetKind","BUSINESS_METHOD").remove("usages");
        var input = (ObjectNode)card.at("/accepts/0");
        input.put("parameter","flags");
        assertThrows(IllegalArgumentException.class, () -> save(request));
        input.put("parameter","ids");
        save(request);
        input.put("multiple",false);
        for (String parameter : List.of("hidden.id","restricted","code")) {
            input.put("parameter",parameter);
            assertThrows(IllegalArgumentException.class, () -> save(request));
        }
        input.put("parameter","query.id");
        save(request);
        assertEquals(revision.getInvocationHash(),service.snapshot("shop",null,null).at("/cards/shop:list/ioContractHash").asText());
    }

    @Test void verifiesAcceptedBusinessMethodDtoInputsAndSourceBeforePinning() throws Exception {
        var asset = new BusinessMethodAssetEntity();
        asset.setQualifiedName("shop:list");
        var revision = new BusinessMethodRevisionEntity();
        revision.setInvocationHash("c".repeat(64));
        var param = new ToolDefinitionParameter("query", "object", "条件", true, "BODY",
                List.of(new ToolDefinitionParameter("category", "string", "分类", true, "BODY", List.of(),
                        Map.of("enum", List.of("R", "S")))));
        var declaration = new CapabilityRegistration("list","订单","订单列表","POST",null,null,null,null,null,
                "READ",true,List.of(param),Map.of());
        var method = new BusinessMethodDefinition(asset,revision,declaration,"商店","READY",null);
        when(methods.findByQualifiedNames(1, "shop", List.of("shop:list"))).thenReturn(List.of(method));
        var request = report();
        var usage = ((ObjectNode) request.at("/cards/0")).putArray("usages").addObject()
                .put("key","retail").put("title","零售订单");
        usage.putArray("evidence").add("src/Order.java");
        usage.putObject("fixedArgs").put("query.category","R");
        save(request);
        assertEquals(revision.getInvocationHash(),service.snapshot("shop",null,null).at("/cards/shop:list/usages/0/contractHash").asText());
        usage.putObject("fixedArgs").put("unknown","R");
        assertThrows(IllegalArgumentException.class, () -> save(request));
        usage.putObject("fixedArgs").put("query.category","X");
        assertThrows(IllegalArgumentException.class, () -> save(request));
        usage.putObject("fixedArgs").put("query.category","S");
        when(methods.findByQualifiedNames(1, "shop", List.of("shop:list"))).thenReturn(List.of(
                new BusinessMethodDefinition(asset,revision,declaration,"商店","CONTRACT_DRIFT",null)));
        assertThrows(IllegalArgumentException.class, () -> save(request));
    }

    @Test void bulkUploadsReadOwnerContractsOncePerBatchAndLeaveOtherBatchesIntact() throws Exception {
        for (int batch = 0; batch < 9; batch++) {
            var request = json.createObjectNode().put("source", "AI");
            var cards = request.putArray("cards");
            var contracts = new java.util.LinkedHashMap<String, McpContractView>();
            var template = (ObjectNode) stockUses().at("/cards/0");
            for (int i = 0; i < 150; i++) {
                String hash = "%064x".formatted(150 * batch + i);
                String name = "http-api:shop:dev:" + hash;
                db.update("INSERT INTO capability_http_api_asset VALUES(1,?)", name);
                contracts.put(name, stockApi(name, hash));
                cards.add(template.deepCopy().put("qualifiedName", name).put("summary", "分页查询"));
            }
            var names = List.copyOf(contracts.keySet());
            when(apis.mcpContracts(1, "shop", names)).thenReturn(contracts);
            assertEquals(150, save(request).path("updatedCards").asInt());
            verify(apis).mcpContracts(1, "shop", names);
        }
        verifyNoMoreInteractions(apis);
        var snapshot = service.snapshot("shop", null, null);
        assertEquals(9, snapshot.path("revision").asInt());
        assertEquals(1350, snapshot.path("cards").size());
        for (var card : snapshot.path("cards")) {
            assertEquals(2, card.path("usages").size());
            assertFalse(card.at("/usages/0").has("evidence"));
        }
    }

    @Test void directoryProjectsDistinctObjectPairsOnlyAcrossCardAndUsages() throws Exception {
        stockContract("a".repeat(64));
        var report = objectReport();
        var usage = (ObjectNode) report.at("/cards/0/usages/0");
        usage.withArray("accepts").add(report.at("/cards/0/accepts/0").deepCopy());
        usage.withArray("provides").addObject().put("path","data.name").put("object","product").put("identifier","name");
        save(report);
        var card = service.directory("shop",null,null,null,1,150).at("/cards/0");
        var pairs = json.readTree("""
                [{"object":"product","identifier":"id"},{"object":"product","identifier":"name"}]
                """);
        assertEquals(pairs,card.get("acceptsObjects"));
        assertEquals(pairs,card.get("providesObjects"));
        for (String field : List.of("accepts","provides","usages","ioContractHash","evidence","fieldSemantics"))
            assertFalse(card.has(field),field);
        assertFalse(card.toString().contains("bizType"));
        assertFalse(card.toString().contains("data.rows"));
        assertFalse(card.toString().contains("month"));
    }

    @Test void directoryIsPagedScopedAndOmitsProjectAndDetailPayloads() throws Exception {
        var report = report();
        var first = (ObjectNode) report.at("/cards/0");
        first.put("domainName", "旧名称");
        first.putArray("coveredMetrics").add("成交额");
        first.putArray("caveats").add("含税");
        first.putArray("evidence").add("src/List.java");
        first.putArray("argHints").addObject().put("name", "region");
        first.putArray("fieldSemantics").addObject().put("path", "total").put("unit", "元");
        first.putArray("pageLocations").addObject().put("pageKey", "orders").put("routePath", "/orders")
                .put("cardTitle", "收入").put("breadcrumb", "经营").put("operationGuide", "筛选日期");
        ((ObjectNode) report.at("/cards/1")).put("domainKey", "missing").put("domainName", "库存");
        save(report);
        var controller = new ProjectSemanticInternalController(service);
        var page = controller.get("shop", null, null, null, 1, 1, "directory");
        assertEquals(7, page.size());
        assertEquals(1L, page.get("projectId").asLong());
        assertEquals("shop", page.get("projectCode").asText());
        assertEquals(1, page.get("revision").asInt());
        assertEquals(1, page.get("page").asInt());
        assertEquals(1, page.get("pageSize").asInt());
        assertEquals(2, page.get("total").asInt());
        assertEquals(json.readTree("""
                [{"qualifiedName":"shop:list","assetKind":"BUSINESS_METHOD","domainKey":"orders","domainName":"订单",
                  "summary":"交易明细","humanLocked":false,"coveredMetrics":["成交额"],
                  "pageLocations":[{"pageKey":"orders","routePath":"/orders","cardTitle":"收入"}]}]
                """), page.get("cards"));
        var next = service.directory("shop", null, null, null, 2, 1);
        assertFalse(next.at("/cards/0").has("acceptsObjects"));
        assertFalse(next.at("/cards/0").has("providesObjects"));
        assertEquals("库存", next.at("/cards/0/domainName").asText());
        assertEquals("HTTP_API", next.at("/cards/0/assetKind").asText());
        assertEquals(0, service.directory("shop", List.of("shop:stock"), null, "交易", 1, 150).get("total").asInt());
        var other = service.directory("other", null, null, null, 1, 150);
        assertEquals(0, other.get("revision").asInt());
        assertTrue(other.get("cards").isEmpty());
        var full = controller.get("shop", List.of("shop:list"), null, null, 1, 1, null);
        assertEquals("筛选日期", full.at("/cards/0/pageLocations/0/operationGuide").asText());
        assertEquals("订单", full.at("/cards/0/domainName").asText());
        assertFalse(full.get("disputes").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> controller.get("shop", null, null, null, 1, 1, "other"));
        for (int size : List.of(0, 151))
            assertThrows(IllegalArgumentException.class, () -> service.directory("shop", null, null, null, 1, size));
    }

    @Test void referencesFollowProjectVocabularyAndRetainExplicitParameterOverrides() throws Exception {
        var input = report();
        ((ObjectNode) input.at("/domains/0")).putArray("pageKeys").add("order.list");
        var first = (ObjectNode) input.at("/cards/0");
        first.put("domainName", "旧标签");
        first.putArray("termKeys").add("paid");
        var hints = first.putArray("argHints");
        hints.addObject().put("name", "payment").put("termKey", "paid");
        hints.addObject().put("name", "status").put("termKey", "paid").putObject("codeMap").put("1", "特殊映射");
        save(input);
        var update = json.createObjectNode().put("source", "CONSOLE");
        update.putArray("domains").addObject().put("key", "orders").put("name", "新板块").put("status", "CONNECTED")
                .putArray("pageKeys").add("order.list");
        update.putArray("glossary").addObject().put("key", "paid").put("term", "新词条").put("category", "STATUS")
                .putObject("codeMapping").put("P", "已付款");
        save(update);
        var snapshot = service.snapshot("shop", null, null);
        var card = snapshot.at("/cards/shop:list");
        assertEquals("新板块", card.get("domainName").asText());
        assertEquals("已付款", card.at("/argHints/0/codeMap/P").asText());
        assertEquals("特殊映射", card.at("/argHints/1/codeMap/1").asText());
        assertEquals("order.list", snapshot.at("/domains/0/pageKeys/0").asText());
        var detail = service.get("shop", null, "新板块", "新板", 1, 10);
        assertEquals("新板块", detail.at("/cards/0/domainName").asText());
        assertTrue(detail.at("/cards/0/argHints/0/codeMap").isMissingNode());
        var directory = service.directory("shop", null, null, "新板块", 1, 10);
        assertEquals("paid", directory.at("/cards/0/termKeys/0").asText());
        assertTrue(directory.at("/cards/0/argHints").isMissingNode());
        first.putArray("termKeys").add("foreign");
        assertThrows(IllegalArgumentException.class, () -> save(input));
        first.putArray("termKeys").add("paid").add("paid");
        assertThrows(IllegalArgumentException.class, () -> save(input));
        first.remove("termKeys");
        ((ObjectNode) hints.get(0)).put("termKey", "foreign");
        assertThrows(IllegalArgumentException.class, () -> save(input));
    }

    @Test void linkedDecisionRejectsStalePreviewAndLockedTargetsWithoutPartialWrites() throws Exception {
        save(report());
        var command = json.createObjectNode().put("selectedOption", "Y").put("expectedRevision", 0);
        command.putArray("qualifiedNames").add("shop:list");
        assertThrows(IllegalArgumentException.class, () -> tx.execute(s -> service.resolve("shop", "cutoff", command, 7L)));
        var lock = json.createObjectNode().put("source", "CONSOLE");
        lock.putArray("cards").addObject().put("qualifiedName", "shop:list").put("humanLocked", true);
        lock.putArray("glossary").addObject().put("key", "paid").put("term", "已付").put("category", "STATUS");
        command.put("expectedRevision", save(lock).path("revision").asInt());
        assertThrows(IllegalArgumentException.class, () -> tx.execute(s -> service.resolve("shop", "cutoff", command, 7L)));
        command.remove("qualifiedNames");
        command.putObject("glossaryEntry").put("key", "paid").put("term", "旧值").put("category", "STATUS");
        assertThrows(IllegalArgumentException.class, () -> tx.execute(s -> service.resolve("shop", "cutoff", command, 7L)));
        var current = service.get("shop", null, null, null, 1, 20);
        assertEquals(1, current.path("openDisputeCount").asInt());
        assertEquals("已付", current.at("/glossary/0/term").asText());
        assertTrue(current.at("/cards/0/caveats").isMissingNode());
    }

    @Test
    void idempotentAcrossConcurrentFirstReportsAndIncrementalBatches() throws Exception {
        var input = report();
        var first = CompletableFuture.supplyAsync(() -> save(input));
        var second = save(input);
        assertEquals(2, first.join().get("updatedCards").asInt() + second.get("updatedCards").asInt());
        var before = db.queryForList("SELECT * FROM capability_semantic_card ORDER BY qualified_name");
        assertFalse(save(input).get("changed").asBoolean());
        assertEquals(before, db.queryForList("SELECT * FROM capability_semantic_card ORDER BY qualified_name"));
        var result = service.get("shop", null, "orders", "交易", 1, 1);
        assertEquals(2, result.get("cardCount").asInt());
        assertEquals(1, result.get("total").asInt());
        assertEquals(1, result.get("openDisputeCount").asInt());
        assertEquals(0, result.get("lockedCardCount").asInt());
        assertEquals(1, result.get("revision").asInt());
        assertTrue(service.snapshot("shop", 1L, 1).path("unchanged").asBoolean());
        assertTrue(service.snapshot("shop", null, null).path("disputes").isEmpty());
        assertEquals(0, service.get("other", null, null, null, 1, null).get("cardCount").asInt());
        var delta = json.createObjectNode().put("source", "AI");
        delta.putArray("domains").addObject().put("key", "plans").put("name", "计划").put("status", "UNCONNECTED");
        assertEquals(2, save(delta).path("revision").asInt());
        assertEquals(2, service.snapshot("shop", 1L, 1).path("domains").size());
    }

    @Test
    void supportsFullMethodNameThroughUpsertQueryAndResolution() throws Exception {
        String name = "shop:" + "x".repeat(315);
        db.update("INSERT INTO capability_business_method_asset(project_id,qualified_name) VALUES(1, ?)", name);
        var input = report();
        var card = input.putArray("cards").addObject().put("qualifiedName", name)
                .put("assetKind", "BUSINESS_METHOD").put("summary", "交易明细");
        assertEquals(1, save(input).path("updatedCards").asInt());
        assertEquals(name, service.get("shop", List.of(name), null, null, 1, null).at("/cards/0/qualifiedName").asText());
        var command = json.createObjectNode().put("selectedOption", "Y");
        command.putArray("qualifiedNames").add(name);
        tx.execute(s -> service.resolve("shop", "cutoff", command, 7L));
        assertTrue(service.get("shop", List.of(name), null, null, 1, null).at("/cards/0/humanLocked").asBoolean());
        card.put("qualifiedName", name + "x");
        assertThrows(IllegalArgumentException.class, () -> save(input));
        assertThrows(IllegalArgumentException.class, () -> service.get("shop", List.of(name + "x"), null, null, 1, null));
    }

    @Test
    void cardsRequireTopLevelFieldsAndRejectNestedAliasesBeforeWriting() throws Exception {
        var nested = report();
        var first = (ObjectNode) nested.at("/cards/0");
        first.putObject("card").set("summary", first.remove("summary"));
        assertThrows(IllegalArgumentException.class, () -> save(nested));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM capability_semantic_card", Integer.class));
        assertTrue(save(report()).path("changed").asBoolean());
        assertEquals("交易明细", service.snapshot("shop", null, null).at("/cards/shop:list/summary").asText());
    }

    @Test
    void manualEditsLockCardsAndTermsUntilExplicitUnlock() throws Exception {
        save(report());
        var manual = json.createObjectNode().put("source", "CONSOLE");
        manual.putArray("cards").addObject().put("qualifiedName", "shop:list").put("summary", "人工定义");
        manual.putArray("glossary").addObject().put("key", "paid").put("term", "已付款").put("category", "STATUS");
        save(manual);
        var replay = save(report());
        assertFalse(replay.path("changed").asBoolean());
        assertEquals("shop:list", replay.at("/skippedLockedCards/0").asText());
        var read = service.get("shop", List.of("shop:list"), null, null, 1, null);
        assertEquals("人工定义", read.at("/cards/0/summary").asText());
        assertEquals("已付款", read.at("/glossary/0/term").asText());
        assertTrue(read.at("/glossary/0/humanLocked").asBoolean());
        assertEquals(1, read.path("lockedCardCount").asInt());
        manual.putArray("cards").addObject().put("qualifiedName", "shop:list").put("humanLocked", false);
        save(manual);
        assertEquals(1, save(report()).path("updatedCards").asInt());
    }

    @Test
    void resolutionPersistsOnlyVerifiedChoiceAndSurvivesAiReplay() throws Exception {
        save(report());
        var command = json.createObjectNode().put("selectedOption", "Z");
        assertThrows(IllegalArgumentException.class, () -> service.resolve("shop", "cutoff", command, 7L));
        command.put("selectedOption", "Y").put("resolutionNote", "包含当日");
        command.putArray("qualifiedNames").add("shop:list");
        command.putObject("glossaryEntry").put("key", "day").put("term", "截止日").put("category", "RULE");
        var resolved = tx.execute(s -> service.resolve("shop", "cutoff", command, 7L));
        assertEquals(7L, resolved.path("resolvedBy").asLong());
        assertEquals("RESOLVED", resolved.path("status").asText());
        assertEquals(resolved.path("resolvedAtMs"), service.resolve("shop", "cutoff", command, 8L).path("resolvedAtMs"));
        assertFalse(save(report()).path("changed").asBoolean());
        var snap = service.snapshot("shop", null, null);
        assertEquals("包含当日", snap.at("/cards/shop:list/caveats/0").asText());
        assertEquals("Y", snap.at("/disputes/0/selectedOption").asText());
        assertTrue(snap.at("/glossary/1/humanLocked").asBoolean());
        assertFalse(snap.at("/disputes/0").has("options"));
        assertEquals(0, service.get("shop", null, null, null, 1, null).path("openDisputeCount").asInt());
    }

    @Test
    void fullBatchUsesExactQualifiedNamesAndARepeatedReportDoesNotChangeTheRevision() {
        var batch = json.createObjectNode().put("source", "AI");
        var cards = batch.putArray("cards");
        for (int i = 0; i < 150; i++) {
            String name = "http-api:shop:prod:" + "%064x".formatted(i);
            db.update("INSERT INTO capability_http_api_asset VALUES(1,?)", name);
            cards.addObject().put("qualifiedName", name).put("assetKind", "HTTP_API")
                    .put("domainKey", "stock").put("summary", "测试库存" + i);
        }
        assertEquals(150, save(batch).path("updatedCards").asInt());
        assertFalse(save(batch).path("changed").asBoolean());
        var page = service.get("shop", null, "stock", "测试", 3, 50);
        assertEquals(150, page.path("total").asInt());
        assertEquals(50, page.path("cards").size());
        assertEquals(150, service.snapshot("shop", null, null).path("cards").size());
        assertFalse(service.snapshot("other", 1L, 1).has("unchanged"));
    }

    @Test
    void failedResolutionRollsBackBothChoiceAndCard() throws Exception {
        save(report());
        db.execute("ALTER TABLE capability_project_semantics ADD CONSTRAINT no_second_revision CHECK (revision < 2)");
        var command = json.createObjectNode().put("selectedOption", "Y");
        command.putArray("qualifiedNames").add("shop:list");
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> tx.execute(s -> service.resolve("shop", "cutoff", command, 8L)));
        var read = service.get("shop", List.of("shop:list"), null, null, 1, null);
        assertEquals(1, read.path("openDisputeCount").asInt());
        assertEquals(0, read.path("lockedCardCount").asInt());
        assertTrue(read.at("/cards/0/caveats").isMissingNode());
    }

    @Test
    void rejectsForgedResolutionForeignOwnerSecretsDirtyFieldsAndOversizedBatches() throws Exception {
        var request = report();
        assertThrows(IllegalArgumentException.class, () -> service.upsert("other", request, 2L));
        assertThrows(IllegalArgumentException.class, () -> service.upsert("shop", report().put("source","CONSOLE"), null));
        ((ObjectNode) request.at("/disputes/0")).put("status", "RESOLVED");
        assertThrows(IllegalArgumentException.class, () -> save(request));
        for (var value : List.of("apiKey=testonly", "Bearer testonly", "rpi_" + "a".repeat(28), "字".repeat(1001))) {
            var dirty = report();
            ((ObjectNode) dirty.at("/cards/1")).put("summary", value);
            assertThrows(IllegalArgumentException.class, () -> save(dirty));
        }
        var large = json.createObjectNode().put("source", "AI");
        var cards = large.putArray("cards");
        for (int i = 0; i < 151; i++) cards.addObject().put("qualifiedName", "shop:q"+i).put("summary","测试");
        assertThrows(IllegalArgumentException.class, () -> save(large));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM capability_semantic_card", Integer.class));
    }
}

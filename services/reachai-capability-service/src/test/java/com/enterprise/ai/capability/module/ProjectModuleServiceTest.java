package com.enterprise.ai.capability.module;

import com.enterprise.ai.capability.catalog.httpapi.HttpApiContractCanonicalizer;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiOperationContract;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiServiceScope;
import com.enterprise.ai.capability.internalauth.CapabilityVerifiedInternalServiceAuth;
import com.enterprise.ai.common.capability.ProjectModuleCatalog;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.*;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.enterprise.ai.capability.module.ProjectModuleStore.BUSINESS_METHOD;
import static com.enterprise.ai.capability.module.ProjectModuleStore.HTTP_API;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ProjectModuleServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpApiContractCanonicalizer contracts = new HttpApiContractCanonicalizer(json);
    private ProjectModuleService modules;
    private TransactionTemplate tx;
    private JdbcTemplate db;

    @BeforeEach
    void database() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var schema = new SchemaManager(DatabaseVendor.MYSQL);
        db.execute(schema.mysqlTableDdl("capability_project_module"));
        db.execute(schema.mysqlTableDdl("capability_module_assignment"));
        db.execute(schema.mysqlTableDdl("capability_module_reference"));
        db.execute("CREATE TABLE capability_scan_project(id BIGINT PRIMARY KEY, project_code VARCHAR)");
        db.execute("INSERT INTO capability_scan_project VALUES(1,'shop'),(2,'other'),(3,'pages')");
        db.execute("CREATE TABLE capability_project_semantics(project_id BIGINT,project_code VARCHAR,domains_json VARCHAR)");
        db.execute("CREATE TABLE capability_semantic_card(project_id BIGINT,project_code VARCHAR,asset_kind VARCHAR,qualified_name VARCHAR,domain_key VARCHAR,domain_name VARCHAR)");
        db.execute("""
                CREATE TABLE capability_business_method_asset(id BIGINT PRIMARY KEY,project_id BIGINT,qualified_name VARCHAR,
                    title VARCHAR,status VARCHAR,accepted_revision_id BIGINT,side_effect VARCHAR,
                    project_code VARCHAR DEFAULT 'shop',enabled BOOLEAN DEFAULT TRUE,description VARCHAR DEFAULT '')
                """);
        db.execute("""
                CREATE TABLE capability_business_method_revision(id BIGINT PRIMARY KEY,asset_id BIGINT,invocation_hash VARCHAR)
                """);
        db.execute("""
                CREATE TABLE capability_source_state(qualified_name VARCHAR PRIMARY KEY,project_id BIGINT,
                    project_code VARCHAR,source_contract_hash VARCHAR,accepted_contract_hash VARCHAR,availability VARCHAR)
                """);
        db.execute("""
                CREATE TABLE capability_http_api_asset(id BIGINT PRIMARY KEY,project_id BIGINT,qualified_name VARCHAR,
                    http_method VARCHAR,route_template VARCHAR,status VARCHAR,project_code VARCHAR,environment VARCHAR,
                    identity_hash VARCHAR,mapping_conditions_json VARCHAR,accepted_contract_hash VARCHAR,accepted_contract_json CLOB)
                """);
        db.execute("""
                INSERT INTO capability_business_method_asset
                    (id,project_id,qualified_name,title,status,accepted_revision_id,side_effect) VALUES
                    (1,1,'shop:orders','查询订单','ACCEPTED',1,'READ_ONLY'),
                    (2,1,'shop:refund','申请退款','ACCEPTED',2,'WRITE'),
                    (3,1,'shop:edit','编辑商品','ACCEPTED',3,'IDEMPOTENT_WRITE'),
                    (4,1,'shop:stock','同步库存','ACCEPTED',4,'OTHER'),
                    (5,1,'shop:removed','旧查询','REMOVED',5,'READ_ONLY'),
                    (6,1,'shop:draft','未接纳','UNACCEPTED',NULL,'READ_ONLY'),
                    (7,2,'other:orders','查询订单','ACCEPTED',7,'READ_ONLY')
                """);
        db.execute("UPDATE capability_business_method_asset SET project_code='other' WHERE project_id=2");
        db.execute("""
                INSERT INTO capability_http_api_asset VALUES
                    (1,1,'http-api:shop:prod:1','GET','/orders','DISCOVERED','shop','prod',NULL,NULL,NULL,NULL),
                    (2,1,'http-api:shop:prod:2','GET','/details','ACCEPTED','shop','prod',NULL,NULL,'bad','{}')
                """);
        modules = new ProjectModuleService(new ProjectModuleStore(db, contracts), json);
    }

    @Test
    void projectsWithoutSemanticEvidenceRemainEditableWithoutAFeatureFlag() {
        assertTrue(modules.get(1L).moduleHints().isEmpty());
        create(1, "订单");
        assertTrue(modules.get(1L).moduleHints().isEmpty());
    }

    @Test
    void projectHintsRequireAnExactTypedAssetAndLocalSemanticEvidence() {
        db.execute("""
                INSERT INTO capability_project_semantics VALUES
                  (1,'shop','[{"key":"orders","name":"订单管理（含订单、退款）"}]'),
                  (2,'other','[{"key":"orders","name":"外部订单"}]')
                """);
        db.execute("""
                INSERT INTO capability_semantic_card VALUES
                  (1,'shop','BUSINESS_METHOD','shop:orders','orders','明细'),
                  (1,'shop','BUSINESS_METHOD','shop:refund','refund','退款 · 明细'),
                  (1,'shop','HTTP_API','shop:stock','stock','类型错误'),
                  (1,'shop','BUSINESS_METHOD','shop:stock',NULL,'InventoryController'),
                  (1,'shop','BUSINESS_METHOD','shop:edit','goods','商品'),
                  (1,'shop','BUSINESS_METHOD','shop:removed','old','已移除'),
                  (1,'shop','BUSINESS_METHOD','shop:draft','new','待接纳'),
                  (1,'shop','HTTP_API','http-api:shop:prod:1','test','仅发现'),
                  (1,'shop','HTTP_API','http-api:shop:prod:2',NULL,'销售'),
                  (2,'other','BUSINESS_METHOD','shop:orders','foreign','其他项目'),
                  (1,'other','BUSINESS_METHOD','shop:orders','stale','错误编码')
                """);
        db.execute("UPDATE capability_business_method_asset SET project_code='other' WHERE id=3");
        var catalog = modules.get(1L);
        assertEquals(List.of(new Hint("BUSINESS_METHOD", 1L, "orders", "订单管理"),
                new Hint("BUSINESS_METHOD", 2L, "refund", "退款"),
                new Hint("HTTP_API", 2L, null, "销售")), catalog.moduleHints());
        assertTrue(catalog.modules().isEmpty());
        assertTrue(modules.get(2L).moduleHints().isEmpty());
        db.execute("UPDATE capability_project_semantics SET domains_json='invalid' WHERE project_id=1");
        assertEquals("明细", modules.get(1L).moduleHints().get(0).domainName());
    }

    private String create(long project, String name) {
        return tx.execute(s -> modules.create(project, new Create(name, "说明"), 8L)).modules().stream()
                .filter(module -> module.name().equals(name)).findFirst().orElseThrow().moduleKey();
    }

    private ProjectModuleCatalog assign(Assignment... items) {
        return tx.execute(s -> modules.assign(1L, new Assignments(List.of(items)), 8L));
    }

    private ProjectModuleCatalog update(long project, String key, String name, String status, long revision) {
        return tx.execute(s -> modules.update(project, key, new Update(name, "说明", status, revision), 8L));
    }

    private static Resource owner(ProjectModuleCatalog catalog, String type, long id) {
        return catalog.resources().stream().filter(r -> type.equals(r.subjectType()) && r.subjectId() == id)
                .findFirst().orElseThrow();
    }

    @Test
    void directorySeparatesMethodEnablementFromSourceEvidence() {
        db.execute("UPDATE capability_business_method_asset SET description='按单号查询',enabled=FALSE WHERE id=1");
        db.execute("""
                INSERT INTO capability_business_method_revision VALUES
                    (1,1,'one'),(2,2,'two'),(3,2,'three'),(5,5,'five')
                """);
        db.execute("""
                INSERT INTO capability_source_state VALUES
                    ('shop:orders',1,'shop','one','one','READY'),
                    ('shop:refund',1,'shop','new','two','READY'),
                    ('shop:edit',1,'shop','three','three','READY'),
                    ('shop:removed',1,'shop','five','five','READY')
                """);
        var catalog = modules.get(1L);
        var method = owner(catalog, BUSINESS_METHOD, 1);
        assertFalse(method.methodEnabled());
        assertEquals("按单号查询", method.methodDescription());
        assertEquals("READY", method.sourceAvailability());
        assertTrue(owner(catalog, BUSINESS_METHOD, 2).methodEnabled());
        assertEquals("CONTRACT_DRIFT", owner(catalog, BUSINESS_METHOD, 2).sourceAvailability());
        assertEquals("CONTRACT_DRIFT", owner(catalog, BUSINESS_METHOD, 3).sourceAvailability());
        assertEquals("SOURCE_UNKNOWN", owner(catalog, BUSINESS_METHOD, 4).sourceAvailability());
        assertTrue(catalog.resources().stream().noneMatch(r -> "shop:removed".equals(r.qualifiedName())));
        var http = owner(catalog, HTTP_API, 1);
        assertNull(http.methodEnabled());
        assertNull(http.methodDescription());
        assertNull(http.sourceAvailability());
        db.execute("UPDATE capability_source_state SET project_id=2 WHERE qualified_name='shop:orders'");
        assertEquals("CONTRACT_DRIFT", owner(modules.get(1L), BUSINESS_METHOD, 1).sourceAvailability());
        db.execute("UPDATE capability_source_state SET project_id=1, source_contract_hash=NULL WHERE qualified_name='shop:orders'");
        assertEquals("SOURCE_MISSING", owner(modules.get(1L), BUSINESS_METHOD, 1).sourceAvailability());
    }

    @Test
    void controllerDeserializesTypedEditsAndUsesOnlyTheVerifiedActor() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new ProjectModuleInternalController(modules)).build();
        var auth = new CapabilityVerifiedInternalServiceAuth(InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, null, "51");
        String base = "/internal/capability/projects/by-id/1/modules";
        String input = """
                {"name":"订单管理","description":"客服处理订单","updatedBy":100}
                """;
        mvc.perform(post(base + "/create").contentType("application/json").content(input)).andExpect(status().isBadRequest());
        var data = mvc.perform(post(base + "/create").contentType("application/json").content(input)
                        .requestAttr(CapabilityVerifiedInternalServiceAuth.REQUEST_ATTR, auth))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var created = json.readValue(data, ProjectModuleCatalog.class);
        var key = created.modules().get(0).moduleKey();
        assertEquals("订单管理", created.modules().get(0).name());
        assertEquals(51L, db.queryForObject("SELECT updated_by FROM capability_project_module", Long.class));
        var assign = new Assignments(List.of(new Assignment(BUSINESS_METHOD, 1L, key, List.of(), 0L)));
        var request = post(base + "/assign").requestAttr(CapabilityVerifiedInternalServiceAuth.REQUEST_ATTR, auth)
                .contentType("application/json").content(json.writeValueAsBytes(assign));
        mvc.perform(request).andExpect(status().isOk());
        mvc.perform(request).andExpect(status().isConflict());
        var projection = mvc.perform(get(base + "/scope")).andExpect(status().isOk()).andReturn().getResponse();
        assertEquals(List.of(new Member("shop:orders", key)),
                json.readValue(projection.getContentAsByteArray(), Scope.class).resources());
    }

    @Test
    void purePageProjectNeedsNeitherAnAssetNorAnExistingGroupAndRenamePreservesItsKey() {
        assertThrows(IllegalArgumentException.class, () -> modules.get(55L));
        String key = create(3L, "商品编辑");
        assertTrue(modules.get(3L).resources().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> create(3L, "  商品编辑  "));
        assertThrows(IllegalArgumentException.class, () -> create(3L, " "));
        assertThrows(IllegalArgumentException.class, () -> update(1L, key, "串项目", "ACTIVE", 1));
        Entry renamed = update(3L, key, "商品维护", "ACTIVE", 1).modules().get(0);
        assertEquals(new Entry(key, "商品维护", "说明", "ACTIVE", 2), renamed);
        assertThrows(IllegalStateException.class, () -> update(3L, key, "过期", "ACTIVE", 1));
        var blocked = assertThrows(IllegalStateException.class, () -> update(3L, key, "商品维护", "ARCHIVED", 2));
        assertTrue(blocked.getMessage().contains("页面"));
        assertEquals(renamed, modules.get(3L).modules().get(0));
        assertThrows(IllegalArgumentException.class, () -> modules.archive(3L, key, new Archive("COMMIT", 2L), 1L));
        assertEquals("ARCHIVING", modules.archive(3L, key, new Archive("PREPARE", 2L), 1L).status());
        assertFalse(modules.activeKeys(3L).keys().contains(key));
        assertThrows(IllegalArgumentException.class, () -> create(3L, "商品维护"));
        assertEquals("ACTIVE", modules.archive(3L, key, new Archive("CANCEL", 3L), 1L).status());
        assertTrue(modules.activeKeys(3L).keys().contains(key));
        modules.archive(3L, key, new Archive("PREPARE", 4L), 1L);
        modules.archive(3L, key, new Archive("PREPARE", 5L), 1L);
        assertThrows(IllegalStateException.class, () -> modules.archive(3L, key, new Archive("COMMIT", 5L), 1L));
        assertEquals("ARCHIVED", modules.archive(3L, key, new Archive("COMMIT", 6L), 1L).status());
        assertThrows(IllegalArgumentException.class, () -> update(3L, key, "重用", "ACTIVE", 7));
    }

    @Test
    void validatesEveryTypedOwnerRevisionAndReferenceBeforeAtomicBatchAndChecksBothArchiveEdges() {
        var a = create(1L, "销售");
        var b = create(1L, "售后");
        var c = create(1L, "物流");
        var foreign = create(2L, "其他");
        var method = new Assignment(BUSINESS_METHOD, 1L, a, List.of(c, b), 0L);
        for (var invalid : List.of(
                method, new Assignment(BUSINESS_METHOD, 7L, a, List.of(), 0L),
                new Assignment("SOURCE_OBSERVATION", 2L, a, List.of(), 0L),
                new Assignment(BUSINESS_METHOD, 6L, a, List.of(), 0L),
                new Assignment(HTTP_API, 3L, a, List.of(), 0L),
                new Assignment(HTTP_API, 1L, foreign, List.of(), 0L),
                new Assignment(HTTP_API, 1L, a, List.of(foreign), 0L),
                new Assignment(HTTP_API, 1L, a, List.of(b, b), 0L),
                new Assignment(HTTP_API, 1L, a, List.of(a), 0L))) {
            assertThrows(IllegalArgumentException.class, () -> assign(method, invalid));
        }
        assertThrows(IllegalStateException.class, () -> assign(method, new Assignment(HTTP_API, 1L, b, List.of(), 1L)));
        assertEquals(0, owner(modules.get(1L), BUSINESS_METHOD, 1).revision());
        var after = assign(method, new Assignment(HTTP_API, 1L, b, List.of(), 0L));
        assertEquals(List.of(b, c).stream().sorted().toList(), owner(after, BUSINESS_METHOD, 1).referenceModuleKeys());
        assertEquals(b, owner(after, HTTP_API, 1).primaryModuleKey());
        assertEquals(after, assign(new Assignment(BUSINESS_METHOD, 1L, a, List.of(b, c), 1L)));
        assertTrue(assertThrows(IllegalStateException.class, () -> update(1L, a, "销售", "ARCHIVED", 1))
                .getMessage().contains("主归属"));
        assertTrue(assertThrows(IllegalStateException.class, () -> update(1L, c, "物流", "ARCHIVED", 1))
                .getMessage().contains("跨模块引用"));
        assertThrows(IllegalStateException.class, () -> assign(method));
        assign(new Assignment(BUSINESS_METHOD, 1L, b, List.of(), 1L));
        db.update("UPDATE capability_project_module SET status='ARCHIVED' WHERE project_id=1 AND module_key=?", c);
        assertThrows(IllegalArgumentException.class, () -> assign(new Assignment(HTTP_API, 1L, c, List.of(), 1L)));
        assertEquals(8L, db.queryForObject("SELECT updated_by FROM capability_module_assignment WHERE subject_type='HTTP_API'", Long.class));
    }

    @Test
    void scopeReadsOnlyPrimaryOwnerIdentitiesWithoutOpeningStoredContractsOrClassifications() {
        var key = create(1L, "销售");
        var reference = create(1L, "物流");
        assertTrue(modules.scope(1L).resources().isEmpty());
        assign(new Assignment(BUSINESS_METHOD, 1L, key, List.of(reference), 0L),
                new Assignment(HTTP_API, 1L, reference, List.of(), 0L),
                new Assignment(HTTP_API, 2L, null, List.of(reference), 0L));
        db.execute("ALTER TABLE capability_http_api_asset DROP COLUMN accepted_contract_json");
        var scope = modules.scope(1L);
        assertEquals(2, scope.modules().size());
        assertEquals(List.of(new Member("http-api:shop:prod:1", reference), new Member("shop:orders", key)), scope.resources());
        assertTrue(modules.scope(2L).resources().isEmpty());
        db.execute("UPDATE capability_business_method_asset SET status='UNACCEPTED',accepted_revision_id=NULL WHERE id=1");
        assertEquals(List.of(new Member("http-api:shop:prod:1", reference)), modules.scope(1L).resources());
    }

    @Test
    void concurrencyAllowsOneFirstAssignmentAndLaterDatabaseFailureRollsBackAllItems() throws Exception {
        var key = create(1L, "销售");
        var method = new Assignment(BUSINESS_METHOD, 1L, key, List.of(), 0L);
        var other = new Assignment(HTTP_API, 1L, key, List.of(), 0L);
        db.execute("ALTER TABLE capability_module_assignment ADD CONSTRAINT fail_batch CHECK (subject_type<>'HTTP_API')");
        assertThrows(DataIntegrityViolationException.class, () -> assign(method, other));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM capability_module_assignment", Integer.class));
        var first = CompletableFuture.supplyAsync(() -> tryAssign(method));
        boolean second = tryAssign(method);
        assertNotEquals(second, first.get(10, TimeUnit.SECONDS));
        assertEquals(1, owner(modules.get(1L), BUSINESS_METHOD, 1).revision());
    }

    private boolean tryAssign(Assignment item) {
        try {
            assign(item);
            return true;
        } catch (IllegalStateException stale) {
            assertTrue(stale.getMessage().contains("变化"));
            return false;
        }
    }

    @Test
    void acceptedContractDeterminesRiskAndMissingOrDamagedEvidenceNeverMeansRead() {
        db.update("UPDATE capability_business_method_asset SET side_effect='IRREVERSIBLE' WHERE id=2");
        var scope = new HttpApiServiceScope(1L, "shop", "prod");
        for (int id = 3; id <= 4; id++) {
            var contract = contracts.canonicalize(scope, new HttpApiOperationContract("POST", "", "/orders/" + id,
                    null, null, null, null, null, id == 3 ? "READ_ONLY" : "IRREVERSIBLE"));
            db.update("""
                    INSERT INTO capability_http_api_asset VALUES (?,1,?,?,?,'ACCEPTED','shop','prod',?,?,?,?)
                    """, id, contract.qualifiedName(), contract.httpMethod(), contract.routeTemplate(), contract.identityHash(),
                    contract.mappingConditionsJson(), contract.contractHash(), contract.contractJson());
        }
        var catalog = modules.get(1L);
        assertEquals("READ", owner(catalog, BUSINESS_METHOD, 1).riskLevel());
        assertEquals("IRREVERSIBLE", owner(catalog, BUSINESS_METHOD, 2).riskLevel());
        assertEquals("WRITE", owner(catalog, BUSINESS_METHOD, 3).riskLevel());
        assertEquals("UNKNOWN", owner(catalog, BUSINESS_METHOD, 4).riskLevel());
        assertEquals(4, catalog.resources().stream().filter(r -> BUSINESS_METHOD.equals(r.subjectType())).count());
        assertEquals("UNKNOWN", owner(catalog, HTTP_API, 1).riskLevel());
        assertEquals("UNKNOWN", owner(catalog, HTTP_API, 2).riskLevel());
        assertEquals("READ", owner(catalog, HTTP_API, 3).riskLevel());
        assertEquals("IRREVERSIBLE", owner(catalog, HTTP_API, 4).riskLevel());
        assertTrue(owner(catalog, HTTP_API, 3).qualifiedName().startsWith("http-api:shop:prod:"));
        db.update("UPDATE capability_http_api_asset SET route_template='/changed' WHERE id=3");
        assertEquals("UNKNOWN", owner(modules.get(1L), HTTP_API, 3).riskLevel());
    }
}

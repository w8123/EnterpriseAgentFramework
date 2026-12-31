package com.enterprise.ai.control.store;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.api.management.McpHubManagementAccess;
import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ControlProjectStoreServiceTest {

    private final DriverManagerDataSource source = new DriverManagerDataSource(
            "jdbc:h2:mem:store_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
    private final JdbcTemplate jdbc = new JdbcTemplate(source);
    private ControlProjectEntityStoreMapper mapper;
    private ControlProjectStoreService storeService;

    @BeforeEach
    void setUp() throws Exception {
        var schema = new SchemaManager(DatabaseVendor.MYSQL);
        jdbc.execute(schema.mysqlTableDdl("control_project_entity_store").split(" ENGINE=")[0]);
        mapper = newMapper();
        storeService = service(mapper);
    }

    private ControlProjectEntityStoreMapper newMapper() throws Exception {
        var configuration = new MybatisConfiguration();
        configuration.addMapper(ControlProjectEntityStoreMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(configuration);
        return new SqlSessionTemplate(factory.getObject()).getMapper(ControlProjectEntityStoreMapper.class);
    }

    private ControlProjectStoreService service(ControlProjectEntityStoreMapper storeMapper) {
        var proxy = new ProxyFactory(new ControlProjectStoreService(storeMapper, new ObjectMapper()));
        var transactions = new TransactionInterceptor();
        transactions.setTransactionManager(new DataSourceTransactionManager(source));
        transactions.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        proxy.addAdvice(transactions);
        return (ControlProjectStoreService) proxy.getProxy();
    }

    @AfterEach
    void tearDown() {
        jdbc.execute("SHUTDOWN");
    }

    @Test
    void putGetUpdateDeleteAndIsolateProjectsAcrossNamespaces() throws Exception {
        var saved = storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                10L,
                "crm-service",
                List.of("customer", "cust_1024"),
                "preferences",
                Map.of("tier", "VIP", "channel", "飞书", "profile", Map.of("region", "CN-East")),
                null,
                List.of(1f, 0f),
                "model",
                3600), "sdk-tester");

        assertThat(saved.namespacePath()).isEqualTo("customer/cust_1024");
        assertThat(saved.namespace()).containsExactly("customer", "cust_1024");
        assertThat(saved.contentDigest()).hasSize(64);
        assertThat(saved.expiresAt()).isNotBlank();

        var restarted = service(newMapper());
        var fetched = restarted.getItem(10L, "crm-service", "customer/cust_1024", "preferences");
        assertThat(fetched.found()).isTrue();
        assertThat(fetched.item()).isEqualTo(saved);

        // Cross-project isolation
        var otherProj = storeService.getItem(11L, "erp-service", List.of("customer", "cust_1024"), "preferences");
        assertThat(otherProj.found()).isFalse();
        assertThat(otherProj.item()).isNull();

        // Update preserves key and updates digest
        var updated = restarted.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                10L,
                "crm-service",
                "customer/cust_1024",
                "preferences",
                Map.of("tier", "SVIP", "channel", "企微"),
                null,
                null,
                null,
                null), "sdk-tester");
        assertThat(updated.contentDigest()).isNotEqualTo(saved.contentDigest());
        assertThat(updated.createdAt()).isEqualTo(saved.createdAt());
        assertThat(updated.expiresAt()).isNull();
        assertThat(updated.embeddingModel()).isNull();
        assertThat(storeService.getItem(10L, "crm-service", "customer/cust_1024", "preferences").item()).isEqualTo(updated);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM control_project_entity_store
                WHERE project_id = 10 AND embedding_json IS NULL AND expires_at IS NULL
                """, Integer.class)).isEqualTo(1);

        var deleted = storeService.deleteItem(10L, "crm-service", List.of("customer", "cust_1024"), "preferences");
        assertThat(deleted.deleted()).isTrue();
        assertThat(restarted.getItem(10L, "crm-service", "customer/cust_1024", "preferences").found()).isFalse();
        assertThat(restarted.deleteItem(10L, "crm-service", "customer/cust_1024", "preferences").deleted()).isFalse();
    }

    private long ownerId(String project) {
        return "crm".equals(project) ? 1L : 2L;
    }

    private ControlProjectStoreService.PutStoreItemCommand item(String project, String tier) {
        return new ControlProjectStoreService.PutStoreItemCommand(ownerId(project), project, "customer/vip", "preferences",
                Map.of("tier", tier), null, null, null, 3600);
    }

    private ControlProjectStoreService.SearchStoreCommand customers(String project) {
        return new ControlProjectStoreService.SearchStoreCommand(ownerId(project), project, List.of("customer"), null, null, null, 10);
    }

    @Test
    void expiredItemsStayHiddenAndSameKeysInOtherProjectsAreIndependent() {
        storeService.putItem(item("crm", "gold"), "alice");
        storeService.putItem(item("erp", "silver"), "bob");
        jdbc.update("UPDATE control_project_entity_store SET expires_at = '2000-01-01' WHERE project_code = 'crm'");
        assertThat(storeService.getItem(1L, "crm", "customer/vip", "preferences").found()).isFalse();
        assertThat(storeService.searchItems(customers("crm"))).isEmpty();
        assertThat(storeService.listNamespaces(1L, "crm", "customer", null, null)).isEmpty();
        assertThat(storeService.searchItems(customers("erp"))).singleElement()
                .satisfies(hit -> assertThat(hit.value()).containsEntry("tier", "silver"));
        assertThat(storeService.listNamespaces(2L, "erp", List.of("customer"), null, null)).hasSize(1);
        storeService.deleteItem(1L, "crm", "customer/vip", "preferences");
        assertThat(storeService.getItem(2L, "erp", "customer/vip", "preferences").found()).isTrue();
    }

    @Test
    void unavailableStoreFailsAllOperationsAndRecoveryReadsOnlyCommittedData() {
        var original = storeService.putItem(item("crm", "gold"), "alice");
        jdbc.execute("ALTER TABLE control_project_entity_store RENAME TO offline_store");
        assertThatThrownBy(() -> storeService.putItem(item("crm", "silver"), "bob"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> storeService.getItem(1L, "crm", "customer/vip", "preferences"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> storeService.deleteItem(1L, "crm", "customer/vip", "preferences"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> storeService.searchItems(customers("crm"))).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> storeService.listNamespaces(1L, "crm", null, null, null))
                .isInstanceOf(DataAccessException.class);
        jdbc.execute("ALTER TABLE offline_store RENAME TO control_project_entity_store");
        assertThat(storeService.getItem(1L, "crm", "customer/vip", "preferences").item()).isEqualTo(original);
    }

    @Test
    void consoleChecksProjectScopeBeforeStorageAndDoesNotAuditFailedWritesAsSuccessful() {
        var audit = mock(PlatformAuthAuditService.class);
        var projects = mock(CapabilityProjectOnboardingClient.class);
        var console = new ProjectStoreConsoleController(storeService, new McpHubManagementAccess(), audit, projects);
        var request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, new PlatformAuthenticatedSession(
                new PlatformPrincipal(1L, "alice", "Alice"), "session", LocalDateTime.now().plusMinutes(5),
                List.of(), List.of(PlatformPermissions.PLATFORM_WRITE),
                List.of(new PlatformPermissionGrant(PlatformPermissions.PLATFORM_WRITE, "PROJECT", "crm"))));
        jdbc.execute("ALTER TABLE control_project_entity_store RENAME TO offline_store");
        assertThatThrownBy(() -> console.deleteItem(request, "erp", "customer/vip", "preferences"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(projects);
        when(projects.getProjectByCode("crm")).thenReturn(Map.of("projectId", 1, "projectCode", "crm"));
        var body = new ProjectStoreConsoleController.ConsolePutRequest(
                "crm", List.of("customer", "vip"), "preferences", Map.of("tier", "gold"), null, null);
        assertThatThrownBy(() -> console.putItem(request, body)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> console.deleteItem(request, "crm", "customer/vip", "preferences"))
                .isInstanceOf(DataAccessException.class);
        verifyNoInteractions(audit);
    }

    @Test
    void consoleRequiresCanonicalProjectIdentityAfterAuthorization() {
        var projects = mock(CapabilityProjectOnboardingClient.class);
        var audit = mock(PlatformAuthAuditService.class);
        var console = new ProjectStoreConsoleController(storeService, new McpHubManagementAccess(), audit, projects);
        var request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, new PlatformAuthenticatedSession(
                new PlatformPrincipal(1L, "alice", "Alice"), "session", LocalDateTime.now().plusMinutes(5),
                List.of(), List.of(PlatformPermissions.PLATFORM_WRITE, PlatformPermissions.PLATFORM_READ),
                List.of(new PlatformPermissionGrant(PlatformPermissions.PLATFORM_WRITE, "PROJECT", "crm"),
                        new PlatformPermissionGrant(PlatformPermissions.PLATFORM_READ, "PROJECT", "crm"))));
        var body = new ProjectStoreConsoleController.ConsolePutRequest(
                "crm", List.of("customer", "vip"), "preferences", Map.of("tier", "gold"), null, null);
        for (var summary : List.<Map<String, Object>>of(Map.of("id", 1, "projectCode", "crm"),
                Map.of("projectId", 1, "id", 2, "projectCode", "crm"), Map.of("projectId", 0, "projectCode", "crm"),
                Map.of("projectId", 1), Map.of("projectId", 1, "projectCode", "erp"))) {
            when(projects.getProjectByCode("crm")).thenReturn(summary);
            assertThatThrownBy(() -> console.putItem(request, body)).isInstanceOfSatisfying(
                    ResponseStatusException.class, e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
            assertThatThrownBy(() -> console.getItem(request, "crm", "customer/vip", "preferences"))
                    .isInstanceOf(ResponseStatusException.class);
        }
        verifyNoInteractions(audit);
        when(projects.getProjectByCode("crm")).thenReturn(Map.of("projectId", 1L, "projectCode", "crm"));
        console.putItem(request, body);
        assertThat(storeService.getItem(1L, "crm", "customer/vip", "preferences").found()).isTrue();
        assertThat(console.getItem(request, "crm", "customer/vip", "preferences").getData().found()).isTrue();
    }

    @Test
    void unknownOrDifferentOwnerCannotBeReadDeletedOrClaimedByCode() {
        storeService.putItem(item("crm", "gold"), "alice");
        jdbc.execute("ALTER TABLE control_project_entity_store ALTER COLUMN project_id DROP NOT NULL");
        for (Long existing : new Long[]{2L, null}) {
            jdbc.update("UPDATE control_project_entity_store SET project_id = ?", existing);
            assertThat(storeService.getItem(1L, "crm", "customer/vip", "preferences").found()).isFalse();
            assertThat(storeService.searchItems(customers("crm"))).isEmpty();
            assertThat(storeService.listNamespaces(1L, "crm", null, null, null)).isEmpty();
            assertThat(storeService.deleteItem(1L, "crm", "customer/vip", "preferences").deleted()).isFalse();
            assertThatThrownBy(() -> storeService.putItem(item("crm", "silver"), "bob"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
            assertThat(jdbc.queryForObject("SELECT project_id FROM control_project_entity_store", Long.class)).isEqualTo(existing);
            assertThat(jdbc.queryForObject("SELECT updated_by FROM control_project_entity_store", String.class)).isEqualTo("alice");
        }
    }

    @Test
    void requiresPositiveOwnerIdEvenForAnEmptyStore() {
        for (Long invalid : new Long[]{null, 0L, -1L}) {
            assertThatThrownBy(() -> storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                    invalid, "crm", "customer", "k", Map.of(), null, null, null, null), "alice"))
                    .isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(() -> storeService.getItem(invalid, "crm", "customer", "k")).isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(() -> storeService.deleteItem(invalid, "crm", "customer", "k")).isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(() -> storeService.searchItems(new ControlProjectStoreService.SearchStoreCommand(
                    invalid, "crm", null, null, null, null, null))).isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(() -> storeService.listNamespaces(invalid, "crm", null, null, null)).isInstanceOf(ResponseStatusException.class);
        }
    }

    @Test
    void duplicateKeyAndUnconfirmedUpdateDoNotReplaceTheSavedItem() {
        var original = storeService.putItem(item("crm", "gold"), "alice");
        var stale = mock(ControlProjectEntityStoreMapper.class, delegatesTo(mapper));
        doReturn(null).when(stale).selectOne(any());
        assertThatThrownBy(() -> service(stale).putItem(item("crm", "silver"), "bob"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        var failed = mock(ControlProjectEntityStoreMapper.class, delegatesTo(mapper));
        doReturn(0).when(failed).updateById(any(ControlProjectEntityStoreEntity.class));
        assertThatThrownBy(() -> service(failed).putItem(item("crm", "silver"), "bob"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(storeService.getItem(1L, "crm", "customer/vip", "preferences").item()).isEqualTo(original);
    }

    @Test
    void unconfirmedInsertAndDeleteRollBackActualSqlChanges() {
        var failed = mock(ControlProjectEntityStoreMapper.class, delegatesTo(mapper));
        doAnswer(call -> {
            assertThat(mapper.insert(call.getArgument(0, ControlProjectEntityStoreEntity.class))).isEqualTo(1);
            return 0;
        }).when(failed).insert(any(ControlProjectEntityStoreEntity.class));
        assertThatThrownBy(() -> service(failed).putItem(item("crm", "gold"), "alice"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(storeService.getItem(1L, "crm", "customer/vip", "preferences").found()).isFalse();

        var original = storeService.putItem(item("crm", "gold"), "alice");
        doAnswer(call -> {
            assertThat(mapper.delete(call.getArgument(0))).isEqualTo(1);
            return -1;
        }).when(failed).delete(any());
        assertThatThrownBy(() -> service(failed).deleteItem(1L, "crm", "customer/vip", "preferences"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(storeService.getItem(1L, "crm", "customer/vip", "preferences").item()).isEqualTo(original);
    }

    @Test
    void missingReadBackAfterInsertRollsBackTheUnconfirmedItem() {
        var failed = mock(ControlProjectEntityStoreMapper.class, delegatesTo(mapper));
        doReturn(null).when(failed).selectOne(any());
        assertThatThrownBy(() -> service(failed).putItem(item("crm", "gold"), "alice"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("could not be confirmed");
        assertThat(storeService.getItem(1L, "crm", "customer/vip", "preferences").found()).isFalse();
    }

    @Test
    void missingActorCannotWriteAndCorruptDataCannotBecomeAnEmptyResult() {
        assertThatThrownBy(() -> storeService.putItem(item("crm", "gold"), " "))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(storeService.searchItems(customers("crm"))).isEmpty();
        storeService.putItem(item("crm", "gold"), "alice");
        jdbc.update("UPDATE control_project_entity_store SET value_json = 'not-json'");
        assertThatThrownBy(() -> storeService.getItem(1L, "crm", "customer/vip", "preferences"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> storeService.searchItems(customers("crm"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void searchSupportsMetadataFilterLexicalCjkAndVectorHybridRanking() {
        storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                1L, "crm-service", List.of("ticket", "after_sales"), "t_101",
                Map.of("category", "refund", "summary", "客户申请冷链破损全额退款", "meta", Map.of("priority", "P0")),
                null, List.of(0.95f, 0.05f, 0.0f), "bge-m3", null), "tester");

        storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                1L, "crm-service", List.of("ticket", "after_sales"), "t_102",
                Map.of("category", "invoice", "summary", "增值税专用发票重开申请", "meta", Map.of("priority", "P2")),
                null, List.of(0.05f, 0.95f, 0.0f), "bge-m3", null), "tester");

        storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                1L, "crm-service", List.of("customer", "vip"), "c_201",
                Map.of("category", "refund", "summary", "历史退货白名单策略", "meta", Map.of("priority", "P0")),
                null, List.of(0.85f, 0.15f, 0.0f), "bge-m3", null), "tester");

        // 1) Namespace prefix + nested filter + CJK lexical query
        var lexicalHits = storeService.searchItems(new ControlProjectStoreService.SearchStoreCommand(
                1L, "crm-service",
                List.of("ticket"),
                "冷链破损退款",
                null,
                Map.of("meta.priority", "P0"),
                10));
        assertThat(lexicalHits).hasSize(1);
        assertThat(lexicalHits.get(0).key()).isEqualTo("t_101");
        assertThat(lexicalHits.get(0).matchType()).isEqualTo("LEXICAL");

        // 2) Vector semantic search ranks t_102 first when querying invoice embedding direction
        var vectorHits = storeService.searchItems(new ControlProjectStoreService.SearchStoreCommand(
                1L, "crm-service",
                "ticket",
                null,
                List.of(0.0f, 1.0f, 0.0f),
                null,
                10));
        assertThat(vectorHits).isNotEmpty();
        assertThat(vectorHits.get(0).key()).isEqualTo("t_102");
        assertThat(vectorHits.get(0).matchType()).isEqualTo("SEMANTIC");

        // 3) Namespace aggregation with maxDepth=1
        var topNamespaces = storeService.listNamespaces(1L, "crm-service", null, 1, 20);
        assertThat(topNamespaces).extracting(ControlProjectStoreService.StoreNamespaceSummary::namespacePath)
                .containsExactly("customer", "ticket");
        assertThat(topNamespaces.get(1).itemCount()).isEqualTo(2L);
    }

    @Test
    void rejectsInvalidNamespaceDepthOrCharacters() {
        assertThatThrownBy(() -> storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                1L, "crm-service", List.of("a", "b", "c", "d", "e", "f", "g"),
                "k1", Map.of("ok", true), null, null, null, null), "tester"))
                .isInstanceOf(ResponseStatusException.class);

        assertThatThrownBy(() -> storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                1L, "crm-service", "bad/../segment",
                "k1", Map.of("ok", true), null, null, null, null), "tester"))
                .isInstanceOf(ResponseStatusException.class);
    }
}

package com.enterprise.ai.capability.registry;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.agent.capability.catalog.scan.*;
import com.enterprise.ai.agent.capability.catalog.tool.definition.*;
import com.enterprise.ai.agent.registry.*;
import com.enterprise.ai.agent.registry.RegistryContracts.*;
import com.enterprise.ai.capability.config.CapabilityMybatisPlusConfiguration;
import com.enterprise.ai.capability.semantic.SemanticMethodRemoval;
import com.enterprise.ai.capability.internal.CapabilityHttpToolInvoker;
import com.enterprise.ai.capability.internal.CapabilityInvocationApplicationService;
import com.enterprise.ai.capability.internal.CapabilityInvocationAssetResolver;
import com.enterprise.ai.capability.internal.CapabilityInvocationPolicyChain;
import com.enterprise.ai.capability.internal.CapabilityInvocationPolicyException;
import com.enterprise.ai.capability.internal.CapabilityInvokerRegistry;
import com.enterprise.ai.capability.internal.CapabilitySourceContractGuard;
import com.enterprise.ai.capability.internal.CapabilityToolExecutionService;
import com.enterprise.ai.capability.internal.CatalogHttpCapabilityInvoker;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiAssetMapper;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiAssetService;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiInventoryIntakeService;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiInventoryStateMapper;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiInventoryStateService;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiInventoryMemberMapper;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiAcceptanceMapper;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiContractCanonicalizer;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiSourceBindingMapper;
import com.enterprise.ai.capability.catalog.businessmethod.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Exercises real MyBatis persistence and transactions with MySQL-mode H2, not mock mapper results. */
class CapabilityChangePersistenceTest {
    private static final RegistrySecurityService.RegistrySignatureHeaders SIGNED =
            new RegistrySecurityService.RegistrySignatureHeaders("rak", "1", "n", "sig");
    CapabilityRegistryService registry;
    RegistrySecurityService registrySecurity;
    CapabilityCatalogProjectionStore projections;
    CapabilitySourceIntakeService intake;
    CapabilityReviewEvidenceStore evidence;
    RegistryInstanceLifecycleService instanceLifecycle;
    ProjectInstanceMapper instances;
    AnnotationConfigApplicationContext context;

    @Configuration
    @EnableTransactionManagement
    static class Transactions { }

    @AfterEach void closeContext() { if (context != null) context.close(); }
    CapabilityChangeLifecycle lifecycle;
    CapabilityChangePolicy policy;
    CapabilitySourceContractGuard guard;
    ScanProjectMapper projects;
    ToolDefinitionMapper tools;
    CapabilityDiffItemMapper differences;
    CapabilitySnapshotMapper snapshots;
    CapabilitySourceStateMapper sources;
    BusinessMethodAssetStore methodAssets;
    BusinessMethodAssetMapper methodAssetMapper;
    CapabilitySyncLogMapper syncLogs;
    HttpApiCatalogService httpApiCatalog;
    RegistryCredentialMapper credentials;
    TransactionTemplate tx;
    JdbcTemplate jdbc;
    final SemanticMethodRemoval semantics = mock(SemanticMethodRemoval.class);

    @BeforeEach void database() throws Exception {
        var datasource = new DriverManagerDataSource("jdbc:h2:mem:changes_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(datasource);
        RegistryTestSchema.installH2Functions(jdbc);
        String baseline = RegistryTestSchema.baseline();
        for (String table : List.of("capability_retired_project", "capability_scan_project", "capability_scan_project_tool", "capability_tool_definition",
                "capability_project_instance", "capability_sync_log", "capability_snapshot", "capability_sync_receipt", "capability_diff_item", "capability_apply_record", "capability_source_state",
                "capability_http_api_asset", "capability_http_api_source_binding", "capability_http_api_inventory_state", "capability_http_api_inventory_member", "capability_http_api_acceptance",
                "capability_business_method_asset", "capability_business_method_revision", "capability_registry_project_credential",
                "capability_module_assignment", "capability_module_reference", "capability_input_default_policy")) {
            var match = Pattern.compile("(?is)CREATE TABLE(?: IF NOT EXISTS)? `?" + table + "`?\\s*\\(.*?;", Pattern.DOTALL).matcher(baseline);
            assertTrue(match.find(), "baseline missing " + table);
            String sql = match.group().replaceAll("(?is)\\) ENGINE=.*?;", ");")
                    .replaceAll("(?i)CHARACTER SET \\w+", "").replaceAll("(?i)COLLATE \\w+", "")
                    .replaceAll("(?i)(KEY\\s+)`([^`]+)`", "$1`" + table + "_$2`")
                    .replaceAll("(?i)\\bJSON\\b", "LONGTEXT"); // MySQL JDBC returns raw JSON; H2 JSON otherwise double-encodes setString.
            jdbc.execute(sql);
        }
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        for (Class<?> type : List.of(ScanProjectMapper.class, ScanProjectToolMapper.class, ToolDefinitionMapper.class,
                ProjectInstanceMapper.class, CapabilitySyncLogMapper.class, CapabilitySnapshotMapper.class,
                CapabilityDiffItemMapper.class, CapabilityApplyRecordMapper.class, CapabilitySourceStateMapper.class, CapabilitySyncReceiptMapper.class,
                HttpApiAssetMapper.class, HttpApiSourceBindingMapper.class, HttpApiInventoryStateMapper.class, HttpApiInventoryMemberMapper.class, HttpApiAcceptanceMapper.class,
                BusinessMethodAssetMapper.class, BusinessMethodRevisionMapper.class, RegistryCredentialMapper.class)) configuration.addMapper(type);
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(datasource); factory.setConfiguration(configuration);
        factory.setPlugins(new CapabilityMybatisPlusConfiguration().capabilityMybatisPlusInterceptor());
        var session = new SqlSessionTemplate(factory.getObject());
        instances = session.getMapper(ProjectInstanceMapper.class);
        syncLogs = session.getMapper(CapabilitySyncLogMapper.class);
        methodAssetMapper = session.getMapper(BusinessMethodAssetMapper.class);
        credentials = session.getMapper(RegistryCredentialMapper.class);
        projects = session.getMapper(ScanProjectMapper.class); tools = session.getMapper(ToolDefinitionMapper.class);
        differences = session.getMapper(CapabilityDiffItemMapper.class); snapshots = session.getMapper(CapabilitySnapshotMapper.class);
        sources = session.getMapper(CapabilitySourceStateMapper.class);
        ObjectMapper json = new ObjectMapper().findAndRegisterModules(); policy = new CapabilityChangePolicy(json);
        httpApiCatalog = new HttpApiCatalogService(session.getMapper(HttpApiAssetMapper.class),
                session.getMapper(HttpApiSourceBindingMapper.class), session.getMapper(HttpApiInventoryStateMapper.class),
                session.getMapper(HttpApiInventoryMemberMapper.class), session.getMapper(HttpApiAcceptanceMapper.class), projects, json,
                new com.enterprise.ai.capability.catalog.httpapi.HttpApiContractCanonicalizer(json));
        lifecycle = new CapabilityChangeLifecycle(snapshots, differences, sources, policy, session.getMapper(CapabilitySyncReceiptMapper.class)); guard = new CapabilitySourceContractGuard(lifecycle, policy);
        var transactionManager = new DataSourceTransactionManager(datasource);
        context = new AnnotationConfigApplicationContext();
        context.register(Transactions.class);
        context.registerBean("transactionManager", DataSourceTransactionManager.class, () -> transactionManager);
        context.registerBean(BusinessMethodAssetStore.class, () -> new BusinessMethodAssetStore(
                session.getMapper(BusinessMethodAssetMapper.class), session.getMapper(BusinessMethodRevisionMapper.class),
                snapshots, differences, policy, json));
        context.registerBean(CapabilityCatalogProjectionStore.class, () -> new CapabilityCatalogProjectionStore(
                session.getMapper(ScanProjectToolMapper.class), tools, json, policy,
                context.getBean(BusinessMethodAssetStore.class), new CapabilityMethodRemoval(jdbc, semantics)));
        context.registerBean(RegistryInstanceLifecycleService.class, () -> new RegistryInstanceLifecycleService(
                instances, json));
        context.registerBean(CapabilityReviewEvidenceStore.class, () -> new CapabilityReviewEvidenceStore(
                snapshots, differences, session.getMapper(CapabilityApplyRecordMapper.class)));
        context.registerBean(HttpApiContractCanonicalizer.class, () -> new HttpApiContractCanonicalizer(json));
        context.registerBean(HttpApiAssetService.class, () -> new HttpApiAssetService(
                session.getMapper(HttpApiAssetMapper.class), session.getMapper(HttpApiSourceBindingMapper.class),
                context.getBean(HttpApiContractCanonicalizer.class), projects));
        context.registerBean(HttpApiInventoryStateService.class, () -> new HttpApiInventoryStateService(
                session.getMapper(HttpApiInventoryStateMapper.class), session.getMapper(HttpApiInventoryMemberMapper.class)));
        context.registerBean(HttpApiInventoryIntakeService.class, () -> new HttpApiInventoryIntakeService(
                context.getBean(HttpApiAssetService.class), session.getMapper(HttpApiSourceBindingMapper.class),
                context.getBean(HttpApiInventoryStateService.class)));
        context.registerBean(StarterMvcHttpApiIntakeService.class, () -> new StarterMvcHttpApiIntakeService(
                context.getBean(HttpApiInventoryIntakeService.class), json));
        context.registerBean(CapabilitySourceIntakeService.class, () -> new CapabilitySourceIntakeService(
                session.getMapper(ScanProjectToolMapper.class), tools, session.getMapper(CapabilitySyncLogMapper.class),
                snapshots, differences, json, policy, lifecycle, context.getBean(CapabilityCatalogProjectionStore.class),
                context.getBean(CapabilityReviewEvidenceStore.class), context.getBean(StarterMvcHttpApiIntakeService.class),
                context.getBean(BusinessMethodAssetStore.class)));
        context.refresh();
        projections = context.getBean(CapabilityCatalogProjectionStore.class);
        methodAssets = context.getBean(BusinessMethodAssetStore.class);
        assertTrue(AopUtils.isAopProxy(projections));
        instanceLifecycle = context.getBean(RegistryInstanceLifecycleService.class);
        assertTrue(AopUtils.isAopProxy(instanceLifecycle));
        intake = context.getBean(CapabilitySourceIntakeService.class);
        evidence = context.getBean(CapabilityReviewEvidenceStore.class);
        assertTrue(AopUtils.isAopProxy(intake)); assertTrue(AopUtils.isAopProxy(evidence));
        registrySecurity = mock(RegistrySecurityService.class);
        registry = new CapabilityRegistryService(projects, snapshots, differences, registrySecurity,
                new RegistryProjectRegistrationService(projects, registrySecurity, mock(RegistryEnrollmentService.class)), json, policy, lifecycle, projections, instanceLifecycle, intake, evidence);
        tx = new TransactionTemplate(transactionManager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var project = new ScanProjectEntity(); project.setName("订单系统"); project.setProjectCode("orders");
        project.setBaseUrl("http://orders.local"); projects.insert(project);
    }

    @Test void changeHistoryFiltersOneMethodWhilePendingSummariesCoverOnlyCurrentProjectSourceItems() throws Exception {
        var readMore = sdkMethod("readMore", "/orders/more", "orders", "fixture.Orders");
        var write = new CapabilityRegistration("write", "确认订单", "更新订单", "POST", "http://orders.local",
                null, "/orders/confirm", null, null, "IRREVERSIBLE", true, List.of(), Map.of("assetType", "BUSINESS_METHOD"));
        sync("initial", read("/orders", null), readMore);
        sync("next", read("/orders-v2", null), write);
        tx.execute(status -> registry.diff("orders", request("diagnostic", write)));
        var other = new ScanProjectEntity(); other.setName("其他项目"); other.setProjectCode("other");
        other.setBaseUrl("http://other.local"); projects.insert(other);
        tx.execute(status -> registry.syncFromProject("other", request("foreign", write), null));

        var summary = registry.listChanges("orders", "PENDING", "", 1, 0, null, true);
        assertTrue(summary.records().isEmpty());
        assertEquals(0, summary.size());
        assertEquals(3, summary.pending());
        assertEquals(3, summary.total());
        assertEquals(3, summary.pendingMethods().size());
        var byName = summary.pendingMethods().stream().collect(java.util.stream.Collectors.toMap(
                CapabilityRegistryService.PendingMethod::name, item -> item));
        assertEquals("orders:write", byName.get("write").qualifiedName());
        assertEquals("确认订单", byName.get("write").title());
        assertEquals("IRREVERSIBLE", byName.get("write").riskLevel());
        assertEquals("ADDED", byName.get("write").changeType());
        assertEquals(List.of("endpointPath"), byName.get("read").fields());
        assertEquals("READ", byName.get("read").riskLevel());
        assertEquals("DELETED", byName.get("readMore").changeType());
        assertEquals("UNKNOWN", byName.get("readMore").riskLevel());
        var json = new ObjectMapper();
        String wire = json.writeValueAsString(summary);
        assertFalse(wire.contains("/orders"));
        assertFalse(wire.contains("impactJson"));
        assertFalse(wire.contains("fieldDiffJson"));

        var history = registry.listChanges("orders", "ALL", "", 2, 1, "orders:read", true);
        assertEquals(2, history.total());
        assertEquals(1, history.records().size());
        assertEquals("orders:read", history.records().get(0).qualifiedName());
        assertEquals("AUTO_APPLIED", history.records().get(0).reviewStatus());
        assertEquals(summary.pendingMethods(), history.pendingMethods());
        assertEquals(3, history.pending());
        assertEquals(0, registry.listChanges("orders", "ALL", "", 1, 10, "other:write", false).total());
        assertEquals(0, registry.listChanges("orders", "ALL", "", 1, 10, "orders:read%", false).total());
        assertEquals(1, registry.listChanges("orders", "PENDING", "", 1, 0, "orders:read", true).total());

        review(byName.get("write").id(), "IGNORE");
        var countOnly = registry.listChanges("orders", "PENDING", "", 1, 0, null, false);
        assertFalse(json.valueToTree(countOnly).has("pendingMethods"));
        assertTrue(countOnly.records().isEmpty());
        assertEquals(0, countOnly.size());
        assertEquals(2, countOnly.pending());
        var pageWithoutSummary = registry.listChanges("orders", "PENDING", "", 1, 1, null, false);
        assertFalse(json.valueToTree(pageWithoutSummary).has("pendingMethods"));
        assertEquals(1, pageWithoutSummary.records().size());
        assertEquals(2, pageWithoutSummary.total());
        assertEquals(2, registry.listChanges("orders", "PENDING", "", 1, 0, null, true).pendingMethods().size());

        review(byName.get("read").id(), "APPLY");
        var latest = registry.listChanges("orders", "PROCESSED", "", 1, 1, "orders:read", false).records().get(0);
        var previous = registry.listChanges("orders", "PROCESSED", "", 2, 1, "orders:read", false).records().get(0);
        assertTrue(latest.rollbackAvailable());
        assertFalse(previous.rollbackAvailable());
        assertTrue(json.readTree(latest.impactJson()).path("currentCandidate").asBoolean());
        assertFalse(json.readTree(previous.impactJson()).path("currentCandidate").asBoolean());

        review(byName.get("readMore").id(), "IGNORE");
        var snapshot = snapshots.selectById(differences.selectById(byName.get("read").id()).getSnapshotId());
        assertEquals("RESOLVED", snapshot.getStatus());
        var started = snapshot.getLastSeenAt().minusSeconds(1);
        assertEquals(snapshot.getSyncId(), syncLogs.observedSnapshot(snapshot.getProjectId(), "orders",
                snapshot.getSyncId(), snapshot.getReceived(), started));
        assertNull(syncLogs.observedSnapshot(snapshot.getProjectId(), "orders", snapshot.getSyncId(),
                snapshot.getReceived(), snapshot.getLastSeenAt().plusSeconds(1)));
        assertNull(syncLogs.observedSnapshot(snapshot.getProjectId(), "orders", "diagnostic", 1, started));
    }

    @Test void processedHistoryOmitsUnchangedMethodsBeforePaginationButKeepsSnapshotEvidence() {
        var original = read("/orders", null);
        var count = sdkMethod("count", "/orders/count", "orders", "fixture.Orders");
        sync("first", original);
        sync("second", original, count);

        var history = registry.listChanges("orders", "PROCESSED", "", 1, 1, null, false);
        assertEquals(2, history.total());
        assertEquals("orders:count", history.records().get(0).qualifiedName());
        var previous = registry.listChanges("orders", "PROCESSED", "", 2, 1, null, false);
        assertEquals("AUTO_APPLIED", previous.records().get(0).reviewStatus());
        assertEquals("orders:read", previous.records().get(0).qualifiedName());
        assertEquals(1, registry.listChanges("orders", "PROCESSED", "", 1, 0, "orders:read", false).total());
        var all = registry.listChanges("orders", "ALL", "", 1, 10, "orders:read", false);
        assertEquals(2, all.total());
        assertEquals("UNCHANGED", all.records().get(0).reviewStatus());
    }

    @Test void sdkAdmissionAndResyncKeepSourceEvidenceWithoutAssigningModulesOrChangingHistory() {
        var first = sdkMethod("read", "/orders", "common", "fixture.OrdersService");
        var second = sdkMethod("count", "/orders/count", "common", "fixture.StatisticsService");
        sync("sdk-group-first", first, second);
        Long projectId = projects.selectOne(null).getId();
        assertEquals(List.of("orders:count", "orders:read"), jdbc.queryForList(
                "SELECT source_qualified_name FROM capability_scan_project_tool WHERE project_id=? ORDER BY source_qualified_name",
                String.class, projectId));
        Long revisionCount = jdbc.queryForObject("SELECT count(*) FROM capability_business_method_revision", Long.class);
        sync("sdk-group-repeat", first, second);
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM capability_tool_definition WHERE project_id=?", Integer.class, projectId));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM capability_module_assignment WHERE project_id=?", Integer.class, projectId));
        assertEquals(revisionCount, jdbc.queryForObject("SELECT count(*) FROM capability_business_method_revision", Long.class));
    }

    @Test void bulkIntakeBoundsReadsAndKeepsReviewHistory() {
        int count = Integer.getInteger("reachai.sync.fixtureSize", 32);
        var methods = java.util.stream.IntStream.range(0, count)
                .mapToObj(i -> sdkMethod("read" + i, "/orders/" + i, "common", "fixture.OrdersService"))
                .toArray(CapabilityRegistration[]::new);
        jdbc.execute("SET QUERY_STATISTICS TRUE");
        jdbc.execute("SET QUERY_STATISTICS_MAX_ENTRIES 500");
        assertEquals(count, sync("bulk-first", methods).applied());
        long initial = selectCount();
        assertEquals(0, sync("bulk-repeat", methods).applied());
        long repeated = selectCount();
        methods[0] = sdkMethod("read0", "/orders/modified", "common", "fixture.OrdersService");
        var change = sync("bulk-changed", methods);
        long changed = selectCount();
        assertEquals(1, change.changed());
        assertEquals(count - 1, change.unchanged());
        assertEquals(0, change.applied());
        assertEquals(2, snapshots.selectCount(null));
        assertEquals(count, tools.selectCount(null));
        assertEquals("/orders/0", methodAssets.acceptedDeclaration(methodAssets.find("orders:read0").orElseThrow()).endpointPath());
        System.out.printf("Intake of %d methods, SELECT counts for admission, replay, change: %d, %d, %d%n",
                count, initial, repeated - initial, changed - repeated);
        long budget = 45 + 6L * ((count + 399) / 400);
        assertTrue(initial > 0 && initial <= budget && repeated - initial <= budget && changed - repeated <= budget,
                "SELECT counts for admission, replay, change: " + initial + ", " + (repeated - initial) + ", " + (changed - repeated));
    }

    @Test void competingGlobalInvocationNameRollsBackTheEntireBatch() {
        var other = new ScanProjectEntity();
        other.setName("另一个项目");
        other.setProjectCode("orders_east");
        other.setBaseUrl("http://other.local");
        projects.insert(other);
        tx.execute(status -> registry.syncFromProject("orders_east", request("foreign", read("/other", null)), null));
        var conflicting = sdkMethod("east.read", "/orders/east", "common", "fixture.OrdersService");
        var failure = assertThrows(IllegalArgumentException.class,
                () -> sync("conflicting", read("/orders", null), conflicting));
        assertTrue(failure.getMessage().contains("orders_east_read"));
        assertEquals(1L, snapshots.selectCount(null));
        assertEquals(1L, differences.selectCount(null));
        assertEquals(1L, tools.selectCount(null));
        assertEquals("orders_east:read", tools.selectOne(null).getQualifiedName());
        assertTrue(methodAssets.find("orders:read").isEmpty());
    }

    private long selectCount() {
        return jdbc.queryForObject("SELECT SUM(execution_count) FROM information_schema.query_statistics "
                + "WHERE upper(sql_statement) LIKE 'SELECT%'", Long.class);
    }

    private CapabilityRegistration sdkMethod(String name, String path, String module, String className) {
        return new CapabilityRegistration(name, "公开实验方法", "分组接入回归", "GET", "http://orders.local", null,
                path, null, null, "READ_ONLY", true, List.of(),
                Map.of("assetType", "BUSINESS_METHOD", "module", module, "className", className));
    }

    @Test void credentialRotationChangesExecutionBindingWithoutChangingTheMethodAndRejectsOldPins() {
        sync("binding-owner", typedRead("/orders", "BUSINESS_METHOD"));
        var asset = methodAssets.find("orders:read").orElseThrow();
        var catalog = new BusinessMethodCatalogService(methodAssetMapper, methodAssets, projects, lifecycle);
        var method = catalog.find("orders:read").orElseThrow();
        var security = new RegistrySecurityService(credentials, new ObjectMapper());
        var first = tx.execute(status -> security.savePrimaryCredential(asset.getProjectId(), "orders", "binding-app", "first-secret"));
        String before = BusinessMethodExecutionRevision.of(method, first);
        var same = tx.execute(status -> security.savePrimaryCredential(asset.getProjectId(), "orders", "binding-app", "first-secret"));
        assertEquals(first.getRevision(), same.getRevision(), "identical SDK registration must retain the binding");
        var changed = tx.execute(status -> security.savePrimaryCredential(asset.getProjectId(), "orders", "binding-app", "second-secret"));
        assertEquals(first.getId(), changed.getId());
        assertEquals(first.getRevision() + 1, changed.getRevision());
        assertNotEquals(before, BusinessMethodExecutionRevision.of(method, changed));
        assertEquals(method.revision().getContractHash(), catalog.find("orders:read").orElseThrow().revision().getContractHash());
        AtomicInteger sent = new AtomicInteger();
        var execution = new CapabilityToolExecutionService(catalog, invocation -> {
            sent.incrementAndGet(); return Map.of("statusCode", 200, "body", Map.of("success", true));
        }, security, guard);
        var constraints = new java.util.LinkedHashMap<String, Object>(Map.of("expectedAssetId", asset.getId().intValue(),
                "expectedAcceptedRevisionId", method.revision().getId().intValue(), "expectedContractHash", method.revision().getInvocationHash(),
                "expectedExecutionRevision", before, "requireSignedInvocation", true));
        assertEquals("BUSINESS_METHOD_EXECUTION_BINDING_CHANGED", assertThrows(CapabilityInvocationPolicyException.class,
                () -> execution.execute(CapabilityInvocationRequest.fromRuntime("orders:read", Map.of("constraints", constraints)))).code());
        assertEquals(0, sent.get());
        constraints.put("expectedExecutionRevision", BusinessMethodExecutionRevision.of(method, changed));
        execution.execute(CapabilityInvocationRequest.fromRuntime("orders:read", Map.of("constraints", constraints)));
        assertEquals(1, sent.get());
        tx.executeWithoutResult(status -> security.updateEmbedPolicy("orders", "binding-app", List.of("https://orders.test"), List.of(), 600));
        long policyRevision = security.findPrimaryActiveCredential("orders").orElseThrow().getRevision();
        assertEquals(changed.getRevision(), policyRevision, "embed policy edits must not invalidate published bindings");
        execution.execute(CapabilityInvocationRequest.fromRuntime("orders:read", Map.of("constraints", constraints)));
        assertEquals(2, sent.get());
        tx.executeWithoutResult(status -> security.updateEmbedPolicy("orders", "binding-app", List.of("https://orders.test"), List.of(), 600));
        assertEquals(policyRevision, security.findPrimaryActiveCredential("orders").orElseThrow().getRevision());
        assertEquals(1L, methodAssetMapper.selectCount(null));
        assertEquals(asset.getAcceptedRevisionId(), methodAssets.find("orders:read").orElseThrow().getAcceptedRevisionId());
    }

    @Test void disablingCredentialBlocksPinnedWorkflowEvenWithoutAnImplementationRevisionOrSigningFlag() {
        sync("read-binding", read("/orders", null));
        var catalog = new BusinessMethodCatalogService(methodAssetMapper, methodAssets, projects, lifecycle);
        var method = catalog.find("orders:read").orElseThrow();
        assertFalse(method.declaration().metadata().containsKey("implementationRevision"));
        var security = new RegistrySecurityService(credentials, new ObjectMapper());
        var credential = tx.execute(status -> security.savePrimaryCredential(
                method.asset().getProjectId(), "orders", "read-app", UUID.randomUUID().toString()));
        var constraints = Map.of("expectedAssetId", method.asset().getId(),
                "expectedProjectCode", "orders", "expectedAcceptedRevisionId", method.revision().getId(),
                "expectedContractHash", method.revision().getInvocationHash(),
                "expectedExecutionRevision", BusinessMethodExecutionRevision.of(method, credential));
        var sent = new AtomicInteger();
        var execution = new CapabilityToolExecutionService(catalog, invocation -> {
            sent.incrementAndGet();
            assertTrue(invocation.metadata().get("headers") instanceof Map<?, ?> headers
                    && headers.containsKey(ReachAiInvocationToken.HEADER_NAME));
            return Map.of("statusCode", 200, "body", Map.of("success", true));
        }, security, guard);
        var service = new CapabilityInvocationApplicationService(new CapabilityInvocationAssetResolver(catalog, httpApiCatalog),
                new CapabilityInvocationPolicyChain(), new CapabilityInvokerRegistry(List.of(new CatalogHttpCapabilityInvoker(execution))));
        var request = CapabilityInvocationRequest.fromWire(Map.of("contractVersion", CapabilityInvocationRequest.CONTRACT_VERSION,
                "invocationId", "read-before", "qualifiedName", "orders:read", "constraints", constraints));
        assertEquals(CapabilityInvocationStatus.SUCCEEDED, service.invoke(request).status());
        assertEquals(1, sent.getAndSet(0));
        tx.executeWithoutResult(status -> security.updateAdministrativePolicy(
                credential.getId(), List.of(), List.of(), 600, "DISABLED"));
        assertTrue(security.findPrimaryActiveCredential("orders").isEmpty());
        var rejected = service.invoke(CapabilityInvocationRequest.fromWire(Map.of(
                "contractVersion", CapabilityInvocationRequest.CONTRACT_VERSION, "invocationId", "read-after",
                "qualifiedName", "orders:read", "constraints", constraints)));
        assertEquals(0, sent.get());
        assertEquals(CapabilityInvocationStatus.REJECTED, rejected.status());
        assertEquals("BUSINESS_METHOD_EXECUTION_BINDING_CHANGED", rejected.code());
        assertFalse(rejected.retryable());
    }

    @Test void methodFactsRemainIndependentFromDeletedOrChangedInvocationProjection() {
        sync("method-owner", typedRead("/orders", "BUSINESS_METHOD"));
        BusinessMethodAssetEntity asset = methodAssets.find("orders:read").orElseThrow();
        assertNotNull(asset.getAcceptedRevisionId());
        assertEquals("/orders", methodAssets.acceptedDeclaration(asset).endpointPath());
        jdbc.update("UPDATE capability_tool_definition SET endpoint_path='/tampered', title='projection-only'");
        assertEquals("/orders", methodAssets.acceptedDeclaration(asset).endpointPath());
        assertEquals("自动订单查询", asset.getTitle());
        jdbc.update("DELETE FROM capability_tool_definition");
        assertEquals("/orders", methodAssets.acceptedDeclaration(methodAssets.find("orders:read").orElseThrow()).endpointPath());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_business_method_asset", Long.class));
    }

    @Test void identicalReportsKeepOneMethodAssetAndOneAcceptanceRevision() {
        sync("method-first", typedRead("/orders", "BUSINESS_METHOD"));
        BusinessMethodAssetEntity first = methodAssets.find("orders:read").orElseThrow();
        sync("method-repeat", typedRead("/orders", "BUSINESS_METHOD"));
        BusinessMethodAssetEntity repeated = methodAssets.find("orders:read").orElseThrow();
        assertEquals(first.getId(), repeated.getId());
        assertEquals(first.getAcceptedRevisionId(), repeated.getAcceptedRevisionId());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_business_method_revision", Long.class));
        assertEquals(1L, snapshots.selectCount(null));
    }

    @Test void sourceDiffUsesAcceptedMethodEvenWhenTheProjectionAlreadyMatchesTheCandidate() {
        sync("owner-before-projection-tamper", typedRead("/orders", "BUSINESS_METHOD"));
        String acceptedHash = methodAssets.acceptedRevision(methodAssets.find("orders:read").orElseThrow()).getInvocationHash();
        jdbc.update("UPDATE capability_tool_definition SET endpoint_path='/orders-v2'");
        jdbc.update("UPDATE capability_scan_project_tool SET endpoint_path='/orders-v2'");
        sync("owner-after-projection-tamper", typedRead("/orders-v2", "BUSINESS_METHOD"));
        assertEquals("CHANGED", latest().getChangeType());
        assertEquals("PENDING", latest().getReviewStatus());
        assertEquals(acceptedHash, sources.selectOne(null).getAcceptedContractHash());
        assertEquals("/orders", methodAssets.acceptedDeclaration(methodAssets.find("orders:read").orElseThrow()).endpointPath());
    }

    @Test void executionDerivesTheAcceptedAddressAndRiskEvenWhenBothProjectionRowsAreMissing() {
        sync("owner-execution-first", typedRead("/orders", "BUSINESS_METHOD"));
        BusinessMethodAssetEntity asset = methodAssets.find("orders:read").orElseThrow();
        String hash = methodAssets.acceptedRevision(asset).getInvocationHash();
        jdbc.update("DELETE FROM capability_tool_definition");
        jdbc.update("DELETE FROM capability_scan_project_tool");
        var credential = new com.enterprise.ai.agent.registry.RegistryCredentialEntity();
        credential.setAppKey("owner-fixture"); credential.setAppSecret("owner-fixture-secret");
        credential.setId(1L); credential.setRevision(1L); credential.setStatus("ACTIVE");
        credential.setProjectId(asset.getProjectId()); credential.setProjectCode(asset.getProjectCode());
        org.mockito.Mockito.when(registrySecurity.findPrimaryActiveCredential("orders")).thenReturn(java.util.Optional.of(credential));
        var catalog = new BusinessMethodCatalogService(methodAssetMapper, methodAssets, projects, lifecycle);
        var captured = new java.util.concurrent.atomic.AtomicReference<
                com.enterprise.ai.capability.internal.CapabilityHttpToolInvocation>();
        CapabilityHttpToolInvoker invoker = invocation -> {
            captured.set(invocation); return Map.of("statusCode", 200, "body", Map.of("success", true));
        };
        var execution = new CapabilityToolExecutionService(catalog, invoker, registrySecurity, guard);
        execution.execute(CapabilityInvocationRequest.fromRuntime("orders:read", Map.of("input", Map.of(), "context", Map.of(), "constraints", Map.of(
                "consoleCapabilityInvocation", true, "expectedQualifiedName", "orders:read", "expectedProjectCode", "orders",
                "expectedProjectId", asset.getProjectId(), "expectedContractHash", hash, "requireSignedInvocation", true,
                "expectedExecutionRevision", com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodExecutionRevision.of(
                        catalog.find("orders:read").orElseThrow(), credential)))));
        assertEquals("http://orders.local/orders", captured.get().url());
        assertEquals("GET", captured.get().method());
        var descriptor = new com.enterprise.ai.capability.internal.CapabilityToolLookupService(catalog, registrySecurity).getToolDefinition("orders:read");
        assertEquals(asset.getId(), descriptor.get("assetId"));
        assertEquals(asset.getAcceptedRevisionId(), descriptor.get("acceptedRevisionId"));
        assertEquals(hash, descriptor.get("contractHash"));
    }

    @Test void repeatedAcceptedMethodRebuildsItsProjectionFromTheImmutableOwnerWithoutANewRevision() {
        sync("owner-repair-first", typedRead("/orders", "BUSINESS_METHOD"));
        var first = methodAssets.find("orders:read").orElseThrow();
        jdbc.update("DELETE FROM capability_tool_definition");
        jdbc.update("DELETE FROM capability_scan_project_tool");
        sync("owner-repair-repeat", typedRead("/orders", "BUSINESS_METHOD"));
        assertEquals("/orders", tool().getEndpointPath());
        assertEquals(first.getId(), methodAssets.find("orders:read").orElseThrow().getId());
        assertEquals(first.getAcceptedRevisionId(), methodAssets.find("orders:read").orElseThrow().getAcceptedRevisionId());
        assertEquals(1L, snapshots.selectCount(null));
        assertEquals(1L, differences.selectCount(null));
    }

    @Test void missingMethodIsObservedAndRemovedEvenIfBothDerivedRowsWereDeleted() {
        sync("owner-missing-first", typedRead("/orders", "BUSINESS_METHOD"));
        var first = methodAssets.find("orders:read").orElseThrow();
        jdbc.update("DELETE FROM capability_tool_definition");
        jdbc.update("DELETE FROM capability_scan_project_tool");
        sync("owner-missing-next");
        assertEquals("DELETED", latest().getChangeType());
        assertEquals("SOURCE_MISSING", sources.selectOne(null).getAvailability());
        review(latest().getId(), "APPLY");
        assertTrue(methodAssets.find("orders:read").isEmpty());
        assertNull(methodAssetMapper.selectById(first.getId()));
    }

    @Test void methodDisplayChangeKeepsStableIdentityAndBusinessContract() {
        sync("method-display-first", typedRead("/orders", "BUSINESS_METHOD"));
        BusinessMethodAssetEntity first = methodAssets.find("orders:read").orElseThrow();
        BusinessMethodRevisionEntity firstRevision = methodAssets.acceptedRevision(first);
        CapabilityRegistration renamed = new CapabilityRegistration("read", "新的订单查询名称", "查询订单", "GET",
                "http://orders.local", null, "/orders", null, null, "READ_ONLY", true, List.of(),
                Map.of("assetType", "BUSINESS_METHOD"));
        sync("method-display-next", renamed);
        BusinessMethodAssetEntity next = methodAssets.find("orders:read").orElseThrow();
        BusinessMethodRevisionEntity nextRevision = methodAssets.acceptedRevision(next);
        assertEquals(first.getId(), next.getId());
        assertEquals("新的订单查询名称", next.getTitle());
        assertNotEquals(firstRevision.getId(), nextRevision.getId());
        assertEquals(firstRevision.getContractHash(), nextRevision.getContractHash());
        assertEquals(firstRevision.getBindingHash(), nextRevision.getBindingHash());
    }

    @Test void methodTransportChangeWaitsForAcceptanceAndRollbackRestoresTheOriginalRevision() {
        sync("method-binding-first", typedRead("/orders", "BUSINESS_METHOD"));
        BusinessMethodAssetEntity first = methodAssets.find("orders:read").orElseThrow();
        BusinessMethodRevisionEntity original = methodAssets.acceptedRevision(first);
        sync("method-binding-next", typedRead("/orders-v2", "BUSINESS_METHOD"));
        Long changeId = latest().getId();
        assertEquals("PENDING", latest().getReviewStatus());
        assertEquals(original.getId(), methodAssets.find("orders:read").orElseThrow().getAcceptedRevisionId());
        review(changeId, "APPLY");
        BusinessMethodAssetEntity accepted = methodAssets.find("orders:read").orElseThrow();
        BusinessMethodRevisionEntity changed = methodAssets.acceptedRevision(accepted);
        assertEquals(first.getId(), accepted.getId());
        assertEquals(original.getContractHash(), changed.getContractHash());
        assertNotEquals(original.getBindingHash(), changed.getBindingHash());
        assertNotEquals(original.getInvocationHash(), changed.getInvocationHash());
        tx.execute(status -> registry.rollbackDiffItem("orders", changeId,
                new CapabilityReviewRequest("ROLLBACK", "tester", "restore owner revision")));
        BusinessMethodAssetEntity restored = methodAssets.find("orders:read").orElseThrow();
        assertEquals(original.getId(), restored.getAcceptedRevisionId());
        assertEquals("/orders", methodAssets.acceptedDeclaration(restored).endpointPath());
        assertEquals("CONTRACT_DRIFT", sources.selectOne(null).getAvailability());
    }

    @Test void confirmedRemovalErasesOwnerAndHistoryWhileAReintroducedMethodGetsANewBinding() {
        var read = typedRead("/orders", "BUSINESS_METHOD");
        sync("method-remove-first", read);
        var first = methodAssets.find("orders:read").orElseThrow();
        var credential = new RegistryCredentialEntity();
        credential.setAppKey("fixture"); credential.setAppSecret("fixture-secret");
        credential.setId(1L); credential.setRevision(1L); credential.setStatus("ACTIVE");
        credential.setProjectId(first.getProjectId()); credential.setProjectCode(first.getProjectCode());
        var catalog = new BusinessMethodCatalogService(methodAssetMapper, methodAssets, projects, lifecycle);
        var oldBinding = BusinessMethodExecutionRevision.of(catalog.find("orders:read").orElseThrow(), credential);
        assertNotNull(oldBinding);
        sync("method-remove-next");
        Long deletedId = latest().getId();
        assertEquals("SOURCE_MISSING", sources.selectOne(null).getAvailability());
        assertTrue(catalog.find("orders:read").isPresent());
        assertTrue(catalog.readyForProject(projects.selectOne(null)).isEmpty());
        var ack = (CapabilityDiffItemDTO) review(deletedId, "APPLY");
        assertEquals("APPLIED", ack.reviewStatus());
        assertFalse(ack.rollbackAvailable());
        assertTrue(catalog.find("orders:read").isEmpty());
        for (String table : List.of("business_method_asset", "business_method_revision", "source_state",
                "diff_item", "apply_record", "tool_definition", "scan_project_tool")) {
            assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_" + table, Long.class), table);
        }
        assertTrue(registry.listSnapshots("orders").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> tx.execute(status -> registry.rollbackDiffItem(
                "orders", deletedId, new CapabilityReviewRequest("ROLLBACK", "tester", "restore removed owner"))));
        assertTrue(sync("method-remove-next").items().isEmpty());
        assertTrue(sync("method-remove-again").items().isEmpty());
        var original = sync("method-remove-first", read);
        assertEquals(1, original.received());
        assertTrue(original.items().isEmpty());
        assertTrue(catalog.find("orders:read").isEmpty());
        assertEquals("ADDED", sync("method-reenter", read).items().get(0).changeType());
        var fresh = catalog.find("orders:read").orElseThrow();
        assertNotEquals(first.getId(), fresh.asset().getId());
        assertNotEquals(first.getAcceptedRevisionId(), fresh.revision().getId());
        assertNotEquals(oldBinding, BusinessMethodExecutionRevision.of(fresh, credential));
        org.mockito.Mockito.verify(semantics).remove(first.getProjectId(), "orders:read");
    }

    @Test void confirmedRemovalKeepsMixedSnapshotAndOtherModuleReferencesIntact() {
        var other = sdkMethod("readMore", "/orders/more", "orders", "fixture.Orders");
        sync("mixed", read("/orders", null), other);
        var owner = methodAssets.find("orders:read").orElseThrow();
        Long project = owner.getProjectId();
        Long asset = owner.getId();
        jdbc.update("""
                INSERT INTO capability_module_assignment(project_id,subject_type,subject_id,primary_module_key,manual,revision,updated_at_ms)
            VALUES (?,'BUSINESS_METHOD',?,'ops',1,1,0), (?,'HTTP_API',?,'ops',1,1,0)
            """, project, asset, project, asset);
        jdbc.update("""
                INSERT INTO capability_module_reference(project_id,subject_type,subject_id,module_key)
            VALUES (?,'BUSINESS_METHOD',?,'ops'), (?,'HTTP_API',?,'ops')
            """, project, asset, project, asset);
        jdbc.update("""
                INSERT INTO capability_input_default_policy
                  (project_code,source_kind,source_ref,source_key,contract_hash,environment,revision,fields_json,updated_at)
                VALUES ('orders','CAPABILITY','orders:read','a','hash','dev',1,'{}',CURRENT_TIMESTAMP),
                       ('orders','CAPABILITY','orders:readMore','b','hash','dev',1,'{}',CURRENT_TIMESTAMP)
                """);
        sync("remove-one", other);
        review(latest().getId(), "APPLY");
        assertEquals("HTTP_API", jdbc.queryForObject("SELECT subject_type FROM capability_module_reference", String.class));
        assertEquals("HTTP_API", jdbc.queryForObject("SELECT subject_type FROM capability_module_assignment", String.class));
        assertEquals("orders:readMore", jdbc.queryForObject("SELECT source_ref FROM capability_input_default_policy", String.class));
        var history = registry.listSnapshots("orders");
        assertEquals(2, history.size());
        for (var snapshot : history) {
            assertEquals(1, snapshot.received());
            assertEquals(0, snapshot.deleted());
            assertEquals(List.of("orders:readMore"), registry.listDiffItems("orders", snapshot.id())
                    .stream().map(CapabilityDiffItemDTO::qualifiedName).toList());
        }
        assertEquals(0, registry.listChanges("orders", "ALL", "", 1, 10, "orders:read", true).total());
        assertEquals("/orders/more", methodAssets.acceptedDeclaration(methodAssets.find("orders:readMore")
                .orElseThrow()).endpointPath());
        assertEquals(1, sync("repeat", other).items().size());
        assertEquals(1, sync("mixed", read("/orders", null), other).items().size());
    }

    @Test void failedRemovalRollsBackAllCatalogChangesAndRetainsThePendingDecision() {
        sync("first", read("/orders", null));
        var owner = methodAssets.find("orders:read").orElseThrow();
        sync("second");
        Long id = latest().getId();
        org.mockito.Mockito.doThrow(new IllegalStateException("semantic cleanup failed"))
                .when(semantics).remove(owner.getProjectId(), "orders:read");
        assertThrows(IllegalStateException.class, () -> review(id, "APPLY"));
        assertEquals("PENDING", differences.selectById(id).getReviewStatus());
        assertEquals("SOURCE_MISSING", sources.selectOne(null).getAvailability());
        assertEquals(owner.getId(), methodAssets.find("orders:read").orElseThrow().getId());
        assertNotNull(tool());
        assertEquals(2L, differences.selectCount(null));
    }

    @Test void projectionFailureRollsBackMethodAcceptanceAndSourceSnapshotTogether() {
        jdbc.execute("ALTER TABLE capability_tool_definition ADD CONSTRAINT reject_method_projection CHECK (endpoint_path <> '/orders')");
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> sync("method-atomic-failure", typedRead("/orders", "BUSINESS_METHOD")));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_business_method_asset", Long.class));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_business_method_revision", Long.class));
        assertEquals(0L, snapshots.selectCount(null));
        assertEquals(0L, differences.selectCount(null));
    }

    @Test void methodAcceptanceRejectsUnrelatedDiffAndCorruptedImmutableSource() {
        sync("method-proof-first", typedRead("/orders", "BUSINESS_METHOD"));
        BusinessMethodAssetEntity asset = methodAssets.find("orders:read").orElseThrow();
        BusinessMethodRevisionEntity revision = methodAssets.acceptedRevision(asset);
        CapabilityRegistration declaration = methodAssets.acceptedDeclaration(asset);
        ScanProjectEntity project = projects.selectById(asset.getProjectId());
        assertThrows(IllegalArgumentException.class, () -> tx.execute(status -> methodAssets.accept(
                project, declaration, revision.getSnapshotId(), revision.getDiffItemId() + 1000L)));
        jdbc.update("UPDATE capability_snapshot SET payload_json='{}' WHERE id=?", revision.getSnapshotId());
        assertThrows(IllegalStateException.class, () -> methodAssets.acceptedDeclaration(asset));
    }

    @Test void sourceInventoryFixtureUsesTheProductionReadCommittedBoundary() {
        assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED, tx.getIsolationLevel());
        Integer actualIsolation = tx.execute(status -> jdbc.execute(
                (ConnectionCallback<Integer>) Connection::getTransactionIsolation));
        assertEquals(Connection.TRANSACTION_READ_COMMITTED, actualIsolation);
    }

    @Test void registrationCannotOverwriteConcurrentlyCommittedPlatformConfiguration() throws Exception {
        jdbc.update("UPDATE capability_scan_project SET ai_coding_access_key='old-key', ai_coding_access_enabled=TRUE");
        var headers = new RegistrySecurityService.RegistrySignatureHeaders("test-key", "1", "n", "sig");
        var writer = Executors.newSingleThreadExecutor();
        try {
            org.mockito.Mockito.when(registrySecurity.verifyRequired("orders", headers)).thenAnswer(call -> {
                writer.submit(() -> jdbc.update("UPDATE capability_scan_project SET ai_coding_access_key='new-key', ai_coding_access_enabled=FALSE")).get(5, TimeUnit.SECONDS);
                return null;
            });
            tx.execute(status -> registry.registerProject(registrationRequest(null), null, headers));
        } finally { writer.shutdownNow(); assertTrue(writer.awaitTermination(5, TimeUnit.SECONDS)); }
        var saved = projects.selectOne(null);
        assertEquals("new-key", saved.getAiCodingAccessKey());
        assertFalse(saved.getAiCodingAccessEnabled());
        assertEquals("重新注册订单", saved.getName());
    }

    @Test void registrationCanClearItsNullableOwner() {
        jdbc.update("UPDATE capability_scan_project SET owner='previous-owner'");
        var headers = new RegistrySecurityService.RegistrySignatureHeaders("test-key", "1", "n", "sig");
        tx.execute(status -> registry.registerProject(registrationRequest(null), null, headers));
        assertNull(projects.selectOne(null).getOwner());
    }

    private ProjectRegisterRequest registrationRequest(String owner) {
        return new ProjectRegisterRequest("orders", "重新注册订单", "dev", owner, "PRIVATE", "http://orders.local",
                "", List.of(), List.of(), 300, Map.of());
    }

    @Test void sourceIntakeAndReviewEvidenceRequireTheRegistryTransaction() {
        assertThrows(IllegalTransactionStateException.class, () -> intake.receiveSource(null, null));
        assertThrows(IllegalTransactionStateException.class, () -> intake.diagnose(null, null));
        assertThrows(IllegalTransactionStateException.class, () -> evidence.refreshSnapshotReviewStatus(null));
        assertThrows(IllegalTransactionStateException.class,
                () -> evidence.recordReviewDecision(null, null, null, null, null, null, null, null, null));
        assertEquals(0, snapshots.selectCount(null));
    }

    @Test void failedAutomaticReviewAuditRollsBackSourceReplacementAndCatalogWrites() {
        sync("initial", read("/orders", null));
        sync("pending", read("/orders-v2", null));
        var pending = latest();
        var priorSource = sources.selectOne(null);
        long snapshotCount = snapshots.selectCount(null);
        long differenceCount = differences.selectCount(null);
        Long auditCount = jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Long.class);
        Long syncLogCount = jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_log", Long.class);
        Long receiptCount = jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Long.class);
        jdbc.execute("ALTER TABLE capability_apply_record ADD CONSTRAINT reject_new_auto_apply CHECK (snapshot_id <= "
                + pending.getSnapshotId() + " OR action <> 'AUTO_APPLY')");
        var candidate = new CapabilityRegistration("read", "更新订单查询", "查询订单", "GET", "http://orders.local",
                null, "/orders", null, null, "READ_ONLY", true, List.of(), Map.of("assetType", "BUSINESS_METHOD"));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> sync("rejected", candidate));
        assertEquals(snapshotCount, snapshots.selectCount(null));
        assertEquals(differenceCount, differences.selectCount(null));
        assertEquals("PENDING", differences.selectById(pending.getId()).getReviewStatus());
        assertEquals("自动订单查询", tool().getTitle());
        assertEquals(priorSource.getSnapshotId(), sources.selectOne(null).getSnapshotId());
        assertEquals(priorSource.getSourceContractHash(), sources.selectOne(null).getSourceContractHash());
        assertEquals(priorSource.getAcceptedContractHash(), sources.selectOne(null).getAcceptedContractHash());
        assertEquals("CONTRACT_DRIFT", guard.availability(tool()));
        assertEquals(auditCount, jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Long.class));
        assertEquals(syncLogCount, jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_log", Long.class));
        assertEquals(receiptCount, jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Long.class));
        jdbc.execute("ALTER TABLE capability_apply_record DROP CONSTRAINT reject_new_auto_apply");
        assertEquals(1, sync("rejected", candidate).applied());
        assertEquals("更新订单查询", tool().getTitle());
        assertEquals("READY", guard.availability(tool()));
        assertEquals(auditCount + 1, jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Long.class));
        assertEquals(receiptCount + 1, jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Long.class));
    }

    @Test void instanceMutationsRequireTheRegistryTransaction() {
        assertThrows(IllegalTransactionStateException.class,
                () -> instanceLifecycle.heartbeat(null, null));
        assertThrows(IllegalTransactionStateException.class,
                () -> instanceLifecycle.offline(null, null));
        assertThrows(IllegalTransactionStateException.class,
                () -> instanceLifecycle.updateInstanceStatus(null, null, null));
        assertThrows(IllegalTransactionStateException.class,
                () -> instanceLifecycle.purgeOfflineInstances(null, 0));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM capability_project_instance", Integer.class));
    }

    @Test void instanceCleanupRespectsProjectStatusAndLastObservation() {
        var project = projects.selectOne(null);
        var other = new ScanProjectEntity(); other.setName("其他系统"); other.setProjectCode("other");
        other.setBaseUrl("http://other.local");
        projects.insert(other);
        var old = java.time.LocalDateTime.now().minusHours(2);
        for (String status : List.of("OFFLINE", "STALE", "DISABLED", "ONLINE")) {
            jdbc.update("INSERT INTO capability_project_instance (project_id, project_code, instance_id, status, last_heartbeat_at) VALUES (?, ?, ?, ?, ?)",
                    project.getId(), "orders", status, status, old);
        }
        jdbc.update("INSERT INTO capability_project_instance (project_id, project_code, instance_id, status, last_heartbeat_at) VALUES (?, ?, ?, ?, ?)",
                project.getId(), "orders", "recent", "OFFLINE", java.time.LocalDateTime.now());
        jdbc.update("INSERT INTO capability_project_instance (project_id, project_code, instance_id, status, last_heartbeat_at) VALUES (?, ?, ?, ?, ?)",
                project.getId(), "orders", "fresh-online", "ONLINE", java.time.LocalDateTime.now());
        jdbc.update("INSERT INTO capability_project_instance (project_id, project_code, instance_id, status, last_heartbeat_at) VALUES (?, ?, ?, ?, ?)",
                other.getId(), "other", "OFFLINE", "OFFLINE", old);
        Integer removed = tx.execute(status -> registry.purgeOfflineInstances("orders", 30));
        assertEquals(3, removed);
        assertEquals(java.util.Set.of("DISABLED", "fresh-online", "recent"), registry.listInstances("orders", false).stream()
                .map(ProjectInstanceEntity::getInstanceId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(1, registry.listInstances("other", false).size());
    }

    @Test void sdkShutdownAndRestartCannotReenableAnAdministrativelyDisabledInstance() {
        var heartbeat = new InstanceHeartbeatRequest("worker-1", null, "orders-host", 8080,
                "1.0", "0.3", Map.of("zone", "测试"));
        tx.executeWithoutResult(status -> registry.heartbeat("orders", heartbeat, SIGNED));
        tx.executeWithoutResult(status -> registry.updateInstanceStatus("orders", "worker-1", "DISABLED"));
        tx.executeWithoutResult(status -> registry.offline("orders", "worker-1", SIGNED));
        assertEquals("DISABLED", registry.listInstances("orders", false).get(0).getStatus());
        var observed = tx.execute(status -> registry.heartbeat("orders", heartbeat, SIGNED));
        assertEquals("DISABLED", observed.instance().getStatus());
        assertTrue(observed.instance().getMetadataJson().contains("测试"));
        tx.executeWithoutResult(status -> registry.updateInstanceStatus("orders", "worker-1", "OFFLINE"));
        assertEquals("ONLINE", tx.execute(status -> registry.heartbeat("orders", heartbeat, SIGNED)).instance().getStatus());
    }

    @Test void rollbackDerivesTheProjectionFromTheAcceptedOwnerEvenIfThePriorProjectionWasCorrupted() {
        sync("owner-before-corruption", typedRead("/orders", "BUSINESS_METHOD"));
        Long originalRevision = methodAssets.find("orders:read").orElseThrow().getAcceptedRevisionId();
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'CORRUPTED', endpoint_path = '/forged'");
        jdbc.update("UPDATE capability_scan_project_tool SET asset_type = 'CORRUPTED', endpoint_path = '/forged'");
        sync("owner-change", typedRead("/orders-v2", "BUSINESS_METHOD"));
        Long changeId = latest().getId();
        review(changeId, "APPLY");
        tx.execute(status -> registry.rollbackDiffItem("orders", changeId,
                new CapabilityReviewRequest("ROLLBACK", "tester", "restore accepted owner")));
        assertEquals(originalRevision, methodAssets.find("orders:read").orElseThrow().getAcceptedRevisionId());
        assertEquals("/orders", methodAssets.acceptedDeclaration(methodAssets.find("orders:read").orElseThrow()).endpointPath());
        assertProjectionAssetType("BUSINESS_METHOD");
        assertEquals("/orders", tool().getEndpointPath());
        assertEquals("/orders", jdbc.queryForObject("SELECT endpoint_path FROM capability_scan_project_tool", String.class));
    }

    @Test void projectionWritesRequireTheRegistryTransaction() {
        assertThrows(IllegalTransactionStateException.class,
                () -> projections.acceptBusinessMethod(null, null, null));
        assertThrows(IllegalTransactionStateException.class,
                () -> projections.applySdkCapabilityCatalogRow(null, null, null));
        assertThrows(IllegalTransactionStateException.class,
                () -> projections.markCatalogRowRemoved(null, null));
        assertThrows(IllegalTransactionStateException.class,
                () -> projections.restoreCatalogState(null, null));
        assertEquals(0, tools.selectCount(null));
    }

    @Test void deduplicatedSyncIdentityCannotBeReusedForDifferentContentOrMode() {
        sync("first", read("/orders", null));
        sync("alias", read("/orders", null));
        assertEquals(1, snapshots.selectCount(null));
        assertEquals(2, snapshots.selectList(null).get(0).getReportCount());
        assertThrows(IllegalArgumentException.class, () -> sync("alias", read("/changed", null)));
        assertThrows(IllegalArgumentException.class,
                () -> tx.execute(status -> registry.diff("orders", request("alias", read("/orders", null)))));
        assertEquals(1, snapshots.selectCount(null));
        assertEquals(2, snapshots.selectList(null).get(0).getReportCount());
        assertEquals("READY", guard.availability(tool()));
    }

    @Test void aliasRetryAfterNewObservationKeepsOriginalSnapshotBinding() {
        sync("first", read("/orders", null));
        Long originalSnapshot = snapshots.selectOne(null).getId();
        sync("alias", read("/orders", null));
        sync("new-observation", read("/orders-v2", null));
        Long currentSnapshot = sources.selectOne(null).getSnapshotId();
        assertEquals(0, sync("alias", read("/orders", null)).applied());
        assertEquals(2, snapshots.selectCount(null));
        assertEquals(2, snapshots.selectById(originalSnapshot).getReportCount());
        assertEquals(currentSnapshot, sources.selectOne(null).getSnapshotId());
        assertEquals("CONTRACT_DRIFT", guard.availability(tool()));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Integer.class));
    }

    @Test void rejectedAliasReceiptRollsBackDeduplicationAndCanBeRetried() {
        sync("first", read("/orders", null));
        jdbc.execute("ALTER TABLE capability_sync_receipt ADD CONSTRAINT reject_alias CHECK (sync_id <> 'alias')");
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> sync("alias", read("/orders", null)));
        assertEquals(1, snapshots.selectOne(null).getReportCount());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Integer.class));
        jdbc.execute("ALTER TABLE capability_sync_receipt DROP CONSTRAINT reject_alias");
        sync("alias", read("/orders", null));
        assertEquals(2, snapshots.selectOne(null).getReportCount());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Integer.class));
    }

    @Test void sameSyncIdentityInDifferentProjectsHasIndependentLogsAndSnapshots() {
        sync("shared-id", read("/orders", null));
        var other = new ScanProjectEntity(); other.setName("另一个项目"); other.setProjectCode("other");
        other.setBaseUrl("http://other.local");
        projects.insert(other);
        var response = tx.execute(status -> registry.syncFromProject("other", request("shared-id", read("/other", null)), null));
        assertEquals("other", response.projectCode());
        assertEquals(2, snapshots.selectCount(null));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_log WHERE sync_id='shared-id'", Integer.class));
        assertEquals(2, tools.selectCount(null));
    }

    @Test void automaticAdmissionIsIdempotentAndDiagnosticCannotBecomeSource() {
        var first = sync("first", read("/orders", null));
        assertEquals(1, first.applied()); assertEquals(1, tools.selectCount(null));
        assertEquals("READY", guard.availability(tool()));
        assertEquals("自动订单查询", tool().getTitle());
        sync("repeat", read("/orders", null));
        assertEquals(1, snapshots.selectCount(null)); assertEquals(2, snapshots.selectList(null).get(0).getReportCount());
        assertEquals(1, differences.selectCount(null));
        tx.execute(status -> registry.diff("orders", request("diagnostic", read("/untrusted", null))));
        assertEquals("READY", guard.availability(tool()));
        assertEquals("DIAGNOSTIC", latest().getReviewStatus());
        assertThrows(IllegalArgumentException.class, () -> review(latest().getId(), "APPLY"));
        assertThrows(IllegalArgumentException.class, () -> sync("first", read("/different", null)));
        assertEquals(2, snapshots.selectCount(null));
    }

    @Test void missingAssetTypeIsRejectedBeforeAnySourceOrAssetWrite() {
        var missing = new CapabilityRegistration("read", "查询订单", "查询订单", "GET", "http://orders.local", null,
                "/orders", null, null, "READ_ONLY", true, List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> sync("missing-type", missing));
        assertEquals(0, snapshots.selectCount(null));
        assertEquals(0, differences.selectCount(null));
        assertEquals(0, tools.selectCount(null));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_business_method_asset", Long.class));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_source_state", Long.class));
    }

    @Test void repeatedAcceptedSourceSyncRepairsCorruptedProjectionWithoutNewObservation() {
        sync("accepted-business-method", typedRead("/orders", "BUSINESS_METHOD"));
        Long acceptedSnapshotId = snapshots.selectOne(null).getId();
        CapabilitySourceStateEntity beforeRepeat = sources.selectOne(null);
        Long acceptedDiffItemId = beforeRepeat.getDiffItemId();
        String acceptedHash = beforeRepeat.getAcceptedContractHash();
        String sourceHash = beforeRepeat.getSourceContractHash();
        String acceptedMetadata = tool().getCapabilityMetadataJson();
        Long appliedRecords = jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Long.class);

        jdbc.update("UPDATE capability_scan_project_tool SET asset_type = 'CORRUPTED'");
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'CORRUPTED'");
        assertProjectionAssetType("CORRUPTED");

        CapabilitySyncResponse repeated = sync("accepted-business-method-repeat",
                typedRead("/orders", "BUSINESS_METHOD"));

        assertEquals(0, repeated.applied());
        assertEquals(1, snapshots.selectCount(null));
        assertEquals(1, differences.selectCount(null));
        assertEquals(2, snapshots.selectById(acceptedSnapshotId).getReportCount());
        assertProjectionAssetType("BUSINESS_METHOD");
        assertEquals(acceptedMetadata, tool().getCapabilityMetadataJson());
        CapabilitySourceStateEntity afterRepeat = sources.selectOne(null);
        assertEquals(acceptedSnapshotId, afterRepeat.getSnapshotId());
        assertEquals(acceptedDiffItemId, afterRepeat.getDiffItemId());
        assertEquals(sourceHash, afterRepeat.getSourceContractHash());
        assertEquals(acceptedHash, afterRepeat.getAcceptedContractHash());
        assertEquals(appliedRecords, jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Long.class));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Integer.class));
    }

    @Test void repeatedPendingAndIgnoredCandidateCannotRepairAcceptedProjection() {
        sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));
        String acceptedMetadata = tool().getCapabilityMetadataJson();
        String acceptedHash = sources.selectOne(null).getAcceptedContractHash();
        sync("http-candidate", read("/orders-v2", null));
        Long candidateId = latest().getId();
        assertEquals("PENDING", latest().getReviewStatus());
        jdbc.update("UPDATE capability_scan_project_tool SET asset_type = 'CORRUPTED'");
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'CORRUPTED'");

        CapabilitySyncResponse pendingRepeat = sync("http-candidate-repeat-pending",
                read("/orders-v2", null));

        assertEquals(0, pendingRepeat.applied());
        assertEquals("PENDING", differences.selectById(candidateId).getReviewStatus());
        assertProjectionAssetType("CORRUPTED");
        review(candidateId, "IGNORE");
        assertEquals("IGNORED", differences.selectById(candidateId).getReviewStatus());

        CapabilitySyncResponse ignoredRepeat = sync("http-candidate-repeat-ignored",
                read("/orders-v2", null));

        assertEquals(0, ignoredRepeat.applied());
        assertEquals("IGNORED", differences.selectById(candidateId).getReviewStatus());
        assertProjectionAssetType("CORRUPTED");
        assertEquals(acceptedMetadata, tool().getCapabilityMetadataJson());
        assertEquals(acceptedHash, sources.selectOne(null).getAcceptedContractHash());
    }

    @Test void ownerExecutionBlocksDisabledMethodsCredentialsAndSourceDriftBeforeAnyOutboundAttempt() {
        sync("accepted-owner-guard", typedRead("/orders", "BUSINESS_METHOD"));
        ToolDefinitionEntity accepted = tool();
        String acceptedHash = policy.contractHash(accepted);
        guard.validateConsoleAcceptedBusinessMethod(accepted, Map.of("expectedProjectId", accepted.getProjectId()));

        AtomicInteger outbound = new AtomicInteger();
        CapabilityHttpToolInvoker invoker = invocation -> {
            outbound.incrementAndGet();
            return Map.of("statusCode", 200, "body", Map.of("success", true));
        };
        CapabilityToolExecutionService execution = new CapabilityToolExecutionService(
                new BusinessMethodCatalogService(methodAssetMapper, methodAssets, projects, lifecycle), invoker, registrySecurity, guard);

        CapabilityInvocationPolicyException credentialGone = assertThrows(CapabilityInvocationPolicyException.class,
                () -> execution.execute(CapabilityInvocationRequest.fromRuntime("orders:read", consoleRequest(acceptedHash))));
        assertEquals("CAPABILITY_PROJECT_CREDENTIAL_REQUIRED", credentialGone.code());
        assertEquals(0, outbound.get());

        jdbc.update("UPDATE capability_business_method_asset SET enabled=FALSE");
        assertThrows(CapabilityInvocationPolicyException.class, () -> execution.execute(CapabilityInvocationRequest.fromRuntime("orders:read", consoleRequest(acceptedHash))));
        assertEquals(0, outbound.get());

        jdbc.update("UPDATE capability_business_method_asset SET enabled=TRUE");
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'HTTP_API' WHERE qualified_name = 'orders:read'");
        CapabilityInvocationPolicyException typeChanged = assertThrows(CapabilityInvocationPolicyException.class,
                () -> guard.validateConsoleAcceptedBusinessMethod(tool(), Map.of("expectedProjectId", tool().getProjectId())));
        assertEquals("CAPABILITY_CONSOLE_BUSINESS_METHOD_REQUIRED", typeChanged.code());
        assertThrows(CapabilityInvocationPolicyException.class,
                () -> execution.execute(CapabilityInvocationRequest.fromRuntime("orders:read", consoleRequest(acceptedHash))));
        assertEquals(0, outbound.get());
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'BUSINESS_METHOD' WHERE qualified_name = 'orders:read'");

        jdbc.update("UPDATE capability_source_state SET accepted_contract_hash = ?", "b".repeat(64));
        CapabilityInvocationPolicyException acceptedHashChanged = assertThrows(CapabilityInvocationPolicyException.class,
                () -> execution.execute(CapabilityInvocationRequest.fromRuntime("orders:read", consoleRequest(acceptedHash))));
        assertEquals("CAPABILITY_CONSOLE_CONTRACT_DRIFT", acceptedHashChanged.code());
        assertEquals(0, outbound.get());
        jdbc.update("UPDATE capability_source_state SET accepted_contract_hash = ?", acceptedHash);

        sync("candidate-source-drift", read("/orders-v2", null));
        assertEquals("/orders", tool().getEndpointPath(), "pending source must not switch the accepted outbound address");
        CapabilityInvocationPolicyException drift = assertThrows(CapabilityInvocationPolicyException.class,
                () -> guard.validateConsoleAcceptedBusinessMethod(tool(), Map.of("expectedProjectId", tool().getProjectId())));
        assertEquals("CAPABILITY_CONSOLE_CONTRACT_DRIFT", drift.code());
        assertThrows(CapabilityInvocationPolicyException.class,
                () -> execution.execute(CapabilityInvocationRequest.fromRuntime("orders:read", consoleRequest(acceptedHash))));
        assertEquals(0, outbound.get());
    }

    @Test void historicalReceiptCannotRepairPendingSemanticsCandidateWithMatchingContractHash() {
        sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));
        Long originalSnapshotId = snapshots.selectOne(null).getId();
        CapabilityRegistration changedDescription = new CapabilityRegistration("read", "自动订单查询", "更新后的业务说明",
                "GET", "http://orders.local", null, "/orders", null, null, "READ_ONLY", true, List.of(),
                Map.of("assetType", "BUSINESS_METHOD"));
        sync("description-candidate", changedDescription);
        Long candidateId = latest().getId();
        assertEquals("PENDING", latest().getReviewStatus());
        CapabilitySourceStateEntity currentCandidate = sources.selectOne(null);
        assertEquals(currentCandidate.getSourceContractHash(), currentCandidate.getAcceptedContractHash());
        assertNotEquals(originalSnapshotId, currentCandidate.getSnapshotId());
        jdbc.update("UPDATE capability_scan_project_tool SET asset_type = 'CORRUPTED'");
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'CORRUPTED'");

        CapabilitySyncResponse historicalReplay = sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));

        assertEquals(1, historicalReplay.applied(), "the receipt reflects the first submission");
        assertEquals("PENDING", differences.selectById(candidateId).getReviewStatus());
        assertProjectionAssetType("CORRUPTED");
        assertEquals(currentCandidate.getSnapshotId(), sources.selectOne(null).getSnapshotId());
        assertEquals(currentCandidate.getDiffItemId(), sources.selectOne(null).getDiffItemId());
    }

    @Test void historicalReceiptCannotRepairLaterAcceptedContract() {
        sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));
        Long originalSnapshotId = snapshots.selectOne(null).getId();
        sync("http-candidate", read("/orders-v2", null));
        Long httpCandidateId = latest().getId();
        review(httpCandidateId, "APPLY");
        assertProjectionAssetType("BUSINESS_METHOD");
        String currentMetadata = tool().getCapabilityMetadataJson();
        CapabilitySourceStateEntity beforeReplay = sources.selectOne(null);
        Long appliedRecords = jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Long.class);
        jdbc.update("UPDATE capability_scan_project_tool SET asset_type = 'CORRUPTED'");
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'CORRUPTED'");

        CapabilitySyncResponse historicalReplay = sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));

        assertEquals(1, historicalReplay.applied(), "the receipt reflects the first submission");
        assertEquals(2, snapshots.selectCount(null));
        assertEquals(1, snapshots.selectById(originalSnapshotId).getReportCount());
        assertProjectionAssetType("CORRUPTED");
        assertEquals(currentMetadata, tool().getCapabilityMetadataJson());
        CapabilitySourceStateEntity afterReplay = sources.selectOne(null);
        assertEquals(beforeReplay.getSnapshotId(), afterReplay.getSnapshotId());
        assertEquals(beforeReplay.getDiffItemId(), afterReplay.getDiffItemId());
        assertEquals(beforeReplay.getSourceContractHash(), afterReplay.getSourceContractHash());
        assertEquals(beforeReplay.getAcceptedContractHash(), afterReplay.getAcceptedContractHash());
        assertEquals(appliedRecords, jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Long.class));
    }

    @Test void repeatedDiagnosticDoesNotRepairAcceptedProjection() {
        sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));
        CapabilitySourceStateEntity beforeDiagnostic = sources.selectOne(null);
        tx.execute(status -> registry.diff("orders", request("diagnostic-first",
                typedRead("/orders", "BUSINESS_METHOD"))));
        CapabilitySnapshotEntity diagnosticSnapshot = snapshots.selectOne(Wrappers.<CapabilitySnapshotEntity>lambdaQuery()
                .eq(CapabilitySnapshotEntity::getIntakeMode, "DIAGNOSTIC").last("limit 1"));
        jdbc.update("UPDATE capability_scan_project_tool SET asset_type = 'CORRUPTED'");
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'CORRUPTED'");

        CapabilitySyncResponse repeatedDiagnostic = tx.execute(status -> registry.diff("orders", request(
                "diagnostic-repeat", typedRead("/orders", "BUSINESS_METHOD"))));

        assertEquals(0, repeatedDiagnostic.applied());
        assertEquals(2, snapshots.selectCount(null));
        assertEquals(2, snapshots.selectById(diagnosticSnapshot.getId()).getReportCount());
        assertProjectionAssetType("CORRUPTED");
        CapabilitySourceStateEntity afterDiagnostic = sources.selectOne(null);
        assertEquals(beforeDiagnostic.getSnapshotId(), afterDiagnostic.getSnapshotId());
        assertEquals(beforeDiagnostic.getDiffItemId(), afterDiagnostic.getDiffItemId());
        assertEquals(beforeDiagnostic.getSourceContractHash(), afterDiagnostic.getSourceContractHash());
        assertEquals(beforeDiagnostic.getAcceptedContractHash(), afterDiagnostic.getAcceptedContractHash());
    }

    @Test void historicalReceiptCannotRepairRemovedSource() {
        sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));
        sync("source-removed");
        CapabilitySourceStateEntity beforeReplay = sources.selectOne(null);
        assertNull(beforeReplay.getSourceContractHash());
        String acceptedHash = beforeReplay.getAcceptedContractHash();
        jdbc.update("UPDATE capability_scan_project_tool SET asset_type = 'CORRUPTED'");
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'CORRUPTED'");

        CapabilitySyncResponse historicalReplay = sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));

        assertEquals(1, historicalReplay.applied(), "the receipt reflects the first submission");
        assertProjectionAssetType("CORRUPTED");
        assertNull(sources.selectOne(null).getSourceContractHash());
        assertEquals(acceptedHash, sources.selectOne(null).getAcceptedContractHash());
    }

    @Test void historicalReceiptCannotRepairRolledBackSource() {
        sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));
        var proposal = sync("http-candidate", read("/orders-v2", null));
        Long httpCandidateId = latest().getId();
        review(httpCandidateId, "APPLY");
        tx.execute(status -> registry.rollbackDiffItem("orders", httpCandidateId,
                new CapabilityReviewRequest("ROLLBACK", "tester", "restore business method type")));
        CapabilitySourceStateEntity beforeReplay = sources.selectOne(null);
        assertNotEquals(beforeReplay.getSourceContractHash(), beforeReplay.getAcceptedContractHash());
        String restoredMetadata = tool().getCapabilityMetadataJson();
        jdbc.update("UPDATE capability_scan_project_tool SET asset_type = 'CORRUPTED'");
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'CORRUPTED'");

        CapabilitySyncResponse historicalReplay = sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));
        var replay = sync("http-candidate", read("/orders-v2", null));

        assertEquals(1, historicalReplay.applied(), "the receipt reflects the first submission");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals(mapper.valueToTree(proposal), mapper.valueToTree(replay));
        assertEquals("ROLLED_BACK", differences.selectById(httpCandidateId).getReviewStatus());
        assertEquals(2, snapshots.selectCount(null));
        assertProjectionAssetType("CORRUPTED");
        assertEquals(restoredMetadata, tool().getCapabilityMetadataJson());
        CapabilitySourceStateEntity afterReplay = sources.selectOne(null);
        assertEquals(beforeReplay.getSnapshotId(), afterReplay.getSnapshotId());
        assertEquals(beforeReplay.getDiffItemId(), afterReplay.getDiffItemId());
        assertEquals(beforeReplay.getSourceContractHash(), afterReplay.getSourceContractHash());
        assertEquals(beforeReplay.getAcceptedContractHash(), afterReplay.getAcceptedContractHash());
    }

    @Test void unchangedAcceptedAssetTypeSyncRepairsCorruptedProjection() {
        sync("accepted-business-method", typedRead("/orders", "BUSINESS_METHOD"));
        assertProjectionAssetType("BUSINESS_METHOD");
        String acceptedHash = jdbc.queryForObject(
                "SELECT accepted_contract_hash FROM capability_source_state", String.class);
        String acceptedMetadata = tool().getCapabilityMetadataJson();

        sync("ignored-http-api", read("/orders-v2", null));
        Long ignoredChange = latest().getId();
        assertEquals("PENDING", latest().getReviewStatus());
        review(ignoredChange, "IGNORE");
        assertEquals("IGNORED", latest().getReviewStatus());
        assertProjectionAssetType("BUSINESS_METHOD");
        assertEquals(acceptedHash, jdbc.queryForObject(
                "SELECT accepted_contract_hash FROM capability_source_state", String.class));

        jdbc.update("UPDATE capability_scan_project_tool SET asset_type = 'CORRUPTED'");
        jdbc.update("UPDATE capability_tool_definition SET asset_type = 'CORRUPTED'");
        assertProjectionAssetType("CORRUPTED");
        assertEquals(acceptedMetadata, tool().getCapabilityMetadataJson());
        assertEquals(acceptedHash, jdbc.queryForObject(
                "SELECT accepted_contract_hash FROM capability_source_state", String.class));

        CapabilitySyncResponse response = sync("accepted-business-method-repeat",
                typedRead("/orders", "BUSINESS_METHOD"));

        assertEquals(1, response.unchanged());
        assertProjectionAssetType("BUSINESS_METHOD");
        assertEquals(acceptedHash, jdbc.queryForObject(
                "SELECT accepted_contract_hash FROM capability_source_state", String.class));
        assertEquals(acceptedHash, jdbc.queryForObject(
                "SELECT source_contract_hash FROM capability_source_state", String.class));
    }

    @Test void apiDeclarationCannotChangeAnAcceptedMethodOrCreateLegacyProjection() {
        sync("business-method", typedRead("/orders", "BUSINESS_METHOD"));
        Long assetId = methodAssetMapper.selectOne(null).getId();
        Long revisionId = methodAssetMapper.selectOne(null).getAcceptedRevisionId();
        Long snapshotCount = snapshots.selectCount(null);
        assertThrows(IllegalArgumentException.class, () -> sync("wrong-channel", typedRead("/orders-v2", "HTTP_API")));
        assertEquals(snapshotCount, snapshots.selectCount(null));
        assertEquals(assetId, methodAssetMapper.selectOne(null).getId());
        assertEquals(revisionId, methodAssetMapper.selectOne(null).getAcceptedRevisionId());
        assertProjectionAssetType("BUSINESS_METHOD");
        assertEquals("/orders", tool().getEndpointPath());
    }

    @Test void invalidAssetTypeIsRejectedBeforeSnapshotOrProjectionWrite() {
        assertThrows(IllegalArgumentException.class,
                () -> sync("invalid-asset-type", typedRead("/orders", "INVALID")));

        assertEquals(0, snapshots.selectCount(null));
        assertEquals(0, differences.selectCount(null));
        assertEquals(0, tools.selectCount(null));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_scan_project_tool", Long.class));
    }


    @Test void newObservationSupersedesAndIgnoringDoesNotRestoreDrift() {
        sync("initial", read("/orders", null));
        sync("changed", read("/orders-v2", null)); var old = latest();
        assertEquals("PENDING", old.getReviewStatus()); assertEquals("CONTRACT_DRIFT", guard.availability(tool()));
        sync("newer", read("/orders-v3", null));
        assertEquals("SUPERSEDED", differences.selectById(old.getId()).getReviewStatus());
        assertThrows(IllegalArgumentException.class, () -> review(old.getId(), "APPLY"));
        var current = latest(); review(current.getId(), "IGNORE");
        sync("same-again", read("/orders-v3", null));
        assertEquals("IGNORED", latest().getReviewStatus()); assertEquals("CONTRACT_DRIFT", guard.availability(tool()));
        assertThrows(com.enterprise.ai.capability.internal.CapabilityInvocationPolicyException.class, () -> guard.validate(tool(), Map.of()));
        sync("restored-source", read("/orders", null)); assertEquals("READY", guard.availability(tool()));
        assertEquals(0, differences.selectCount(Wrappers.<CapabilityDiffItemEntity>lambdaQuery().eq(CapabilityDiffItemEntity::getReviewStatus, "PENDING")));
    }

    @Test void acceptingClearsNullableFieldsAndOldPublishedContractRemainsBlocked() {
        sync("initial", read("/orders", "OldResponse")); String publishedHash = policy.contractHash(tool());
        sync("updated", read("/orders-v2", null)); var update = latest(); review(update.getId(), "APPLY");
        assertNull(tool().getResponseType()); assertEquals("/orders-v2", tool().getEndpointPath());
        assertEquals("READY", guard.availability(tool()));
        assertThrows(com.enterprise.ai.capability.internal.CapabilityInvocationPolicyException.class,
                () -> guard.validate(tool(), Map.of("expectedContractHash", publishedHash)));
        tx.execute(status -> registry.rollbackDiffItem("orders", update.getId(), new CapabilityReviewRequest("ROLLBACK", "tester", "restore")));
        assertEquals("OldResponse", tool().getResponseType()); assertEquals("CONTRACT_DRIFT", guard.availability(tool()));
        sync("repeat-after-rollback", read("/orders-v2", null));
        assertEquals("PENDING", latest().getReviewStatus()); review(latest().getId(), "APPLY");
        assertEquals("READY", guard.availability(tool()));
    }

    @Test void onlyCapturedEmptySlotsPermitApprovalOfANewMethod() throws Exception {
        var write = new CapabilityRegistration("newWrite", "新增写入", "write", "POST", "http://orders.local", null,
                "/write", null, null, "WRITE", true, List.of(), Map.of("assetType", "BUSINESS_METHOD"));
        sync("propose-write", write);
        var item = latest();
        assertEquals("PENDING", item.getReviewStatus());
        var json = new ObjectMapper();
        String captured = item.getBeforeStateJson();
        assertEquals(json.readTree("""
                {"scanTool":null,"globalTool":null,"businessMethodAsset":null}
                """), json.readTree(captured));
        String replaceEvidence = "UPDATE capability_diff_item SET before_state_json=? WHERE id=?";
        for (String invalid : new String[]{null, "  ", "{", "null", "{}", "{\"scanTool\":null,\"globalTool\":null}"}) {
            jdbc.update(replaceEvidence, invalid, item.getId());
            assertThrows(IllegalArgumentException.class, () -> review(item.getId(), "APPLY"));
            assertEquals("PENDING", differences.selectById(item.getId()).getReviewStatus());
            assertEquals(0L, methodAssetMapper.selectCount(null));
            assertEquals(0L, tools.selectCount(null));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM capability_scan_project_tool", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Integer.class));
        }
        jdbc.update(replaceEvidence, captured, item.getId());
        review(item.getId(), "APPLY");
        assertEquals("APPLIED", differences.selectById(item.getId()).getReviewStatus());
        assertEquals(1L, methodAssetMapper.selectCount(null));
        assertEquals(1L, tools.selectCount(null));
    }

    @Test void missingRemovalEvidenceCannotRetireAnAcceptedMethod() {
        sync("initial", read("/orders", null));
        sync("removed");
        var item = latest();
        assertEquals("DELETED", item.getChangeType());
        assertNotNull(item.getBeforeStateJson());
        jdbc.update("UPDATE capability_diff_item SET before_state_json=NULL WHERE id=?", item.getId());
        assertThrows(IllegalArgumentException.class, () -> review(item.getId(), "APPLY"));
        assertEquals("PENDING", differences.selectById(item.getId()).getReviewStatus());
        assertEquals("SOURCE_MISSING", guard.availability(tool()));
        assertTrue(methodAssets.find("orders:read").isPresent());
        org.mockito.Mockito.verifyNoInteractions(semantics);
    }

    @Test void retractedUnacceptedAdditionCannotBeAppliedAndDeletedSourceIsBlocked() {
        sync("initial", read("/orders", null)); sync("absent");
        assertEquals("SOURCE_MISSING", guard.availability(tool())); assertTrue(tool().getEnabled());
        review(latest().getId(), "APPLY"); assertEquals(0, tools.selectCount(null));
        var write = new CapabilityRegistration("newWrite", "新增写入", "write", "POST", "http://orders.local", null,
                "/write", null, null, "WRITE", true, List.of(), Map.of("assetType", "BUSINESS_METHOD"));
        sync("write-proposal", write); Long proposed = latest().getId(); sync("withdrawn");
        assertEquals("SUPERSEDED", differences.selectById(proposed).getReviewStatus());
        assertThrows(IllegalArgumentException.class, () -> review(proposed, "APPLY"));
    }

    @Test void concurrentIdenticalSyncsProduceOneSnapshotAndOneDecision() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            var gate = new CountDownLatch(1);
            Callable<CapabilitySyncResponse> work = () -> { gate.await(); return sync(UUID.randomUUID().toString(), read("/orders", null)); };
            var one = pool.submit(work); var two = pool.submit(work); gate.countDown();
            one.get(10, TimeUnit.SECONDS); two.get(10, TimeUnit.SECONDS);
            assertEquals(1, snapshots.selectCount(null)); assertEquals(1, tools.selectCount(null)); assertEquals(1, differences.selectCount(null));
        } finally { pool.shutdownNow(); }
    }

    @Test void sourceOwnershipSurvivesLocationChangesAndCatalogRollback() {
        sync("initial", read("/orders", null));
        assertEquals("orders:read", tool().getSourceQualifiedName());
        assertEquals("orders:read", jdbc.queryForObject(
                "SELECT source_qualified_name FROM capability_scan_project_tool", String.class));
        sync("changed", read("/orders-v2", null));
        Long changeId = latest().getId();
        review(changeId, "APPLY");
        tx.execute(status -> registry.rollbackDiffItem("orders", changeId,
                new CapabilityReviewRequest("ROLLBACK", "tester", "restore")));
        assertEquals("orders:read", tool().getSourceQualifiedName());
        jdbc.update("UPDATE capability_tool_definition SET source_location = NULL");
        assertNull(tool().getSourceLocation());
        assertEquals("CONTRACT_DRIFT", guard.availability(tool()));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"global", "scan", "both"})
    void rollbackRestoresMissingProjectionRowsWithOriginalIdentity(String missing) {
        sync("initial", read("/orders", null));
        Long globalId = tool().getId();
        Long scanId = jdbc.queryForObject("SELECT id FROM capability_scan_project_tool", Long.class);
        sync("changed", read("/orders-v2", null));
        Long changeId = latest().getId();
        review(changeId, "APPLY");
        if (!"scan".equals(missing)) jdbc.update("DELETE FROM capability_tool_definition WHERE id = ?", globalId);
        if (!"global".equals(missing)) jdbc.update("DELETE FROM capability_scan_project_tool WHERE id = ?", scanId);
        tx.execute(status -> registry.rollbackDiffItem("orders", changeId,
                new CapabilityReviewRequest("ROLLBACK", "tester", "restore missing projection")));
        assertNotNull(tool(), "rollback must restore the missing invocation projection");
        assertEquals(globalId, tool().getId());
        assertEquals("/orders", tool().getEndpointPath());
        assertEquals(scanId, jdbc.queryForObject("SELECT id FROM capability_scan_project_tool", Long.class));
        assertEquals(globalId, jdbc.queryForObject("SELECT global_tool_definition_id FROM capability_scan_project_tool", Long.class));
        assertEquals("/orders", jdbc.queryForObject("SELECT endpoint_path FROM capability_scan_project_tool", String.class));
        assertEquals("orders:read", tool().getSourceQualifiedName());
        assertEquals("ROLLED_BACK", latest().getReviewStatus());
        assertEquals("CONTRACT_DRIFT", guard.availability(tool()),
                "restoring the catalog must not pretend the newer observed source contract was reverted");
    }

    @Test void secondProjectionFailureRollsBackFirstRestorationAndReviewEvidence() {
        sync("initial", read("/orders", null));
        sync("changed", read("/orders-v2", null));
        Long changeId = latest().getId();
        review(changeId, "APPLY");
        Long decisions = jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Long.class);
        String acceptedHash = jdbc.queryForObject("SELECT accepted_contract_hash FROM capability_source_state", String.class);
        jdbc.update("DELETE FROM capability_tool_definition");
        jdbc.update("DELETE FROM capability_scan_project_tool");
        jdbc.execute("ALTER TABLE capability_scan_project_tool ADD CONSTRAINT reject_old_projection CHECK (endpoint_path <> '/orders')");
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> tx.execute(status -> registry.rollbackDiffItem("orders", changeId,
                        new CapabilityReviewRequest("ROLLBACK", "tester", "atomic recovery"))));
        assertNull(tool(), "first projection insertion must roll back when the second insertion fails");
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_scan_project_tool", Long.class));
        assertEquals("APPLIED", latest().getReviewStatus());
        assertEquals(decisions, jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Long.class));
        assertEquals(acceptedHash, jdbc.queryForObject("SELECT accepted_contract_hash FROM capability_source_state", String.class));
        jdbc.execute("ALTER TABLE capability_scan_project_tool DROP CONSTRAINT reject_old_projection");
        tx.execute(status -> registry.rollbackDiffItem("orders", changeId,
                new CapabilityReviewRequest("ROLLBACK", "tester", "retry atomic recovery")));
        assertEquals("/orders", tool().getEndpointPath());
        assertEquals("ROLLED_BACK", latest().getReviewStatus());
        assertEquals(decisions + 1, jdbc.queryForObject("SELECT COUNT(*) FROM capability_apply_record", Long.class));
    }

    @Test void starterMvcInventoryCreatesDiscoveredHttpFactsWithoutBusinessToolProjectionAndRefreshesReplays() {
        HttpApiRegistration operation = mvcApi("mvc:orders#get", "/mvc/orders/{id}");

        CapabilitySyncResponse first = syncHttp("mvc-first", List.of(operation));

        assertEquals(0, first.received());
        assertEquals(0, first.items().size());
        assertTrue(first.httpApis().supported());
        assertEquals(1, first.httpApis().received());
        assertEquals(1, first.httpApis().observed());
        assertEquals(List.of("mvc-first"), registry.listSnapshots("orders").stream()
                .map(snapshot -> snapshot.syncId()).toList());
        assertEquals(0L, tools.selectCount(null));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_scan_project_tool", Long.class));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_asset", Long.class));
        assertEquals("DISCOVERED", jdbc.queryForObject("SELECT status FROM capability_http_api_asset", String.class));
        assertEquals("STARTER_MVC", jdbc.queryForObject("SELECT source_kind FROM capability_http_api_source_binding", String.class));
        assertEquals("DISCOVERED", jdbc.queryForObject("SELECT status FROM capability_http_api_source_binding", String.class));
        assertEquals("mvc-first", jdbc.queryForObject("SELECT source_revision FROM capability_http_api_source_binding", String.class));
        assertTrue(snapshots.selectOne(null).getPayloadJson().contains("\"httpApis\""));
        assertTrue(snapshots.selectOne(null).getPayloadJson().contains("\"location\":\"BODY\""));
        assertFalse(snapshots.selectOne(null).getPayloadJson().contains("baseUrl"));
        assertEquals(snapshots.selectOne(null).getContentHash(), jdbc.queryForObject(
                "SELECT content_hash FROM capability_sync_receipt WHERE sync_id='mvc-first'", String.class));

        CapabilitySyncResponse replay = syncHttp("mvc-replay", List.of(operation));
        assertEquals(1, replay.httpApis().observed());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_asset", Long.class));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_source_binding", Long.class));
        assertEquals("mvc-replay", jdbc.queryForObject("SELECT source_revision FROM capability_http_api_source_binding", String.class));

        syncHttp("mvc-first", List.of(operation));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_source_binding", Long.class));
    }

    @Test void starterMvcFullInventoryDifferentiatesMissingAndEmptyAndRemovesOnlyAfterValidObservation() {
        HttpApiRegistration first = mvcApi("mvc:orders#first", "/mvc/orders/first");
        syncHttp("mvc-initial", List.of(first));
        Long apiId = jdbc.queryForObject("SELECT id FROM capability_http_api_asset", Long.class);
        String initialToken = jdbc.queryForObject("SELECT inventory_token FROM capability_http_api_inventory_state", String.class);
        assertEquals("DISCOVERED", httpApiCatalog.detail(apiId).summary().sourceStatus());
        assertEquals(initialToken, jdbc.queryForObject("SELECT inventory_token FROM capability_http_api_inventory_member", String.class));
        tx.execute(status -> registry.diff("orders", request("diagnostic-without-mvc-inventory")));
        CapabilitySyncResponse diagnostic = tx.execute(status -> registry.diff("orders",
                new CapabilitySyncRequest("diagnostic-with-mvc-inventory", "starter", null, List.of(), List.of(first))));
        assertTrue(diagnostic.httpApis().supported());
        assertEquals(0, diagnostic.httpApis().observed());
        assertEquals(initialToken, jdbc.queryForObject("SELECT inventory_token FROM capability_http_api_inventory_state", String.class),
                "DIAGNOSTIC requests may parse missing or present inventories but never update SOURCE confirmation");
        assertEquals("mvc-initial", jdbc.queryForObject("SELECT source_revision FROM capability_http_api_source_binding", String.class));

        sync("legacy-without-http-apis");
        assertEquals("DISCOVERED", jdbc.queryForObject("SELECT status FROM capability_http_api_source_binding", String.class));
        assertFalse(jdbc.queryForObject("SELECT supported FROM capability_http_api_inventory_state", Boolean.class));
        assertFalse(jdbc.queryForObject("SELECT complete FROM capability_http_api_inventory_state", Boolean.class));
        assertNotEquals(initialToken, jdbc.queryForObject("SELECT inventory_token FROM capability_http_api_inventory_state", String.class));
        assertEquals(initialToken, jdbc.queryForObject("SELECT inventory_token FROM capability_http_api_inventory_member", String.class));
        assertTrue(jdbc.queryForObject("SELECT reason FROM capability_http_api_inventory_state", String.class).contains("未包含 HTTP API 清单"));
        assertEquals("SOURCE_UNCONFIRMED", httpApiCatalog.detail(apiId).summary().sourceStatus(),
                "a SOURCE sync without MVC inventory keeps the source fact but cannot confirm it anew");
        assertFalse(httpApiCatalog.detail(apiId).summary().sourceConfirmed());

        CapabilitySyncResponse empty = syncHttp("mvc-empty", List.of());
        assertEquals(1, empty.httpApis().removed());
        assertEquals("REMOVED", jdbc.queryForObject("SELECT status FROM capability_http_api_source_binding", String.class));
        assertEquals("SOURCE_MISSING", jdbc.queryForObject("SELECT status FROM capability_http_api_asset", String.class));
        assertTrue(jdbc.queryForObject("SELECT supported FROM capability_http_api_inventory_state", Boolean.class));
        assertTrue(jdbc.queryForObject("SELECT complete FROM capability_http_api_inventory_state", Boolean.class));
        assertEquals("SOURCE_MISSING", httpApiCatalog.detail(apiId).summary().sourceStatus());

        assertThrows(IllegalArgumentException.class, () -> syncHttp("mvc-invalid", List.of(
                mvcApi("mvc:orders#valid", "/mvc/orders/valid"),
                invalidMvcApi("mvc:orders#invalid"))));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_asset", Long.class),
                "validation occurs before new inventory rows or removals are written");
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_source_binding", Long.class));
    }

    @Test void starterMvcSameSyncIdRejectsChangedHttpInventoryAndRouteChangesRetireThePriorBinding() {
        HttpApiRegistration oldRoute = mvcApi("mvc:orders#route", "/mvc/orders/old");
        syncHttp("mvc-same", List.of(oldRoute));

        assertThrows(IllegalArgumentException.class, () -> syncHttp("mvc-same", List.of(
                mvcApi("mvc:orders#route", "/mvc/orders/new"))));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_asset", Long.class));

        HttpApiRegistration newRoute = mvcApi("mvc:orders#route", "/mvc/orders/new");
        syncHttp("mvc-route-change", List.of(newRoute));
        assertEquals(2L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_asset", Long.class));
        assertEquals("DISCOVERED", jdbc.queryForObject(
                "SELECT status FROM capability_http_api_source_binding WHERE source_key='mvc:orders#route'", String.class));
        assertEquals("/mvc/orders/new", jdbc.queryForObject(
                "SELECT route_template FROM capability_http_api_asset WHERE status='DISCOVERED'", String.class));
    }

    @Test void starterMvcConditionChangesRetireTheOldSourceBindingRatherThanLeavingTwoActiveFacts() {
        HttpApiRegistration north = mvcApi("mvc:orders#tenant-north", "/mvc/orders/current", List.of(
                new HttpApiMappingConditionRegistration("PARAM", "tenant", "EQUALS", "north")));
        syncHttp("mvc-condition-north", List.of(north));

        HttpApiRegistration south = mvcApi("mvc:orders#tenant-south", "/mvc/orders/current", List.of(
                new HttpApiMappingConditionRegistration("PARAM", "tenant", "EQUALS", "south")));
        syncHttp("mvc-condition-south", List.of(south));

        assertEquals(2L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_asset", Long.class));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM capability_http_api_source_binding WHERE status='DISCOVERED'", Long.class));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM capability_http_api_source_binding WHERE status='REMOVED'", Long.class));
    }

    @Test void httpApiWireProtocolKeepsMissingAndExplicitEmptyInventoriesDistinct() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        CapabilitySyncRequest legacy = mapper.readValue(
                "{\"syncId\":\"legacy-wire\",\"source\":\"starter\",\"capabilities\":[]}",
                CapabilitySyncRequest.class);
        CapabilitySyncRequest supportedEmpty = mapper.readValue(
                "{\"syncId\":\"empty-wire\",\"source\":\"starter\",\"capabilities\":[],\"httpApis\":[]}",
                CapabilitySyncRequest.class);

        assertNull(legacy.httpApis());
        assertEquals(List.of(), supportedEmpty.httpApis());
    }

    @Test void newProtocolRejectsHttpApiMetadataInTheBusinessMethodArrayBeforeAnyWrite() {
        assertThrows(IllegalArgumentException.class, () -> tx.execute(status -> registry.syncFromProject("orders",
                new CapabilitySyncRequest("wrong-array", "starter", null,
                        List.of(typedRead("/legacy-http", "HTTP_API")), List.of()), null)));

        assertEquals(0L, snapshots.selectCount(null));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_asset", Long.class));
        assertEquals(0L, tools.selectCount(null));
    }

    private CapabilitySyncResponse sync(String id, CapabilityRegistration... registrations) {
        return tx.execute(status -> registry.syncFromProject("orders", request(id, registrations), null));
    }
    private CapabilitySyncResponse syncHttp(String id, List<HttpApiRegistration> httpApis) {
        return tx.execute(status -> registry.syncFromProject("orders", new CapabilitySyncRequest(id, "starter", null,
                List.of(), httpApis), null));
    }
    private CapabilitySyncRequest request(String id, CapabilityRegistration... registrations) {
        return new CapabilitySyncRequest(id, "sdk", null, List.of(registrations), null);
    }
    private CapabilityRegistration read(String path, String response) {
        return new CapabilityRegistration("read", "自动订单查询", "查询订单", "GET", "http://orders.local", null,
                path, null, response, "READ_ONLY", true, List.of(), Map.of("assetType", "BUSINESS_METHOD"));
    }
    private CapabilityRegistration typedRead(String path, String assetType) {
        return new CapabilityRegistration("read", "自动订单查询", "查询订单", "GET", "http://orders.local", null,
                path, null, null, "READ_ONLY", true, List.of(), Map.of("assetType", assetType));
    }
    private HttpApiRegistration mvcApi(String sourceKey, String endpointPath) {
        return mvcApi(sourceKey, endpointPath, List.of());
    }
    private HttpApiRegistration mvcApi(String sourceKey, String endpointPath,
                                       List<HttpApiMappingConditionRegistration> mappingConditions) {
        return new HttpApiRegistration(sourceKey, "mvc:OrdersController#get(java.lang.String)", "GET", null,
                endpointPath, List.of(), List.of(), mappingConditions, List.of(
                new HttpApiParameterRegistration("id", "PATH", true,
                        new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("type", "string"), List.of())),
                new HttpApiRequestBodyRegistration("BODY", true,
                        new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("type", "object"),
                        List.of("application/json")), List.of(new HttpApiResponseRegistration("DEFAULT",
                new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("type", "object"), List.of())),
                "UNKNOWN", List.of(), List.of(), "READ_ONLY", List.of());
    }
    private HttpApiRegistration invalidMvcApi(String sourceKey) {
        return new HttpApiRegistration(sourceKey, "mvc:OrdersController#invalid()", "INVALID", null,
                "/mvc/orders/invalid", List.of(), List.of(), List.of(), List.of(), null, List.of(),
                "UNKNOWN", List.of(), List.of(), "READ_ONLY", List.of());
    }
    private Map<String, Object> consoleRequest(String hash) {
        ToolDefinitionEntity current = tool();
        return Map.of("input", Map.of(), "context", Map.of(), "constraints", Map.of(
                "consoleCapabilityInvocation", true,
                "expectedQualifiedName", current.getQualifiedName(),
                "expectedProjectCode", current.getProjectCode(),
                "expectedProjectId", current.getProjectId(),
                "expectedContractHash", hash,
                "expectedExecutionRevision", "d".repeat(64),
                "requireSignedInvocation", true));
    }
    private void assertProjectionAssetType(String expected) {
        assertEquals(expected, tool().getAssetType());
        assertEquals(expected, jdbc.queryForObject(
                "SELECT asset_type FROM capability_scan_project_tool WHERE project_id = 1", String.class));
        assertEquals(expected, jdbc.queryForObject(
                "SELECT asset_type FROM capability_tool_definition WHERE qualified_name = 'orders:read'", String.class));
    }
    private CapabilityDiffItemEntity latest() { return differences.selectOne(Wrappers.<CapabilityDiffItemEntity>lambdaQuery().orderByDesc(CapabilityDiffItemEntity::getId).last("limit 1")); }
    private ToolDefinitionEntity tool() { return tools.selectOne(Wrappers.<ToolDefinitionEntity>lambdaQuery().eq(ToolDefinitionEntity::getQualifiedName, "orders:read")); }
    private Object review(Long id, String action) { return tx.execute(status -> registry.reviewDiffItem("orders", id, new CapabilityReviewRequest(action, "tester", "test"))); }
}

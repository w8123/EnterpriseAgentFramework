package com.enterprise.ai.capability.registry;

import com.enterprise.ai.common.capability.CapabilityInvocationRequest;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.registry.CapabilitySnapshotEntity;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityRegistration;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityReviewRequest;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.capability.internal.CapabilityInvocationPolicyException;
import com.enterprise.ai.capability.internal.CapabilityToolExecutionService;
import com.enterprise.ai.reach.sdk.capability.ReachCapabilityRevision;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilitySyncRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilitySyncResponse;
import com.enterprise.ai.agent.registry.RegistryContracts.HttpApiRegistration;
import com.enterprise.ai.agent.registry.RegistryContracts.HttpApiResponseRegistration;
import com.enterprise.ai.agent.registry.RegistryContracts.InstanceHeartbeatRequest;
import com.enterprise.ai.agent.registry.RegistryContracts.ProjectRegisterRequest;
import com.enterprise.ai.agent.registry.RegistrySecurityService.RegistrySignatureHeaders;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.capability.internal.CapabilityProjectToolsInternalController;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** Reuse the registry's MySQL-mode H2 schema, real MyBatis mappers and READ_COMMITTED transactions. */
class MultiServiceProjectRegistryTest {
    private static final RegistrySignatureHeaders SIGNED = new RegistrySignatureHeaders("rak", "1", "n", "sig");
    private final CapabilityChangePersistenceTest db = new CapabilityChangePersistenceTest();
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void openDatabase() throws Exception {
        db.database();
    }

    @AfterEach
    void closeDatabase() {
        db.closeContext();
    }

    @Test
    void threeServicesShareOneProjectAndRepeatAgainstTheirOwnLatestSnapshot() throws Exception {
        for (String service : List.of("quality-service", "stock", "shipping")) {
            var first = sync(service + "-first", service, List.of(read(service)), List.of(api(service, "mvc:shared")));
            assertEquals("orders", first.projectCode());
            assertEquals(1, first.added());
            assertEquals(1, first.applied());
            assertEquals(1, first.items().size());
            assertEquals(1, first.httpApis().observed());
            assertEquals(0, first.httpApis().removed());
        }
        assertEquals(1L, db.projects.selectCount(null));
        assertEquals(3L, db.tools.selectCount(null));
        assertEquals(3L, db.methodAssetMapper.selectCount(null));
        assertEquals(3L, db.sources.selectCount(null));
        assertEquals(3, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_asset", Integer.class));
        String token = inventoryToken();
        for (String service : List.of("quality-service", "stock", "shipping")) {
            var snapshot = snapshot(service + "-first");
            var payload = json.readTree(snapshot.getPayloadJson());
            assertEquals(service, payload.path("serviceCode").asText());
            assertFalse(payload.at("/capabilities/0/metadata").has("serviceCode"));
            assertEquals("mvc@" + service + ":shared", payload.at("/httpApis/0/sourceKey").asText());
            var asset = db.methodAssets.find("orders:" + service + ".read").orElseThrow();
            assertEquals(snapshot.getId(), db.methodAssets.acceptedRevision(asset).getSnapshotId());
            assertEquals("http://" + service + ".local", db.methodAssets.acceptedDeclaration(asset).baseUrl());
            assertEquals("READY", source(service + ".read").getAvailability());
            assertEquals("DISCOVERED", apiStatus(service));
        }

        var repeat = sync("quality-again", " Quality-Service ", List.of(read("quality-service")),
                List.of(api("quality-service", "mvc@quality-service:shared")));
        assertEquals("quality-service-first", repeat.syncId());
        assertEquals(0, repeat.applied());
        assertEquals(3L, db.snapshots.selectCount(null));
        assertEquals(3L, db.differences.selectCount(null));
        assertEquals(3, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_business_method_revision", Integer.class));
        assertEquals(2, snapshot("quality-service-first").getReportCount());
        assertEquals(1, snapshot("stock-first").getReportCount());
        assertEquals(snapshot("quality-service-first").getId(), db.jdbc.queryForObject(
                "SELECT snapshot_id FROM capability_sync_receipt WHERE sync_id='quality-again'", Long.class));
        assertEquals(token, inventoryToken());
        assertEquals(3, db.jdbc.queryForObject(
                "SELECT COUNT(*) FROM capability_http_api_inventory_member WHERE inventory_token=?", Integer.class, token));
    }

    @Test
    void omittedInventoryUnconfirmsOneServiceAndEmptyInventoryDeletesOnlyItsSources() {
        for (String service : List.of("qa_1", "qax1", "shipping")) {
            sync("initial-" + service, service, List.of(read(service)), List.of(api(service, "mvc:shared")));
        }
        String token = inventoryToken();
        var omitted = sync("without-mvc", "qa_1", List.of(read("qa_1")), null);
        assertFalse(omitted.httpApis().supported());
        assertEquals(0, omitted.httpApis().removed());
        assertEquals("SOURCE_UNCONFIRMED", apiStatus("qa_1"));
        assertEquals("DISCOVERED", apiStatus("qax1"));
        assertEquals("DISCOVERED", apiStatus("shipping"));
        assertEquals(token, inventoryToken());
        assertFalse(db.jdbc.queryForObject("SELECT complete FROM capability_http_api_inventory_state", Boolean.class));
        assertTrue(db.jdbc.queryForObject("SELECT reason FROM capability_http_api_inventory_state", String.class)
                .contains("本次微服务同步未包含 HTTP API 清单"));

        var empty = sync("empty", "qa_1", List.of(), List.of());
        assertEquals(1, empty.items().size());
        assertEquals("orders:qa_1.read", empty.items().get(0).qualifiedName());
        assertEquals("DELETED", empty.items().get(0).changeType());
        assertEquals("SOURCE_MISSING", source("qa_1.read").getAvailability());
        assertEquals(1, empty.httpApis().removed());
        assertEquals("SOURCE_MISSING", apiStatus("qa_1"));
        assertEquals(token, inventoryToken());
        for (String sibling : List.of("qax1", "shipping")) {
            assertEquals("READY", source(sibling + ".read").getAvailability());
            assertEquals(snapshot("initial-" + sibling).getId(), source(sibling + ".read").getSnapshotId());
            assertEquals("DISCOVERED", apiStatus(sibling));
        }
        assertEquals(1, db.jdbc.queryForObject(
                "SELECT COUNT(*) FROM capability_http_api_source_binding WHERE status='REMOVED'", Integer.class));
        assertEquals(1, db.jdbc.queryForObject(
                "SELECT COUNT(*) FROM capability_diff_item WHERE change_type='DELETED'", Integer.class));
    }

    @Test
    void activeAndPendingOwnersRejectCrossServiceDuplicatesBeforeAnyCatalogChanges() {
        sync("quality", "quality", List.of(read("quality"), write("approve")), List.of(api("quality", "mvc:shared")));
        assertDuplicate("quality.read", "quality");
        assertDuplicate("approve", "quality");
        assertEquals(1L, db.snapshots.selectCount(null));
        assertEquals(2L, db.differences.selectCount(null));
        assertEquals(1L, db.methodAssetMapper.selectCount(null));
        assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Integer.class));
        assertEquals("DISCOVERED", apiStatus("quality"));
        assertEquals("PARTIAL", snapshot("quality").getStatus());

        // A historical accepted revision still owns the name when its source state is absent.
        db.jdbc.update("DELETE FROM capability_source_state WHERE qualified_name='orders:quality.read'");
        assertDuplicate("quality.read", "quality");
        assertTrue(sync("other", "stock", List.of(), List.of()).items().isEmpty());
        sync("withdrawn", "quality", List.of(), List.of());
        assertEquals("SOURCE_MISSING", source("quality.read").getAvailability());
        assertDuplicate("quality.read", "quality");
        assertEquals("SOURCE_MISSING", source("approve").getAvailability());
        assertEquals(1, sync("transfer", "stock", List.of(write("approve")), List.of()).added());
        assertEquals(snapshot("transfer").getId(), source("approve").getSnapshotId());
    }

    @Test
    void pendingChangesAndUnacceptedObservationsAreSupersededWithinTheirPartition() {
        sync("quality", "quality", List.of(read("quality"), write("approve")), List.of());
        sync("stock", "stock", List.of(write("reserve")), List.of());
        assertEquals("PARTIAL", snapshot("quality").getStatus());
        assertEquals("PENDING", snapshot("stock").getStatus());
        assertEquals("UNACCEPTED", source("approve").getAvailability());
        assertEquals("PENDING", reviewStatus("approve"));

        sync("quality-next", "quality", List.of(read("quality")), List.of());
        assertEquals("SUPERSEDED", snapshot("quality").getStatus());
        assertEquals("SUPERSEDED", reviewStatus("approve"));
        assertEquals("SOURCE_MISSING", source("approve").getAvailability());
        assertNull(source("approve").getSourceContractHash());
        assertEquals(snapshot("quality-next").getId(), source("approve").getSnapshotId());
        assertEquals("PENDING", snapshot("stock").getStatus());
        assertEquals("PENDING", reviewStatus("reserve"));
        assertEquals("UNACCEPTED", source("reserve").getAvailability());
        assertEquals(snapshot("stock").getId(), source("reserve").getSnapshotId());

        // A pending diff can also reference a snapshot outside the pending/partial query.
        db.jdbc.update("UPDATE capability_snapshot SET status='RESOLVED' WHERE sync_id='stock'");
        sync("shipping", "shipping", List.of(), List.of());
        assertEquals("PENDING", reviewStatus("reserve"));
        sync("stock-next", "stock", List.of(), List.of());
        assertEquals("SUPERSEDED", reviewStatus("reserve"));
        assertEquals("SOURCE_MISSING", source("reserve").getAvailability());
    }

    @Test
    void concurrentFirstReportsCannotChooseBothProjectModes() throws Exception {
        var outcomes = race(() -> tryFirst("single", null), () -> tryFirst("partition", "quality"));
        assertNotEquals(outcomes.get(0), outcomes.get(1));
        var winner = db.snapshots.selectOne(null);
        assertEquals(outcomes.get(0) ? "single" : "partition", winner.getSyncId());
        assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Integer.class));
        assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_log", Integer.class));
        assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_source_binding", Integer.class));
        assertEquals(1L, db.sources.selectCount(null));
    }

    private boolean tryFirst(String id, String partition) {
        try {
            sync(id, partition, List.of(read(id)), List.of(api(id, "mvc:shared")));
            return true;
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("serviceCode"), expected::getMessage);
            return false;
        }
    }

    @Test
    void concurrentRetriesHaveOneObservationAndReturnIdenticalReceipts() throws Exception {
        Callable<CapabilitySyncResponse> attempt = () -> sync("same", "quality",
                List.of(read("quality")), List.of(api("quality", "mvc:shared")));
        var responses = race(attempt, attempt);
        assertEquals(json.valueToTree(responses.get(0)), json.valueToTree(responses.get(1)));
        assertEquals(1, responses.get(0).applied());
        assertEquals(1, db.snapshots.selectOne(null).getReportCount());
        assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Integer.class));
        assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_log", Integer.class));
        assertEquals(1L, db.differences.selectCount(null));
    }

    private static <T> List<T> race(Callable<T> first, Callable<T> second) throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var gate = new CyclicBarrier(2);
        try {
            var left = pool.submit(() -> { gate.await(10, TimeUnit.SECONDS); return first.call(); });
            var right = pool.submit(() -> { gate.await(10, TimeUnit.SECONDS); return second.call(); });
            return List.of(left.get(15, TimeUnit.SECONDS), right.get(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void singleServiceAndPartitionedInventoriesCannotBeMixedEvenWhenEmpty() {
        sync("one", null, List.of(), List.of());
        assertEquals("one", sync("blank", " ", List.of(), List.of()).syncId());
        assertThrows(IllegalArgumentException.class, () -> sync("other", "stock", List.of(), List.of()));
        assertEquals(1L, db.snapshots.selectCount(null));
    }

    @Test
    void unpartitionedSyncCannotChangeAnyPartitionOrClaimItsMethods() {
        sync("one", " Quality ", List.of(read("quality")), List.of(api("quality", "mvc:shared")));
        sync("two", "stock", List.of(read("stock")), List.of(api("stock", "mvc:shared")));
        assertEquals("quality", snapshot("one").getServiceCode());
        assertThrows(IllegalArgumentException.class, () -> sync("bad", null, List.of(read("quality")), List.of()));
        assertThrows(IllegalArgumentException.class, () -> sync("bad", "", List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> sync("one", "stock", List.of(), List.of()));
        assertEquals(2, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Integer.class));
        assertEquals(2L, db.snapshots.selectCount(null));
        assertEquals(snapshot("one").getId(), source("quality.read").getSnapshotId());
        assertEquals(snapshot("two").getId(), source("stock.read").getSnapshotId());
        assertEquals("DISCOVERED", apiStatus("quality"));
        assertEquals("DISCOVERED", apiStatus("stock"));
    }

    @Test
    void retryReturnsOriginalReceiptWithoutRefreshingAnOlderMethodOrHttpInventory() {
        var methods = List.of(read("quality"));
        var apis = List.of(api("quality", "mvc:shared"));
        var first = sync("one", "quality", methods, apis);
        assertEquals(first.applied(), sync("one", "quality", methods, apis).applied());
        assertEquals(1, snapshot("one").getReportCount());
        var alias = sync("alias", "quality", methods, apis);
        assertEquals(0, alias.applied());
        assertEquals("one", alias.syncId());
        assertEquals(2, snapshot("one").getReportCount());
        var withdrawal = sync("two", "quality", List.of(), List.of());
        assertEquals(1, withdrawal.httpApis().removed());
        assertEquals(first.httpApis(), sync("one", "quality", methods, apis).httpApis());
        assertEquals(alias.httpApis(), sync("alias", "quality", methods, apis).httpApis());
        assertEquals(2, snapshot("one").getReportCount());
        assertEquals("SOURCE_MISSING", source("quality.read").getAvailability());
        assertEquals("SOURCE_MISSING", apiStatus("quality"));
        assertEquals("three", sync("three", "quality", methods, apis).syncId());
        assertEquals(withdrawal.httpApis(), sync("two", "quality", List.of(), List.of()).httpApis());
        assertEquals("READY", source("quality.read").getAvailability());
        assertEquals("DISCOVERED", apiStatus("quality"));
    }

    @Test
    void acceptedOwnerControlsTheInvocationEvenWhenASiblingAdvertisesTheSameMethodAndRevision() {
        String endpoint = ReachCapabilityRevision.endpoint("lookup", "v1");
        var method = new CapabilityRegistration("lookup", "Lookup", "Lookup", "POST", "https://accepted.test", "",
                endpoint, null, null, "READ_ONLY", true, List.of(),
                Map.of("assetType", "BUSINESS_METHOD", "implementationRevision", "v1"));
        sync("first", "quality", List.of(method), List.of());
        heartbeat("quality-1", "quality", "v1");
        heartbeat("stock-1", "stock", "v1");
        assertThrows(IllegalArgumentException.class, () -> sync("rejected", "stock", List.of(method), List.of()));
        var catalog = new BusinessMethodCatalogService(db.methodAssetMapper, db.methodAssets, db.projects, db.lifecycle);
        var security = new RegistrySecurityService(db.credentials, json);
        db.tx.execute(status -> security.savePrimaryCredential(db.projects.selectOne(null).getId(),
                "orders", "demo", "test-only"));
        var sent = new java.util.ArrayList<String>();
        var execution = new CapabilityToolExecutionService(catalog, invocation -> {
            sent.add(invocation.url());
            return Map.of("statusCode", 200, "body", Map.of("success", true));
        }, security, db.guard);
        execution.setProjectInstanceMapper(db.instances);
        execution.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", Map.of()));
        assertEquals(List.of("https://quality-1.test" + endpoint), sent);

        heartbeat("quality-1", "quality", "v2");
        assertEquals("BUSINESS_METHOD_INSTANCE_OFFLINE", assertThrows(CapabilityInvocationPolicyException.class,
                () -> execution.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", Map.of()))).code());
        db.tx.executeWithoutResult(status -> db.registry.offline("orders", "quality-1", SIGNED));
        assertThrows(CapabilityInvocationPolicyException.class, () -> execution.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", Map.of())));
        assertEquals(1, sent.size(), "neither a sibling nor the stored fallback may take over");
        heartbeat("quality-2", "quality", "v1");
        execution.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", Map.of()));
        assertEquals("https://quality-2.test" + endpoint, sent.get(1));

        // After an approved removal, an identical contract may move to a different service.
        var oldRevision = catalog.find("orders:lookup").orElseThrow().revision().getId();
        sync("remove", "quality", List.of(), List.of());
        var removalId = source("lookup").getDiffItemId();
        db.tx.execute(status -> db.registry.reviewDiffItem("orders", removalId,
                new CapabilityReviewRequest("APPLY", "reviewer", "retired")));
        sync("transfer", "stock", List.of(method), List.of());
        var transferred = catalog.find("orders:lookup").orElseThrow();
        assertNotEquals(oldRevision, transferred.revision().getId());
        assertEquals("stock", transferred.serviceCode());
        execution.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", Map.of()));
        assertEquals("https://stock-1.test" + endpoint, sent.get(2));
    }

    private void heartbeat(String id, String service, String revision) {
        var metadata = new LinkedHashMap<String, Object>();
        if (service != null) metadata.put("serviceCode", service);
        metadata.put("methodRevisions", Map.of("lookup", revision));
        var beat = new InstanceHeartbeatRequest(id, "https://" + id + ".test", "host", 8080, "1", "1", metadata);
        db.tx.execute(status -> db.registry.heartbeat("orders", beat, SIGNED));
    }

    @Test
    void reviewAcceptsTheStoredRootAndInheritedPathsOnBothNewAndChangedWrites() {
        db.jdbc.update("UPDATE capability_scan_project SET context_path='/main'");
        for (String version : List.of("one", "two")) {
            sync(version, "quality", List.of(writeWithPath("root", "", version),
                    writeWithPath("inherit", null, version)), List.of());
            for (String name : List.of("root", "inherit")) {
                var item = db.differences.selectById(source(name).getDiffItemId());
                assertEquals("PENDING", item.getReviewStatus());
                assertEquals("one".equals(version) ? "ADDED" : "CHANGED", item.getChangeType());
                db.tx.execute(status -> db.registry.reviewDiffItem("orders", item.getId(),
                        new CapabilityReviewRequest("APPLY", "reviewer", "reviewed")));
                var asset = db.methodAssets.find("orders:" + name).orElseThrow();
                var declaration = db.methodAssets.acceptedDeclaration(asset);
                assertEquals("root".equals(name) ? null : "/main", declaration.contextPath());
                assertEquals("/" + version, declaration.endpointPath());
                assertEquals("READY", source(name).getAvailability());
            }
        }
    }

    private CapabilityRegistration writeWithPath(String name, String path, String version) {
        return new CapabilityRegistration(name, name, name, "POST", "https://quality.test", path,
                "/" + version, null, null, "WRITE", true, List.of(), Map.of("assetType", "BUSINESS_METHOD"));
    }

    @Test
    void explicitRootOverridesProjectContextButAnAbsentContextInheritsIt() {
        var project = db.projects.selectOne(null);
        project.setContextPath("/main");
        db.projects.updateById(project);
        sync("root", "quality", List.of(withContext("root", ""), withContext("inherit", null)), List.of());
        sync("child", "stock", List.of(withContext("child", "/stock")), List.of());
        assertNull(db.methodAssets.acceptedDeclaration(db.methodAssets.find("orders:root").orElseThrow()).contextPath());
        assertEquals("/main", db.methodAssets.acceptedDeclaration(db.methodAssets.find("orders:inherit").orElseThrow()).contextPath());
        assertEquals("/stock", db.methodAssets.acceptedDeclaration(db.methodAssets.find("orders:child").orElseThrow()).contextPath());
    }

    private CapabilityRegistration withContext(String name, String path) {
        return new CapabilityRegistration(name, name, name, "POST", "https://example.test", path,
                "/reachai/capabilities/" + name + "/invoke", null, null, "READ_ONLY", true, List.of(),
                Map.of("assetType", "BUSINESS_METHOD"));
    }

    @Test
    void subServiceStartupPreservesProjectMetadataAndRegistersDistinctHeartbeats() {
        db.jdbc.update("""
                UPDATE capability_scan_project SET name='Order platform', project_kind='REGISTERED',
                sdk_registration_status='REGISTERED', sdk_partitioned=TRUE, environment='dev', visibility='PRIVATE', owner='team',
                base_url='https://orders.local', context_path='/main', update_time='2025-01-01 12:00:00'""");
        var original = db.projects.selectOne(null);
        for (String service : List.of("quality", "stock", "shipping")) {
            var registered = db.tx.execute(status -> db.registry.registerProject(registration(service), null, SIGNED));
            assertEquals(original.getId(), registered.projectId());
            assertEquals("Order platform", registered.name());
            assertEquals(original, db.projects.selectOne(null), "registration must also leave update_time unchanged");
        }
        verify(db.registrySecurity, times(3)).verifyRequired("orders", SIGNED);
        verify(db.registrySecurity, times(3)).embedPolicyDiffers("orders", "rak", List.of(), List.of(), null);
        verify(db.registrySecurity, org.mockito.Mockito.never()).updateEmbedPolicy("orders", "rak", List.of(), List.of(), null);
        for (String service : List.of("quality", "stock", "shipping")) {
            var heartbeat = new InstanceHeartbeatRequest(service + ":host:1", "http://" + service + ".local",
                    "host", 8080, "1", "1", Map.of("serviceCode", service, "contextPath", "/" + service));
            db.tx.execute(status -> db.registry.heartbeat("orders", heartbeat, SIGNED));
        }
        var online = db.registry.listInstances("orders", true);
        assertEquals(3, online.size());
        assertEquals(Set.of("quality", "stock", "shipping"), online.stream()
                .map(instance -> ServicePartitionSupport.instanceServiceCode(instance.getMetadataJson()))
                .collect(Collectors.toSet()));
        assertEquals(1L, db.projects.selectCount(null));
    }

    @Test
    void registrationHeartbeatAndInventoryUseTheSameLockedModeBeforeAnySourceExists() throws Exception {
        var attempts = race(() -> registerMode("quality", true), () -> registerMode("single", false));
        assertEquals(1L, attempts.stream().filter(Boolean::booleanValue).count());
        var saved = db.projects.selectOne(null);
        assertEquals(attempts.get(0), saved.getSdkPartitioned());
        String wrongService = saved.getSdkPartitioned() ? null : "quality";
        assertThrows(IllegalArgumentException.class, () -> heartbeat("wrong", wrongService, "v1"));
        assertThrows(IllegalArgumentException.class, () -> sync("wrong", wrongService, List.of(), List.of()));
        assertEquals(saved, db.projects.selectOne(null));
        assertTrue(db.registry.listInstances("orders", true).isEmpty());
        assertEquals(0L, db.snapshots.selectCount(null));
        assertEquals(0, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_sync_receipt", Integer.class));
    }

    private boolean registerMode(String name, boolean partitioned) {
        var request = registration(name, "dev", partitioned);
        try {
            db.tx.execute(status -> db.registry.registerProject(request, null, SIGNED));
            return true;
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("serviceCode"), expected::getMessage);
            return false;
        }
    }

    @Test
    void concurrentFirstHeartbeatsFromDifferentServicesCannotClaimTheSameInstance() throws Exception {
        var attempts = race(() -> claimInstance("quality"), () -> claimInstance("stock"));
        assertEquals(1L, attempts.stream().filter(Boolean::booleanValue).count());
        var winner = attempts.get(0) ? "quality" : "stock";
        var instance = db.instances.selectOne(null);
        assertEquals(winner, ServicePartitionSupport.instanceServiceCode(instance.getMetadataJson()));
        assertEquals(winner, json.readTree(instance.getMetadataJson()).at("/methodRevisions/lookup").textValue());
    }

    private boolean claimInstance(String service) {
        try {
            heartbeat("worker", service, service);
            return true;
        } catch (IllegalArgumentException rejected) {
            assertTrue(rejected.getMessage().contains("instanceId"), rejected::getMessage);
            return false;
        }
    }

    @Test
    void heartbeatFixesModeAndAnInstanceCannotBeReassignedAcrossServices() {
        db.jdbc.update("UPDATE capability_scan_project SET environment='dev'");
        heartbeat("first", "quality", "v1");
        assertFalse(registerMode("other", false));
        assertThrows(IllegalArgumentException.class, () -> heartbeat("first", "stock", "v2"));
        assertThrows(IllegalArgumentException.class, () -> heartbeat("other", null, "v1"));
        var online = db.registry.listInstances("orders", true);
        assertEquals(1, online.size());
        assertEquals("quality", ServicePartitionSupport.instanceServiceCode(online.get(0).getMetadataJson()));
    }

    @Test
    void conflictingRegistrationCannotMoveAcceptedHttpSourcesOrTheirReceiptsAcrossEnvironments() {
        db.jdbc.update("UPDATE capability_scan_project SET environment='dev', sdk_registration_status='REGISTERED'");
        var response = new HttpApiResponseRegistration("200", json.createObjectNode().put("type", "object"),
                List.of("application/json"));
        var api = new HttpApiRegistration("mvc:shared", "mvc:Controller#list()", "GET", "/quality", "/list",
                List.of(), List.of(), List.of(), List.of(), null, List.of(response), "UNKNOWN", List.of(), List.of(), "READ_ONLY", List.of());
        var initial = sync("first", "quality", List.of(), List.of(api));
        Long id = db.jdbc.queryForObject("SELECT asset_id FROM capability_http_api_source_binding", Long.class);
        String revision = db.httpApiCatalog.detail(id).summary().sourceSetRevision();
        db.tx.execute(status -> db.httpApiCatalog.accept(id, revision, "tester"));
        var project = db.projects.selectOne(null);
        assertEquals(1, db.httpApiCatalog.readyStarterTools(project).size());
        assertThrows(IllegalArgumentException.class, () -> db.tx.execute(status ->
                db.registry.registerProject(registration("stock", "default", true), null, SIGNED)));
        assertFalse(registerMode("wrong", false));
        assertEquals(project, db.projects.selectOne(null));
        var sibling = db.tx.execute(status -> db.registry.registerProject(registration("stock", " DEV ", true), null, SIGNED));
        assertEquals("dev", sibling.environment());
        assertEquals(initial, sync("first", "quality", List.of(), List.of(api)));
        assertEquals(initial.syncId(), sync("next", "quality", List.of(), List.of(api)).syncId());
        assertEquals(1, db.httpApiCatalog.readyStarterTools(db.projects.selectOne(null)).size());
        assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM capability_http_api_asset", Integer.class));
        assertEquals(1L, db.snapshots.selectCount(null));
    }

    @Test
    void firstSubServiceInitializesOnlyAnUnsetProjectEndpoint() {
        db.jdbc.update("UPDATE capability_scan_project SET base_url='', context_path='/old', name=''");
        db.tx.execute(status -> db.registry.registerProject(registration("quality"), null, SIGNED));
        db.tx.execute(status -> db.registry.registerProject(registration("stock"), null, SIGNED));
        var saved = db.projects.selectOne(null);
        assertEquals("quality", saved.getName());
        assertEquals("http://quality.local", saved.getBaseUrl());
        assertEquals("/quality", saved.getContextPath());
    }

    @Test
    void rejectsInvalidIncomingPartitionsAndMalformedInstanceMetadata() {
        for (String invalid : List.of("-bad", "bad/code", "a".repeat(65))) {
            assertThrows(IllegalArgumentException.class, () -> sync("bad", invalid, List.of(), List.of()));
            assertThrows(IllegalArgumentException.class, () ->
                    db.tx.execute(status -> db.registry.registerProject(registration(invalid), null, SIGNED)));
        }
        assertEquals(0L, db.snapshots.selectCount(null));
        assertThrows(IllegalArgumentException.class, () -> ServicePartitionSupport.fromMetadataMap(Map.of("serviceCode", 123)));
        assertEquals("a_b.c-d", ServicePartitionSupport.fromMetadataMap(Map.of("serviceCode", " A_B.C-D ")));
        assertThrows(IllegalArgumentException.class, () -> ServicePartitionSupport.instanceServiceCode("{"));
        assertThrows(IllegalArgumentException.class, () -> ServicePartitionSupport.instanceServiceCode("{\"serviceCode\":\"/bad\"}"));
        assertThrows(IllegalArgumentException.class, () -> ServicePartitionSupport.instanceServiceCode("{\"serviceCode\":3}"));
        assertTrue(ServicePartitionSupport.tryExtractContextPath("{\"contextPath\":null}").isEmpty());
        assertEquals("", ServicePartitionSupport.tryExtractContextPath("{\"contextPath\":\"\"}").orElseThrow());
    }

    @Test
    void projectToolsRequireCurrentAcceptedSourcesRegardlessOfEnabledProjectionRows() {
        var controller = new CapabilityProjectToolsInternalController(db.projects,
                new BusinessMethodCatalogService(db.methodAssetMapper, db.methodAssets, db.projects, db.lifecycle),
                db.httpApiCatalog, json);
        var methods = List.of(read("quality"));
        var response = new HttpApiResponseRegistration("200", json.createObjectNode().put("type", "object"),
                List.of("application/json"));
        var api = new HttpApiRegistration("mvc:shared", "mvc:Controller#list()", "GET", "/quality", "/list",
                List.of(), List.of(), List.of(), List.of(), null, List.of(response), "UNKNOWN", List.of(), List.of(), "READ_ONLY", List.of());
        sync("discover", "quality", methods, List.of(api));
        var project = db.projects.selectOne(null);
        var method = db.methodAssets.find("orders:quality.read").orElseThrow();
        var tool = db.tools.selectOne(null);
        assertTrue(tool.getEnabled());
        tool.setTitle("Obsolete projection");
        db.tools.updateById(tool);
        var discovered = json.valueToTree(controller.listProjectTools(project.getId()).getBody());
        assertEquals(1, discovered.size());
        assertEquals("orders:quality.read", discovered.at("/0/qualifiedName").asText());
        assertEquals("BUSINESS_METHOD", discovered.at("/0/assetType").asText());
        assertEquals(method.getAcceptedRevisionId().longValue(), discovered.at("/0/acceptedRevisionId").asLong());
        assertEquals("Read", discovered.at("/0/title").asText());
        assertEquals("sdk", discovered.at("/0/source").asText());

        Long id = db.jdbc.queryForObject("SELECT asset_id FROM capability_http_api_source_binding", Long.class);
        String revision = db.httpApiCatalog.detail(id).summary().sourceSetRevision();
        var accepted = db.tx.execute(status -> db.httpApiCatalog.accept(id, revision, "tester"));
        assertTrue(com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService.hasConfirmedStarterMvcSource(accepted));
        assertNull(com.enterprise.ai.common.capability.HttpApiRequestPolicy.unsupportedReason(accepted.acceptedContract()));
        var available = json.valueToTree(controller.listProjectTools(project.getId()).getBody());
        assertEquals(2, available.size());
        assertEquals("HTTP_API", available.at("/1/assetType").asText());
        assertEquals("GET /quality/list", available.at("/1/title").asText());
        assertEquals(method.getInvocationName(), available.at("/0/name").asText());
        assertEquals("BUSINESS_METHOD", available.at("/0/assetType").asText());
        assertEquals("Read", available.at("/0/title").asText());
        assertFalse(available.at("/1/name").asText().isBlank());
        assertEquals("STARTER_MVC", available.at("/1/source").asText());
        assertEquals("GET", available.at("/1/httpMethod").asText());
        assertEquals("/quality/list", available.at("/1/endpointPath").asText());
        for (var asset : available) {
            assertFalse(asset.has("keySlug"));
            assertFalse(asset.has("displayName"));
            assertFalse(asset.has("capabilityType"));
        }
        assertEquals(accepted.summary().qualifiedName(), available.at("/1/qualifiedName").asText());
        assertEquals(accepted.summary().acceptedContractHash(), available.at("/1/contractHash").asText());
        assertEquals("READ_ONLY", available.at("/1/sideEffect").asText());

        sync("drift", "quality", List.of(write("quality.read")), null);
        assertEquals("CONTRACT_DRIFT", source("quality.read").getAvailability());
        assertEquals(List.of(), controller.listProjectTools(project.getId()).getBody());
        sync("withdraw", "quality", List.of(), List.of());
        assertTrue(db.tools.selectOne(null).getEnabled());
        assertEquals("SOURCE_MISSING", source("quality.read").getAvailability());
        assertEquals(List.of(), controller.listProjectTools(project.getId()).getBody());
    }

    private void assertDuplicate(String methodName, String owner) {
        var error = assertThrows(IllegalArgumentException.class, () -> sync("collision", "stock",
                List.of(read("available"), write(methodName)), List.of(api("stock", "mvc:shared"))));
        assertEquals("同一项目下不同微服务不能声明重名业务方法: " + methodName + "（已归属服务 " + owner + "）", error.getMessage());
        assertTrue(db.methodAssets.find("orders:available.read").isEmpty());
    }

    private ProjectRegisterRequest registration(String service) {
        return registration(service, "dev", true);
    }

    private ProjectRegisterRequest registration(String service, String environment, boolean partitioned) {
        return new ProjectRegisterRequest("orders", service, environment, " ", "PRIVATE",
                "http://" + service + ".local", "/" + service, List.of(), List.of(), null,
                partitioned ? Map.of("serviceCode", service) : Map.of());
    }

    private CapabilitySyncResponse sync(String id, String service, List<CapabilityRegistration> methods,
                                        List<HttpApiRegistration> apis) {
        var request = new CapabilitySyncRequest(id, "SDK", service, methods, apis);
        return db.tx.execute(status -> db.registry.syncFromProject("orders", request, SIGNED));
    }

    private CapabilityRegistration read(String service) {
        return new CapabilityRegistration(service + ".read", "Read", "Read", "GET",
                "http://" + service.replace('_', '-') + ".local", "/" + service, "/read",
                null, null, "READ_ONLY", true, List.of(), Map.of("assetType", "BUSINESS_METHOD"));
    }

    private CapabilityRegistration write(String name) {
        return new CapabilityRegistration(name, name, name, "POST", "http://orders.local", null,
                "/" + name, null, null, "WRITE", true, List.of(), Map.of("assetType", "BUSINESS_METHOD"));
    }

    private HttpApiRegistration api(String service, String key) {
        return new HttpApiRegistration(key, "mvc:Controller#list()", "GET", "/" + service, "/list",
                List.of(), List.of(), List.of(), List.of(), null, List.of(), "UNKNOWN", List.of(), List.of(), "READ_ONLY", List.of());
    }

    private CapabilitySnapshotEntity snapshot(String id) {
        return db.snapshots.selectOne(Wrappers.<CapabilitySnapshotEntity>lambdaQuery().eq(CapabilitySnapshotEntity::getSyncId, id));
    }

    private CapabilitySourceStateEntity source(String name) {
        return db.lifecycle.sourceState("orders:" + name);
    }

    private String reviewStatus(String name) {
        return db.differences.selectById(source(name).getDiffItemId()).getReviewStatus();
    }

    private String inventoryToken() {
        return db.jdbc.queryForObject("SELECT inventory_token FROM capability_http_api_inventory_state", String.class);
    }

    private String apiStatus(String service) {
        Long id = db.jdbc.queryForObject("""
                SELECT asset_id FROM capability_http_api_source_binding
                WHERE source_kind='STARTER_MVC' AND source_key=?""", Long.class, "mvc@" + service + ":shared");
        return db.httpApiCatalog.detail(id).summary().sourceStatus();
    }
}

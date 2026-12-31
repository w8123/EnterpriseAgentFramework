package com.enterprise.ai.capability.catalog.scan;

import com.enterprise.ai.capability.catalog.httpapi.HttpApiSourceKind;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectBlockers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectToolEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectToolMapper;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiAssetMapper;
import com.enterprise.ai.capability.catalog.scan.openapi.OpenApiHttpApiInventoryExtractor;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import com.enterprise.ai.agent.registry.CapabilitySyncLogMapper;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistryCredentialMapper;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CapabilityScanProjectCatalogServiceTest {

    private final ScanProjectMapper scanProjectMapper = mock(ScanProjectMapper.class);
    private final ScanProjectToolMapper scanProjectToolMapper = mock(ScanProjectToolMapper.class);
    private final HttpApiAssetMapper apiAssets = mock(HttpApiAssetMapper.class);
    private final RegistryCredentialMapper registryCredentialMapper = mock(RegistryCredentialMapper.class);
    private final RegistrySecurityService registrySecurityService = mock(RegistrySecurityService.class);
    private final CapabilityScanProjectBlockerService scanProjectBlockerService =
            mock(CapabilityScanProjectBlockerService.class);
    private final OpenApiHttpApiInventoryExtractor scannerClient = mock(OpenApiHttpApiInventoryExtractor.class);
    private final ProjectInstanceMapper projectInstanceMapper = mock(ProjectInstanceMapper.class);
    private final CapabilitySyncLogMapper syncLogMapper = mock(CapabilitySyncLogMapper.class);
    private final ScannerHttpApiIntakeService scannerHttpApiIntake = mock(ScannerHttpApiIntakeService.class);
    private final CapabilityScanProjectCatalogService service =
            new CapabilityScanProjectCatalogService(
                    scanProjectMapper,
                    scanProjectToolMapper,
                    registryCredentialMapper,
                    mock(com.enterprise.ai.agent.registry.RegistryEnrollmentService.class),
                    registrySecurityService,
                    scanProjectBlockerService,
                    apiAssets,
                    scannerClient,
                    scannerHttpApiIntake,
                    new CapabilityScanProjectReadinessService(projectInstanceMapper,
                            registrySecurityService, new ObjectMapper(), syncLogMapper));

    {
        var revisions = mock(CapabilityScanRevisionService.class);
        when(revisions.revision(any())).thenReturn("unchanged-test-generation");
        when(scanProjectMapper.selectOpenapiDocument(any())).thenReturn("openapi: 3.0.3");
        service.setScanTransactions(new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
            protected Object doGetTransaction() { return new Object(); }
            protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) { }
            protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) { }
            protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) { }
        }, revisions);
    }

    @Test
    void listsScanProjectsByRecentUpdate() {
        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(7L);
        project.setName("Orders");
        when(scanProjectMapper.selectList(any())).thenReturn(List.of(project));

        List<ScanProjectEntity> result = service.list(null, null, null, null);

        assertEquals(List.of(project), result);
        verify(scanProjectMapper).selectList(any());
    }

    @Test
    void sdkAccessCheckSurfacesComputedManualSyncCallbackTarget() {
        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(7L);
        project.setProjectCode("orders");
        project.setBaseUrl("http://localhost:8080/");
        project.setContextPath("/orders-api");
        project.setAiCodingAccessEnabled(true);
        project.setAiCodingAccessKey("aic_demo");
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setProjectCode("orders");
        credential.setStatus("ACTIVE");
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        when(registrySecurityService.findPrimaryActiveCredential(any())).thenReturn(java.util.Optional.of(credential));
        when(projectInstanceMapper.selectOne(any())).thenReturn(null);

        CapabilityScanProjectReadinessService.SdkAccessCheckResponse response = service.sdkAccessCheck(7L);

        CapabilityScanProjectReadinessService.SdkAccessCheckItem callback = response.checks().stream()
                .filter(check -> "SDK_SYNC_CALLBACK".equals(check.key()))
                .findFirst()
                .orElseThrow();
        assertEquals("http://localhost:8080/orders-api/reachai/registry/capabilities/sync", callback.evidence());
        assertEquals("WARN", callback.status());
        assertTrue(callback.message().contains("CONFIGURED_NOT_PROBED"));
        assertTrue(callback.message().contains("回环地址"));
        verify(projectInstanceMapper, org.mockito.Mockito.times(1)).selectOne(any());
        assertEquals("FAIL", response.readiness().stream()
                .filter(item -> "RUNTIME_READY".equals(item.key()))
                .findFirst()
                .orElseThrow()
                .status());
        assertEquals("PENDING", response.readiness().stream()
                .filter(item -> "SDK_CALLBACK_READY".equals(item.key()))
                .findFirst()
                .orElseThrow()
                .status());
        assertEquals("PENDING", response.readiness().stream()
                .filter(item -> "CODE_READY".equals(item.key()))
                .findFirst()
                .orElseThrow()
                .status());
    }

    @Test
    void readinessFactsAndRuntimeReadyRequireOnlineStatusWithFreshHeartbeat() {
        ScanProjectEntity project = seededProject();
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        when(registrySecurityService.findPrimaryActiveCredential(any())).thenReturn(java.util.Optional.of(activeCredential()));

        ProjectInstanceEntity csharp = instance("ONLINE", LocalDateTime.now().minusMinutes(1));
        csharp.setMetadataJson("{\"sdkLanguage\":\"csharp\"}");
        when(projectInstanceMapper.selectList(any())).thenReturn(List.of(csharp));
        Map<String, Object> onlineFacts = service.readinessFacts(7L);
        assertEquals(true, onlineFacts.get("online"));
        assertEquals("csharp", onlineFacts.get("sdkLanguage"));
        assertEquals(1, onlineFacts.get("onlineInstanceCount"));
        assertEquals("PASS", service.sdkAccessCheck(7L).overallStatus());
        assertEquals("PASS", runtimeReady(service.sdkAccessCheck(7L)));

        when(projectInstanceMapper.selectList(any())).thenReturn(List.of());
        when(projectInstanceMapper.selectOne(any())).thenReturn(instance("ONLINE", LocalDateTime.now().minusMinutes(10)));
        assertEquals(false, service.readinessFacts(7L).get("online"));
        assertEquals("WARN", runtimeReady(service.sdkAccessCheck(7L)));

        when(projectInstanceMapper.selectOne(any())).thenReturn(instance("OFFLINE", LocalDateTime.now().minusMinutes(1)));
        assertEquals(false, service.readinessFacts(7L).get("online"));
        assertEquals("WARN", runtimeReady(service.sdkAccessCheck(7L)));

        when(projectInstanceMapper.selectOne(any())).thenReturn(instance("DISABLED", LocalDateTime.now().minusMinutes(1)));
        assertEquals(false, service.readinessFacts(7L).get("online"));
        assertEquals("WARN", runtimeReady(service.sdkAccessCheck(7L)));

        when(projectInstanceMapper.selectOne(any())).thenReturn(null);
        assertEquals(false, service.readinessFacts(7L).get("online"));
        assertEquals("FAIL", runtimeReady(service.sdkAccessCheck(7L)));
    }

    private ScanProjectEntity seededProject() {
        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(7L);
        project.setProjectCode("orders");
        project.setBaseUrl("http://localhost:8080/");
        project.setContextPath("/orders-api");
        project.setAiCodingAccessEnabled(true);
        project.setAiCodingAccessKey("aic_demo");
        return project;
    }

    private RegistryCredentialEntity activeCredential() {
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setProjectCode("orders");
        credential.setStatus("ACTIVE");
        return credential;
    }

    private ProjectInstanceEntity instance(String status, LocalDateTime heartbeatAt) {
        ProjectInstanceEntity entity = new ProjectInstanceEntity();
        entity.setInstanceId("inst-1");
        entity.setStatus(status);
        entity.setLastHeartbeatAt(heartbeatAt);
        return entity;
    }

    private String runtimeReady(CapabilityScanProjectReadinessService.SdkAccessCheckResponse response) {
        return response.readiness().stream()
                .filter(item -> "RUNTIME_READY".equals(item.key()))
                .findFirst()
                .orElseThrow()
                .status();
    }

    @Test
    void createsScanProjectWithCatalogDefaults() {
        AtomicReference<ScanProjectEntity> inserted = new AtomicReference<>();
        when(scanProjectMapper.selectOne(any())).thenReturn(null);
        when(scanProjectMapper.insert(any())).thenAnswer(invocation -> {
            ScanProjectEntity entity = invocation.getArgument(0);
            entity.setId(9L);
            inserted.set(entity);
            return 1;
        });

        ScanProjectEntity result = service.create(new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                " Orders API ",
                "",
                "",
                "",
                "Team A",
                "",
                "https:api.example.com",
                "v1",
                " spec.yaml ",
                "openapi: 3.0.3"
        , null, null));

        assertEquals(9L, result.getId());
        assertEquals("Orders API", inserted.get().getName());
        assertEquals("orders-api", inserted.get().getProjectCode());
        assertEquals("SCAN", inserted.get().getProjectKind());
        assertEquals("default", inserted.get().getEnvironment());
        assertEquals("Team A", inserted.get().getOwner());
        assertEquals("PRIVATE", inserted.get().getVisibility());
        assertEquals("https://api.example.com", inserted.get().getBaseUrl());
        assertEquals("/v1", inserted.get().getContextPath());
        assertEquals("spec.yaml", inserted.get().getSpecFile());
        assertEquals("openapi: 3.0.3", inserted.get().getOpenapiDocument());
        assertEquals(64, inserted.get().getOpenapiDocumentSha256().length());
        assertEquals("created", inserted.get().getStatus());
        assertNotNull(inserted.get().getAiCodingAccessKey());
        assertFalse(inserted.get().getAiCodingAccessKey().isBlank());
        assertEquals(true, inserted.get().getAiCodingAccessEnabled());
    }

    @Test
    void businessPageAddressCanBeSavedPreservedAndCleared() {
        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(9L);
        project.setProjectCode("orders");
        when(scanProjectMapper.selectByIdForUpdate(9L)).thenReturn(project);
        when(scanProjectMapper.selectOne(any())).thenReturn(null);

        service.update(9L, new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "Orders", "orders", "REGISTERED", "prod", null, "PRIVATE", "https://api.example.com", "", null, null,
                " https://erp.example.com/#/home ", null));
        assertEquals("https://erp.example.com/#/home", project.getBusinessPageUrl());
        service.update(9L, new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "Orders", "orders", "REGISTERED", "prod", null, "PRIVATE", "https://api.example.com", "", null, null, null, null));
        assertEquals("https://erp.example.com/#/home", project.getBusinessPageUrl());
        service.update(9L, new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "Orders", "orders", "REGISTERED", "prod", null, "PRIVATE", "https://api.example.com", "", null, null, "", null));
        assertEquals("", project.getBusinessPageUrl());
    }

    @Test
    void rejectsUnsafeBusinessPageAddress() {
        for (String url : List.of("javascript:alert(1)", "https://user:pass@example.com/", "https://")) {
            assertThrows(IllegalArgumentException.class, () -> service.create(
                    new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                            "Orders", "orders", "REGISTERED", "prod", null, "PRIVATE", "https://api.example.com", "", null, null, url, null)));
        }
    }

    @Test
    void projectBackgroundCanBeSavedTrimmedPreservedAndCleared() {
        AtomicReference<ScanProjectEntity> inserted = new AtomicReference<>();
        when(scanProjectMapper.selectOne(any())).thenReturn(null);
        when(scanProjectMapper.insert(any())).thenAnswer(invocation -> {
            ScanProjectEntity entity = invocation.getArgument(0);
            entity.setId(9L);
            inserted.set(entity);
            return 1;
        });

        String markdown = """
                # 芋道 ERP 订单与仓储系统

                - **核心域**：销售订单（SO）、采购入库（PO）、库存调拨
                - **鉴权说明**：采用 JWT / OAuth2 Bearer 机制，api_key: header，密码与密钥由平台凭据中心托管
                - **帮助入口**：[内部手册](https://erp.example.com:8443?contact=ops@example.com)
                """;
        ScanProjectEntity created = service.create(new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "Orders", "orders", "REGISTERED", "prod", "订单团队", "PROJECT",
                "https://api.example.com", "/api", null, null, "https://erp.example.com/",
                "  \n" + markdown + "  \u3000"));

        assertEquals(markdown.strip(), created.getProjectBackground());
        assertEquals(markdown.strip(), inserted.get().getProjectBackground());

        when(scanProjectMapper.selectByIdForUpdate(9L)).thenReturn(created);
        // An omitted background must survive both absent and explicit business page URLs.
        service.update(9L, new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "Orders", "orders", "REGISTERED", "prod", "订单团队", "PROJECT",
                "https://api.example.com", "/api", null, null, null, null));
        assertEquals(markdown.strip(), created.getProjectBackground());

        service.update(9L, new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "Orders", "orders", "REGISTERED", "prod", "订单团队", "PROJECT",
                "https://api.example.com", "/api", null, null, "https://erp.example.com/", null));
        assertEquals(markdown.strip(), created.getProjectBackground());
        verify(scanProjectMapper, never()).update(any(), any());

        // A mock mapper does not bootstrap the column cache used by lambdaUpdate.
        var config = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        config.addMapper(ScanProjectMapper.class);
        service.update(9L, new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "Orders", "orders", "REGISTERED", "prod", "订单团队", "PROJECT",
                "https://api.example.com", "/api", null, null, "https://erp.example.com/", "  \n\t\u3000 "));
        assertNull(created.getProjectBackground());
        verify(scanProjectMapper).update(org.mockito.ArgumentMatchers.isNull(), any());
    }

    @Test
    void validatesProjectBackgroundUtf16LengthBoundary() {
        when(scanProjectMapper.selectOne(any())).thenReturn(null);
        when(scanProjectMapper.insert(any())).thenReturn(1);

        String exactBmp = "中".repeat(3000);
        ScanProjectEntity bmpSaved = service.create(new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "Orders BMP", "orders-bmp", "SCAN", "dev", null, "PRIVATE",
                "https://api.example.com", "", null, null, null, "  " + exactBmp + "  "));
        assertEquals(3000, bmpSaved.getProjectBackground().length());

        String exactSurrogatePairs = "\uD83D\uDE00".repeat(1500);
        assertEquals(3000, exactSurrogatePairs.length());
        ScanProjectEntity emojiSaved = service.create(new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                "Orders Emoji", "orders-emoji", "SCAN", "dev", null, "PRIVATE",
                "https://api.example.com", "", null, null, null, exactSurrogatePairs));
        assertEquals(3000, emojiSaved.getProjectBackground().length());

        assertThrows(IllegalArgumentException.class, () -> service.create(
                new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                        "Too Long BMP", "too-long-bmp", "SCAN", "dev", null, "PRIVATE",
                        "https://api.example.com", "", null, null, null, "中".repeat(3001))));
        assertThrows(IllegalArgumentException.class, () -> service.create(
                new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                        "Too Long Surrogates", "too-long-emoji", "SCAN", "dev", null, "PRIVATE",
                        "https://api.example.com", "", null, null, null, "\uD83D\uDE00".repeat(1501))));
    }

    @Test
    void rejectsEmbeddedSecretsAndNullCharsInProjectBackground() {
        List<String> unsafeSamples = List.of(
                "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA...",
                "调用头 Authorization: Bearer eyJ" + "a".repeat(17) + "." + "b".repeat(15) + "." + "c".repeat(13),
                "测试令牌 Bearer tok_live_abcdefghijklmnopqrstuvwxyz1234",
                "模型 Key sk-proj-1234567890abcdefghijklmnop",
                "项目秘钥 ras_1234567890abcdefghijklmnop",
                "接入令牌 ren_1234567890abcdefghijklmnop",
                "AI 编码 Key aic_1234567890abcdefghijklmnop",
                "X-ReachAI-App-Key: rak_demo_key_123",
                "带账密地址 https://admin:s3cr3t@erp.example.com/api",
                "缓存连接 redis://:s3cr3t@10.0.0.5:6379/0",
                "测试账号 password = P@ssw0rd123",
                "生产密钥：my_secret_api_key_123",
                "云凭证 AKIAIOSFODNN7EXAMPLE",
                "非法空字符\0内容"
        );
        for (String sample : unsafeSamples) {
            assertThrows(IllegalArgumentException.class, () -> service.create(
                    new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                            "Orders", "orders", "REGISTERED", "prod", null, "PRIVATE",
                            "https://api.example.com", "", null, null, null, sample)),
                    "expected secret/control rejection for: " + sample);
        }
        verify(scanProjectMapper, never()).insert(any());
    }

    @Test
    void rejectsBlankName() {
        assertThrows(IllegalArgumentException.class,
                () -> service.create(new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                        " ",
                        null,
                        null,
                        null,
                        null,
                        null,
                        "https://api.example.com",
                        null,
                        null,
                        null
                , null, null)));
    }

    @Test
    void rejectsDuplicateName() {
        ScanProjectEntity existing = new ScanProjectEntity();
        existing.setId(3L);
        when(scanProjectMapper.selectOne(any())).thenReturn(existing);

        assertThrows(IllegalArgumentException.class,
                () -> service.create(new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                        "Orders",
                        null,
                        null,
                        null,
                        null,
                        null,
                        "https://api.example.com",
                        null,
                        null,
                        null
                , null, null)));
    }

    @Test
    void pendingSdkProjectCannotBeScannedRenamedByCodeOrGivenManualCredentials() {
        ScanProjectEntity project = project();
        project.setProjectKind("REGISTERED");
        project.setSdkRegistrationStatus("PENDING");
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        when(scanProjectMapper.selectByIdForUpdate(7L)).thenReturn(project);

        assertThrows(CapabilityScanProjectCatalogService.SdkRegistrationPendingException.class,
                () -> service.rescan(7L));
        assertThrows(IllegalArgumentException.class, () -> service.updateRegistryCredential(7L,
                new CapabilityScanProjectCatalogService.ScanProjectRegistryCredentialSaveRequest("key", "secret")));
        assertThrows(IllegalArgumentException.class, () -> service.update(7L,
                new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                        "Orders", "changed-code", "REGISTERED", "dev", null, "PRIVATE",
                        "http://orders.local", "", null, null, null, null)));

        verifyNoInteractions(scannerClient, registrySecurityService);
        verify(scanProjectMapper, never()).updateById(any());
    }

    @Test
    void rescanUsesOnlyTheHttpInventoryAndLeavesSdkToolsAlone() {
        var project = project();
        project.setContextPath("/orders-api");
        project.setSpecFile("orders.yaml");
        var inventory = new OpenApiHttpApiInventoryExtractor().scan("orders.yaml", """
                openapi: 3.0.3
                info: { title: Orders, version: '1' }
                paths:
                  /orders:
                    head: { responses: { '204': {} } }
                    options: { responses: { '204': {} } }
                    trace: { responses: { '204': {} } }
                """, "/orders-api");
        assertEquals(3, inventory.operations().size());
        var plan = mock(ScannerHttpApiIntakeService.Plan.class);
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        when(scannerClient.scan(any(), any(), any())).thenReturn(inventory);
        when(scannerHttpApiIntake.prepare(HttpApiSourceKind.OPENAPI_SCAN, project, inventory.operations(), true))
                .thenReturn(plan);
        when(scannerHttpApiIntake.observe(plan)).thenReturn(new ScannerHttpApiIntakeService.Summary(true, true, 3, 1));

        var result = service.rescan(7L);

        assertEquals(3, result.apiCount());
        assertTrue(result.inventoryComplete());
        assertEquals(1, result.removedCount());
        verify(scannerClient).scan(org.mockito.ArgumentMatchers.eq("orders.yaml"),
                org.mockito.ArgumentMatchers.eq("openapi: 3.0.3"),
                org.mockito.ArgumentMatchers.eq("/orders-api"));
        verifyNoInteractions(scanProjectToolMapper);
        verify(scanProjectMapper).updateById(project);
    }

    @Test
    void scannerIoDoesNotParticipateInTheCommitTransaction() throws Exception {
        Transactional rescan = CapabilityScanProjectCatalogService.class.getMethod("rescan", Long.class)
                .getAnnotation(Transactional.class);

        assertNotNull(rescan);
        assertEquals(org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED, rescan.propagation());
    }

    @Test
    void staleScanIsRejectedBeforeAnyIntakeAndScannerRunsOutsideBothShortTransactions() {
        var project = project();
        var revision = mock(CapabilityScanRevisionService.class);
        when(revision.revision(any())).thenReturn("before", "after");
        var manager = new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
            protected Object doGetTransaction() { return new Object(); }
            protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) { }
            protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) { }
            protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) { }
        };
        service.setScanTransactions(manager, revision);
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        org.mockito.Mockito.doAnswer(call -> {
            assertTrue(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return 7L;
        }).when(scanProjectMapper).lockCapabilityChanges(7L);
        when(scannerClient.scan(any(), any(), any())).thenAnswer(call -> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return new OpenApiHttpApiInventoryExtractor.Result(List.of(), false);
        });
        assertThrows(CapabilityScanProjectCatalogService.ScanResultStaleException.class, () -> service.rescan(7L));
        verify(scanProjectMapper, org.mockito.Mockito.times(2)).lockCapabilityChanges(7L);
        verifyNoInteractions(scannerHttpApiIntake);
        verify(scanProjectMapper, never()).updateById(any(ScanProjectEntity.class));
        verify(scanProjectToolMapper, never()).insert(any(ScanProjectToolEntity.class));
        assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
    }

    @Test
    void sdkAccessCheckRequiresVerifiedPlatformCallbackForTheCurrentUrl() {
        ScanProjectEntity project = seededProject();
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        when(registrySecurityService.findPrimaryActiveCredential(any())).thenReturn(java.util.Optional.of(activeCredential()));
        when(projectInstanceMapper.selectList(any())).thenReturn(List.of(instance(
                "ONLINE", LocalDateTime.now().minusMinutes(1))));
        assertEquals("WARN", service.readinessFacts(7L).get("sdkCallbackStatus"));
        when(syncLogMapper.lastVerifiedCallback(7L, "http://localhost:8080/orders-api/reachai/registry/capabilities/sync"))
                .thenReturn(LocalDateTime.of(2026, 7, 27, 9, 30));

        CapabilityScanProjectReadinessService.SdkAccessCheckResponse response = service.sdkAccessCheck(7L);

        CapabilityScanProjectReadinessService.SdkAccessCheckItem callback = response.checks().stream()
                .filter(check -> "SDK_SYNC_CALLBACK".equals(check.key()))
                .findFirst()
                .orElseThrow();
        assertEquals("PASS", callback.status());
        assertTrue(callback.message().contains("2026-07-27T09:30"));
        assertEquals("PASS", response.readiness().stream()
                .filter(item -> "SDK_CALLBACK_READY".equals(item.key()))
                .findFirst()
                .orElseThrow()
                .status());
        assertTrue(response.readiness().stream()
                .noneMatch(item -> "E2E_READY".equals(item.key())));
        assertEquals("SDK 回调闭环", response.readiness().stream()
                .filter(item -> "SDK_CALLBACK_READY".equals(item.key()))
                .findFirst()
                .orElseThrow()
                .label());
        Map<String, Object> readinessFacts = service.readinessFacts(7L);
        assertEquals("PASS", readinessFacts.get("sdkCallbackStatus"));
        assertEquals("2026-07-27T09:30", readinessFacts.get("sdkCallbackVerifiedAt"));
        assertTrue(String.valueOf(readinessFacts.get("sdkCallbackMessage"))
                .contains("2026-07-27T09:30"));
        assertEquals("PASS", response.overallStatus());
    }

    @Test
    void sdkCallbackEvidenceFollowsTheSameOnlineInstanceAndTargetAsTheScan() {
        ScanProjectEntity project = seededProject();
        ProjectInstanceEntity online = instance("ONLINE", LocalDateTime.now().minusMinutes(1));
        online.setBaseUrl("https://active.example.com/");
        String target = "https://active.example.com/orders-api/reachai/registry/capabilities/sync";
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        when(projectInstanceMapper.selectList(any())).thenReturn(List.of(online));
        when(syncLogMapper.lastVerifiedCallback(7L, target)).thenReturn(LocalDateTime.now());
        assertEquals("PASS", service.readinessFacts(7L).get("sdkCallbackStatus"));
        // Projects may rely exclusively on their business instance's callback address.
        project.setBaseUrl(null);
        assertEquals(target, service.readinessFacts(7L).get("sdkCallbackEvidence"));

        // An offline heartbeat is newest overall. Scan still targets the other, online replica.
        ProjectInstanceEntity offline = instance("OFFLINE", LocalDateTime.now());
        offline.setBaseUrl("https://stopped.example.com");
        when(projectInstanceMapper.selectList(any())).thenReturn(List.of(offline, online));
        assertEquals("PASS", service.readinessFacts(7L).get("sdkCallbackStatus"));

        online.setBaseUrl("https://new-target.example.com");
        when(projectInstanceMapper.selectList(any())).thenReturn(List.of(online));
        Map<String, Object> changed = service.readinessFacts(7L);
        assertEquals("WARN", changed.get("sdkCallbackStatus"));
        assertEquals("https://new-target.example.com/orders-api/reachai/registry/capabilities/sync",
                changed.get("sdkCallbackEvidence"));
    }

    @Test
    void returnsOperationBlockersForExistingProject() {
        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(7L);
        ScanProjectBlockers blockers = new ScanProjectBlockers(
                true,
                List.of("orders_create"),
                List.of(new ScanProjectBlockers.AgentRef("agent-1", "Team Assistant")), List.of());
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        when(scanProjectBlockerService.analyze(7L)).thenReturn(blockers);

        ScanProjectBlockers result = service.operationBlockers(7L, ScanProjectBlockers.Operation.RESCAN);

        assertEquals(blockers, result);
    }

    @Test
    void deletionUsesOwnerBlockersAndDoesNotDeleteAnyProjectData() {
        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(7L);
        project.setProjectCode("orders");
        when(scanProjectMapper.lockCapabilityChanges(7L)).thenReturn(7L);
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        ScanProjectBlockers blockers = new ScanProjectBlockers(true, List.of(), List.of(),
                List.of(new ScanProjectBlockers.AssetRef("BUSINESS_METHOD", 21L, "orders:read", "查询订单")));
        when(scanProjectBlockerService.analyzeDeletion(7L)).thenReturn(blockers);

        var failure = assertThrows(CapabilityScanProjectCatalogService.ScanProjectBlockedException.class,
                () -> service.delete(7L,"orders",9L));

        assertEquals(blockers, failure.blockers());
        var order = org.mockito.Mockito.inOrder(scanProjectMapper, scanProjectBlockerService);
        order.verify(scanProjectMapper).lockCapabilityChanges(7L);
        order.verify(scanProjectMapper).selectById(7L);
        order.verify(scanProjectBlockerService).analyzeDeletion(7L);
        verify(scanProjectMapper, never()).deleteById(any(Long.class));
        verify(scanProjectMapper, never()).deleteModuleReferences(any());
        verify(scanProjectMapper, never()).deleteModuleAssignments(any());
        verify(scanProjectMapper, never()).deleteProjectModules(any());
        verifyNoInteractions(scanProjectToolMapper, registryCredentialMapper);
    }

    @Test
    void deletionRefusesUnavailableBlockersAndRetainsTheProject() {
        ScanProjectEntity project = new ScanProjectEntity(); project.setId(7L);
        project.setProjectCode("orders");
        when(scanProjectMapper.lockCapabilityChanges(7L)).thenReturn(7L);
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        assertThrows(IllegalStateException.class, () -> service.delete(7L,"orders",9L));
        verify(scanProjectMapper, never()).deleteById(any(Long.class));
        verifyNoInteractions(scanProjectToolMapper, registryCredentialMapper);
    }

    @Test
    void deletionPreflightUsesTheSameOwnerCheckAsDeletion() {
        ScanProjectEntity project = new ScanProjectEntity(); project.setId(7L);
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        var blockers = new ScanProjectBlockers(true, List.of(), List.of(),
                List.of(new ScanProjectBlockers.AssetRef("HTTP_API", 31L, "orders:http:get", "GET /orders")));
        when(scanProjectBlockerService.analyzeDeletion(7L)).thenReturn(blockers);
        assertEquals(blockers, service.operationBlockers(7L, ScanProjectBlockers.Operation.DELETE));
        verify(scanProjectBlockerService, never()).analyze(any());
    }

    @Test
    void deletionWithoutAssetsOrReferencesKeepsTheEmptyProjectCleanupPath() {
        ScanProjectEntity project = new ScanProjectEntity(); project.setId(7L);
        project.setProjectCode("orders");
        when(scanProjectMapper.lockCapabilityChanges(7L)).thenReturn(7L);
        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        when(scanProjectBlockerService.analyzeDeletion(7L)).thenReturn(ScanProjectBlockers.empty());
        when(scanProjectMapper.retire(7L,"orders",9L)).thenReturn(1);
        when(scanProjectMapper.deleteById(7L)).thenReturn(1);
        service.delete(7L,"orders",9L);
        verify(scanProjectMapper).retire(7L,"orders",9L);
        verify(scanProjectMapper).deleteModuleReferences(7L);
        verify(scanProjectMapper).deleteModuleAssignments(7L);
        verify(scanProjectMapper).deleteProjectModules(7L);
        verify(scanProjectMapper).deleteById(7L);
        verify(scanProjectToolMapper).delete(any());
        verify(registryCredentialMapper).delete(any());
    }

    @Test
    void rejectsOperationBlockersForMissingProject() {
        when(scanProjectMapper.selectById(404L)).thenReturn(null);

        assertThrows(IllegalArgumentException.class, () -> service.operationBlockers(404L, ScanProjectBlockers.Operation.RESCAN));
    }

    private ScanProjectEntity project() {
        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(7L);
        project.setName("Orders");
        project.setProjectCode("orders");
        project.setVisibility("PROJECT");
        return project;
    }
}

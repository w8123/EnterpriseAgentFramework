package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkflowExternalApiAccessServiceTest {

    private ConcurrentHashMap<String, ControlWorkflowApiAccessEntity> store;
    private ControlWorkflowApiAccessMapper mapper;
    private PlatformAuthAuditService auditService;
    private WorkflowExternalApiAccessService service;
    private PlatformAuthenticatedSession actor;
    private WorkflowExternalApiAccessService.WorkflowMeta workflowMeta;

    @BeforeEach
    void setUp() {
        store = new ConcurrentHashMap<>();
        mapper = mock(ControlWorkflowApiAccessMapper.class);
        auditService = mock(PlatformAuthAuditService.class);

        when(mapper.selectById(any(String.class))).thenAnswer(inv -> {
            ControlWorkflowApiAccessEntity e = store.get(inv.getArgument(0));
            return e == null ? null : copyOf(e);
        });
        when(mapper.insert(any(ControlWorkflowApiAccessEntity.class))).thenAnswer(inv -> {
            ControlWorkflowApiAccessEntity e = inv.getArgument(0);
            store.put(e.getWorkflowId(), copyOf(e));
            return 1;
        });
        when(mapper.updateById(any(ControlWorkflowApiAccessEntity.class))).thenAnswer(inv -> {
            ControlWorkflowApiAccessEntity e = inv.getArgument(0);
            store.put(e.getWorkflowId(), copyOf(e));
            return 1;
        });
        when(mapper.touchLastUsed(anyString(), anyString(), any(LocalDateTime.class))).thenAnswer(inv -> {
            String wfId = inv.getArgument(0);
            String hash = inv.getArgument(1);
            LocalDateTime now = inv.getArgument(2);
            ControlWorkflowApiAccessEntity e = store.get(wfId);
            if (e != null && Boolean.TRUE.equals(e.getEnabled()) && hash.equals(e.getSecretHash())) {
                e.setLastUsedAt(now);
                return 1;
            }
            return 0;
        });

        service = new WorkflowExternalApiAccessService(mapper, auditService);

        PlatformPrincipal user = new PlatformPrincipal(99L, "dev", "Dev");
        actor = new PlatformAuthenticatedSession(user, "sess_1", LocalDateTime.now().plusHours(1),
                List.of("DEVELOPER"), List.of("workflow:publish"), List.of());
        workflowMeta = new WorkflowExternalApiAccessService.WorkflowMeta(
                "wf_demo_1", 10L, "erp-demo", "库存查询", "stock_check", true, 77L, 3);
    }

    @Test
    void firstEnableIssuesSecretStoresOnlyHashAndReEnablePreservesSecret() {
        var initial = service.getAccess(workflowMeta);
        assertFalse(initial.enabled());
        assertFalse(initial.hasSecret());
        assertEquals("/api/v1/workflows/wf_demo_1", initial.endpointBasePath());

        var enabled = service.updateEnabled(actor, workflowMeta, true);
        assertTrue(enabled.access().enabled());
        assertTrue(enabled.access().hasSecret());
        assertEquals(1, enabled.access().secretVersion());
        assertNotNull(enabled.secret());
        assertTrue(enabled.secret().startsWith("rwk_"));
        assertEquals(68, enabled.secret().length());

        ControlWorkflowApiAccessEntity saved = store.get("wf_demo_1");
        assertNotNull(saved);
        assertNotEquals(enabled.secret(), saved.getSecretHash());
        assertEquals(WorkflowExternalApiAccessService.digest(enabled.secret()), saved.getSecretHash());

        var verified = service.authenticate("wf_demo_1", enabled.secret());
        assertEquals("wf_demo_1", verified.workflowId());
        assertEquals("erp-demo", verified.projectCode());

        var disabled = service.updateEnabled(actor, workflowMeta, false);
        assertFalse(disabled.access().enabled());
        assertTrue(disabled.access().hasSecret());
        assertNull(disabled.secret());

        ResponseStatusException disabledEx = assertThrows(ResponseStatusException.class,
                () -> service.authenticate("wf_demo_1", enabled.secret()));
        assertEquals(HttpStatus.FORBIDDEN, disabledEx.getStatusCode());

        ResponseStatusException wrongWhileDisabled = assertThrows(ResponseStatusException.class,
                () -> service.authenticate("wf_demo_1", "rwk_" + "0".repeat(64)));
        assertEquals(HttpStatus.UNAUTHORIZED, wrongWhileDisabled.getStatusCode());

        var reEnabled = service.updateEnabled(actor, workflowMeta, true);
        assertTrue(reEnabled.access().enabled());
        assertNull(reEnabled.secret());
        assertEquals("wf_demo_1", service.authenticate("wf_demo_1", enabled.secret()).workflowId());
    }

    @Test
    void rotateSecretImmediatelyInvalidatesPreviousSecret() {
        var first = service.updateEnabled(actor, workflowMeta, true);
        String oldSecret = first.secret();

        var rotated = service.rotateSecret(actor, workflowMeta);
        assertNotNull(rotated.secret());
        assertNotEquals(oldSecret, rotated.secret());
        assertEquals(2, rotated.access().secretVersion());
        assertTrue(rotated.access().enabled());

        ResponseStatusException oldEx = assertThrows(ResponseStatusException.class,
                () -> service.authenticate("wf_demo_1", oldSecret));
        assertEquals(HttpStatus.UNAUTHORIZED, oldEx.getStatusCode());

        var ok = service.authenticate("wf_demo_1", rotated.secret());
        assertEquals(2, ok.secretVersion());
    }

    @Test
    void supportsNamedMultiApiKeysWithExpiryPerKeyQuotaAndIndividualRevocation() {
        ConcurrentHashMap<String, ControlWorkflowApiKeyEntity> keyStore = new ConcurrentHashMap<>();
        ControlWorkflowApiKeyMapper keyMapper = mock(ControlWorkflowApiKeyMapper.class);
        when(keyMapper.insert(any(ControlWorkflowApiKeyEntity.class))).thenAnswer(inv -> {
            ControlWorkflowApiKeyEntity e = inv.getArgument(0);
            keyStore.put(e.getKeyId(), copyKey(e));
            return 1;
        });
        when(keyMapper.listByWorkflow(anyString())).thenAnswer(inv -> {
            String wfId = inv.getArgument(0);
            return keyStore.values().stream()
                    .filter(k -> wfId.equals(k.getWorkflowId()))
                    .map(WorkflowExternalApiAccessServiceTest::copyKey)
                    .toList();
        });
        when(keyMapper.findByWorkflowAndHash(anyString(), anyString())).thenAnswer(inv -> {
            String wfId = inv.getArgument(0);
            String hash = inv.getArgument(1);
            return keyStore.values().stream()
                    .filter(k -> wfId.equals(k.getWorkflowId()) && hash.equals(k.getSecretHash()))
                    .findFirst().map(WorkflowExternalApiAccessServiceTest::copyKey).orElse(null);
        });
        when(keyMapper.findByWorkflowAndKeyId(anyString(), anyString())).thenAnswer(inv -> {
            String wfId = inv.getArgument(0);
            String keyId = inv.getArgument(1);
            ControlWorkflowApiKeyEntity found = keyStore.get(keyId);
            return found != null && wfId.equals(found.getWorkflowId()) ? copyKey(found) : null;
        });
        when(keyMapper.touchLastUsed(anyString(), anyString(), any(LocalDateTime.class))).thenAnswer(inv -> {
            String keyId = inv.getArgument(0);
            String hash = inv.getArgument(1);
            LocalDateTime now = inv.getArgument(2);
            ControlWorkflowApiKeyEntity k = keyStore.get(keyId);
            if (k != null && k.getRevokedAt() == null && hash.equals(k.getSecretHash())) {
                k.setLastUsedAt(now);
                return 1;
            }
            return 0;
        });
        when(keyMapper.revoke(anyString(), anyString(), any(Long.class), any(LocalDateTime.class))).thenAnswer(inv -> {
            String keyId = inv.getArgument(1);
            Long actorId = inv.getArgument(2);
            LocalDateTime now = inv.getArgument(3);
            ControlWorkflowApiKeyEntity k = keyStore.get(keyId);
            if (k != null && k.getRevokedAt() == null) {
                k.setRevokedAt(now);
                k.setRevokedByUserId(actorId);
                return 1;
            }
            return 0;
        });
        service.setKeyMapper(keyMapper);

        var enabled = service.updateEnabled(actor, workflowMeta, true);
        var keyA = service.createKey(actor, workflowMeta, "ERP 生产调用", LocalDateTime.now().plusDays(30), 120);
        var keyB = service.createKey(actor, workflowMeta, "测试环境", LocalDateTime.now().plusDays(7), 15);
        assertTrue(keyA.key().keyId().startsWith("wfk_"));
        assertTrue(keyA.secret().startsWith("rwk_"));
        assertTrue(keyA.key().active());
        assertEquals(120, keyA.key().rateLimitPerMinute());
        assertEquals(2, service.listKeys(workflowMeta).size());

        // Key A authenticates with its own keyId and per-key quota
        var verifiedA = service.authenticate("wf_demo_1", keyA.secret());
        assertEquals(keyA.key().keyId(), verifiedA.keyId());
        assertEquals(120, verifiedA.rateLimitPerMinute());

        // Revoking Key A invalidates A while Key B and legacy secret remain valid
        var revokedA = service.revokeKey(actor, workflowMeta, keyA.key().keyId());
        assertFalse(revokedA.active());
        assertNotNull(revokedA.revokedAt());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> service.authenticate("wf_demo_1", keyA.secret())).getStatusCode());
        assertEquals(keyB.key().keyId(), service.authenticate("wf_demo_1", keyB.secret()).keyId());
        assertNull(service.authenticate("wf_demo_1", enabled.secret()).keyId());

        // Expired Key B is rejected with 401
        keyStore.get(keyB.key().keyId()).setExpiresAt(LocalDateTime.now().minusMinutes(1));
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> service.authenticate("wf_demo_1", keyB.secret())).getStatusCode());
    }

    private static ControlWorkflowApiKeyEntity copyKey(ControlWorkflowApiKeyEntity src) {
        ControlWorkflowApiKeyEntity dst = new ControlWorkflowApiKeyEntity();
        dst.setId(src.getId());
        dst.setKeyId(src.getKeyId());
        dst.setWorkflowId(src.getWorkflowId());
        dst.setName(src.getName());
        dst.setSecretHash(src.getSecretHash());
        dst.setSecretHint(src.getSecretHint());
        dst.setRateLimitPerMinute(src.getRateLimitPerMinute());
        dst.setExpiresAt(src.getExpiresAt());
        dst.setRevokedAt(src.getRevokedAt());
        dst.setLastUsedAt(src.getLastUsedAt());
        dst.setCreatedByUserId(src.getCreatedByUserId());
        dst.setRevokedByUserId(src.getRevokedByUserId());
        dst.setCreatedAt(src.getCreatedAt());
        dst.setUpdatedAt(src.getUpdatedAt());
        return dst;
    }

    private static ControlWorkflowApiAccessEntity copyOf(ControlWorkflowApiAccessEntity src) {
        ControlWorkflowApiAccessEntity dst = new ControlWorkflowApiAccessEntity();
        dst.setWorkflowId(src.getWorkflowId());
        dst.setProjectId(src.getProjectId());
        dst.setProjectCode(src.getProjectCode());
        dst.setEnabled(src.getEnabled());
        dst.setSecretHash(src.getSecretHash());
        dst.setSecretHint(src.getSecretHint());
        dst.setSecretVersion(src.getSecretVersion());
        dst.setCreatedByUserId(src.getCreatedByUserId());
        dst.setUpdatedByUserId(src.getUpdatedByUserId());
        dst.setSecretRotatedAt(src.getSecretRotatedAt());
        dst.setLastUsedAt(src.getLastUsedAt());
        dst.setCreatedAt(src.getCreatedAt());
        dst.setUpdatedAt(src.getUpdatedAt());
        return dst;
    }
}

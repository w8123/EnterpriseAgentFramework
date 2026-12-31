package com.enterprise.ai.runtime.automation;

import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialCipher;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeAutomationWebhookTriggerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicLong seq = new AtomicLong(1);
    private final Map<Long, RuntimeAutomationEntity> automations = new LinkedHashMap<>();
    private final Map<Long, RuntimeAutomationVersionEntity> versions = new LinkedHashMap<>();
    private final Map<Long, RuntimeAutomationOccurrenceEntity> occurrences = new LinkedHashMap<>();
    private final List<RuntimeAutomationEngineCommandEntity> commands = new ArrayList<>();

    private RuntimeAutomationService service;
    private RuntimeAutomationService.Actor actor;
    private Instant fixedNow;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        automations.clear();
        versions.clear();
        occurrences.clear();
        commands.clear();
        fixedNow = Instant.parse("2026-12-06T12:00:00Z");

        RuntimeAutomationMapper automationMapper = mock(RuntimeAutomationMapper.class);
        RuntimeAutomationVersionMapper versionMapper = mock(RuntimeAutomationVersionMapper.class);
        RuntimeAutomationOccurrenceMapper occurrenceMapper = mock(RuntimeAutomationOccurrenceMapper.class);
        RuntimeAutomationAttemptMapper attemptMapper = mock(RuntimeAutomationAttemptMapper.class);
        RuntimeAutomationEventMapper eventMapper = mock(RuntimeAutomationEventMapper.class);
        RuntimeAutomationEngineCommandMapper commandMapper = mock(RuntimeAutomationEngineCommandMapper.class);
        RuntimeAutomationTargetValidator targetValidator = mock(RuntimeAutomationTargetValidator.class);
        ObjectProvider<RuntimeAutomationEnginePort> engineProvider = mock(ObjectProvider.class);

        when(targetValidator.validate(any(), any(), any())).thenReturn(
                new RuntimeAutomationTargetValidator.TargetSnapshot(
                        "WORKFLOW", "wf_order_1", 10L, 1L, "erp", Map.of("name", "订单审批"), "fp_1"));

        when(automationMapper.insert(any(RuntimeAutomationEntity.class))).thenAnswer(inv -> {
            RuntimeAutomationEntity e = inv.getArgument(0);
            e.setId(seq.getAndIncrement());
            automations.put(e.getId(), e);
            return 1;
        });
        when(automationMapper.selectById(any(Long.class))).thenAnswer(inv -> automations.get(inv.getArgument(0)));
        when(automationMapper.selectOne(any())).thenAnswer(inv -> automations.values().stream().findFirst().orElse(null));
        when(automationMapper.updateById(any(RuntimeAutomationEntity.class))).thenAnswer(inv -> {
            RuntimeAutomationEntity e = inv.getArgument(0);
            automations.put(e.getId(), e);
            return 1;
        });
        when(automationMapper.updateVersion(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    Long id = inv.getArgument(0);
                    Long expectedRev = inv.getArgument(1);
                    RuntimeAutomationEntity e = automations.get(id);
                    if (e == null || !expectedRev.equals(e.getRevision())) return 0;
                    e.setName(inv.getArgument(2));
                    e.setDescription(inv.getArgument(3));
                    e.setProjectId(inv.getArgument(4));
                    e.setProjectCode(inv.getArgument(5));
                    e.setCurrentVersionId(inv.getArgument(6));
                    e.setStatus(inv.getArgument(7));
                    e.setNextFireAt(inv.getArgument(8));
                    e.setRevision(e.getRevision() + 1);
                    return 1;
                });
        when(automationMapper.transition(any(), any(), any(), any(), any())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            Long expectedRev = inv.getArgument(1);
            RuntimeAutomationEntity e = automations.get(id);
            if (e == null || !expectedRev.equals(e.getRevision())) return 0;
            e.setStatus(inv.getArgument(2));
            e.setNextFireAt(inv.getArgument(3));
            e.setRevision(e.getRevision() + 1);
            return 1;
        });
        when(automationMapper.updateFireTimes(any(), any(), any())).thenReturn(1);

        when(versionMapper.insert(any(RuntimeAutomationVersionEntity.class))).thenAnswer(inv -> {
            RuntimeAutomationVersionEntity v = inv.getArgument(0);
            v.setId(seq.getAndIncrement());
            versions.put(v.getId(), v);
            return 1;
        });
        when(versionMapper.selectById(any(Long.class))).thenAnswer(inv -> versions.get(inv.getArgument(0)));
        when(versionMapper.selectList(any())).thenAnswer(inv -> versions.values().stream()
                .sorted(Comparator.comparing(RuntimeAutomationVersionEntity::getVersionNo).reversed())
                .toList());
        when(versionMapper.selectOne(any())).thenAnswer(inv -> versions.values().stream()
                .max(Comparator.comparing(RuntimeAutomationVersionEntity::getVersionNo)).orElse(null));

        when(occurrenceMapper.insert(any(RuntimeAutomationOccurrenceEntity.class))).thenAnswer(inv -> {
            RuntimeAutomationOccurrenceEntity o = inv.getArgument(0);
            o.setId(seq.getAndIncrement());
            occurrences.put(o.getId(), o);
            return 1;
        });
        when(occurrenceMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(occurrences.values()));
        when(occurrenceMapper.selectOne(any())).thenAnswer(inv -> occurrences.values().stream()
                .filter(o -> o.getOccurrenceKey() != null && o.getOccurrenceKey().endsWith(":deliv-100"))
                .findFirst().orElse(null));

        when(attemptMapper.selectList(any())).thenReturn(List.of());
        when(eventMapper.insert(any(RuntimeAutomationEventEntity.class))).thenReturn(1);
        when(commandMapper.insert(any(RuntimeAutomationEngineCommandEntity.class))).thenAnswer(inv -> {
            commands.add(inv.getArgument(0));
            return 1;
        });

        service = new RuntimeAutomationService(
                automationMapper, versionMapper, occurrenceMapper, attemptMapper,
                eventMapper, commandMapper, new RuntimeAutomationScheduleCalculator(),
                targetValidator, new RuntimeAutomationJsonSupport(objectMapper), engineProvider);
        service.setCredentialCipher(new RuntimeWorkflowCredentialCipher("unit-test-webhook-secret-key-2026"));
        when(engineProvider.getIfAvailable()).thenReturn(mock(RuntimeAutomationEnginePort.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "enabled", true);
        service.setClock(Clock.fixed(fixedNow, ZoneOffset.UTC));
        actor = new RuntimeAutomationService.Actor("default", "platform-user:1");
        authorize(service);
    }

    private static void authorize(RuntimeAutomationService service) {
        var cc = mock(com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.class);
        when(cc.resolveAutomationRunAs(any())).thenReturn(
                new com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.AutomationRunAsResolution(
                        "SERVICE_AUTHORIZED", "default", null, List.of()));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "runAs", new RuntimeAutomationRunAs(cc));
    }

    @Test
    void damagedStoredMappingOrMissingAuthModeCannotTurnIntoADefaultWebhook() {
        assertTrue(RuntimeAutomationWebhookSupport.readPayloadMapping(null, objectMapper).isEmpty());
        for (String corrupt : java.util.List.of("{bad", "null", "[]")) {
            assertThrows(IllegalStateException.class,
                    () -> RuntimeAutomationWebhookSupport.readPayloadMapping(corrupt, objectMapper));
        }
        var version = new RuntimeAutomationVersionEntity();
        version.setWebhookSecretHash(RuntimeAutomationWebhookSupport.sha256Hex("fixture"));
        assertThrows(RuntimeAutomationException.class, () -> RuntimeAutomationWebhookSupport.verifyAuthentication(
                version, "", "delivery-1", Map.of("X-Webhook-Secret", "fixture"), null, Clock.systemUTC()));
    }

    @Test
    void bearerWebhookCreatesMappedOccurrenceDedupesByDeliveryIdAndSupportsPauseResume() throws Exception {
        var created = service.create(new RuntimeAutomationViews.UpsertCommand(
                "订单 Webhook", "外部订单事件触发", "default", 1L, "erp", null, true,
                new RuntimeAutomationViews.TargetCommand("WORKFLOW", "wf_order_1", 10L),
                new RuntimeAutomationViews.ScheduleCommand("WEBHOOK", null, null, "Asia/Shanghai", null, null, null),
                new RuntimeAutomationViews.ExecutionPolicyCommand(null, null, null, null, null, null, false),
                Map.of("channel", "default-channel"),
                new RuntimeAutomationViews.WebhookConfigCommand(
                        "BEARER",
                        Map.of("orderId", "body.order.id", "firstSku", "body.items.0.sku", "eventSource", "headers.x-source"),
                        false), false, null), actor);

        String key = created.automation().automationKey();
        String secret = created.issuedWebhookSecret();
        assertNotNull(secret);
        assertTrue(secret.startsWith("whsec_"));
        assertEquals("ACTIVE", created.automation().status());
        assertNull(created.automation().nextFireAt());
        assertEquals("/api/v1/webhooks/automations/" + key, created.currentVersion().webhook().endpointPath());
        assertEquals("BEARER", created.currentVersion().webhook().authMode());
        // Webhook never registers a db-scheduler timer
        assertEquals("CANCEL", commands.get(0).getCommandType());

        // Trigger with valid Bearer token
        String body = "{\"order\":{\"id\":\"ORD-88\"},\"items\":[{\"sku\":\"SKU-A1\"}]}";
        var occ = service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                body,
                Map.of("Authorization", "Bearer " + secret, "X-Source", "shopify"),
                "deliv-100"));
        assertEquals("WEBHOOK", occ.sourceType());
        assertTrue(occ.occurrenceKey().startsWith("webhook:"));
        assertTrue(occ.occurrenceKey().endsWith(":deliv-100"));
        assertEquals("PENDING", occ.status());

        RuntimeAutomationOccurrenceEntity stored = occurrences.get(occ.id());
        assertNotNull(stored);
        @SuppressWarnings("unchecked")
        Map<String, Object> mapped = objectMapper.readValue(stored.getInputSnapshotJson(), Map.class);
        assertEquals("default-channel", mapped.get("channel"));
        assertEquals("ORD-88", mapped.get("orderId"));
        assertEquals("SKU-A1", mapped.get("firstSku"));
        assertEquals("shopify", mapped.get("eventSource"));
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) mapped.get("_webhook");
        @SuppressWarnings("unchecked")
        Map<String, Object> metaHeaders = (Map<String, Object>) meta.get("headers");
        assertFalse(metaHeaders.containsKey("authorization"), "secret header must never be persisted in snapshot");

        assertEquals("AUTOMATION_WEBHOOK_DELIVERY_ID_REQUIRED", assertThrows(RuntimeAutomationException.class,
                () -> service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                        body, Map.of("X-Webhook-Secret", secret), null))).code());
        assertEquals("AUTOMATION_WEBHOOK_DELIVERY_CONFLICT", assertThrows(RuntimeAutomationException.class,
                () -> service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                        "{}", Map.of("X-Webhook-Secret", secret), "deliv-100"))).code());
        // Duplicate deliveryId returns the same occurrence idempotently
        var deduped = service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                body, Map.of("X-Webhook-Secret", secret), "deliv-100"));
        assertEquals(occ.id(), deduped.id());
        assertEquals(1, occurrences.size());

        // Wrong secret rejected with 401
        RuntimeAutomationException wrongEx = assertThrows(RuntimeAutomationException.class, () ->
                service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                        body, Map.of("Authorization", "Bearer whsec_" + "0".repeat(64)), null)));
        assertEquals(HttpStatus.UNAUTHORIZED, wrongEx.status());

        // Pause -> 409 conflict on valid secret; Resume -> ACTIVE without schedule-exhausted error
        var paused = service.pause(key, created.automation().revision(), actor);
        assertEquals("PAUSED", paused.automation().status());
        RuntimeAutomationException pausedEx = assertThrows(RuntimeAutomationException.class, () ->
                service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                        body, Map.of("Authorization", "Bearer " + secret), null)));
        assertEquals(HttpStatus.CONFLICT, pausedEx.status());

        var resumed = service.resume(key, paused.automation().revision(), actor);
        assertEquals("ACTIVE", resumed.automation().status());
    }

    @Test
    void hmacSha256WebhookEnforcesSignatureReplayWindowAndRotation() {
        var created = service.create(new RuntimeAutomationViews.UpsertCommand(
                "签名 Webhook", null, "default", 1L, "erp", null, true,
                new RuntimeAutomationViews.TargetCommand("WORKFLOW", "wf_order_1", 10L),
                new RuntimeAutomationViews.ScheduleCommand("WEBHOOK", null, null, "UTC", null, null, null),
                new RuntimeAutomationViews.ExecutionPolicyCommand(null, null, null, null, null, null, false),
                Map.of(),
                new RuntimeAutomationViews.WebhookConfigCommand("HMAC_SHA256", Map.of("event", "body.event"), false), false, null), actor);

        String key = created.automation().automationKey();
        String secret = created.issuedWebhookSecret();
        String body = "{\"event\":\"payment.succeeded\"}";
        String ts = String.valueOf(fixedNow.getEpochSecond());
        String sig = "sha256=" + RuntimeAutomationWebhookSupport.hmacSha256Hex(secret, ts + ".paid-1." + body);

        var ok = service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                body, Map.of("X-ReachAI-Timestamp", ts, "X-ReachAI-Signature", sig), "paid-1"));
        assertEquals("WEBHOOK", ok.sourceType());

        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(RuntimeAutomationException.class,
                () -> service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                        body, Map.of("X-ReachAI-Timestamp", ts, "X-ReachAI-Signature", sig), "changed-id"))).status());

        // Stale timestamp outside ±300s replay window is rejected
        String staleTs = String.valueOf(fixedNow.getEpochSecond() - 600);
        String staleSig = "sha256=" + RuntimeAutomationWebhookSupport.hmacSha256Hex(secret, staleTs + ".paid-1." + body);
        RuntimeAutomationException staleEx = assertThrows(RuntimeAutomationException.class, () ->
                service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                        body, Map.of("X-ReachAI-Timestamp", staleTs, "X-ReachAI-Signature", staleSig), "paid-1")));
        assertEquals(HttpStatus.UNAUTHORIZED, staleEx.status());
        assertEquals("AUTOMATION_WEBHOOK_TIMESTAMP_EXPIRED", staleEx.code());

        // Rotate secret invalidates old signature and accepts new signature
        var rotated = service.rotateWebhookSecret(key, created.automation().revision(), actor);
        String newSecret = rotated.issuedWebhookSecret();
        assertNotNull(newSecret);
        assertNotEquals(secret, newSecret);

        assertThrows(RuntimeAutomationException.class, () ->
                service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                        body, Map.of("X-ReachAI-Timestamp", ts, "X-ReachAI-Signature", sig), "paid-1")));

        String newSig = "sha256=" + RuntimeAutomationWebhookSupport.hmacSha256Hex(newSecret, ts + ".paid-1." + body);
        var okAfterRotate = service.triggerWebhook(key, new RuntimeAutomationViews.WebhookTriggerRequest(
                body, Map.of("X-ReachAI-Timestamp", ts, "X-ReachAI-Signature", newSig), "paid-1"));
        assertEquals("PENDING", okAfterRotate.status());
    }

    @Test
    @SuppressWarnings("unchecked")
    void triggerWebhookReturnsExistingOccurrenceIdempotentlyOnConcurrentDuplicateKeyRace() {
        RuntimeAutomationMapper automationMapper = mock(RuntimeAutomationMapper.class);
        RuntimeAutomationVersionMapper versionMapper = mock(RuntimeAutomationVersionMapper.class);
        RuntimeAutomationOccurrenceMapper occurrenceMapper = mock(RuntimeAutomationOccurrenceMapper.class);
        RuntimeAutomationAttemptMapper attemptMapper = mock(RuntimeAutomationAttemptMapper.class);
        RuntimeAutomationEventMapper eventMapper = mock(RuntimeAutomationEventMapper.class);
        RuntimeAutomationEngineCommandMapper commandMapper = mock(RuntimeAutomationEngineCommandMapper.class);
        RuntimeAutomationTargetValidator targetValidator = mock(RuntimeAutomationTargetValidator.class);
        ObjectProvider<RuntimeAutomationEnginePort> engineProvider = mock(ObjectProvider.class);

        RuntimeAutomationService raceService = new RuntimeAutomationService(
                automationMapper, versionMapper, occurrenceMapper, attemptMapper, eventMapper, commandMapper,
                new RuntimeAutomationScheduleCalculator(), targetValidator, new RuntimeAutomationJsonSupport(objectMapper),
                engineProvider);

        when(engineProvider.getIfAvailable()).thenReturn(mock(RuntimeAutomationEnginePort.class));
        org.springframework.test.util.ReflectionTestUtils.setField(raceService, "enabled", true);
        String targetKey = "aut_0123456789abcdef0123456789abcdef";
        RuntimeAutomationEntity entity = new RuntimeAutomationEntity();
        entity.setId(77L);
        entity.setAutomationKey(targetKey);
        entity.setStatus("ACTIVE");
        entity.setCurrentVersionId(88L);
        entity.setTenantId("default");
        entity.setProjectId(10L);
        entity.setProjectCode("erp");
        when(automationMapper.selectOne(any())).thenReturn(entity);

        String rawSecret = "whsec_concurrent_test_secret_123456";
        RuntimeAutomationVersionEntity ver = new RuntimeAutomationVersionEntity();
        ver.setId(88L);
        ver.setAutomationId(77L);
        ver.setVersionNo(1);
        ver.setTriggerType("WEBHOOK");
        ver.setTargetType("WORKFLOW");
        ver.setTargetId("wf_order_1");
        ver.setTargetVersionId(10L);
        ver.setWebhookAuthMode("BEARER");
        ver.setWebhookSecretHash(RuntimeAutomationWebhookSupport.sha256Hex(rawSecret));
        ver.setMaxAttempts(3);
        ver.setInputJson("{}");
        ver.setPrincipalSnapshotJson("{}");
        authorize(raceService);
        ver.setTargetSnapshotJson("{\"fingerprintSha256\":\"fp\"}");
        ver.setPrincipalId("automation:" + targetKey);
        ver.setPrincipalType("SERVICE_ACCOUNT");
        ver.setRequireEmployee(false);
        ver.setRunAsUserId("platform-user:1");
        when(targetValidator.validate(any(), any(), any())).thenReturn(new RuntimeAutomationTargetValidator.TargetSnapshot(
                "WORKFLOW", "wf_order_1", 10L, 10L, "erp", Map.of(), "fp"));
        when(versionMapper.selectById(88L)).thenReturn(ver);

        RuntimeAutomationOccurrenceEntity winner = new RuntimeAutomationOccurrenceEntity();
        winner.setId(999L);
        winner.setAutomationId(77L);
        winner.setAutomationVersionId(88L);
        winner.setOccurrenceKey("webhook:77:deliv-race-1");
        winner.setSourceType("WEBHOOK");
        winner.setStatus("PENDING");
        winner.setAttemptCount(0);
        winner.setMaxAttempts(3);
        winner.setInputSnapshotJson("{\"_webhook\":{\"bodyDigest\":\"" +
                RuntimeAutomationWebhookSupport.sha256Hex("{\"event\":\"ping\"}") + "\"}}");
        when(occurrenceMapper.selectOne(any())).thenReturn(null, winner);
        when(occurrenceMapper.insert(any())).thenThrow(new DuplicateKeyException("uk_occurrence_key"));

        var idempotentView = raceService.triggerWebhook(targetKey, new RuntimeAutomationViews.WebhookTriggerRequest(
                "{\"event\":\"ping\"}",
                Map.of("authorization", "Bearer " + rawSecret),
                "deliv-race-1"));
        assertEquals(999L, idempotentView.id());
        assertEquals("webhook:77:deliv-race-1", idempotentView.occurrenceKey());
    }
}

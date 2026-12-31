package com.enterprise.ai.capability.catalog.scan;

import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.CapabilitySyncLogMapper;
import com.enterprise.ai.agent.registry.CapabilitySyncLogEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.reach.sdk.auth.ReachAiSignatureHeaders;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.RETURNS_SELF;

class CapabilitySdkSyncTriggerServiceTest {
    private final CapabilitySyncLogMapper syncLogMapper = mock(CapabilitySyncLogMapper.class);
    private static final String QUALITY = "https://gateway.example.com/quality/reachai/registry/capabilities/sync";
    private static final String STOCK = "https://gateway.example.com/reachai/registry/capabilities/sync";

    @Test
    void signsAndVerifiesOneCallbackPerServiceAndAggregatesNativeAndWrappedReceipts() {
        var fixture = new MultiServiceFixture();
        var stock = new LinkedHashMap<>(nativeResponse(2, 4));
        stock.put("instanceId", "stock-1");
        var wrapped = Map.of("success", true, "data", stock);
        fixture.reply(STOCK, wrapped);

        var result = fixture.trigger.triggerScan(7L);

        assertNull(result.instanceId());
        assertNull(result.targetUrl());
        assertEquals(5, result.capabilityCount());
        var body = result.businessResponse();
        assertEquals(5, body.get("capabilityCount"));
        assertEquals(6, body.get("httpApiCount"));
        assertEquals(2, body.get("serviceCount"));
        assertEquals(java.util.Set.of("capabilityCount", "httpApiCount", "serviceCount", "services"), body.keySet());
        assertEquals(List.of(
                Map.of("serviceCode", "quality", "instanceId", "dev-1", "targetUrl", QUALITY,
                        "capabilityCount", 3, "httpApiCount", 2, "response", nativeResponse(3, 2)),
                Map.of("serviceCode", "stock", "instanceId", "stock-1", "targetUrl", STOCK,
                        "capabilityCount", 2, "httpApiCount", 4, "response", wrapped)), body.get("services"));
        verify(fixture.builder).build();
        verify(fixture.builder).connectTimeout(java.time.Duration.ofSeconds(5));
        verify(fixture.builder).readTimeout(java.time.Duration.ofSeconds(125));
        ArgumentCaptor<HttpEntity<?>> requests = ArgumentCaptor.captor();
        verify(fixture.http, times(2)).exchange(any(String.class), eq(HttpMethod.POST), requests.capture(), eq(Map.class));
        var headers = requests.getAllValues().stream().map(HttpEntity::getHeaders).toList();
        headers.forEach(header -> assertNotNull(header.getFirst(ReachAiSignatureHeaders.HEADER_SIGNATURE)));
        assertNotEquals(headers.get(0).getFirst(ReachAiSignatureHeaders.HEADER_NONCE),
                headers.get(1).getFirst(ReachAiSignatureHeaders.HEADER_NONCE));
        verify(syncLogMapper).recordVerifiedCallback(7L, "orders", QUALITY, "dev-1", null, null);
        verify(syncLogMapper).recordVerifiedCallback(7L, "orders", STOCK, "stock-1", null, null);
    }

    @Test
    void rejectsASecondServicesMismatchedInstanceWithoutRecordingItsCallback() {
        var fixture = new MultiServiceFixture();
        fixture.reply(STOCK, nativeResponse(3, 2));
        var failure = assertThrows(CapabilitySdkSyncTriggerService.SdkSyncRequestException.class,
                () -> fixture.trigger.triggerScan(7L));
        assertEquals("SDK_SYNC_RESPONSE_INVALID", failure.code());
        assertEquals(STOCK, failure.targetUrl());
        verify(syncLogMapper).recordVerifiedCallback(7L, "orders", QUALITY, "dev-1", null, null);
        verify(syncLogMapper, never()).recordVerifiedCallback(eq(7L), eq("orders"), eq(STOCK), any(), any(), any());
    }

    @Test
    void bindsLanguageOnlyWhenThePlatformObservedTheReturnedSourceSnapshotDuringTheCallback() {
        var fixture = new MultiServiceFixture();
        fixture.project.setSdkPartitioned(false);
        var instance = fixture.instance("dev-1", """
                {"sdkLanguage":"python","contextPath":"quality"}
                """, 0);
        when(fixture.instances.selectList(any())).thenReturn(List.of(instance));
        fixture.trigger.triggerScan(7L);
        verify(syncLogMapper).recordVerifiedCallback(7L, "orders", QUALITY, "dev-1", null, null);
        when(syncLogMapper.observedSnapshot(eq(7L), eq("orders"), eq("test-sync"), eq(3), any(LocalDateTime.class)))
                .thenReturn("test-sync");
        fixture.trigger.triggerScan(7L);
        verify(syncLogMapper).recordVerifiedCallback(7L, "orders", QUALITY, "dev-1", "python", "test-sync");
    }

    @Test
    void bindsOnlyTheMatchingLatestPlatformCallbackToOneLiveInstanceBeforeReplicaGrouping() {
        var fixture = new MultiServiceFixture();
        var current = fixture.instance("dev-1", """
                {"sdkLanguage":"go","contextPath":"quality","serviceCode":"quality"}
                """, 0);
        when(fixture.instances.selectOne(any())).thenReturn(current);
        when(fixture.instances.selectList(any())).thenReturn(List.of(current));
        LocalDateTime now = LocalDateTime.now().withNano(0);
        when(syncLogMapper.lastVerifiedCallback(7L, QUALITY)).thenReturn(now);
        var log = new CapabilitySyncLogEntity();
        log.setCreatedAt(now);
        String proof = """
                {"targetUrl":"%s","instanceId":"dev-1","sdkLanguage":"go","snapshotSyncId":"test-sync"}
                """.formatted(QUALITY);
        log.setSummaryJson(proof);
        when(syncLogMapper.selectOne(any())).thenReturn(log);
        var facts = fixture.readiness.readinessFacts(fixture.project);
        assertEquals("go", facts.get("sdkCallbackLanguage"));
        assertEquals("dev-1", facts.get("sdkCallbackInstanceId"));
        assertEquals("test-sync", facts.get("sdkCallbackSnapshotSyncId"));
        for (String invalid : List.of("bad-json", proof.replace("test-sync", ""), proof.replace("dev-1", "dev-2"),
                proof.replace(QUALITY, STOCK), proof.replace("\"go\"", "\"node\""))) {
            log.setSummaryJson(invalid);
            assertFalse(fixture.readiness.readinessFacts(fixture.project).containsKey("sdkCallbackInstanceId"));
        }
        log.setSummaryJson(proof);
        log.setCreatedAt(now.minusMinutes(1));
        assertFalse(fixture.readiness.readinessFacts(fixture.project).containsKey("sdkCallbackInstanceId"));
        log.setCreatedAt(now);
        var replica = fixture.instance("dev-2", current.getMetadataJson(), 1);
        when(fixture.instances.selectList(any())).thenReturn(List.of(current, replica));
        assertFalse(fixture.readiness.readinessFacts(fixture.project).containsKey("sdkCallbackInstanceId"));
        replica.setLastHeartbeatAt(now.minusMinutes(15));
        assertEquals("dev-1", fixture.readiness.readinessFacts(fixture.project).get("sdkCallbackInstanceId"));
        current.setStatus("OFFLINE");
        assertFalse(fixture.readiness.readinessFacts(fixture.project).containsKey("sdkCallbackInstanceId"));
    }

    @Test
    void readinessRequiresEveryServiceUrlAndUsesTheLatestVerifiedTime() {
        var fixture = new MultiServiceFixture();
        LocalDateTime time = LocalDateTime.of(2026, 8, 12, 9, 0);
        when(syncLogMapper.lastVerifiedCallback(7L, QUALITY)).thenReturn(time);
        var missing = fixture.readiness.readinessFacts(fixture.project);
        assertEquals(2, missing.get("instanceCount"));
        assertEquals("WARN", missing.get("sdkCallbackStatus"));
        assertEquals(STOCK, missing.get("sdkCallbackEvidence"));
        assertEquals("PENDING", fixture.readiness.sdkAccessCheck(fixture.project).readiness().stream()
                .filter(item -> "SDK_CALLBACK_READY".equals(item.key())).findFirst().orElseThrow().status());

        when(syncLogMapper.lastVerifiedCallback(7L, STOCK)).thenReturn(time.plusMinutes(5));
        var ready = fixture.readiness.readinessFacts(fixture.project);
        assertEquals("PASS", ready.get("sdkCallbackStatus"));
        assertEquals(QUALITY + ", " + STOCK, ready.get("sdkCallbackEvidence"));
        assertEquals(time.plusMinutes(5).toString(), ready.get("sdkCallbackVerifiedAt"));
        when(syncLogMapper.lastVerifiedCallback(7L, STOCK)).thenReturn(time.minusMinutes(1));
        assertEquals(time.toString(), fixture.readiness.readinessFacts(fixture.project).get("sdkCallbackVerifiedAt"));
    }

    @Test
    void replicasWithoutServiceCodeStillUseOneUnmodifiedCallbackResponse() {
        var fixture = new MultiServiceFixture();
        fixture.project.setSdkPartitioned(false);
        var newest = fixture.instance("dev-1", "{}", 0);
        when(fixture.instances.selectList(any())).thenReturn(List.of(newest, fixture.instance("dev-2", "bad-json", 1)));
        String target = "https://gateway.example.com/project/reachai/registry/capabilities/sync";
        fixture.reply(target, nativeResponse(3, 2));
        var response = fixture.trigger.triggerScan(7L);
        assertEquals(target, response.targetUrl());
        assertEquals(nativeResponse(3, 2), response.businessResponse());
        assertFalse(response.businessResponse().containsKey("services"));
    }

    @Test
    void aPartitionedCallbackNeverUsesUnpartitionedOrMalformedRows() {
        var fixture = new MultiServiceFixture();
        when(fixture.instances.selectList(any())).thenReturn(List.of(
                fixture.instance("stray", "{}", 0),
                fixture.instance("malformed", "{", 0),
                fixture.instance("invalid", "{\"serviceCode\":123}", 0)));
        assertThrows(IllegalStateException.class, () -> fixture.trigger.triggerScan(7L));
        verify(fixture.http, never()).exchange(any(String.class), eq(HttpMethod.POST), any(HttpEntity.class), eq(Map.class));
    }

    @Test
    void noFreshHeartbeatNeverFallsBackToTheLastOnlineRow() {
        var fixture = new MultiServiceFixture();
        var stale = fixture.instance("stale", "{}", 15);
        var missing = fixture.instance("missing", "{}", 0);
        missing.setLastHeartbeatAt(null);
        when(fixture.instances.selectList(any())).thenReturn(List.of(stale, missing));
        when(fixture.instances.selectOne(any())).thenReturn(stale);
        assertThrows(IllegalStateException.class, () -> fixture.trigger.triggerScan(7L));
        verify(fixture.instances, never()).selectOne(any());
        verify(fixture.builder, never()).build();
        var facts = fixture.readiness.readinessFacts(fixture.project);
        assertEquals(false, facts.get("online"));
        assertEquals("STALE", facts.get("latestInstanceStatus"));
        assertEquals("WARN", facts.get("sdkCallbackStatus"));
    }

    private class MultiServiceFixture {
        final ScanProjectEntity project = new ScanProjectEntity();
        final ProjectInstanceMapper instances = mock(ProjectInstanceMapper.class);
        final RestTemplateBuilder builder = mock(RestTemplateBuilder.class, RETURNS_SELF);
        final RestTemplate http = mock(RestTemplate.class);
        final CapabilitySdkSyncTriggerService trigger;
        final CapabilityScanProjectReadinessService readiness;

        MultiServiceFixture() {
            ScanProjectMapper projects = mock(ScanProjectMapper.class);
            RegistrySecurityService security = mock(RegistrySecurityService.class);
            project.setId(7L);
            project.setProjectCode("orders");
            project.setName("Orders");
            project.setContextPath("/project");
            project.setSdkPartitioned(true);
            when(projects.selectById(7L)).thenReturn(project);
            var quality = instance("dev-1", "{\"serviceCode\":\" Quality \",\"contextPath\":\"/quality/\"}", 0);
            when(instances.selectOne(any())).thenReturn(quality);
            when(instances.selectList(any())).thenReturn(List.of(quality,
                    instance("dev-2", "{\"serviceCode\":\"quality\"}", 1),
                    instance("stock-1", "{\"serviceCode\":\"stock\",\"contextPath\":\"\"}", 2),
                    instance("stale", "{\"serviceCode\":\"shipping\"}", 15)));
            RegistryCredentialEntity credential = new RegistryCredentialEntity();
            credential.setAppKey("orders-key");
            credential.setAppSecret("orders-secret");
            when(security.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
            when(builder.build()).thenReturn(http);
            reply(QUALITY, nativeResponse(3, 2));
            trigger = new CapabilitySdkSyncTriggerService(projects, instances, security, builder, syncLogMapper);
            readiness = new CapabilityScanProjectReadinessService(instances, security, new ObjectMapper(), syncLogMapper);
        }

        ProjectInstanceEntity instance(String id, String metadata, int minutesAgo) {
            ProjectInstanceEntity instance = new ProjectInstanceEntity();
            instance.setInstanceId(id);
            instance.setProjectId(7L);
            instance.setProjectCode("orders");
            instance.setBaseUrl("https://gateway.example.com/");
            instance.setMetadataJson(metadata);
            instance.setStatus("ONLINE");
            instance.setLastHeartbeatAt(LocalDateTime.now().minusMinutes(minutesAgo));
            return instance;
        }

        void reply(String url, Map<String, ?> body) {
            when(http.exchange(eq(url), eq(HttpMethod.POST), any(HttpEntity.class), eq(Map.class)))
                    .thenReturn(ResponseEntity.ok(body));
        }
    }

    @Test
    void triggerScanPostsSignedRequestToLatestOnlineSdkInstance() {
        ScanProjectMapper scanProjectMapper = mock(ScanProjectMapper.class);
        ProjectInstanceMapper instanceMapper = mock(ProjectInstanceMapper.class);
        RegistrySecurityService registrySecurityService = mock(RegistrySecurityService.class);
        RestTemplateBuilder restTemplateBuilder = mock(RestTemplateBuilder.class, RETURNS_SELF);
        RestTemplate restTemplate = mock(RestTemplate.class);
        CapabilitySdkSyncTriggerService service = new CapabilitySdkSyncTriggerService(
                scanProjectMapper,
                instanceMapper,
                registrySecurityService,
                restTemplateBuilder, syncLogMapper);

        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(7L);
        project.setName("Orders");
        project.setProjectCode("orders");
        project.setBaseUrl("https://fallback.example.com");
        project.setContextPath("/orders-api");
        ProjectInstanceEntity instance = new ProjectInstanceEntity();
        instance.setId(11L);
        instance.setInstanceId("dev-1");
        instance.setProjectId(7L);
        instance.setProjectCode("orders");
        instance.setBaseUrl("https://orders.example.com");
        instance.setStatus("ONLINE");
        instance.setLastHeartbeatAt(LocalDateTime.now());
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setAppKey("orders-key");
        credential.setAppSecret("orders-secret");

        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        when(instanceMapper.selectList(any())).thenReturn(List.of(instance));
        when(registrySecurityService.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
        when(restTemplateBuilder.build()).thenReturn(restTemplate);
        when(restTemplate.exchange(
                eq("https://orders.example.com/orders-api/reachai/registry/capabilities/sync"),
                eq(HttpMethod.POST),
                any(HttpEntity.class),
                eq(Map.class)))
                .thenReturn(ResponseEntity.ok(nativeResponse(3, 0)));

        CapabilitySdkSyncTriggerService.SdkSyncTriggerResponse response = service.triggerScan(7L);
        verify(syncLogMapper).recordVerifiedCallback(7L, "orders",
                "https://orders.example.com/orders-api/reachai/registry/capabilities/sync", "dev-1", null, null);

        assertEquals(7L, response.projectId());
        assertEquals("orders", response.projectCode());
        assertEquals("dev-1", response.instanceId());
        assertEquals("https://orders.example.com/orders-api/reachai/registry/capabilities/sync", response.targetUrl());
        assertEquals(3, response.capabilityCount());
        verify(restTemplateBuilder).readTimeout(java.time.Duration.ofSeconds(125));
        assertTrue(response.businessResponse().get("registryResponse").toString().contains("\"received\":3"));

        ArgumentCaptor<HttpEntity<Map<String, Object>>> requestCaptor = ArgumentCaptor.captor();
        verify(restTemplate).exchange(
                eq("https://orders.example.com/orders-api/reachai/registry/capabilities/sync"),
                eq(HttpMethod.POST),
                requestCaptor.capture(),
                eq(Map.class));
        HttpEntity<Map<String, Object>> request = requestCaptor.getValue();
        assertEquals("orders-key", request.getHeaders().getFirst(ReachAiSignatureHeaders.HEADER_APP_KEY));
        assertNotNull(request.getHeaders().getFirst(ReachAiSignatureHeaders.HEADER_TIMESTAMP));
        assertNotNull(request.getHeaders().getFirst(ReachAiSignatureHeaders.HEADER_NONCE));
        assertNotNull(request.getHeaders().getFirst(ReachAiSignatureHeaders.HEADER_SIGNATURE));
        assertEquals(
                "reachai.registry-capability-scan-request.v1",
                request.getBody().get("schema"));
        assertEquals(7L, request.getBody().get("projectId"));
        assertEquals("orders", request.getBody().get("projectCode"));
    }

    @Test
    void reportsDisabledScanWithoutTreatingItAsAnEmptyInventory() {
        var headers = new org.springframework.http.HttpHeaders();
        headers.set("X-ReachAI-Registry-Error", "SDK_SCAN_DISABLED");
        var service = serviceFailingWith(new HttpClientErrorException(
                HttpStatus.CONFLICT, "Conflict", headers, new byte[0], null));
        var error = assertThrows(CapabilitySdkSyncTriggerService.SdkSyncRequestException.class,
                () -> service.triggerScan(7L));
        assertEquals("SDK_SCAN_DISABLED", error.code());
        assertTrue(error.getMessage().contains("scan-beans"));
    }

    @Test
    void explainsBusinessSecurityBoundaryWhenSyncCallbackIsForbidden() {
        CapabilitySdkSyncTriggerService service = serviceFailingWith(
                new HttpClientErrorException(HttpStatus.FORBIDDEN));

        CapabilitySdkSyncTriggerService.SdkSyncRequestException error = assertThrows(
                CapabilitySdkSyncTriggerService.SdkSyncRequestException.class,
                () -> service.triggerScan(7L));

        assertEquals("SDK_SYNC_AUTH_REJECTED", error.code());
        assertEquals("https://orders.example.com/orders-api/reachai/registry/capabilities/sync", error.targetUrl());
        assertTrue(error.getMessage().contains("业务登录/JWT"));
        assertTrue(error.getMessage().contains("Starter 签名校验"));
    }

    @Test
    void aTimeoutIsNotProofThatTheProjectWasUnreachableOrTheSyncRolledBack() {
        for (var cause : java.util.List.of(new java.net.SocketTimeoutException("Read timed out"),
                new java.net.http.HttpTimeoutException("request timed out"))) {
            var service = serviceFailingWith(new ResourceAccessException("I/O", cause));
            var failure = assertThrows(CapabilitySdkSyncTriggerService.SdkSyncRequestException.class,
                    () -> service.triggerScan(7L));
            assertEquals("SDK_SYNC_TIMEOUT", failure.code());
            assertTrue(failure.getMessage().contains("无法确认同步结果"));
            assertTrue(failure.getMessage().contains("能力快照"));
        }
    }

    @Test
    void explainsReachableBaseUrlWhenSyncCallbackCannotConnect() {
        CapabilitySdkSyncTriggerService service = serviceFailingWith(
                new ResourceAccessException("Connection refused"));

        CapabilitySdkSyncTriggerService.SdkSyncRequestException error = assertThrows(
                CapabilitySdkSyncTriggerService.SdkSyncRequestException.class,
                () -> service.triggerScan(7L));

        assertEquals("SDK_SYNC_TARGET_UNREACHABLE", error.code());
        assertTrue(error.getMessage().contains("ReachAI 服务端可达地址"));
        assertTrue(error.getMessage().contains("不要使用 localhost"));
    }

    @Test
    void acceptsNativeHttpOnlyReceiptWithoutRequiringAnyJavaMethods() {
        var response = serviceRespondingWith(nativeResponse(0, 50)).triggerScan(7L);
        assertEquals(0, response.capabilityCount());
        assertEquals(50, response.businessResponse().get("httpApiCount"));
    }

    @Test
    void acceptsAConfirmedEmptyInventoryInsteadOfTreatingZeroAsFailure() {
        assertEquals(0, serviceRespondingWith(nativeResponse(0, 0)).triggerScan(7L).capabilityCount());
    }

    @Test
    void rejectsAnExplicitBusinessFailureEvenWhenHttpStatusIs200WithoutEchoingItsBody() {
        Map<String, Object> failure = new LinkedHashMap<>();
        failure.put("success", false); failure.put("data", null); failure.put("code", "500");
        failure.put("message", "secret-signature-value");
        var error = assertThrows(CapabilitySdkSyncTriggerService.SdkSyncRequestException.class,
                () -> serviceRespondingWith(failure).triggerScan(7L));
        assertEquals("SDK_SYNC_BUSINESS_FAILED", error.code());
        assertTrue(!error.getMessage().contains("secret-signature-value"));
    }

    @Test
    void rejectsEmptyUnknownAndMalformedResponsesInsteadOfManufacturingZeroSuccess() {
        for (Map<String, Object> body : java.util.List.of(Map.<String, Object>of(),
                Map.<String, Object>of("capabilityCount", 0),
                Map.<String, Object>of("instanceId", "dev-1", "capabilityCount", -1, "httpApiCount", 0, "registryResponse", "{}"),
                Map.<String, Object>of("instanceId", "dev-1", "capabilityCount", 0, "httpApiCount", 50, "registryResponse", "not-json"))) {
            var error = assertThrows(CapabilitySdkSyncTriggerService.SdkSyncRequestException.class,
                    () -> serviceRespondingWith(body).triggerScan(7L));
            assertEquals("SDK_SYNC_RESPONSE_INVALID", error.code());
        }
    }

    @Test
    void rejectsAReceiptFromAnotherProjectOrInstanceAndMismatchedOperationCounts() {
        for (String field : java.util.List.of("project", "instance", "count")) {
            Map<String, Object> body = new LinkedHashMap<>(nativeResponse(0, 50));
            if ("project".equals(field)) body.put("registryResponse", body.get("registryResponse").toString().replace("\"orders\"", "\"other-project\""));
            if ("instance".equals(field)) body.put("instanceId", "other-instance");
            if ("count".equals(field)) body.put("httpApiCount", 49);
            assertEquals("SDK_SYNC_RESPONSE_INVALID", assertThrows(CapabilitySdkSyncTriggerService.SdkSyncRequestException.class,
                    () -> serviceRespondingWith(body).triggerScan(7L)).code());
        }
    }

    @Test
    void zeroHttpCountsStillRequireConsistentRegistryEvidence() {
        var zero = new LinkedHashMap<>(nativeResponse(2, 0));
        zero.put("registryResponse", zero.get("registryResponse").toString().replace("\"supported\":true", "\"supported\":false"));
        assertEquals(2, serviceRespondingWith(zero).triggerScan(7L).capabilityCount());
        for (String field : List.of("missing", "mismatch", "absentSummary")) {
            var invalid = new LinkedHashMap<>(zero);
            if ("missing".equals(field)) invalid.remove("httpApiCount");
            if ("mismatch".equals(field)) invalid.put("registryResponse", nativeResponse(2, 1).get("registryResponse"));
            if ("absentSummary".equals(field)) invalid.put("registryResponse",
                    "{\"syncId\":\"test-sync\",\"projectId\":7,\"projectCode\":\"orders\",\"received\":2}");
            assertEquals("SDK_SYNC_RESPONSE_INVALID", assertThrows(CapabilitySdkSyncTriggerService.SdkSyncRequestException.class,
                    () -> serviceRespondingWith(invalid).triggerScan(7L)).code());
        }
    }

    @Test
    void acceptsAnExplicitSuccessWrapperOnlyWhenItsDataContainsAValidNativeReceipt() {
        var response = serviceRespondingWith(Map.of("success", true, "code", "200", "data", nativeResponse(0, 50))).triggerScan(7L);
        assertEquals(0, response.capabilityCount());
    }

    private static Map<String, Object> nativeResponse(int methods, int httpApis) {
        String receipt = "{\"syncId\":\"test-sync\",\"projectId\":7,\"projectCode\":\"orders\",\"received\":" + methods
                + ",\"httpApis\":{\"supported\":true,\"received\":" + httpApis + ",\"observed\":" + httpApis + ",\"removed\":0}}";
        return Map.of("instanceId", "dev-1", "capabilityCount", methods, "httpApiCount", httpApis, "registryResponse", receipt);
    }

    private CapabilitySdkSyncTriggerService serviceRespondingWith(Map<String, Object> body) {
        return serviceWithOutcome(body, null);
    }

    private CapabilitySdkSyncTriggerService serviceFailingWith(RestClientException failure) {
        return serviceWithOutcome(null, failure);
    }

    private CapabilitySdkSyncTriggerService serviceWithOutcome(Map<String, Object> body, RestClientException failure) {
        ScanProjectMapper scanProjectMapper = mock(ScanProjectMapper.class);
        ProjectInstanceMapper instanceMapper = mock(ProjectInstanceMapper.class);
        RegistrySecurityService registrySecurityService = mock(RegistrySecurityService.class);
        RestTemplateBuilder restTemplateBuilder = mock(RestTemplateBuilder.class, RETURNS_SELF);
        RestTemplate restTemplate = mock(RestTemplate.class);

        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(7L);
        project.setName("Orders");
        project.setProjectCode("orders");
        project.setBaseUrl("https://fallback.example.com");
        project.setContextPath("/orders-api");
        ProjectInstanceEntity instance = new ProjectInstanceEntity();
        instance.setId(11L);
        instance.setInstanceId("dev-1");
        instance.setProjectId(7L);
        instance.setProjectCode("orders");
        instance.setBaseUrl("https://orders.example.com");
        instance.setStatus("ONLINE");
        instance.setLastHeartbeatAt(LocalDateTime.now());
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setAppKey("orders-key");
        credential.setAppSecret("orders-secret");

        when(scanProjectMapper.selectById(7L)).thenReturn(project);
        when(instanceMapper.selectList(any())).thenReturn(List.of(instance));
        when(registrySecurityService.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
        when(restTemplateBuilder.build()).thenReturn(restTemplate);
        var exchange = when(restTemplate.exchange(
                eq("https://orders.example.com/orders-api/reachai/registry/capabilities/sync"),
                eq(HttpMethod.POST),
                any(HttpEntity.class),
                eq(Map.class)));
        if (failure != null) exchange.thenThrow(failure); else exchange.thenReturn(ResponseEntity.ok(body));

        return new CapabilitySdkSyncTriggerService(
                scanProjectMapper,
                instanceMapper,
                registrySecurityService,
                restTemplateBuilder, syncLogMapper);
    }
}

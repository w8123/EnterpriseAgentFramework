package com.enterprise.ai.capability.catalog.scan;

import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.CapabilitySyncLogMapper;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.reach.sdk.auth.ReachAiSignatureHeaders;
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
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.RETURNS_SELF;

class CapabilitySdkSyncTriggerServiceTest {
    private final CapabilitySyncLogMapper syncLogMapper = mock(CapabilitySyncLogMapper.class);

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
        when(instanceMapper.selectOne(any())).thenReturn(instance);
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
                "https://orders.example.com/orders-api/reachai/registry/capabilities/sync", "dev-1");

        assertEquals(7L, response.projectId());
        assertEquals("orders", response.projectCode());
        assertEquals("dev-1", response.instanceId());
        assertEquals("https://orders.example.com/orders-api/reachai/registry/capabilities/sync", response.targetUrl());
        assertEquals(3, response.capabilityCount());
        verify(restTemplateBuilder).readTimeout(java.time.Duration.ofSeconds(125));
        assertTrue(response.businessResponse().get("registryResponse").toString().contains("\"received\":3"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<HttpEntity<Map<String, Object>>> requestCaptor = ArgumentCaptor.forClass(HttpEntity.class);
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
        when(instanceMapper.selectOne(any())).thenReturn(instance);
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

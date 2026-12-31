package com.enterprise.ai.capability.internal;

import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationClaims;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class StarterMvcHttpCapabilityInvokerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void routesMultiServiceStarterMvcHttpApiByServiceCodeAndSignsRouteBoundEmployeeToken() throws Exception {
        String hash = "f".repeat(64);
        String qualifiedName = "http-api:erp:default:" + hash;
        JsonNode acceptedContract = MAPPER.readTree("""
                {
                  "identity": {
                    "method": "GET",
                    "routeTemplate": "/quality-svc/api/issues/{issueId}",
                    "mappingConditions": { "consumes": [], "produces": ["application/json"], "conditions": [] }
                  },
                  "parameters": [
                    { "name": "issueId", "location": "PATH", "required": true, "schema": { "type": "integer" } },
                    { "name": "tags", "location": "QUERY", "required": false, "schema": { "type": "array", "items": { "type": "string" } } }
                  ],
                  "requestBody": null,
                  "responses": [
                    { "status": "200", "schema": { "type": "object" }, "contentTypes": ["application/json"] }
                  ],
                  "authentication": { "state": "UNKNOWN", "schemes": [], "requiredHeaderNames": [] },
                  "sideEffect": "READ_ONLY"
                }
                """);

        HttpApiCatalogService.ApiSummary summary = new HttpApiCatalogService.ApiSummary(
                10L, qualifiedName, 7L, "erp", "default", "GET", "/quality-svc/api/issues/{issueId}",
                "ACCEPTED", true, null, hash, hash, "1".repeat(64), 1, List.of("STARTER_MVC"), "admin", LocalDateTime.now());
        HttpApiCatalogService.SourceView source = new HttpApiCatalogService.SourceView(
                99L, "STARTER_MVC", "mvc@quality:abc123", "mvc:com.demo.IssueController#detail",
                null, hash, "DISCOVERED", LocalDateTime.now(), true, null,
                LocalDateTime.now(), true, LocalDateTime.now(), acceptedContract);
        HttpApiCatalogService.ApiDetail detail = new HttpApiCatalogService.ApiDetail(
                summary, acceptedContract, acceptedContract, List.of(source));

        HttpApiCatalogService httpApis = mock(HttpApiCatalogService.class);
        when(httpApis.detailByQualifiedName(qualifiedName)).thenReturn(detail);

        ProjectInstanceEntity hrInstance = new ProjectInstanceEntity();
        hrInstance.setProjectId(7L);
        hrInstance.setProjectCode("erp");
        hrInstance.setStatus("ONLINE");
        hrInstance.setBaseUrl("http://127.0.0.1:28086");
        hrInstance.setLastHeartbeatAt(LocalDateTime.now());
        hrInstance.setMetadataJson("{\"serviceCode\":\"hr\"}");

        ProjectInstanceEntity qualityInstance = new ProjectInstanceEntity();
        qualityInstance.setProjectId(7L);
        qualityInstance.setProjectCode("erp");
        qualityInstance.setStatus("ONLINE");
        // Includes duplicate trailing contextPath to verify deduplication
        qualityInstance.setBaseUrl("http://127.0.0.1:28085/quality-svc");
        qualityInstance.setLastHeartbeatAt(LocalDateTime.now());
        qualityInstance.setMetadataJson("{\"serviceCode\":\"quality\",\"contextPath\":\"/quality-svc\"}");

        ProjectInstanceMapper instances = mock(ProjectInstanceMapper.class);
        when(instances.selectList(any())).thenReturn(List.of(hrInstance, qualityInstance));

        RegistryCredentialEntity cred = new RegistryCredentialEntity();
        cred.setAppKey("ak_erp");
        cred.setAppSecret("sec_erp_987654321");
        RegistrySecurityService security = mock(RegistrySecurityService.class);
        when(security.findPrimaryActiveCredential("erp")).thenReturn(Optional.of(cred));

        CapabilityHttpToolInvocation[] captured = new CapabilityHttpToolInvocation[1];
        CapabilityHttpToolInvoker transport = invocation -> {
            captured[0] = invocation;
            return Map.of("statusCode", 200, "body", Map.of("code", 200, "data", Map.of("issueId", 88, "title", "渗漏水整改")));
        };

        ScanProjectMapper projects = mock(ScanProjectMapper.class);
        ScanProjectEntity project = new ScanProjectEntity();
        project.setId(7L);
        project.setProjectCode("erp");
        project.setBaseUrl("http://127.0.0.1:28087");
        when(projects.selectById(7L)).thenReturn(project);
        StarterMvcHttpCapabilityInvoker starterInvoker = new StarterMvcHttpCapabilityInvoker(
                httpApis, transport, security, instances, projects, MAPPER);
        CapabilityInvocationAssetResolver resolver = new CapabilityInvocationAssetResolver(
                mock(BusinessMethodCatalogService.class), httpApis);
        CapabilityInvocationApplicationService app = new CapabilityInvocationApplicationService(
                resolver, new CapabilityInvocationPolicyChain(), new CapabilityInvokerRegistry(List.of(starterInvoker)));

        CapabilityInvocationRequest request = CapabilityInvocationRequest.fromRuntime(qualifiedName, Map.of(
                "invocationId", "inv-starter-1",
                "input", Map.of("issueId", "88", "tags", "URGENT"),
                "context", Map.of("tenantId", "default", "externalUserId", "emp_77", "roles", List.of("AUDITOR")),
                "constraints", Map.of("expectedContractHash", hash, "expectedProjectCode", "erp")
        ));

        CapabilityInvocationResponse response = app.invoke(request);
        assertEquals(CapabilityInvocationStatus.SUCCEEDED, response.status());
        assertNotNull(captured[0]);
        assertEquals("GET", captured[0].method());
        assertEquals("http://127.0.0.1:28085/quality-svc/api/issues/88?tags=URGENT", captured[0].url());
        assertNull(captured[0].payload());

        @SuppressWarnings("unchecked")
        Map<String, Object> headers = (Map<String, Object>) captured[0].metadata().get("headers");
        String token = (String) headers.get(ReachAiInvocationToken.HEADER_NAME);
        assertNotNull(token);
        ReachAiInvocationClaims verified = ReachAiInvocationToken.verifyHttpApi(
                "sec_erp_987654321", token, "erp", "GET", "/quality-svc/api/issues/88", System.currentTimeMillis());
        assertEquals("emp_77", verified.getExternalUserId());
        assertEquals("GET /quality-svc/api/issues/88", verified.getRoute());

        captured[0] = null;
        for (String key : List.of("mvc@:key", "mvc@/invalid:key", "mvc@quality", "mvc@quality:", "mvc:", "unknown")) {
            var invalid = new HttpApiCatalogService.SourceView(
                    99L, "STARTER_MVC", key, "mvc:com.demo.IssueController#detail",
                    null, hash, "DISCOVERED", LocalDateTime.now(), true, null,
                    LocalDateTime.now(), true, LocalDateTime.now(), acceptedContract);
            when(httpApis.detailByQualifiedName(qualifiedName)).thenReturn(new HttpApiCatalogService.ApiDetail(
                    summary, acceptedContract, acceptedContract, List.of(invalid)));
            var rejected = app.invoke(request);
            assertEquals("STARTER_MVC_SOURCE_INVALID", rejected.code(), key);
            assertFalse(rejected.retryable());
            assertNull(captured[0], key);
        }
        verify(projects, never()).selectById(any());
        var single = new HttpApiCatalogService.SourceView(
                99L, "STARTER_MVC", "mvc:abc123", "mvc:com.demo.IssueController#detail",
                null, hash, "DISCOVERED", LocalDateTime.now(), true, null,
                LocalDateTime.now(), true, LocalDateTime.now(), acceptedContract);
        when(httpApis.detailByQualifiedName(qualifiedName)).thenReturn(new HttpApiCatalogService.ApiDetail(
                summary, acceptedContract, acceptedContract, List.of(single)));
        assertEquals(CapabilityInvocationStatus.SUCCEEDED, app.invoke(request).status());
        assertEquals("http://127.0.0.1:28087/quality-svc/api/issues/88?tags=URGENT", captured[0].url());
    }
}

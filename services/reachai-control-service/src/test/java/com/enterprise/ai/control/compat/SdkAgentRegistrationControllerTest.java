package com.enterprise.ai.control.compat;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.internalauth.ProjectRequestAuthHeaders;
import com.enterprise.ai.control.agentskill.AgentSkillBindingSnapshotAssembler;
import com.enterprise.ai.control.agentskill.AgentSkillCatalogService;
import com.enterprise.ai.control.resources.GrantedProjectModelCatalog;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import com.enterprise.ai.control.resources.ProjectResourceGrants;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SdkAgentRegistrationControllerTest {
    @Test void attestsProjectModelAndFixedSkillsBeforeForwardingDefinitions() throws Exception {
        var json = new ObjectMapper();
        var verifier = mock(CapabilityProjectRequestVerificationGateway.class);
        var runtime = mock(RuntimeProxyClient.class);
        var signer = mock(InternalServiceAuthSigner.class);
        var catalog = mock(AgentSkillCatalogService.class);
        var snapshots = mock(AgentSkillBindingSnapshotAssembler.class);
        var grants = new ProjectResourceGrants();
        var grant = new ProjectResourceGrants.Project();
        grant.setProjectId(7L);
        grant.setModels(Map.of("refund", new ProjectResourceGrants.ModelGrant("model-instance-1", true, false)));
        grant.setExecutors(Map.of("analyze", "ANALYZE_READONLY"));
        grants.getProjects().put("orders", grant);
        var modelCatalog = mock(GrantedProjectModelCatalog.class);
        when(modelCatalog.resolveGrantedProjectModel("orders", "model-instance-1")).thenReturn("model-instance-1");
        var attempts = mock(SdkAgentRegistrationAttempts.class);
        var attempt = new SdkAgentRegistrationAttempts.Attempt(1, 1);
        when(attempts.begin(7L, "orders", "assistant", 1, "refund")).thenReturn(attempt);
        var controller = new SdkAgentRegistrationController(verifier, runtime, signer, catalog, snapshots, json, grants, modelCatalog, attempts);
        String path = "/api/registry/projects/orders/agents/sync";
        var sources = Map.of("sourceVersion", 2, "ownerEnabled", false, "systems", List.of(Map.of(
                "projectId", 8, "projectCode", "erp", "scope", Map.of("projectCode", "erp", "mode", "ALL", "follow", "READ"))),
                "writeRequests", List.of(Map.of("projectId", 8, "projectCode", "erp",
                        "sourceKind", "CAPABILITY", "sourceRef", "erp.refund")));
        var market = List.of(Map.of("connectionId", 17, "connectionRevision", 4,
                "operationId", 20, "sourceRevision", "b".repeat(64)));
        byte[] body = json.writeValueAsBytes(Map.of("agents", List.of(Map.of("code", "assistant", "revision", 1,
                "model", "refund", "managedExecutor", "analyze", "skills", Map.of("acme/refunds", "1.2"),
                "workflows", List.of("refund-check"), "businessDiscovery", sources, "marketTools", market))));
        var request = new MockHttpServletRequest("POST", path);
        request.addHeader(ProjectRequestAuthHeaders.BODY_SHA256, InternalServiceHmac.bodySha256Hex(body));
        var project = new CapabilityProjectRequestVerificationGateway.VerifiedProject(7L, "orders", 8L);
        when(verifier.verify(any())).thenReturn(project);
        when(catalog.projectVersionByName("orders", "acme/refunds", "1.2"))
                .thenReturn(new AgentSkillCatalogService.VersionReference(11L, 22L));
        when(snapshots.assembleForAiCodingProject(Map.of("skills", List.of(
                Map.of("skillId", 11L, "skillVersionId", 22L, "required", true))), "orders"))
                .thenReturn(Map.of("skills", List.of(Map.of("skillVersionId", 22L, "catalogStatus", "PUBLISHED"))));
        when(signer.sign(eq("POST"), eq("/internal/runtime/registry/projects/orders/agents/sync"), eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL),
                eq("orders"), eq("credential:8"), any())).thenReturn(Map.of("verified", "signature"));
        when(runtime.syncAgentDefinitions(anyString(), any(), any())).thenReturn(ResponseEntity.ok(Map.of("items",
                List.of(Map.of("code", "assistant", "revision", 1, "status", "CREATED")))));
        assertEquals(200, controller.sync(request, "orders", body).getStatusCode().value());
        verify(attempts).finish(7L, "assistant", attempt, 1, "REGISTERED");
        var payload = ArgumentCaptor.forClass(byte[].class);
        verify(runtime).syncAgentDefinitions(eq("orders"), eq(Map.of("verified", "signature")), payload.capture());
        var forwarded = json.readTree(payload.getValue());
        assertEquals(7L, forwarded.path("projectId").asLong());
        assertEquals("model-instance-1", forwarded.at("/agents/0/model").asText());
        assertEquals("PUBLISHED", forwarded.at("/agents/0/skills/0/catalogStatus").asText());
        assertEquals(json.valueToTree(sources), forwarded.at("/agents/0/businessDiscovery"));
        assertEquals(json.valueToTree(market), forwarded.at("/agents/0/marketTools"));
        verify(signer).sign(eq("POST"), eq("/internal/runtime/registry/projects/orders/agents/sync"), eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL),
                eq("orders"), eq("credential:8"), eq(payload.getValue()));
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> controller.sync(request, "orders", new byte[0])).getStatusCode().value());
        verify(attempts, times(1)).begin(anyLong(), anyString(), anyString(), anyLong(), any());
        grant.setExecutors(Map.of("analyze", "WORKSPACE_PATCH"));
        assertDiagnostic(controller.sync(request, "orders", body), 403, "SDK_AGENT_EXECUTOR_GRANT_REQUIRED");
        grant.setModels(Map.of());
        assertDiagnostic(controller.sync(request, "orders", body), 403, "SDK_AGENT_MODEL_GRANT_REQUIRED");
        verify(attempts).finish(7L, "assistant", attempt, 1, "SDK_AGENT_MODEL_GRANT_REQUIRED");
        grant.setModels(Map.of("refund", new ProjectResourceGrants.ModelGrant("model-instance-1", false, true)));
        assertDiagnostic(controller.sync(request, "orders", body), 403, "SDK_AGENT_MODEL_GRANT_REQUIRED");
        grant.setModels(Map.of("refund", new ProjectResourceGrants.ModelGrant("model-instance-1", true, false)));
        doThrow(new IllegalArgumentException("private upstream details"))
                .when(modelCatalog).resolveGrantedProjectModel("orders", "model-instance-1");
        assertDiagnostic(controller.sync(request, "orders", body), 409, "SDK_AGENT_MODEL_UNAVAILABLE");
        var catalogRefusal = mock(FeignException.class);
        when(catalogRefusal.status()).thenReturn(401);
        doThrow(catalogRefusal).when(modelCatalog).resolveGrantedProjectModel("orders", "model-instance-1");
        assertDiagnostic(controller.sync(request, "orders", body), 503, "SDK_AGENT_MODEL_CATALOG_UNAVAILABLE");
        when(catalogRefusal.status()).thenReturn(404);
        assertDiagnostic(controller.sync(request, "orders", body), 409, "SDK_AGENT_MODEL_UNAVAILABLE");
        verifyNoMoreInteractions(runtime);

        grant.setExecutors(Map.of("analyze", "ANALYZE_READONLY"));
        doReturn("model-instance-1").when(modelCatalog).resolveGrantedProjectModel("orders", "model-instance-1");
        var blocked = new SdkAgentRegistrationController.Definition("blocked", 3L, "Blocked", "", "private",
                "missing", null, List.of(), Map.of(), List.of(), Map.of(), null, List.of());
        var rejected = new SdkAgentRegistrationAttempts.Attempt(3, 1);
        when(attempts.begin(7L, "orders", "blocked", 3, "missing")).thenReturn(rejected);
        var original = json.readValue(body, SdkAgentRegistrationController.Input.class).agents().get(0);
        byte[] mixed = json.writeValueAsBytes(Map.of("agents", List.of(blocked, original)));
        var mixedRequest = new MockHttpServletRequest("POST", path);
        mixedRequest.addHeader(ProjectRequestAuthHeaders.BODY_SHA256, InternalServiceHmac.bodySha256Hex(mixed));
        assertDiagnostic(controller.sync(mixedRequest, "orders", mixed), 403, "SDK_AGENT_MODEL_GRANT_REQUIRED");
        verify(attempts).finish(7L, "blocked", rejected, 3, "SDK_AGENT_MODEL_GRANT_REQUIRED");
        verify(attempts, times(2)).finish(7L, "assistant", attempt, 1, "REGISTERED");
    }

    private static void assertDiagnostic(ResponseEntity<Object> response, int status, String code) {
        assertEquals(status, response.getStatusCode().value());
        assertEquals(code, response.getHeaders().getFirst("X-ReachAI-Registry-Error"));
        assertEquals(code, ((Map<?, ?>) response.getBody()).get("code"));
        assertFalse(response.getBody().toString().contains("private upstream details"));
    }
}

package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformPrincipal;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.enterprise.ai.control.identity.PlatformPermissions.AGENT_EVALUATE;
import static com.enterprise.ai.control.identity.PlatformPermissions.WORKFLOW_READ;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ControlAgentEvalPublicControllerTest {

    @Test
    void attestsEvalOpsActorAndRemovesCallerControlledExecutionFields() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        MockHttpServletRequest request = authenticatedRequest(42L, "alice");
        Map<String, Object> maliciousVariant = new LinkedHashMap<>();
        maliciousVariant.put("key", "candidate");
        maliciousVariant.put("displayName", "Candidate");
        maliciousVariant.put("role", "CANDIDATE");
        maliciousVariant.put("configVersionId", 12L);
        maliciousVariant.put("targetSnapshotId", 999L);
        maliciousVariant.put("targetFingerprint", "forged");
        maliciousVariant.put("evaluationPolicy", Map.of("allowExternalCalls", true));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", "other-tenant");
        body.put("createdBy", "forged-actor");
        body.put("targetType", "AGENT");
        body.put("targetId", "agent-1");
        body.put("datasetVersionId", 8L);
        body.put("targetSnapshotId", 777L);
        body.put("targetFingerprint", "forged-top-level");
        body.put("evaluationPolicy", Map.of("mode", "UNSAFE"));
        body.put("evalContext", Map.of("mode", "NONE"));
        body.put("__runtimeEvalExecutionContext", Map.of("mode", "NONE"));
        body.put("variants", List.of(maliciousVariant));
        ResponseEntity<Object> response = ResponseEntity.accepted().body(Map.of("id", 1L));
        when(runtimeProxyClient.createEvalOpsExperiment(any())).thenReturn(response);

        assertEquals(response, controller.createEvalOpsExperiment(request, body));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(runtimeProxyClient).createEvalOpsExperiment(captor.capture());
        Map<String, Object> forwarded = captor.getValue();
        assertEquals("default", forwarded.get("tenantId"));
        assertEquals("platform:42:alice", forwarded.get("createdBy"));
        assertFalse(forwarded.containsKey("targetSnapshotId"));
        assertFalse(forwarded.containsKey("targetFingerprint"));
        assertFalse(forwarded.containsKey("evaluationPolicy"));
        assertFalse(forwarded.containsKey("evalContext"));
        assertFalse(forwarded.containsKey("__runtimeEvalExecutionContext"));
        assertEquals("agent-1", forwarded.get("targetId"));

        Object variants = forwarded.get("variants");
        assertTrue(variants instanceof List<?>);
        assertEquals(List.of(Map.of(
                "key", "candidate",
                "displayName", "Candidate",
                "role", "CANDIDATE",
                "configVersionId", 12L)), variants);
    }

    @Test
    void rejectsLegacyVariantKeyEvenWhenItMatchesTheCurrentKey() {
        var runtime = mock(RuntimeProxyClient.class);
        var controller = new RuntimeControllerFixture(runtime).build();
        var request = authenticatedRequest(42L, "alice");
        var baseline = Map.of("key", "baseline", "role", "BASELINE", "configVersionId", 11L);
        var nullAlias = new LinkedHashMap<String, Object>();
        nullAlias.put("key", "candidate");
        nullAlias.put("variantKey", null);
        for (var variant : List.of(Map.of("variantKey", "candidate"),
                Map.of("key", "candidate", "variantKey", "candidate"),
                Map.of("key", "candidate", "variantKey", "different"),
                nullAlias, Map.of("role", "CANDIDATE"), Map.of("key", " "))) {
            var body = Map.<String, Object>of("targetType", "AGENT", "targetId", "agent-1",
                    "datasetVersionId", 8L, "variants", List.of(baseline, variant));
            assertEquals(400, assertThrows(ResponseStatusException.class,
                    () -> controller.createEvalOpsExperiment(request, body)).getStatusCode().value());
        }
        verify(runtime, never()).createEvalOpsExperiment(any());
    }

    @Test
    void workflowVariantsUseKeyOnInputAndPreserveVariantKeyOnOutput() {
        var runtime = mock(RuntimeProxyClient.class);
        var controller = new RuntimeControllerFixture(runtime).build();
        var request = scopedRequest(controller, AGENT_EVALUATE, WORKFLOW_READ);
        when(runtime.getWorkflow("wf_1")).thenReturn(ResponseEntity.ok(Map.of("id", "wf_1", "projectCode", "erp")));
        var baseline = Map.of("key", "baseline", "role", "BASELINE", "workflowVersionId", 11L);
        var candidate = Map.of("key", "candidate", "role", "CANDIDATE", "workflowVersionId", 12L);
        var response = Map.of("variants", List.of(Map.of("variantKey", "baseline"), Map.of("variantKey", "candidate")));
        when(runtime.createEvalOpsExperiment(any())).thenReturn(ResponseEntity.accepted().body(response));
        var result = controller.createEvalOpsExperiment(request, Map.of("targetType", "WORKFLOW",
                "targetId", "wf_1", "datasetVersionId", 8L, "variants", List.of(baseline, candidate)));
        verify(runtime).createEvalOpsExperiment(argThat(command ->
                List.of(baseline, candidate).equals(command.get("variants"))));
        assertEquals(response, result.getBody());
    }

    @Test
    void rejectsEvalOpsMutationWithoutPlatformSession() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.createEvalOpsDataset(new MockHttpServletRequest(), Map.of(
                        "targetId", "agent-1",
                        "name", "smoke")));
        verify(runtimeProxyClient, never()).createEvalOpsDataset(any());
    }

    @Test
    void rejectsAmbiguousOrMissingTargetsBeforeLookupForBothMutations() {
        var runtime = mock(RuntimeProxyClient.class);
        var controller = new RuntimeControllerFixture(runtime).build();
        var request = scopedRequest(controller, AGENT_EVALUATE, WORKFLOW_READ);
        for (var body : List.<Map<String,Object>>of(
                Map.of("targetType", "WORKFLOW", "workflowId", "wf_1", "agentId", "wf_2"),
                Map.of("targetType", "AGENT", "agentId", "wf_orders"),
                Map.of("targetId", "wf_1"),
                Map.of("targetType", "AGENT", "targetId", "a1", "agentId", "a2"),
                Map.of("targetType", "WORKFLOW", "projectCode", "erp"),
                Map.of("targetType", "AGENT", "targetId", "a1", "workflowDraftRevision", "r1"),
                Map.of("targetType", "other", "targetId", "x"))) {
            assertEquals(400, assertThrows(ResponseStatusException.class,
                    () -> controller.createEvalOpsExperiment(request, body)).getStatusCode().value());
            assertEquals(400, assertThrows(ResponseStatusException.class,
                    () -> controller.createEvalOpsDataset(request, body)).getStatusCode().value());
        }
        verifyNoInteractions(runtime);
    }

    @Test
    void workflowEvaluationRequiresReadAndEvaluationOnTheResolvedProject() {
        var runtime = mock(RuntimeProxyClient.class);
        var controller = new RuntimeControllerFixture(runtime).build();
        when(runtime.getWorkflow("wf_1")).thenReturn(ResponseEntity.ok(Map.of("id", "wf_1", "projectCode", "erp")));
        var body = Map.<String,Object>of("targetType", "WORKFLOW", "targetId", "wf_1",
                "projectCode", "erp", "workflowDraftRevision", "r1");
        for (String permission : List.of(AGENT_EVALUATE, WORKFLOW_READ)) {
            var request = scopedRequest(controller, permission);
            assertEquals(403, assertThrows(ResponseStatusException.class,
                    () -> controller.createEvalOpsExperiment(request, body)).getStatusCode().value());
            assertEquals(403, assertThrows(ResponseStatusException.class,
                    () -> controller.listEvalOpsDatasets("wf_1", "WORKFLOW")).getStatusCode().value());
        }
        verify(runtime, never()).createEvalOpsExperiment(any());
        verify(runtime, never()).listEvalOpsDatasets(any(), any(), any());
    }

    @Test
    void forwardsTheSameWorkflowAndRevisionThatWereAuthorized() {
        var runtime = mock(RuntimeProxyClient.class);
        var controller = new RuntimeControllerFixture(runtime).build();
        var request = scopedRequest(controller, AGENT_EVALUATE, WORKFLOW_READ);
        when(runtime.getWorkflow("wf_1")).thenReturn(ResponseEntity.ok(Map.of("id", "wf_1", "projectCode", "erp")));
        controller.createEvalOpsExperiment(request, Map.of("targetType", " workflow ", "targetId", " wf_1 ",
                "projectCode", "erp", "workflowDraftRevision", "r1"));
        verify(runtime).createEvalOpsExperiment(argThat(command -> "WORKFLOW".equals(command.get("targetType"))
                && "wf_1".equals(command.get("targetId")) && !command.containsKey("workflowId")
                && "r1".equals(command.get("workflowDraftRevision"))));
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> controller.listEvalOpsDatasets("wf_1", null)).getStatusCode().value());
        controller.listEvalOpsDatasets("wf_1", "WORKFLOW");
        controller.listEvalOpsExperiments("wf_1", "workflow");
        verify(runtime).listEvalOpsDatasets("default", "wf_1", "WORKFLOW");
        verify(runtime).listEvalOpsExperiments("default", "wf_1", "WORKFLOW");
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> controller.createEvalOpsDataset(
                request, Map.of("targetType", "WORKFLOW", "targetId", "wf_1", "projectCode", "other")))
                .getStatusCode().value());
        verify(runtime, never()).createEvalOpsDataset(any());
    }

    @Test
    void explicitAgentTargetWithWorkflowPrefixResolvesToCanonicalAgentId() {
        var runtime = mock(RuntimeProxyClient.class);
        var gateway = mock(RuntimeTrustedAgentExecutionGateway.class);
        var controller = new RuntimeControllerFixture(runtime).execution(gateway).build();
        var request = scopedRequest(controller, AGENT_EVALUATE);
        when(gateway.executionTarget("wf_orders")).thenReturn(ResponseEntity.ok(Map.of("id", "a1", "projectCode", "erp")));
        controller.createEvalOpsDataset(request, Map.of("targetType", "AGENT", "targetId", "wf_orders"));
        verify(runtime).createEvalOpsDataset(argThat(command -> "AGENT".equals(command.get("targetType"))
                && "a1".equals(command.get("targetId")) && !command.containsKey("agentId")));
        controller.listEvalOpsExperiments("wf_orders", "AGENT");
        verify(runtime).listEvalOpsExperiments("default", "a1", "AGENT");
        verify(runtime, never()).getWorkflow(any());
    }

    @Test
    void failedOrMismatchedOwnerLookupCannotAuthorizeReadOrWrite() {
        var runtime = mock(RuntimeProxyClient.class);
        var controller = new RuntimeControllerFixture(runtime).build();
        var request = scopedRequest(controller, AGENT_EVALUATE, WORKFLOW_READ);
        when(runtime.getWorkflow("wf_1")).thenReturn(ResponseEntity.notFound().build());
        when(runtime.getWorkflow("wf_2")).thenReturn(ResponseEntity.ok(Map.of("id", "wf_3", "projectCode", "erp")));
        when(runtime.getWorkflow("wf_4")).thenReturn(ResponseEntity.ok(Map.of("id", "wf_4", "projectCode", "finance")));
        for (String id : List.of("wf_1", "wf_2", "wf_4")) {
            assertEquals(403, assertThrows(ResponseStatusException.class,
                    () -> controller.listEvalOpsExperiments(id, "WORKFLOW")).getStatusCode().value());
            assertEquals(403, assertThrows(ResponseStatusException.class,
                    () -> controller.createEvalOpsExperiment(request, Map.of("targetType", "WORKFLOW", "targetId", id)))
                    .getStatusCode().value());
        }
        verify(runtime, never()).listEvalOpsExperiments(any(), any(), any());
    }

    @Test
    void globalListKeepsAbsentFiltersAndRequiresGlobalEvaluationPermission() {
        var runtime = mock(RuntimeProxyClient.class);
        var controller = new RuntimeControllerFixture(runtime).build();
        var access = mock(RuntimeManagementAccess.class);
        controller.setRuntimeManagementAccess(access);
        controller.listEvalOpsDatasets(null, null);
        controller.listEvalOpsExperiments(null, null);
        verify(access, org.mockito.Mockito.times(2)).requireProject(AGENT_EVALUATE, null, null);
        verify(runtime).listEvalOpsDatasets("default", null, null);
        verify(runtime).listEvalOpsExperiments("default", null, null);
        verify(runtime, never()).createEvalOpsExperiment(any());
    }

    private MockHttpServletRequest scopedRequest(ControlRuntimePublicController controller, String... permissions) {
        var request = authenticatedRequest(42L, "alice");
        var actor = (PlatformAuthenticatedSession) request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        var grants = List.of(permissions).stream().map(p -> new PlatformPermissionGrant(p, "PROJECT", "erp")).toList();
        var scoped = new PlatformAuthenticatedSession(actor.user(), actor.sessionId(), actor.expiresAt(),
                List.of("OPERATOR"), List.of(permissions), grants);
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, scoped);
        // Only the servlet session lookup is stubbed. Project grants use the production authorization logic.
        var access = spy(new RuntimeManagementAccess(null, null));
        doReturn(scoped).when(access).require(AGENT_EVALUATE);
        controller.setRuntimeManagementAccess(access);
        return request;
    }

    private MockHttpServletRequest authenticatedRequest(Long userId, String username) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(userId);
        user.setUsername(username);
        PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "session-" + userId,
                LocalDateTime.now().plusHours(1),
                List.of("PLATFORM_ADMIN"),
                List.of("*"),
                List.of());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session);
        return request;
    }
}

package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.resources.SdkAgentDependencies;
import com.enterprise.ai.common.resources.SdkAgentDependencies.Method;
import com.enterprise.ai.common.resources.SdkAgentDependencies.Workflow;
import com.enterprise.ai.control.resources.GrantedProjectModelCatalog;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.resources.ProjectResourceGrants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SdkAgentReadinessControllerTest {
    private final RuntimeManagementAccess access = mock(RuntimeManagementAccess.class);
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final RuntimeAgentDraftGateway drafts = mock(RuntimeAgentDraftGateway.class);
    private final CapabilityProjectOnboardingClient capabilities = mock(CapabilityProjectOnboardingClient.class);
    private final ProjectResourceGrants grants = mock(ProjectResourceGrants.class);
    private final GrantedProjectModelCatalog models = mock(GrantedProjectModelCatalog.class);
    private final PlatformAuthenticatedSession session = mock(PlatformAuthenticatedSession.class);
    private final SdkAgentReadinessController controller = new SdkAgentReadinessController(access, runtime, drafts, capabilities, grants, models);
    private final Workflow flow = new Workflow("order-status", "w1", "订单状态", 2L, "DRAFT", null, false, List.of("release-1"),
            List.of(new Method("lookup", "mall:lookup", "NOT_READY", "policy-v2"), new Method("other", "mall:accepted", "ACCEPTED", null)));

    @BeforeEach void project() {
        when(access.require(PlatformPermissions.AGENT_READ)).thenReturn(session);
        when(runtime.getAgent("a1")).thenReturn(ResponseEntity.ok(Map.of("id", "a1", "projectId", 1L,
                "projectCode", "mall", "definitionAuthority", "SDK")));
        when(drafts.sdkDependencies("a1", 1L, "mall", session)).thenReturn(facts("mall"));
        when(grants.requireDefinitionModel(1L, "mall", "customer-service")).thenReturn("m1");
    }

    SdkAgentDependencies facts(String project) {
        return new SdkAgentDependencies("a1", 1L, project, 2L, "DRAFT", true, "customer-service", "m1", List.of(flow));
    }

    @Test void identifiesPendingMethodAndCurrentlyGrantedModelWithoutPublishing() {
        when(capabilities.getBusinessMethodStates(1L, List.of("mall:lookup"))).thenReturn(Map.of("projectId", 1,
                "items", List.of(Map.of("name", "mall:lookup", "state", "PENDING_REVIEW"))));
        var result = controller.readiness("a1").getBody();
        assertNotNull(result);
        assertEquals("AVAILABLE", result.model().status());
        assertEquals(List.of("PENDING_REVIEW", "ACCEPTED"), result.workflows().get(0).methods().stream().map(Method::status).toList());
        assertEquals(List.of("release-1"), result.workflows().get(0).pinnedVersions());
        assertEquals("policy-v2", result.workflows().get(0).methods().get(0).implementationRevision());
        verify(models).resolveGrantedProjectModel("mall", "m1");
    }

    @Test void changedGrantAndWrongProjectCapabilityEvidenceDoNotLookReady() {
        when(grants.requireDefinitionModel(1L, "mall", "customer-service")).thenReturn("m2");
        when(capabilities.getBusinessMethodStates(1L, List.of("mall:lookup"))).thenReturn(Map.of("projectId", 9,
                "items", List.of(Map.of("name", "mall:lookup", "state", "NOT_SYNCED"))));
        var result = controller.readiness("a1").getBody();
        assertNotNull(result);
        assertEquals("GRANT_CHANGED", result.model().status());
        assertEquals("UNKNOWN", result.workflows().get(0).methods().get(0).status());
        verifyNoInteractions(models);
    }

    @Test void missingDefinitionGrantIsNotReadyEvenForAnUnchangedTarget() {
        when(grants.requireDefinitionModel(1L, "mall", "customer-service"))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals("NOT_GRANTED", controller.readiness("a1").getBody().model().status());
        verifyNoInteractions(models);
    }

    @Test void refusesAnUnverifiedDependencyOwner() {
        when(drafts.sdkDependencies("a1", 1L, "mall", session)).thenReturn(facts("private"));
        assertEquals(HttpStatus.BAD_GATEWAY, assertThrows(ResponseStatusException.class, () -> controller.readiness("a1")).getStatusCode());
        verifyNoInteractions(capabilities, grants);
    }

    @Test void workflowScopeMustBeGrantedBeforeReadingDependencies() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(access)
                .requireProject(session, PlatformPermissions.WORKFLOW_READ, 1L, "mall");
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, () -> controller.readiness("a1")).getStatusCode());
        verifyNoInteractions(drafts, capabilities, grants);
    }
}

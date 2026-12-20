package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformConsolePermissionPolicy;
import com.enterprise.ai.control.identity.PlatformConsoleRoutePolicy;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ConsoleWorkflowExecutionsControllerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void consolePolicyAdmitsPromptsAndWorkflowExecutionGovernanceRoutes() {
        assertEquals(PlatformConsoleRoutePolicy.CredentialDomain.PLATFORM_SESSION,
                PlatformConsoleRoutePolicy.credentialDomainFor("/api/prompts"));
        assertEquals(PlatformConsoleRoutePolicy.CredentialDomain.PLATFORM_SESSION,
                PlatformConsoleRoutePolicy.credentialDomainFor("/api/prompts/refund_summary/render"));
        assertEquals(PlatformConsoleRoutePolicy.CredentialDomain.PLATFORM_SESSION,
                PlatformConsoleRoutePolicy.credentialDomainFor("/api/runops/workflow-executions/exec_1/checkpoints"));

        var promptRule = PlatformConsolePermissionPolicy.ruleFor("/api/prompts/refund_summary/render").orElseThrow();
        var execRule = PlatformConsolePermissionPolicy.ruleFor("/api/runops/workflow-executions/exec_1/state").orElseThrow();

        PlatformAuthenticatedSession devSession = sessionFor("proj_demo",
                PlatformPermissions.WORKFLOW_READ, PlatformPermissions.WORKFLOW_WRITE);
        assertTrue(PlatformConsolePermissionPolicy.admits(promptRule, "POST", "/api/prompts/refund_summary/render", devSession));
        assertTrue(PlatformConsolePermissionPolicy.admits(execRule, "GET", "/api/runops/workflow-executions/exec_1/checkpoints", devSession));
        assertTrue(PlatformConsolePermissionPolicy.admits(execRule, "POST", "/api/runops/workflow-executions/exec_1/state", devSession));
    }

    @Test
    void forwardsSignedCheckpointsStateUpdateAndFeedbackAndBlocksUnauthorizedProject() throws Exception {
        InternalServiceAuthSigner signer = mock(InternalServiceAuthSigner.class);
        RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
        PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
        when(signer.sign(any(), any(), eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION),
                eq("proj_demo"), any(), any()))
                .thenReturn(Map.of(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_CONTROL));
        when(runtime.listProjectWorkflowCheckpoints(eq("exec_1001"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("executionId", "exec_1001", "items", List.of(Map.of("checkpointId", "cp_1")))));
        when(runtime.updateProjectWorkflowExecutionState(eq("exec_1001"), any(), any()))
                .thenReturn(ResponseEntity.ok(Map.of("executionId", "exec_fork_2", "forked", true)));
        when(runtime.submitProjectWorkflowFeedback(eq("exec_1001"), any(), any()))
                .thenReturn(ResponseEntity.ok(Map.of("id", 7L, "key", "correctness", "score", 1.0)));

        ConsoleWorkflowExecutionsController controller =
                new ConsoleWorkflowExecutionsController(signer, runtime, audit, mapper);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        PlatformAuthenticatedSession authorized = sessionFor("proj_demo",
                PlatformPermissions.WORKFLOW_READ, PlatformPermissions.WORKFLOW_WRITE);
        PlatformAuthenticatedSession otherProjectOnly = sessionFor("proj_other",
                PlatformPermissions.WORKFLOW_READ, PlatformPermissions.WORKFLOW_WRITE);

        // 1. Authorized checkpoint listing
        mvc.perform(get("/api/runops/workflow-executions/exec_1001/checkpoints")
                        .param("projectCode", "proj_demo")
                        .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, authorized))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.executionId").value("exec_1001"))
                .andExpect(jsonPath("$.data.items[0].checkpointId").value("cp_1"));

        // 2. Cross-project access denied (403)
        mvc.perform(get("/api/runops/workflow-executions/exec_1001/checkpoints")
                        .param("projectCode", "proj_demo")
                        .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, otherProjectOnly))
                .andExpect(status().isForbidden());

        // 3. Time-travel state update + fork
        mvc.perform(post("/api/runops/workflow-executions/exec_1001/state")
                        .contentType(MediaType.APPLICATION_JSON)
                        .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, authorized)
                        .content("""
                                {
                                  "projectCode": "proj_demo",
                                  "checkpointId": "cp_1",
                                  "values": {"approvedAmount": 88},
                                  "forkAndRun": true,
                                  "interruptBefore": ["final_answer"]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.forked").value(true));

        // 4. Console human feedback submission
        mvc.perform(post("/api/runops/workflow-executions/exec_1001/feedback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, authorized)
                        .content("""
                                {
                                  "projectCode": "proj_demo",
                                  "key": "correctness",
                                  "score": 1.0,
                                  "comment": "Verified accurate refund quote"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.key").value("correctness"));

        verify(runtime).listProjectWorkflowCheckpoints(eq("exec_1001"), any());
        verify(runtime).updateProjectWorkflowExecutionState(eq("exec_1001"), any(), any());
        var bodyCaptor = org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(runtime).submitProjectWorkflowFeedback(eq("exec_1001"), any(), bodyCaptor.capture());
        assertTrue(new String(bodyCaptor.getValue(), java.nio.charset.StandardCharsets.UTF_8).contains("\"source\":\"HUMAN_REVIEW\""));
    }

    private static PlatformAuthenticatedSession sessionFor(String projectCode, String... perms) {
        PlatformPrincipal principal = new PlatformPrincipal(42L, "alice", "Alice");
        List<PlatformPermissionGrant> grants = java.util.Arrays.stream(perms)
                .map(p -> new PlatformPermissionGrant(p, "PROJECT", projectCode))
                .toList();
        return new PlatformAuthenticatedSession(
                principal, "sess_1", LocalDateTime.now().plusHours(2),
                List.of("DEVELOPER"), List.of(perms), grants);
    }
}

package com.enterprise.ai.control.aicoding.application;

import com.enterprise.ai.control.aicoding.application.AiCodingHandoffApplicationService.ClaimLease;
import com.enterprise.ai.control.aicoding.persistence.AiCodingTaskEntity;
import com.enterprise.ai.control.aicoding.persistence.AiCodingTaskHandoffEntity;
import com.enterprise.ai.control.aicoding.persistence.AiCodingTaskMapper;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiCodingConnectionClaimServiceTest {
    private final AiCodingTaskMapper tasks = mock(AiCodingTaskMapper.class);
    private final AiCodingHandoffApplicationService handoffs = mock(AiCodingHandoffApplicationService.class);
    private final AiCodingConnectionClaimService service = new AiCodingConnectionClaimService(tasks, handoffs);
    private final ConnectionIdentity identity = new ConnectionIdentity(41L, "CLAUDE_CODE", new PlatformAuthenticatedSession(
            new PlatformPrincipal(7L, "builder", "Builder"), "s", LocalDateTime.now().plusHours(1), List.of(), List.of(), List.of()));

    private AiCodingTaskEntity task(String createdBy) {
        AiCodingTaskEntity task = new AiCodingTaskEntity();
        task.setTaskId("T-1");
        task.setExecutorProvider("CODEX");
        task.setExecutionStatus("READY");
        task.setCreatedBy(createdBy);
        when(tasks.selectById("T-1")).thenReturn(task);
        return task;
    }

    @Test
    void claimActivatesTheIssuedHandoffForThisConnectionAndReturnsOnlyTheLease() {
        task("someone");
        AiCodingTaskHandoffEntity issued = new AiCodingTaskHandoffEntity();
        issued.setHandoffId("h1");
        issued.setActivationStatus("ISSUED");
        when(handoffs.latest("T-1")).thenReturn(issued);
        LocalDateTime lease = LocalDateTime.now().plusMinutes(5);
        when(handoffs.activateForConnection(eq("h1"), any(), eq(41L))).thenReturn(
                new ClaimLease(lease.plusDays(1), lease));

        var view = service.claim("T-1", " rhc_code ", identity);

        verify(handoffs).activateForConnection("h1", "rhc_code", 41L);
        assertEquals(lease.plusDays(1), view.tokenExpiresAt());
        assertEquals(lease, view.leaseExpiresAt());
    }

    @Test
    void claimWithoutAWaitingCodeIsRefused() {
        task("someone");
        when(handoffs.latest("T-1")).thenReturn(null);
        ResponseStatusException refused = assertThrows(ResponseStatusException.class,
                () -> service.claim("T-1", "rhc_code", identity));
        assertEquals(409, refused.getStatusCode().value());
    }

    @Test
    void onlyTheCreatorMayClaimWithoutACode() {
        task("someone-else");
        ResponseStatusException refused = assertThrows(ResponseStatusException.class,
                () -> service.claimAsCreator("T-1", identity));
        assertEquals(403, refused.getStatusCode().value());
        verify(handoffs, never()).issueForConnection(any(), any());

        task("builder");
        when(handoffs.issueForConnection("T-1", "builder")).thenReturn(
                new AiCodingHandoffApplicationService.ConnectionActivation("h2", "rhc_auto"));
        when(handoffs.activateForConnection(eq("h2"), any(), eq(41L))).thenReturn(
                new ClaimLease(LocalDateTime.now(), LocalDateTime.now()));
        service.claimAsCreator("T-1", identity);
        verify(handoffs).activateForConnection(eq("h2"), any(), eq(41L));
    }

    @Test
    void creatorCanRecoverAnExpiredClaimOnTheSameConnection() {
        task("builder");
        AiCodingTaskHandoffEntity expired = new AiCodingTaskHandoffEntity();
        expired.setActivationStatus("ACTIVATED");
        expired.setClientSessionRef("mcp-connection:41");
        expired.setTokenExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(handoffs.latest("T-1")).thenReturn(expired);
        when(handoffs.issueForConnection("T-1", "builder")).thenReturn(
                new AiCodingHandoffApplicationService.ConnectionActivation("h2", "rhc_auto"));
        when(handoffs.activateForConnection(eq("h2"), any(), eq(41L))).thenReturn(
                new ClaimLease(LocalDateTime.now(), LocalDateTime.now()));
        service.claimAsCreator("T-1", identity);
        verify(handoffs).activateForConnection(eq("h2"), any(), eq(41L));
    }

    @Test
    void creatorCannotTakeOverAnotherConnectionsExpiredClaim() {
        task("builder");
        AiCodingTaskHandoffEntity expired = new AiCodingTaskHandoffEntity();
        expired.setActivationStatus("ACTIVATED");
        expired.setClientSessionRef("mcp-connection:42");
        expired.setTokenExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(handoffs.latest("T-1")).thenReturn(expired);
        assertThrows(ResponseStatusException.class, () -> service.claimAsCreator("T-1", identity));
        verify(handoffs, never()).issueForConnection(any(), any());
    }

    @Test
    void otherMcpToolCanActivateAnOtherTask() {
        AiCodingTaskEntity task = task("builder");
        task.setExecutorProvider("OTHER");
        when(handoffs.issueForConnection("T-1", "builder")).thenReturn(
                new AiCodingHandoffApplicationService.ConnectionActivation("h2", "rhc_auto"));
        when(handoffs.activateForConnection(eq("h2"), any(), eq(41L))).thenReturn(
                new ClaimLease(LocalDateTime.now(), LocalDateTime.now()));
        service.claimAsCreator("T-1", identity);
        verify(handoffs).activateForConnection("h2", "rhc_auto", 41L);
    }
}

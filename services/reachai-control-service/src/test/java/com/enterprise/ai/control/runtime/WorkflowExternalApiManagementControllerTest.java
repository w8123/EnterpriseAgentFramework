package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowExternalApiManagementControllerTest {

    private RuntimeManagementAccess access;
    private RuntimeProxyClient runtimeProxyClient;
    private ControlWorkflowApiKeyMapper keys;
    private WorkflowExternalApiManagementController controller;
    private PlatformAuthenticatedSession session;

    @BeforeEach
    void setUp() {
        access = mock(RuntimeManagementAccess.class);
        runtimeProxyClient = mock(RuntimeProxyClient.class);
        var authorization = new WorkflowExternalApiAuthorization(access, runtimeProxyClient);
        keys = mock(ControlWorkflowApiKeyMapper.class);
        var gates = mock(ControlWorkflowApiAccessMapper.class);
        var existing = new ControlWorkflowApiAccessEntity();
        existing.setWorkflowId("wf_1");
        existing.setEnabled(false);
        existing.setCreatedByUserId(7L);
        when(gates.lockById("wf_1")).thenReturn(existing);
        var externalApiService = new WorkflowExternalApiAccessService(gates,
                mock(PlatformAuthAuditService.class), keys, authorization);
        controller = new WorkflowExternalApiManagementController(access, externalApiService);
        session = new PlatformAuthenticatedSession(
                new PlatformPrincipal(7L, "dev", "Dev"),
                "sess_1",
                LocalDateTime.now().plusHours(1),
                List.of("DEVELOPER"),
                List.of(PlatformPermissions.WORKFLOW_READ, PlatformPermissions.WORKFLOW_PUBLISH),
                List.of());
    }

    @Test
    void getAccessRequiresWorkflowReadAndProjectScope() {
        ResponseEntity<Object> wc = ResponseEntity.ok(Map.of(
                "workflowId", "wf_1",
                "projectId", 10L,
                "projectCode", "erp",
                "name", "库存查询",
                "keySlug", "stock",
                "activeVersion", Map.of("id", 5L, "version", "2.1.0-rc1")));
        when(access.require(PlatformPermissions.WORKFLOW_READ)).thenReturn(session);
        when(runtimeProxyClient.workflowWorkingCopy("wf_1")).thenReturn(wc);
        var res = controller.getAccess("wf_1");
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertEquals("wf_1", res.getBody().workflowId());
        assertEquals(5L, res.getBody().activeVersionId());
        assertEquals("2.1.0-rc1", res.getBody().activeVersion());
        verify(access).requireAction(session, PlatformPermissions.WORKFLOW_READ, "wf_1", 10L, "erp");
    }

    @Test
    void updateEnabledRequiresWorkflowPublish() {
        ResponseEntity<Object> wc = ResponseEntity.ok(Map.of(
                "workflowId", "wf_1",
                "name", "全局流程",
                "keySlug", "global_wf"));
        when(access.require(PlatformPermissions.WORKFLOW_PUBLISH)).thenReturn(session);
        when(runtimeProxyClient.workflowWorkingCopy("wf_1")).thenReturn(wc);
        var enabledRes = controller.updateEnabled("wf_1",
                new WorkflowExternalApiManagementController.UpdateEnabledRequest(true));
        assertEquals(HttpStatus.OK, enabledRes.getStatusCode());
        verify(access).requireAction(session, PlatformPermissions.WORKFLOW_PUBLISH, "wf_1", null, null);

        assertTrue(enabledRes.getBody().enabled());

        ResponseStatusException badReq = assertThrows(ResponseStatusException.class,
                () -> controller.updateEnabled("wf_1",
                        new WorkflowExternalApiManagementController.UpdateEnabledRequest(null)));
        assertEquals(HttpStatus.BAD_REQUEST, badReq.getStatusCode());
    }

    @Test
    void multiKeyEndpointsEnforceReadAndPublishPermissions() {
        ResponseEntity<Object> wc = ResponseEntity.ok(Map.of(
                "workflowId", "wf_1",
                "projectId", 10L,
                "projectCode", "erp",
                "name", "库存查询",
                "keySlug", "stock"));
        when(access.require(PlatformPermissions.WORKFLOW_READ)).thenReturn(session);
        when(access.require(PlatformPermissions.WORKFLOW_PUBLISH)).thenReturn(session);
        when(runtimeProxyClient.workflowWorkingCopy("wf_1")).thenReturn(wc);

        var key = new ControlWorkflowApiKeyEntity();
        key.setKeyId("wfk_0123456789abcdef01234567");
        key.setWorkflowId("wf_1");
        key.setName("ERP生产");
        when(keys.listByWorkflow("wf_1")).thenReturn(List.of(key));
        when(keys.findByWorkflowAndKeyId("wf_1", key.getKeyId())).thenReturn(key);
        var listRes = controller.listKeys("wf_1");
        assertEquals(HttpStatus.OK, listRes.getStatusCode());
        assertEquals(1, listRes.getBody().size());

        var createRes = controller.createKey("wf_1",
                new WorkflowExternalApiManagementController.CreateKeyRequest("ERP生产", 30, null, 100));
        assertEquals(HttpStatus.CREATED, createRes.getStatusCode());
        assertEquals("ERP生产", createRes.getBody().key().name());

        var revokeRes = controller.revokeKey("wf_1", "wfk_0123456789abcdef01234567");
        assertEquals(HttpStatus.OK, revokeRes.getStatusCode());
        verify(access, org.mockito.Mockito.times(2)).requireAction(session,
                PlatformPermissions.WORKFLOW_PUBLISH, "wf_1", 10L, "erp");
    }

    @Test
    void mismatchedOrMalformedRuntimeIdentityCannotIssueAKey() {
        when(access.require(PlatformPermissions.WORKFLOW_PUBLISH)).thenReturn(session);
        for (var body : List.of(Map.of("workflowId", "other"), Map.of("workflowId", "wf_1", "id", "other"),
                Map.of("workflowId", "wf_1", "projectId", "invalid"))) {
            when(runtimeProxyClient.workflowWorkingCopy("wf_1")).thenReturn(ResponseEntity.ok(body));
            var error = assertThrows(ResponseStatusException.class, () -> controller.createKey("wf_1",
                    new WorkflowExternalApiManagementController.CreateKeyRequest("test", null, null, null)));
            assertEquals(HttpStatus.BAD_GATEWAY, error.getStatusCode());
        }
        verifyNoInteractions(keys);
    }
}

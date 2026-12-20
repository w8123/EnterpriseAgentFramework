package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowExternalApiManagementControllerTest {

    private RuntimeManagementAccess access;
    private RuntimeProxyClient runtimeProxyClient;
    private WorkflowExternalApiAccessService externalApiService;
    private WorkflowExternalApiManagementController controller;
    private PlatformAuthenticatedSession session;

    @BeforeEach
    void setUp() {
        access = mock(RuntimeManagementAccess.class);
        runtimeProxyClient = mock(RuntimeProxyClient.class);
        externalApiService = mock(WorkflowExternalApiAccessService.class);
        controller = new WorkflowExternalApiManagementController(access, runtimeProxyClient, externalApiService);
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
                "activeVersion", Map.of("id", 5L, "versionNo", 2)));
        when(access.require(PlatformPermissions.WORKFLOW_READ)).thenReturn(session);
        when(runtimeProxyClient.workflowWorkingCopy("wf_1")).thenReturn(wc);
        var view = new WorkflowExternalApiAccessService.AccessView(
                "wf_1", 10L, "erp", "库存查询", "stock", false, false, null, 0, null, null, true, 5L, 2,
                "/api/v1/workflows/wf_1");
        when(externalApiService.getAccess(any())).thenReturn(view);

        var res = controller.getAccess("wf_1");
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertEquals("wf_1", res.getBody().workflowId());
        verify(access).requireResponseProject(session, PlatformPermissions.WORKFLOW_READ, wc);
    }

    @Test
    void updateEnabledAndRotateRequireWorkflowPublish() {
        ResponseEntity<Object> wc = ResponseEntity.ok(Map.of(
                "workflowId", "wf_1",
                "name", "全局流程",
                "keySlug", "global_wf"));
        when(access.require(PlatformPermissions.WORKFLOW_PUBLISH)).thenReturn(session);
        when(runtimeProxyClient.workflowWorkingCopy("wf_1")).thenReturn(wc);
        var view = new WorkflowExternalApiAccessService.AccessView(
                "wf_1", null, null, "全局流程", "global_wf", true, true, "rwk_1234...abcd", 1,
                LocalDateTime.now(), null, false, null, null, "/api/v1/workflows/wf_1");
        when(externalApiService.updateEnabled(eq(session), any(), eq(true)))
                .thenReturn(new WorkflowExternalApiAccessService.AccessMutationResult(view, "rwk_" + "a".repeat(64)));
        when(externalApiService.rotateSecret(eq(session), any()))
                .thenReturn(new WorkflowExternalApiAccessService.AccessMutationResult(view, "rwk_" + "b".repeat(64)));

        var enabledRes = controller.updateEnabled("wf_1",
                new WorkflowExternalApiManagementController.UpdateEnabledRequest(true));
        assertEquals(HttpStatus.OK, enabledRes.getStatusCode());
        verify(access).requireResponseProject(session, PlatformPermissions.WORKFLOW_PUBLISH, wc);

        var rotatedRes = controller.rotateSecret("wf_1");
        assertEquals(HttpStatus.OK, rotatedRes.getStatusCode());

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

        var keyView = new WorkflowExternalApiAccessService.KeyView(
                "wfk_0123456789abcdef01234567", "wf_1", "ERP生产", "rwk_1234...abcd",
                100, LocalDateTime.now().plusDays(30), null, null, LocalDateTime.now(), true);
        when(externalApiService.listKeys(any())).thenReturn(List.of(keyView));
        when(externalApiService.createKey(eq(session), any(), eq("ERP生产"), any(), eq(100)))
                .thenReturn(new WorkflowExternalApiAccessService.KeyCreationResult(keyView, "rwk_" + "c".repeat(64)));
        when(externalApiService.revokeKey(eq(session), any(), eq("wfk_0123456789abcdef01234567")))
                .thenReturn(keyView);

        var listRes = controller.listKeys("wf_1");
        assertEquals(HttpStatus.OK, listRes.getStatusCode());
        assertEquals(1, listRes.getBody().size());

        var createRes = controller.createKey("wf_1",
                new WorkflowExternalApiManagementController.CreateKeyRequest("ERP生产", 30, null, 100));
        assertEquals(HttpStatus.CREATED, createRes.getStatusCode());
        assertEquals("ERP生产", createRes.getBody().key().name());

        var revokeRes = controller.revokeKey("wf_1", "wfk_0123456789abcdef01234567");
        assertEquals(HttpStatus.OK, revokeRes.getStatusCode());
    }
}

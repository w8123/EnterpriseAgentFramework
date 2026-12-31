package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionRequest;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeWorkflowWebhookDispatcherTest {
    private final WorkflowHttpClient transport = mock(WorkflowHttpClient.class);
    private final RuntimeWorkflowWebhookDispatcher dispatcher = new RuntimeWorkflowWebhookDispatcher(
            new ObjectMapper());
    private final RuntimeWorkflowWebhookDispatcher.CallbackConfig callback =
            new RuntimeWorkflowWebhookDispatcher.CallbackConfig("https://fixture.invalid/test", "fixture", "standard", null, false);
    private final RuntimeWorkflowWebhookDispatcher.ApprovalNotification approval =
            new RuntimeWorkflowWebhookDispatcher.ApprovalNotification("ix_7", "title", "body", "wf-1",
                    "fixture", "sales", "employee", "reviewers", null, "/callback");

    @org.junit.jupiter.api.BeforeEach
    void configureTransport() {
        dispatcher.setEgressPolicy(mock(com.enterprise.ai.runtime.execution.http.WorkflowHttpEgressPolicy.class));
        dispatcher.setWorkflowHttpClient(transport);
    }

    private HttpExecutionResult response(int status, String code, String exception) {
        return new HttpExecutionResult(status == 200, code, status, Map.of(), "", null, "text/plain",
                10L, 0, 0, "fixture", false, exception);
    }

    @Test
    void lostResponseAndServerErrorDoNotResendPosts() {
        when(transport.execute(any())).thenReturn(response(0, "RUNTIME_HTTP_TIMEOUT", "SocketTimeoutException"),
                response(503, "HTTP_STATUS", null), response(200, "OK", null));
        assertFalse(dispatcher.deliverApprovalNotificationSync(callback, approval));
        var view = new RuntimeProjectWorkflowExecutionService.ExecutionView(
                "exec-1", "trace-1", "sales", "wf-1", "summary", 1L,
                "COMPLETED", true, false, "DONE", "done", null, null, null,
                null, Map.of(), null, "2026-12-06T03:00:00Z", "2026-12-06T03:00:01Z", "request", "business");
        assertFalse(dispatcher.deliverSync(callback, "workflow.completed", view));
        verify(transport, times(2)).execute(any());
    }

    @Test
    void connectionRefusalAndRateLimitRetryOnlyTheirOwnNotificationWithStableIdentifier() {
        when(transport.execute(any())).thenReturn(response(0, "RUNTIME_HTTP_CONNECT_FAILED", "ConnectException"),
                response(200, "OK", null), response(429, "THROTTLED", null), response(200, "OK", null));
        assertTrue(dispatcher.deliverApprovalNotificationSync(callback, approval));
        assertTrue(dispatcher.deliverApprovalNotificationSync(callback, approval));
        var request = ArgumentCaptor.forClass(HttpExecutionRequest.class);
        verify(transport, times(4)).execute(request.capture());
        var id = request.getAllValues().get(0).headers().get("X-ReachAI-Delivery-Id");
        assertNotNull(id);
        assertTrue(request.getAllValues().stream().allMatch(r -> id.equals(r.headers().get("X-ReachAI-Delivery-Id"))));
    }
}

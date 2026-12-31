package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.workflow.WorkflowDeletionReceipts;
import com.enterprise.ai.control.client.runtime.WorkflowDeletionReceiptClient;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.*;

class WorkflowDeletionReconcilerTest {
    private final WorkflowDeletionReceiptClient runtime = mock(WorkflowDeletionReceiptClient.class);
    private final WorkflowExternalApiAccessService access = mock(WorkflowExternalApiAccessService.class);
    private final ResourceAccessService resources = mock(ResourceAccessService.class);
    private final ObjectMapper json = new ObjectMapper();
    private final WorkflowDeletionReconciler consumer = new WorkflowDeletionReconciler(runtime,
            new InternalServiceAuthSigner("unit-test"), access, resources, json);

    @Test
    void acknowledgesOnlySuccessfulDeletionsAndRetriesAfterLostAcknowledgement() {
        var receipts = new WorkflowDeletionReceipts(List.of("wf_a", "wf_b", "wf_c"));
        when(runtime.workflowDeletionReceipts(anyMap())).thenAnswer(call -> {
            checkIdentity(call.getArgument(0), new byte[0]);
            return ResponseEntity.ok(receipts);
        });
        doThrow(new IllegalStateException()).doNothing().when(access).applyDeletionReceipt("wf_a");
        doThrow(new IllegalStateException()).doNothing().when(resources).unregister("WORKFLOW", "wf_b");
        var attempts = new java.util.ArrayList<List<String>>();
        when(runtime.acknowledgeWorkflowDeletions(anyMap(), any(byte[].class))).thenAnswer(call -> {
            byte[] body = call.getArgument(1);
            checkIdentity(call.getArgument(0), body);
            attempts.add(json.readValue(body, WorkflowDeletionReceipts.class).workflowIds());
            if (attempts.size() == 1) throw new IllegalStateException("lost acknowledgement");
            return ResponseEntity.noContent().build();
        });

        consumer.reconcile();
        verify(resources, never()).unregister("WORKFLOW", "wf_a");
        consumer.reconcile();
        assertEquals(List.of(List.of("wf_c"), receipts.workflowIds()), attempts);
        verify(resources, times(2)).unregister("WORKFLOW", "wf_c");
    }

    @Test
    void emptyInvalidOrFailedReceiptReadsNeverRemoveAccess() {
        var valid = new WorkflowDeletionReceipts(List.of("wf_1"));
        when(runtime.workflowDeletionReceipts(anyMap()))
                .thenThrow(new IllegalStateException("disconnected"))
                .thenReturn(ResponseEntity.notFound().build())
                .thenReturn(ResponseEntity.status(503).body(valid))
                .thenReturn(ResponseEntity.ok(new WorkflowDeletionReceipts(null)))
                .thenReturn(ResponseEntity.ok(new WorkflowDeletionReceipts(List.of())))
                .thenReturn(ResponseEntity.ok(new WorkflowDeletionReceipts(List.of("wf_1", "../invalid"))))
                .thenReturn(ResponseEntity.ok(new WorkflowDeletionReceipts(List.of("wf_1", "wf_1"))))
                .thenReturn(ResponseEntity.ok(new WorkflowDeletionReceipts(
                        java.util.stream.IntStream.range(0, 101).mapToObj(i -> "wf_" + i).toList())));
        for (int i = 0; i < 8; i++) consumer.reconcile();
        verifyNoInteractions(access, resources);
        verify(runtime, never()).acknowledgeWorkflowDeletions(anyMap(), any());
    }

    private void checkIdentity(Map<String, String> headers, byte[] bytes) {
        assertEquals(InternalServiceAuthHeaders.CALLER_CONTROL, headers.get(InternalServiceAuthHeaders.CALLER));
        assertEquals(InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_DELETION,
                headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE));
        assertEquals(InternalServiceAuthHeaders.CALLER_CONTROL, headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID));
        assertEquals("default", headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID));
        assertEquals(InternalServiceHmac.bodySha256Hex(bytes), headers.get(InternalServiceAuthHeaders.BODY_SHA256));
    }
}

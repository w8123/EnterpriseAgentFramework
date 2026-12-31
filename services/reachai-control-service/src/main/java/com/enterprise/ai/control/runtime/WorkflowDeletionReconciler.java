package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.workflow.WorkflowDeletionReceipts;
import com.enterprise.ai.control.client.runtime.WorkflowDeletionReceiptClient;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Map;

/** Pull committed deletions. A missing workflow, a timeout or an HTTP error is never a receipt. */
@Component
@RequiredArgsConstructor
@Slf4j
class WorkflowDeletionReconciler {
    private final WorkflowDeletionReceiptClient runtime;
    private final InternalServiceAuthSigner signer;
    private final WorkflowExternalApiAccessService access;
    private final ResourceAccessService resources;
    private final ObjectMapper json;

    @Scheduled(initialDelay = 30000, fixedDelay = 30000)
    void reconcile() {
        if (!signer.secretConfigured()) return;
        try {
            var response = runtime.workflowDeletionReceipts(sign("GET", WorkflowDeletionReceipts.LIST_PATH, new byte[0]));
            var receipts = response.getBody();
            if (!HttpStatus.OK.equals(response.getStatusCode()) || receipts == null || receipts.workflowIds() == null) {
                throw new IllegalStateException("Invalid deletion receipt response");
            }
            if (receipts.workflowIds().isEmpty()) return;
            if (!receipts.validBatch()) throw new IllegalStateException("Invalid deletion receipt batch");

            // No surrounding transaction. Both proxied calls must have committed before acknowledging.
            var completed = new ArrayList<String>();
            for (String id : receipts.workflowIds()) {
                try {
                    access.applyDeletionReceipt(id);
                    resources.unregister("WORKFLOW", id);
                    completed.add(id);
                } catch (RuntimeException failure) {
                    log.warn("Workflow deletion {} still pending ({})", id, failure.getClass().getSimpleName());
                }
            }
            if (completed.isEmpty()) return;
            byte[] body = json.writeValueAsBytes(new WorkflowDeletionReceipts(completed));
            var ack = runtime.acknowledgeWorkflowDeletions(sign("POST", WorkflowDeletionReceipts.ACK_PATH, body), body);
            if (!HttpStatus.NO_CONTENT.equals(ack.getStatusCode())) {
                throw new IllegalStateException("Unconfirmed deletion receipt acknowledgement");
            }
        } catch (RuntimeException | JsonProcessingException failure) {
            log.warn("Workflow deletion reconciliation will retry ({})", failure.getClass().getSimpleName());
        }
    }

    private Map<String, String> sign(String method, String path, byte[] bytes) {
        return signer.sign(method, path, InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_DELETION,
                "default", InternalServiceAuthHeaders.CALLER_CONTROL, bytes);
    }
}

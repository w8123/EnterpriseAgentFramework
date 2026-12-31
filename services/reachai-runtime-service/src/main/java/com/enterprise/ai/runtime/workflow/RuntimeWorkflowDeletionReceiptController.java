package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.workflow.WorkflowDeletionReceipts;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class RuntimeWorkflowDeletionReceiptController {
    private final RuntimeWorkflowDefinitionService definitions;

    @GetMapping("/internal/runtime/workflows/deletion-receipts")
    public ResponseEntity<WorkflowDeletionReceipts> list(HttpServletRequest request) {
        if (!trusted(request)) return ResponseEntity.status(401).build();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore()).body(definitions.pendingDeletionReceipts());
    }

    @PostMapping("/internal/runtime/workflows/deletion-receipts/ack")
    public ResponseEntity<Void> acknowledge(HttpServletRequest request,
                                            @RequestBody(required = false) WorkflowDeletionReceipts receipts) {
        if (!trusted(request)) return ResponseEntity.status(401).build();
        if (!definitions.acknowledgeDeletions(receipts)) return ResponseEntity.badRequest().build();
        return ResponseEntity.noContent().build();
    }

    private static boolean trusted(HttpServletRequest request) {
        return request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR) instanceof VerifiedInternalServiceAuth auth
                && InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                && InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_DELETION.equals(auth.identitySource());
    }
}

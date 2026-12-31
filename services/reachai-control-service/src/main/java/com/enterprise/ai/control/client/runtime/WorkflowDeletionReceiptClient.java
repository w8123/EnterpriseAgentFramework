package com.enterprise.ai.control.client.runtime;

import com.enterprise.ai.common.workflow.WorkflowDeletionReceipts;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import java.util.Map;

/** Short background calls, explicitly signed without a browser or platform session. */
@FeignClient(name = "reachai-runtime-deletion-receipts", url = "${services.runtime-service.url:http://localhost:18604}")
public interface WorkflowDeletionReceiptClient {
    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/workflows/deletion-receipts")
    ResponseEntity<WorkflowDeletionReceipts> workflowDeletionReceipts(@RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/workflows/deletion-receipts/ack",
            consumes = "application/json")
    ResponseEntity<Void> acknowledgeWorkflowDeletions(@RequestHeader Map<String, String> headers,
                                                     @RequestBody byte[] exactBody);
}

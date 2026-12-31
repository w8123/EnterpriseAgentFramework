package com.enterprise.ai.common.workflow;

import java.util.List;
import java.util.regex.Pattern;

/** A pull can return an empty list. Only a non-empty, fully validated batch may be acknowledged. */
public record WorkflowDeletionReceipts(List<String> workflowIds) {
    public static final String LIST_PATH = "/internal/runtime/workflows/deletion-receipts";
    public static final String ACK_PATH = LIST_PATH + "/ack";
    public static final int BATCH_SIZE = 100;
    private static final Pattern WORKFLOW_ID = Pattern.compile("[A-Za-z0-9._:-]{1,96}");

    public boolean validBatch() {
        return workflowIds != null && !workflowIds.isEmpty() && workflowIds.size() <= BATCH_SIZE
                && workflowIds.stream().allMatch(WorkflowDeletionReceipts::validWorkflowId)
                && workflowIds.stream().distinct().count() == workflowIds.size();
    }

    public static boolean validWorkflowId(String id) {
        return id != null && WORKFLOW_ID.matcher(id).matches();
    }
}

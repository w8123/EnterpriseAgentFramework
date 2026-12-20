package com.enterprise.ai.runtime.execution.kernel;

/** Resolves workflow-scoped {@code reachai-file://<fileId>} references via Knowledge artifact storage. */
@FunctionalInterface
interface RuntimeWorkflowFileResolver {

    String FILE_REF_PREFIX = "reachai-file://";

    record ResolvedWorkflowFile(
            String fileId,
            String fileName,
            String contentType,
            String base64,
            String dataUri) {
    }

    ResolvedWorkflowFile resolve(String workflowId, String fileRef);

    static boolean isFileRef(String candidate) {
        return candidate != null && candidate.trim().startsWith(FILE_REF_PREFIX);
    }
}

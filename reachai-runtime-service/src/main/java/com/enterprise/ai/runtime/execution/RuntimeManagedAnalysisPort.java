package com.enterprise.ai.runtime.execution;

/**
 * Port allowing the workflow execution kernel to submit read-only managed analysis tasks
 * without coupling {@code execution} directly to {@code managed}.
 */
public interface RuntimeManagedAnalysisPort {

    Submission submitReadOnlyAnalysis(String tenantId,
                                      String userId,
                                      String projectCode,
                                      String sourceRef,
                                      String executorProvider,
                                      String objective);

    record Submission(String executionId, String status) {
    }

    final class ManagedSubmissionException extends RuntimeException {
        private final String code;

        public ManagedSubmissionException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}

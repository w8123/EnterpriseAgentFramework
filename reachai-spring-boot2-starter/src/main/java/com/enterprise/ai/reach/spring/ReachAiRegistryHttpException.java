package com.enterprise.ai.reach.spring;

import java.io.IOException;

/** Retains the HTTP status and an allowlisted registration diagnostic. */
final class ReachAiRegistryHttpException extends IOException {
    static final String DIAGNOSTIC_HEADER = "X-ReachAI-Registry-Error";
    private final int status;
    private final boolean retryResourceGrant;

    ReachAiRegistryHttpException(int status) {
        this(status, null);
    }

    ReachAiRegistryHttpException(int status, String diagnostic) {
        super("ReachAI registry request failed: status=" + status + diagnosticHint(status, diagnostic));
        this.status = status;
        this.retryResourceGrant = status == 403 && "SDK_AGENT_MODEL_GRANT_REQUIRED".equals(diagnostic)
                || status == 409 && "SDK_AGENT_MODEL_UNAVAILABLE".equals(diagnostic)
                || status == 403 && "SDK_AGENT_EXECUTOR_GRANT_REQUIRED".equals(diagnostic);
    }

    int getStatus() {
        return status;
    }

    boolean canRetryResourceGrant() {
        return retryResourceGrant;
    }

    private static String diagnosticHint(int status, String code) {
        if (status == 403 && "SDK_AGENT_EXECUTOR_GRANT_REQUIRED".equals(code)) {
            return " code=SDK_AGENT_EXECUTOR_GRANT_REQUIRED. Check the read-only executor grant for this project.";
        }
        if (status == 403 && "SDK_AGENT_MODEL_GRANT_REQUIRED".equals(code)) {
            return " code=SDK_AGENT_MODEL_GRANT_REQUIRED. In Control, grant the Agent's model alias under"
                    + " reachai.project-resources.projects.<project>.models.";
        }
        if (status == 409 && "SDK_AGENT_MODEL_UNAVAILABLE".equals(code)) {
            return " code=SDK_AGENT_MODEL_UNAVAILABLE. Check that the alias maps to an active LLM"
                    + " owned by this project or shared globally.";
        }
        if (status == 503 && "SDK_AGENT_MODEL_CATALOG_UNAVAILABLE".equals(code)) {
            return " code=SDK_AGENT_MODEL_CATALOG_UNAVAILABLE. Ask the platform administrator to check"
                    + " the model catalog service and its authentication from Control.";
        }
        return "";
    }
}

package com.enterprise.ai.runtime.contract.workspace;

/**
 * Structured validation error for untrusted Agent workspace inputs, tool proposals,
 * and controlled declarative UI components.
 */
public final class WorkspaceValidationException extends IllegalArgumentException {

    private final String code;

    public WorkspaceValidationException(String code, String message) {
        super(message);
        this.code = (code == null || code.isBlank()) ? "WORKSPACE_VALIDATION_FAILED" : code;
    }

    public String code() {
        return code;
    }
}

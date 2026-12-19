package com.enterprise.ai.runtime.contract.workspace;

/**
 * Editing permission mode declared by the user's workspace view.
 * This mode only constrains declarative workspace outputs and never grants service permissions.
 */
public enum WorkspaceMode {

    READ("read"),
    SUGGEST("suggest"),
    AUTO("auto");

    private final String wireValue;

    WorkspaceMode(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    public boolean isReadOnly() {
        return this == READ;
    }

    public static WorkspaceMode parse(Object raw) {
        if (!(raw instanceof String text)) {
            throw new WorkspaceValidationException("WORKSPACE_INVALID_MODE",
                    "workspace.mode must be one of 'read', 'suggest', or 'auto'");
        }
        return switch (text.trim()) {
            case "read" -> READ;
            case "suggest" -> SUGGEST;
            case "auto" -> AUTO;
            default -> throw new WorkspaceValidationException("WORKSPACE_INVALID_MODE",
                    "Unsupported workspace.mode: " + text);
        };
    }
}

package com.enterprise.ai.runtime.contract.workspace;

import java.util.Map;
import java.util.Optional;

/**
 * Extensible entry point for parsing and validating Agent workspace contracts.
 */
public final class WorkspaceContracts {

    private WorkspaceContracts() {
    }

    /**
     * Strictly parses a workspace input object, dispatching by {@code type}.
     *
     * @throws WorkspaceValidationException if the object is null, unsupported, or violates any constraint
     */
    public static WorkspaceInput parseInput(Object raw) {
        if (raw instanceof WorkspaceInput existing) {
            return existing;
        }
        Map<String, Object> map = WorkspaceSupport.requireObjectMap(raw, "WORKSPACE_INVALID_INPUT", "workspace");
        Object rawType = map.get("type");
        if (!(rawType instanceof String typeStr) || typeStr.isBlank()) {
            throw new WorkspaceValidationException("WORKSPACE_UNSUPPORTED_TYPE", "workspace.type is required");
        }
        return switch (typeStr.trim()) {
            case DocumentWorkspace.TYPE -> DocumentWorkspace.parse(map);
            default -> throw new WorkspaceValidationException("WORKSPACE_UNSUPPORTED_TYPE",
                    "Unsupported workspace.type: " + typeStr);
        };
    }

    /**
     * Safely resolves an explicit and valid {@link WorkspaceInput}; returns {@link Optional#empty()}
     * when {@code raw} is absent, unknown, or malformed so ordinary sessions remain unaffected.
     */
    public static Optional<WorkspaceInput> tryParseInput(Object raw) {
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(parseInput(raw));
        } catch (WorkspaceValidationException ignored) {
            return Optional.empty();
        }
    }

    /**
     * Safely resolves an explicit and valid {@link DocumentWorkspace}.
     */
    public static Optional<DocumentWorkspace> tryParseDocument(Object raw) {
        return tryParseInput(raw)
                .filter(DocumentWorkspace.class::isInstance)
                .map(DocumentWorkspace.class::cast);
    }

    /**
     * Validates a controlled new-document content string against workspace limits and UTF-16 safety.
     */
    public static String validateNewDocumentContent(Object raw) {
        return WorkspaceSupport.requireText(
                raw, WorkspaceLimits.MAX_NEW_DOCUMENT_CONTENT_LENGTH, false, true,
                "WORKSPACE_INVALID_INPUT", "content");
    }
}

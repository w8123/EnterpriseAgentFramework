package com.enterprise.ai.runtime.contract.workspace;

import java.util.Map;

/**
 * Extensible contract for declarative workspace results emitted under {@code metadata.workspaceResult}.
 */
public interface WorkspaceResult {

    String type();

    Map<String, Object> toMap();
}

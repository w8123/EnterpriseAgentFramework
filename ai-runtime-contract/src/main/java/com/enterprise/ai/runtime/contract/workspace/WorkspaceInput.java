package com.enterprise.ai.runtime.contract.workspace;

import java.util.Map;

/**
 * Extensible contract for untrusted user-supplied Agent workspace context.
 * Workspace inputs are passive context only and never authorize service calls or privilege elevation.
 */
public interface WorkspaceInput {

    String type();

    Map<String, Object> toMap();
}

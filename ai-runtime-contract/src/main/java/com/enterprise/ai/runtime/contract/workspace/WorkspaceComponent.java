package com.enterprise.ai.runtime.contract.workspace;

import java.util.Map;

/**
 * Controlled declarative UI component contract for Agent workspace panels.
 *
 * <p>Components never carry raw HTML, executable scripts, inline styles, URLs, or arbitrary
 * service actions. Button values represent plain user reply text only.</p>
 */
public interface WorkspaceComponent {

    String type();

    Map<String, Object> toMap();
}

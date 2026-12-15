package com.enterprise.ai.runtime.agent;

import java.util.Optional;

/** Stable Agent identity, with ID precedence over aliases and no display or publication lookup. */
public interface RuntimeAgentIdentityQuery {
    Optional<RuntimeAgentExecutionView> find(String idOrKeySlug);

    /**
     * Resolves an enabled specialist Agent within the exact same project by id, keySlug, or SDK sourceCode.
     */
    default Optional<RuntimeAgentView> findSameProjectTarget(String projectCode, Long projectId, String targetRef) {
        return Optional.empty();
    }
}

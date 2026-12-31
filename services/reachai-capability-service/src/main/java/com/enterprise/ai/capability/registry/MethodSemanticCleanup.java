package com.enterprise.ai.capability.registry;

/** Removes semantic references as part of the locked, confirmed method removal transaction. */
@FunctionalInterface
public interface MethodSemanticCleanup {
    void remove(Long projectId, String qualifiedName);
}

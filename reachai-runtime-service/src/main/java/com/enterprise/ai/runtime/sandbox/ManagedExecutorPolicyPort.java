package com.enterprise.ai.runtime.sandbox;

/** Read-only managed executor policy view consumed by {@link ExecutorCatalogService}. */
public interface ManagedExecutorPolicyPort {

    boolean enabled();

    boolean autoRouteEnabled();

    boolean allowsProvider(String provider);

    int maxClusterConcurrency();
}

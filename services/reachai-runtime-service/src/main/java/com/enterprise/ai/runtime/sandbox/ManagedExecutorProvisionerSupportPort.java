package com.enterprise.ai.runtime.sandbox;

/** Readiness check port implemented by the OpenSandbox managed worker provisioner in {@code managed}. */
public interface ManagedExecutorProvisionerSupportPort {

    boolean supports(ExecutorReleaseStore.Pin pin);
}

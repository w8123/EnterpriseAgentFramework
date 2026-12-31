package com.enterprise.ai.runtime.client.capability;

import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;

import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.common.capability.ConsoleCapabilityInvocationContracts;
import com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import java.util.List;
import java.util.Map;

/**
 * Runtime-side Capability catalog boundary.
 *
 * <p>The implementation owns serialization and internal-service authentication for Tool execution.
 * Keeping this as a plain interface prevents public request bodies from supplying HMAC headers or
 * bypassing the trusted {@code WorkflowExecutionIdentity} marker.</p>
 */
public interface RuntimeCapabilityCatalogClient {

    /** Server-only marker; JSON objects with the same key are never trusted. */
    String TRUSTED_IDENTITY_ATTRIBUTE = "__runtimeTrustedExecutionIdentity";

    /** Server-only typed Eval policy marker; the gateway converts it into the signed wire body. */
    String TRUSTED_EVAL_CONTEXT_ATTRIBUTE = "__runtimeTrustedEvalExecutionContext";

    /** Server-only, attested Console command; a same-named JSON map never grants execution. */
    String TRUSTED_CONSOLE_INVOCATION_ATTRIBUTE = "__runtimeAttestedConsoleInvocation";

    Map<String, Object> getToolDefinition(String qualifiedName);

    CapabilityInvocationResponse invokeTool(String qualifiedName, Map<String, Object> request);

    Map<String, Object> getProject(String projectCode);

    Map<String, Object> getProjectById(Long projectId);

    List<Map<String, Object>> listProjectTools(Long projectId);

    Map<String, Object> projectReadinessFacts(Long projectId);

    HttpApiConsoleContracts.ExecutionContext getHttpApiExecutionContext(Long apiId, String projectCode);

    HttpApiConsoleContracts.McpExecutionContext getHttpApiMcpExecutionContext(String qualifiedName, String projectCode);

    ConsoleCapabilityInvocationContracts.InvocationContext getBusinessMethodExecutionContext(String qualifiedName,
                                                                                           String projectCode);

    <T> T withBusinessMethodDraftScope(WorkflowReadOnlyTrialPolicy.BusinessMethodTrialScope scope,
                                      BooleanSupplier currentDraft, Supplier<T> execution);

    /**
     * Thread-confined execution scope (read-only trial draft pins) captured on the calling thread so that
     * parallel branches, parallel iterations and timed node attempts keep exactly the same authority.
     * Returns null when no scope is active.
     */
    Object captureThreadScope();

    /** Installs a scope captured by {@link #captureThreadScope()} on a worker thread. */
    void installThreadScope(Object captured);

    /** Removes any scope installed on the current worker thread. */
    void clearThreadScope();
}

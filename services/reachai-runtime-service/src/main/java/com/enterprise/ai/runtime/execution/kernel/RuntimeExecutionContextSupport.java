package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution;
import com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Prepares server-owned initial execution context, attaches live resume checkpoints,
 * and restores verified checkpoint invocation scopes.
 */
final class RuntimeExecutionContextSupport {

    record PreparedContext(Map<String, Object> context, RuntimeGraphSpecExecutionResult failure) {
    }

    private RuntimeExecutionContextSupport() {
    }

    static PreparedContext prepareInitialContext(Map<String, Object> request,
                                                 GraphSpec graph,
                                                 String graphSpecJson,
                                                 WorkflowExecutionIdentity identity,
                                                 RuntimeEvalExecutionContext evalContext,
                                                 RuntimeNodeValueResolver nodeValueResolver) {
        Map<String, Object> context = RuntimeInitialContext.initialContext(
                request == null ? Map.of() : request, nodeValueResolver);
        // Only a Runtime-created marker can enter a live execution. JSON input cannot restore one.
        context.remove(TrustedPageDraftExecution.CHECKPOINT_KEY);
        if (!(context.get(TrustedPageDraftExecution.CONTEXT_KEY) instanceof TrustedPageDraftExecution)) {
            context.remove(TrustedPageDraftExecution.CONTEXT_KEY);
        }
        boolean markedDraft = graph.getEnv() != null && graph.getEnv().containsKey("reachaiTrustedPageDraft");
        Object marker = context.get(TrustedPageDraftExecution.CONTEXT_KEY);
        if (markedDraft || marker != null) {
            if (!markedDraft || !Boolean.TRUE.equals(graph.getEnv().get("reachaiTrustedPageDraft"))
                    || !(marker instanceof TrustedPageDraftExecution trusted)
                    || !trusted.matchesGraph(graphSpecJson)) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                return new PreparedContext(null, new RuntimeGraphSpecExecutionResult(
                        false,
                        "RUNTIME_PAGE_DRAFT_AUTH_REQUIRED",
                        "受信页面草稿需要匹配的用户确认与发布图",
                        null,
                        null,
                        List.of(),
                        metadata));
            }
        }
        context.put(RuntimeInvocationScope.KEY, RuntimeInvocationScope.from(context));
        WorkflowExecutionIdentity effectiveIdentity =
                identity == null ? WorkflowExecutionIdentity.untrustedDebug() : identity;
        // Trusted identity is never taken from business maps / model args.
        context.remove(RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY);
        context.put(RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY, effectiveIdentity);
        // Eval policy is also server-owned. Public maps with the same key are discarded.
        context.remove(RuntimeTrustedExecutionContexts.EVAL_CONTEXT_KEY);
        context.put(RuntimeTrustedExecutionContexts.EVAL_CONTEXT_KEY,
                evalContext == null ? RuntimeEvalExecutionContext.none() : evalContext);
        RuntimeDebugPinSupport.sanitizeContextForIdentity(context, effectiveIdentity);
        RuntimeInitialContext.applyWorkflowEnvAndSystemValues(context, graph, identity);
        return new PreparedContext(context, null);
    }

    static RuntimeGraphSpecExecutionResult withDisplayUiRequest(RuntimeGraphSpecExecutionResult result,
                                                              Map<String, Object> context) {
        if (result == null || context == null || context.get("__lastDisplayUiRequest") == null) {
            return result;
        }
        if (result.uiRequest() != null) {
            return result;
        }
        Map<String, Object> metadata = result.metadata() == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(result.metadata());
        metadata.putIfAbsent("uiRequest", context.get("__lastDisplayUiRequest"));
        metadata.putIfAbsent("displayOnly", true);
        return new RuntimeGraphSpecExecutionResult(
                result.success(),
                result.code(),
                result.answer(),
                result.nodeId(),
                result.nodeType(),
                result.steps(),
                metadata,
                result.resumeCheckpoint());
    }

    /**
     * Attach the live executor context as an internal resume snapshot.
     * Must not be copied into public API / SSE / uiRequest payloads by callers.
     */
    static RuntimeGraphSpecExecutionResult withLiveContext(RuntimeGraphSpecExecutionResult result,
                                                       Map<String, Object> context) {
        if (result == null) {
            return null;
        }
        if (context != null && Boolean.TRUE.equals(context.get(RuntimeNodeEffects.CHECKPOINT_KEY))) {
            var metadata = new LinkedHashMap<>(result.metadata());
            metadata.put("sideEffectCommitted", true);
            result = result.withMetadata(metadata);
        }
        return result.withResumeCheckpoint(snapshotLiveContext(context));
    }

    static Map<String, Object> snapshotLiveContext(Map<String, Object> context) {
        if (context == null || context.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> checkpoint = new LinkedHashMap<>(context);
        checkpoint.put(RuntimeInvocationScope.KEY, RuntimeInvocationScope.from(context).snapshot());
        // Trusted identity is reconstructed from the authenticated resume path, never serialized.
        checkpoint.remove(RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY);
        // Eval runs are intentionally not resumable through an untrusted serialized checkpoint.
        checkpoint.remove(RuntimeTrustedExecutionContexts.EVAL_CONTEXT_KEY);
        checkpoint.remove(RuntimeDebugPinSupport.CONTEXT_KEY);
        // Correlation markers are only valid in this live Supervisor invocation.
        // A serialized Workflow checkpoint must never restore one from input.
        checkpoint.remove(TrustedSupervisorTrace.CONTEXT_KEY);
        Object pageDraft = checkpoint.remove(TrustedPageDraftExecution.CONTEXT_KEY);
        checkpoint.remove(TrustedPageDraftExecution.CHECKPOINT_KEY);
        if (pageDraft instanceof TrustedPageDraftExecution trustedDraft) {
            checkpoint.put(TrustedPageDraftExecution.CHECKPOINT_KEY, trustedDraft.checkpoint());
        }
        return checkpoint;
    }

    /** Convert a verified persisted checkpoint to the server-owned invocation scope. */
    static Map<String, Object> restoreCheckpointScope(Map<String, Object> state) {
        Map<String, Object> restored = new LinkedHashMap<>(state == null ? Map.of() : state);
        restored.put(RuntimeInvocationScope.KEY, RuntimeInvocationScope.restore(restored.get(RuntimeInvocationScope.KEY)));
        return restored;
    }
}

package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointCodec;
import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointException;
import com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.common.util.Texts.firstText;

/**
 * Resumes GraphSpec-native Workflow interaction sessions.
 * Execution uses only the Workflow snapshot captured on the session.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class RuntimeInteractionResumeService {

    private static final String WAITING_USER = "WAITING_USER";
    private static final String RESUMING = "RESUMING";
    private static final String COMPLETED = "COMPLETED";
    private static final String CANCELLED = "CANCELLED";
    private static final String EXPIRED = "EXPIRED";
    private static final String FAILED = "FAILED";
    private static final Set<String> SUPERVISOR_PLAN_FIELDS = Set.of("agentConfigVersionId", "engine", "planNo",
            "continuationSchemaVersion", "waitingToolName", "recordedPlan", "plannedWorkflowToolNames",
            "plannedWorkflowCursor", "completedPlanPositions", "completedWorkflowToolNames", "blockedWorkflowToolNames");

    private final RuntimeWorkflowInteractionSessionService sessionService;
    private final RuntimeGraphSpecExecutor graphSpecExecutor;
    private final ObjectMapper objectMapper;
    private final RuntimeInteractionExpiryProcessor expiryProcessor;
    private RuntimeWorkflowResumeValidationPort workflowResumeValidation;
    @org.springframework.beans.factory.annotation.Autowired
    private RuntimeAgentResumeValidationPort agentResumeValidation;

    // Ordinary Workflow waits have no Supervisor plan. A Supervisor wait must pass this gate before claim.
    @FunctionalInterface
    public interface SupervisorPlanValidator {
        void validate(Map<String, Object> saved, String workflowId, Long workflowVersionId, String traceId);
    }

    private SupervisorPlanValidator supervisorPlanValidator;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSupervisorPlanValidator(SupervisorPlanValidator validator) {
        this.supervisorPlanValidator = validator;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWorkflowResumeValidation(RuntimeWorkflowResumeValidationPort workflowResumeValidation) {
        this.workflowResumeValidation = workflowResumeValidation;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Map<String, Object> resume(String sessionId, Map<String, Object> request) {
        return resume(sessionId, request, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Map<String, Object> resume(String sessionId, Map<String, Object> request, Ownership ownership) {
        if (!StringUtils.hasText(sessionId)) {
            return failure("RUNTIME_INTERACTION_SESSION_REQUIRED", "Interaction sessionId is required", sessionId);
        }
        RuntimeInteractionSessionEntity session;
        try {
            session = sessionService.requireById(sessionId.trim());
        } catch (IllegalArgumentException ex) {
            return failure("RUNTIME_INTERACTION_NOT_FOUND", ex.getMessage(), sessionId.trim());
        }
        if ((requiresOwnership(session) || ownership != null) && !ownershipMatches(session, ownership)) {
            return failure("RUNTIME_INTERACTION_FORBIDDEN",
                    "interaction does not belong to the current session/user", session.getId());
        }
        session = reconcileOverdueResume(session);
        LocalDateTime requestedAt = LocalDateTime.now();
        boolean expired = session.getExpiresAt() != null && !session.getExpiresAt().isAfter(requestedAt);
        Map<String, Object> values = submittedPayload(request);
        Object uiAction = request != null && request.get("uiSubmit") instanceof Map<?, ?> ui ? ui.get("action") : null;
        String action = firstText(text(request == null ? null : request.get("action")), text(uiAction),
                text(values.get("action")), "submit").toLowerCase(java.util.Locale.ROOT);
        WorkflowApprovalAssignment assignment = null;
        if (!"cancel".equals(action)) {
            Map<String, Object> saved;
            try {
                saved = sessionService.readMap(session.getContinuationJson());
                if (saved == null) return invalidContinuation(session);
            } catch (IllegalArgumentException malformed) {
                return invalidContinuation(session);
            }
            boolean named = WorkflowApprovalAssignment.INTERACTION_TYPE.equals(session.getInteractionType());
            assignment = WorkflowApprovalAssignment.fromMap(saved.get(WorkflowApprovalAssignment.METADATA_KEY));
            if (named != saved.containsKey(WorkflowApprovalAssignment.METADATA_KEY)
                    || named && (assignment == null || assignment.isEmpty())) {
                return failure("WORKFLOW_APPROVAL_STATE_INVALID", "指定审批信息不完整，无法恢复", session.getId());
            }
            // A runner may only withdraw or carry the recorded decision forward. Expiry is server-owned.
            Map<String, Object> decided = RuntimeWorkflowApprovalService.decisionForResume(saved);
            if (decided != null && (named || "timeout".equals(decided.get("action")))) {
                action = String.valueOf(decided.get("action"));
                values = safeMap(decided.get("values"));
            } else if (!expired && WAITING_USER.equals(session.getStatus())) {
                if (named) return approvalPending(session);
                if ("timeout".equals(action)) {
                    return failure("WORKFLOW_APPROVAL_TIMEOUT_INVALID", "交互尚未过期", session.getId());
                }
            }
        }
        String idempotencyKey = text(request == null ? null : request.get("idempotencyKey"));
        String operatorId = firstText(ownershipUser(ownership), text(request == null ? null : request.get("operatorId")));
        Map<String, Object> submission = Map.of("submissionSchemaVersion", 1, "action", action, "values", values);
        boolean sameKey = idempotencyKey != null && idempotencyKey.equals(session.getIdempotencyKey());
        if (sameKey && !payloadMatches(session.getSubmittedPayloadJson(), action, values)) {
            return conflict(session, "duplicate submit changed its action or values for the same idempotency key");
        }
        if (!WAITING_USER.equals(session.getStatus())) {
            if (isUnknownOutcome(session)) return replayResult(session);
            if (sameKey) return replayResult(session);
            if (RESUMING.equals(session.getStatus())) {
                return conflict(session, "another interaction submission is still being processed");
            }
            if (EXPIRED.equals(session.getStatus())) {
                return failure("RUNTIME_INTERACTION_EXPIRED", "interaction session expired", session.getId());
            }
            if (CANCELLED.equals(session.getStatus())) {
                return failure("RUNTIME_INTERACTION_CANCELLED", "interaction session cancelled", session.getId());
            }
            return failure("RUNTIME_INTERACTION_NOT_WAITING", "interaction session is not waiting", session.getId());
        }
        if (expired) {
            if (!expiryProcessor.expireOne(session, requestedAt)) {
                return conflict(session, "interaction session changed while expiry was being reconciled");
            }
            if (!WAITING_USER.equals(session.getStatus())) {
                return failure("RUNTIME_INTERACTION_EXPIRED", "interaction session expired", session.getId());
            }
            Map<String, Object> timeoutDecided = RuntimeWorkflowApprovalService.decisionForResume(
                    sessionService.readMap(session.getContinuationJson()));
            if (timeoutDecided == null || !"timeout".equals(timeoutDecided.get("action"))) {
                return failure("RUNTIME_INTERACTION_EXPIRED", "interaction session expired", session.getId());
            }
            action = "timeout";
            values = safeMap(timeoutDecided.get("values"));
            submission = Map.of("submissionSchemaVersion", 1, "action", action, "values", values);
        }
        if (!"cancel".equals(action) && StringUtils.hasText(session.getContinuationJson())) {
            var saved = sessionService.readMap(session.getContinuationJson());
            if (SUPERVISOR_PLAN_FIELDS.stream().anyMatch(saved::containsKey)) {
                if (supervisorPlanValidator == null) return invalidContinuation(session);
                try {
                    supervisorPlanValidator.validate(saved, session.getWorkflowId(), session.getWorkflowVersionId(),
                            session.getTraceId());
                } catch (IllegalArgumentException invalid) {
                    return invalidContinuation(session);
                }
            }
            if (saved.containsKey("engine") && saved.containsKey("agentId")) {
                try {
                    agentResumeValidation.requireEngine(text(saved.get("agentId")), Long.valueOf(text(saved.get("agentConfigVersionId"))),
                            session.getWorkflowId(), session.getWorkflowVersionId(), text(saved.get("engine")),
                            text(saved.get("engineBinding")), session.getAppId());
                } catch (RuntimeException denied) {
                    return failure("AGENT_RESOURCE_ACCESS_DENIED", "原智能体引擎、流程版本或授权已失效。", session.getId());
                }
            }
        }
        if (!"cancel".equals(action) && independentAgentSession(session)) {
            try {
                var continuation = sessionService.readMap(session.getContinuationJson());
                String agentId = text(continuation.get("agentId"));
                if (!StringUtils.hasText(agentId) || !("AGENT:" + agentId).equals(session.getAppId())) {
                    throw new IllegalArgumentException("Invalid Agent session");
                }
                agentResumeValidation.requireAllowed(agentId, Long.valueOf(text(continuation.get("agentConfigVersionId"))),
                        session.getWorkflowId(), session.getWorkflowVersionId());
            } catch (RuntimeException denied) {
                return failure("AGENT_RESOURCE_ACCESS_DENIED", "Agent 依赖未授权或已失效", session.getId());
            }
        }
        if (!sessionService.claimResume(session, idempotencyKey, submission, operatorId)) {
            RuntimeInteractionSessionEntity latest = sessionService.requireById(session.getId());
            if (idempotencyKey != null && idempotencyKey.equals(latest.getIdempotencyKey())
                    && payloadMatches(latest.getSubmittedPayloadJson(), action, values)) {
                return replayResult(latest);
            }
            return conflict(latest, "concurrent submit rejected; interaction state changed");
        }
        // The owner transaction has committed; only now can this request execute a Workflow.
        session.setStatus(RESUMING);
        session.setRevision((session.getRevision() == null ? 0 : session.getRevision()) + 1);
        session.setIdempotencyKey(idempotencyKey);
        session.setSubmittedPayloadJson(sessionService.writeJson(submission));
        try {
            return resumeClaimed(session, action, values, idempotencyKey, operatorId, ownership, assignment);
        } catch (RuntimeWorkflowInteractionSessionService.ResumeConflictException conflict) {
            RuntimeInteractionSessionEntity latest = reconcileOverdueResume(sessionService.requireById(session.getId()));
            if (isUnknownOutcome(latest)) return replayResult(latest);
            return conflict(session, "interaction changed before the resume result could be committed");
        }
    }

    private Map<String, Object> invalidContinuation(RuntimeInteractionSessionEntity session) {
        return failure("RUNTIME_INTERACTION_CONTINUATION_INVALID", "这一步的确认已经失效，请重新发起提问。", session.getId());
    }

    private Map<String, Object> resumeClaimed(RuntimeInteractionSessionEntity session,
                                              String action, Map<String, Object> values, String idempotencyKey,
                                              String operatorId, Ownership ownership, WorkflowApprovalAssignment assignment) {
        if ("cancel".equals(action)) {
            Map<String, Object> response = failure("RUNTIME_GRAPH_CANCELLED", "已取消本次操作。", session.getId());
            response.put("success", true);
            response.put("waiting", false);
            response.put("status", CANCELLED);
            putIdentity(response, session);
            return finish(session, CANCELLED, response, operatorId, CANCELLED);
        }
        String graphSpecJson;
        try {
            graphSpecJson = resolveGraphSpecJson(session);
        } catch (IllegalArgumentException invalidGraph) {
            return failClaimed(session, "RUNTIME_INTERACTION_GRAPH_INVALID", "Interaction GraphSpec snapshot is invalid", operatorId);
        }
        if (!StringUtils.hasText(graphSpecJson)) {
            return failClaimed(session, "RUNTIME_INTERACTION_GRAPH_MISSING", "Interaction GraphSpec snapshot is missing", operatorId);
        }
        WorkflowCheckpointCodec.DecodedCheckpoint decoded;
        try {
            decoded = sessionService.decodeCheckpoint(session, graphSpecJson);
        } catch (WorkflowCheckpointException rejected) {
            return failClaimed(session, rejected.code(), rejected.getMessage(), operatorId, "CHECKPOINT_REJECTED");
        }
        Map<String, Object> checkpoint = new LinkedHashMap<>(decoded.state());
        Object pageDraftState = checkpoint.remove(
                com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.CHECKPOINT_KEY);
        if (pageDraftState != null) {
            var trustedDraft = com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution
                    .fromCheckpoint(pageDraftState);
            if (trustedDraft == null) {
                return failClaimed(session, "RUNTIME_PAGE_DRAFT_CHECKPOINT_INVALID",
                        "Page draft checkpoint cannot be verified", operatorId);
            }
            checkpoint.put(com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.CONTEXT_KEY, trustedDraft);
        }
        // Resume state belongs to the persisted checkpoint; submitted values enter through the interaction node.
        checkpoint.put("runId", firstText(session.getRunId(), text(checkpoint.get("runId"))));
        checkpoint.put("traceId", firstText(session.getTraceId(), text(checkpoint.get("traceId"))));
        checkpoint.put("workflowId", firstText(session.getWorkflowId(), text(checkpoint.get("workflowId"))));
        if (session.getWorkflowVersionId() != null) checkpoint.put("workflowVersionId", session.getWorkflowVersionId());
        checkpoint.put(WorkflowInteractionCodes.PENDING_INTERACTION_ID_KEY, session.getId());
        checkpoint.put(WorkflowInteractionCodes.PENDING_INTERACTION_NODE_KEY, session.getNodeId());
        Map<String, Object> resume = new LinkedHashMap<>(Map.of("interactionId", session.getId(),
                "nodeId", session.getNodeId(), "action", action, "values", values,
                "idempotencyKey", idempotencyKey == null ? "" : idempotencyKey));
        if (assignment != null) resume.put(WorkflowApprovalAssignment.METADATA_KEY, assignment);
        checkpoint.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, resume);
        checkpoint.remove("submittedPayload");
        // Ownership was checked above against the freshly authenticated caller. Never restore
        // authority (including roles) from checkpoint data or from a stale session snapshot.
        WorkflowExecutionIdentity identity;
        if (requiresOwnership(session) && ownership != null && ownership.trustedIdentity() != null) {
            if (ownership.trustedIdentity().source() == WorkflowExecutionIdentity.Source.PROJECT_WORKFLOW_API) {
                identity = ownership.trustedIdentity();
            } else {
                identity = WorkflowExecutionIdentity.forAgentExecution(null,
                        independentAgentSession(session) ? null : session.getAppId(), ownership.trustedIdentity());
            }
        } else {
            identity = WorkflowExecutionIdentity.untrustedDebug();
        }
        RuntimeGraphSpecExecutionResult result;
        try {
            result = graphSpecExecutor.executeFromCheckpoint(graphSpecJson, checkpoint, session.getNodeId(),
                    decoded.schemaVersion(), decoded.engineVersion(), identity.forWorkflow(session.getWorkflowId()));
        } catch (RuntimeException executionFailure) {
            log.warn("Workflow interaction execution failed: interactionId={}, type={}",
                    session.getId(), executionFailure.getClass().getName());
            return failClaimed(session, "RUNTIME_INTERACTION_EXECUTION_FAILED", "Workflow interaction execution failed", operatorId);
        }
        if (result == null) {
            return failClaimed(session, "RUNTIME_INTERACTION_EXECUTION_FAILED", "Workflow interaction returned no result", operatorId);
        }
        if (result.isWaitingUser()) {
            Map<String, Object> nextCheckpoint = new LinkedHashMap<>(result.resumeCheckpoint().isEmpty()
                    ? checkpoint : result.resumeCheckpoint());
            nextCheckpoint.remove("submittedPayload");
            nextCheckpoint.remove(WorkflowInteractionCodes.RESUME_CONTEXT_KEY);
            Object uiRequest = result.uiRequest();
            if (session.getId().equals(result.interactionId()) && session.getNodeId().equals(result.nodeId())) {
                sessionService.returnToWaiting(session, nextCheckpoint, uiRequest, operatorId, graphSpecJson);
                Map<String, Object> response = successBody(result, session, WAITING_USER, uiRequest);
                response.put("success", false);
                response.put("validationFailed", true);
                return response;
            }
            String nextId = firstText(result.interactionId(), WorkflowInteractionCodes.ID_PREFIX
                    + java.util.UUID.randomUUID().toString().replace("-", ""));
            Map<String, Object> previous = sessionService.readMap(session.getContinuationJson());
            Map<String, Object> runner = previous.get(WorkflowApprovalAssignment.RUNNER_KEY) instanceof Map<?, ?> raw
                    ? safeMap(raw) : new LinkedHashMap<>();
            runner.put("userId", session.getUserId());
            // An ordinary wait has no approvalRunner. Restore the attested source so the same
            // employee cannot approve via a platform account linked to their business identity.
            if (ownership != null && ownership.trustedIdentity() != null) {
                runner.put("source", ownership.trustedIdentity().source().name());
            }
            Map<String, Object> nextContinuation = RuntimeWorkflowApprovalService.nextNodeContinuation(previous);
            markStoppedSequence(nextContinuation, session, action);
            RuntimeWorkflowInteractionSessionService.CreateRequest next = RuntimeWorkflowApprovalService.assign(
                    new RuntimeWorkflowInteractionSessionService.CreateRequest(nextId, session.getSourceType(),
                            session.getRunId(), session.getTraceId(), session.getWorkflowId(), session.getWorkflowVersionId(), graphSpecJson, result.nodeId(), interactionType(result),
                            nextCheckpoint, uiRequest, nextContinuation,
                            session.getAppId(), session.getTenantId(), session.getSessionId(), session.getUserId(), ttlSeconds(uiRequest)),
                    result.metadata(), runner, Map.of());
            Map<String, Object> response = successBody(result, session, WAITING_USER, next.uiRequest());
            response.put("interactionSessionId", nextId);
            response.put("interactionId", nextId);
            sessionService.completeAndCreateNext(session, response, operatorId, next);
            return response;
        }
        String status = "RUNTIME_GRAPH_CANCELLED".equals(result.code()) ? CANCELLED : result.success() ? COMPLETED : FAILED;
        Map<String, Object> response = successBody(result, session, status, result.uiRequest());
        if (COMPLETED.equals(status) || FAILED.equals(status)) {
            Map<String, Object> continuation = RuntimeWorkflowApprovalService.nextNodeContinuation(
                    sessionService.readMap(session.getContinuationJson()));
            markStoppedSequence(continuation, session, action);
            if (!continuation.isEmpty() && (COMPLETED.equals(status) || continuation.containsKey("engine")))
                response.put("continuation", continuation);
        }
        if (COMPLETED.equals(status)) {
            Map<String, Object> finished = new LinkedHashMap<>(
                    finish(session, status, response, operatorId, "RESUMED", COMPLETED));
            Object rawConv = result.resumeCheckpoint() == null
                    ? null
                    : result.resumeCheckpoint().get(
                            com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces.CONVERSATION_ROOT);
            if (rawConv instanceof Map<?, ?> convMap && !convMap.isEmpty()) {
                finished.put("conversationVariables", safeMap(convMap));
            }
            return finished;
        }
        return finish(session, status, response, operatorId, status);
    }

    private Map<String, Object> failClaimed(RuntimeInteractionSessionEntity session, String code, String answer,
                                            String operatorId, String... additionalEvents) {
        Map<String, Object> response = failure(code, answer, session.getId());
        response.put("status", FAILED);
        response.put("waiting", false);
        putIdentity(response, session);
        java.util.List<String> events = new java.util.ArrayList<>(java.util.List.of(additionalEvents));
        events.add(FAILED);
        return finish(session, FAILED, response, operatorId, events.toArray(String[]::new));
    }

    private Map<String, Object> finish(RuntimeInteractionSessionEntity session, String status,
                                       Map<String, Object> response, String operatorId, String... events) {
        sessionService.finishResume(session, status, response, operatorId, events);
        return response;
    }

    /** The graph may successfully deliver a refusal. It does not authorize another SOP.
     * Use the resolved decision (including named approval or expiry), never the submitter's claim. */
    private static void markStoppedSequence(Map<String,Object> continuation, RuntimeInteractionSessionEntity session,
                                            String action) {
        boolean sequence = continuation.containsKey("sopSequence")
                || continuation.containsKey("engine") && continuation.get("plannedWorkflowToolNames") instanceof java.util.List<?> names
                    && continuation.get("plannedWorkflowCursor") instanceof Number cursor && cursor.intValue() < names.size() - 1;
        if (sequence && ("timeout".equals(action) || "reject".equals(action)
                || !"confirm".equals(action) && ("CONFIRM_ACTION".equals(session.getInteractionType())
                    || WorkflowApprovalAssignment.INTERACTION_TYPE.equals(session.getInteractionType()))))
            continuation.put("sopStopped", true);
    }

    private Map<String, Object> approvalPending(RuntimeInteractionSessionEntity session) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("waiting", true);
        response.put("approvalPending", true);
        response.put("code", RuntimeWorkflowApprovalService.PENDING_CODE);
        response.put("answer", "等待指定审批人处理");
        response.put("status", WAITING_USER);
        response.put("interactionSessionId", session.getId());
        response.put("interactionId", session.getId());
        Map<String, Object> ui = sessionService.readMap(session.getUiRequestJson());
        if (!ui.isEmpty()) response.put("uiRequest", ui);
        putIdentity(response, session);
        return response;
    }

    private Map<String, Object> conflict(RuntimeInteractionSessionEntity session, String answer) {
        Map<String, Object> response = failure("RUNTIME_INTERACTION_CONFLICT", answer, session.getId());
        putIdentity(response, session);
        return response;
    }

    private String resolveGraphSpecJson(RuntimeInteractionSessionEntity session) {
        if (StringUtils.hasText(session.getGraphSpecSnapshotJson())) {
            if (workflowResumeValidation != null && StringUtils.hasText(session.getWorkflowId())) {
                workflowResumeValidation.requireSdkResourceBindings(session.getWorkflowId(), session.getGraphSpecSnapshotJson());
            }
            if (session.getWorkflowVersionId() != null) {
                return com.enterprise.ai.agent.graph.GraphSpecToolContract.requirePublishedPins(
                        session.getGraphSpecSnapshotJson(), objectMapper);
            }
            return session.getGraphSpecSnapshotJson();
        }
        return null;
    }

    private Map<String, Object> successBody(RuntimeGraphSpecExecutionResult result,
                                            RuntimeInteractionSessionEntity session,
                                            String status,
                                            Object uiRequest) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", result.success() || result.isWaitingUser()
                || "RUNTIME_GRAPH_CANCELLED".equals(result.code()));
        body.put("code", result.code());
        body.put("answer", result.answer());
        body.put("nodeId", result.nodeId());
        body.put("nodeType", result.nodeType());
        body.put("steps", result.steps());
        body.put("metadata", publicMetadata(result.metadata(), uiRequest));
        body.put("interactionSessionId", session.getId());
        body.put("interactionId", session.getId());
        body.put("status", status);
        putIdentity(body, session);
        // Internal-only: never expose raw executor context on public resume responses.
        if (uiRequest != null) {
            body.put("uiRequest", uiRequest);
        } else if (result.uiRequest() != null) {
            body.put("uiRequest", result.uiRequest());
        }
        body.put("waiting", result.isWaitingUser());
        return body;
    }

    private void putIdentity(Map<String, Object> body, RuntimeInteractionSessionEntity session) {
        if (session == null) {
            return;
        }
        if (StringUtils.hasText(session.getRunId())) {
            body.put("runId", session.getRunId());
        }
        if (StringUtils.hasText(session.getTraceId())) {
            body.put("traceId", session.getTraceId());
        }
        if (StringUtils.hasText(session.getWorkflowId())) {
            body.put("workflowId", session.getWorkflowId());
        }
        if (session.getWorkflowVersionId() != null) {
            body.put("workflowVersionId", session.getWorkflowVersionId());
        }
    }

    private Map<String, Object> publicMetadata(Map<String, Object> metadata, Object uiRequest) {
        if (metadata == null || metadata.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>(metadata);
        copy.remove("resumeCheckpoint");
        copy.remove(WorkflowInteractionCodes.RESUME_CONTEXT_KEY);
        if (copy.remove(WorkflowApprovalAssignment.METADATA_KEY) != null) {
            copy.put("interactionType", WorkflowApprovalAssignment.INTERACTION_TYPE);
            copy.put("uiRequest", uiRequest);
        }
        copy.remove(WorkflowApprovalAssignment.POLICY_KEY);
        return copy;
    }

    private boolean independentAgentSession(RuntimeInteractionSessionEntity session) {
        return session.getAppId() != null && session.getAppId().startsWith("AGENT:");
    }

    private boolean requiresOwnership(RuntimeInteractionSessionEntity session) {
        if (session == null) {
            return true;
        }
        if ("WORKFLOW".equalsIgnoreCase(text(session.getSourceType()))) {
            return true;
        }
        String id = text(session.getId());
        return id != null && id.startsWith(WorkflowInteractionCodes.ID_PREFIX);
    }

    private Map<String, Object> replayResult(RuntimeInteractionSessionEntity session) {
        session = reconcileOverdueResume(session);
        if (RESUMING.equals(session.getStatus())) {
            Map<String, Object> response = conflict(session, "identical interaction submit is still being processed");
            response.put("status", RESUMING);
            response.put("idempotentReplay", true);
            response.put("retryable", true);
            return response;
        }
        Map<String, Object> response = storedResponse(session);
        if (response == null) {
            return conflict(session, "Saved interaction receipt is invalid; do not repeat the operation");
        }
        // Replaying a Workflow receipt must not dispatch its Supervisor continuation again.
        response.remove("continuation");
        response.put("idempotentReplay", true);
        return response;
    }

    private RuntimeInteractionSessionEntity reconcileOverdueResume(RuntimeInteractionSessionEntity session) {
        LocalDateTime now = LocalDateTime.now();
        if (RESUMING.equals(session.getStatus()) && session.getResumeDeadlineAt() != null
                && !session.getResumeDeadlineAt().isAfter(now)) {
            expiryProcessor.expireOne(session, now);
            return sessionService.requireById(session.getId());
        }
        return session;
    }

    private boolean isUnknownOutcome(RuntimeInteractionSessionEntity session) {
        if (!EXPIRED.equals(session.getStatus())) return false;
        Map<String, Object> result = storedResponse(session);
        return result != null && WorkflowInteractionCodes.RESUME_TIMEOUT.equals(result.get("code"));
    }

    private Map<String, Object> storedResponse(RuntimeInteractionSessionEntity session) {
        Map<String, Object> stored;
        try {
            stored = sessionService.readMap(session.getResultJson());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        if (stored == null || !Integer.valueOf(1).equals(stored.get("resumeResultSchemaVersion"))
                || !(stored.get("response") instanceof Map<?, ?> saved)
                || !(saved.get("success") instanceof Boolean success)
                || !(saved.get("code") instanceof String code) || code.isBlank()
                || !(saved.get("status") instanceof String status)
                || !(saved.get("waiting") instanceof Boolean waiting)) return null;
        // A completed row may have atomically created a new waiting session.
        boolean chained = COMPLETED.equals(session.getStatus()) && WAITING_USER.equals(status);
        if ((!chained && !status.equals(session.getStatus())) || waiting != chained
                || success != (COMPLETED.equals(session.getStatus()) || CANCELLED.equals(session.getStatus()))) return null;
        return safeMap(saved);
    }

    private boolean ownershipMatches(RuntimeInteractionSessionEntity session, Ownership ownership) {
        if (ownership == null) {
            return !requiresOwnership(session);
        }
        if (requiresOwnership(session)) {
            if (ownership.trustedIdentity() == null
                    || !StringUtils.hasText(session.getSessionId())
                    || !StringUtils.hasText(session.getAppId())
                    || !StringUtils.hasText(session.getUserId())) {
                return false;
            }
            var identity = ownership.trustedIdentity();
            if (identity.source() == WorkflowExecutionIdentity.Source.PROJECT_WORKFLOW_API) {
                return identity.canResolveProjectCredential()
                        && identity.authorizeProjectCredential(null, session.getAppId())
                        && eq(session.getSessionId(), ownership.sessionId())
                        && eq(session.getAppId(), ownership.appId())
                        && eq(session.getUserId(), identity.userId())
                        && eq(session.getTenantId(), ownership.tenantId());
            }
            if (!identity.canResolveUserAcl()) {
                return false;
            }
            boolean business = identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION
                    || identity.source() == WorkflowExecutionIdentity.Source.MCP_EMPLOYEE;
            boolean scoped = identity.projectId() != null || StringUtils.hasText(identity.projectCode());
            if (business && ((identity.source() == WorkflowExecutionIdentity.Source.MCP_EMPLOYEE && !scoped)
                    || (scoped && !identity.authorizeProjectCredential(null, session.getAppId())))) return false;
            return eq(session.getSessionId(), ownership.sessionId())
                    && eq(session.getAppId(), ownership.appId())
                    && eq(session.getUserId(), ownership.userId())
                    && eq(session.getTenantId(), ownership.tenantId());
        }
        if (StringUtils.hasText(session.getSessionId()) && !eq(session.getSessionId(), ownership.sessionId())) {
            return false;
        }
        if (StringUtils.hasText(session.getAppId()) && !eq(session.getAppId(), ownership.appId())) {
            return false;
        }
        if (StringUtils.hasText(session.getTenantId()) && !eq(session.getTenantId(), ownership.tenantId())) {
            return false;
        }
        if (StringUtils.hasText(session.getUserId()) && !eq(session.getUserId(), ownership.userId())) {
            return false;
        }
        return true;
    }

    private boolean eq(String expected, String actual) {
        return StringUtils.hasText(expected) && expected.equals(actual);
    }

    private boolean payloadMatches(String storedJson, String action, Map<String, Object> values) {
        Map<String, Object> stored;
        try {
            stored = sessionService.readMap(storedJson);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        return stored != null && Integer.valueOf(1).equals(stored.get("submissionSchemaVersion"))
                && action.equals(stored.get("action"))
                && sessionService.readMap(sessionService.writeJson(values)).equals(stored.get("values"));
    }

    private Map<String, Object> submittedPayload(Map<String, Object> request) {
        if (request == null) return Map.of();
        if (request.get("uiSubmit") instanceof Map<?, ?> ui && ui.containsKey("values")) {
            return safeMap(ui.get("values"));
        }
        return safeMap(request.get("values"));
    }

    private String interactionType(RuntimeGraphSpecExecutionResult result) {
        if (result.metadata() != null && result.metadata().get("interactionType") != null) {
            return String.valueOf(result.metadata().get("interactionType"));
        }
        return "COLLECT_INPUT";
    }

    private Integer ttlSeconds(Object uiRequest) {
        if (uiRequest instanceof Map<?, ?> map && map.get("ttlSeconds") instanceof Number number) {
            return number.intValue();
        }
        return 3600;
    }

    private Map<String, Object> failure(String code, String answer, String sessionId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("code", code);
        body.put("answer", answer);
        body.put("interactionSessionId", sessionId);
        body.put("interactionId", sessionId);
        return body;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> safeMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null) {
                copy.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return copy;
    }

    private static String ownershipUser(Ownership ownership) {
        return ownership == null ? null : ownership.userId();
    }

    private String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    /** User and tenant come only from the attested execution identity, never the submit body. */
    public record Ownership(String appId, String sessionId, WorkflowExecutionIdentity trustedIdentity) {
        public String tenantId() {
            return trustedIdentity == null ? null : trustedIdentity.tenantId();
        }

        public String userId() {
            return trustedIdentity != null && trustedIdentity.canResolveUserAcl() ? trustedIdentity.userId() : null;
        }
    }
}

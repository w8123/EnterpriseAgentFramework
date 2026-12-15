package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeStepExecutionObserver;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowApprovalService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointCodec;
import com.enterprise.ai.runtime.execution.context.WorkflowOutputAliasWriter;
import com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.execution.kernel.RuntimeContextCopies;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionException;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.castMap;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.firstNonBlank;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.newExecutionId;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.newTraceId;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.projectIdentity;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.requireExecutionId;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.requireProjectCode;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.text;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.ttlSeconds;

/**
 * Step-level checkpointer, state-history inspection ({@code getStateHistory}), state patching & fork
 * ({@code updateState} / time-travel), and crash/breakpoint continuation ({@code recover}) for
 * project-governed published Workflow executions.
 */
@Service
public class RuntimeWorkflowCheckpointService {

    private final RuntimeWorkflowCheckpointStore checkpointStore;
    private final RuntimeProjectWorkflowExecutionStore executionStore;
    private final RuntimePublishedWorkflowSnapshotQuery snapshotQuery;
    private final RuntimeWorkflowDefinitionMapper workflowMapper;
    private final RuntimeGraphSpecExecutor graphSpecExecutor;
    private final ObjectMapper objectMapper;
    private final WorkflowCheckpointCodec checkpointCodec;
    private final Set<String> activeRecoveries = ConcurrentHashMap.newKeySet();
    private volatile RuntimeProjectWorkflowExecutionMapper executionMapper;
    private volatile RuntimeWorkflowInteractionSessionService interactionSessionService;

    public RuntimeWorkflowCheckpointService(RuntimeWorkflowCheckpointStore checkpointStore,
                                            RuntimeProjectWorkflowExecutionStore executionStore,
                                            RuntimePublishedWorkflowSnapshotQuery snapshotQuery,
                                            RuntimeWorkflowDefinitionMapper workflowMapper,
                                            RuntimeGraphSpecExecutor graphSpecExecutor,
                                            ObjectMapper objectMapper) {
        this(checkpointStore, executionStore, snapshotQuery, workflowMapper, graphSpecExecutor, objectMapper, null, null);
    }

    @Autowired
    public RuntimeWorkflowCheckpointService(
            RuntimeWorkflowCheckpointStore checkpointStore,
            RuntimeProjectWorkflowExecutionStore executionStore,
            RuntimePublishedWorkflowSnapshotQuery snapshotQuery,
            RuntimeWorkflowDefinitionMapper workflowMapper,
            RuntimeGraphSpecExecutor graphSpecExecutor,
            ObjectMapper objectMapper,
            @Autowired(required = false) RuntimeProjectWorkflowExecutionMapper executionMapper,
            @Autowired(required = false) RuntimeWorkflowInteractionSessionService interactionSessionService) {
        this.checkpointStore = checkpointStore;
        this.executionStore = executionStore;
        this.snapshotQuery = snapshotQuery;
        this.workflowMapper = workflowMapper;
        this.graphSpecExecutor = graphSpecExecutor;
        this.objectMapper = objectMapper;
        this.checkpointCodec = new WorkflowCheckpointCodec(objectMapper);
        this.executionMapper = executionMapper;
        this.interactionSessionService = interactionSessionService;
    }

    public void setExecutionMapper(RuntimeProjectWorkflowExecutionMapper executionMapper) {
        this.executionMapper = executionMapper;
    }

    public void setInteractionSessionService(RuntimeWorkflowInteractionSessionService interactionSessionService) {
        this.interactionSessionService = interactionSessionService;
    }

    public record CheckpointSummaryView(
            String checkpointId,
            String executionId,
            String parentCheckpointId,
            int stepIndex,
            String phase,
            String nodeId,
            String nodeType,
            String nextNodeId,
            String status,
            boolean sideEffectCommitted,
            Map<String, Object> variables,
            Map<String, Object> conversationVariables,
            Object nodeOutput,
            String createdAt) {
    }

    public record CheckpointDetailView(
            String checkpointId,
            String executionId,
            String parentCheckpointId,
            String projectCode,
            String workflowId,
            Long versionId,
            int stepIndex,
            String phase,
            String nodeId,
            String nodeType,
            String nextNodeId,
            String status,
            boolean sideEffectCommitted,
            Map<String, Object> variables,
            Map<String, Object> params,
            Map<String, Object> conversationVariables,
            Map<String, Object> nodeOutputs,
            Object nodeOutput,
            Object lastOutput,
            String createdAt) {
    }

    public record UpdateStateRequest(
            Long projectId,
            String projectCode,
            String checkpointId,
            Map<String, Object> values,
            Map<String, Object> conversationVariables,
            Map<String, Object> nodeOutputs,
            String asNode,
            String resumeNodeId,
            Boolean forkAndRun,
            Boolean allowSideEffectReplay,
            List<String> interruptBefore,
            List<String> interruptAfter,
            String actorId) {
    }

    public record RecoverRequest(
            Long projectId,
            String projectCode,
            String checkpointId,
            Boolean allowSideEffectReplay,
            List<String> interruptBefore,
            List<String> interruptAfter,
            String actorId) {
    }

    public RuntimeStepExecutionObserver createObserver(String projectCode,
                                                       String executionId,
                                                       String workflowId,
                                                       Long versionId,
                                                       String graphSpecJson,
                                                       int initialStepIndex,
                                                       String initialParentCheckpointId,
                                                       List<String> interruptBefore,
                                                       List<String> interruptAfter,
                                                       String bypassBeforeNodeId) {
        Set<String> beforeSet = sanitizeNodeSet(interruptBefore);
        Set<String> afterSet = sanitizeNodeSet(interruptAfter);
        AtomicReference<String> lastCheckpointId = new AtomicReference<>(initialParentCheckpointId);
        return new RuntimeStepExecutionObserver() {
            @Override
            public int initialStepIndex() {
                return initialStepIndex;
            }

            @Override
            public Set<String> interruptBefore() {
                return beforeSet;
            }

            @Override
            public Set<String> interruptAfter() {
                return afterSet;
            }

            @Override
            public boolean shouldInterruptBefore(String nodeId, int loopIndex) {
                if (loopIndex == 0 && bypassBeforeNodeId != null && bypassBeforeNodeId.equals(nodeId)) {
                    return false;
                }
                return nodeId != null && beforeSet.contains(nodeId);
            }

            @Override
            public void onStepCheckpoint(StepSnapshot snapshot) {
                String cpId = recordStepSnapshot(
                        projectCode,
                        executionId,
                        lastCheckpointId.get(),
                        workflowId,
                        versionId,
                        graphSpecJson,
                        snapshot);
                if (cpId != null) {
                    lastCheckpointId.set(cpId);
                }
            }
        };
    }

    public String recordStepSnapshot(String projectCode,
                                     String executionId,
                                     String parentCheckpointId,
                                     String workflowId,
                                     Long versionId,
                                     String graphSpecJson,
                                     RuntimeStepExecutionObserver.StepSnapshot snapshot) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(executionId)
                || !StringUtils.hasText(graphSpecJson) || snapshot == null) {
            return null;
        }
        String suspendedNode = firstNonBlank(snapshot.nextNodeId(), snapshot.nodeId());
        if (!StringUtils.hasText(suspendedNode)) {
            suspendedNode = snapshot.nodeId();
        }
        WorkflowCheckpointCodec.EncodedCheckpoint encoded = checkpointCodec.encode(
                snapshot.checkpointState(), graphSpecJson, suspendedNode);
        String checkpointId = "wfcp_" + UUID.randomUUID().toString().replace("-", "");
        RuntimeWorkflowCheckpointEntity entity = new RuntimeWorkflowCheckpointEntity();
        entity.setCheckpointId(checkpointId);
        entity.setExecutionId(executionId);
        entity.setParentCheckpointId(parentCheckpointId);
        entity.setProjectCode(projectCode);
        entity.setWorkflowId(workflowId);
        entity.setVersionId(versionId);
        entity.setStepIndex(snapshot.stepIndex());
        entity.setPhase(snapshot.phase());
        entity.setNodeId(snapshot.nodeId());
        entity.setNodeType(snapshot.nodeType());
        entity.setNextNodeId(snapshot.nextNodeId());
        entity.setStatus(snapshot.status());
        entity.setCheckpointSchemaVersion(encoded.schemaVersion());
        entity.setExecutionEngineVersion(encoded.engineVersion());
        entity.setCheckpointDigest(encoded.digest());
        entity.setCheckpointSizeBytes(encoded.sizeBytes());
        entity.setStateJson(encoded.json());
        entity.setNodeOutputJson(writeJsonQuietly(snapshot.nodeOutput()));
        entity.setSideEffectCommitted(snapshot.sideEffectCommitted());
        entity.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        checkpointStore.save(entity);
        return checkpointId;
    }

    public List<CheckpointSummaryView> listCheckpoints(String projectCode, String executionId) {
        String code = requireProjectCode(projectCode);
        String execId = requireExecutionId(executionId);
        ExecutionView exec = requireExecution(code, execId);
        String graphJson = resolveGraphJson(exec);
        return checkpointStore.listByExecution(code, execId).stream()
                .map(row -> toSummaryView(row, graphJson))
                .toList();
    }

    public CheckpointDetailView getCheckpoint(String projectCode, String executionId, String checkpointId) {
        String code = requireProjectCode(projectCode);
        String execId = requireExecutionId(executionId);
        String cpId = requireCheckpointId(checkpointId);
        ExecutionView exec = requireExecution(code, execId);
        RuntimeWorkflowCheckpointEntity row = checkpointStore.findById(code, execId, cpId)
                .orElseThrow(() -> new ExecutionException(404, "WORKFLOW_CHECKPOINT_NOT_FOUND",
                        "Workflow checkpoint not found: " + cpId));
        return toDetailView(row, resolveGraphJson(exec));
    }

    public Map<String, Object> updateState(String projectCode,
                                           Long projectId,
                                           String executionId,
                                           UpdateStateRequest request) {
        String code = requireProjectCode(projectCode);
        String execId = requireExecutionId(executionId);
        ExecutionView baseExec = requireExecution(code, execId);
        RuntimeWorkflowCheckpointEntity baseCp = resolveTargetCheckpoint(
                code, execId, request == null ? null : request.checkpointId());
        String graphJson = resolveGraphJson(baseExec);
        GraphSpec graph = parseGraph(graphJson);
        Map<String, Object> state = RuntimeContextCopies.copy(decodeCheckpointState(baseCp, graphJson));

        if (request != null && request.values() != null) {
            request.values().forEach((rawKey, value) -> {
                if (!StringUtils.hasText(rawKey)) return;
                String normalized;
                try {
                    normalized = WorkflowVariableNamespaces.normalizeBusinessWriteTarget(rawKey);
                } catch (IllegalArgumentException ex) {
                    throw new ExecutionException(400, "WORKFLOW_STATE_FIELD_FORBIDDEN", ex.getMessage());
                }
                WorkflowOutputAliasWriter.writeBusinessPath(state, normalized, RuntimeContextCopies.deepCopyValue(value));
            });
        }
        if (request != null && request.conversationVariables() != null) {
            request.conversationVariables().forEach((rawKey, value) -> {
                if (!StringUtils.hasText(rawKey)) return;
                String key = rawKey.trim();
                if (!WorkflowVariableNamespaces.isValidAlias(key) || WorkflowVariableNamespaces.isReservedAlias(key)) {
                    throw new ExecutionException(400, "WORKFLOW_CONVERSATION_VAR_INVALID",
                            "Invalid conversation variable name: " + key);
                }
                WorkflowOutputAliasWriter.writeBusinessPath(
                        state,
                        WorkflowVariableNamespaces.CONVERSATION_ROOT + "." + key,
                        RuntimeContextCopies.deepCopyValue(value));
            });
        }
        if (request != null && request.nodeOutputs() != null && !request.nodeOutputs().isEmpty()) {
            Map<String, Object> existingOutputs = state.get("nodeOutput") instanceof Map<?, ?> m
                    ? castMap(m) : new LinkedHashMap<>();
            request.nodeOutputs().forEach((nodeId, out) -> {
                if (StringUtils.hasText(nodeId)) {
                    String trimmed = nodeId.trim();
                    Object copiedOut = RuntimeContextCopies.deepCopyValue(out);
                    existingOutputs.put(trimmed, copiedOut);
                    String flatPrefix = "nodeOutput." + trimmed + ".";
                    state.keySet().removeIf(k -> k != null && k.startsWith(flatPrefix));
                    state.put("nodeOutput." + trimmed, copiedOut);
                    if (copiedOut instanceof Map<?, ?> outMap) {
                        outMap.forEach((fieldKey, fieldVal) -> {
                            if (fieldKey != null) {
                                state.put(flatPrefix + fieldKey, fieldVal);
                            }
                        });
                    }
                    state.put("lastOutput", copiedOut);
                }
            });
            state.put("nodeOutput", existingOutputs);
        }

        String requestedResume = request == null ? null : text(request.resumeNodeId());
        String asNode = request == null ? null : text(request.asNode());
        String targetResumeNode = firstNonBlank(requestedResume,
                firstNonBlank(baseCp.getNextNodeId(), baseCp.getNodeId()));
        if (StringUtils.hasText(targetResumeNode) && !graphContainsNode(graph, targetResumeNode)) {
            throw new ExecutionException(400, "WORKFLOW_RESUME_NODE_INVALID",
                    "Target resumeNodeId does not exist in workflow GraphSpec: " + targetResumeNode);
        }

        int baseStepIdx = baseCp.getStepIndex() == null ? 0 : baseCp.getStepIndex();
        boolean sideEffectCommitted = Boolean.TRUE.equals(baseCp.getSideEffectCommitted());
        boolean hasLaterCommittedSideEffect = hasCommittedSideEffectAfterStep(code, execId, baseStepIdx);
        boolean forkAndRun = request != null && Boolean.TRUE.equals(request.forkAndRun());
        boolean allowReplay = request != null && Boolean.TRUE.equals(request.allowSideEffectReplay());
        if (forkAndRun && (sideEffectCommitted || hasLaterCommittedSideEffect) && !allowReplay) {
            throw new ExecutionException(409, "WORKFLOW_SIDE_EFFECT_REPLAY_GUARD",
                    "Checkpoint execution has committed non-idempotent side-effects; set allowSideEffectReplay=true to confirm fork execution");
        }

        int nextStepIdx = baseStepIdx + 1;
        String effectiveNodeId = firstNonBlank(asNode, baseCp.getNodeId());
        String patchedCpId = recordStepSnapshot(
                code,
                execId,
                baseCp.getCheckpointId(),
                baseExec.workflowId(),
                baseExec.versionId(),
                graphJson,
                new RuntimeStepExecutionObserver.StepSnapshot(
                        nextStepIdx,
                        "STATE_PATCH",
                        effectiveNodeId,
                        baseCp.getNodeType(),
                        targetResumeNode,
                        "PATCHED",
                        state,
                        request != null ? request.values() : null,
                        sideEffectCommitted));
        CheckpointDetailView patchedView = getCheckpoint(code, execId, patchedCpId);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("checkpoint", patchedView);
        if (!forkAndRun) {
            return response;
        }
        if (!StringUtils.hasText(targetResumeNode)) {
            throw new ExecutionException(409, "WORKFLOW_CHECKPOINT_TERMINAL",
                    "Checkpoint has no nextNodeId to fork execution from; specify resumeNodeId explicitly");
        }
        String forkedExecId = newExecutionId();
        ExecutionView forkedView = executeFromPersistedState(
                code,
                projectId,
                forkedExecId,
                newTraceId(),
                baseExec,
                graphJson,
                state,
                targetResumeNode,
                nextStepIdx,
                patchedCpId,
                request.interruptBefore(),
                request.interruptAfter(),
                targetResumeNode);
        response.put("forkedExecution", forkedView);
        return response;
    }

    public ExecutionView recover(String projectCode,
                                 Long projectId,
                                 String executionId,
                                 RecoverRequest request) {
        String code = requireProjectCode(projectCode);
        String execId = requireExecutionId(executionId);
        ExecutionView preCheckExec = requireExecution(code, execId);
        String requestedCpId = request == null ? null : text(request.checkpointId());
        if ("COMPLETED".equals(preCheckExec.status()) && !StringUtils.hasText(requestedCpId)) {
            return preCheckExec;
        }
        RuntimeWorkflowCheckpointEntity cp = resolveTargetCheckpoint(code, execId, requestedCpId);
        if (!activeRecoveries.add(execId)) {
            throw new ExecutionException(409, "WORKFLOW_EXECUTION_ALREADY_RUNNING",
                    "Another recovery is already in progress for workflow execution: " + execId);
        }
        try {
            ExecutionView currentExec = requireExecution(code, execId);
            if ("COMPLETED".equals(currentExec.status()) && !StringUtils.hasText(requestedCpId)) {
                return currentExec;
            }
            if ("RUNNING".equalsIgnoreCase(currentExec.status())) {
                throw new ExecutionException(409, "WORKFLOW_EXECUTION_ALREADY_RUNNING",
                        "Workflow execution is already RUNNING and cannot be concurrently recovered: " + execId);
            }
            if ("CANCELLED".equalsIgnoreCase(currentExec.status())) {
                throw new ExecutionException(409, "WORKFLOW_EXECUTION_CANCELLED",
                        "Cancelled workflow execution cannot be recovered in place; use forkAndRun instead: " + execId);
            }
            int cpStepIdx = cp.getStepIndex() == null ? 0 : cp.getStepIndex();
            boolean allowReplay = request != null && Boolean.TRUE.equals(request.allowSideEffectReplay());
            boolean hasLaterCommittedSideEffect = hasCommittedSideEffectAfterStep(code, execId, cpStepIdx);
            boolean failedWithSideEffect = Boolean.TRUE.equals(cp.getSideEffectCommitted())
                    && ("FAILED".equalsIgnoreCase(cp.getStatus()) || "FAILED".equalsIgnoreCase(currentExec.status()));
            if ((failedWithSideEffect || hasLaterCommittedSideEffect) && !allowReplay) {
                throw new ExecutionException(409, "WORKFLOW_RECOVERY_UNSAFE_SIDE_EFFECT",
                        "Execution failed on or after a non-idempotent write; verify upstream state or set allowSideEffectReplay=true");
            }
            String graphJson = resolveGraphJson(currentExec);
            Map<String, Object> state = RuntimeContextCopies.copy(decodeCheckpointState(cp, graphJson));
            String resumeNodeId = "AFTER_NODE".equalsIgnoreCase(cp.getPhase())
                    || "STATE_PATCH".equalsIgnoreCase(cp.getPhase())
                    ? firstNonBlank(cp.getNextNodeId(), cp.getNodeId())
                    : firstNonBlank(cp.getNodeId(), cp.getNextNodeId());
            if (!StringUtils.hasText(resumeNodeId)) {
                throw new ExecutionException(409, "WORKFLOW_RECOVERY_NO_RESUME_NODE",
                        "Latest checkpoint is already at a terminal step and has no next node to resume");
            }
            claimExecutionForRecovery(code, projectId, currentExec);
            // Clear stale terminal failure markers while keeping var/conversation/nodeOutput intact.
            state.remove("__interactionResume");
            String bypassBeforeNode = "BREAKPOINT_PAUSED".equalsIgnoreCase(cp.getStatus()) ? resumeNodeId : null;
            return executeFromPersistedState(
                    code,
                    projectId,
                    execId,
                    firstNonBlank(currentExec.traceId(), newTraceId()),
                    currentExec,
                    graphJson,
                    state,
                    resumeNodeId,
                    cpStepIdx,
                    cp.getCheckpointId(),
                    request == null ? null : request.interruptBefore(),
                    request == null ? null : request.interruptAfter(),
                    bypassBeforeNode);
        } finally {
            activeRecoveries.remove(execId);
        }
    }

    private void claimExecutionForRecovery(String projectCode, Long projectId, ExecutionView currentExec) {
        RuntimeProjectWorkflowExecutionMapper currentMapper = this.executionMapper;
        if (currentMapper != null) {
            try {
                int updated = currentMapper.update(
                        null,
                        Wrappers.<RuntimeProjectWorkflowExecutionEntity>lambdaUpdate()
                                .eq(RuntimeProjectWorkflowExecutionEntity::getExecutionId, currentExec.executionId())
                                .eq(RuntimeProjectWorkflowExecutionEntity::getProjectCode, projectCode)
                                .eq(RuntimeProjectWorkflowExecutionEntity::getStatus, currentExec.status())
                                .ne(RuntimeProjectWorkflowExecutionEntity::getStatus, "RUNNING")
                                .set(RuntimeProjectWorkflowExecutionEntity::getStatus, "RUNNING")
                                .set(RuntimeProjectWorkflowExecutionEntity::getWaiting, false)
                                .set(RuntimeProjectWorkflowExecutionEntity::getUpdatedAt, LocalDateTime.now(ZoneOffset.UTC)));
                if (updated != 1) {
                    RuntimeProjectWorkflowExecutionEntity dbRow = currentMapper.selectById(currentExec.executionId());
                    if (dbRow != null) {
                        throw new ExecutionException(409, "WORKFLOW_EXECUTION_ALREADY_RUNNING",
                                "Workflow execution recovery lost atomic status claim: " + currentExec.executionId());
                    }
                }
            } catch (DataAccessException ignored) {
                // In-memory store fallback when DB table has not been migrated.
            }
        }
        Long resolvedProjectId = resolveProjectId(projectId, currentExec.workflowId());
        ExecutionView running = new ExecutionView(
                currentExec.executionId(),
                currentExec.traceId(),
                projectCode,
                currentExec.workflowId(),
                currentExec.workflowCode(),
                currentExec.versionId(),
                "RUNNING",
                true,
                false,
                "WORKFLOW_EXECUTION_RUNNING",
                null,
                null,
                currentExec.nodeId(),
                currentExec.nodeType(),
                null,
                null,
                null,
                currentExec.startedAt(),
                Instant.now().toString(),
                currentExec.idempotencyKey(),
                currentExec.businessKey(),
                currentExec.conversationId(),
                currentExec.conversationVariables());
        executionStore.save(resolvedProjectId, projectCode, running, null, null);
    }

    private boolean hasCommittedSideEffectAfterStep(String projectCode, String executionId, int baseStepIdx) {
        return checkpointStore.listByExecution(projectCode, executionId).stream()
                .anyMatch(row -> row != null
                        && (row.getStepIndex() == null ? 0 : row.getStepIndex()) > baseStepIdx
                        && Boolean.TRUE.equals(row.getSideEffectCommitted()));
    }

    private ExecutionView executeFromPersistedState(String projectCode,
                                                    Long projectId,
                                                    String targetExecutionId,
                                                    String traceId,
                                                    ExecutionView templateExec,
                                                    String graphJson,
                                                    Map<String, Object> state,
                                                    String resumeNodeId,
                                                    int baseStepIdx,
                                                    String parentCheckpointId,
                                                    List<String> interruptBefore,
                                                    List<String> interruptAfter,
                                                    String bypassBeforeNodeId) {
        Map<String, Object> executionState = RuntimeContextCopies.copy(state);
        executionState.put("runId", targetExecutionId);
        executionState.put("traceId", traceId);
        executionState.put("workflowId", templateExec.workflowId());
        executionState.put("workflowVersionId", templateExec.versionId());
        executionState.put("projectCode", projectCode);

        Long resolvedProjectId = resolveProjectId(projectId, templateExec.workflowId());
        WorkflowExecutionIdentity identity = projectIdentity(resolvedProjectId, projectCode);
        RuntimeStepExecutionObserver observer = createObserver(
                projectCode,
                targetExecutionId,
                templateExec.workflowId(),
                templateExec.versionId(),
                graphJson,
                baseStepIdx,
                parentCheckpointId,
                interruptBefore,
                interruptAfter,
                bypassBeforeNodeId);

        String startedAt = targetExecutionId.equals(templateExec.executionId())
                && StringUtils.hasText(templateExec.startedAt())
                ? templateExec.startedAt()
                : Instant.now().toString();
        RuntimeGraphSpecExecutionResult result;
        try {
            result = graphSpecExecutor.executeFromCheckpoint(
                    graphJson,
                    executionState,
                    resumeNodeId,
                    WorkflowCheckpointCodec.SCHEMA_VERSION,
                    WorkflowCheckpointCodec.ENGINE_VERSION,
                    identity,
                    observer);
        } catch (RuntimeException ex) {
            ExecutionView failed = new ExecutionView(
                    targetExecutionId, traceId, projectCode, templateExec.workflowId(), templateExec.workflowCode(),
                    templateExec.versionId(), "FAILED", false, false, "WORKFLOW_EXECUTION_FAILED",
                    null, null, resumeNodeId, null, null, null, ex.getMessage(),
                    startedAt, Instant.now().toString(), null, templateExec.businessKey());
            executionStore.save(resolvedProjectId, projectCode, failed, null, null);
            throw ex;
        }

        ExecutionView updated = buildAndRegisterExecutionView(
                targetExecutionId,
                traceId,
                projectCode,
                templateExec,
                graphJson,
                executionState,
                identity,
                startedAt,
                result);
        executionStore.save(resolvedProjectId, projectCode, updated, null, null);
        return updated;
    }

    private ExecutionView buildAndRegisterExecutionView(String executionId,
                                                        String traceId,
                                                        String projectCode,
                                                        ExecutionView base,
                                                        String graphJson,
                                                        Map<String, Object> executionState,
                                                        WorkflowExecutionIdentity identity,
                                                        String startedAt,
                                                        RuntimeGraphSpecExecutionResult result) {
        if (result != null && result.isWaitingUser()) {
            boolean isBreakpoint = result.metadata() != null
                    && "BREAKPOINT".equals(result.metadata().get("interactionType"));
            if (!isBreakpoint) {
                String interactionId = StringUtils.hasText(result.interactionId())
                        ? result.interactionId().trim()
                        : WorkflowInteractionCodes.ID_PREFIX + UUID.randomUUID().toString().replace("-", "");
                Object effectiveUiRequest = result.uiRequest();
                RuntimeWorkflowInteractionSessionService currentSessionService = this.interactionSessionService;
                if (currentSessionService != null) {
                    String interactionType = result.metadata() != null && result.metadata().get("interactionType") != null
                            ? String.valueOf(result.metadata().get("interactionType"))
                            : ("HUMAN_APPROVAL".equals(result.nodeType()) ? "HUMAN_APPROVAL" : "COLLECT_INPUT");
                    Map<String, Object> checkpoint = new LinkedHashMap<>(
                            result.resumeCheckpoint() == null || result.resumeCheckpoint().isEmpty()
                                    ? executionState
                                    : result.resumeCheckpoint());
                    checkpoint.put(WorkflowInteractionCodes.PENDING_INTERACTION_ID_KEY, interactionId);
                    checkpoint.put(WorkflowInteractionCodes.PENDING_INTERACTION_NODE_KEY, result.nodeId());
                    checkpoint.remove("submittedPayload");
                    checkpoint.remove(WorkflowInteractionCodes.RESUME_CONTEXT_KEY);

                    Map<String, Object> baseContinuation = new LinkedHashMap<>();
                    if (StringUtils.hasText(base.workflowCode())) {
                        baseContinuation.put("workflowCode", base.workflowCode());
                    }
                    if (StringUtils.hasText(base.conversationId())) {
                        baseContinuation.put("conversationId", base.conversationId());
                    }

                    String userId = identity == null ? null : identity.userId();
                    Map<String, Object> runner = new LinkedHashMap<>();
                    if (userId != null) {
                        runner.put("userId", userId);
                    }
                    runner.put("displayName", projectCode);
                    String workflowName = resolveWorkflowName(base.workflowId(), base.workflowCode());

                    RuntimeWorkflowInteractionSessionService.CreateRequest baseCreate =
                            new RuntimeWorkflowInteractionSessionService.CreateRequest(
                                    interactionId,
                                    "WORKFLOW",
                                    executionId,
                                    traceId,
                                    base.workflowId(),
                                    base.versionId(),
                                    graphJson,
                                    result.nodeId(),
                                    interactionType,
                                    checkpoint,
                                    result.uiRequest(),
                                    baseContinuation,
                                    projectCode,
                                    projectCode,
                                    executionId,
                                    userId,
                                    ttlSeconds(result.uiRequest()));
                    RuntimeWorkflowInteractionSessionService.CreateRequest effectiveCreate =
                            RuntimeWorkflowApprovalService.assign(
                                    baseCreate,
                                    result.metadata(),
                                    runner,
                                    Map.of("workflowName", workflowName));
                    currentSessionService.createWaitingSession(effectiveCreate);
                    effectiveUiRequest = effectiveCreate.uiRequest();
                }
                String now = Instant.now().toString();
                return new ExecutionView(
                        executionId, traceId, projectCode, base.workflowId(), base.workflowCode(),
                        base.versionId(), "WAITING_INPUT", true, true, result.code(),
                        result.answer(), null, result.nodeId(), result.nodeType(),
                        interactionId, effectiveUiRequest, null,
                        startedAt, now, null, base.businessKey(), base.conversationId(), base.conversationVariables());
            }
        }
        return toExecutionView(executionId, traceId, projectCode, base, startedAt, result);
    }

    private static ExecutionView toExecutionView(String executionId,
                                                 String traceId,
                                                 String projectCode,
                                                 ExecutionView base,
                                                 String startedAt,
                                                 RuntimeGraphSpecExecutionResult result) {
        String now = Instant.now().toString();
        if (result == null) {
            return new ExecutionView(executionId, traceId, projectCode, base.workflowId(), base.workflowCode(),
                    base.versionId(), "FAILED", false, false, "WORKFLOW_EXECUTION_EMPTY",
                    null, null, null, null, null, null, "Workflow returned no result",
                    startedAt, now, null, base.businessKey());
        }
        if (result.isWaitingUser()) {
            boolean isBreakpoint = result.metadata() != null
                    && "BREAKPOINT".equals(result.metadata().get("interactionType"));
            String code = isBreakpoint ? "WORKFLOW_BREAKPOINT_PAUSED" : result.code();
            return new ExecutionView(executionId, traceId, projectCode, base.workflowId(), base.workflowCode(),
                    base.versionId(), "WAITING_INPUT", true, true, code,
                    result.answer(), null, result.nodeId(), result.nodeType(),
                    result.interactionId(), result.uiRequest(), null,
                    startedAt, now, null, base.businessKey());
        }
        if (result.success()) {
            Object structured = result.metadata() == null ? null : result.metadata().get("structuredOutput");
            return new ExecutionView(executionId, traceId, projectCode, base.workflowId(), base.workflowCode(),
                    base.versionId(), "COMPLETED", true, false, result.code(),
                    result.answer(), structured, result.nodeId(), result.nodeType(),
                    null, null, null, startedAt, now, null, base.businessKey());
        }
        return new ExecutionView(executionId, traceId, projectCode, base.workflowId(), base.workflowCode(),
                base.versionId(), "FAILED", false, false, result.code(),
                null, null, result.nodeId(), result.nodeType(),
                null, null, result.answer(), startedAt, now, null, base.businessKey());
    }

    private ExecutionView requireExecution(String projectCode, String executionId) {
        return executionStore.findById(projectCode, executionId)
                .orElseThrow(() -> new ExecutionException(404, "WORKFLOW_EXECUTION_NOT_FOUND",
                        "Workflow execution not found: " + executionId));
    }

    private RuntimeWorkflowCheckpointEntity resolveTargetCheckpoint(String projectCode,
                                                                    String executionId,
                                                                    String checkpointId) {
        if (StringUtils.hasText(checkpointId)) {
            String cpId = requireCheckpointId(checkpointId);
            return checkpointStore.findById(projectCode, executionId, cpId)
                    .orElseThrow(() -> new ExecutionException(404, "WORKFLOW_CHECKPOINT_NOT_FOUND",
                            "Workflow checkpoint not found: " + cpId));
        }
        return checkpointStore.findLatest(projectCode, executionId)
                .orElseThrow(() -> new ExecutionException(404, "WORKFLOW_CHECKPOINT_EMPTY",
                        "No persisted step checkpoints found for execution: " + executionId));
    }

    private String resolveGraphJson(ExecutionView exec) {
        try {
            RuntimePublishedWorkflowSnapshot snap = snapshotQuery.resolve(exec.workflowId(), exec.versionId());
            if (snap != null && StringUtils.hasText(snap.graphSpecJson())) {
                return snap.graphSpecJson();
            }
        } catch (RuntimeException ex) {
            throw new ExecutionException(404, "WORKFLOW_VERSION_NOT_FOUND",
                    "Published workflow snapshot unavailable: " + ex.getMessage());
        }
        throw new ExecutionException(404, "WORKFLOW_VERSION_NOT_FOUND", "Published workflow snapshot unavailable");
    }

    private GraphSpec parseGraph(String graphJson) {
        try {
            return objectMapper.readValue(graphJson, GraphSpec.class);
        } catch (Exception ex) {
            throw new ExecutionException(500, "WORKFLOW_GRAPH_CORRUPTED", "Stored GraphSpec JSON cannot be parsed");
        }
    }

    private static boolean graphContainsNode(GraphSpec graph, String nodeId) {
        if (graph == null || graph.getNodes() == null || !StringUtils.hasText(nodeId)) {
            return false;
        }
        return graph.getNodes().stream().anyMatch(n -> n != null && nodeId.equals(text(n.getId())));
    }

    private Map<String, Object> decodeCheckpointState(RuntimeWorkflowCheckpointEntity row, String graphJson) {
        String expectedNode = firstNonBlank(row.getNextNodeId(), row.getNodeId());
        WorkflowCheckpointCodec.DecodedCheckpoint decoded = checkpointCodec.decode(
                row.getStateJson(),
                row.getCheckpointSchemaVersion(),
                row.getExecutionEngineVersion(),
                row.getCheckpointDigest(),
                row.getCheckpointSizeBytes(),
                graphJson,
                expectedNode);
        return decoded.state();
    }

    private CheckpointSummaryView toSummaryView(RuntimeWorkflowCheckpointEntity row, String graphJson) {
        Map<String, Object> state = decodeCheckpointState(row, graphJson);
        return new CheckpointSummaryView(
                row.getCheckpointId(),
                row.getExecutionId(),
                row.getParentCheckpointId(),
                row.getStepIndex() == null ? 0 : row.getStepIndex(),
                row.getPhase(),
                row.getNodeId(),
                row.getNodeType(),
                row.getNextNodeId(),
                row.getStatus(),
                Boolean.TRUE.equals(row.getSideEffectCommitted()),
                extractMap(state.get(WorkflowVariableNamespaces.VAR_ROOT)),
                extractMap(state.get(WorkflowVariableNamespaces.CONVERSATION_ROOT)),
                readJsonQuietly(row.getNodeOutputJson()),
                formatCreatedAt(row.getCreatedAt()));
    }

    private CheckpointDetailView toDetailView(RuntimeWorkflowCheckpointEntity row, String graphJson) {
        Map<String, Object> state = decodeCheckpointState(row, graphJson);
        return new CheckpointDetailView(
                row.getCheckpointId(),
                row.getExecutionId(),
                row.getParentCheckpointId(),
                row.getProjectCode(),
                row.getWorkflowId(),
                row.getVersionId(),
                row.getStepIndex() == null ? 0 : row.getStepIndex(),
                row.getPhase(),
                row.getNodeId(),
                row.getNodeType(),
                row.getNextNodeId(),
                row.getStatus(),
                Boolean.TRUE.equals(row.getSideEffectCommitted()),
                extractMap(state.get(WorkflowVariableNamespaces.VAR_ROOT)),
                extractMap(state.get("params")),
                extractMap(state.get(WorkflowVariableNamespaces.CONVERSATION_ROOT)),
                extractMap(state.get("nodeOutput")),
                readJsonQuietly(row.getNodeOutputJson()),
                state.get("lastOutput"),
                formatCreatedAt(row.getCreatedAt()));
    }

    private Long resolveProjectId(Long explicit, String workflowId) {
        if (explicit != null) return explicit;
        if (workflowMapper == null || !StringUtils.hasText(workflowId)) return null;
        RuntimeWorkflowDefinitionEntity wf = workflowMapper.selectById(workflowId);
        return wf == null ? null : wf.getProjectId();
    }

    private String resolveWorkflowName(String workflowId, String fallbackCode) {
        if (workflowMapper != null && StringUtils.hasText(workflowId)) {
            RuntimeWorkflowDefinitionEntity wf = workflowMapper.selectById(workflowId);
            if (wf != null && StringUtils.hasText(wf.getName())) {
                return wf.getName().trim();
            }
        }
        return firstNonBlank(fallbackCode, firstNonBlank(workflowId, "workflow"));
    }

    private static Set<String> sanitizeNodeSet(List<String> raw) {
        if (raw == null || raw.isEmpty()) return Set.of();
        Set<String> set = new LinkedHashSet<>();
        for (String item : raw) {
            String trimmed = text(item);
            if (trimmed != null && set.size() < 64) {
                set.add(trimmed);
            }
        }
        return Set.copyOf(set);
    }

    private static Map<String, Object> extractMap(Object raw) {
        return raw instanceof Map<?, ?> m ? castMap(m) : Map.of();
    }

    private static String requireCheckpointId(String checkpointId) {
        if (!StringUtils.hasText(checkpointId) || !checkpointId.trim().matches("[A-Za-z0-9_-]{4,96}")) {
            throw new ExecutionException(400, "CHECKPOINT_ID_INVALID", "Invalid checkpointId");
        }
        return checkpointId.trim();
    }

    private static String formatCreatedAt(LocalDateTime dt) {
        return dt == null ? null : dt.toInstant(ZoneOffset.UTC).toString();
    }

    private String writeJsonQuietly(Object val) {
        if (val == null) return null;
        try {
            return objectMapper.writeValueAsString(val);
        } catch (Exception ignored) {
            return null;
        }
    }

    private Object readJsonQuietly(String json) {
        if (!StringUtils.hasText(json)) return null;
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception ignored) {
            return json;
        }
    }
}

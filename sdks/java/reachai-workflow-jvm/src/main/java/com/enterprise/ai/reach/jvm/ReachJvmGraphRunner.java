package com.enterprise.ai.reach.jvm;

import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraphSpec;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Array;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-process JDK 17 runner for local read-only execution and hermetic unit testing of
 * {@link ReachAgentGraph} / {@link ReachGraphSpec} graphs.
 *
 * <p>Supports deterministic flow and compute nodes ({@code USER_INPUT}, {@code VARIABLE_ASSIGN},
 * {@code VARIABLE_AGGREGATOR}, {@code IF_ELSE}, {@code TEMPLATE}, {@code LIST_OPERATOR},
 * {@code LOOP}, {@code PARALLEL}, {@code CODE} in {@code expression} mode, {@code PARAMETER_EXTRACT},
 * {@code INTENT_CLASSIFIER}, inline {@code DOCUMENT_EXTRACT}, {@code ANSWER}), host-registered
 * read-only Java {@code TOOL} handlers, and optional pluggable {@link LlmBridge} /
 * {@link KnowledgeBridge} adapters. Platform-governed write, remote, or interactive nodes
 * ({@code HUMAN_APPROVAL}, {@code INTERACTION}, {@code HTTP_REQUEST}, {@code KNOWLEDGE_WRITE},
 * {@code PAGE_ACTION}, {@code MCP_CALL}, {@code SUB_WORKFLOW}) fail closed locally with
 * deterministic error codes.</p>
 */
public final class ReachJvmGraphRunner {

    private static final int MAX_STEPS = 256;
    private static final int WHILE_HARD_MAX_ITERATIONS = 50;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([^}]+?)\\s*}}");
    private static final Pattern ARITHMETIC_EXPR = Pattern.compile(
            "^\\s*([A-Za-z0-9_.\\[\\]-]+)\\s*([+\\-*/])\\s*([A-Za-z0-9_.\\[\\]-]+)\\s*$");

    public static final Set<String> PLATFORM_ONLY_TYPES = Set.of(
            "HUMAN_APPROVAL",
            "INTERACTION",
            "HTTP_REQUEST",
            "KNOWLEDGE_WRITE",
            "PAGE_ACTION",
            "MCP_CALL",
            "SUB_WORKFLOW");

    private static final Set<String> PARALLEL_FORBIDDEN_BRANCH_TYPES = Set.of(
            "PARALLEL", "ANSWER", "INTERACTION", "HUMAN_APPROVAL", "PAGE_ACTION", "USER_INPUT");

    private static final Set<String> LOOP_FORBIDDEN_BODY_TYPES = Set.of(
            "LOOP", "PARALLEL", "INTERACTION", "HUMAN_APPROVAL");

    private static final Set<String> PATH_LOCAL_KEYS = Set.of(
            "lastOutput", "previousOutput", "route", "lastRoute", "input", "userInput", "message");

    private static final Set<String> DETERMINISTIC_STOP_CODES = Set.of(
            "JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED",
            "JVM_GRAPH_PLATFORM_SANDBOX_REQUIRED",
            "JVM_GRAPH_LLM_BRIDGE_REQUIRED",
            "JVM_GRAPH_KNOWLEDGE_BRIDGE_REQUIRED");

    @FunctionalInterface
    public interface ReadOnlyToolHandler {
        Object invoke(Map<String, Object> arguments) throws Exception;
    }

    @FunctionalInterface
    public interface LlmBridge {
        String generate(String modelInstanceId, String systemPrompt, String userPrompt, Map<String, Object> context) throws Exception;
    }

    @FunctionalInterface
    public interface KnowledgeBridge {
        Object retrieve(String knowledgeBaseCode, String query, int topK, Double similarityThreshold) throws Exception;
    }

    public record LocalToolCall(String id, String name, Map<String, Object> arguments) {
    }

    public record LocalLlmTurn(String content, List<LocalToolCall> toolCalls) {
        public static LocalLlmTurn text(String content) {
            return new LocalLlmTurn(content, List.of());
        }

        public static LocalLlmTurn callTools(List<LocalToolCall> toolCalls) {
            return new LocalLlmTurn("", toolCalls == null ? List.of() : List.copyOf(toolCalls));
        }
    }

    @FunctionalInterface
    public interface ToolAwareLlmBridge {
        LocalLlmTurn chat(String modelInstanceId,
                          List<Map<String, Object>> messages,
                          List<String> allowedTools,
                          Map<String, Object> context) throws Exception;
    }

    @FunctionalInterface
    public interface MockHttpHandler {
        Object handle(String method,
                      String url,
                      Map<String, String> headers,
                      Map<String, String> queryParams,
                      Object body) throws Exception;
    }

    @FunctionalInterface
    public interface MockMcpHandler {
        Object handle(String server, String toolName, Map<String, Object> arguments) throws Exception;
    }

    @FunctionalInterface
    public interface MockSubWorkflowHandler {
        Object handle(String workflowId, Long versionId, Map<String, Object> inputs) throws Exception;
    }

    @FunctionalInterface
    public interface CodeRunner {
        Map<String, Object> run(String language, String code, Map<String, Object> inputs) throws Exception;
    }

    public record StepCheckpoint(String checkpointId,
                                 int stepIndex,
                                 String nodeId,
                                 String nodeType,
                                 String phase,
                                 String nextNodeId,
                                 Map<String, Object> context) {
    }

    public record LocalRunOptions(Set<String> interruptBefore, Set<String> interruptAfter) {
        public static LocalRunOptions defaults() {
            return new LocalRunOptions(Set.of(), Set.of());
        }

        public static LocalRunOptions interruptBefore(String... nodeIds) {
            return new LocalRunOptions(nodeIds == null ? Set.of() : Set.of(nodeIds), Set.of());
        }

        public static LocalRunOptions interruptAfter(String... nodeIds) {
            return new LocalRunOptions(Set.of(), nodeIds == null ? Set.of() : Set.of(nodeIds));
        }

        public Set<String> safeInterruptBefore() {
            return interruptBefore == null ? Set.of() : interruptBefore;
        }

        public Set<String> safeInterruptAfter() {
            return interruptAfter == null ? Set.of() : interruptAfter;
        }
    }

    private record LocalChild(Long versionId, ReachGraphSpec spec) { }

    public record SuspendedCheckpoint(ReachGraphSpec spec,
                                      String waitingNodeId,
                                      String interactionId,
                                      Map<String, Object> context,
                                      List<String> visitedNodeIds,
                                      String breakpointPhase,
                                      String nextNodeId,
                                      List<StepCheckpoint> stepCheckpoints) {
    }

    public record GraphRunResult(UUID runId,
                                 boolean success,
                                 boolean waiting,
                                 String code,
                                 String answer,
                                 String waitingNodeId,
                                 String interactionId,
                                 Map<String, Object> uiRequest,
                                 Map<String, Object> nodeOutputs,
                                 List<String> visitedNodeIds,
                                 String errorMessage,
                                 SuspendedCheckpoint checkpoint,
                                 List<StepCheckpoint> stepCheckpoints) {
        public GraphRunResult(UUID runId,
                              boolean success,
                              String code,
                              String answer,
                              Map<String, Object> nodeOutputs,
                              List<String> visitedNodeIds,
                              String errorMessage) {
            this(runId, success, false, code, answer, null, null, null, nodeOutputs, visitedNodeIds, errorMessage, null, List.of());
        }
    }

    public static final class Builder {
        private final Map<String, ReadOnlyToolHandler> readOnlyTools = new LinkedHashMap<>();
        private final Map<String, LocalChild> subWorkflowSpecs = new LinkedHashMap<>();
        private LlmBridge llmBridge;
        private ToolAwareLlmBridge toolAwareLlmBridge;
        private KnowledgeBridge knowledgeBridge;
        private MockHttpHandler mockHttpHandler;
        private MockMcpHandler mockMcpHandler;
        private MockSubWorkflowHandler mockSubWorkflowHandler;
        private CodeRunner codeRunner;
        private boolean interactiveTestingEnabled;

        public Builder readOnlyTool(String nameOrQualifiedName, ReadOnlyToolHandler handler) {
            Objects.requireNonNull(nameOrQualifiedName, "tool name");
            Objects.requireNonNull(handler, "tool handler");
            this.readOnlyTools.put(nameOrQualifiedName.trim(), handler);
            return this;
        }

        public Builder llmBridge(LlmBridge llmBridge) {
            this.llmBridge = llmBridge;
            return this;
        }

        /** Registers a multi-turn tool-calling LLM mock for unit-testing {@code agentTools} ReAct nodes locally. */
        public Builder toolAwareLlmBridge(ToolAwareLlmBridge toolAwareLlmBridge) {
            this.toolAwareLlmBridge = toolAwareLlmBridge;
            return this;
        }

        public Builder knowledgeBridge(KnowledgeBridge knowledgeBridge) {
            this.knowledgeBridge = knowledgeBridge;
            return this;
        }

        /** Opt-in unit-test mock for {@code HTTP_REQUEST} nodes (remains fail-closed when unset). */
        public Builder mockHttpHandler(MockHttpHandler mockHttpHandler) {
            this.mockHttpHandler = mockHttpHandler;
            return this;
        }

        /** Opt-in unit-test mock for {@code MCP_CALL} nodes (remains fail-closed when unset). */
        public Builder mockMcpHandler(MockMcpHandler mockMcpHandler) {
            this.mockMcpHandler = mockMcpHandler;
            return this;
        }

        /** Opt-in unit-test child graph registration for {@code SUB_WORKFLOW} nodes. */
        public Builder mockSubWorkflow(String workflowId, Long versionId, ReachGraphSpec childSpec) {
            if (versionId != null && versionId <= 0) throw new IllegalArgumentException("Invalid versionId");
            Objects.requireNonNull(workflowId, "workflowId");
            Objects.requireNonNull(childSpec, "childSpec");
            this.subWorkflowSpecs.put(workflowId.trim(), new LocalChild(versionId, childSpec));
            return this;
        }

        public Builder mockSubWorkflow(String workflowId, Long versionId, ReachAgentGraph childDefinition) {
            Objects.requireNonNull(childDefinition, "childDefinition");
            return mockSubWorkflow(workflowId, versionId, childDefinition.getGraphSpec());
        }

        /** Opt-in unit-test mock handler for {@code SUB_WORKFLOW} nodes. */
        public Builder mockSubWorkflowHandler(MockSubWorkflowHandler mockSubWorkflowHandler) {
            this.mockSubWorkflowHandler = mockSubWorkflowHandler;
            return this;
        }

        /** Opt-in unit-test evaluator for {@code CODE(javascript/python)} nodes (remains fail-closed when unset). */
        public Builder codeRunner(CodeRunner codeRunner) {
            this.codeRunner = codeRunner;
            return this;
        }

        /**
         * Opt-in local unit-test mode enabling {@code INTERACTION} (including {@code REVIEW_EDIT})
         * and {@code HUMAN_APPROVAL} pause and {@link ReachJvmGraphRunner#resume} testing.
         */
        public Builder enableInteractiveTesting() {
            this.interactiveTestingEnabled = true;
            return this;
        }

        public ReachJvmGraphRunner build() {
            return new ReachJvmGraphRunner(
                    Map.copyOf(readOnlyTools),
                    Map.copyOf(subWorkflowSpecs),
                    llmBridge,
                    toolAwareLlmBridge,
                    knowledgeBridge,
                    mockHttpHandler,
                    mockMcpHandler,
                    mockSubWorkflowHandler,
                    codeRunner,
                    interactiveTestingEnabled);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    private final Map<String, ReadOnlyToolHandler> readOnlyTools;
    private final Map<String, LocalChild> subWorkflowSpecs;
    private final LlmBridge llmBridge;
    private final ToolAwareLlmBridge toolAwareLlmBridge;
    private final KnowledgeBridge knowledgeBridge;
    private final MockHttpHandler mockHttpHandler;
    private final MockMcpHandler mockMcpHandler;
    private final MockSubWorkflowHandler mockSubWorkflowHandler;
    private final CodeRunner codeRunner;
    private final boolean interactiveTestingEnabled;

    private ReachJvmGraphRunner(Map<String, ReadOnlyToolHandler> readOnlyTools,
                                Map<String, LocalChild> subWorkflowSpecs,
                                LlmBridge llmBridge,
                                ToolAwareLlmBridge toolAwareLlmBridge,
                                KnowledgeBridge knowledgeBridge,
                                MockHttpHandler mockHttpHandler,
                                MockMcpHandler mockMcpHandler,
                                MockSubWorkflowHandler mockSubWorkflowHandler,
                                CodeRunner codeRunner,
                                boolean interactiveTestingEnabled) {
        this.readOnlyTools = readOnlyTools;
        this.subWorkflowSpecs = subWorkflowSpecs;
        this.llmBridge = llmBridge;
        this.toolAwareLlmBridge = toolAwareLlmBridge;
        this.knowledgeBridge = knowledgeBridge;
        this.mockHttpHandler = mockHttpHandler;
        this.mockMcpHandler = mockMcpHandler;
        this.mockSubWorkflowHandler = mockSubWorkflowHandler;
        this.codeRunner = codeRunner;
        this.interactiveTestingEnabled = interactiveTestingEnabled;
    }

    public GraphRunResult run(ReachAgentGraph definition, Map<String, Object> params) {
        Objects.requireNonNull(definition, "definition");
        return run(definition.getGraphSpec(), params, LocalRunOptions.defaults());
    }

    public GraphRunResult run(ReachAgentGraph definition, Map<String, Object> params, LocalRunOptions options) {
        Objects.requireNonNull(definition, "definition");
        return run(definition.getGraphSpec(), params, options);
    }

    public GraphRunResult run(ReachGraphSpec spec, Map<String, Object> params) {
        return run(spec, params, LocalRunOptions.defaults());
    }

    @SuppressWarnings("unchecked")
    public GraphRunResult run(ReachGraphSpec spec, Map<String, Object> params, LocalRunOptions options) {
        LocalRunOptions effectiveOpts = options == null ? LocalRunOptions.defaults() : options;
        UUID runId = UUID.randomUUID();
        if (spec == null || spec.getNodes() == null || spec.getNodes().isEmpty() || !hasText(spec.getEntryNodeId())) {
            return new GraphRunResult(runId, false, "JVM_GRAPH_INVALID", null, Map.of(), List.of(),
                    "GraphSpec requires nodes and entryNodeId");
        }
        GraphRunResult invalid = validateNodeConfigs(runId, spec);
        if (invalid != null) return invalid;
        Map<String, ReachGraphSpec.Node> byId = new LinkedHashMap<>();
        for (ReachGraphSpec.Node node : spec.getNodes()) {
            if (node != null && hasText(node.getId())) {
                byId.put(node.getId().trim(), node);
            }
        }
        Set<String> exits = new LinkedHashSet<>();
        if (spec.getExitNodeIds() != null) {
            for (String exitId : spec.getExitNodeIds()) {
                if (hasText(exitId)) {
                    exits.add(exitId.trim());
                }
            }
        }

        Map<String, Object> context = new LinkedHashMap<>();
        Map<String, Object> paramMap = params == null ? new LinkedHashMap<>() : new LinkedHashMap<>(params);
        context.put("params", paramMap);
        context.put("var", new LinkedHashMap<String, Object>());

        Map<String, Object> conversation = new LinkedHashMap<>();
        if (spec.getConversationVariables() != null) {
            for (Map<String, Object> cv : spec.getConversationVariables()) {
                if (cv != null && hasText(text(cv.get("name"))) && cv.containsKey("defaultValue")) {
                    conversation.put(text(cv.get("name")), cv.get("defaultValue"));
                }
            }
        }
        if (paramMap.get("conversation") instanceof Map<?, ?> callerConv) {
            callerConv.forEach((k, v) -> {
                if (k != null) conversation.put(String.valueOf(k), v);
            });
        }
        context.put("conversation", conversation);

        Map<String, Object> nodeOutputs = new LinkedHashMap<>();
        context.put("nodeOutput", nodeOutputs);
        if (spec.getEnv() != null) {
            context.put("env", new LinkedHashMap<>(spec.getEnv()));
        }
        if (paramMap.containsKey("input")) {
            context.put("input", paramMap.get("input"));
        } else if (paramMap.containsKey("message")) {
            context.put("input", paramMap.get("message"));
        }

        List<String> visited = new ArrayList<>();
        List<StepCheckpoint> checkpoints = new ArrayList<>();
        SubpathResult res = executeSubpath(
                runId,
                spec,
                byId,
                exits,
                null,
                spec.getEntryNodeId().trim(),
                exits,
                null,
                context,
                visited,
                checkpoints,
                effectiveOpts);

        return toRunResult(runId, spec, context, visited, checkpoints, res);
    }

    /**
     * Resumes a suspended {@link GraphRunResult} produced by {@link Builder#enableInteractiveTesting()}
     * or by {@link LocalRunOptions} breakpoints ({@code interruptBefore} / {@code interruptAfter}).
     */
    public GraphRunResult resume(GraphRunResult waitingResult, String action, Map<String, Object> values) {
        return resume(waitingResult, action, values, LocalRunOptions.defaults());
    }

    public GraphRunResult resume(GraphRunResult waitingResult,
                                 String action,
                                 Map<String, Object> values,
                                 LocalRunOptions options) {
        Objects.requireNonNull(waitingResult, "waitingResult");
        if (!waitingResult.waiting() || waitingResult.checkpoint() == null) {
            throw new IllegalArgumentException("GraphRunResult is not in waiting state");
        }
        LocalRunOptions effectiveOpts = options == null ? LocalRunOptions.defaults() : options;
        SuspendedCheckpoint cp = waitingResult.checkpoint();
        ReachGraphSpec spec = cp.spec();
        GraphRunResult invalid = validateNodeConfigs(waitingResult.runId(), spec);
        if (invalid != null) return invalid;
        Map<String, ReachGraphSpec.Node> byId = new LinkedHashMap<>();
        for (ReachGraphSpec.Node node : spec.getNodes()) {
            if (node != null && hasText(node.getId())) {
                byId.put(node.getId().trim(), node);
            }
        }
        Set<String> exits = new LinkedHashSet<>();
        if (spec.getExitNodeIds() != null) {
            for (String exitId : spec.getExitNodeIds()) {
                if (hasText(exitId)) exits.add(exitId.trim());
            }
        }
        Map<String, Object> context = deepCopyMap(cp.context());
        if (values != null && !values.isEmpty() && hasText(cp.breakpointPhase())) {
            values.forEach((k, v) -> {
                if (hasText(k)) writeTargetVariable(context, k, v);
            });
        }

        String resumeStartNode;
        if ("BEFORE".equals(cp.breakpointPhase())) {
            context.put("__jvmSkipBreakpointBefore", cp.waitingNodeId());
            resumeStartNode = cp.waitingNodeId();
        } else if ("AFTER".equals(cp.breakpointPhase())) {
            resumeStartNode = cp.nextNodeId();
        } else {
            Map<String, Object> resumeEnvelope = new LinkedHashMap<>();
            resumeEnvelope.put("nodeId", cp.waitingNodeId());
            resumeEnvelope.put("interactionId", cp.interactionId());
            resumeEnvelope.put("action", hasText(action) ? action.trim() : "submit");
            resumeEnvelope.put("values", values == null ? Map.of() : new LinkedHashMap<>(values));
            context.put("__jvmResume", resumeEnvelope);
            resumeStartNode = cp.waitingNodeId();
        }

        List<String> visited = new ArrayList<>(cp.visitedNodeIds());
        List<StepCheckpoint> checkpoints = new ArrayList<>(cp.stepCheckpoints() == null ? List.of() : cp.stepCheckpoints());
        SubpathResult res = hasText(resumeStartNode)
                ? executeSubpath(waitingResult.runId(), spec, byId, exits, null, resumeStartNode, exits, null,
                        context, visited, checkpoints, effectiveOpts)
                : SubpathResult.ok(firstText(text(context.get("lastOutput")), ""), context.get("lastOutput"));
        return toRunResult(waitingResult.runId(), spec, context, visited, checkpoints, res);
    }

    /**
     * Local Time-Travel helper: forks a recorded {@link StepCheckpoint}, applies optional variable overrides,
     * and replays from the checkpoint's next node (or {@code overrideStartNodeId}).
     */
    public GraphRunResult forkAndReplay(ReachGraphSpec spec,
                                        StepCheckpoint checkpoint,
                                        Map<String, Object> patchVars,
                                        String overrideStartNodeId,
                                        LocalRunOptions options) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(checkpoint, "checkpoint");
        LocalRunOptions effectiveOpts = options == null ? LocalRunOptions.defaults() : options;
        UUID forkRunId = UUID.randomUUID();
        GraphRunResult invalid = validateNodeConfigs(forkRunId, spec);
        if (invalid != null) return invalid;
        Map<String, ReachGraphSpec.Node> byId = new LinkedHashMap<>();
        for (ReachGraphSpec.Node node : spec.getNodes()) {
            if (node != null && hasText(node.getId())) byId.put(node.getId().trim(), node);
        }
        Set<String> exits = new LinkedHashSet<>();
        if (spec.getExitNodeIds() != null) {
            for (String exitId : spec.getExitNodeIds()) {
                if (hasText(exitId)) exits.add(exitId.trim());
            }
        }
        Map<String, Object> context = deepCopyMap(checkpoint.context());
        if (patchVars != null) {
            patchVars.forEach((k, v) -> {
                if (hasText(k)) writeTargetVariable(context, k, v);
            });
        }
        String startNode = hasText(overrideStartNodeId)
                ? overrideStartNodeId.trim()
                : ("BEFORE".equals(checkpoint.phase()) ? checkpoint.nodeId() : checkpoint.nextNodeId());
        if ("BEFORE".equals(checkpoint.phase()) && Objects.equals(startNode, checkpoint.nodeId())) {
            context.put("__jvmSkipBreakpointBefore", startNode);
        }
        List<String> visited = new ArrayList<>();
        List<StepCheckpoint> checkpoints = new ArrayList<>();
        SubpathResult res = hasText(startNode)
                ? executeSubpath(forkRunId, spec, byId, exits, null, startNode, exits, null,
                        context, visited, checkpoints, effectiveOpts)
                : SubpathResult.ok(firstText(text(context.get("lastOutput")), ""), context.get("lastOutput"));
        return toRunResult(forkRunId, spec, context, visited, checkpoints, res);
    }

    private GraphRunResult toRunResult(UUID runId,
                                       ReachGraphSpec spec,
                                       Map<String, Object> context,
                                       List<String> visited,
                                       List<StepCheckpoint> checkpoints,
                                       SubpathResult res) {
        Map<String, Object> finalOutputs = immutableMap(nodeOutputs(context));
        List<String> finalVisited = List.copyOf(visited);
        List<StepCheckpoint> finalCheckpoints = List.copyOf(checkpoints);
        if (res.waiting) {
            SuspendedCheckpoint cp = new SuspendedCheckpoint(
                    spec, res.waitingNodeId, res.interactionId, deepCopyMap(context), finalVisited,
                    res.breakpointPhase, res.nextNodeId, finalCheckpoints);
            return new GraphRunResult(runId, false, true, res.code, null,
                    res.waitingNodeId, res.interactionId, res.uiRequest, finalOutputs, finalVisited, null, cp, finalCheckpoints);
        }
        if (!res.success) {
            return new GraphRunResult(runId, false, false, res.code, null, null, null, null,
                    finalOutputs, finalVisited, res.errorMessage, null, finalCheckpoints);
        }
        return new GraphRunResult(runId, true, false, "JVM_GRAPH_EXECUTED", res.answer, null, null, null,
                finalOutputs, finalVisited, null, null, finalCheckpoints);
    }

    private record SubpathResult(boolean success,
                                 boolean waiting,
                                 String code,
                                 String answer,
                                 Object output,
                                 String errorMessage,
                                 String waitingNodeId,
                                 String interactionId,
                                 Map<String, Object> uiRequest,
                                 String breakpointPhase,
                                 String nextNodeId) {
        static SubpathResult ok(String answer, Object output) {
            return new SubpathResult(true, false, "JVM_GRAPH_EXECUTED", answer, output, null, null, null, null, null, null);
        }

        static SubpathResult fail(String code, String errorMessage) {
            return new SubpathResult(false, false, code, null, null, errorMessage, null, null, null, null, null);
        }

        static SubpathResult suspend(String nodeId, String interactionId, Map<String, Object> uiRequest) {
            return new SubpathResult(false, true, "JVM_GRAPH_WAITING_INTERACTION", null, null, null,
                    nodeId, interactionId, uiRequest, null, null);
        }

        static SubpathResult breakpoint(String phase, String nodeId, String nextNodeId) {
            String code = "BEFORE".equals(phase) ? "JVM_GRAPH_INTERRUPTED_BEFORE" : "JVM_GRAPH_INTERRUPTED_AFTER";
            return new SubpathResult(false, true, code, null, null, null,
                    nodeId, "bp_" + phase.toLowerCase(Locale.ROOT) + "_" + nodeId,
                    Map.of("type", "BREAKPOINT", "phase", phase, "nodeId", nodeId), phase, nextNodeId);
        }
    }

    private record ParallelOutcome(SubpathResult result, String joinNodeId) {
    }

    private record IntentOutcome(String route, Map<String, Object> output) {
    }

    private SubpathResult executeSubpath(UUID runId,
                                         ReachGraphSpec spec,
                                         Map<String, ReachGraphSpec.Node> byId,
                                         Set<String> globalExits,
                                         Set<String> allowedNodeIds,
                                         String startNodeId,
                                         Set<String> stopAfterNodeIds,
                                         String stopBeforeNodeId,
                                         Map<String, Object> context,
                                         List<String> visited) {
        return executeSubpath(runId, spec, byId, globalExits, allowedNodeIds, startNodeId,
                stopAfterNodeIds, stopBeforeNodeId, context, visited, null, LocalRunOptions.defaults());
    }

    @SuppressWarnings("unchecked")
    private SubpathResult executeSubpath(UUID runId,
                                         ReachGraphSpec spec,
                                         Map<String, ReachGraphSpec.Node> byId,
                                         Set<String> globalExits,
                                         Set<String> allowedNodeIds,
                                         String startNodeId,
                                         Set<String> stopAfterNodeIds,
                                         String stopBeforeNodeId,
                                         Map<String, Object> context,
                                         List<String> visited,
                                         List<StepCheckpoint> checkpoints,
                                         LocalRunOptions options) {
        String currentId = startNodeId;
        String lastAnswer = "";
        Object lastNodeOutput = null;
        Set<String> interruptBefore = options == null ? Set.of() : options.safeInterruptBefore();
        Set<String> interruptAfter = options == null ? Set.of() : options.safeInterruptAfter();

        for (int step = 0; step < MAX_STEPS && hasText(currentId); step++) {
            if (stopBeforeNodeId != null && stopBeforeNodeId.equals(currentId)) {
                return SubpathResult.ok(lastAnswer, lastNodeOutput);
            }
            if (allowedNodeIds != null && !allowedNodeIds.contains(currentId)) {
                return SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                        "Subgraph execution escaped allowed boundary at node: " + currentId);
            }
            ReachGraphSpec.Node node = byId.get(currentId);
            if (node == null) {
                return SubpathResult.fail("JVM_GRAPH_NODE_MISSING", "Node not found: " + currentId);
            }
            String type = node.getType() == null ? "" : node.getType().trim().toUpperCase(Locale.ROOT);
            Map<String, Object> cfg = node.getConfig() == null ? Map.of() : node.getConfig();
            // Market HTTP is resolved by the platform. Never send it to the generic HTTP mock.
            if (("HTTP_REQUEST".equals(type) && cfg.containsKey("httpConfig"))
                    || (PLATFORM_ONLY_TYPES.contains(type) && !isMockEnabledForPlatformType(type))) {
                return SubpathResult.fail("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED",
                        "Node '" + node.getId() + "' (" + type + ") requires platform execution governance");
            }
            String skipBefore = text(context.remove("__jvmSkipBreakpointBefore"));
            if (checkpoints != null && interruptBefore.contains(node.getId()) && !node.getId().equals(skipBefore)) {
                checkpoints.add(new StepCheckpoint(
                        "cp_" + (checkpoints.size() + 1),
                        checkpoints.size() + 1,
                        node.getId(),
                        type,
                        "BEFORE",
                        node.getId(),
                        deepCopyMap(context)));
                return SubpathResult.breakpoint("BEFORE", node.getId(), node.getId());
            }
            visited.add(node.getId());
            String route = null;
            String forcedNextId = null;
            Object output;
            boolean stopAfterAnswer = false;

            try {
                switch (type) {
                    case "USER_INPUT" -> output = execUserInput(cfg, context);
                    case "VARIABLE_ASSIGN" -> output = execVariableAssign(cfg, context);
                    case "VARIABLE_AGGREGATOR" -> output = execVariableAggregator(cfg, context);
                    case "IF_ELSE" -> {
                        route = execIfElse(cfg, context);
                        output = Map.of("route", route);
                    }
                    case "TEMPLATE" -> {
                        String tpl = text(cfg.get("template"));
                        output = render(tpl, context);
                    }
                    case "ANSWER" -> {
                        String tpl = firstText(text(cfg.get("template")), text(cfg.get("answer")), text(cfg.get("content")));
                        output = hasText(tpl) ? render(tpl, context) : firstText(text(context.get("input")), "");
                        lastAnswer = String.valueOf(output);
                        stopAfterAnswer = !Boolean.TRUE.equals(cfg.get("continueAfterAnswer"));
                    }
                    case "LIST_OPERATOR" -> output = execListOperator(cfg, context);
                    case "CODE" -> {
                        String rawLang = text(cfg.get("language"));
                        String lang = hasText(rawLang)
                                ? rawLang.toLowerCase(Locale.ROOT)
                                : "expression";
                        if ("expression".equals(lang)) {
                            output = execCodeExpression(cfg, context);
                        } else if (codeRunner != null) {
                            Map<String, Object> codeInputs = new LinkedHashMap<>();
                            if (cfg.get("inputs") instanceof Map<?, ?> inMap) {
                                inMap.forEach((k, v) -> {
                                    if (k != null) codeInputs.put(String.valueOf(k), resolveAssignedValue(v, context));
                                });
                            }
                            Map<String, Object> rawCodeOut = codeRunner.run(lang, firstText(text(cfg.get("code")), ""), codeInputs);
                            if (rawCodeOut != null && rawCodeOut.containsKey("__progress")) {
                                Map<String, Object> cleanedCodeOut = new LinkedHashMap<>(rawCodeOut);
                                cleanedCodeOut.remove("__progress");
                                output = cleanedCodeOut;
                            } else {
                                output = rawCodeOut;
                            }
                        } else {
                            return SubpathResult.fail("JVM_GRAPH_PLATFORM_SANDBOX_REQUIRED",
                                    "CODE node '" + node.getId() + "' (" + lang + ") requires platform sandbox execution");
                        }
                    }
                    case "HTTP_REQUEST" -> output = execMockHttpRequest(cfg, context);
                    case "MCP_CALL" -> output = execMockMcpCall(node, cfg, context);
                    case "SUB_WORKFLOW" -> output = execMockSubWorkflow(cfg, context);
                    case "INTERACTION" -> {
                        SubpathResult ixRes = execLocalInteraction(node, cfg, context);
                        if (ixRes.waiting || !ixRes.success) return ixRes;
                        output = ixRes.output;
                        if (output instanceof Map<?, ?> outMap && hasText(text(outMap.get("route")))) {
                            route = text(outMap.get("route"));
                        }
                    }
                    case "HUMAN_APPROVAL" -> {
                        SubpathResult apRes = execLocalHumanApproval(node, cfg, context);
                        if (apRes.waiting || !apRes.success) return apRes;
                        output = apRes.output;
                        if (output instanceof Map<?, ?> outMap && hasText(text(outMap.get("route")))) {
                            route = text(outMap.get("route"));
                        }
                    }
                    case "DOCUMENT_EXTRACT" -> {
                        String srcExpr = text(cfg.get("sourceExpression"));
                        Object rawDoc = resolveInputValue(srcExpr, context);
                        if (isPlatformFileRef(rawDoc)) {
                            return SubpathResult.fail("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED",
                                    "DOCUMENT_EXTRACT node '" + node.getId() + "' references a platform-managed file");
                        }
                        output = execDocumentExtract(cfg, rawDoc);
                    }
                    case "PARAMETER_EXTRACT" -> {
                        String mode = text(cfg.get("extractMode"));
                        if ("llm".equals(mode)) {
                            if (llmBridge == null) {
                                return SubpathResult.fail("JVM_GRAPH_LLM_BRIDGE_REQUIRED",
                                        "PARAMETER_EXTRACT node '" + node.getId() + "' (llm) requires a local LlmBridge or platform execution");
                            }
                            String modelId = text(cfg.get("modelInstanceId"));
                            String sysPrompt = render(text(cfg.get("systemPrompt")), context);
                            String userPrompt = render(firstText(text(cfg.get("userPrompt")),
                                    "{{" + firstText(text(cfg.get("inputExpression")), "input") + "}}"), context);
                            String rawJson = llmBridge.generate(modelId, sysPrompt, userPrompt, deepCopyMap(context));
                            output = parseJsonObjectOrRaw(rawJson);
                        } else {
                            output = execParameterExtract(cfg, context);
                        }
                    }
                    case "INTENT_CLASSIFIER" -> {
                        String strategy = firstText(text(cfg.get("strategy")), "KEYWORD").toUpperCase(Locale.ROOT);
                        if ("LLM".equals(strategy) && llmBridge == null) {
                            return SubpathResult.fail("JVM_GRAPH_LLM_BRIDGE_REQUIRED",
                                    "INTENT_CLASSIFIER node '" + node.getId() + "' (LLM) requires a local LlmBridge or platform execution");
                        }
                        IntentOutcome intent = execIntentClassifier(cfg, strategy, context);
                        route = intent.route();
                        output = intent.output();
                    }
                    case "LOOP" -> {
                        SubpathResult loopRes = execLoop(runId, spec, byId, globalExits, node,
                                cfg, context, visited);
                        if (!loopRes.success) {
                            return loopRes;
                        }
                        output = loopRes.output;
                    }
                    case "PARALLEL" -> {
                        ParallelOutcome parOutcome = execParallel(runId, spec, byId, globalExits, node,
                                cfg, context, visited);
                        if (!parOutcome.result().success) {
                            return parOutcome.result();
                        }
                        output = parOutcome.result().output;
                        forcedNextId = parOutcome.joinNodeId();
                    }
                    case "TOOL" -> output = execReadOnlyTool(node, cfg, context);
                    case "LLM" -> {
                        output = execLocalLlm(node, cfg, context);
                        if (output == null && llmBridge == null && toolAwareLlmBridge == null) {
                            return SubpathResult.fail("JVM_GRAPH_LLM_BRIDGE_REQUIRED",
                                    "LLM node '" + node.getId() + "' requires a local LlmBridge or platform execution");
                        }
                    }
                    case "KNOWLEDGE_RETRIEVAL" -> {
                        Object policy = cfg.get("evidencePolicy");
                        if (!"OPTIONAL".equals(policy) && !"REQUIRED".equals(policy)) {
                            return SubpathResult.fail("JVM_GRAPH_INVALID", "Invalid evidencePolicy for " + node.getId());
                        }
                        if ("REQUIRED".equals(policy)) {
                            for (String branch : List.of("evidence", "no_evidence")) {
                                if (resolveNextEdge(spec.getEdges(), node.getId(), branch, true) == null) {
                                    return SubpathResult.fail("JVM_GRAPH_INVALID", "Missing route:" + branch + " for " + node.getId());
                                }
                            }
                        }
                        if (knowledgeBridge == null) {
                            return SubpathResult.fail("JVM_GRAPH_KNOWLEDGE_BRIDGE_REQUIRED",
                                    "KNOWLEDGE_RETRIEVAL node '" + node.getId() + "' requires a local KnowledgeBridge or platform execution");
                        }
                        List<String> kbCodes = resolveKnowledgeBaseCodes(cfg);
                        String rawQuery = firstText(text(cfg.get("query")), "{{ input }}");
                        String query = resolveInputString(rawQuery, context);
                        int topK = cfg.get("topK") instanceof Number n ? n.intValue() : 5;
                        Double threshold = cfg.get("similarityThreshold") instanceof Number n ? n.doubleValue() : null;
                        boolean hasEvidence;
                        if (kbCodes.size() == 1) {
                            output = knowledgeBridge.retrieve(kbCodes.get(0), query, topK, threshold);
                            hasEvidence = !isEmptyValue(output);
                        } else {
                            List<Object> combined = new ArrayList<>();
                            boolean allCollections = true;
                            List<Object> perKb = new ArrayList<>(kbCodes.size());
                            for (String code : kbCodes) {
                                Object part = knowledgeBridge.retrieve(code, query, topK, threshold);
                                perKb.add(part);
                                if (!(part instanceof Collection<?>)) {
                                    allCollections = false;
                                }
                            }
                            // The list of responses is nonempty even if every returned hits collection is empty.
                            hasEvidence = perKb.stream().anyMatch(part -> !isEmptyValue(part));
                            if (allCollections) {
                                for (Object part : perKb) {
                                    combined.addAll((Collection<?>) part);
                                }
                                output = combined;
                            } else {
                                output = perKb;
                            }
                        }
                        if ("REQUIRED".equals(policy)) {
                            route = hasEvidence ? "evidence" : "no_evidence";
                        }
                    }
                    default -> {
                        return SubpathResult.fail("JVM_GRAPH_NODE_UNSUPPORTED",
                                "Node type '" + type + "' is not supported in local JVM mode");
                    }
                }
            } catch (Exception ex) {
                return SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                        ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            }

            nodeOutputs(context).put(node.getId(), output);
            lastNodeOutput = output;
            String alias = text(cfg.get("outputAlias"));
            if (hasText(alias) && !("USER_INPUT".equals(type) && "params".equals(alias))) {
                varMap(context).put(alias, output);
            }
            if (!"IF_ELSE".equals(type) && !"INTENT_CLASSIFIER".equals(type)) {
                context.put("lastOutput", output);
                if (output != null && !"ANSWER".equals(type)) {
                    lastAnswer = String.valueOf(output);
                }
            }
            if (stopAfterAnswer || (stopAfterNodeIds != null && stopAfterNodeIds.contains(node.getId()))) {
                if (checkpoints != null) {
                    checkpoints.add(new StepCheckpoint(
                            "cp_" + (checkpoints.size() + 1),
                            checkpoints.size() + 1,
                            node.getId(),
                            type,
                            "AFTER",
                            null,
                            deepCopyMap(context)));
                }
                return SubpathResult.ok(lastAnswer, lastNodeOutput);
            }
            String nextId;
            if (forcedNextId != null) {
                nextId = forcedNextId;
            } else {
                ReachGraphSpec.Edge matchedEdge = resolveNextEdge(spec.getEdges(), node.getId(), route, false);
                if (matchedEdge != null && Boolean.TRUE.equals(matchedEdge.getAllowLoop())) {
                    int maxTraversals = matchedEdge.getMaxTraversals() == null
                            ? 5
                            : Math.max(1, Math.min(32, matchedEdge.getMaxTraversals()));
                    Map<String, Integer> counts = (Map<String, Integer>) context.computeIfAbsent(
                            "__edgeTraversalCounts", k -> new LinkedHashMap<String, Integer>());
                    String edgeKey = matchedEdge.getFrom() + "->" + matchedEdge.getTo();
                    int used = counts.getOrDefault(edgeKey, 0) + 1;
                    if (used > maxTraversals) {
                        return SubpathResult.fail("GRAPH_LOOP_LIMIT_EXCEEDED",
                                "Controlled cyclic edge " + edgeKey + " exceeded maxTraversals (" + maxTraversals + ")");
                    }
                    counts.put(edgeKey, used);
                }
                nextId = matchedEdge == null ? null : matchedEdge.getTo().trim();
            }
            if (checkpoints != null) {
                checkpoints.add(new StepCheckpoint(
                        "cp_" + (checkpoints.size() + 1),
                        checkpoints.size() + 1,
                        node.getId(),
                        type,
                        "AFTER",
                        nextId,
                        deepCopyMap(context)));
                if (interruptAfter.contains(node.getId()) && hasText(nextId)) {
                    return SubpathResult.breakpoint("AFTER", node.getId(), nextId);
                }
            }
            currentId = nextId;
        }
        if (hasText(currentId)) {
            if (stopBeforeNodeId != null && stopBeforeNodeId.equals(currentId)) {
                return SubpathResult.ok(lastAnswer, lastNodeOutput);
            }
            return SubpathResult.fail("JVM_GRAPH_STEP_LIMIT_EXCEEDED",
                    "Exceeded local JVM step limit: " + MAX_STEPS);
        }
        return SubpathResult.ok(lastAnswer, lastNodeOutput);
    }

    @SuppressWarnings("unchecked")
    private String execUserInput(Map<String, Object> cfg, Map<String, Object> context) {
        Map<String, Object> paramMap = paramsMap(context);
        String rawInput = firstText(text(context.get("input")), text(paramMap.get("input")), text(paramMap.get("message")), "");
        if (hasText(rawInput) && !context.containsKey("input")) {
            context.put("input", rawInput);
        }
        if (cfg.get("fields") instanceof List<?> fields) {
            for (Object item : fields) {
                if (!(item instanceof Map<?, ?> field)) continue;
                String name = firstText(text(field.get("name")), text(field.get("key")));
                if (!hasText(name)) continue;
                boolean required = Boolean.TRUE.equals(field.get("required"));
                String source = text(field.get("source"));
                Object defaultVal = field.get("defaultValue");

                if (paramMap.containsKey(name)
                        && (!hasText(source) || "input.message".equals(source) || ("input." + name).equals(source))) {
                    continue;
                }
                Object resolved = null;
                if (hasText(source)
                        && !"input".equals(source)
                        && !"input.message".equals(source)
                        && !("input." + name).equals(source)) {
                    resolved = resolveInputValue(source, context);
                } else if (context.get("input") instanceof Map<?, ?> inputObj && inputObj.containsKey(name)) {
                    resolved = inputObj.get(name);
                }
                if (resolved == null && defaultVal != null && (!(defaultVal instanceof CharSequence cs) || !cs.toString().isEmpty())) {
                    resolved = defaultVal;
                }
                if (resolved != null) {
                    paramMap.put(name, resolved);
                } else if (required && !paramMap.containsKey(name)) {
                    paramMap.put(name, (!hasText(source) || "input".equals(source) || "input.message".equals(source)) ? rawInput : "");
                }
            }
        }
        return rawInput;
    }

    private Map<String, Object> execVariableAssign(Map<String, Object> cfg, Map<String, Object> context) {
        // Publish only after every expression succeeds. Plain writes read the original snapshot.
        Map<String, Object> working = new LinkedHashMap<>(context);
        working.put("var", new LinkedHashMap<>(varMap(context)));
        working.put("conversation", new LinkedHashMap<>(conversationMap(context)));
        if (cfg.get("operations") instanceof List<?> ops && !ops.isEmpty()) {
            for (Object item : ops) {
                Map<?, ?> op = (Map<?, ?>) item;
                String target = ReachGraph.variableTarget(op.get("target"));
                String operator = firstText(text(op.get("operator")), "set").toLowerCase(Locale.ROOT);
                Object current = resolvePath(target, working);
                Object value = "clear".equals(operator) ? null : resolveAssignedValue(op.get("value"), working);
                writeAssignment(working, target, applyAssignment(operator, current, value));
            }
        } else if (cfg.get("assignments") instanceof Map<?, ?> assigns) {
            for (Map.Entry<?, ?> entry : assigns.entrySet()) {
                writeAssignment(working, ReachGraph.variableTarget(entry.getKey()),
                        resolveAssignedValue(entry.getValue(), context));
            }
        }
        context.put("var", working.get("var"));
        context.put("conversation", working.get("conversation"));
        return immutableMap(varMap(context));
    }

    private static Object applyAssignment(String operator, Object current, Object value) {
        switch (operator) {
            case "set" -> { return value; }
            case "clear" -> {
                if (current instanceof List<?>) return new ArrayList<>();
                if (current instanceof Map<?, ?>) return new LinkedHashMap<>();
                if (current instanceof CharSequence) return "";
                return null;
            }
            case "append", "extend" -> {
                List<Object> list = new ArrayList<>();
                if (current instanceof Collection<?> existing) list.addAll(existing);
                else if (current != null) list.add(current);
                if ("append".equals(operator)) list.add(value);
                else if (value instanceof Collection<?> additions) list.addAll(additions);
                else if (value != null) list.add(value);
                return list;
            }
            default -> {
                double left = current == null ? 0 : toDouble(current, Double.NaN);
                boolean unitDefault = !"multiply".equals(operator) && !"divide".equals(operator);
                double right = value == null && unitDefault ? 1 : toDouble(value, Double.NaN);
                if (!Double.isFinite(left) || !Double.isFinite(right)) {
                    throw new IllegalArgumentException("VARIABLE_ASSIGN requires numeric values");
                }
                double next = switch (operator) {
                    case "increment" -> left + right;
                    case "decrement" -> left - right;
                    case "multiply" -> left * right;
                    case "divide" -> {
                        if (right == 0) throw new IllegalArgumentException("Division by zero in VARIABLE_ASSIGN");
                        yield left / right;
                    }
                    default -> throw new IllegalArgumentException("Invalid VARIABLE_ASSIGN operator: " + operator);
                };
                if (!Double.isFinite(next)) throw new IllegalArgumentException("VARIABLE_ASSIGN result must be finite");
                if (!"divide".equals(operator) && next == Math.rint(next)
                        && next >= Long.MIN_VALUE && next <= Long.MAX_VALUE) return (long) next;
                return next;
            }
        }
    }

    private Object execVariableAggregator(Map<String, Object> cfg, Map<String, Object> context) {
        String mode = firstText(text(cfg.get("aggregateMode")), "object").toLowerCase(Locale.ROOT);
        if (!(cfg.get("items") instanceof List<?> rawItems) || rawItems.isEmpty()) {
            throw new IllegalArgumentException("VARIABLE_AGGREGATOR requires non-empty items");
        }
        List<Map<String, Object>> evaluated = new ArrayList<>();
        for (Object raw : rawItems) {
            if (!(raw instanceof Map<?, ?> item)) continue;
            String name = firstText(text(item.get("name")), "value");
            String source = firstText(text(item.get("source")), text(item.get("expression")), "lastOutput");
            Object val = resolveInputValue(source, context);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", name);
            row.put("value", val);
            evaluated.add(row);
        }
        return switch (mode) {
            case "array" -> {
                List<Object> arr = new ArrayList<>(evaluated.size());
                for (Map<String, Object> row : evaluated) {
                    arr.add(row.get("value"));
                }
                yield arr;
            }
            case "first_non_empty" -> {
                for (Map<String, Object> row : evaluated) {
                    Object candidate = row.get("value");
                    if (!isEmptyValue(candidate)) {
                        yield candidate;
                    }
                }
                yield null;
            }
            case "text" -> {
                String tpl = text(cfg.get("template"));
                if (hasText(tpl)) {
                    Map<String, Object> local = deepCopyMap(context);
                    for (Map<String, Object> row : evaluated) {
                        local.put(String.valueOf(row.get("name")), row.get("value"));
                    }
                    yield render(tpl, local);
                }
                StringBuilder sb = new StringBuilder();
                for (Map<String, Object> row : evaluated) {
                    if (!sb.isEmpty()) sb.append('\n');
                    sb.append(row.get("value") == null ? "" : row.get("value"));
                }
                yield sb.toString();
            }
            default -> {
                Map<String, Object> obj = new LinkedHashMap<>();
                for (Map<String, Object> row : evaluated) {
                    obj.put(String.valueOf(row.get("name")), row.get("value"));
                }
                yield obj;
            }
        };
    }

    private Map<String, Object> execListOperator(Map<String, Object> cfg, Map<String, Object> context) {
        String source = firstText(text(cfg.get("source")), text(cfg.get("input")), "lastOutput");
        Object raw = resolveInputValue(source, context);
        if (raw instanceof String jsonStr && jsonStr.trim().startsWith("[")) {
            try {
                raw = OBJECT_MAPPER.readValue(jsonStr, new TypeReference<List<Object>>() {});
            } catch (Exception ignored) {
                // Fall through to collection type check.
            }
        }
        List<Object> items;
        if (raw == null) {
            items = new ArrayList<>();
        } else if (raw instanceof Collection<?> col) {
            items = new ArrayList<>(col);
        } else if (raw.getClass().isArray()) {
            int len = Array.getLength(raw);
            items = new ArrayList<>(len);
            for (int i = 0; i < len; i++) {
                items.add(Array.get(raw, i));
            }
        } else {
            throw new IllegalArgumentException("LIST_OPERATOR source '" + source + "' is not a list");
        }

        if (cfg.get("operations") instanceof List<?> operations) {
            for (Object rawOp : operations) {
                if (!(rawOp instanceof Map<?, ?> op)) continue;
                String opType = firstText(text(op.get("type")), "").toLowerCase(Locale.ROOT);
                items = applyListOperation(opType, op, items, context);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("count", items.size());
        out.put("first", items.isEmpty() ? null : items.get(0));
        out.put("last", items.isEmpty() ? null : items.get(items.size() - 1));
        return out;
    }

    private List<Object> applyListOperation(String opType, Map<?, ?> op, List<Object> items, Map<String, Object> context) {
        String field = text(op.get("field"));
        return switch (opType) {
            case "filter" -> {
                if (!(op.get("conditions") instanceof List<?> conds) || conds.isEmpty()) {
                    yield items;
                }
                String logic = firstText(text(op.get("logic")), "AND").toUpperCase(Locale.ROOT);
                Map<String, Object> local = deepCopyMap(context);
                List<Object> kept = new ArrayList<>();
                for (Object elem : items) {
                    local.put("item", elem);
                    varMap(local).put("item", elem);
                    if (evalConditionList(conds, logic, local, true)) {
                        kept.add(elem);
                    }
                }
                yield kept;
            }
            case "sort" -> {
                boolean desc = "desc".equalsIgnoreCase(text(op.get("order")));
                List<Object> sorted = new ArrayList<>(items);
                sorted.sort((left, right) -> compareForSort(extractItemField(left, field), extractItemField(right, field), desc));
                yield sorted;
            }
            case "unique" -> {
                Set<Object> seen = new LinkedHashSet<>();
                List<Object> unique = new ArrayList<>();
                for (Object elem : items) {
                    Object key = normalizeUniqueKey(extractItemField(elem, field));
                    if (seen.add(key)) {
                        unique.add(elem);
                    }
                }
                yield unique;
            }
            case "limit" -> {
                int count = Math.max(0, intValue(op.get("count"), items.size()));
                yield new ArrayList<>(items.subList(0, Math.min(count, items.size())));
            }
            case "offset" -> {
                int count = Math.max(0, intValue(op.get("count"), 0));
                yield count >= items.size() ? new ArrayList<>() : new ArrayList<>(items.subList(count, items.size()));
            }
            case "pluck" -> {
                if (!hasText(field)) yield items;
                List<Object> values = new ArrayList<>(items.size());
                for (Object elem : items) {
                    values.add(extractItemField(elem, field));
                }
                yield values;
            }
            default -> throw new IllegalArgumentException("Unsupported LIST_OPERATOR operation: " + opType);
        };
    }

    private Map<String, Object> execCodeExpression(Map<String, Object> cfg, Map<String, Object> context) {
        if (!(cfg.get("outputs") instanceof Map<?, ?> outputs) || outputs.isEmpty()) {
            throw new IllegalArgumentException("CODE expression mode requires non-empty outputs");
        }
        Map<String, Object> evaluated = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : outputs.entrySet()) {
            if (entry.getKey() == null) continue;
            evaluated.put(String.valueOf(entry.getKey()), evalExpressionValue(entry.getValue(), context));
        }
        return evaluated;
    }

    private Object evalExpressionValue(Object expr, Map<String, Object> context) {
        if (!(expr instanceof String s)) {
            return expr;
        }
        String trimmed = s.trim();
        if (trimmed.contains("{{")) {
            return render(trimmed, context);
        }
        Matcher arith = ARITHMETIC_EXPR.matcher(trimmed);
        if (arith.matches()) {
            Double left = resolveNumericOperand(arith.group(1), context);
            Double right = resolveNumericOperand(arith.group(3), context);
            if (left != null && right != null) {
                String op = arith.group(2);
                double res = switch (op) {
                    case "+" -> left + right;
                    case "-" -> left - right;
                    case "*" -> left * right;
                    case "/" -> {
                        if (Double.compare(right, 0.0) == 0) {
                            throw new IllegalArgumentException("Division by zero in CODE expression: " + trimmed);
                        }
                        yield left / right;
                    }
                    default -> Double.NaN;
                };
                if (!"/".equals(op) && Double.isFinite(res) && res == Math.rint(res)) {
                    return Long.valueOf((long) res);
                }
                return Double.valueOf(res);
            }
        }
        Object resolved = resolvePath(trimmed, context);
        if (resolved != null) {
            return resolved;
        }
        if ("true".equalsIgnoreCase(trimmed)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(trimmed)) return Boolean.FALSE;
        if ((trimmed.startsWith("'") && trimmed.endsWith("'") && trimmed.length() >= 2)
                || (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2)) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        if (trimmed.matches("-?\\d+")) {
            try {
                return Long.valueOf(trimmed);
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        if (trimmed.matches("-?\\d+\\.\\d+")) {
            try {
                return Double.valueOf(trimmed);
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return trimmed;
    }

    private static Double resolveNumericOperand(String token, Map<String, Object> context) {
        try {
            return Double.valueOf(token);
        } catch (NumberFormatException ignored) {
            Object val = resolvePath(token, context);
            if (val instanceof Number n) return n.doubleValue();
            if (val != null) {
                try {
                    return Double.valueOf(String.valueOf(val).trim());
                } catch (NumberFormatException ignored2) {
                    return null;
                }
            }
            return null;
        }
    }

    private SubpathResult execLoop(UUID runId,
                                   ReachGraphSpec spec,
                                   Map<String, ReachGraphSpec.Node> byId,
                                   Set<String> globalExits,
                                   ReachGraphSpec.Node loopNode,
                                   Map<String, Object> cfg,
                                   Map<String, Object> context,
                                   List<String> visited) {
        String mode = firstText(text(cfg.get("mode")), "FOREACH").toUpperCase(Locale.ROOT);
        String itemAlias = firstText(text(cfg.get("itemAlias")), "item");
        String indexAlias = firstText(text(cfg.get("indexAlias")), "index");
        String outputAlias = firstText(text(cfg.get("outputAlias")), loopNode.getId() + "_results");
        String bodyOutput = firstText(text(cfg.get("bodyOutput")), "lastOutput");
        String bodyEntry = text(cfg.get("bodyEntry"));
        String bodyExit = firstText(text(cfg.get("bodyExit")), bodyEntry);
        Set<String> bodyNodeIds = collectBodyNodeIds(cfg, bodyEntry, bodyExit);

        if (!hasText(bodyEntry) || !byId.containsKey(bodyEntry)
                || !hasText(bodyExit) || !byId.containsKey(bodyExit)
                || bodyNodeIds.isEmpty()) {
            return SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                    "LOOP '" + loopNode.getId() + "' requires valid bodyEntry, bodyExit, and bodyNodeIds");
        }
        for (String bodyId : bodyNodeIds) {
            ReachGraphSpec.Node bodyNode = byId.get(bodyId);
            if (bodyNode == null) {
                return SubpathResult.fail("JVM_GRAPH_NODE_MISSING", "LOOP body node not found: " + bodyId);
            }
            String bt = bodyNode.getType() == null ? "" : bodyNode.getType().trim().toUpperCase(Locale.ROOT);
            if (PLATFORM_ONLY_TYPES.contains(bt)) {
                return SubpathResult.fail("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED",
                        "Node '" + bodyId + "' (" + bt + ") inside LOOP requires platform execution governance");
            }
            if (LOOP_FORBIDDEN_BODY_TYPES.contains(bt)) {
                return SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                        "LOOP body cannot contain " + bt + ": " + bodyId);
            }
        }

        int maxIterations = intValue(cfg.get("maxIterations"), "WHILE".equals(mode) ? 10 : 100);
        if ("WHILE".equals(mode)) {
            if (!(cfg.get("breakConditions") instanceof List<?> breakConds) || breakConds.isEmpty()) {
                return SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                        "LOOP WHILE '" + loopNode.getId() + "' requires at least one breakCondition");
            }
            String breakLogic = firstText(text(cfg.get("breakLogic")), "AND").toUpperCase(Locale.ROOT);
            int maxRounds = Math.max(1, Math.min(maxIterations, WHILE_HARD_MAX_ITERATIONS));
            Map<String, Object> loopContext = deepCopyMap(context);
            initLoopVariables(cfg.get("loopVariables"), loopContext);

            List<Object> collected = new ArrayList<>();
            for (int round = 0; round < maxRounds; round++) {
                loopContext.put(indexAlias, round);
                varMap(loopContext).put(indexAlias, round);
                SubpathResult bodyRes = executeSubpath(
                        runId, spec, byId, globalExits, bodyNodeIds, bodyEntry, Set.of(bodyExit), null, loopContext, visited);
                if (!bodyRes.success) {
                    return bodyRes;
                }
                Object piece = resolvePath(bodyOutput, loopContext);
                if (piece == null) {
                    piece = loopContext.get("lastOutput");
                }
                collected.add(piece);
                if (evalConditionList(breakConds, breakLogic, loopContext, false)) {
                    break;
                }
            }
            mergeScopedContext(spec, context, deepCopyMap(context), loopContext, Set.of(itemAlias, indexAlias));
            varMap(context).put(outputAlias, collected);
            return SubpathResult.ok(String.valueOf(collected.size()), collected);
        }

        String collectionExpr = text(cfg.get("collection"));
        Object rawCol = resolveInputValue(collectionExpr, context);
        if (rawCol instanceof String jsonStr && jsonStr.trim().startsWith("[")) {
            try {
                rawCol = OBJECT_MAPPER.readValue(jsonStr, new TypeReference<List<Object>>() {});
            } catch (Exception ignored) {
                // fall through
            }
        }
        List<Object> items;
        if (rawCol instanceof Collection<?> col) {
            items = new ArrayList<>(col);
        } else if (rawCol != null && rawCol.getClass().isArray()) {
            int len = Array.getLength(rawCol);
            items = new ArrayList<>(len);
            for (int i = 0; i < len; i++) {
                items.add(Array.get(rawCol, i));
            }
        } else {
            return SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                    "LOOP FOREACH '" + loopNode.getId() + "' collection '" + collectionExpr + "' did not resolve to a list");
        }
        if (items.size() > maxIterations) {
            return SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                    "LOOP collection size " + items.size() + " exceeds maxIterations " + maxIterations);
        }

        String errorMode = firstText(text(cfg.get("errorMode")), "TERMINATE").toUpperCase(Locale.ROOT);
        List<Object> collected = new ArrayList<>();
        for (int index = 0; index < items.size(); index++) {
            Object item = items.get(index);
            Map<String, Object> iterContext = deepCopyMap(context);
            iterContext.put(itemAlias, item);
            iterContext.put(indexAlias, index);
            varMap(iterContext).put(itemAlias, item);
            varMap(iterContext).put(indexAlias, index);

            SubpathResult bodyRes = executeSubpath(
                    runId, spec, byId, globalExits, bodyNodeIds, bodyEntry, Set.of(bodyExit), null, iterContext, visited);
            if (!bodyRes.success) {
                if (DETERMINISTIC_STOP_CODES.contains(bodyRes.code) || "TERMINATE".equals(errorMode)) {
                    return bodyRes;
                }
                if ("KEEP".equals(errorMode)) {
                    Map<String, Object> errEntry = new LinkedHashMap<>();
                    errEntry.put("index", index);
                    errEntry.put("error", bodyRes.code);
                    errEntry.put("message", "Loop item failed");
                    collected.add(errEntry);
                }
                continue;
            }
            nodeOutputs(context).putAll(nodeOutputs(iterContext));
            Object piece = resolvePath(bodyOutput, iterContext);
            if (piece == null) {
                piece = iterContext.get("lastOutput");
            }
            collected.add(piece);
        }
        varMap(context).put(outputAlias, collected);
        return SubpathResult.ok(String.valueOf(collected.size()), collected);
    }

    private ParallelOutcome execParallel(UUID runId,
                                         ReachGraphSpec spec,
                                         Map<String, ReachGraphSpec.Node> byId,
                                         Set<String> globalExits,
                                         ReachGraphSpec.Node parallelNode,
                                         Map<String, Object> cfg,
                                         Map<String, Object> context,
                                         List<String> visited) {
        String nodeId = parallelNode.getId();
        String failureMode = firstText(text(cfg.get("failureMode")), "FAIL_FAST").toUpperCase(Locale.ROOT);
        Map<String, List<String>> adjacency = buildMainAdjacency(byId, spec.getEdges());
        List<String> entries = new ArrayList<>();
        if (spec.getEdges() != null) {
            spec.getEdges().stream()
                    .filter(e -> e != null && nodeId.equals(text(e.getFrom())) && hasText(e.getTo()) && !Boolean.TRUE.equals(e.getAllowLoop()))
                    .sorted(Comparator.comparingInt(e -> e.getPriority() == null ? Integer.MAX_VALUE : e.getPriority()))
                    .forEach(e -> {
                        String cond = text(e.getCondition());
                        if (hasText(cond) && !"always".equalsIgnoreCase(cond) && !"success".equalsIgnoreCase(cond)) {
                            throw new IllegalArgumentException("PARALLEL outgoing edges must be unconditional: " + cond);
                        }
                        String to = e.getTo().trim();
                        if (byId.containsKey(to) && !entries.contains(to)) {
                            entries.add(to);
                        }
                    });
        }
        String mode = firstText(text(cfg.get("mode")), "");
        boolean isDynamicMap = "DYNAMIC_MAP".equalsIgnoreCase(mode) || "SEND".equalsIgnoreCase(mode)
                || hasText(text(cfg.get("itemsExpression")));
        if (isDynamicMap) {
            return execDynamicMapParallel(runId, spec, byId, globalExits, parallelNode, cfg, entries, adjacency, failureMode, context, visited);
        }
        if (entries.size() < 2 || entries.size() > 8) {
            return new ParallelOutcome(SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                    "PARALLEL '" + nodeId + "' requires 2..8 outgoing branches, found " + entries.size()), null);
        }

        List<Set<String>> reach = new ArrayList<>(entries.size());
        for (String entry : entries) {
            reach.add(reachableFrom(entry, adjacency));
        }
        Set<String> common = new LinkedHashSet<>(reach.get(0));
        for (Set<String> r : reach) {
            common.retainAll(r);
        }
        common.remove(nodeId);
        List<String> earliest = new ArrayList<>();
        for (String candidate : common) {
            boolean dominated = false;
            for (String other : common) {
                if (!other.equals(candidate) && reachableFrom(other, adjacency).contains(candidate)) {
                    dominated = true;
                    break;
                }
            }
            if (!dominated) {
                earliest.add(candidate);
            }
        }
        if (earliest.size() != 1) {
            return new ParallelOutcome(SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                    earliest.isEmpty()
                            ? "PARALLEL branches must converge at a single downstream join node"
                            : "PARALLEL branches have ambiguous join nodes: " + earliest), null);
        }
        String joinNodeId = earliest.get(0);
        Set<String> afterJoin = reachableFrom(joinNodeId, adjacency);
        List<Set<String>> branchMembers = new ArrayList<>(entries.size());
        Map<String, Integer> owner = new LinkedHashMap<>();
        for (int i = 0; i < entries.size(); i++) {
            Set<String> members = new LinkedHashSet<>(reach.get(i));
            members.removeAll(afterJoin);
            members.remove(nodeId);
            for (String m : members) {
                Integer prev = owner.putIfAbsent(m, i);
                if (prev != null && prev != i) {
                    return new ParallelOutcome(SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                            "PARALLEL branches cannot share nodes before join: " + m), null);
                }
                ReachGraphSpec.Node bNode = byId.get(m);
                String bt = bNode == null || bNode.getType() == null ? "" : bNode.getType().trim().toUpperCase(Locale.ROOT);
                if (PLATFORM_ONLY_TYPES.contains(bt)) {
                    return new ParallelOutcome(SubpathResult.fail("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED",
                            "Node '" + m + "' (" + bt + ") inside PARALLEL requires platform execution governance"), null);
                }
                if (PARALLEL_FORBIDDEN_BRANCH_TYPES.contains(bt) || globalExits.contains(m)) {
                    return new ParallelOutcome(SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                            "PARALLEL branch cannot contain " + (globalExits.contains(m) ? "exit node" : bt) + ": " + m), null);
                }
            }
            branchMembers.add(members);
        }

        Map<String, Object> baseline = deepCopyMap(context);
        List<Map<String, Object>> branchSummaries = new ArrayList<>(entries.size());
        int succeeded = 0;

        for (int i = 0; i < entries.size(); i++) {
            Map<String, Object> branchCtx = deepCopyMap(baseline);
            SubpathResult branchRes = executeSubpath(
                    runId, spec, byId, globalExits, branchMembers.get(i), entries.get(i), Set.of(), joinNodeId, branchCtx, visited);
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("index", i);
            summary.put("entryNodeId", entries.get(i));
            if (branchRes.success) {
                succeeded++;
                summary.put("status", "SUCCESS");
                summary.put("output", branchRes.output);
                mergeScopedContext(spec, context, baseline, branchCtx, Set.of());
            } else {
                if (DETERMINISTIC_STOP_CODES.contains(branchRes.code)) {
                    return new ParallelOutcome(branchRes, joinNodeId);
                }
                summary.put("status", "FAILED");
                summary.put("code", branchRes.code);
                summary.put("message", branchRes.errorMessage);
                summary.put("output", null);
                if ("FAIL_FAST".equals(failureMode)) {
                    return new ParallelOutcome(branchRes, joinNodeId);
                }
            }
            branchSummaries.add(summary);
        }

        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("branches", branchSummaries);
        structured.put("succeeded", succeeded);
        structured.put("failed", entries.size() - succeeded);
        return new ParallelOutcome(SubpathResult.ok(succeeded + "/" + entries.size(), structured), joinNodeId);
    }

    private ParallelOutcome execDynamicMapParallel(UUID runId,
                                                   ReachGraphSpec spec,
                                                   Map<String, ReachGraphSpec.Node> byId,
                                                   Set<String> globalExits,
                                                   ReachGraphSpec.Node parallelNode,
                                                   Map<String, Object> cfg,
                                                   List<String> entries,
                                                   Map<String, List<String>> adjacency,
                                                   String failureMode,
                                                   Map<String, Object> context,
                                                   List<String> visited) {
        String nodeId = parallelNode.getId();
        String itemsExpr = text(cfg.get("itemsExpression"));
        if (!hasText(itemsExpr)) {
            return new ParallelOutcome(SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                    "DYNAMIC_MAP PARALLEL '" + nodeId + "' requires itemsExpression"), null);
        }
        if (entries.size() != 1) {
            return new ParallelOutcome(SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                    "DYNAMIC_MAP PARALLEL '" + nodeId + "' requires exactly 1 outgoing edge to worker entry"), null);
        }
        String workerEntry = entries.get(0);
        String joinNodeId = text(cfg.get("joinNodeId"));
        if (!hasText(joinNodeId)) {
            List<String> workerTargets = adjacency.getOrDefault(workerEntry, List.of());
            if (workerTargets.size() == 1) {
                joinNodeId = workerTargets.get(0);
            }
        }
        Set<String> workerReach = reachableFrom(workerEntry, adjacency);
        if (!hasText(joinNodeId) || !byId.containsKey(joinNodeId) || !workerReach.contains(joinNodeId)) {
            return new ParallelOutcome(SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                    "DYNAMIC_MAP PARALLEL '" + nodeId + "' requires a reachable downstream join node"), null);
        }
        Set<String> afterJoin = reachableFrom(joinNodeId, adjacency);
        Set<String> branchMembers = new LinkedHashSet<>(workerReach);
        branchMembers.removeAll(afterJoin);
        branchMembers.remove(nodeId);

        Object rawItems = resolveInputValue(itemsExpr, context);
        if (rawItems instanceof String jsonStr && jsonStr.trim().startsWith("[")) {
            try {
                rawItems = OBJECT_MAPPER.readValue(jsonStr, new TypeReference<List<Object>>() {});
            } catch (Exception ignored) {
                // fall through
            }
        }
        List<Object> items;
        if (rawItems instanceof Collection<?> col) {
            items = new ArrayList<>(col);
        } else {
            return new ParallelOutcome(SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                    "DYNAMIC_MAP itemsExpression '" + itemsExpr + "' did not resolve to a list"), joinNodeId);
        }
        int maxItems = Math.max(1, Math.min(64, intValue(cfg.get("maxItems"), 32)));
        if (items.size() > maxItems) {
            return new ParallelOutcome(SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                    "DYNAMIC_MAP items count " + items.size() + " exceeds maxItems " + maxItems), joinNodeId);
        }
        String itemAlias = firstText(text(cfg.get("itemAlias")), "item");
        String indexAlias = firstText(text(cfg.get("indexAlias")), "index");

        Map<String, Object> baseline = deepCopyMap(context);
        List<Map<String, Object>> itemSummaries = new ArrayList<>(items.size());
        int succeeded = 0;

        for (int i = 0; i < items.size(); i++) {
            Map<String, Object> branchCtx = deepCopyMap(baseline);
            branchCtx.put(itemAlias, items.get(i));
            branchCtx.put(indexAlias, i);
            varMap(branchCtx).put(itemAlias, items.get(i));
            varMap(branchCtx).put(indexAlias, i);
            SubpathResult branchRes = executeSubpath(
                    runId, spec, byId, globalExits, branchMembers, workerEntry, Set.of(), joinNodeId, branchCtx, visited);
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("index", i);
            summary.put("item", items.get(i));
            if (branchRes.success) {
                succeeded++;
                summary.put("status", "SUCCESS");
                summary.put("output", branchRes.output);
                mergeScopedContext(spec, context, baseline, branchCtx, Set.of(itemAlias, indexAlias));
            } else {
                if (DETERMINISTIC_STOP_CODES.contains(branchRes.code)) {
                    return new ParallelOutcome(branchRes, joinNodeId);
                }
                summary.put("status", "FAILED");
                summary.put("code", branchRes.code);
                summary.put("message", branchRes.errorMessage);
                summary.put("output", null);
                if ("FAIL_FAST".equals(failureMode)) {
                    return new ParallelOutcome(branchRes, joinNodeId);
                }
            }
            itemSummaries.add(summary);
        }
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("mode", "DYNAMIC_MAP");
        structured.put("items", itemSummaries);
        structured.put("succeeded", succeeded);
        structured.put("failed", items.size() - succeeded);
        structured.put("total", items.size());
        return new ParallelOutcome(SubpathResult.ok(succeeded + "/" + items.size(), structured), joinNodeId);
    }

    private String execIfElse(Map<String, Object> cfg, Map<String, Object> context) {
        String defaultRoute = firstText(text(cfg.get("defaultRoute")), "else");
        if (cfg.get("conditionGroups") instanceof List<?> groups) {
            for (Object item : groups) {
                if (!(item instanceof Map<?, ?> group)) continue;
                String groupId = firstText(text(group.get("id")), "true");
                String logic = firstText(text(group.get("logic")), "AND").toUpperCase(Locale.ROOT);
                if (!(group.get("conditions") instanceof List<?> conds) || conds.isEmpty()) continue;
                if (evalConditionList(conds, logic, context, false)) {
                    return groupId;
                }
            }
        }
        return defaultRoute;
    }

    private boolean evalConditionList(List<?> conds, String logic, Map<String, Object> context, boolean itemDefaultScope) {
        boolean orMode = "OR".equalsIgnoreCase(logic);
        boolean matched = !orMode;
        for (Object c : conds) {
            if (!(c instanceof Map<?, ?> cond)) continue;
            boolean ok = evalSingleCondition(cond, context, itemDefaultScope);
            if (orMode) {
                if (ok) return true;
            } else {
                if (!ok) return false;
            }
        }
        return matched;
    }

    private boolean evalSingleCondition(Map<?, ?> cond, Map<String, Object> context, boolean itemDefaultScope) {
        String left = firstText(text(cond.get("left")), text(cond.get("variable")));
        if (!hasText(left) && hasText(text(cond.get("field")))) {
            String field = text(cond.get("field"));
            left = (itemDefaultScope && !field.startsWith("item.")) ? "item." + field : field;
        }
        String op = firstText(text(cond.get("operator")), "equals").toLowerCase(Locale.ROOT);
        Object rawRight = cond.get("right") != null ? cond.get("right") : cond.get("value");
        Object expected = resolveConditionOperand(rawRight, context);
        Object actual = resolvePath(left, context);
        return matchesCondition(actual, op, expected);
    }

    private static Object resolveConditionOperand(Object raw, Map<String, Object> context) {
        if (!(raw instanceof String s)) return raw;
        if (s.contains("{{")) return render(s, context);
        String trimmed = s.trim();
        if (trimmed.startsWith("params.")
                || trimmed.startsWith("var.")
                || trimmed.startsWith("env.")
                || trimmed.startsWith("nodeOutput.")
                || trimmed.startsWith("conversation.")
                || trimmed.startsWith("item.")) {
            return resolvePath(trimmed, context);
        }
        return raw;
    }

    private Map<String, Object> execDocumentExtract(Map<String, Object> cfg, Object raw) throws Exception {
        String format = firstText(text(cfg.get("format")), "text").toLowerCase(Locale.ROOT);
        String text = raw == null ? "" : String.valueOf(raw);
        Integer maxChars = cfg.get("maxChars") instanceof Number n && n.intValue() > 0 ? n.intValue() : null;

        if ("json".equals(format)) {
            Object parsedJson = raw instanceof Map<?, ?> || raw instanceof List<?>
                    ? raw
                    : (hasText(text) ? OBJECT_MAPPER.readValue(text, Object.class) : Map.of());
            String serialized = raw instanceof String ? text.trim() : OBJECT_MAPPER.writeValueAsString(parsedJson);
            if (maxChars != null && serialized.length() > maxChars) {
                serialized = serialized.substring(0, maxChars);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("text", serialized);
            out.put("charCount", serialized.length());
            if (cfg.get("fields") instanceof List<?> fields) {
                Map<String, Object> extracted = new LinkedHashMap<>();
                for (Object item : fields) {
                    if (!(item instanceof Map<?, ?> fm)) continue;
                    String name = text(fm.get("name"));
                    if (!hasText(name)) continue;
                    String path = firstText(text(fm.get("source")), name);
                    Object val = extractItemField(parsedJson, path);
                    if (val != null) {
                        extracted.put(name, val);
                        out.putIfAbsent(name, val);
                    }
                }
                out.put("fields", extracted);
            }
            return out;
        }

        String cleaned = text.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", "")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|li|h[1-6])>", "\n")
                .replaceAll("(?s)<[^>]+>", "")
                .trim();
        if (maxChars != null && cleaned.length() > maxChars) {
            cleaned = cleaned.substring(0, maxChars);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", cleaned);
        out.put("charCount", cleaned.length());
        if (cfg.get("fields") instanceof List<?> fields) {
            Map<String, Object> extracted = new LinkedHashMap<>();
            for (Object item : fields) {
                if (!(item instanceof Map<?, ?> fm)) continue;
                String name = text(fm.get("name"));
                String source = text(fm.get("source"));
                if (!hasText(name) || !hasText(source)) continue;
                Matcher m = Pattern.compile(source).matcher(cleaned);
                if (m.find()) {
                    String matched = m.groupCount() >= 1 ? m.group(1) : m.group(0);
                    extracted.put(name, matched);
                    out.putIfAbsent(name, matched);
                }
            }
            out.put("fields", extracted);
        }
        return out;
    }

    private Map<String, Object> execParameterExtract(Map<String, Object> cfg, Map<String, Object> context) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (cfg.get("fields") instanceof List<?> fields) {
            for (Object item : fields) {
                if (!(item instanceof Map<?, ?> f)) continue;
                String name = text(f.get("name"));
                if (!hasText(name)) continue;
                String src = text(f.get("source"));
                Object val = hasText(src)
                        ? resolveInputValue(src, context)
                        : firstPresent(resolvePath("params." + name, context), resolvePath("input." + name, context));
                if (val == null) {
                    val = f.get("defaultValue");
                }
                out.put(name, val);
            }
        }
        return out;
    }

    private IntentOutcome execIntentClassifier(Map<String, Object> cfg, String strategy, Map<String, Object> context) throws Exception {
        String defaultRoute = firstText(text(cfg.get("defaultRoute")), "else");
        String inputText = resolveInputString(firstText(text(cfg.get("inputExpression")), "input"), context);
        String lowerInput = inputText.toLowerCase(Locale.ROOT);
        List<?> classes = cfg.get("classes") instanceof List<?> l ? l : List.of();

        if (!"LLM".equals(strategy)) {
            for (Object item : classes) {
                if (!(item instanceof Map<?, ?> cls)) continue;
                String cid = text(cls.get("id"));
                if (!hasText(cid)) continue;
                if (cls.get("keywords") instanceof List<?> kws) {
                    for (Object kwObj : kws) {
                        String kw = text(kwObj);
                        if (hasText(kw) && lowerInput.contains(kw.toLowerCase(Locale.ROOT))) {
                            return new IntentOutcome(cid, Map.of("classId", cid, "route", cid, "matchedBy", "KEYWORD"));
                        }
                    }
                }
            }
        }
        if (("HYBRID".equals(strategy) || "LLM".equals(strategy)) && llmBridge != null) {
            String modelId = text(cfg.get("modelInstanceId"));
            String sysPrompt = firstText(text(cfg.get("llmPrompt")), "Classify intent id");
            String reply = text(llmBridge.generate(modelId, sysPrompt, inputText, deepCopyMap(context)));
            if (hasText(reply)) {
                for (Object item : classes) {
                    if (!(item instanceof Map<?, ?> cls)) continue;
                    String cid = text(cls.get("id"));
                    if (hasText(cid) && (reply.equalsIgnoreCase(cid) || reply.contains(cid))) {
                        return new IntentOutcome(cid, Map.of("classId", cid, "route", cid, "matchedBy", "LLM"));
                    }
                }
            }
        }
        return new IntentOutcome(defaultRoute, Map.of("classId", defaultRoute, "route", defaultRoute, "matchedBy", "DEFAULT"));
    }

    private Object execReadOnlyTool(ReachGraphSpec.Node node, Map<String, Object> cfg, Map<String, Object> context) throws Exception {
        String qn = node.getRef() == null ? null : firstText(node.getRef().getQualifiedName(), node.getRef().getName());
        ReadOnlyToolHandler handler = hasText(qn) ? readOnlyTools.get(qn) : null;
        if (handler == null) {
            throw new IllegalArgumentException("Unbound or non-read-only TOOL '" + firstText(qn, node.getId())
                    + "' requires explicit local readOnlyTool binding or platform execution");
        }
        Map<String, Object> resolvedArgs = new LinkedHashMap<>();
        Object source = cfg.get("inputMapping") instanceof Map<?, ?> mapping && !mapping.isEmpty()
                ? mapping : cfg.get("args");
        if (source instanceof Map<?, ?> args) {
            for (Map.Entry<?, ?> entry : args.entrySet()) {
                if (entry.getKey() == null) continue;
                Object val = entry.getValue() instanceof String s
                        ? (s.contains("{{") ? render(s, context) : firstPresent(resolvePath(s, context), s))
                        : entry.getValue();
                resolvedArgs.put(String.valueOf(entry.getKey()), val);
            }
        }
        return handler.invoke(resolvedArgs);
    }

    private boolean isMockEnabledForPlatformType(String type) {
        return switch (type) {
            case "HTTP_REQUEST" -> mockHttpHandler != null;
            case "MCP_CALL" -> mockMcpHandler != null;
            case "SUB_WORKFLOW" -> mockSubWorkflowHandler != null || !subWorkflowSpecs.isEmpty();
            case "INTERACTION", "HUMAN_APPROVAL" -> interactiveTestingEnabled;
            default -> false;
        };
    }

    private Object execMockHttpRequest(Map<String, Object> cfg, Map<String, Object> context) throws Exception {
        String method = firstText(text(cfg.get("method")), "GET").toUpperCase(Locale.ROOT);
        String url = render(firstText(text(cfg.get("url")), ""), context);
        Map<String, String> headers = new LinkedHashMap<>();
        if (cfg.get("headers") instanceof Map<?, ?> rawHeaders) {
            rawHeaders.forEach((k, v) -> {
                if (k != null) {
                    headers.put(String.valueOf(k), v == null ? "" : render(String.valueOf(v), context));
                }
            });
        }
        Map<String, String> queryParams = new LinkedHashMap<>();
        if (cfg.get("queryParams") instanceof Map<?, ?> rawParams) {
            rawParams.forEach((k, v) -> {
                if (k != null) {
                    queryParams.put(String.valueOf(k), v == null ? "" : render(String.valueOf(v), context));
                }
            });
        }
        Object rawBody = cfg.get("body");
        Object body = rawBody;
        if (rawBody instanceof String s) {
            String rendered = render(s, context);
            if ("json".equalsIgnoreCase(text(cfg.get("bodyType"))) && hasText(rendered)) {
                body = parseJsonObjectOrRaw(rendered);
            } else {
                body = rendered;
            }
        }
        return mockHttpHandler.handle(method, url, headers, queryParams, body);
    }

    private Object execMockMcpCall(ReachGraphSpec.Node node, Map<String, Object> cfg, Map<String, Object> context) throws Exception {
        String serverUrl = text(cfg.get("serverUrl"));
        String server = hasText(serverUrl) ? render(serverUrl, context) : firstText(text(cfg.get("serverRef")), "");
        String toolName = firstText(
                text(cfg.get("toolName")),
                node.getRef() == null ? null : node.getRef().getName(),
                "");
        Map<String, Object> arguments = new LinkedHashMap<>();
        if (cfg.get("inputMapping") instanceof Map<?, ?> mapping) {
            mapping.forEach((k, v) -> arguments.put(String.valueOf(k), resolveAssignedValue(v, context)));
        }
        return mockMcpHandler.handle(server, toolName, arguments);
    }

    private Object execMockSubWorkflow(Map<String, Object> cfg, Map<String, Object> context) throws Exception {
        String workflowId = text(cfg.get("workflowId"));
        Long versionId = cfg.get("versionId") instanceof Number n ? Long.valueOf(n.longValue()) : null;
        Map<String, Object> inputs = new LinkedHashMap<>();
        if (cfg.get("inputs") instanceof Map<?, ?> mapping) {
            mapping.forEach((k, v) -> inputs.put(String.valueOf(k), resolveAssignedValue(v, context)));
        }
        LocalChild child = subWorkflowSpecs.get(workflowId);
        if (child != null) {
            if (versionId != null && !versionId.equals(child.versionId())) {
                throw new IllegalStateException("SUB_WORKFLOW versionId mismatch");
            }
            GraphRunResult childRes = this.run(child.spec(), inputs);
            if (!childRes.success()) {
                throw new IllegalStateException("Mock SUB_WORKFLOW '" + workflowId + "' failed: "
                        + firstText(childRes.errorMessage(), childRes.code()));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("answer", firstText(childRes.answer(), ""));
            out.put("nodeOutputs", childRes.nodeOutputs());
            return out;
        }
        if (mockSubWorkflowHandler != null) {
            return mockSubWorkflowHandler.handle(workflowId, versionId, inputs);
        }
        throw new IllegalStateException("No mock registered for SUB_WORKFLOW '" + workflowId + "'");
    }

    private SubpathResult execLocalInteraction(ReachGraphSpec.Node node,
                                               Map<String, Object> cfg,
                                               Map<String, Object> context) {
        String interactionType = firstText(text(cfg.get("interactionType")), "COLLECT_INPUT")
                .replace('-', '_').toUpperCase(Locale.ROOT);
        if (!Set.of("COLLECT_INPUT", "CONFIRM_ACTION", "USER_CHOICE", "REVIEW_EDIT", "PRESENT_OUTPUT").contains(interactionType)) {
            return SubpathResult.fail("JVM_GRAPH_NODE_FAILED", "Unsupported interaction type: " + interactionType);
        }
        String dataExpr = text(cfg.get("dataExpression"));
        Object dataObj = hasText(dataExpr) ? resolveInteractionData(dataExpr, context) : context.get("lastOutput");

        if ("PRESENT_OUTPUT".equals(interactionType)) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("interactionType", interactionType);
            out.put("acknowledged", Boolean.TRUE);
            if (dataObj != null) {
                out.put("data", dataObj);
            }
            return SubpathResult.ok(dataObj == null ? "" : String.valueOf(dataObj), out);
        }

        Map<String, Object> prefilled = buildInteractionPrefilled(interactionType, cfg, dataObj, context);

        if (context.get("__jvmResume") instanceof Map<?, ?> resumeMap
                && node.getId().equals(text(resumeMap.get("nodeId")))) {
            context.remove("__jvmResume");
            String rawAction = firstText(text(resumeMap.get("action")), "submit").trim().toLowerCase(Locale.ROOT);
            Map<String, Object> rawValues = new LinkedHashMap<>();
            if (resumeMap.get("values") instanceof Map<?, ?> vm) {
                vm.forEach((k, v) -> {
                    if (k != null) rawValues.put(String.valueOf(k), v);
                });
            }

            if ("CONFIRM_ACTION".equals(interactionType)) {
                boolean negative = Set.of("reject", "rejected", "cancel", "deny").contains(rawAction)
                        || Boolean.FALSE.equals(rawValues.get("confirmed"));
                String route = negative ? "reject" : "confirm";
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("interactionType", interactionType);
                out.put("action", route);
                out.put("confirmed", Boolean.valueOf(!negative));
                out.put("route", route);
                out.put("values", rawValues);
                return SubpathResult.ok(route, out);
            }

            if ("USER_CHOICE".equals(interactionType)) {
                String selected = firstText(
                        text(rawValues.get("choice")),
                        text(rawValues.get("value")),
                        text(rawValues.get("selected")),
                        !"submit".equals(rawAction) ? rawAction : null);
                if (!hasText(selected)) {
                    return SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                            "USER_CHOICE interaction '" + node.getId() + "' requires a selected option");
                }
                String route = selected;
                if (cfg.get("options") instanceof List<?> opts) {
                    for (Object item : opts) {
                        if (!(item instanceof Map<?, ?> opt)) continue;
                        String optVal = firstText(text(opt.get("value")), text(opt.get("id")));
                        if (selected.equalsIgnoreCase(optVal)) {
                            route = firstText(text(opt.get("route")), optVal);
                            selected = optVal;
                            break;
                        }
                    }
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("interactionType", interactionType);
                out.put("action", "submit");
                out.put("choice", selected);
                out.put("value", selected);
                out.put("route", route);
                out.put("values", rawValues);
                return SubpathResult.ok(selected, out);
            }

            // COLLECT_INPUT or REVIEW_EDIT
            if ("REVIEW_EDIT".equals(interactionType)
                    && Set.of("reject", "rejected", "cancel", "deny").contains(rawAction)) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("interactionType", interactionType);
                out.put("action", "reject");
                out.put("approved", Boolean.FALSE);
                out.put("route", "reject");
                out.put("values", rawValues);
                return SubpathResult.ok("reject", out);
            }

            Map<String, Object> mergedValues = new LinkedHashMap<>(prefilled);
            mergedValues.putAll(rawValues);
            if (cfg.get("fields") instanceof List<?> fields) {
                for (Object item : fields) {
                    if (!(item instanceof Map<?, ?> f)) continue;
                    String key = firstText(text(f.get("key")), text(f.get("name")));
                    if (!hasText(key)) continue;
                    if (!mergedValues.containsKey(key) && f.get("defaultValue") != null) {
                        mergedValues.put(key, f.get("defaultValue"));
                    }
                    Object val = mergedValues.get(key);
                    if (Boolean.TRUE.equals(f.get("required"))
                            && (val == null || (val instanceof CharSequence cs && cs.toString().trim().isEmpty()))) {
                        return SubpathResult.fail("JVM_GRAPH_NODE_FAILED",
                                "Required interaction field '" + key + "' is missing on node '" + node.getId() + "'");
                    }
                    if (val != null) {
                        String targetPath = firstText(text(f.get("targetPath")), "var." + key);
                        writeTargetVariable(context, targetPath, val);
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<>(mergedValues);
            out.put("interactionType", interactionType);
            out.put("action", "submit");
            out.put("values", mergedValues);
            if ("REVIEW_EDIT".equals(interactionType)) {
                out.put("approved", Boolean.TRUE);
                out.put("route", "submit");
                out.put("data", mergedValues);
            }
            return SubpathResult.ok(String.valueOf(mergedValues), out);
        }

        Map<String, Object> uiRequest = new LinkedHashMap<>();
        uiRequest.put("type", "INTERACTION");
        uiRequest.put("interactionType", interactionType);
        uiRequest.put("nodeId", node.getId());
        uiRequest.put("title", firstText(text(cfg.get("title")), node.getName(), node.getId()));
        String msg = firstText(text(cfg.get("message")), text(cfg.get("prompt")));
        if (hasText(msg)) {
            uiRequest.put("message", render(msg, context));
        }
        if (cfg.get("fields") instanceof List<?> fields) {
            uiRequest.put("fields", fields);
        }
        if (cfg.get("options") instanceof List<?> options) {
            uiRequest.put("options", options);
        }
        if (dataObj != null) {
            uiRequest.put("data", dataObj);
        }
        if ("REVIEW_EDIT".equals(interactionType) || !prefilled.isEmpty()) {
            uiRequest.put("prefilled", prefilled);
        }
        return SubpathResult.suspend(node.getId(), "ix_local_" + node.getId(), uiRequest);
    }

    private static Object resolveInteractionData(String expr, Map<String, Object> context) {
        if (!hasText(expr)) return null;
        if (expr.contains("{{")) return render(expr, context);
        Object direct = resolvePath(expr, context);
        if (direct != null) return direct;
        if (expr.startsWith("params.")) {
            String sub = expr.substring("params.".length());
            Object fromRoot = resolvePath(sub, context);
            if (fromRoot != null) return fromRoot;
        }
        return null;
    }

    private static Map<String, Object> buildInteractionPrefilled(String interactionType,
                                                                 Map<String, Object> cfg,
                                                                 Object dataObj,
                                                                 Map<String, Object> context) {
        Map<String, Object> prefilled = new LinkedHashMap<>();
        if ("REVIEW_EDIT".equals(interactionType) && dataObj instanceof Map<?, ?> dm) {
            dm.forEach((k, v) -> {
                if (k != null) prefilled.put(String.valueOf(k), v);
            });
        }
        if (cfg.get("fields") instanceof List<?> fields) {
            for (Object item : fields) {
                if (!(item instanceof Map<?, ?> f)) continue;
                String key = firstText(text(f.get("key")), text(f.get("name")));
                if (!hasText(key)) continue;
                String source = text(f.get("source"));
                if (hasText(source)) {
                    Object resolved = resolveInteractionData(source, context);
                    if (resolved != null) {
                        prefilled.put(key, resolved);
                        continue;
                    }
                }
                if (!prefilled.containsKey(key) && f.get("defaultValue") != null) {
                    prefilled.put(key, f.get("defaultValue"));
                }
            }
        }
        return prefilled;
    }

    private SubpathResult execLocalHumanApproval(ReachGraphSpec.Node node,
                                                 Map<String, Object> cfg,
                                                 Map<String, Object> context) {
        if (context.get("__jvmResume") instanceof Map<?, ?> resumeMap
                && node.getId().equals(text(resumeMap.get("nodeId")))) {
            context.remove("__jvmResume");
            String rawAction = firstText(text(resumeMap.get("action")), "approved").trim().toLowerCase(Locale.ROOT);
            String route;
            boolean approved;
            if (Set.of("approved", "approve", "confirm", "submit").contains(rawAction)) {
                route = "approved";
                approved = true;
            } else if ("timeout".equals(rawAction)) {
                if (!"route_timeout".equals(cfg.get("onTimeout"))) {
                    return SubpathResult.fail("JVM_GRAPH_INTERACTION_EXPIRED",
                            "Approval expired at node '" + node.getId() + "'");
                }
                route = "timeout";
                approved = false;
            } else {
                route = "rejected";
                approved = false;
            }
            Map<String, Object> values = new LinkedHashMap<>();
            if (resumeMap.get("values") instanceof Map<?, ?> vm) {
                vm.forEach((k, v) -> {
                    if (k != null) values.put(String.valueOf(k), v);
                });
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("action", route);
            out.put("route", route);
            out.put("approved", Boolean.valueOf(approved));
            out.put("values", values);
            return SubpathResult.ok(route, out);
        }
        Map<String, Object> uiRequest = new LinkedHashMap<>();
        uiRequest.put("type", "HUMAN_APPROVAL");
        uiRequest.put("nodeId", node.getId());
        uiRequest.put("title", firstText(text(cfg.get("title")), node.getName(), node.getId()));
        uiRequest.put("prompt", render(firstText(text(cfg.get("prompt")), ""), context));
        return SubpathResult.suspend(node.getId(), "ap_local_" + node.getId(), uiRequest);
    }

    private Object execLocalLlm(ReachGraphSpec.Node node, Map<String, Object> llmCfg, Map<String, Object> context) throws Exception {
        if (llmBridge == null && toolAwareLlmBridge == null) {
            return null;
        }
        String modelId = text(llmCfg.get("modelInstanceId"));
        List<Map<String, Object>> messages = new ArrayList<>();
        if (llmCfg.get("messages") instanceof List<?> rows) {
            for (Object row : rows) {
                if (!(row instanceof Map<?,?> message) || Boolean.FALSE.equals(message.get("enabled"))) continue;
                String content = render(text(message.get("content")), context);
                if (hasText(content)) messages.add(Map.of("role", firstText(text(message.get("role")), "user"), "content", content));
            }
        }
        if (messages.stream().noneMatch(m -> "user".equals(m.get("role")))) {
            messages.add(Map.of("role", "user", "content", render("{{ input }}", context)));
        }
        String sysPrompt = messages.stream().filter(m -> "system".equals(m.get("role")))
                .map(m -> text(m.get("content"))).collect(java.util.stream.Collectors.joining("\n"));
        String userPrompt = messages.stream().filter(m -> "user".equals(m.get("role")))
                .map(m -> text(m.get("content"))).collect(java.util.stream.Collectors.joining("\n"));

        List<String> allowedTools = new ArrayList<>();
        if (llmCfg.get("agentTools") instanceof Collection<?> rawTools) {
            for (Object item : rawTools) {
                if (item instanceof String s && hasText(s)) {
                    allowedTools.add(s.trim());
                } else if (item instanceof Map<?, ?> tm) {
                    String qn = firstText(text(tm.get("qualifiedName")), text(tm.get("name")));
                    if (hasText(qn)) allowedTools.add(qn);
                }
            }
        }

        String rawReply = runLocalLlmConversation(modelId, sysPrompt, userPrompt, messages, allowedTools, llmCfg, context);

        boolean hasOutputSchema = llmCfg.get("outputSchema") instanceof Collection<?> c && !c.isEmpty();
        boolean structured = Boolean.TRUE.equals(llmCfg.get("structuredOutput"))
                || "json".equalsIgnoreCase(text(llmCfg.get("outputFormat")))
                || hasOutputSchema;
        if (!structured) {
            return rawReply;
        }

        int maxRepairs = llmCfg.get("schemaRepairRetries") instanceof Number n
                ? Math.max(0, Math.min(2, n.intValue()))
                : (hasOutputSchema ? 1 : 0);

        String candidate = rawReply;
        for (int attempt = 0; ; attempt++) {
            String validationError = null;
            Map<String, Object> parsed = null;
            try {
                parsed = OBJECT_MAPPER.readValue(firstText(candidate, ""), new TypeReference<Map<String, Object>>() {});
                if (hasOutputSchema) {
                    validationError = validateOutputSchemaFields((Collection<?>) llmCfg.get("outputSchema"), parsed);
                }
            } catch (Exception ex) {
                validationError = "Invalid JSON object: " + ex.getMessage();
            }
            if (validationError == null && parsed != null) {
                return parsed;
            }
            if (attempt >= maxRepairs) {
                if (hasOutputSchema || Boolean.TRUE.equals(llmCfg.get("strictJsonSchema"))) {
                    throw new IllegalStateException("LLM node '" + node.getId() + "' structured output validation failed: " + validationError);
                }
                return parseJsonObjectOrRaw(candidate);
            }
            String repairPrompt = "Your previous JSON output failed schema validation: " + validationError
                    + ". Return ONLY a valid JSON object matching the schema.";
            messages.add(Map.of("role", "assistant", "content", firstText(candidate, "")));
            messages.add(Map.of("role", "user", "content", repairPrompt));
            candidate = toolAwareLlmBridge != null
                    ? firstText(toolAwareLlmBridge.chat(modelId, List.copyOf(messages), List.of(), deepCopyMap(context)).content(), "")
                    : llmBridge.generate(modelId, sysPrompt, userPrompt + "\n\n" + repairPrompt, deepCopyMap(context));
        }
    }

    private String runLocalLlmConversation(String modelId,
                                           String sysPrompt,
                                           String userPrompt,
                                           List<Map<String, Object>> messages,
                                           List<String> allowedTools,
                                           Map<String, Object> llmCfg,
                                           Map<String, Object> context) throws Exception {
        if (!allowedTools.isEmpty() && toolAwareLlmBridge != null) {
            int maxIter = Math.max(1, Math.min(6, intValue(llmCfg.get("maxToolIterations"), 4)));
            for (int iter = 0; iter < maxIter; iter++) {
                LocalLlmTurn turn = toolAwareLlmBridge.chat(
                        modelId, List.copyOf(messages), List.copyOf(allowedTools), deepCopyMap(context));
                if (turn == null || turn.toolCalls() == null || turn.toolCalls().isEmpty()) {
                    return turn == null ? "" : firstText(turn.content(), "");
                }
                List<Map<String, Object>> callDtos = new ArrayList<>();
                for (LocalToolCall tc : turn.toolCalls()) {
                    callDtos.add(Map.of(
                            "id", firstText(tc.id(), "call_" + iter),
                            "name", firstText(tc.name(), ""),
                            "arguments", tc.arguments() == null ? Map.of() : tc.arguments()));
                }
                messages.add(Map.of(
                        "role", "assistant",
                        "content", firstText(turn.content(), ""),
                        "toolCalls", callDtos));
                for (LocalToolCall tc : turn.toolCalls()) {
                    ReadOnlyToolHandler handler = resolveAgentToolHandler(tc.name(), allowedTools);
                    if (handler == null) {
                        throw new IllegalArgumentException("Unbound or unauthorized agentTool '" + tc.name() + "' in local test");
                    }
                    Object toolResult = handler.invoke(tc.arguments() == null ? Map.of() : tc.arguments());
                    String serialized = toolResult instanceof String s ? s : OBJECT_MAPPER.writeValueAsString(toolResult);
                    messages.add(Map.of(
                            "role", "tool",
                            "toolCallId", firstText(tc.id(), "call_" + iter),
                            "name", firstText(tc.name(), ""),
                            "content", serialized));
                }
            }
            LocalLlmTurn finalTurn = toolAwareLlmBridge.chat(
                    modelId, List.copyOf(messages), List.of(), deepCopyMap(context));
            return finalTurn == null ? "" : firstText(finalTurn.content(), "");
        }
        if (llmBridge != null) {
            return firstText(llmBridge.generate(modelId, sysPrompt, userPrompt, deepCopyMap(context)), "");
        }
        LocalLlmTurn single = toolAwareLlmBridge.chat(
                modelId, List.copyOf(messages), List.copyOf(allowedTools), deepCopyMap(context));
        return single == null ? "" : firstText(single.content(), "");
    }

    private ReadOnlyToolHandler resolveAgentToolHandler(String requestedName, List<String> allowedTools) {
        if (!hasText(requestedName)) return null;
        String match = null;
        for (String allowed : allowedTools) {
            if (allowed.equals(requestedName) || normalizeToolFunctionName(allowed).equals(requestedName)) {
                if (match != null) return null;
                match = allowed;
            }
        }
        return match == null ? null : readOnlyTools.get(match);
    }

    private static String normalizeToolFunctionName(String name) {
        return name == null ? "" : name.trim().replaceAll("[^A-Za-z0-9_-]", "_");
    }

    private static String validateOutputSchemaFields(Collection<?> schemaFields, Map<String, Object> parsed) {
        for (Object item : schemaFields) {
            if (!(item instanceof Map<?, ?> f)) continue;
            String name = text(f.get("name"));
            if (!hasText(name)) continue;
            boolean required = Boolean.TRUE.equals(f.get("required"));
            Object val = parsed.get(name);
            if (required && val == null) {
                return "Missing required field '" + name + "'";
            }
            if (val != null) {
                String expectedType = firstText(text(f.get("type")), "string").toLowerCase(Locale.ROOT);
                boolean ok = switch (expectedType) {
                    case "string" -> val instanceof String;
                    case "number" -> val instanceof Number;
                    case "integer" -> val instanceof Integer || val instanceof Long;
                    case "boolean" -> val instanceof Boolean;
                    case "array" -> val instanceof List<?>;
                    case "object" -> val instanceof Map<?, ?>;
                    default -> true;
                };
                if (!ok) {
                    return "Field '" + name + "' expected type " + expectedType + " but got " + val.getClass().getSimpleName();
                }
            }
        }
        return null;
    }

    private static List<String> resolveKnowledgeBaseCodes(Map<String, Object> cfg) {
        if (!(cfg.get("knowledgeBaseCodes") instanceof List<?> rawCodes)) return List.of();
        List<String> codes = new ArrayList<>();
        for (Object item : rawCodes) {
            if (!(item instanceof String code) || !hasText(code)) return List.of();
            if (!codes.contains(code.trim())) codes.add(code.trim());
        }
        return codes;
    }

    private static boolean isPlatformFileRef(Object raw) {
        if (raw instanceof String s) {
            String trimmed = s.trim();
            return trimmed.startsWith("file://") || trimmed.startsWith("wf_file_");
        }
        if (raw instanceof Map<?, ?> map) {
            return map.containsKey("fileId") && !map.containsKey("text") && !map.containsKey("content");
        }
        return false;
    }

    private static Object parseJsonObjectOrRaw(String rawJson) {
        if (!hasText(rawJson)) return Map.of();
        try {
            return OBJECT_MAPPER.readValue(rawJson, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ignored) {
            return rawJson;
        }
    }

    private static Set<String> collectBodyNodeIds(Map<String, Object> cfg, String bodyEntry, String bodyExit) {
        Set<String> ids = new LinkedHashSet<>();
        if (cfg.get("bodyNodeIds") instanceof Collection<?> raw) {
            for (Object item : raw) {
                String id = text(item);
                if (hasText(id)) ids.add(id);
            }
        }
        if (hasText(bodyEntry)) ids.add(bodyEntry);
        if (hasText(bodyExit)) ids.add(bodyExit);
        return ids;
    }

    private static void initLoopVariables(Object raw, Map<String, Object> loopContext) {
        if (raw instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                if (k != null && hasText(String.valueOf(k))) {
                    writeTargetVariable(loopContext, String.valueOf(k).trim(), resolveAssignedValue(v, loopContext));
                }
            });
        } else if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> entry && hasText(text(entry.get("name")))) {
                    writeTargetVariable(loopContext, text(entry.get("name")), resolveAssignedValue(entry.get("value"), loopContext));
                }
            }
        }
    }

    private static Map<String, List<String>> buildMainAdjacency(Map<String, ReachGraphSpec.Node> byId,
                                                                List<ReachGraphSpec.Edge> edges) {
        Set<String> loopBodies = new LinkedHashSet<>();
        for (ReachGraphSpec.Node n : byId.values()) {
            if (n != null && "LOOP".equalsIgnoreCase(text(n.getType()))) {
                Map<String, Object> lc = n.getConfig() == null ? Map.of() : n.getConfig();
                String entry = text(lc.get("bodyEntry"));
                String exit = firstText(text(lc.get("bodyExit")), entry);
                loopBodies.addAll(collectBodyNodeIds(lc, entry, exit));
            }
        }
        Map<String, List<String>> adj = new LinkedHashMap<>();
        if (edges != null) {
            for (ReachGraphSpec.Edge edge : edges) {
                if (edge == null || Boolean.TRUE.equals(edge.getAllowLoop())) continue;
                String from = text(edge.getFrom());
                String to = text(edge.getTo());
                if (!hasText(from) || !hasText(to) || !byId.containsKey(from) || !byId.containsKey(to)) continue;
                if (loopBodies.contains(from) || loopBodies.contains(to)) continue;
                List<String> targets = adj.computeIfAbsent(from, k -> new ArrayList<>());
                if (!targets.contains(to)) {
                    targets.add(to);
                }
            }
        }
        return adj;
    }

    private static Set<String> reachableFrom(String start, Map<String, List<String>> adj) {
        Set<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            String cur = queue.removeFirst();
            if (!visited.add(cur)) continue;
            for (String next : adj.getOrDefault(cur, List.of())) {
                if (!visited.contains(next)) {
                    queue.addLast(next);
                }
            }
        }
        return visited;
    }

    @SuppressWarnings("unchecked")
    private static void mergeScopedContext(ReachGraphSpec spec,
                                           Map<String, Object> target,
                                           Map<String, Object> baseline,
                                           Map<String, Object> branch,
                                           Set<String> ignoredVarKeys) {
        Map<String, String> reducers = extractStateReducers(spec);
        for (String mapKey : List.of("nodeOutput", "var", "conversation")) {
            if (!(branch.get(mapKey) instanceof Map<?, ?> branchSub)) continue;
            Map<?, ?> baseSub = baseline.get(mapKey) instanceof Map<?, ?> m ? m : Map.of();
            Map<String, Object> targetSub = (Map<String, Object>) target.computeIfAbsent(mapKey, k -> new LinkedHashMap<>());
            branchSub.forEach((k, v) -> {
                if (k == null) return;
                String name = String.valueOf(k);
                if ("var".equals(mapKey) && ignoredVarKeys.contains(name) && !baseSub.containsKey(name)) {
                    return;
                }
                Object baseVal = baseSub.get(name);
                if (baseSub.containsKey(name) && Objects.equals(baseVal, v)) {
                    return;
                }
                String strategy = "nodeOutput".equals(mapKey) ? null : resolveReducer(reducers, mapKey, name);
                if (strategy != null) {
                    targetSub.put(name, applyReducer(strategy, targetSub.get(name), baseVal, v));
                } else {
                    targetSub.put(name, v);
                }
            });
        }
        for (Map.Entry<String, Object> entry : branch.entrySet()) {
            String key = entry.getKey();
            if (key == null || PATH_LOCAL_KEYS.contains(key) || ignoredVarKeys.contains(key)
                    || key.startsWith("__")
                    || "nodeOutput".equals(key) || "var".equals(key) || "conversation".equals(key)
                    || "params".equals(key) || "env".equals(key)) {
                continue;
            }
            Object baseVal = baseline.get(key);
            if (!Objects.equals(baseVal, entry.getValue())) {
                String strategy = resolveReducer(reducers, null, key);
                target.put(key, strategy != null
                        ? applyReducer(strategy, target.get(key), baseVal, entry.getValue())
                        : entry.getValue());
            }
        }
    }

    private static Map<String, String> extractStateReducers(ReachGraphSpec spec) {
        if (spec == null || spec.getStateSchema() == null || spec.getStateSchema().isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        if (spec.getStateSchema().get("reducers") instanceof Map<?, ?> raw) {
            raw.forEach((k, v) -> {
                if (k != null && v != null && hasText(String.valueOf(k)) && hasText(String.valueOf(v))) {
                    out.put(String.valueOf(k).trim(), String.valueOf(v).trim().toLowerCase(Locale.ROOT));
                }
            });
        }
        if (spec.getStateSchema().get("properties") instanceof Map<?, ?> props) {
            props.forEach((k, v) -> {
                if (k != null && v instanceof Map<?, ?> prop && prop.get("reducer") != null) {
                    String s = text(prop.get("reducer"));
                    if (hasText(s)) out.putIfAbsent(String.valueOf(k).trim(), s.toLowerCase(Locale.ROOT));
                }
            });
        }
        return out;
    }

    private static String resolveReducer(Map<String, String> reducers, String namespace, String name) {
        if (reducers.isEmpty()) return null;
        if (namespace != null) {
            String qualified = reducers.get(namespace + "." + name);
            if (qualified != null) return qualified;
        }
        return reducers.get(name);
    }

    @SuppressWarnings("unchecked")
    private static Object applyReducer(String strategy, Object current, Object baseline, Object incoming) {
        return switch (strategy) {
            case "append", "concat_list" -> {
                List<Object> merged = current instanceof Collection<?> c ? new ArrayList<>(c)
                        : (current == null ? new ArrayList<>() : new ArrayList<>(List.of(current)));
                List<Object> additions = extractListDelta(baseline, incoming);
                merged.addAll(additions);
                yield merged;
            }
            case "add_messages" -> {
                List<Object> merged = current instanceof Collection<?> c ? new ArrayList<>(c)
                        : (current == null ? new ArrayList<>() : new ArrayList<>(List.of(current)));
                for (Object item : extractListDelta(baseline, incoming)) {
                    String id = item instanceof Map<?, ?> m ? text(m.get("id")) : null;
                    if (hasText(id)) {
                        int idx = -1;
                        for (int i = 0; i < merged.size(); i++) {
                            if (merged.get(i) instanceof Map<?, ?> em && id.equals(text(em.get("id")))) {
                                idx = i;
                                break;
                            }
                        }
                        if (idx >= 0) merged.set(idx, item);
                        else merged.add(item);
                    } else {
                        merged.add(item);
                    }
                }
                yield merged;
            }
            case "sum" -> {
                double baseNum = toDouble(baseline, 0.0);
                double curNum = toDouble(current, baseNum);
                double inNum = toDouble(incoming, 0.0);
                double res = curNum + (inNum - baseNum);
                if (Double.isFinite(res) && res == Math.rint(res)) {
                    yield Long.valueOf((long) res);
                }
                yield Double.valueOf(res);
            }
            case "min" -> {
                Double c = tryParseDouble(current);
                Double n = tryParseDouble(incoming);
                if (c == null) yield incoming;
                if (n == null) yield current;
                yield n < c ? incoming : current;
            }
            case "max" -> {
                Double c = tryParseDouble(current);
                Double n = tryParseDouble(incoming);
                if (c == null) yield incoming;
                if (n == null) yield current;
                yield n > c ? incoming : current;
            }
            case "merge_dict", "deep_merge" -> {
                Map<String, Object> merged = new LinkedHashMap<>();
                if (current instanceof Map<?, ?> cm) cm.forEach((k, v) -> { if (k != null) merged.put(String.valueOf(k), v); });
                if (incoming instanceof Map<?, ?> im) {
                    im.forEach((k, v) -> {
                        if (k == null) return;
                        String ks = String.valueOf(k);
                        if ("deep_merge".equals(strategy) && merged.get(ks) instanceof Map<?, ?> && v instanceof Map<?, ?>) {
                            merged.put(ks, applyReducer("deep_merge", merged.get(ks), null, v));
                        } else {
                            merged.put(ks, v);
                        }
                    });
                }
                yield merged;
            }
            default -> incoming;
        };
    }

    private static List<Object> extractListDelta(Object baseline, Object incoming) {
        if (incoming instanceof List<?> inList) {
            if (baseline instanceof List<?> baseList && inList.size() >= baseList.size()) {
                boolean prefixMatches = true;
                for (int i = 0; i < baseList.size(); i++) {
                    if (!Objects.equals(baseList.get(i), inList.get(i))) {
                        prefixMatches = false;
                        break;
                    }
                }
                if (prefixMatches) {
                    return new ArrayList<>(inList.subList(baseList.size(), inList.size()));
                }
            }
            return new ArrayList<>(inList);
        }
        return incoming == null ? List.of() : List.of(incoming);
    }

    private static Object resolveAssignedValue(Object raw, Map<String, Object> context) {
        if (!(raw instanceof String s)) return raw;
        if (s.contains("{{")) return render(s, context);
        String trimmed = s.trim();
        if (trimmed.startsWith("params.")
                || trimmed.startsWith("var.")
                || trimmed.startsWith("env.")
                || trimmed.startsWith("nodeOutput.")
                || trimmed.startsWith("conversation.")
                || trimmed.startsWith("item.")
                || "lastOutput".equals(trimmed)
                || "input".equals(trimmed)) {
            Object resolved = resolvePath(trimmed, context);
            if (resolved != null) return resolved;
        }
        return s;
    }

    private static void writeAssignment(Map<String, Object> context, String target, Object value) {
        String[] path = target.split("\\.");
        Map<String, Object> cursor = "var".equals(path[0]) ? varMap(context) : conversationMap(context);
        for (int i = 1; i < path.length - 1; i++) {
            Map<String, Object> next = new LinkedHashMap<>();
            if (cursor.get(path[i]) instanceof Map<?, ?> previous) {
                previous.forEach((key, item) -> next.put(String.valueOf(key), item));
            }
            cursor.put(path[i], next);
            cursor = next;
        }
        cursor.put(path[path.length - 1], value);
    }

    private static void writeTargetVariable(Map<String, Object> context, String rawTarget, Object value) {
        if (rawTarget.startsWith("conversation.")) {
            conversationMap(context).put(rawTarget.substring("conversation.".length()), value);
            return;
        }
        String key = rawTarget.startsWith("var.") ? rawTarget.substring(4) : rawTarget;
        varMap(context).put(key, value);
    }

    private static Object resolveInputValue(Object raw, Map<String, Object> context) {
        if (!(raw instanceof String s)) return raw;
        if (s.contains("{{")) return render(s, context);
        Object resolved = resolvePath(s, context);
        return resolved != null ? resolved : s;
    }

    private static String resolveInputString(String raw, Map<String, Object> context) {
        if (!hasText(raw)) return "";
        if (raw.contains("{{")) return render(raw, context);
        Object resolved = resolvePath(raw, context);
        if (resolved != null) return String.valueOf(resolved);
        if ("input.message".equals(raw.trim())) {
            Object fallback = resolvePath("input", context);
            if (fallback != null) return String.valueOf(fallback);
        }
        return raw;
    }

    private static Object extractItemField(Object item, String path) {
        if (!hasText(path) || item == null) return item;
        String clean = path.trim().replaceAll("\\[(\\d+)]", ".$1");
        if (clean.startsWith("item.")) {
            clean = clean.substring(5);
        }
        Object current = item;
        for (String seg : clean.split("\\.")) {
            if (seg.isEmpty()) continue;
            if (current instanceof Map<?, ?> map) {
                current = map.get(seg);
            } else if (current instanceof List<?> list && seg.matches("\\d+")) {
                int idx = Integer.parseInt(seg);
                current = idx >= 0 && idx < list.size() ? list.get(idx) : null;
            } else {
                return null;
            }
            if (current == null) return null;
        }
        return current;
    }

    private static Object normalizeUniqueKey(Object val) {
        if (val == null || val instanceof String || val instanceof Boolean) return val;
        if (val instanceof Number n) {
            double d = n.doubleValue();
            if (d == Math.rint(d)) {
                return Long.valueOf((long) d);
            }
            return Double.valueOf(d);
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(val);
        } catch (Exception ignored) {
            return String.valueOf(val);
        }
    }

    private static int compareForSort(Object left, Object right, boolean desc) {
        if (left == null && right == null) return 0;
        if (left == null) return 1;
        if (right == null) return -1;
        Double ln = tryParseDouble(left);
        Double rn = tryParseDouble(right);
        int cmp = (ln != null && rn != null)
                ? Double.compare(ln, rn)
                : String.valueOf(left).compareTo(String.valueOf(right));
        return desc ? -cmp : cmp;
    }

    private static Double tryParseDouble(Object val) {
        if (val instanceof Number n) return n.doubleValue();
        if (val == null) return null;
        try {
            return Double.valueOf(String.valueOf(val).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static boolean isEmptyValue(Object val) {
        if (val == null) return true;
        if (val instanceof CharSequence cs) return cs.toString().trim().isEmpty();
        if (val instanceof Collection<?> col) return col.isEmpty();
        if (val instanceof Map<?, ?> map) {
            if (map.isEmpty()) return true;
            if (Boolean.TRUE.equals(map.get("empty"))) return true;
            if (map.get("hits") instanceof Collection<?> hits && hits.isEmpty()) return true;
        }
        return false;
    }

    private static GraphRunResult validateNodeConfigs(UUID runId, ReachGraphSpec spec) {
        for (ReachGraphSpec.Node node : spec.getNodes()) {
            if (node == null) continue;
            Map<String, Object> cfg = node.getConfig() == null ? Map.of() : node.getConfig();
            String type = node.getType() == null ? "" : node.getType().trim().toUpperCase(Locale.ROOT);
            if ("VARIABLE_ASSIGN".equals(type)) {
                try {
                    ReachGraph.validateVariableAssign(cfg);
                } catch (IllegalArgumentException invalid) {
                    return new GraphRunResult(runId, false, "JVM_GRAPH_INVALID", null, Map.of(), List.of(),
                            "Node '" + node.getId() + "': " + invalid.getMessage());
                }
            }
            String field = switch (type) {
                case "USER_INPUT" -> "userInputConfig";
                case "VARIABLE_AGGREGATOR" -> "aggregateConfig";
                case "IF_ELSE" -> "conditionConfig";
                case "ANSWER" -> "answerConfig";
                case "LIST_OPERATOR" -> "listConfig";
                case "CODE" -> "codeConfig";
                case "MCP_CALL" -> List.of("mcpConfig", "arguments", "args").stream()
                        .filter(cfg::containsKey).findFirst().orElse(null);
                case "SUB_WORKFLOW" -> List.of("subWorkflowConfig", "workflowCode", "inputMapping").stream()
                        .filter(cfg::containsKey).findFirst().orElse(null);
                case "INTERACTION" -> List.of("mode", "type", "renderer", "actionKey", "interactionConfig").stream()
                        .filter(cfg::containsKey).findFirst().orElse(null);
                case "HUMAN_APPROVAL" -> "approvalConfig";
                case "DOCUMENT_EXTRACT" -> "documentExtractConfig";
                case "PARAMETER_EXTRACT" -> "parameterConfig";
                case "INTENT_CLASSIFIER" -> "classifierConfig";
                case "LOOP" -> List.of("itemExpression", "loopKey", "loopConfig").stream()
                        .filter(cfg::containsKey).findFirst().orElse(null);
                case "PARALLEL" -> "parallelConfig";
                case "TOOL" -> List.of("qualifiedName", "ref", "toolName", "arguments", "toolConfig").stream()
                        .filter(cfg::containsKey).findFirst().orElse(null);
                case "LLM" -> List.of("llmConfig", "systemPrompt", "userPrompt", "prompt",
                        "options", "temperature", "maxTokens", "topP").stream().filter(cfg::containsKey).findFirst().orElse(null);
                case "KNOWLEDGE_RETRIEVAL" -> List.of("knowledgeConfig", "knowledgeBaseGroupId", "knowledgeBaseId").stream()
                        .filter(cfg::containsKey).findFirst().orElse(null);
                case "SKILL" -> "skillConfig";
                case "PAGE_ACTION" -> List.of("route", "confirmRequired", "pageActionConfig").stream()
                        .filter(cfg::containsKey).findFirst().orElse(null);
                case "FILE_INPUT", "FILE_OUTPUT" -> "fileConfig";
                case "KNOWLEDGE_WRITE" -> "knowledgeWriteConfig";
                case "HTTP_REQUEST" -> {
                    if (cfg.containsKey("marketRef")) yield "marketRef";
                    if (cfg.containsKey("marketBinding")) yield "marketBinding";
                    if (cfg.get("httpConfig") instanceof Map<?, ?> http && http.containsKey("marketBinding")) yield null;
                    yield "httpConfig";
                }
                default -> null;
            };
            if ("HUMAN_APPROVAL".equals(type) && cfg.containsKey("onTimeout")) {
                if ("route_timeout".equals(cfg.get("onTimeout"))) {
                    if (resolveNextEdge(spec.getEdges(), node.getId(), "timeout", true) == null) {
                        return new GraphRunResult(runId, false, "JVM_GRAPH_INVALID", null, Map.of(), List.of(),
                                "Missing route:timeout for " + node.getId());
                    }
                } else if (!"fail".equals(cfg.get("onTimeout"))) {
                    field = "onTimeout";
                }
            }
            if ("PAGE_ACTION".equals(type)) {
                if (cfg.containsKey("confirm") && !(cfg.get("confirm") instanceof Boolean)) field = "confirm";
                if (cfg.containsKey("routePattern") && !(cfg.get("routePattern") instanceof String)) field = "routePattern";
            }
            if ("INTERACTION".equals(type) && cfg.containsKey("interactionType")
                    && !(cfg.get("interactionType") instanceof String)) field = "interactionType";
            if ("TOOL".equals(type) || "PAGE_ACTION".equals(type)) {
                if (cfg.containsKey("inputMapping") && !(cfg.get("inputMapping") instanceof Map<?, ?>)) field = "inputMapping";
                if (cfg.containsKey("args") && !(cfg.get("args") instanceof Map<?, ?>)) field = "args";
            }
            if (field != null && !cfg.containsKey(field)) field = null;
            if (field == null) field = ReachGraph.invalidNodeField(type, cfg);
            if (field == null) {
                switch (type) {
                    case "LOOP" -> {
                        String mode = firstText(text(cfg.get("errorMode")), "TERMINATE").toUpperCase(Locale.ROOT);
                        if (!Set.of("SKIP", "KEEP", "TERMINATE").contains(mode)) field = "errorMode";
                    }
                    case "MCP_CALL" -> {
                        if (cfg.containsKey("inputMapping") && !(cfg.get("inputMapping") instanceof Map<?, ?>)) field = "inputMapping";
                    }
                    case "SUB_WORKFLOW" -> {
                        Object version = cfg.get("versionId");
                        if (!(cfg.get("workflowId") instanceof String id) || !hasText(id)) field = "workflowId";
                        else if (version != null && (!(version instanceof Long || version instanceof Integer)
                                || ((Number) version).longValue() <= 0)) field = "versionId";
                        else if (cfg.containsKey("inputs") && !(cfg.get("inputs") instanceof Map<?, ?>)) field = "inputs";
                    }
                }
            }
            if (field != null) {
                return new GraphRunResult(runId, false, "JVM_GRAPH_INVALID", null, Map.of(), List.of(),
                        "Node '" + node.getId() + "' uses unsupported config." + field);
            }
        }
        return null;
    }

    private static Object firstPresent(Object first, Object fallback) {
        return first != null ? first : fallback;
    }

    private static ReachGraphSpec.Edge resolveNextEdge(List<ReachGraphSpec.Edge> edges, String fromId, String route, boolean requireMatch) {
        if (edges == null || edges.isEmpty()) return null;
        List<ReachGraphSpec.Edge> outgoing = edges.stream()
                .filter(e -> e != null && fromId.equals(text(e.getFrom())) && hasText(e.getTo()))
                .sorted(Comparator.comparingInt(e -> e.getPriority() == null ? Integer.MAX_VALUE : e.getPriority()))
                .toList();
        if (hasText(route)) {
            for (ReachGraphSpec.Edge e : outgoing) {
                String cond = text(e.getCondition());
                if (cond == null) continue;
                String expected = cond.regionMatches(true, 0, "route:", 0, 6) ? cond.substring(6).trim() : cond;
                if (route.equalsIgnoreCase(expected)) {
                    return e;
                }
            }
            if (requireMatch || Set.of("reject", "rejected", "deny", "timeout", "cancel")
                    .contains(route.trim().toLowerCase(Locale.ROOT))) {
                return null;
            }
        }
        for (ReachGraphSpec.Edge e : outgoing) {
            String cond = text(e.getCondition());
            if (!hasText(cond) || "always".equalsIgnoreCase(cond) || "success".equalsIgnoreCase(cond)) {
                return e;
            }
        }
        return null;
    }

    private static boolean matchesCondition(Object actual, String op, Object expected) {
        String a = actual == null ? "" : String.valueOf(actual).trim();
        String e = expected == null ? "" : String.valueOf(expected).trim();
        return switch (op) {
            case "equals", "eq", "==" -> a.equals(e);
            case "not_equals", "ne", "!=" -> !a.equals(e);
            case "contains" -> actual instanceof Collection<?> col ? col.contains(expected) : a.contains(e);
            case "not_contains" -> actual instanceof Collection<?> col ? !col.contains(expected) : !a.contains(e);
            case "starts_with" -> a.startsWith(e);
            case "ends_with" -> a.endsWith(e);
            case "empty", "is_empty" -> isEmptyValue(actual);
            case "not_empty", "is_not_empty" -> !isEmptyValue(actual);
            case "exists", "not_null" -> actual != null;
            case "not_exists", "is_null" -> actual == null;
            case "is_true" -> Boolean.TRUE.equals(actual) || "true".equalsIgnoreCase(a);
            case "is_false" -> Boolean.FALSE.equals(actual) || "false".equalsIgnoreCase(a);
            case "in" -> matchesIn(a, expected);
            case "not_in" -> !matchesIn(a, expected);
            case "gt", ">" -> toDouble(actual, Double.NaN) > toDouble(expected, Double.NaN);
            case "gte", ">=" -> toDouble(actual, Double.NaN) >= toDouble(expected, Double.NaN);
            case "lt", "<" -> toDouble(actual, Double.NaN) < toDouble(expected, Double.NaN);
            case "lte", "<=" -> toDouble(actual, Double.NaN) <= toDouble(expected, Double.NaN);
            default -> false;
        };
    }

    private static boolean matchesIn(String actual, Object expected) {
        if (expected instanceof Collection<?> col) {
            for (Object item : col) {
                if (actual.equals(item == null ? "" : String.valueOf(item).trim())) return true;
            }
            return false;
        }
        if (expected != null) {
            for (String token : String.valueOf(expected).split(",")) {
                if (actual.equals(token.trim())) return true;
            }
        }
        return false;
    }

    private static String render(String template, Map<String, Object> context) {
        if (template == null) return "";
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String expr = m.group(1).trim();
            int pipeIdx = expr.indexOf('|');
            String pathPart = (pipeIdx >= 0 ? expr.substring(0, pipeIdx) : expr).trim();
            Object val = resolvePath(pathPart, context);
            m.appendReplacement(sb, Matcher.quoteReplacement(val == null ? "" : String.valueOf(val)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static Object resolvePath(String expr, Map<String, Object> context) {
        if (!hasText(expr)) return null;
        String clean = expr.trim().replaceAll("\\[(\\d+)]", ".$1");
        if (clean.startsWith("{{") && clean.endsWith("}}")) {
            clean = clean.substring(2, clean.length() - 2).trim();
        }
        Object current = context;
        for (String seg : clean.split("\\.")) {
            if (seg.isEmpty()) continue;
            if (current instanceof Map<?, ?> map) {
                current = map.get(seg);
            } else if (current instanceof List<?> list && seg.matches("\\d+")) {
                int idx = Integer.parseInt(seg);
                current = idx >= 0 && idx < list.size() ? list.get(idx) : null;
            } else {
                return null;
            }
            if (current == null) return null;
        }
        return current;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> deepCopyMap(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (source == null) return copy;
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            Object val = entry.getValue();
            if (val instanceof Map<?, ?> nestedMap) {
                Map<String, Object> sub = new LinkedHashMap<>();
                nestedMap.forEach((k, v) -> sub.put(String.valueOf(k), v));
                copy.put(entry.getKey(), deepCopyMap(sub));
            } else if (val instanceof List<?> nestedList) {
                copy.put(entry.getKey(), new ArrayList<>(nestedList));
            } else {
                copy.put(entry.getKey(), val);
            }
        }
        return copy;
    }

    private static Map<String, Object> immutableMap(Map<String, Object> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> varMap(Map<String, Object> context) {
        return (Map<String, Object>) context.computeIfAbsent("var", k -> new LinkedHashMap<String, Object>());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> conversationMap(Map<String, Object> context) {
        return (Map<String, Object>) context.computeIfAbsent("conversation", k -> new LinkedHashMap<String, Object>());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> paramsMap(Map<String, Object> context) {
        return (Map<String, Object>) context.computeIfAbsent("params", k -> new LinkedHashMap<String, Object>());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nodeOutputs(Map<String, Object> context) {
        return (Map<String, Object>) context.computeIfAbsent("nodeOutput", k -> new LinkedHashMap<String, Object>());
    }

    private static int intValue(Object raw, int fallback) {
        if (raw instanceof Number n) return n.intValue();
        if (raw != null) {
            try {
                return Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static double toDouble(Object raw, double fallback) {
        if (raw instanceof Number n) return n.doubleValue();
        if (raw == null) return fallback;
        try {
            return Double.parseDouble(String.valueOf(raw).trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static boolean hasText(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static String text(Object val) {
        if (val == null) return null;
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstText(String... vals) {
        for (String v : vals) {
            if (hasText(v)) return v.trim();
        }
        return "";
    }
}

package com.enterprise.ai.reach.jvm;

import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;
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
        Object retrieve(String knowledgeBaseId, String query, int topK) throws Exception;
    }

    public record GraphRunResult(UUID runId,
                                 boolean success,
                                 String code,
                                 String answer,
                                 Map<String, Object> nodeOutputs,
                                 List<String> visitedNodeIds,
                                 String errorMessage) {
    }

    public static final class Builder {
        private final Map<String, ReadOnlyToolHandler> readOnlyTools = new LinkedHashMap<>();
        private LlmBridge llmBridge;
        private KnowledgeBridge knowledgeBridge;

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

        public Builder knowledgeBridge(KnowledgeBridge knowledgeBridge) {
            this.knowledgeBridge = knowledgeBridge;
            return this;
        }

        public ReachJvmGraphRunner build() {
            return new ReachJvmGraphRunner(Map.copyOf(readOnlyTools), llmBridge, knowledgeBridge);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    private final Map<String, ReadOnlyToolHandler> readOnlyTools;
    private final LlmBridge llmBridge;
    private final KnowledgeBridge knowledgeBridge;

    private ReachJvmGraphRunner(Map<String, ReadOnlyToolHandler> readOnlyTools,
                                LlmBridge llmBridge,
                                KnowledgeBridge knowledgeBridge) {
        this.readOnlyTools = readOnlyTools;
        this.llmBridge = llmBridge;
        this.knowledgeBridge = knowledgeBridge;
    }

    public GraphRunResult run(ReachAgentGraph definition, Map<String, Object> params) {
        Objects.requireNonNull(definition, "definition");
        return run(definition.getGraphSpec(), params);
    }

    @SuppressWarnings("unchecked")
    public GraphRunResult run(ReachGraphSpec spec, Map<String, Object> params) {
        UUID runId = UUID.randomUUID();
        if (spec == null || spec.getNodes() == null || spec.getNodes().isEmpty() || !hasText(spec.getEntryNodeId())) {
            return new GraphRunResult(runId, false, "JVM_GRAPH_INVALID", null, Map.of(), List.of(),
                    "GraphSpec requires nodes and entryNodeId");
        }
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
                visited);

        Map<String, Object> finalOutputs = immutableMap(nodeOutputs(context));
        List<String> finalVisited = List.copyOf(visited);
        if (!res.success) {
            return new GraphRunResult(runId, false, res.code, null, finalOutputs, finalVisited, res.errorMessage);
        }
        return new GraphRunResult(runId, true, "JVM_GRAPH_EXECUTED", res.answer, finalOutputs, finalVisited, null);
    }

    private record SubpathResult(boolean success, String code, String answer, Object output, String errorMessage) {
        static SubpathResult ok(String answer, Object output) {
            return new SubpathResult(true, "JVM_GRAPH_EXECUTED", answer, output, null);
        }

        static SubpathResult fail(String code, String errorMessage) {
            return new SubpathResult(false, code, null, null, errorMessage);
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
        String currentId = startNodeId;
        String lastAnswer = "";
        Object lastNodeOutput = null;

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
            if (PLATFORM_ONLY_TYPES.contains(type)) {
                return SubpathResult.fail("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED",
                        "Node '" + node.getId() + "' (" + type + ") requires platform execution governance");
            }
            visited.add(node.getId());
            Map<String, Object> rawCfg = node.getConfig() == null ? Map.of() : node.getConfig();
            String route = null;
            String forcedNextId = null;
            Object output;
            boolean stopAfterAnswer = false;

            try {
                switch (type) {
                    case "USER_INPUT" -> output = execUserInput(mergedConfig(rawCfg, "userInputConfig"), context);
                    case "VARIABLE_ASSIGN" -> output = execVariableAssign(rawCfg, context);
                    case "VARIABLE_AGGREGATOR" -> output = execVariableAggregator(mergedConfig(rawCfg, "aggregateConfig"), context);
                    case "IF_ELSE" -> {
                        route = execIfElse(mergedConfig(rawCfg, "conditionConfig"), context);
                        output = Map.of("route", route);
                    }
                    case "TEMPLATE" -> {
                        String tpl = firstText(text(rawCfg.get("template")), text(rawCfg.get("content")));
                        output = render(tpl, context);
                    }
                    case "ANSWER" -> {
                        Map<String, Object> ansCfg = mergedConfig(rawCfg, "answerConfig");
                        String tpl = firstText(text(ansCfg.get("template")), text(ansCfg.get("answer")), text(ansCfg.get("content")));
                        output = hasText(tpl) ? render(tpl, context) : firstText(text(context.get("input")), "");
                        lastAnswer = String.valueOf(output);
                        stopAfterAnswer = !Boolean.TRUE.equals(ansCfg.get("continueAfterAnswer"));
                    }
                    case "LIST_OPERATOR" -> output = execListOperator(mergedConfig(rawCfg, "listConfig"), context);
                    case "CODE" -> {
                        Map<String, Object> codeCfg = mergedConfig(rawCfg, "codeConfig");
                        String rawLang = text(codeCfg.get("language"));
                        String lang = hasText(rawLang)
                                ? rawLang.toLowerCase(Locale.ROOT)
                                : (hasText(text(codeCfg.get("code"))) ? "javascript" : "expression");
                        if (!"expression".equals(lang)) {
                            return SubpathResult.fail("JVM_GRAPH_PLATFORM_SANDBOX_REQUIRED",
                                    "CODE node '" + node.getId() + "' (" + lang + ") requires platform sandbox execution");
                        }
                        output = execCodeExpression(codeCfg, context);
                    }
                    case "DOCUMENT_EXTRACT" -> {
                        Map<String, Object> docCfg = mergedConfig(rawCfg, "documentExtractConfig");
                        String srcExpr = firstText(text(docCfg.get("sourceExpression")), text(docCfg.get("source")), "lastOutput");
                        Object rawDoc = resolveInputValue(srcExpr, context);
                        if (isPlatformFileRef(rawDoc)) {
                            return SubpathResult.fail("JVM_GRAPH_PLATFORM_GOVERNANCE_REQUIRED",
                                    "DOCUMENT_EXTRACT node '" + node.getId() + "' references a platform-managed file");
                        }
                        output = execDocumentExtract(docCfg, rawDoc);
                    }
                    case "PARAMETER_EXTRACT" -> {
                        Map<String, Object> paramCfg = mergedConfig(rawCfg, "parameterConfig");
                        String mode = firstText(text(paramCfg.get("extractMode")), text(paramCfg.get("mode")), "expression")
                                .toLowerCase(Locale.ROOT);
                        if ("llm".equals(mode)) {
                            if (llmBridge == null) {
                                return SubpathResult.fail("JVM_GRAPH_LLM_BRIDGE_REQUIRED",
                                        "PARAMETER_EXTRACT node '" + node.getId() + "' (llm) requires a local LlmBridge or platform execution");
                            }
                            String modelId = text(paramCfg.get("modelInstanceId"));
                            String sysPrompt = render(text(paramCfg.get("systemPrompt")), context);
                            String userPrompt = render(firstText(text(paramCfg.get("userPrompt")),
                                    "{{" + firstText(text(paramCfg.get("inputExpression")), "input") + "}}"), context);
                            String rawJson = llmBridge.generate(modelId, sysPrompt, userPrompt, deepCopyMap(context));
                            output = parseJsonObjectOrRaw(rawJson);
                        } else {
                            output = execParameterExtract(paramCfg, context);
                        }
                    }
                    case "INTENT_CLASSIFIER" -> {
                        Map<String, Object> clsCfg = mergedConfig(rawCfg, "classifierConfig");
                        String strategy = firstText(text(clsCfg.get("strategy")), "KEYWORD").toUpperCase(Locale.ROOT);
                        if ("LLM".equals(strategy) && llmBridge == null) {
                            return SubpathResult.fail("JVM_GRAPH_LLM_BRIDGE_REQUIRED",
                                    "INTENT_CLASSIFIER node '" + node.getId() + "' (LLM) requires a local LlmBridge or platform execution");
                        }
                        IntentOutcome intent = execIntentClassifier(clsCfg, strategy, context);
                        route = intent.route();
                        output = intent.output();
                    }
                    case "LOOP" -> {
                        SubpathResult loopRes = execLoop(runId, spec, byId, globalExits, node,
                                mergedConfig(rawCfg, "loopConfig"), context, visited);
                        if (!loopRes.success) {
                            return loopRes;
                        }
                        output = loopRes.output;
                    }
                    case "PARALLEL" -> {
                        ParallelOutcome parOutcome = execParallel(runId, spec, byId, globalExits, node,
                                mergedConfig(rawCfg, "parallelConfig"), context, visited);
                        if (!parOutcome.result().success) {
                            return parOutcome.result();
                        }
                        output = parOutcome.result().output;
                        forcedNextId = parOutcome.joinNodeId();
                    }
                    case "TOOL" -> output = execReadOnlyTool(node, mergedConfig(rawCfg, "toolConfig"), context);
                    case "LLM" -> {
                        if (llmBridge == null) {
                            return SubpathResult.fail("JVM_GRAPH_LLM_BRIDGE_REQUIRED",
                                    "LLM node '" + node.getId() + "' requires a local LlmBridge or platform execution");
                        }
                        Map<String, Object> llmCfg = mergedConfig(rawCfg, "llmConfig");
                        String modelId = text(llmCfg.get("modelInstanceId"));
                        String sysPrompt = render(text(llmCfg.get("systemPrompt")), context);
                        String userPrompt = render(text(llmCfg.get("userPrompt")), context);
                        output = llmBridge.generate(modelId, sysPrompt, userPrompt, deepCopyMap(context));
                    }
                    case "KNOWLEDGE_RETRIEVAL" -> {
                        if (knowledgeBridge == null) {
                            return SubpathResult.fail("JVM_GRAPH_KNOWLEDGE_BRIDGE_REQUIRED",
                                    "KNOWLEDGE_RETRIEVAL node '" + node.getId() + "' requires a local KnowledgeBridge or platform execution");
                        }
                        Map<String, Object> kbCfg = mergedConfig(rawCfg, "knowledgeConfig");
                        List<String> kbCodes = resolveKnowledgeBaseCodes(kbCfg);
                        String rawQuery = firstText(text(kbCfg.get("query")), "{{ input }}");
                        String query = resolveInputString(rawQuery, context);
                        int topK = kbCfg.get("topK") instanceof Number n ? n.intValue() : 5;
                        if (kbCodes.size() <= 1) {
                            String kbId = kbCodes.isEmpty() ? "" : kbCodes.get(0);
                            output = knowledgeBridge.retrieve(kbId, query, topK);
                        } else {
                            List<Object> combined = new ArrayList<>();
                            boolean allCollections = true;
                            List<Object> perKb = new ArrayList<>(kbCodes.size());
                            for (String code : kbCodes) {
                                Object part = knowledgeBridge.retrieve(code, query, topK);
                                perKb.add(part);
                                if (!(part instanceof Collection<?>)) {
                                    allCollections = false;
                                }
                            }
                            if (allCollections) {
                                for (Object part : perKb) {
                                    combined.addAll((Collection<?>) part);
                                }
                                output = combined;
                            } else {
                                output = perKb;
                            }
                        }
                        if ("REQUIRED".equalsIgnoreCase(text(kbCfg.get("evidencePolicy")))) {
                            route = isEmptyValue(output) ? "no_evidence" : "evidence";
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
            String alias = text(rawCfg.get("outputAlias"));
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
                return SubpathResult.ok(lastAnswer, lastNodeOutput);
            }
            currentId = forcedNextId != null
                    ? forcedNextId
                    : resolveNextEdge(spec.getEdges(), node.getId(), route);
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
        Map<String, Object> vars = varMap(context);
        if (cfg.get("assignments") instanceof Map<?, ?> assigns) {
            for (Map.Entry<?, ?> entry : assigns.entrySet()) {
                if (entry.getKey() == null) continue;
                String rawTarget = String.valueOf(entry.getKey()).trim();
                Object val = resolveAssignedValue(entry.getValue(), context);
                writeTargetVariable(context, rawTarget, val);
            }
        }
        if (cfg.get("operations") instanceof List<?> ops) {
            for (Object item : ops) {
                if (!(item instanceof Map<?, ?> op)) continue;
                String rawTarget = text(op.get("target"));
                String operator = firstText(text(op.get("operator")), "set").toLowerCase(Locale.ROOT);
                if (!hasText(rawTarget)) continue;
                Object curObj = readTargetVariable(context, rawTarget);
                Object rawVal = "clear".equals(operator) ? null : resolveAssignedValue(op.get("value"), context);
                switch (operator) {
                    case "clear" -> clearTargetVariable(context, rawTarget, curObj);
                    case "append" -> {
                        List<Object> list = curObj instanceof Collection<?> existing
                                ? new ArrayList<>(existing) : new ArrayList<>();
                        list.add(rawVal);
                        writeTargetVariable(context, rawTarget, list);
                    }
                    case "extend" -> {
                        List<Object> list = curObj instanceof Collection<?> existing
                                ? new ArrayList<>(existing) : new ArrayList<>();
                        if (rawVal instanceof Collection<?> additions) {
                            list.addAll(additions);
                        } else if (rawVal != null) {
                            list.add(rawVal);
                        }
                        writeTargetVariable(context, rawTarget, list);
                    }
                    case "increment", "add", "decrement", "subtract", "multiply", "divide" -> {
                        double cur = toDouble(curObj, 0.0);
                        double delta = toDouble(rawVal, ("increment".equals(operator) || "decrement".equals(operator)
                                || "add".equals(operator) || "subtract".equals(operator)) ? 1.0 : 0.0);
                        double next = switch (operator) {
                            case "increment", "add" -> cur + delta;
                            case "decrement", "subtract" -> cur - delta;
                            case "multiply" -> cur * delta;
                            case "divide" -> {
                                if (Double.compare(delta, 0.0) == 0) {
                                    throw new IllegalArgumentException("Division by zero in VARIABLE_ASSIGN");
                                }
                                yield cur / delta;
                            }
                            default -> cur;
                        };
                        Object numOut;
                        if (!"divide".equals(operator) && Double.isFinite(next) && next == Math.rint(next)) {
                            numOut = Long.valueOf((long) next);
                        } else {
                            numOut = Double.valueOf(next);
                        }
                        writeTargetVariable(context, rawTarget, numOut);
                    }
                    default -> writeTargetVariable(context, rawTarget, rawVal);
                }
            }
        }
        return immutableMap(vars);
    }

    private Object execVariableAggregator(Map<String, Object> cfg, Map<String, Object> context) {
        String mode = firstText(text(cfg.get("aggregateMode")), text(cfg.get("mode")), "object").toLowerCase(Locale.ROOT);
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
            mergeScopedContext(context, deepCopyMap(context), loopContext, Set.of(itemAlias, indexAlias));
            varMap(context).put(outputAlias, collected);
            return SubpathResult.ok(String.valueOf(collected.size()), collected);
        }

        String collectionExpr = firstText(text(cfg.get("collection")), text(cfg.get("itemExpression")));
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
                    errEntry.put("message", bodyRes.errorMessage);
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
                    .filter(e -> e != null && nodeId.equals(text(e.getFrom())) && hasText(e.getTo()))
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
        SubpathResult firstFailure = null;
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
                mergeScopedContext(context, baseline, branchCtx, Set.of());
            } else {
                if (DETERMINISTIC_STOP_CODES.contains(branchRes.code)) {
                    return new ParallelOutcome(branchRes, joinNodeId);
                }
                summary.put("status", "FAILED");
                summary.put("code", branchRes.code);
                summary.put("message", branchRes.errorMessage);
                summary.put("output", null);
                if (firstFailure == null) {
                    firstFailure = branchRes;
                }
                if ("FAIL_FAST".equals(failureMode)) {
                    return new ParallelOutcome(branchRes, joinNodeId);
                }
            }
            branchSummaries.add(summary);
        }

        if (firstFailure != null && "FAIL_FAST".equals(failureMode)) {
            return new ParallelOutcome(firstFailure, joinNodeId);
        }
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("branches", branchSummaries);
        structured.put("succeeded", succeeded);
        structured.put("failed", entries.size() - succeeded);
        return new ParallelOutcome(SubpathResult.ok(succeeded + "/" + entries.size(), structured), joinNodeId);
    }

    private String execIfElse(Map<String, Object> cfg, Map<String, Object> context) {
        String defaultRoute = firstText(text(cfg.get("defaultRoute")), "else");
        Object groupsRaw = cfg.get("conditionGroups") != null ? cfg.get("conditionGroups") : cfg.get("groups");
        if (groupsRaw instanceof List<?> groups) {
            for (Object item : groups) {
                if (!(item instanceof Map<?, ?> group)) continue;
                String groupId = firstText(text(group.get("id")), "true");
                String logic = firstText(text(group.get("logic")), "AND").toUpperCase(Locale.ROOT);
                if (!(group.get("conditions") instanceof List<?> conds) || conds.isEmpty()) continue;
                if (evalConditionList(conds, logic, context, false)) {
                    return groupId;
                }
            }
            return defaultRoute;
        }
        if (cfg.get("conditions") instanceof List<?> conditions) {
            for (Object item : conditions) {
                if (!(item instanceof Map<?, ?> cond)) continue;
                if (evalSingleCondition(cond, context, false)) {
                    return firstText(text(cond.get("route")), "true");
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
        String qn = node.getRef() == null
                ? firstText(text(cfg.get("qualifiedName")), text(cfg.get("ref")))
                : firstText(node.getRef().getQualifiedName(), node.getRef().getName(), text(cfg.get("qualifiedName")));
        String shortName = node.getRef() == null ? null : node.getRef().getName();
        ReadOnlyToolHandler handler = hasText(qn) ? readOnlyTools.get(qn) : null;
        if (handler == null && hasText(shortName)) {
            handler = readOnlyTools.get(shortName);
        }
        if (handler == null) {
            throw new IllegalArgumentException("Unbound or non-read-only TOOL '" + firstText(qn, node.getId())
                    + "' requires explicit local readOnlyTool binding or platform execution");
        }
        Map<String, Object> resolvedArgs = new LinkedHashMap<>();
        if (node.getInputs() != null) {
            for (ReachGraphSpec.Port port : node.getInputs()) {
                if (port == null || !hasText(port.getName())) continue;
                String src = text(port.getSource());
                if (hasText(src)) {
                    Object val = src.contains("{{") ? render(src, context) : resolvePath(src, context);
                    resolvedArgs.put(port.getName().trim(), val != null ? val : render(src, context));
                }
            }
        }
        for (String mapKey : List.of("inputMapping", "arguments", "args")) {
            if (cfg.get(mapKey) instanceof Map<?, ?> args) {
                for (Map.Entry<?, ?> entry : args.entrySet()) {
                    if (entry.getKey() == null) continue;
                    Object val = entry.getValue() instanceof String s
                            ? (s.contains("{{") ? render(s, context) : firstPresent(resolvePath(s, context), s))
                            : entry.getValue();
                    resolvedArgs.put(String.valueOf(entry.getKey()), val);
                }
            }
        }
        return handler.invoke(resolvedArgs);
    }

    private static List<String> resolveKnowledgeBaseCodes(Map<String, Object> cfg) {
        List<String> codes = new ArrayList<>();
        if (cfg.get("knowledgeBaseCodes") instanceof Collection<?> rawCodes) {
            for (Object item : rawCodes) {
                String code = text(item);
                if (hasText(code) && !codes.contains(code)) {
                    codes.add(code);
                }
            }
        }
        if (codes.isEmpty()) {
            String legacy = firstText(
                    text(cfg.get("knowledgeBaseCode")),
                    text(cfg.get("knowledgeBaseGroupId")),
                    text(cfg.get("knowledgeBaseId")));
            if (hasText(legacy)) {
                codes.add(legacy);
            }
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
                Map<String, Object> lc = mergedConfig(n.getConfig() == null ? Map.of() : n.getConfig(), "loopConfig");
                String entry = text(lc.get("bodyEntry"));
                String exit = firstText(text(lc.get("bodyExit")), entry);
                loopBodies.addAll(collectBodyNodeIds(lc, entry, exit));
            }
        }
        Map<String, List<String>> adj = new LinkedHashMap<>();
        if (edges != null) {
            for (ReachGraphSpec.Edge edge : edges) {
                if (edge == null) continue;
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
    private static void mergeScopedContext(Map<String, Object> target,
                                           Map<String, Object> baseline,
                                           Map<String, Object> branch,
                                           Set<String> ignoredVarKeys) {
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
                if (baseSub.containsKey(name) && Objects.equals(baseSub.get(name), v)) {
                    return;
                }
                targetSub.put(name, v);
            });
        }
        for (Map.Entry<String, Object> entry : branch.entrySet()) {
            String key = entry.getKey();
            if (key == null || PATH_LOCAL_KEYS.contains(key) || ignoredVarKeys.contains(key)
                    || "nodeOutput".equals(key) || "var".equals(key) || "conversation".equals(key)
                    || "params".equals(key) || "env".equals(key)) {
                continue;
            }
            if (!Objects.equals(baseline.get(key), entry.getValue())) {
                target.put(key, entry.getValue());
            }
        }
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

    private static Object readTargetVariable(Map<String, Object> context, String rawTarget) {
        if (rawTarget.startsWith("conversation.")) {
            return conversationMap(context).get(rawTarget.substring("conversation.".length()));
        }
        String key = rawTarget.startsWith("var.") ? rawTarget.substring(4) : rawTarget;
        return varMap(context).get(key);
    }

    private static void writeTargetVariable(Map<String, Object> context, String rawTarget, Object value) {
        if (rawTarget.startsWith("conversation.")) {
            conversationMap(context).put(rawTarget.substring("conversation.".length()), value);
            return;
        }
        String key = rawTarget.startsWith("var.") ? rawTarget.substring(4) : rawTarget;
        varMap(context).put(key, value);
    }

    private static void clearTargetVariable(Map<String, Object> context, String rawTarget, Object current) {
        Object cleared = null;
        if (current instanceof List<?>) cleared = new ArrayList<>();
        else if (current instanceof Map<?, ?>) cleared = new LinkedHashMap<>();
        else if (current instanceof CharSequence) cleared = "";
        if (cleared == null) {
            if (rawTarget.startsWith("conversation.")) {
                conversationMap(context).remove(rawTarget.substring("conversation.".length()));
            } else {
                String key = rawTarget.startsWith("var.") ? rawTarget.substring(4) : rawTarget;
                varMap(context).remove(key);
            }
        } else {
            writeTargetVariable(context, rawTarget, cleared);
        }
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

    private static Map<String, Object> mergedConfig(Map<String, Object> raw, String nestedKey) {
        if (raw == null || raw.isEmpty()) return Map.of();
        if (!(raw.get(nestedKey) instanceof Map<?, ?> nested) || nested.isEmpty()) {
            return raw;
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        nested.forEach((k, v) -> {
            if (k != null) merged.put(String.valueOf(k), v);
        });
        raw.forEach((k, v) -> {
            if (!nestedKey.equals(k) && v != null) merged.put(k, v);
        });
        return merged;
    }

    private static Object firstPresent(Object first, Object fallback) {
        return first != null ? first : fallback;
    }

    private static String resolveNextEdge(List<ReachGraphSpec.Edge> edges, String fromId, String route) {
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
                    return e.getTo().trim();
                }
            }
        }
        for (ReachGraphSpec.Edge e : outgoing) {
            String cond = text(e.getCondition());
            if (!hasText(cond) || "always".equalsIgnoreCase(cond) || "success".equalsIgnoreCase(cond)) {
                return e.getTo().trim();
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
        if (clean.startsWith("${") && clean.endsWith("}")) {
            clean = clean.substring(2, clean.length() - 1).trim();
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

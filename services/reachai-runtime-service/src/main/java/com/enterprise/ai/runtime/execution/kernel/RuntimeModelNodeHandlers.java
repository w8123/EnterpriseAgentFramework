package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest.ChatMessage;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.prompt.RuntimePromptReferences;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Executes GraphSpec nodes whose business semantics are backed by the Model service. */
final class RuntimeModelNodeHandlers {

    private static final int MAX_PARAMETER_OPTIONS = 200;

    private final ObjectMapper objectMapper;
    private final RuntimeModelUsageTap models;
    private final RuntimeNodeValueResolver valueResolver;
    private final RuntimePromptReferences promptReferences;
    private final RuntimeLlmPromptAndSchemaSupport llmSupport;
    private RuntimeLlmToolLoopSupport toolLoopSupport;

    RuntimeModelNodeHandlers(ObjectMapper objectMapper,
                             RuntimeModelUsageTap models,
                             RuntimeNodeValueResolver valueResolver,
                             RuntimePromptReferences promptReferences) {
        this.promptReferences = promptReferences;
        this.objectMapper = objectMapper;
        this.models = models;
        this.valueResolver = valueResolver;
        this.llmSupport = new RuntimeLlmPromptAndSchemaSupport(objectMapper, valueResolver);
    }

    void setToolExecutor(RuntimeLlmToolLoopSupport.ToolExecutor toolExecutor) {
        this.toolLoopSupport = new RuntimeLlmToolLoopSupport(objectMapper, models, toolExecutor);
    }

    final RuntimeMediaOperation media = new RuntimeMediaOperation();

    void setWorkflowFileResolver(RuntimeWorkflowFileResolver resolver) {
        media.setResolver(resolver);
        this.llmSupport.setWorkflowFileResolver(resolver);
    }

    RuntimeGraphSpecExecutionResult executeIntentClassifier(GraphSpec.Node node,
                                                            RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        RuntimeGraphSpecExecutionCancellation cancel = execution.cancellation();
        Map<String, Object> config = mergedConfig(node, "classifierConfig");
        String strategy = normalizeClassifierStrategy(text(config.get("strategy")), config);
        List<ClassifierClass> classes = classifierClasses(
                firstPresent(config.get("classes"), config.get("categories")));
        if (classes.isEmpty()) {
            return failure("RUNTIME_GRAPH_CLASSIFIER_CLASSES_REQUIRED",
                    "INTENT_CLASSIFIER requires at least one class", node.getId(), "INTENT_CLASSIFIER");
        }

        String inputExpression = firstText(text(config.get("inputExpression")), text(config.get("input")), "input");
        String input = classifierInput(inputExpression, context);
        String defaultRoute = firstText(text(config.get("defaultRoute")), "else");
        ClassifierDecision decision = null;
        if (!"LLM".equals(strategy)) {
            decision = keywordDecision(input, classes);
        }
        if (decision == null && !"KEYWORD".equals(strategy)) {
            String modelInstanceId = resolveModelInstanceId(config, context);
            if (!StringUtils.hasText(modelInstanceId)) {
                return failure("RUNTIME_GRAPH_MODEL_REQUIRED",
                        "INTENT_CLASSIFIER " + strategy
                                + " strategy requires modelInstanceId on node config or request",
                        node.getId(), "INTENT_CLASSIFIER");
            }
            if (cancel.isCancelled()) {
                return cancelled(node.getId(), "INTENT_CLASSIFIER");
            }
            try {
                // Feign sync chat is cooperatively cancelled at node boundaries; an in-flight
                // socket cannot be hard-interrupted by the current client stack.
                decision = modelDecision(node, config, context, input, classes, defaultRoute, modelInstanceId);
                if (cancel.isCancelled()) {
                    return cancelled(node.getId(), "INTENT_CLASSIFIER");
                }
            } catch (Exception ex) {
                if (cancel.isCancelled()) {
                    return cancelled(node.getId(), "INTENT_CLASSIFIER");
                }
                return failure("RUNTIME_GRAPH_CLASSIFIER_FAILED",
                        "INTENT_CLASSIFIER model execution failed: " + ex.getMessage(),
                        node.getId(), "INTENT_CLASSIFIER");
            }
        }
        if (decision == null) {
            decision = new ClassifierDecision(defaultRoute, 0D, "default", null);
        }

        context.put("route", decision.route());
        context.put("lastRoute", decision.route());
        Map<String, Object> metadata = nodeMetadata(node, "INTENT_CLASSIFIER");
        metadata.put("route", decision.route());
        metadata.put("lastRoute", decision.route());
        metadata.put("strategy", strategy);
        metadata.put("matchedBy", decision.matchedBy());
        metadata.put("confidence", decision.confidence());
        metadata.put("inputExpression", inputExpression);
        if (StringUtils.hasText(decision.modelOutput())) {
            metadata.put("modelOutput", decision.modelOutput());
        }
        Map<String, Object> classifierStep = step("execute-node", node.getId());
        classifierStep.put("route", decision.route());
        classifierStep.put("strategy", strategy);
        return new RuntimeGraphSpecExecutionResult(
                true, "RUNTIME_GRAPH_EXECUTED", decision.route(), node.getId(), "INTENT_CLASSIFIER",
                List.of(classifierStep), metadata);
    }

    RuntimeGraphSpecExecutionResult executeParameterExtract(GraphSpec.Node node,
                                                            RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        RuntimeGraphSpecExecutionCancellation cancel = execution.cancellation();
        Map<String, Object> config = mergedConfig(node, "parameterConfig");
        String explicitMode = firstText(text(config.get("extractMode")), text(config.get("mode")));
        boolean inferredLlm = !StringUtils.hasText(explicitMode)
                && (StringUtils.hasText(text(config.get("modelInstanceId")))
                        || StringUtils.hasText(text(config.get("instruction"))));
        String mode = ("LLM".equalsIgnoreCase(explicitMode) || inferredLlm)
                ? "LLM" : "EXPRESSION";
        List<Map<String, Object>> fields = llmSupport.llmOutputSchemaFields(
                firstPresent(config.get("fields"), config.get("parameters")));
        if (fields.isEmpty()) {
            return failure("RUNTIME_GRAPH_PARAMETER_FIELDS_REQUIRED",
                    "PARAMETER_EXTRACT requires at least one target field",
                    node.getId(), "PARAMETER_EXTRACT");
        }
        for (Map<String, Object> field : fields) {
            String optionsFrom = text(field.get("optionsFrom"));
            if (StringUtils.hasText(optionsFrom)
                    && optionList(valueResolver.resolveContextValue(optionsFrom, context)) == null) {
                // A wrong list expression would otherwise reject every value and always look like "not found".
                return failure("RUNTIME_GRAPH_PARAMETER_OPTIONS_INVALID",
                        "PARAMETER_EXTRACT optionsFrom did not resolve to a list: " + text(field.get("name")),
                        node.getId(), "PARAMETER_EXTRACT");
            }
        }

        Map<String, Object> extracted;
        String modelOutput = null;
        if ("LLM".equals(mode)) {
            String modelInstanceId = resolveModelInstanceId(config, context);
            if (!StringUtils.hasText(modelInstanceId)) {
                return failure("RUNTIME_GRAPH_MODEL_REQUIRED",
                        "PARAMETER_EXTRACT LLM mode requires modelInstanceId on node config or Workflow/runtime context",
                        node.getId(), "PARAMETER_EXTRACT");
            }
            if (cancel.isCancelled()) {
                return cancelled(node.getId(), "PARAMETER_EXTRACT");
            }
            try {
                String inputExpression = firstText(text(config.get("inputExpression")), text(config.get("input")), "input");
                String input = classifierInput(inputExpression, context);
                String fieldCatalog = objectMapper.writeValueAsString(fields);
                String extraInstruction = text(config.get("instruction"));
                String defaultSystemPrompt = "Extract parameters from the user input according to this field catalog: " + fieldCatalog
                        + ". Return one JSON object only. Use only values the input states explicitly."
                        + " Never substitute the closest or most similar value: when the input names"
                        + " something that is not available, set that field to null."
                        + (StringUtils.hasText(extraInstruction) ? " Additional instructions: " + extraInstruction : "");
                String systemPrompt = firstText(
                        text(config.get("systemPrompt")),
                        defaultSystemPrompt)
                        + parameterOptionsPrompt(fields, context);
                String userPrompt = firstText(
                        valueResolver.renderTemplate(text(config.get("userPrompt")), context), input);
                ModelChatResult result = models.chat(context, ModelChatRequest.builder()
                        .modelInstanceId(modelInstanceId)
                        .messages(List.of(
                                ChatMessage.builder().role("system").content(systemPrompt).build(),
                                ChatMessage.builder().role("user").content(userPrompt).build()))
                        .options(mapValue(firstPresent(config.get("modelParams"), config.get("options"))))
                        .build());
                if (cancel.isCancelled()) {
                    return cancelled(node.getId(), "PARAMETER_EXTRACT");
                }
                ModelChatData data = result == null ? null : result.getData();
                modelOutput = data == null ? null : text(data.getContent());
                if (!StringUtils.hasText(modelOutput)) {
                    throw new IllegalStateException(
                            "model service returned empty parameter content for node " + node.getId());
                }
                extracted = normalizeExtractedFields(llmSupport.parseJsonObject(modelOutput), fields, context, false);
            } catch (IllegalArgumentException ex) {
                if (cancel.isCancelled()) {
                    return cancelled(node.getId(), "PARAMETER_EXTRACT");
                }
                return failure("RUNTIME_GRAPH_PARAMETER_REQUIRED",
                        ex.getMessage(), node.getId(), "PARAMETER_EXTRACT");
            } catch (Exception ex) {
                if (cancel.isCancelled()) {
                    return cancelled(node.getId(), "PARAMETER_EXTRACT");
                }
                return failure("RUNTIME_GRAPH_PARAMETER_EXTRACT_FAILED",
                        "PARAMETER_EXTRACT model execution failed: " + ex.getMessage(),
                        node.getId(), "PARAMETER_EXTRACT");
            }
        } else {
            try {
                extracted = normalizeExtractedFields(Map.of(), fields, context, true);
            } catch (IllegalArgumentException ex) {
                return failure("RUNTIME_GRAPH_PARAMETER_REQUIRED",
                        ex.getMessage(), node.getId(), "PARAMETER_EXTRACT");
            }
        }

        // Publish fields into the live context so later templates retain access after lastOutput changes.
        extracted.forEach(context::put);
        String answer;
        try {
            answer = objectMapper.writeValueAsString(extracted);
        } catch (Exception ex) {
            return failure("RUNTIME_GRAPH_PARAMETER_EXTRACT_FAILED",
                    "PARAMETER_EXTRACT output serialization failed: " + ex.getMessage(),
                    node.getId(), "PARAMETER_EXTRACT");
        }
        Map<String, Object> metadata = nodeMetadata(node, "PARAMETER_EXTRACT");
        metadata.put("mode", mode);
        metadata.put("structuredOutput", extracted);
        if (StringUtils.hasText(modelOutput)) {
            metadata.put("modelOutput", modelOutput);
        }
        return success(node, "PARAMETER_EXTRACT", answer, metadata);
    }

    RuntimeGraphSpecExecutionResult executeLlm(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        RuntimeGraphSpecExecutionCancellation cancel = execution.cancellation();
        Map<String, Object> config;
        try {
            var identity = RuntimeTrustedExecutionContexts.identity(context);
            config = promptReferences.llm(identity.projectTrusted() ? identity.projectId() : null,
                    mergedConfig(node, "llmConfig"));
        } catch (IllegalArgumentException ex) {
            return failure("RUNTIME_GRAPH_PROMPT_REFERENCE_INVALID", ex.getMessage(), node.getId(), "LLM");
        }
        String modelInstanceId = resolveModelInstanceId(config, context);
        if (!StringUtils.hasText(modelInstanceId)) {
            return failure("RUNTIME_GRAPH_MODEL_REQUIRED",
                    "LLM node requires modelInstanceId on node config or request", node.getId(), "LLM");
        }
        if (cancel.isCancelled()) {
            return cancelled(node.getId(), "LLM");
        }
        if (StringUtils.hasText(text(config.get("modelOperation")))) {
            return media.execute(node, execution, config, valueResolver);
        }
        boolean jsonFormat = "json".equalsIgnoreCase(text(config.get("outputFormat")));
        boolean structuredRequested = Boolean.TRUE.equals(config.get("structuredOutput"))
                || "true".equalsIgnoreCase(text(config.get("structuredOutput")))
                || jsonFormat;
        List<Map<String, Object>> outputSchema = llmSupport.llmOutputSchemaFields(config.get("outputSchema"));
        boolean strictJsonSchema = !Boolean.FALSE.equals(config.get("strictJsonSchema"))
                && !"false".equalsIgnoreCase(text(config.get("strictJsonSchema")));

        List<String> appliedContextVariables = new ArrayList<>();
        List<ChatMessage> messages = llmSupport.buildLlmMessages(
                config, context, structuredRequested, outputSchema, strictJsonSchema, appliedContextVariables);
        int visionImageCount = llmSupport.attachVisionInputs(config, context, messages);
        Map<String, Object> options = llmSupport.buildLlmOptions(
                mapValue(firstPresent(config.get("modelParams"), config.get("options"))),
                structuredRequested, outputSchema, strictJsonSchema);

        ModelChatRequest modelRequest = ModelChatRequest.builder()
                .modelInstanceId(modelInstanceId)
                .messages(messages)
                .options(options)
                .build();
        boolean publicUserOutput = llmSupport.isSafePublicUserOutputLlm(node, execution.graph(), config);
        boolean streamReasoning = Boolean.TRUE.equals(config.get("streamReasoning"))
                || "true".equalsIgnoreCase(text(config.get("streamReasoning")));
        RuntimeGraphSpecExecutionEventSink eventSink = execution.eventSink();
        boolean streamTokens = models.supportsStreaming();
        boolean[] sawDelta = new boolean[]{false};
        try {
            ModelChatData data;
            int streamedReasoningLength = 0;
            boolean emittedIncrementalDeltas = false;
            Map<String, Object> toolLoopTrace = null;
            if (RuntimeLlmToolLoopSupport.hasAgentTools(config) && toolLoopSupport != null) {
                var loopOutcome = toolLoopSupport.execute(node, config, context, execution, modelInstanceId,
                        messages, options, publicUserOutput, structuredRequested, streamReasoning);
                if (loopOutcome.cancelled()) return cancelled(node.getId(), "LLM");
                if (loopOutcome.errorCode() != null) return failure(loopOutcome.errorCode(), loopOutcome.errorMessage(), node.getId(), "LLM");
                data = loopOutcome.finalData();
                toolLoopTrace = loopOutcome.toolLoopTrace();
                emittedIncrementalDeltas = loopOutcome.emittedIncrementalDeltas();
                sawDelta[0] = emittedIncrementalDeltas;
                streamedReasoningLength = loopOutcome.streamedReasoningLength();
            } else if (streamTokens) {
                boolean emitStreamingDeltas = publicUserOutput && !structuredRequested && eventSink != null;
                RuntimeModelUsageTap.StreamedChatResult streamed = models.streamChatFull(
                        context,
                        modelRequest,
                        cancel,
                        chunk -> {
                            if (emitStreamingDeltas && chunk != null && !chunk.isEmpty() && !cancel.isCancelled()) {
                                Map<String, Object> deltaPayload = safeNodePayload(node, "LLM");
                                deltaPayload.put("publicUserOutput", true);
                                deltaPayload.put("streaming", true);
                                eventSink.onNodeDelta(node.getId(), "LLM", chunk, deltaPayload);
                                sawDelta[0] = true;
                            }
                        },
                        reasoningChunk -> {
                            if (streamReasoning && eventSink != null
                                    && reasoningChunk != null && !reasoningChunk.isEmpty() && !cancel.isCancelled()) {
                                eventSink.onNodeReasoningDelta(node.getId(), "LLM", reasoningChunk, safeNodePayload(node, "LLM"));
                            }
                        });
                if (cancel.isCancelled() || streamed == null) {
                    return cancelled(node.getId(), "LLM");
                }
                data = streamed.data();
                streamedReasoningLength = streamed.reasoningLength();
                emittedIncrementalDeltas = sawDelta[0];
            } else {
                ModelChatResult result = models.chat(context, modelRequest);
                if (cancel.isCancelled()) {
                    // Discard success after cancellation; never emit a public delta or success memory path.
                    return cancelled(node.getId(), "LLM");
                }
                if (result != null && result.getCode() != 0 && result.getCode() != 200 && result.getData() == null) {
                    return failure("RUNTIME_GRAPH_LLM_FAILED",
                            firstText(result.getMessage(), "Model service returned status " + result.getCode()),
                            node.getId(), "LLM",
                            RuntimeTransientFailureClassifier.isRetryableHttpStatus(result.getCode()));
                }
                data = result == null ? null : result.getData();
            }
            String answer = data == null ? null : text(data.getContent());
            if (!StringUtils.hasText(answer)) {
                return failure("RUNTIME_GRAPH_LLM_EMPTY",
                        "Model service returned empty content for LLM node: " + node.getId(),
                        node.getId(), "LLM");
            }
            Map<String, Object> metadata = llmSupport.modelMetadata(node, data);
            if (streamTokens) {
                metadata.put("streamed", true);
                if (streamedReasoningLength > 0) metadata.putIfAbsent("reasoningLength", streamedReasoningLength);
            }
            if (!appliedContextVariables.isEmpty()) metadata.put("contextVariablesApplied", List.copyOf(appliedContextVariables));
            if (visionImageCount > 0) metadata.put("visionImageCount", visionImageCount);
            if (toolLoopTrace != null) metadata.put("toolLoopTrace", toolLoopTrace);
            if (structuredRequested) {
                var repair = RuntimeLlmStructuredRepairSupport.validateOrRepair(
                        node, config, context, modelInstanceId, messages, options, answer,
                        outputSchema, strictJsonSchema, llmSupport, models, objectMapper, eventSink, cancel);
                if (repair.cancelled()) return cancelled(node.getId(), "LLM");
                if (repair.errorMessage() != null) {
                    return failure("RUNTIME_GRAPH_LLM_STRUCTURED_OUTPUT_INVALID",
                            "LLM structured output validation failed: " + repair.errorMessage(),
                            node.getId(), "LLM");
                }
                answer = repair.serializedJson();
                metadata.put("outputFormat", "json");
                metadata.put("structuredOutput", repair.structuredOutput());
                metadata.put("strictJsonSchema", strictJsonSchema);
                if (repair.repairAttempts() > 0) metadata.put("schemaRepairAttempts", repair.repairAttempts());
            }
            if (!emittedIncrementalDeltas && publicUserOutput && eventSink != null) {
                Map<String, Object> deltaPayload = safeNodePayload(node, "LLM");
                deltaPayload.put("publicUserOutput", true);
                eventSink.onNodeDelta(node.getId(), "LLM", answer, deltaPayload);
            }
            metadata.put("publicUserOutput", publicUserOutput);
            return success(node, "LLM", answer, metadata);
        } catch (Exception ex) {
            if (cancel.isCancelled()) {
                return cancelled(node.getId(), "LLM");
            }
            boolean retryable = !sawDelta[0] && RuntimeTransientFailureClassifier.isTransient(ex);
            return failure("RUNTIME_GRAPH_LLM_FAILED",
                    "LLM node execution failed: " + ex.getMessage(), node.getId(), "LLM", retryable);
        }
    }

    private Map<String, Object> normalizeExtractedFields(Map<String, Object> modelValues,
                                                         List<Map<String, Object>> fields,
                                                         Map<String, Object> context,
                                                         boolean expressionMode) {
        Map<String, Object> extracted = new LinkedHashMap<>();
        for (Map<String, Object> field : fields) {
            String name = text(field.get("name"));
            Object value;
            if (expressionMode) {
                String source = firstText(text(field.get("source")), name);
                value = valueResolver.resolveContextValue(source, context);
            } else {
                value = modelValues.get(name);
            }
            boolean required = Boolean.TRUE.equals(field.get("required"))
                    || "true".equalsIgnoreCase(text(field.get("required")));
            Object defaultValue = field.get("defaultValue");
            // Studio stores an unset optional default as ""; never turn an absent value into a supplied blank.
            if (value == null && field.containsKey("defaultValue")
                    && (required || !(defaultValue instanceof String string && string.isEmpty()))) value = defaultValue;
            value = convertParameterValue(value, text(field.get("type")));
            value = restrictToOptions(field, value, context);
            if (required && RuntimeLlmPromptAndSchemaSupport.isEmptyValue(value)) {
                throw new IllegalArgumentException("PARAMETER_EXTRACT required field is missing: " + name);
            }
            if (value != null) {
                extracted.put(name, value);
            }
        }
        return extracted;
    }

    /**
     * Fields with {@code optionsFrom} only accept a value present in that upstream list (matched on
     * {@code optionValueKey}, or the item itself for scalar lists). Anything else counts as not extracted,
     * so a model can never swap the user's "keyboard" for the nearest product it saw.
     */
    private Object restrictToOptions(Map<String, Object> field, Object value, Map<String, Object> context) {
        if (value == null || !StringUtils.hasText(text(field.get("optionsFrom")))) {
            return value;
        }
        List<Object> optionValues = parameterOptions(field, context).stream()
                .map(option -> option.get("value"))
                .toList();
        String candidate = String.valueOf(value).trim();
        for (Object option : optionValues) {
            if (option != null && String.valueOf(option).trim().equals(candidate)) {
                return value;
            }
        }
        return null;
    }

    private List<Map<String, Object>> parameterOptions(Map<String, Object> field, Map<String, Object> context) {
        Collection<?> items = optionList(valueResolver.resolveContextValue(text(field.get("optionsFrom")), context));
        if (items == null) {
            return List.of();
        }
        String valueKey = text(field.get("optionValueKey"));
        String labelKey = text(field.get("optionLabelKey"));
        List<Map<String, Object>> options = new ArrayList<>();
        for (Object item : items) {
            Object optionValue = item;
            Object label = null;
            if (item instanceof Map<?, ?> row) {
                optionValue = StringUtils.hasText(valueKey) ? row.get(valueKey) : null;
                label = StringUtils.hasText(labelKey) ? row.get(labelKey) : null;
            }
            if (optionValue == null || optionValue instanceof Map<?, ?> || optionValue instanceof Collection<?>) {
                continue;
            }
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("value", optionValue);
            if (label != null) {
                option.put("label", label);
            }
            options.add(option);
            if (options.size() >= MAX_PARAMETER_OPTIONS) {
                break;
            }
        }
        return options;
    }

    /**
     * Accepts a list, a page object ({@code list/records/rows/items}) or a business response wrapping either
     * under {@code data}, e.g. {@code {"code":0,"data":[...]}}. Returns null when no list is found.
     */
    private static Collection<?> optionList(Object raw) {
        for (int depth = 0; depth < 3 && raw instanceof Map<?, ?> wrapper; depth++) {
            raw = firstPresent(firstPresent(firstPresent(wrapper.get("list"), wrapper.get("records")),
                    firstPresent(wrapper.get("rows"), wrapper.get("items"))), wrapper.get("data"));
        }
        return raw instanceof Collection<?> items ? items : null;
    }

    private String parameterOptionsPrompt(List<Map<String, Object>> fields, Map<String, Object> context) {
        StringBuilder prompt = new StringBuilder();
        for (Map<String, Object> field : fields) {
            if (!StringUtils.hasText(text(field.get("optionsFrom")))) {
                continue;
            }
            List<Map<String, Object>> options = parameterOptions(field, context);
            try {
                prompt.append(" Field ").append(text(field.get("name")))
                        .append(" must be exactly one \"value\" from these options, or null when none of them is"
                                + " what the input asks for: ")
                        .append(objectMapper.writeValueAsString(options)).append('.');
            } catch (Exception ignored) {
                // Options are plain scalars; serialization failure only drops the hint, the value check still applies.
            }
        }
        return prompt.toString();
    }

    private Object convertParameterValue(Object value, String type) {
        if (value == null || !StringUtils.hasText(type)) return value;
        try {
            return switch (type.toLowerCase(Locale.ROOT)) {
                case "string" -> String.valueOf(value);
                case "integer" -> value instanceof Number number
                        ? number.intValue() : Integer.parseInt(String.valueOf(value).trim());
                case "number" -> value instanceof Number number
                        ? number.doubleValue() : Double.parseDouble(String.valueOf(value).trim());
                case "boolean" -> value instanceof Boolean bool
                        ? bool : Boolean.parseBoolean(String.valueOf(value).trim());
                default -> value;
            };
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException(
                    "PARAMETER_EXTRACT field type conversion failed for " + type + ": " + value);
        }
    }

    private ClassifierDecision keywordDecision(String input, List<ClassifierClass> classes) {
        String normalizedInput = input == null ? "" : input.trim().toLowerCase(Locale.ROOT);
        ClassifierDecision best = null;
        int bestScore = -1;
        boolean ambiguous = false;
        for (ClassifierClass candidate : classes) {
            for (String keyword : candidate.keywords()) {
                String normalizedKeyword = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
                if (!StringUtils.hasText(normalizedKeyword) || !normalizedInput.contains(normalizedKeyword)) {
                    continue;
                }
                int score = normalizedKeyword.length();
                if (score > bestScore) {
                    bestScore = score;
                    best = new ClassifierDecision(candidate.id(), 1D, "keyword:" + keyword, null);
                    ambiguous = false;
                } else if (score == bestScore && best != null && !candidate.id().equals(best.route())) {
                    ambiguous = true;
                }
            }
        }
        return ambiguous ? null : best;
    }

    private ClassifierDecision modelDecision(GraphSpec.Node node,
                                               Map<String, Object> config,
                                               Map<String, Object> context,
                                               String input,
                                               List<ClassifierClass> classes,
                                               String defaultRoute,
                                               String modelInstanceId) throws Exception {
        List<Map<String, Object>> catalog = classes.stream()
                .map(item -> {
                    Map<String, Object> value = new LinkedHashMap<>();
                    value.put("id", item.id());
                    value.put("label", item.label());
                    value.put("description", item.description());
                    value.put("keywords", item.keywords());
                    return value;
                })
                .toList();
        String systemPrompt = "Classify the user input into exactly one route from this JSON catalog: "
                + objectMapper.writeValueAsString(catalog)
                + ". Return JSON only: {\"route\":\"<class id>\",\"confidence\":0.0}.";
        Map<String, Object> promptContext = new LinkedHashMap<>(context);
        promptContext.put("classifierInput", input);
        String userPrompt = firstText(
                valueResolver.renderTemplate(text(config.get("llmPrompt")), promptContext),
                "Input: " + input);
        ModelChatResult result = models.chat(context, ModelChatRequest.builder()
                .modelInstanceId(modelInstanceId)
                .messages(List.of(
                        ChatMessage.builder().role("system").content(systemPrompt).build(),
                        ChatMessage.builder().role("user").content(userPrompt).build()))
                .options(mapValue(firstPresent(config.get("modelParams"), config.get("options"))))
                .build());
        ModelChatData data = result == null ? null : result.getData();
        String output = data == null ? null : text(data.getContent());
        if (!StringUtils.hasText(output)) {
            throw new IllegalStateException("model service returned empty classifier content for node " + node.getId());
        }

        ModelClassifierOutput parsed = parseModelClassifierOutput(output);
        Set<String> allowedRoutes = new LinkedHashSet<>();
        classes.forEach(item -> allowedRoutes.add(item.id()));
        double threshold = Math.max(0D, Math.min(1D, doubleValue(config.get("confidenceThreshold"), 0.7D)));
        String proposedRoute = parsed.route();
        if (StringUtils.hasText(proposedRoute) && proposedRoute.startsWith("route:")) {
            proposedRoute = proposedRoute.substring("route:".length()).trim();
        }
        boolean accepted = StringUtils.hasText(proposedRoute)
                && allowedRoutes.contains(proposedRoute)
                && parsed.confidence() >= threshold;
        return new ClassifierDecision(
                accepted ? proposedRoute : defaultRoute,
                parsed.confidence(),
                accepted ? "llm" : "llm-default",
                output);
    }

    @SuppressWarnings("unchecked")
    private ModelClassifierOutput parseModelClassifierOutput(String output) {
        String candidate = output.trim();
        int objectStart = candidate.indexOf('{');
        int objectEnd = candidate.lastIndexOf('}');
        if (objectStart >= 0 && objectEnd > objectStart) {
            try {
                Map<String, Object> parsed = objectMapper.readValue(
                        candidate.substring(objectStart, objectEnd + 1), Map.class);
                String route = firstText(
                        text(parsed.get("route")), text(parsed.get("classId")),
                        text(parsed.get("id")), text(parsed.get("intent")));
                return new ModelClassifierOutput(route, doubleValue(parsed.get("confidence"), 1D));
            } catch (Exception ignored) {
                // Fall through to the tolerant plain-route form.
            }
        }
        String plainRoute = candidate.replace("`", "").replace("\"", "").trim();
        return new ModelClassifierOutput(plainRoute, 1D);
    }

    private List<ClassifierClass> classifierClasses(Object value) {
        if (!(value instanceof List<?> items)) {
            return List.of();
        }
        List<ClassifierClass> classes = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> raw)) {
                continue;
            }
            String id = text(raw.get("id"));
            if (!StringUtils.hasText(id)) {
                continue;
            }
            classes.add(new ClassifierClass(
                    id,
                    firstText(text(raw.get("label")), text(raw.get("name")), id),
                    firstText(text(raw.get("description")), ""),
                    classifierKeywords(raw.get("keywords"))));
        }
        return classes;
    }

    private List<String> classifierKeywords(Object value) {
        if (value instanceof List<?> items) {
            return items.stream().map(this::text).filter(StringUtils::hasText).toList();
        }
        if (value instanceof String raw) {
            return Pattern.compile("[,，]").splitAsStream(raw)
                    .map(String::trim).filter(StringUtils::hasText).toList();
        }
        return List.of();
    }

    private String classifierInput(String expression, Map<String, Object> context) {
        if (!StringUtils.hasText(expression)) {
            return valueResolver.userInputText(context);
        }
        if (expression.contains("{{")) {
            return firstText(valueResolver.renderTemplate(expression, context), "");
        }
        if ("input".equals(expression.trim()) || "userInput".equals(expression.trim())
                || "query".equals(expression.trim())) {
            return valueResolver.userInputText(context);
        }
        Object value = valueResolver.resolveContextValue(expression, context);
        return value == null ? "" : String.valueOf(value);
    }

    private String resolveModelInstanceId(Map<String, Object> config, Map<String, Object> context) {
        String nodeModelInstanceId = text(config.get("modelInstanceId"));
        if (StringUtils.hasText(nodeModelInstanceId)) {
            return nodeModelInstanceId;
        }
        if (context.containsKey("workflowDefaultModelInstanceId")) {
            return text(context.get("workflowDefaultModelInstanceId"));
        }
        return text(context.get("modelInstanceId"));
    }

    private Map<String, Object> mergedConfig(GraphSpec.Node node, String nestedKey) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> nested = mapValue(config.get(nestedKey));
        if (nested == null || nested.isEmpty()) {
            return config;
        }
        Map<String, Object> merged = new LinkedHashMap<>(nested);
        config.forEach((key, value) -> {
            if (!nestedKey.equals(key) && value != null) {
                merged.put(key, value);
            }
        });
        return merged;
    }

    private String normalizeClassifierStrategy(String value, Map<String, Object> config) {
        if (!StringUtils.hasText(value)) {
            return StringUtils.hasText(text(config.get("modelInstanceId"))) ? "HYBRID" : "KEYWORD";
        }
        String strategy = value.trim().toUpperCase(Locale.ROOT);
        return "LLM".equals(strategy) || "HYBRID".equals(strategy) ? strategy : "KEYWORD";
    }

    private Map<String, Object> safeNodePayload(GraphSpec.Node node, String nodeType) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("nodeId", node.getId());
        payload.put("nodeType", nodeType);
        payload.put("nodeName", firstText(node.getName(), node.getId()));
        return payload;
    }

    private RuntimeGraphSpecExecutionResult success(GraphSpec.Node node,
                                                    String nodeType,
                                                    String answer,
                                                    Map<String, Object> metadata) {
        return new RuntimeGraphSpecExecutionResult(
                true, "RUNTIME_GRAPH_EXECUTED", answer, node.getId(), nodeType,
                List.of(step("execute-node", node.getId())), metadata);
    }

    private RuntimeGraphSpecExecutionResult cancelled(String nodeId, String nodeType) {
        return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", nodeId, nodeType);
    }

    private RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String nodeType) {
        return failure(code, answer, nodeId, nodeType, false);
    }

    private RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String nodeType, boolean retryable) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (StringUtils.hasText(nodeId)) metadata.put("nodeId", nodeId);
        if (StringUtils.hasText(nodeType)) metadata.put("nodeType", nodeType);
        if (retryable) metadata.put("retryableFailure", true);
        return new RuntimeGraphSpecExecutionResult(false, code, answer, nodeId, nodeType, List.of(), metadata);
    }

    private Map<String, Object> nodeMetadata(GraphSpec.Node node, String nodeType) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", node.getId());
        metadata.put("nodeType", nodeType);
        return metadata;
    }

    private Map<String, Object> step(String name, String detail) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("name", name);
        step.put("detail", detail);
        return step;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) { return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null; }
    private static Object firstPresent(Object first, Object fallback) { return first != null ? first : fallback; }

    private double doubleValue(Object value, double fallback) {
        if (value instanceof Number number) return number.doubleValue();
        if (value != null) {
            try { return Double.parseDouble(String.valueOf(value)); } catch (NumberFormatException ignored) { }
        }
        return fallback;
    }

    private String text(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value);
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private String firstText(String... values) {
        for (String value : values) { if (StringUtils.hasText(value)) return value.trim(); }
        return null;
    }

    private record ClassifierClass(String id, String label, String description, List<String> keywords) { }
    private record ClassifierDecision(String route, double confidence, String matchedBy, String modelOutput) { }
    private record ModelClassifierOutput(String route, double confidence) { }
}

package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest.ChatMessage;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelUsage;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded, read-only-governed ReAct tool-calling loop for LLM GraphSpec nodes.
 *
 * <p>Only tools explicitly declared in {@code config.agentTools} can be called; every invocation
 * goes through the governed {@code TOOL} handler with the caller's verified identity and a
 * read-only side-effect policy so an autonomous LLM turn can never trigger unapproved writes.</p>
 */
final class RuntimeLlmToolLoopSupport {

    static final int DEFAULT_MAX_ITERATIONS = 4;
    static final int HARD_MAX_ITERATIONS = 6;
    private static final int MAX_TOTAL_TOOL_CALLS = 12;
    private static final int MAX_TOOL_RESULT_CHARS = 8_000;

    @FunctionalInterface
    interface ToolExecutor {
        RuntimeGraphSpecExecutionResult execute(GraphSpec.Node syntheticToolNode, RuntimeNodeExecutionContext childExec);
    }

    private final ObjectMapper objectMapper;
    private final RuntimeModelUsageTap models;
    private final ToolExecutor toolExecutor;

    RuntimeLlmToolLoopSupport(ObjectMapper objectMapper, RuntimeModelUsageTap models, ToolExecutor toolExecutor) {
        this.objectMapper = objectMapper;
        this.models = models;
        this.toolExecutor = toolExecutor;
    }

    record AllowedTool(String functionName, String qualifiedName, String description, Map<String, Object> parameters) { }

    record ToolLoopOutcome(boolean cancelled,
                           String errorCode,
                           String errorMessage,
                           ModelChatData finalData,
                           Map<String, Object> toolLoopTrace,
                           boolean emittedIncrementalDeltas,
                           int streamedReasoningLength) {
        static ToolLoopOutcome cancelledOutcome() {
            return new ToolLoopOutcome(true, "RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled",
                    null, Map.of(), false, 0);
        }

        static ToolLoopOutcome error(String code, String message) {
            return new ToolLoopOutcome(false, code, message, null, Map.of(), false, 0);
        }

        static ToolLoopOutcome ok(ModelChatData data,
                                  Map<String, Object> trace,
                                  boolean emittedDeltas,
                                  int reasoningLen) {
            return new ToolLoopOutcome(false, null, null, data, trace, emittedDeltas, reasoningLen);
        }
    }

    static boolean hasAgentTools(Map<String, Object> config) {
        if (config == null) return false;
        Object raw = config.get("agentTools");
        return raw instanceof List<?> list && !list.isEmpty();
    }

    ToolLoopOutcome execute(GraphSpec.Node node,
                            Map<String, Object> config,
                            Map<String, Object> context,
                            RuntimeNodeExecutionContext execution,
                            String modelInstanceId,
                            List<ChatMessage> initialMessages,
                            Map<String, Object> options) {
        return execute(node, config, context, execution, modelInstanceId, initialMessages, options, false, false, false);
    }

    ToolLoopOutcome execute(GraphSpec.Node node,
                            Map<String, Object> config,
                            Map<String, Object> context,
                            RuntimeNodeExecutionContext execution,
                            String modelInstanceId,
                            List<ChatMessage> initialMessages,
                            Map<String, Object> options,
                            boolean publicUserOutput,
                            boolean structuredRequested,
                            boolean streamReasoning) {
        RuntimeGraphSpecExecutionCancellation cancel = execution.cancellation();
        var eventSink = execution.eventSink();
        if (toolExecutor == null) {
            return ToolLoopOutcome.error("RUNTIME_GRAPH_LLM_TOOL_LOOP_UNAVAILABLE",
                    "LLM tool loop requires a configured TOOL executor");
        }
        List<AllowedTool> allowedTools = parseAllowedTools(config.get("agentTools"));
        if (allowedTools.isEmpty()) {
            return ToolLoopOutcome.error("RUNTIME_GRAPH_LLM_TOOLS_INVALID",
                    "agentTools must contain at least one valid tool entry");
        }
        Map<String, AllowedTool> byFunctionName = new LinkedHashMap<>();
        for (AllowedTool tool : allowedTools) {
            byFunctionName.put(tool.functionName(), tool);
        }

        int maxIterations = resolveMaxIterations(config.get("maxToolIterations"));
        JsonNode openAiTools = buildOpenAiToolsSchema(allowedTools);
        JsonNode toolChoice = objectMapper.valueToTree("auto");

        List<ChatMessage> conversation = new ArrayList<>(initialMessages);
        List<Map<String, Object>> callRecords = new ArrayList<>();
        int promptTokens = 0;
        int completionTokens = 0;
        int totalTokens = 0;
        int totalCalls = 0;
        int streamedReasoningLength = 0;
        boolean[] sawContentDelta = new boolean[]{false};
        ModelChatData lastData = null;
        int iterations = 0;
        boolean useStream = models.supportsStreaming();
        boolean emitPublicDeltas = publicUserOutput && !structuredRequested && eventSink != null;

        for (int turn = 0; turn <= maxIterations; turn++) {
            if (cancel.isCancelled()) {
                return ToolLoopOutcome.cancelledOutcome();
            }
            iterations++;
            final int currentTurn = iterations;
            boolean allowMoreTools = turn < maxIterations && totalCalls < MAX_TOTAL_TOOL_CALLS;
            ModelChatRequest req = ModelChatRequest.builder()
                    .modelInstanceId(modelInstanceId)
                    .messages(conversation)
                    .options(options)
                    .tools(allowMoreTools ? openAiTools : null)
                    .toolChoice(allowMoreTools ? toolChoice : null)
                    .build();
            if (useStream) {
                RuntimeModelUsageTap.StreamedChatResult streamed = models.streamChatFull(
                        context,
                        req,
                        cancel,
                        chunk -> {
                            if (emitPublicDeltas && chunk != null && !chunk.isEmpty() && !cancel.isCancelled()) {
                                Map<String, Object> deltaPayload = new LinkedHashMap<>();
                                deltaPayload.put("nodeId", node.getId());
                                deltaPayload.put("nodeType", "LLM");
                                deltaPayload.put("publicUserOutput", true);
                                deltaPayload.put("streaming", true);
                                deltaPayload.put("toolLoopTurn", currentTurn);
                                eventSink.onNodeDelta(node.getId(), "LLM", chunk, deltaPayload);
                                sawContentDelta[0] = true;
                            }
                        },
                        reasoningChunk -> {
                            if (streamReasoning && eventSink != null
                                    && reasoningChunk != null && !reasoningChunk.isEmpty() && !cancel.isCancelled()) {
                                Map<String, Object> rPayload = new LinkedHashMap<>();
                                rPayload.put("toolLoopTurn", currentTurn);
                                eventSink.onNodeReasoningDelta(node.getId(), "LLM", reasoningChunk, rPayload);
                            }
                        });
                if (cancel.isCancelled() || streamed == null) {
                    return ToolLoopOutcome.cancelledOutcome();
                }
                lastData = streamed.data();
                streamedReasoningLength += streamed.reasoningLength();
            } else {
                ModelChatResult res = models.chat(context, req);
                if (cancel.isCancelled()) {
                    return ToolLoopOutcome.cancelledOutcome();
                }
                lastData = res == null ? null : res.getData();
            }
            if (lastData == null) {
                return ToolLoopOutcome.error("RUNTIME_GRAPH_LLM_EMPTY",
                        "Model service returned empty response during tool loop at turn " + iterations);
            }
            if (lastData.getUsage() != null) {
                promptTokens += lastData.getUsage().getPromptTokens();
                completionTokens += lastData.getUsage().getCompletionTokens();
                totalTokens += lastData.getUsage().getTotalTokens();
            }

            JsonNode toolCalls = lastData.getToolCalls();
            if (!allowMoreTools || toolCalls == null || !toolCalls.isArray() || toolCalls.isEmpty()) {
                break;
            }

            conversation.add(ChatMessage.builder()
                    .role("assistant")
                    .content(lastData.getContent())
                    .reasoningContent(lastData.getReasoningContent())
                    .toolCalls(toolCalls)
                    .build());

            for (JsonNode tc : toolCalls) {
                if (cancel.isCancelled()) {
                    return ToolLoopOutcome.cancelledOutcome();
                }
                if (totalCalls >= MAX_TOTAL_TOOL_CALLS) {
                    break;
                }
                totalCalls++;
                String callId = tc.path("id").asText("call_" + totalCalls);
                String fnName = tc.path("function").path("name").asText("").trim();
                String rawArgs = tc.path("function").path("arguments").asText("{}");

                AllowedTool allowed = byFunctionName.get(fnName);
                Map<String, Object> record = new LinkedHashMap<>();
                record.put("turn", iterations);
                record.put("callId", callId);
                record.put("tool", fnName);

                if (eventSink != null) {
                    Map<String, Object> startProgress = new LinkedHashMap<>();
                    startProgress.put("phase", "tool_call.started");
                    startProgress.put("turn", iterations);
                    startProgress.put("callId", callId);
                    startProgress.put("tool", fnName);
                    eventSink.onNodeProgress(node.getId(), "LLM", startProgress);
                }

                String toolResponseContent;
                if (allowed == null) {
                    record.put("status", "DENIED_NOT_IN_ALLOWLIST");
                    toolResponseContent = toJson(Map.of(
                            "success", false,
                            "code", "TOOL_NOT_ALLOWED",
                            "message", "Tool is not in this node's agentTools allowlist: " + fnName));
                } else {
                    record.put("qualifiedName", allowed.qualifiedName());
                    Map<String, Object> parsedArgs = parseArguments(rawArgs);
                    RuntimeGraphSpecExecutionResult toolRes = invokeGovernedReadOnlyTool(
                            node, allowed, parsedArgs, context, execution, totalCalls);
                    record.put("status", toolRes.success() ? "SUCCESS" : "FAILED");
                    record.put("code", toolRes.code());
                    Object structured = toolRes.metadata() != null ? toolRes.metadata().get("structuredOutput") : null;
                    toolResponseContent = truncate(toolRes.success()
                            ? (structured != null ? toJson(structured) : String.valueOf(toolRes.answer()))
                            : toJson(Map.of("success", false, "code", toolRes.code(), "message", String.valueOf(toolRes.answer()))));
                }
                if (eventSink != null) {
                    Map<String, Object> endProgress = new LinkedHashMap<>();
                    endProgress.put("phase", "tool_call.completed");
                    endProgress.put("turn", iterations);
                    endProgress.put("callId", callId);
                    endProgress.put("tool", fnName);
                    endProgress.put("status", record.get("status"));
                    eventSink.onNodeProgress(node.getId(), "LLM", endProgress);
                }
                callRecords.add(record);
                conversation.add(ChatMessage.builder()
                        .role("tool")
                        .toolCallId(callId)
                        .name(fnName)
                        .content(toolResponseContent)
                        .build());
            }
        }

        if (lastData != null && totalTokens > 0) {
            lastData.setUsage(new ModelUsage(promptTokens, completionTokens, totalTokens));
        }
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("iterations", iterations);
        trace.put("toolCallCount", callRecords.size());
        trace.put("maxToolIterations", maxIterations);
        trace.put("readOnlyEnforced", true);
        trace.put("streamed", useStream);
        trace.put("toolCalls", callRecords);
        return ToolLoopOutcome.ok(lastData, trace, sawContentDelta[0], streamedReasoningLength);
    }

    private RuntimeGraphSpecExecutionResult invokeGovernedReadOnlyTool(GraphSpec.Node llmNode,
                                                                       AllowedTool allowed,
                                                                       Map<String, Object> args,
                                                                       Map<String, Object> parentContext,
                                                                       RuntimeNodeExecutionContext execution,
                                                                       int seq) {
        GraphSpec.Node toolNode = new GraphSpec.Node();
        toolNode.setId(llmNode.getId() + "__tool_" + seq);
        toolNode.setType("TOOL");
        toolNode.setName(allowed.functionName());
        GraphSpec.CapabilityRef ref = new GraphSpec.CapabilityRef();
        ref.setKind("TOOL");
        ref.setName(allowed.functionName());
        ref.setQualifiedName(allowed.qualifiedName());
        toolNode.setRef(ref);
        Map<String, Object> toolConfig = new LinkedHashMap<>();
        toolConfig.put("args", args == null ? Map.of() : new LinkedHashMap<>(args));
        toolNode.setConfig(toolConfig);

        // Enforce read-only side-effect guard inside autonomous LLM tool loops while keeping verified identity.
        Map<String, Object> childVars = new LinkedHashMap<>(parentContext);
        childVars.put(RuntimeActionNodeHandlers.LITERAL_TOOL_ARGS_CONTEXT_KEY, Boolean.TRUE);
        RuntimeEvalExecutionContext existingEval = RuntimeTrustedExecutionContexts.evaluation(parentContext);
        if (!existingEval.isEvaluation()) {
            childVars.put(RuntimeTrustedExecutionContexts.EVAL_CONTEXT_KEY,
                    RuntimeEvalExecutionContext.readOnly("llm-tool-loop:" + llmNode.getId(), "workflow", null));
        }
        childVars.put(RuntimeInvocationScope.KEY,
                RuntimeInvocationScope.from(parentContext).child("llm-tool:" + llmNode.getId() + ":" + seq));
        RuntimeNodeExecutionContext childExec = new RuntimeNodeExecutionContext(
                execution.graph(), childVars, execution.eventSink(), execution.cancellation());
        return toolExecutor.execute(toolNode, childExec);
    }

    private List<AllowedTool> parseAllowedTools(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<AllowedTool> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof CharSequence cs) {
                String qn = cs.toString().trim();
                if (!StringUtils.hasText(qn)) continue;
                out.add(new AllowedTool(toFunctionName(qn), qn, "Invoke read-only capability " + qn, defaultObjectSchema()));
            } else if (item instanceof Map<?, ?> map) {
                String qn = firstText(text(map.get("qualifiedName")), text(map.get("capability")), text(map.get("name")));
                if (!StringUtils.hasText(qn)) continue;
                String fn = firstText(text(map.get("functionName")), text(map.get("name")), toFunctionName(qn));
                String desc = firstText(text(map.get("description")), "Invoke read-only capability " + qn);
                @SuppressWarnings("unchecked")
                Map<String, Object> params = map.get("parameters") instanceof Map<?, ?> pm
                        ? (Map<String, Object>) pm : defaultObjectSchema();
                out.add(new AllowedTool(toFunctionName(fn), qn, desc, params));
            }
        }
        return out;
    }

    private JsonNode buildOpenAiToolsSchema(List<AllowedTool> tools) {
        List<Map<String, Object>> specs = new ArrayList<>();
        for (AllowedTool tool : tools) {
            Map<String, Object> fn = new LinkedHashMap<>();
            fn.put("name", tool.functionName());
            fn.put("description", tool.description());
            fn.put("parameters", tool.parameters());
            specs.add(Map.of("type", "function", "function", fn));
        }
        return objectMapper.valueToTree(specs);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArguments(String rawArgs) {
        if (!StringUtils.hasText(rawArgs)) return Map.of();
        try {
            Map<String, Object> parsed = objectMapper.readValue(rawArgs, Map.class);
            return parsed == null ? Map.of() : parsed;
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ignored) {
            return String.valueOf(value);
        }
    }

    private static String truncate(String s) {
        if (s == null) return "";
        return s.length() > MAX_TOOL_RESULT_CHARS ? s.substring(0, MAX_TOOL_RESULT_CHARS) + "...(truncated)" : s;
    }

    private static int resolveMaxIterations(Object raw) {
        if (raw == null) return DEFAULT_MAX_ITERATIONS;
        try {
            int val = raw instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(raw).trim());
            return Math.max(1, Math.min(HARD_MAX_ITERATIONS, val));
        } catch (Exception ignored) {
            return DEFAULT_MAX_ITERATIONS;
        }
    }

    private static String toFunctionName(String raw) {
        String cleaned = raw.replaceAll("[^A-Za-z0-9_-]", "_");
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    private static Map<String, Object> defaultObjectSchema() {
        return Map.of("type", "object", "properties", Map.of(), "additionalProperties", true);
    }

    private static String text(Object val) {
        if (val == null) return null;
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstText(String... values) {
        for (String v : values) {
            if (StringUtils.hasText(v)) return v.trim();
        }
        return "";
    }
}

package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.client.model.ModelStreamSubscription;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelUsage;
import com.enterprise.ai.runtime.client.model.RuntimeModelStreamHttpClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Workflow model nodes' model calls, with each call's tokens kept against the root run (supervisor trace first). */
final class RuntimeModelUsageTap {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final RuntimeModelServiceClient client;
    private volatile RuntimeModelUsageRecorder recorder;
    private volatile RuntimeModelStreamHttpClient streamClient;

    RuntimeModelUsageTap(RuntimeModelServiceClient client) {
        this.client = client;
    }

    void setRecorder(RuntimeModelUsageRecorder recorder) {
        this.recorder = recorder;
    }

    void setStreamClient(RuntimeModelStreamHttpClient streamClient) {
        this.streamClient = streamClient;
    }

    boolean supportsStreaming() {
        return streamClient != null;
    }

    private void assignContext(Map<String,Object> context,ModelChatRequest request) {
        var identity=RuntimeTrustedExecutionContexts.identity(context);
        if (identity.projectTrusted()) request.setProjectCode(identity.projectCode());
        request.setCallSource("WORKFLOW");
    }

    ModelChatResult chat(Map<String, Object> context, ModelChatRequest request) {
        assignContext(context,request);
        ModelChatResult result = client.chat(request);
        RuntimeModelUsageRecorder current = recorder;
        ModelChatData data = result == null ? null : result.getData();
        if (current != null && data != null && data.getUsage() != null) {
            current.record(traceId(context), RuntimeModelUsageRecorder.SOURCE_WORKFLOW_NODE,
                    request.getModelInstanceId(), data.getUsage().getPromptTokens(),
                    data.getUsage().getCompletionTokens());
        }
        return result;
    }

    /**
     * Streams tokens from reachai-model-service with real in-flight cancellation wired to the
     * graph cancellation token, recording usage against the root trace once completed.
     */
    StreamedChatResult streamChat(Map<String, Object> context,
                                  ModelChatRequest request,
                                  RuntimeGraphSpecExecutionCancellation cancellation,
                                  Consumer<String> onContentDelta) {
        return streamChatFull(context, request, cancellation, onContentDelta, null);
    }

    /**
     * Full structured streaming supporting content deltas, optional reasoning deltas, and
     * incremental tool_call delta aggregation for streaming ReAct tool loops.
     */
    StreamedChatResult streamChatFull(Map<String, Object> context,
                                      ModelChatRequest request,
                                      RuntimeGraphSpecExecutionCancellation cancellation,
                                      Consumer<String> onContentDelta,
                                      Consumer<String> onReasoningDelta) {
        assignContext(context,request);
        RuntimeModelStreamHttpClient activeStreamClient = streamClient;
        if (activeStreamClient == null) {
            throw new IllegalStateException("Model stream client is not configured");
        }
        StringBuilder content = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        AtomicInteger reasoningLength = new AtomicInteger(0);
        AtomicReference<ModelUsage> usageRef = new AtomicReference<>();
        AtomicReference<String> finishReasonRef = new AtomicReference<>();
        AtomicReference<String> errorRef = new AtomicReference<>();
        Map<Integer, PartialToolCall> toolCallsByIndex = new LinkedHashMap<>();

        ModelStreamSubscription subscription = new ModelStreamSubscription();
        try (AutoCloseable ignored = cancellation == null ? () -> { } : cancellation.onCancel(subscription::cancel)) {
            activeStreamClient.streamChatEvents(request, event -> {
                if (event == null || !StringUtils.hasText(event.type)) {
                    return;
                }
                if (cancellation != null && cancellation.isCancelled()) {
                    subscription.cancel();
                    return;
                }
                switch (event.type) {
                    case "content.delta" -> {
                        if (event.text != null && !event.text.isEmpty()) {
                            content.append(event.text);
                            if (onContentDelta != null) {
                                onContentDelta.accept(event.text);
                            }
                        }
                    }
                    case "reasoning.delta" -> {
                        if (event.text != null && !event.text.isEmpty()) {
                            reasoningLength.addAndGet(event.text.length());
                            if (reasoning.length() < 32_000) {
                                reasoning.append(event.text);
                            }
                            if (onReasoningDelta != null) {
                                onReasoningDelta.accept(event.text);
                            }
                        }
                    }
                    case "tool_call.delta" -> {
                        if (event.toolCall != null) {
                            int idx = event.toolCall.index != null ? event.toolCall.index : toolCallsByIndex.size();
                            PartialToolCall partial = toolCallsByIndex.computeIfAbsent(idx, ignoredIdx -> new PartialToolCall());
                            if (StringUtils.hasText(event.toolCall.id)) {
                                partial.id = event.toolCall.id;
                            }
                            if (StringUtils.hasText(event.toolCall.type)) {
                                partial.type = event.toolCall.type;
                            }
                            if (event.toolCall.name != null) {
                                partial.name.append(event.toolCall.name);
                            }
                            if (event.toolCall.arguments != null) {
                                partial.arguments.append(event.toolCall.arguments);
                            }
                        }
                    }
                    case "usage" -> {
                        if (event.usage != null) {
                            int prompt = event.usage.getOrDefault("promptTokens", 0);
                            int completion = event.usage.getOrDefault("completionTokens", 0);
                            int total = event.usage.getOrDefault("totalTokens", prompt + completion);
                            Integer reasoningToks = event.usage.get("reasoningTokens");
                            usageRef.set(new ModelUsage(prompt, completion, total, reasoningToks));
                        }
                    }
                    case "completed" -> {
                        if (StringUtils.hasText(event.finishReason)) {
                            finishReasonRef.set(event.finishReason);
                        }
                    }
                    case "error" -> {
                        String msg = StringUtils.hasText(event.message)
                                ? event.message
                                : (StringUtils.hasText(event.code) ? event.code : "Model stream returned error event");
                        errorRef.compareAndSet(null, msg);
                    }
                    default -> {
                        // Ignore unknown additive stream frames.
                    }
                }
            }, subscription);
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to close model stream cancel hook: " + ex.getMessage(), ex);
        }

        ModelUsage usage = usageRef.get();
        RuntimeModelUsageRecorder current = recorder;
        if (current != null && usage != null) {
            current.record(traceId(context), RuntimeModelUsageRecorder.SOURCE_WORKFLOW_NODE,
                    request.getModelInstanceId(), usage.getPromptTokens(), usage.getCompletionTokens());
        }
        if (cancellation != null && cancellation.isCancelled()) {
            return null;
        }
        String streamError = errorRef.get();
        if (StringUtils.hasText(streamError)) {
            throw new IllegalStateException(streamError);
        }
        ModelChatData data = new ModelChatData();
        data.setContent(content.toString());
        if (reasoning.length() > 0) {
            data.setReasoningContent(reasoning.toString());
        }
        if (!toolCallsByIndex.isEmpty()) {
            ArrayNode array = JSON.createArrayNode();
            for (PartialToolCall partial : toolCallsByIndex.values()) {
                ObjectNode tcNode = array.addObject();
                if (partial.id != null) tcNode.put("id", partial.id);
                tcNode.put("type", partial.type == null ? "function" : partial.type);
                ObjectNode fnNode = tcNode.putObject("function");
                fnNode.put("name", partial.name.toString());
                String argsText = partial.arguments.toString();
                fnNode.put("arguments", argsText.isEmpty() ? "{}" : argsText);
            }
            data.setToolCalls(array);
        }
        data.setUsage(usage);
        data.setFinishReason(finishReasonRef.get());
        return new StreamedChatResult(data, reasoningLength.get());
    }

    private static String traceId(Map<String, Object> context) {
        for (String key : new String[]{"supervisorTraceId", "traceId"}) {
            Object value = context == null ? null : context.get(key);
            if (value != null && !String.valueOf(value).isBlank()) return String.valueOf(value).trim();
        }
        return null;
    }

    private static final class PartialToolCall {
        private String id;
        private String type;
        private final StringBuilder name = new StringBuilder();
        private final StringBuilder arguments = new StringBuilder();
    }

    record StreamedChatResult(ModelChatData data, int reasoningLength) {
    }
}

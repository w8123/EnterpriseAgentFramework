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
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Workflow model nodes' model calls, with each call's tokens kept against the root run (supervisor trace first). */
final class RuntimeModelUsageTap {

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

    ModelChatResult chat(Map<String, Object> context, ModelChatRequest request) {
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
        RuntimeModelStreamHttpClient activeStreamClient = streamClient;
        if (activeStreamClient == null) {
            throw new IllegalStateException("Model stream client is not configured");
        }
        StringBuilder content = new StringBuilder();
        AtomicInteger reasoningLength = new AtomicInteger(0);
        AtomicReference<ModelUsage> usageRef = new AtomicReference<>();
        AtomicReference<String> finishReasonRef = new AtomicReference<>();
        AtomicReference<String> errorRef = new AtomicReference<>();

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
                        }
                    }
                    case "usage" -> {
                        if (event.usage != null) {
                            int prompt = event.usage.getOrDefault("promptTokens", 0);
                            int completion = event.usage.getOrDefault("completionTokens", 0);
                            int total = event.usage.getOrDefault("totalTokens", prompt + completion);
                            Integer reasoning = event.usage.get("reasoningTokens");
                            usageRef.set(new ModelUsage(prompt, completion, total, reasoning));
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
                        // Ignore tool_call.delta or unknown additive stream frames for text LLM nodes.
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

    record StreamedChatResult(ModelChatData data, int reasoningLength) {
    }
}

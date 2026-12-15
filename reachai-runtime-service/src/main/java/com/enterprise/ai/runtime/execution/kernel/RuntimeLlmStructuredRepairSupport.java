package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest.ChatMessage;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Automatic JSON Schema self-repair loop for structured GraphSpec LLM nodes.
 *
 * <p>When a model returns malformed JSON or violates declared {@code outputSchema} constraints,
 * feeds the exact validation error back to the model for bounded repair (0..2 retries; defaults
 * to 1 when {@code outputSchema} is non-empty, or 0 when explicitly disabled via
 * {@code config.schemaRepairRetries = 0}).</p>
 */
final class RuntimeLlmStructuredRepairSupport {

    private static final int MAX_REPAIR_RETRIES = 2;

    private RuntimeLlmStructuredRepairSupport() {
    }

    record RepairOutcome(
            boolean cancelled,
            String errorMessage,
            Map<String, Object> structuredOutput,
            String serializedJson,
            int repairAttempts) {
    }

    static RepairOutcome validateOrRepair(GraphSpec.Node node,
                                          Map<String, Object> config,
                                          Map<String, Object> context,
                                          String modelInstanceId,
                                          List<ChatMessage> baseMessages,
                                          Map<String, Object> options,
                                          String initialAnswer,
                                          List<Map<String, Object>> outputSchema,
                                          boolean strictJsonSchema,
                                          RuntimeLlmPromptAndSchemaSupport llmSupport,
                                          RuntimeModelUsageTap models,
                                          ObjectMapper objectMapper,
                                          RuntimeGraphSpecExecutionEventSink eventSink,
                                          RuntimeGraphSpecExecutionCancellation cancel) {
        int maxRetries = resolveRepairRetries(config, outputSchema);
        String candidate = initialAnswer;
        List<ChatMessage> conversation = new ArrayList<>(baseMessages);
        int attempts = 0;

        while (true) {
            try {
                Map<String, Object> structured =
                        llmSupport.parseAndValidateStructuredOutput(candidate, outputSchema, strictJsonSchema);
                String serialized = objectMapper.writeValueAsString(structured);
                return new RepairOutcome(false, null, structured, serialized, attempts);
            } catch (IllegalArgumentException validationFailure) {
                if (attempts >= maxRetries) {
                    return new RepairOutcome(false, validationFailure.getMessage(), null, null, attempts);
                }
                if (cancel != null && cancel.isCancelled()) {
                    return new RepairOutcome(true, null, null, null, attempts);
                }
                attempts++;
                if (eventSink != null) {
                    Map<String, Object> progress = new LinkedHashMap<>();
                    progress.put("phase", "schema_repair.retry");
                    progress.put("attempt", attempts);
                    progress.put("maxRetries", maxRetries);
                    eventSink.onNodeProgress(node.getId(), "LLM", progress);
                }
                conversation.add(ChatMessage.builder()
                        .role("assistant")
                        .content(candidate == null ? "" : candidate)
                        .build());
                conversation.add(ChatMessage.builder()
                        .role("user")
                        .content("Your previous response failed structured JSON Schema validation ("
                                + validationFailure.getMessage()
                                + "). Return ONLY one valid corrected JSON object matching the schema without markdown fences.")
                        .build());
                ModelChatResult repairRes = models.chat(context, ModelChatRequest.builder()
                        .modelInstanceId(modelInstanceId)
                        .messages(List.copyOf(conversation))
                        .options(options)
                        .build());
                if (cancel != null && cancel.isCancelled()) {
                    return new RepairOutcome(true, null, null, null, attempts);
                }
                ModelChatData repairData = repairRes == null ? null : repairRes.getData();
                candidate = repairData == null || !StringUtils.hasText(repairData.getContent())
                        ? ""
                        : repairData.getContent().trim();
            } catch (Exception serializationFailure) {
                return new RepairOutcome(false, serializationFailure.getMessage(), null, null, attempts);
            }
        }
    }

    static int resolveRepairRetries(Map<String, Object> config, List<Map<String, Object>> outputSchema) {
        int defaultRetries = (outputSchema != null && !outputSchema.isEmpty()) ? 1 : 0;
        if (config == null || !config.containsKey("schemaRepairRetries") || config.get("schemaRepairRetries") == null) {
            return defaultRetries;
        }
        Object raw = config.get("schemaRepairRetries");
        try {
            int parsed = raw instanceof Number num ? num.intValue() : Integer.parseInt(String.valueOf(raw).trim());
            return Math.max(0, Math.min(MAX_REPAIR_RETRIES, parsed));
        } catch (NumberFormatException ignored) {
            return defaultRetries;
        }
    }
}

package com.enterprise.ai.runtime.registry;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.io.IOException;
import java.util.List;
import java.util.Map;

public final class RuntimeAgentGraphSyncContracts {

    private RuntimeAgentGraphSyncContracts() {
    }

    public record AgentGraphSyncRequest(
            String syncId,
            String source,
            Boolean apply,
            List<AgentGraphRegistration> graphs
    ) {
    }

    public record AgentGraphRegistration(
            String code,
            String name,
            String description,
            String executionEngine,
            String modelInstanceId,
            String systemPrompt,
            String visibility,
            GraphSpec graphSpec,
            Map<String, Object> metadata,
            Map<String, Object> outputSchema,
            @JsonDeserialize(using = RevisionDeserializer.class) Long sourceRevision
    ) {
        public AgentGraphRegistration {
            if (systemPrompt != null || visibility != null) {
                throw new IllegalArgumentException("Workflow 不支持图级 systemPrompt 或 visibility，请使用节点消息与资源授权");
            }
            if (sourceRevision == null || sourceRevision <= 0) {
                throw new IllegalArgumentException("SDK Workflow sourceRevision 必须是正整数");
            }
        }
    }

    // Jackson normally coerces fractional numbers and numeric strings to Long.
    public static final class RevisionDeserializer extends JsonDeserializer<Long> {
        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Long.class, "SDK Workflow sourceRevision 必须是正整数");
            }
            return parser.getLongValue();
        }
    }

    public record AgentGraphSyncResponse(
            String syncId,
            Long projectId,
            String projectCode,
            int received,
            int created,
            int updated,
            List<AgentGraphSyncItem> items
    ) {
    }

    public record AgentGraphSyncItem(
            String graphCode,
            String workflowId,
            String keySlug,
            String changeType,
            String message
    ) {
    }
}

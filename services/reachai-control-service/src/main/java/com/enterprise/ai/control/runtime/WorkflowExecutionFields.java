package com.enterprise.ai.control.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

final class WorkflowExecutionFields {
    private static final String EXECUTION_ID_PATTERN = "[A-Za-z0-9_-]{4,96}";

    private WorkflowExecutionFields() {
    }

    static void copyOptionalText(JsonNode input, String field, Map<String, Object> target, int maxLength) {
        if (!input.has(field) || input.get(field).isNull()) {
            return;
        }
        JsonNode node = input.get(field);
        if (!node.isTextual() || node.textValue().length() > maxLength) {
            throw invalid("Invalid field: " + field);
        }
        String text = node.textValue().trim();
        if (!text.isEmpty()) {
            target.put(field, text);
        }
    }

    static String validateExecutionId(String executionId) {
        if (executionId == null || !executionId.matches(EXECUTION_ID_PATTERN)) {
            throw invalid("Invalid executionId");
        }
        return executionId;
    }

    static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}

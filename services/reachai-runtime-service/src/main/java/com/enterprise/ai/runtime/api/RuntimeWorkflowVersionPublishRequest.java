package com.enterprise.ai.runtime.api;

public record RuntimeWorkflowVersionPublishRequest(
        String version,
        String note,
        String baseRevision) {
    @com.fasterxml.jackson.annotation.JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("Unsupported workflow publication field: " + field);
    }
}

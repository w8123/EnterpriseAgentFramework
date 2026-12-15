package com.enterprise.ai.runtime.execution.interaction;

import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;

public enum WorkflowInteractionType {
    COLLECT_INPUT,
    USER_CHOICE,
    CONFIRM_ACTION,
    PRESENT_OUTPUT,
    CUSTOM,
    REVIEW_EDIT;

    public static final List<String> ENABLED_VARIANT_NAMES = List.of(
            PRESENT_OUTPUT.name(),
            COLLECT_INPUT.name(),
            USER_CHOICE.name(),
            CONFIRM_ACTION.name(),
            REVIEW_EDIT.name());

    public boolean blocking() {
        return this != PRESENT_OUTPUT;
    }

    public boolean enabledForExecution() {
        return this == PRESENT_OUTPUT
                || this == COLLECT_INPUT
                || this == USER_CHOICE
                || this == CONFIRM_ACTION
                || this == REVIEW_EDIT;
    }

    public static WorkflowInteractionType resolve(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return COLLECT_INPUT;
        }
        Object raw = config.get("interactionType");
        if (raw == null) raw = config.get("mode");
        if (raw == null) raw = config.get("type");
        return from(raw);
    }

    public static WorkflowInteractionType from(Object raw) {
        if (raw == null) {
            return COLLECT_INPUT;
        }
        String text = String.valueOf(raw).trim().replace('-', '_').toUpperCase(Locale.ROOT);
        if (!StringUtils.hasText(text)) {
            return COLLECT_INPUT;
        }
        try {
            return WorkflowInteractionType.valueOf(text);
        } catch (IllegalArgumentException ex) {
            return CUSTOM;
        }
    }
}

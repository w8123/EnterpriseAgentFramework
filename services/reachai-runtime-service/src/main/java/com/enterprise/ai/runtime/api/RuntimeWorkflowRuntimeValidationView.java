package com.enterprise.ai.runtime.api;

import java.util.List;

public record RuntimeWorkflowRuntimeValidationView(
        boolean valid,
        List<Item> errors,
        List<Item> warnings) {

    public record Item(
            String code,
            String target,
            String message) {
    }
}

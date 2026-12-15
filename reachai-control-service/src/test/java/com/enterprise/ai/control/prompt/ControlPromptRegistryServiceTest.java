package com.enterprise.ai.control.prompt;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPromptRegistryServiceTest {

    private final ControlPromptRegistryService service =
            new ControlPromptRegistryService(null, null, new ObjectMapper());

    @Test
    void supportsVersioningLabelsDiffAndSchemaValidatedRendering() {
        var v1 = service.publishVersion(new ControlPromptRegistryService.PublishPromptCommand(
                10L,
                "orders",
                "order.refund.reply",
                "Refund Reply",
                "Customer refund response template",
                "You are an assistant for {{ brand }}.",
                "Order {{ orderNo }} refund amount is {{ amount }}.",
                null,
                Map.of(
                        "type", "object",
                        "required", List.of("orderNo", "amount"),
                        "properties", Map.of(
                                "brand", Map.of("type", "string", "default", "ReachStore"),
                                "orderNo", Map.of("type", "string"),
                                "amount", Map.of("type", "number"))),
                "default_llm",
                Map.of("temperature", 0.2),
                Map.of("type", "object", "properties", Map.of("reply", Map.of("type", "string"))),
                "initial production version",
                List.of("production")), "alice");

        assertEquals(1, v1.version());

        var v2 = service.publishVersion(new ControlPromptRegistryService.PublishPromptCommand(
                10L,
                "orders",
                "order.refund.reply",
                "Refund Reply",
                null,
                "You are a senior specialist for {{ brand }}.",
                "Order {{ orderNo }} refund of {{ amount }} USD is approved.",
                null,
                v1.variablesSchema(),
                "fast_llm",
                Map.of("temperature", 0.1),
                v1.outputSchema(),
                "staging canary prompt",
                List.of("staging", "canary")), "bob");
        assertEquals(2, v2.version());
        assertNotEquals(v1.contentDigest(), v2.contentDigest());

        // Default resolution resolves 'production' (still v1!)
        var prodRendered = service.renderPrompt("orders", "order.refund.reply", null, null,
                Map.of("orderNo", "ORD-1", "amount", 99.5));
        assertEquals(1, prodRendered.version());
        assertEquals("production", prodRendered.resolvedLabel());
        assertEquals("default_llm", prodRendered.modelAlias());
        assertEquals("You are an assistant for ReachStore.", prodRendered.systemPrompt());
        assertEquals("Order ORD-1 refund amount is 99.5.", prodRendered.userPrompt());
        assertEquals(2, prodRendered.messages().size());

        // Rendering 'staging' resolves v2
        var stagingRendered = service.renderPrompt("orders", "order.refund.reply", null, "staging",
                Map.of("brand", "EnterprisePro", "orderNo", "ORD-2", "amount", 120));
        assertEquals(2, stagingRendered.version());
        assertEquals("fast_llm", stagingRendered.modelAlias());
        assertEquals("You are a senior specialist for EnterprisePro.", stagingRendered.systemPrompt());

        // Promote v2 to production
        service.assignLabel("orders", "order.refund.reply", "production", 2, "alice");
        assertEquals(2, service.getPrompt("orders", "order.refund.reply", null, "production").version());

        // Diff v1 vs v2
        var diff = service.diffVersions("orders", "order.refund.reply", 1, 2);
        assertTrue(diff.changed());
        assertTrue(diff.systemTemplateChanged());
        assertTrue(diff.userTemplateChanged());
        assertTrue(diff.modelAliasChanged());

        // Missing required variable or wrong type throws 400
        ResponseStatusException missingVar = assertThrows(ResponseStatusException.class, () ->
                service.renderPrompt("orders", "order.refund.reply", 2, null, Map.of("orderNo", "ORD-3")));
        assertEquals(400, missingVar.getStatusCode().value());

        ResponseStatusException wrongType = assertThrows(ResponseStatusException.class, () ->
                service.renderPrompt("orders", "order.refund.reply", 2, null,
                        Map.of("orderNo", "ORD-3", "amount", "not-a-number")));
        assertEquals(400, wrongType.getStatusCode().value());
    }
}

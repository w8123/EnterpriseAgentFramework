package com.enterprise.ai.runtime.prompt;

import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.PromptFragment;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.PromptReference;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.PromptRequest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimePromptReferencesTest {
    private final RuntimeControlCatalogClient catalog = mock(RuntimeControlCatalogClient.class);
    private final RuntimePromptReferences resolver = new RuntimePromptReferences(catalog);

    @Test
    void independentPromptUsesTheTrustedApplicationAndExplicitSelector() throws Exception {
        var pinned = new PromptReference("tone", 2, 11L, null);
        var production = new PromptReference("style", null, 12L, "production");
        var lookup = new PromptRequest(null, List.of(pinned, production), "AGENT", "app-1");
        when(catalog.resolvePrompts(lookup)).thenReturn(List.of(
                new PromptFragment("tone", 2, "A"), new PromptFragment("style", 5, "B")));
        assertEquals("A/B", resolver.agent(null, "app-1", "{{prompt:tone#11@v2}}/{{prompt:style#12@production}}"));
        var workflow = new PromptRequest(null, List.of(pinned), "WORKFLOW", "flow-2");
        when(catalog.resolvePrompts(workflow)).thenReturn(List.of(new PromptFragment("tone", 2, "X")));
        var expanded = resolver.llm(null, "flow-2", Map.of("messages", List.of(Map.of("role", "user", "content", "{{prompt:tone#11@v2}}"))));
        assertEquals(List.of(Map.of("role", "user", "content", "X")), expanded.get("messages"));
        var json = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(lookup);
        assertFalse(json.has("projectId"));
        assertEquals("production", json.path("references").get(1).path("label").asText());
    }

    @Test
    void independentPromptRejectsImplicitTrackingMixedScopesAndAmbiguousAliases() {
        for (String ref : List.of("{{prompt:tone#1}}", "{{prompt:tone#0@production}}",
                "{{prompt:tone#1@v2}}{{prompt:tone#2@v3}}", "{{prompt:tone#1@v2}}{{prompt:style}}")) {
            assertThrows(IllegalArgumentException.class, () -> resolver.agent(null, "app-1", ref));
        }
        assertThrows(IllegalArgumentException.class, () -> resolver.agent(null, null, "{{prompt:tone#1@v1}}"));
        assertThrows(IllegalArgumentException.class, () -> resolver.agent(9L, "app-1", "{{prompt:tone#1@v1}}"));
        verifyNoInteractions(catalog);
    }

    @Test
    void pinsRemainStableAndProductionFollowsNextLookup() {
        var lookup = new PromptRequest(8L, List.of(new PromptReference("tone", null), new PromptReference("tone", 2)));
        var pinned = new PromptFragment("tone", 2, "价格 $5\\次");
        when(catalog.resolvePrompts(lookup))
                .thenReturn(List.of(new PromptFragment("tone", 3, "A"), pinned))
                .thenReturn(List.of(new PromptFragment("tone", 4, "B"), pinned));
        String text = "{{prompt:tone}}/{{prompt:tone@production}}/{{prompt:tone@v2}}";
        assertEquals("A/A/价格 $5\\次", resolver.agent(8L, null, text));
        assertEquals("B/B/价格 $5\\次", resolver.agent(8L, null, text));
        verify(catalog, times(2)).resolvePrompts(lookup);
    }

    @Test
    void ignoresNonPromptFieldsAndRejectsMalformedOrUnscopedReferencesBeforeLookup() {
        Map<String, Object> untouched = Map.of("description", "{{prompt:secret}}", "messages", List.of(Map.of("role", "user", "content", "{{ input }}")));
        assertSame(untouched, resolver.llm(null, null, untouched));
        for (String ref : List.of("{{prompt:key@latest}}", "{{prompt:other/rules}}", "{{prompt:k@v1}}",
                "{{prompt:key@v0}}", "{{prompt:key@v9999999999}}", "{{prompt:key", "{{prompt:key}}".repeat(65))) {
            assertThrows(IllegalArgumentException.class, () -> resolver.agent(7L, null, ref));
        }
        assertThrows(IllegalArgumentException.class, () -> resolver.agent(null, null, "{{prompt:rules}}"));
        verifyNoInteractions(catalog);
    }

    @Test
    void rejectsUnexpectedResponsesAndDoesNotExposeDownstreamDetails() {
        var lookup = new PromptRequest(7L, List.of(new PromptReference("rules", 2)));
        when(catalog.resolvePrompts(lookup))
                .thenReturn(List.of(new PromptFragment("rules", 3, "wrong version")))
                .thenReturn(List.of(new PromptFragment("other", 2, "wrong key")))
                .thenReturn(List.of(new PromptFragment("rules", 2, "{{input}}")))
                .thenReturn(List.of(new PromptFragment("rules", 2, "{% if input %}")))
                .thenThrow(new IllegalStateException("private content"));
        for (int i = 0; i < 5; i++) {
            var error = assertThrows(IllegalArgumentException.class, () -> resolver.agent(7L, null, "{{prompt:rules@v2}}"));
            assertFalse(error.getMessage().contains("private content"));
        }
    }
}

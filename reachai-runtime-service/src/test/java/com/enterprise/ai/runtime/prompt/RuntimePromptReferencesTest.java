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
    void pinsRemainStableAndProductionFollowsNextLookup() {
        var lookup = new PromptRequest(8L, List.of(new PromptReference("tone", null), new PromptReference("tone", 2)));
        var pinned = new PromptFragment("tone", 2, "价格 $5\\次");
        when(catalog.resolvePrompts(lookup))
                .thenReturn(List.of(new PromptFragment("tone", 3, "A"), pinned))
                .thenReturn(List.of(new PromptFragment("tone", 4, "B"), pinned));
        String text = "{{prompt:tone}}/{{prompt:tone@production}}/{{prompt:tone@v2}}";
        assertEquals("A/A/价格 $5\\次", resolver.agent(8L, text));
        assertEquals("B/B/价格 $5\\次", resolver.agent(8L, text));
        verify(catalog, times(2)).resolvePrompts(lookup);
    }

    @Test
    void ignoresNonPromptFieldsAndRejectsMalformedOrUnscopedReferencesBeforeLookup() {
        Map<String, Object> untouched = Map.of("description", "{{prompt:secret}}", "userPrompt", "{{ input }}");
        assertSame(untouched, resolver.llm(null, untouched));
        for (String ref : List.of("{{prompt:key@latest}}", "{{prompt:other/rules}}", "{{prompt:k@v1}}",
                "{{prompt:key@v0}}", "{{prompt:key@v9999999999}}", "{{prompt:key", "{{prompt:key}}".repeat(65))) {
            assertThrows(IllegalArgumentException.class, () -> resolver.agent(7L, ref));
        }
        assertThrows(IllegalArgumentException.class, () -> resolver.agent(null, "{{prompt:rules}}"));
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
            var error = assertThrows(IllegalArgumentException.class, () -> resolver.agent(7L, "{{prompt:rules@v2}}"));
            assertFalse(error.getMessage().contains("private content"));
        }
    }
}

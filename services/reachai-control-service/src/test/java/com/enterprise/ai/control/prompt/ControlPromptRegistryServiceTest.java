package com.enterprise.ai.control.prompt;

import com.enterprise.ai.control.prompt.ControlPromptRegistryService.PublishPromptCommand;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ControlPromptRegistryServiceTest {

    @RegisterExtension
    final PromptRegistryFixture prompts = new PromptRegistryFixture();

    private ControlPromptRegistryService service;

    @BeforeEach
    void setUp() {
        service = prompts.service(new ObjectMapper());
    }

    private PublishPromptCommand command(String message, String label) {
        return new PublishPromptCommand(10L, "orders", "refund", "Refund", null, null, "reply",
                null, null, null, null, null, message, List.of(label));
    }

    @Test
    void failedVersionInsertRollsBackNewTemplateAndExistingVersionAndLabels() {
        prompts.jdbc.execute("ALTER TABLE control_prompt_version ADD CHECK (commit_message <> 'reject')");
        assertThrows(DataIntegrityViolationException.class,
                () -> service.publishVersion(command("reject", "production"), "alice"));
        assertTrue(service.listTemplates("orders").isEmpty());

        service.publishVersion(command("initial", "production"), "alice");
        assertThrows(DataIntegrityViolationException.class,
                () -> service.publishVersion(command("reject", "staging"), "bob"));

        var restarted = prompts.service(new ObjectMapper());
        var template = restarted.listTemplates("orders").get(0);
        assertEquals(1, template.latestVersion());
        assertEquals(Map.of("production", 1), template.labels());
        assertEquals("alice", template.updatedBy());
        assertEquals(1, restarted.listVersions("orders", "refund").size());
        assertEquals(2, restarted.publishVersion(command("fixed", "staging"), "bob").version());
        assertEquals("fixed", service.getPrompt("orders", "refund", null, "staging").commitMessage());
    }

    @Test
    void conflictingVersionDoesNotAdvanceTheTemplateOrOverwriteTheStoredSnapshot() {
        service.publishVersion(command("first", "production"), "alice");
        prompts.jdbc.update("""
                INSERT INTO control_prompt_version
                    (template_id, project_code, prompt_key, version_number, commit_message, content_digest)
                SELECT template_id, project_code, prompt_key, 2, 'existing', content_digest
                FROM control_prompt_version WHERE version_number = 1
                """);
        assertThrows(DuplicateKeyException.class,
                () -> service.publishVersion(command("conflict", "production"), "bob"));
        assertEquals(1, service.listTemplates("orders").get(0).latestVersion());
        assertEquals(1, service.getPrompt("orders", "refund", null, "production").version());
        assertEquals("existing", service.getPrompt("orders", "refund", 2, null).commitMessage());
    }

    @Test
    void failedTemplateWritesCannotCreateAPromptOrMoveALabel() {
        prompts.jdbc.execute("ALTER TABLE control_prompt_template ADD CHECK (updated_by <> 'blocked')");
        assertThrows(DataIntegrityViolationException.class,
                () -> service.publishVersion(command("initial", "production"), "blocked"));
        assertTrue(service.listTemplates("orders").isEmpty());
        service.publishVersion(command("initial", "production"), "alice");
        service.publishVersion(command("next", "staging"), "alice");
        assertThrows(DataIntegrityViolationException.class,
                () -> service.assignLabel("orders", "refund", "production", 2, "blocked"));
        assertEquals(1, service.getPrompt("orders", "refund", null, "production").version());
    }

    @Test
    void zeroRowsAndMissingGeneratedIdAreNotSuccessfulWrites() {
        var templates = mock(ControlPromptTemplateMapper.class);
        var versions = mock(ControlPromptVersionMapper.class);
        var registry = new ControlPromptRegistryService(templates, versions, new ObjectMapper());
        var cmd = command("initial", "production");
        when(templates.insert(any(ControlPromptTemplateEntity.class))).thenReturn(0, 1).thenAnswer(call -> {
            call.<ControlPromptTemplateEntity>getArgument(0).setId(1L);
            return 1;
        });
        assertThrows(IllegalStateException.class, () -> registry.publishVersion(cmd, "alice"));
        assertThrows(IllegalStateException.class, () -> registry.publishVersion(cmd, "alice"));
        verifyNoInteractions(versions);
        when(versions.insert(any(ControlPromptVersionEntity.class))).thenReturn(0);
        assertThrows(IllegalStateException.class, () -> registry.publishVersion(cmd, "alice"));
        verify(versions).insert(any(ControlPromptVersionEntity.class));
    }

    @Test
    void failuresAndDeletedRowsNeverResolveFromAnEarlierPublish() {
        service.publishVersion(command("initial", "production"), "alice");
        prompts.jdbc.execute("ALTER TABLE control_prompt_version RENAME TO unavailable_version");
        assertThrows(DataAccessException.class, () -> service.listVersions("orders", "refund"));
        assertThrows(DataAccessException.class, () -> service.getPrompt("orders", "refund", 1, null));
        prompts.jdbc.execute("ALTER TABLE unavailable_version RENAME TO control_prompt_version");
        assertEquals(1, service.getPrompt("orders", "refund", 1, null).version());

        prompts.jdbc.update("DELETE FROM control_prompt_version");
        assertTrue(service.listVersions("orders", "refund").isEmpty());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> service.getPrompt("orders", "refund", 1, null)).getStatusCode().value());
        prompts.jdbc.update("DELETE FROM control_prompt_template");
        assertTrue(service.listTemplates("orders").isEmpty());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> service.listVersions("orders", "refund")).getStatusCode().value());
        prompts.jdbc.execute("ALTER TABLE control_prompt_template RENAME TO unavailable_template");
        assertThrows(DataAccessException.class, () -> service.listTemplates("orders"));
        assertThrows(DataAccessException.class, () -> service.publishVersion(command("retry", "staging"), "bob"));
    }

    @Test
    void commitMessageFitsTheColumnAndNeverEndsWithHalfASurrogatePair() {
        String limit = "说".repeat(256);
        assertEquals(limit, service.publishVersion(command(limit, "production"), "alice").commitMessage());
        service.publishVersion(command(limit + "明", "staging"), "alice");
        assertEquals(limit, service.getPrompt("orders", "refund", 2, null).commitMessage());
        String prefix = "a".repeat(255);
        service.publishVersion(command(prefix + "\uD83D\uDE80", "staging"), "alice");
        assertEquals(prefix, service.getPrompt("orders", "refund", 3, null).commitMessage());
    }

    @Test
    void twoInstancesSerializeNewVersionsAndKeepBothLabelChanges() throws Exception {
        service.publishVersion(command("initial", "production"), "alice");
        var other = prompts.service(new ObjectMapper());
        var start = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var staging = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.publishVersion(command("staged", "staging"), "bob").version();
            });
            var canary = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return other.publishVersion(command("candidate", "canary"), "eve").version();
            });
            int staged = staging.get(10, TimeUnit.SECONDS);
            int candidate = canary.get(10, TimeUnit.SECONDS);
            assertEquals(Set.of(2, 3), Set.of(staged, candidate));
            assertEquals(Map.of("production", 1, "staging", staged, "canary", candidate),
                    service.listTemplates("orders").get(0).labels());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void sameKeyInIndependentScopeNeverSharesProjectVersionsOrLabels() {
        service.publishVersion(command("project", "production"), "alice");
        var independent = service.publishIndependent(null, new PublishPromptCommand(
                null, null, "refund", "Independent", null, null, "standalone", null,
                null, null, null, null, "other", List.of("production")), "bob");
        service.assignIndependentLabel(independent.templateId(), "staging", 1, "bob");
        assertEquals("standalone", service.getIndependent(independent.templateId(), null, "staging")
                .view().userTemplate());
        assertEquals(1, service.listVersions("orders", "refund").size());
        assertEquals("reply", service.getPrompt("orders", "refund", 1, null).userTemplate());
        assertEquals(Map.of("production", 1), service.listTemplates("orders").get(0).labels());
    }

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

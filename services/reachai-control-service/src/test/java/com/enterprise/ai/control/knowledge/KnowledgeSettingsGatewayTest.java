package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.mcp.application.port.McpPlatformModelCatalogPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class KnowledgeSettingsGatewayTest {
    private final ObjectMapper json = new ObjectMapper();
    private final KnowledgeBizIndexGateway owner = mock(KnowledgeBizIndexGateway.class);
    private final McpPlatformModelCatalogPort models = mock(McpPlatformModelCatalogPort.class);
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final KnowledgeSettingsGateway settings = new KnowledgeSettingsGateway(mock(ResourceAccessService.class), mock(KnowledgeModelAccess.class), owner, models, audit, json, org.mockito.Mockito.mock(KnowledgeReferenceGuard.class));
    private final String revision = "a".repeat(64);

    @Test void readsAndWritesNeedTheActualOwnerProjectAndAnUnchangedRevision() throws Exception {
        respond("context", context("orders", revision, Map.of("name", "Original"), null));
        assertThrows(ResponseStatusException.class, () -> settings.context(actor("finance", "finance"), "kb"));
        assertThrows(ResponseStatusException.class, () -> settings.preview(actor("orders", "finance"), "kb", revision, Map.of("name", "Changed")));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> settings.preview(actor("orders", "orders"), "kb", "b".repeat(64), Map.of("name", "Changed"))).getStatusCode().value());
        verify(owner, never()).exchange(any(), endsWith("/preview"), any(), any(), any(), any());
        verifyNoInteractions(models, audit);
    }

    @Test void embeddingModelIsLockedAndReplacingRerankModelRequiresAnAccessibleActiveReranker() throws Exception {
        var actor = actor("orders", "orders");
        respond("context", context("orders", revision, Map.of("rerankModelInstanceId", "existing-rerank"), null));
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> settings.preview(actor, "kb", revision, Map.of("embeddingModelInstanceId", "new-embedding"))).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> settings.preview(actor, "kb", revision, Map.of("embeddingModelInstanceId", "existing"))).getStatusCode().value());

        doReturn(ResponseEntity.status(403).build()).when(models).get(actor, "foreign");
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> settings.preview(actor, "kb", revision, Map.of("rerankModelInstanceId", "foreign"))).getStatusCode().value());
        doReturn(ResponseEntity.ok(Map.of("data", Map.of("id", "wrong", "modelType", "LLM", "status", "ACTIVE")))).when(models).get(actor, "wrong");
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> settings.preview(actor, "kb", revision, Map.of("rerankModelInstanceId", "wrong"))).getStatusCode().value());
        verify(models).get(actor, "foreign");
        verify(models).get(actor, "wrong");
        verify(owner, never()).exchange(any(), endsWith("/preview"), any(), any(), any(), any());
    }

    @Test void movingScopeToAnotherProjectRequiresWritePermissionOnDestinationProject() throws Exception {
        var actor = actor("orders", "orders");
        var before = Map.<String, Object>of("scope", "PROJECT", "projectCode", "orders");
        var moveForeign = Map.<String, Object>of("scope", "PROJECT", "projectCode", "finance");
        respond("context", context("orders", revision, before, null));
        respond("preview", context("orders", revision, before, moveForeign));
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> settings.preview(actor, "kb", revision, moveForeign)).getStatusCode().value());
    }

    @Test void saveDispatchesOnlyAfterAuditAndConfirmsTheExactPreview() throws Exception {
        var actor = actor("orders", "orders");
        var before = Map.<String, Object>of("name", "Original");
        var after = Map.<String, Object>of("name", "Changed");
        respond("context", context("orders", revision, before, null));
        respond("preview", context("orders", revision, before, after));
        respond("save", context("orders", "b".repeat(64), after, null));
        assertEquals(200, settings.save(actor, "kb", revision, after).getStatusCode().value());
        var ordered = inOrder(owner, audit);
        ordered.verify(owner).exchange(eq("POST"), endsWith("/context"), eq("default"), eq("7"), any(), eq("application/json"));
        ordered.verify(owner).exchange(eq("POST"), endsWith("/preview"), eq("default"), eq("7"), any(), eq("application/json"));
        ordered.verify(audit).record(actor, "KNOWLEDGE_SETTINGS_SAVE_STARTED", "KNOWLEDGE_BASE", "kb", Map.of("revision", revision));
        ordered.verify(owner).exchange(eq("POST"), endsWith("/save"), eq("default"), eq("7"), any(), eq("application/json"));
        verifyNoInteractions(models);
    }

    @Test void auditFailureAndChangedOwnerPreviewNeverDispatchASave() throws Exception {
        var actor = actor("orders", "orders");
        respond("context", context("orders", revision, Map.of("name", "Original"), null));
        respond("preview", context("finance", revision, Map.of("name", "Original"), Map.of("name", "Changed")));
        assertThrows(ResponseStatusException.class, () -> settings.save(actor, "kb", revision, Map.of("name", "Changed")));
        respond("preview", context("orders", revision, Map.of("name", "Original"), Map.of("name", "Changed")));
        doThrow(new IllegalStateException("audit unavailable")).when(audit).record(any(), any(), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> settings.save(actor, "kb", revision, Map.of("name", "Changed")));
        verify(owner, never()).exchange(any(), endsWith("/save"), any(), any(), any(), any());
    }

    @Test void exactBrowserRoutesUseTheSharedAtomicProtocolAndRejectCallerIdentity() throws Exception {
        var before = Map.<String, Object>of("name", "Original");
        var after = Map.<String, Object>of("name", "Changed");
        respond("context", context("orders", revision, before, null));
        respond("preview", context("orders", revision, before, after));
        respond("save", context("orders", "b".repeat(64), after, null));
        var controller = new KnowledgeSettingsController(settings,
                new PlatformRequestAuthorization(new PlatformAuthorizationService(null, null, null, null)));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        String path = "/api/knowledge/bases/kb/settings-if-unchanged";
        var body = json.writeValueAsString(Map.of("baseRevision", revision, "changes", after));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(path).contentType("application/json").content(body)
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, actor("orders", "orders")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.before.name").value("Changed"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(path).contentType("application/json")
                .content(json.writeValueAsString(Map.of("baseRevision", revision, "changes", after, "actorId", "1")))
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, actor("orders", "orders")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
    }

    private void respond(String operation, Map<String, Object> payload) throws Exception {
        when(owner.exchange(eq("POST"), eq(KnowledgeBizIndexGateway.CATALOG_INTERNAL_ROOT + "/settings/" + operation), any(), any(), any(), any()))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", json.writeValueAsBytes(Map.of("code", 200, "data", payload))));
    }

    private Map<String, Object> context(String project, String rev, Map<String, Object> before, Map<String, Object> after) {
        var result = new LinkedHashMap<String, Object>();
        result.put("contractVersion", 1);
        result.put("kbCode", "kb");
        result.put("knowledgeBaseId", 7);
        result.put("dimension", 1536);
        result.put("embeddingModelInstanceId", "existing");
        result.put("revision", rev);
        result.put("resource", Map.of("scope", "PROJECT", "workspaceId", "team", "projectCode", project));
        result.put("before", full(project, before));
        if (after != null) result.put("after", full(project, after));
        return result;
    }

    private Map<String, Object> full(String project, Map<String, Object> supplied) {
        var result = new LinkedHashMap<String, Object>();
        for (String field : List.of("name", "description", "rerankModelInstanceId", "scope", "projectCode",
                "chunkSize", "chunkOverlap", "splitType", "searchMode", "topK",
                "similarityThreshold", "rerankEnabled", "vectorWeight", "keywordWeight")) {
            result.put(field, null);
        }
        result.put("name", "Original");
        result.put("scope", "PROJECT");
        result.put("projectCode", project);
        result.putAll(supplied);
        return result;
    }

    private PlatformAuthenticatedSession actor(String readProject, String writeProject) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(7L, "builder", "Builder"), "session",
                LocalDateTime.now().plusHours(1), List.of(),
                List.of("knowledge:read", "knowledge:write"),
                List.of(new PlatformPermissionGrant("knowledge:read", "PROJECT", readProject),
                        new PlatformPermissionGrant("knowledge:write", "PROJECT", writeProject)));
    }
}

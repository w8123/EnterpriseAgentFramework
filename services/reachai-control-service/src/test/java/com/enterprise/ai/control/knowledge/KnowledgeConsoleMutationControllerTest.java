package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.application.port.McpPlatformKnowledgeCatalogPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class KnowledgeConsoleMutationControllerTest {

    private final KnowledgeBizIndexGateway gateway = mock(KnowledgeBizIndexGateway.class);
    private final McpPlatformKnowledgeCatalogPort catalog = mock(McpPlatformKnowledgeCatalogPort.class);
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(
            new PlatformPrincipal(7L, "builder", "Builder"),
            "console",
            LocalDateTime.now().plusHours(1),
            List.of(),
            List.of("knowledge:read", "knowledge:write"),
            List.of(
                    new PlatformPermissionGrant("knowledge:read", "PROJECT", "orders"),
                    new PlatformPermissionGrant("knowledge:write", "PROJECT", "orders")));
    private final MockMvc mvc;
    private final ResourceAccessService resources = mock(ResourceAccessService.class);
    private final ControlModelCatalogClient models = mock(ControlModelCatalogClient.class);

    KnowledgeConsoleMutationControllerTest() {
        var controller = new KnowledgeConsoleMutationController(resources, new KnowledgeModelAccess(resources, models), gateway, catalog, audit, objectMapper, org.mockito.Mockito.mock(KnowledgeReferenceGuard.class), "default");
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void independentCreationVerifiesBothModelsAndRegistersOnlyTheReturnedId() throws Exception {
        when(resources.canCreate(session, "KNOWLEDGE")).thenReturn(true);
        String body = """
                {"scope":"RESOURCE","code":"kb","embeddingModelInstanceId":"embed","rerankModelInstanceId":"rank"}
                """;
        createIndependent(body, 403);
        verify(models, never()).get(any());
        when(resources.allows(session, "MODEL", "embed", "USE")).thenReturn(true);
        doReturn(ResponseEntity.ok(Map.of("data", Map.of("id","embed","status","ACTIVE","modelType","EMBEDDING"))))
                .when(models).get("embed");
        createIndependent(body, 403);
        when(resources.allows(session, "MODEL", "rank", "USE")).thenReturn(true);
        doReturn(ResponseEntity.ok(Map.of("data", Map.of("id","rank","status","ACTIVE","modelType","RERANKER","projectCode","other"))))
                .when(models).get("rank");
        createIndependent(body, 403);
        doReturn(ResponseEntity.ok(Map.of("data", Map.of("id","rank","status","ACTIVE","modelType","LLM"))))
                .when(models).get("rank");
        createIndependent(body, 403);
        doReturn(ResponseEntity.ok(Map.of("data", Map.of("id","rank","status","ARCHIVED","modelType","RERANKER"))))
                .when(models).get("rank");
        createIndependent(body, 403);
        createIndependent(body.replace("RESOURCE", "RESOURCE "), 400);
        createIndependent(body.replace(":\"embed", ":\"other"), 403);
        org.mockito.Mockito.verifyNoInteractions(gateway);
        doReturn(ResponseEntity.ok(Map.of("data", Map.of("id","rank","status","ACTIVE","modelType","RERANKER"))))
                .when(models).get("rank");
        when(gateway.exchange(eq("POST"), eq("/internal/knowledge/console/bases"),
                eq("default"), eq("7"), any(), eq(MediaType.APPLICATION_JSON_VALUE)))
                .thenReturn(ok("{\"code\":200,\"data\":123}"));
        createIndependent(body, 200);
        verify(resources).register(session, "KNOWLEDGE", "123");
    }

    @Test
    void failedOwnerEnvelopeCannotRegisterEvenIfItCarriesAnId() throws Exception {
        when(resources.canCreate(session, "KNOWLEDGE")).thenReturn(true);
        when(gateway.exchange(eq("POST"), eq("/internal/knowledge/console/bases"),
                eq("default"), eq("7"), any(), eq(MediaType.APPLICATION_JSON_VALUE)))
                .thenReturn(ok("{\"code\":409,\"data\":123}"));
        createIndependent("{\"scope\":\"RESOURCE\",\"code\":\"kb\",\"sourceType\":\"EXTERNAL\"}", 200);
        verify(resources, never()).register(any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(models);
    }

    private void createIndependent(String body, int expectedStatus) throws Exception {
        mvc.perform(post("/api/knowledge/bases").contentType(MediaType.APPLICATION_JSON).content(body)
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().is(expectedStatus));
    }

    @Test
    void createLandsOnlyInAScopeTheCallerCanWriteAndUsesSignedConsoleGateway() throws Exception {
        mvc.perform(post("/api/knowledge/bases").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"kb\",\"name\":\"KB\",\"scope\":\"PROJECT\",\"projectCode\":\"finance\"}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/knowledge/bases").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"kb\",\"name\":\"KB\"}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isForbidden());

        when(gateway.exchange(eq("POST"), eq("/internal/knowledge/console/bases"),
                eq("default"), eq("7"), any(), eq(MediaType.APPLICATION_JSON_VALUE)))
                .thenReturn(ok("{\"code\":200}"));
        mvc.perform(post("/api/knowledge/bases").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"kb\",\"name\":\"KB\",\"scope\":\"PROJECT\",\"projectCode\":\"orders\"}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isOk());
    }

    @Test
    void externalConnectionTestsDeletesAndChunkWritesEnforceResourceOwnership() throws Exception {
        doReturn(ResponseEntity.status(403).build()).when(catalog).baseForWrite(session, "finance-kb");
        mvc.perform(delete("/api/knowledge/bases/finance-kb")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/knowledge/bases/finance-kb/external")
                .contentType(MediaType.APPLICATION_JSON).content("{}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isForbidden());

        mvc.perform(put("/api/knowledge/chunks/7").contentType(MediaType.APPLICATION_JSON).content("{}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isBadRequest());
        var chunks = objectMapper.readTree("[{\"id\":7}]");
        doReturn(ResponseEntity.ok(Map.of("resource", Map.of(), "chunks", chunks)))
                .when(catalog).fileChunksForWrite(session, "f1");
        mvc.perform(post("/api/knowledge/chunks/8/reembed").param("fileId", "f1")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isForbidden());

        when(gateway.exchange(eq("POST"), eq("/internal/knowledge/console/chunks/7/reembed"),
                eq("default"), eq("7"), any(), any()))
                .thenReturn(ok("{\"code\":200}"));
        mvc.perform(post("/api/knowledge/chunks/7/reembed").param("fileId", "f1")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isOk());
    }

    @Test
    void retrievalTestReadsOnlyBasesTheCallerCanRead() throws Exception {
        mvc.perform(post("/api/knowledge/retrieval/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"query\":\"q\"}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isBadRequest());
        doReturn(ResponseEntity.ok(Map.of())).when(catalog)
                .read(session, McpPlatformKnowledgeCatalogPort.Operation.STATS, Map.of("kbCode", "orders-kb"));
        doReturn(ResponseEntity.status(403).build()).when(catalog)
                .read(session, McpPlatformKnowledgeCatalogPort.Operation.STATS, Map.of("kbCode", "finance-kb"));
        mvc.perform(post("/api/knowledge/retrieval/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"query\":\"q\",\"knowledgeBaseCodes\":[\"orders-kb\",\"finance-kb\"]}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isForbidden());

        when(gateway.exchange(eq("POST"), eq("/internal/knowledge/console/retrieval/test"),
                eq("default"), eq("7"), any(), eq(MediaType.APPLICATION_JSON_VALUE)))
                .thenReturn(ok("{\"code\":200}"));
        mvc.perform(post("/api/knowledge/retrieval/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"query\":\"q\",\"knowledgeBaseCodes\":[\"orders-kb\"],\"recordHit\":false}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isOk());
        verify(catalog, never()).baseForWrite(any(), any());
    }

    private static KnowledgeBizIndexGateway.GatewayResponse ok(String json) {
        return new KnowledgeBizIndexGateway.GatewayResponse(
                200, "application/json", json.getBytes(StandardCharsets.UTF_8));
    }
}

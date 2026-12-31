package com.enterprise.ai.runtime.internalauth;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.workflow.WorkflowDeletionReceipts;
import com.enterprise.ai.runtime.api.SseHeartbeatSupport;
import com.enterprise.ai.runtime.internal.RuntimeProjectRemovalImpact;
import com.enterprise.ai.runtime.internal.RuntimeProjectRemovalImpactController;
import com.enterprise.ai.runtime.supervisor.RuntimeAgentExecutionService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.internal.RuntimeAgentExecutionInternalController;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDeletionReceiptController;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalServiceAuthFilterMockMvcTest {

    private static final String SECRET = "unit-test-internal-secret";
    private static final String PATH = "/internal/runtime/agents/execute";

    private RuntimeAgentExecutionService executionService;
    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        executionService = mock(RuntimeAgentExecutionService.class);
        when(executionService.execute(any(), anyBoolean(), any(), any(), any(), any(), any()))
                .thenReturn(Map.of("success", true, "answer", "ok"));
        InternalServiceAuthProperties properties =
                new InternalServiceAuthProperties(SECRET, "", 300, 600, 1000, 1_048_576, new org.springframework.mock.env.MockEnvironment());
        InternalServiceAuthVerifier verifier =
                new InternalServiceAuthVerifier(properties, new InMemoryInternalAuthNonceStore());
        RuntimeAgentExecutionInternalController controller =
                new RuntimeAgentExecutionInternalController(
                        executionService, new SseHeartbeatSupport(), 8_000L);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addFilters(new InternalServiceAuthFilter(verifier, properties))
                .build();
    }

    @Test
    void embedRoleIsOnlyTakenFromSignedIdentityEnvelopeNotBusinessBody() throws Exception {
        AtomicReference<WorkflowExecutionIdentity> captured = new AtomicReference<>();
        when(executionService.execute(any(), anyBoolean(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            captured.set(inv.getArgument(4));
            return Map.of("success", true, "answer", "ok");
        });
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("body", Map.of("agentId", "demo", "message", "hello", "roles", List.of("Admin")));
        payload.put("identity", Map.of("source", "EMBED_SESSION", "tenantId", "tenant-a", "userId", "42",
                "projectCode", "orders", "roles", List.of("Customer")));
        byte[] body = objectMapper.writeValueAsBytes(payload);
        var headers = signV2("POST", PATH, "EMBED_SESSION", "tenant-a", "42",
                System.currentTimeMillis(), UUID.randomUUID().toString(), body);
        mockMvc.perform(signed(headers, body))
                .andExpect(status().isOk());
        assertEquals(List.of("Customer"), captured.get().roles());
        payload.put("identity", Map.of("source", "EMBED_SESSION", "tenantId", "tenant-a", "userId", "42",
                "projectCode", "orders", "roles", List.of("Admin")));
        mockMvc.perform(signed(headers, objectMapper.writeValueAsBytes(payload))).andExpect(status().isUnauthorized());
    }

    @Test
    void workflowDeletionRequiresDedicatedControlIdentityAndSignedMethodPathAndBody() throws Exception {
        String list = WorkflowDeletionReceipts.LIST_PATH;
        String ack = WorkflowDeletionReceipts.ACK_PATH;
        String source = InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_DELETION;
        String actor = InternalServiceAuthHeaders.CALLER_CONTROL;
        var batch = new WorkflowDeletionReceipts(List.of("wf-1"));
        var service = mock(RuntimeWorkflowDefinitionService.class);
        when(service.pendingDeletionReceipts()).thenReturn(batch);
        when(service.acknowledgeDeletions(batch)).thenReturn(true);
        var props = new InternalServiceAuthProperties(SECRET, "", 300, 600, 1000, 1_048_576, new org.springframework.mock.env.MockEnvironment());
        var client = MockMvcBuilders.standaloneSetup(new RuntimeWorkflowDeletionReceiptController(service))
                .addFilters(new InternalServiceAuthFilter(new InternalServiceAuthVerifier(props,
                        new InMemoryInternalAuthNonceStore()), props)).build();
        byte[] empty = new byte[0];
        byte[] body = objectMapper.writeValueAsBytes(batch);
        client.perform(get(list)).andExpect(status().isUnauthorized());
        client.perform(post(ack).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        for (var scope : List.of(
                List.of("PLATFORM_SESSION", "default", actor),
                List.of(source, "other", actor),
                List.of(source, "default", "platform-user:42"))) {
            client.perform(signedRequest("GET", list, scope.get(0), scope.get(1), scope.get(2), empty))
                    .andExpect(status().isUnauthorized());
            client.perform(signedRequest("POST", ack, scope.get(0), scope.get(1), scope.get(2), body))
                    .andExpect(status().isUnauthorized());
        }
        client.perform(signedRequest("GET", ack, source, "default", actor, empty)).andExpect(status().isUnauthorized());
        client.perform(signedRequest("POST", list, source, "default", actor, body)).andExpect(status().isUnauthorized());
        client.perform(signedRequest("POST", PATH, source, "default", actor, body)).andExpect(status().isUnauthorized());
        client.perform(signedRequest("POST", ack, source, "default", actor, body).content("{}"))
                .andExpect(status().isUnauthorized());
        org.mockito.Mockito.verifyNoInteractions(service);
        client.perform(signedRequest("GET", list, source, "default", actor, empty))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workflowIds[0]").value("wf-1"));
        var invalid = objectMapper.writeValueAsBytes(new WorkflowDeletionReceipts(List.of()));
        client.perform(signedRequest("POST", ack, source, "default", actor, invalid))
                .andExpect(status().isBadRequest());
        client.perform(signedRequest("POST", ack, source, "default", actor, body))
                .andExpect(status().isNoContent());
        verify(service).pendingDeletionReceipts();
        verify(service).acknowledgeDeletions(batch);
    }

    @Test
    void chatOptionsRequireSignedEmbedOrHostedIdentitiesOnly() throws Exception {
        String path = "/internal/runtime/agents/chat-options";
        var embed = objectMapper.writeValueAsBytes(Map.of(
                "body", Map.of("agentId", "agent", "projectCode", "business"),
                "identity", Map.of("source", "EMBED_SESSION", "tenantId", "t", "userId", "user", "projectCode", "business")));
        var hosted = objectMapper.writeValueAsBytes(Map.of("body",
                Map.of("agentId", "agent", "agentConfigVersionId", 3, "entryType", "HOSTED_APP")));
        when(executionService.chatOptions(eq("agent"), any())).thenReturn(
                new com.enterprise.ai.runtime.agent.RuntimeAgentModels.ChatOptions(false, "FIXED", "m", List.of()));
        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(embed)).andExpect(status().isUnauthorized());
        mockMvc.perform(signedRequest("POST", path, "EMBED_SESSION", "t", "user", embed))
                .andExpect(status().isOk()).andExpect(jsonPath("$.modelSelectionMode").value("FIXED"));
        mockMvc.perform(signedRequest("POST", path, "HOSTED_APP", "default", "platform-user:4", hosted))
                .andExpect(status().isOk());
        mockMvc.perform(signedRequest("POST", path, "PERSONAL_APP", "default", "platform-user:4", hosted))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(signedRequest("POST", path, "AGENT", "default", "user", hosted))
                .andExpect(status().isForbidden());
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder signedRequest(
            String method, String path, String source, String tenant, String user, byte[] body) {
        var request = ("GET".equals(method) ? get(path) : post(path)).accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        signV2(method, path, source, tenant, user, System.currentTimeMillis(),
                UUID.randomUUID().toString(), body).forEach(request::header);
        return request;
    }

    @Test
    void projectRemovalAcceptsOnlySignedPlatformSessionsBoundToTheExactQuery() throws Exception {
        String path = "/internal/runtime/project-removal-impact";
        var query = new RuntimeProjectRemovalImpact.Query(11L, "erp");
        byte[] body = objectMapper.writeValueAsBytes(query);
        var impact = mock(RuntimeProjectRemovalImpact.class);
        when(impact.inspect(query)).thenReturn(new RuntimeProjectRemovalImpact.Evidence(11L,"erp",true,Map.of()));
        var props = new InternalServiceAuthProperties(SECRET, "", 300, 600, 1000, 1_048_576, new org.springframework.mock.env.MockEnvironment());
        var client = MockMvcBuilders.standaloneSetup(new RuntimeProjectRemovalImpactController(impact))
                .addFilters(new InternalServiceAuthFilter(new InternalServiceAuthVerifier(props,
                        new InMemoryInternalAuthNonceStore()), props)).build();
        client.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        for (String source : List.of("EMBED_SESSION","PROJECT_CREDENTIAL","PLATFORM_SESSION")) {
            var headers = signV2("POST",path,source,"default","42",System.currentTimeMillis(),
                    UUID.randomUUID().toString(),body);
            var request = post(path).contentType(MediaType.APPLICATION_JSON).content(body);
            headers.forEach(request::header);
            client.perform(request).andExpect("PLATFORM_SESSION".equals(source)
                    ? status().isOk() : status().isUnauthorized());
        }
        verify(impact).inspect(query);
    }

    @Test
    void rejectsMissingSignatureWithoutCallingExecutionService() throws Exception {
        byte[] body = bodyBytes("AGENT", "42", "hi");
        mockMvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        verify(executionService, never()).execute(any(), anyBoolean(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsBodyTamperAfterSigning() throws Exception {
        byte[] original = bodyBytes("AGENT", "42", "original");
        Map<String, String> headers = sign("AGENT", "42", System.currentTimeMillis(),
                UUID.randomUUID().toString(), original);
        byte[] tampered = bodyBytes("AGENT", "42", "tampered-message");
        mockMvc.perform(signed(headers, tampered)).andExpect(status().isUnauthorized());
        verify(executionService, never()).execute(any(), anyBoolean(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsAgentIdTamperAndBodyShaHeaderTamper() throws Exception {
        byte[] original = bodyBytes("AGENT", "42", "hi");
        Map<String, String> headers = sign("AGENT", "42", System.currentTimeMillis(),
                UUID.randomUUID().toString(), original);
        Map<String, Object> env = objectMapper.readValue(original, Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> body = new LinkedHashMap<>((Map<String, Object>) env.get("body"));
        body.put("agentId", "attacker-agent");
        env.put("body", body);
        byte[] tamperedAgent = objectMapper.writeValueAsBytes(env);
        mockMvc.perform(signed(headers, tamperedAgent)).andExpect(status().isUnauthorized());

        Map<String, String> headers2 = sign("AGENT", "42", System.currentTimeMillis(),
                UUID.randomUUID().toString(), original);
        headers2.put(InternalServiceAuthHeaders.BODY_SHA256, "0".repeat(64));
        mockMvc.perform(signed(headers2, original)).andExpect(status().isUnauthorized());
        verify(executionService, never()).execute(any(), anyBoolean(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsExpiredTimestampAndReplayAndBadSignature() throws Exception {
        byte[] body = bodyBytes("AGENT", "42", "hi");
        Map<String, String> expired = sign("AGENT", "42", System.currentTimeMillis() - 3_600_000L,
                UUID.randomUUID().toString(), body);
        mockMvc.perform(signed(expired, body)).andExpect(status().isUnauthorized());

        String nonce = "replay-nonce";
        Map<String, String> ok = sign("AGENT", "42", System.currentTimeMillis(), nonce, body);
        mockMvc.perform(signed(ok, body)).andExpect(status().isOk());
        mockMvc.perform(signed(ok, body)).andExpect(status().isUnauthorized());

        Map<String, String> bad = sign("AGENT", "42", System.currentTimeMillis(),
                UUID.randomUUID().toString(), body);
        bad.put(InternalServiceAuthHeaders.SIGNATURE, "deadbeef");
        mockMvc.perform(signed(bad, body)).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsOversizedOrMalformedTrustedIdentityHeaders() throws Exception {
        byte[] body = bodyBytes("AGENT", "42", "hi");
        Map<String, String> oversizedTenant = signV2(
                "POST", PATH, "AGENT", "t".repeat(97), "42",
                System.currentTimeMillis(), UUID.randomUUID().toString(), body);
        mockMvc.perform(signed(oversizedTenant, body)).andExpect(status().isUnauthorized());

        Map<String, String> oversizedUser = signV2(
                "POST", PATH, "AGENT", "default", "u".repeat(129),
                System.currentTimeMillis(), UUID.randomUUID().toString(), body);
        mockMvc.perform(signed(oversizedUser, body)).andExpect(status().isUnauthorized());

        Map<String, String> malformedTenant = signV2(
                "POST", PATH, "AGENT", "tenant/escape", "42",
                System.currentTimeMillis(), UUID.randomUUID().toString(), body);
        mockMvc.perform(signed(malformedTenant, body)).andExpect(status().isUnauthorized());
        verify(executionService, never()).execute(any(), anyBoolean(), any(), any(), any(), any(), any());
    }

    @Test
    void acceptsValidSignatureWithChineseUtf8Body() throws Exception {
        AtomicReference<WorkflowExecutionIdentity> captured = new AtomicReference<>();
        when(executionService.execute(any(), anyBoolean(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            captured.set(inv.getArgument(4));
            return Map.of("success", true, "answer", "ok");
        });
        byte[] body = bodyBytes("AGENT", "42", "查订单");
        Map<String, String> headers = sign("AGENT", "42", System.currentTimeMillis(),
                UUID.randomUUID().toString(), body);
        mockMvc.perform(signed(headers, body)).andExpect(status().isOk());
        assertNotNull(captured.get());
        assertTrue(captured.get().userTrusted());
        assertEquals("42", captured.get().userId());
    }

    @Test
    void returnsConflictWhenSignedExecutionHitsSessionOwnershipConflict() throws Exception {
        when(executionService.execute(any(), anyBoolean(), any(), any(), any(), any(), any())).thenReturn(Map.of(
                "success", false,
                "answer", "sessionId already belongs to another identity",
                "metadata", Map.of("code", "RUNTIME_SESSION_OWNERSHIP_CONFLICT")));
        byte[] body = bodyBytes("AGENT", "42", "continue");
        Map<String, String> headers = sign("AGENT", "42", System.currentTimeMillis(),
                UUID.randomUUID().toString(), body);

        mockMvc.perform(signed(headers, body)).andExpect(status().isConflict());
    }

    @Test
    void neverForwardsPrefetchedOrBodySuppliedPersonalMemoryToExecution() throws Exception {
        AtomicReference<Map<String, Object>> captured = new AtomicReference<>();
        when(executionService.execute(any(), anyBoolean(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            captured.set(inv.getArgument(0));
            return Map.of("success", true, "answer", "ok");
        });
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("body", Map.of(
                "agentId", "demo",
                "message", "偏好是什么",
                "personalMemory", Map.of("memories", List.of(Map.of("content", "forged")))));
        payload.put("identity", Map.of("source", "AGENT", "userId", "42"));
        payload.put("personalMemory", Map.of(
                "schema", "reachai-personal-memory-context-v1",
                "memories", List.of(Map.of(
                        "id", 1, "type", "PREFERENCE", "content", "默认中文", "score", 2.0))));
        byte[] body = objectMapper.writeValueAsBytes(payload);
        Map<String, String> headers = sign("AGENT", "42", System.currentTimeMillis(),
                UUID.randomUUID().toString(), body);

        mockMvc.perform(signed(headers, body)).andExpect(status().isOk());

        assertNotNull(captured.get());
        assertEquals("偏好是什么", captured.get().get("message"));
        org.junit.jupiter.api.Assertions.assertFalse(captured.get().containsKey("personalMemory"));
        org.junit.jupiter.api.Assertions.assertFalse(captured.get().toString().contains("默认中文"));
        org.junit.jupiter.api.Assertions.assertFalse(captured.get().toString().contains("forged"));
    }

    @Test
    void rejectsIdentityMismatchAgainstSignedHeaders() throws Exception {
        byte[] body = bodyBytes("AGENT", "attacker", "hi");
        Map<String, String> headers = sign("AGENT", "42", System.currentTimeMillis(),
                UUID.randomUUID().toString(), bodyBytes("AGENT", "42", "hi"));
        // signed for different body than sent
        mockMvc.perform(signed(headers, body)).andExpect(status().isUnauthorized());
        verify(executionService, never()).execute(any(), anyBoolean(), any(), any(), any(), any(), any());
    }

    @Test
    void clearsOnlyThroughSignedTenantUserIdentity() throws Exception {
        String path = "/internal/runtime/agents/sessions/session-1";
        byte[] emptyBody = new byte[0];
        Map<String, String> headers = signV2(
                "DELETE", path, "AGENT", "tenant-a", "42",
                System.currentTimeMillis(), UUID.randomUUID().toString(), emptyBody);

        AtomicReference<WorkflowExecutionIdentity> captured = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            captured.set(invocation.getArgument(1));
            return null;
        }).when(executionService).clearSession(eq("session-1"), any(WorkflowExecutionIdentity.class));

        mockMvc.perform(signedDelete(path, headers)).andExpect(status().isNoContent());

        assertNotNull(captured.get());
        assertTrue(captured.get().userTrusted());
        assertEquals("tenant-a", captured.get().tenantId());
        assertEquals("42", captured.get().userId());
        assertEquals(WorkflowExecutionIdentity.Source.AGENT, captured.get().source());
    }

    @Test
    void rejectsUnsignedOrPathTamperedSessionClear() throws Exception {
        String signedPath = "/internal/runtime/agents/sessions/session-1";
        Map<String, String> headers = signV2(
                "DELETE", signedPath, "AGENT", "tenant-a", "42",
                System.currentTimeMillis(), UUID.randomUUID().toString(), new byte[0]);

        mockMvc.perform(delete(signedPath)).andExpect(status().isUnauthorized());
        mockMvc.perform(signedDelete("/internal/runtime/agents/sessions/session-2", headers))
                .andExpect(status().isUnauthorized());
        verify(executionService, never()).clearSession(eq("session-2"), any());
    }

    @Test
    void embedClearRequiresSignedProjectScopeAndRejectsTampering() throws Exception {
        String path = "/internal/runtime/agents/sessions/session-1";
        byte[] body = objectMapper.writeValueAsBytes(Map.of("projectCode", "orders"));
        var headers = signV2("DELETE", path, "EMBED_SESSION", "tenant-a", "42",
                System.currentTimeMillis(), UUID.randomUUID().toString(), body);
        byte[] tampered = objectMapper.writeValueAsBytes(Map.of("projectCode", "other"));
        mockMvc.perform(signedDelete(path, headers).contentType(MediaType.APPLICATION_JSON).content(tampered))
                .andExpect(status().isUnauthorized());
        AtomicReference<WorkflowExecutionIdentity> captured = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            captured.set(invocation.getArgument(1));
            return null;
        }).when(executionService).clearSession(eq("session-1"), any(WorkflowExecutionIdentity.class));
        mockMvc.perform(signedDelete(path, headers).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNoContent());
        assertEquals("orders", captured.get().projectCode());
        assertEquals("tenant-a", captured.get().tenantId());
        var noScope = signV2("DELETE", path, "EMBED_SESSION", "tenant-a", "42",
                System.currentTimeMillis(), UUID.randomUUID().toString(), new byte[0]);
        mockMvc.perform(signedDelete(path, noScope)).andExpect(status().isUnauthorized());
        verify(executionService, org.mockito.Mockito.times(1)).clearSession(eq("session-1"), any());
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder signed(
            Map<String, String> headers, byte[] body) {
        return post(PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .header(InternalServiceAuthHeaders.CALLER, headers.get(InternalServiceAuthHeaders.CALLER))
                .header(InternalServiceAuthHeaders.TIMESTAMP, headers.get(InternalServiceAuthHeaders.TIMESTAMP))
                .header(InternalServiceAuthHeaders.NONCE, headers.get(InternalServiceAuthHeaders.NONCE))
                .header(InternalServiceAuthHeaders.IDENTITY_SOURCE, headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE))
                .header(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID))
                .header(InternalServiceAuthHeaders.IDENTITY_USER_ID, headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID))
                .header(InternalServiceAuthHeaders.BODY_SHA256, headers.get(InternalServiceAuthHeaders.BODY_SHA256))
                .header(InternalServiceAuthHeaders.SIGNATURE, headers.get(InternalServiceAuthHeaders.SIGNATURE))
                .content(body);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder signedDelete(
            String path, Map<String, String> headers) {
        return delete(path)
                .header(InternalServiceAuthHeaders.CALLER, headers.get(InternalServiceAuthHeaders.CALLER))
                .header(InternalServiceAuthHeaders.TIMESTAMP, headers.get(InternalServiceAuthHeaders.TIMESTAMP))
                .header(InternalServiceAuthHeaders.NONCE, headers.get(InternalServiceAuthHeaders.NONCE))
                .header(InternalServiceAuthHeaders.IDENTITY_SOURCE, headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE))
                .header(InternalServiceAuthHeaders.IDENTITY_TENANT_ID,
                        headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID))
                .header(InternalServiceAuthHeaders.IDENTITY_USER_ID,
                        headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID))
                .header(InternalServiceAuthHeaders.BODY_SHA256, headers.get(InternalServiceAuthHeaders.BODY_SHA256))
                .header(InternalServiceAuthHeaders.SIGNATURE, headers.get(InternalServiceAuthHeaders.SIGNATURE));
    }

    private Map<String, String> sign(String source, String userId, long timestamp, String nonce, byte[] body) {
        return signV2("POST", PATH, source, "default", userId, timestamp, nonce, body);
    }

    private Map<String, String> signV2(String method,
                                       String path,
                                       String source,
                                       String tenantId,
                                       String userId,
                                       long timestamp,
                                       String nonce,
                                       byte[] body) {
        String digest = InternalServiceHmac.bodySha256Hex(body);
        String canonical = InternalServiceHmac.canonical(
                method, path, InternalServiceAuthHeaders.CALLER_CONTROL, source, tenantId, userId,
                String.valueOf(timestamp), nonce, digest);
        String signature = InternalServiceHmac.sign(SECRET, canonical);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_CONTROL);
        headers.put(InternalServiceAuthHeaders.TIMESTAMP, String.valueOf(timestamp));
        headers.put(InternalServiceAuthHeaders.NONCE, nonce);
        headers.put(InternalServiceAuthHeaders.IDENTITY_SOURCE, source);
        headers.put(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, tenantId);
        headers.put(InternalServiceAuthHeaders.IDENTITY_USER_ID, userId);
        headers.put(InternalServiceAuthHeaders.BODY_SHA256, digest);
        headers.put(InternalServiceAuthHeaders.SIGNATURE, signature);
        return headers;
    }

    private byte[] bodyBytes(String source, String userId, String message) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("agentId", "demo");
        body.put("message", message);
        body.put("userId", "attacker");
        payload.put("body", body);
        payload.put("identity", Map.of("source", source, "userId", userId));
        return objectMapper.writeValueAsBytes(payload);
    }
}

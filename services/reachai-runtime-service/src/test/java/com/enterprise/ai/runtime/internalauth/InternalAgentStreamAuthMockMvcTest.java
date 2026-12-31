package com.enterprise.ai.runtime.internalauth;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.runtime.api.SseHeartbeatSupport;
import com.enterprise.ai.runtime.supervisor.RuntimeAgentExecutionService;
import com.enterprise.ai.runtime.execution.TrustedControlTiming;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.internal.RuntimeAgentExecutionInternalController;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.LinkedHashMap;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalAgentStreamAuthMockMvcTest {

    private static final String SECRET = "unit-test-internal-secret";
    private static final String PATH = "/internal/runtime/agents/execute/stream";

    private RuntimeAgentExecutionService executionService;
    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        executionService = mock(RuntimeAgentExecutionService.class);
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
    void rejectsUnsignedInternalStreamWithoutCallingExecute() throws Exception {
        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(bodyBytes("EMBED_SESSION", "claims-user", "hi")))
                .andExpect(status().isUnauthorized());
        org.mockito.Mockito.verifyNoInteractions(executionService);
    }

    @Test
    void rejectsStreamBodyTamperAfterSigning() throws Exception {
        byte[] original = bodyBytes("EMBED_SESSION", "claims-user", "original");
        Map<String, String> headers = sign("EMBED_SESSION", "claims-user",
                System.currentTimeMillis(), UUID.randomUUID().toString(), original);
        byte[] tampered = bodyBytes("EMBED_SESSION", "claims-user", "tampered");
        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header(InternalServiceAuthHeaders.CALLER, headers.get(InternalServiceAuthHeaders.CALLER))
                        .header(InternalServiceAuthHeaders.TIMESTAMP, headers.get(InternalServiceAuthHeaders.TIMESTAMP))
                        .header(InternalServiceAuthHeaders.NONCE, headers.get(InternalServiceAuthHeaders.NONCE))
                        .header(InternalServiceAuthHeaders.IDENTITY_SOURCE,
                                headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE))
                        .header(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID))
                        .header(InternalServiceAuthHeaders.IDENTITY_USER_ID,
                                headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID))
                        .header(InternalServiceAuthHeaders.BODY_SHA256,
                                headers.get(InternalServiceAuthHeaders.BODY_SHA256))
                        .header(InternalServiceAuthHeaders.SIGNATURE, headers.get(InternalServiceAuthHeaders.SIGNATURE))
                        .content(tampered))
                .andExpect(status().isUnauthorized());
        org.mockito.Mockito.verifyNoInteractions(executionService);
    }

    @Test
    void rejectsSignedEmbedExecutionWithoutBusinessProject() throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(Map.of(
                "body", Map.of("agentId", "demo", "message", "hi"),
                "identity", Map.of("source", "EMBED_SESSION", "userId", "claims-user")));
        Map<String, String> headers = sign("EMBED_SESSION", "claims-user",
                System.currentTimeMillis(), UUID.randomUUID().toString(), body);
        var request = post(PATH).contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM).content(body);
        headers.forEach(request::header);
        mockMvc.perform(request).andExpect(status().isUnauthorized());
        verify(executionService, never()).execute(any(), anyBoolean(), any(), any(), any(), any(), any());
    }

    @Test
    void onlySignedEnvelopeNegotiatesAnInteractiveTurn() throws Exception {
        var captured = new AtomicReference<Map<String, Object>>();
        when(executionService.execute(any(), anyBoolean(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            captured.set(inv.getArgument(0));
            return Map.of("success", true, "answer", "ok");
        });
        for (String version : java.util.List.of("0.9", "1.0")) {
            byte[] body = objectMapper.writeValueAsBytes(Map.of(
                    "a2uiVersion", version, "identity", Map.of("source", "AGENT", "userId", "viewer"),
                    "body", Map.of("message", "查询", "agentId", "spaces", "a2uiVersion", "1.0",
                            AgentUiTurn.KEY, "BASIC_V1", "metadata", Map.of(AgentUiTurn.KEY, "BASIC_V1"))));
            var request = post(PATH).contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                    .content(body);
            sign("AGENT", "viewer", System.currentTimeMillis(), UUID.randomUUID().toString(), body)
                    .forEach(request::header);
            var response = mockMvc.perform(request).andExpect(request().asyncStarted()).andReturn();
            mockMvc.perform(asyncDispatch(response)).andExpect(status().isOk());
            assertFalse(captured.get().containsKey("a2uiVersion"));
            assertEquals("1.0".equals(version) ? AgentUiTurn.Capability.BASIC_V1 : null,
                    captured.get().get(AgentUiTurn.KEY));
            assertFalse(String.valueOf(captured.get().get("metadata")).contains(AgentUiTurn.KEY));
        }
    }

    @Test
    void signedInternalStreamDeliversTrustedIdentityToExecute() throws Exception {
        AtomicReference<WorkflowExecutionIdentity> captured = new AtomicReference<>();
        when(executionService.execute(any(), anyBoolean(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            captured.set(inv.getArgument(4));
            return Map.of("success", true, "answer", "stream-ok", "sessionId", "s1");
        });
        byte[] body = objectMapper.writeValueAsBytes(Map.of(
                "body", Map.of("agentId", "demo", "message", "查订单", "projectCode", "attacker"),
                "identity", Map.of("source", "EMBED_SESSION", "userId", "claims-user", "projectCode", "orders")));
        Map<String, String> headers = sign("EMBED_SESSION", "claims-user",
                System.currentTimeMillis(), UUID.randomUUID().toString(), body);
        MvcResult mvcResult = mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header(InternalServiceAuthHeaders.CALLER, headers.get(InternalServiceAuthHeaders.CALLER))
                        .header(InternalServiceAuthHeaders.TIMESTAMP, headers.get(InternalServiceAuthHeaders.TIMESTAMP))
                        .header(InternalServiceAuthHeaders.NONCE, headers.get(InternalServiceAuthHeaders.NONCE))
                        .header(InternalServiceAuthHeaders.IDENTITY_SOURCE,
                                headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE))
                        .header(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID))
                        .header(InternalServiceAuthHeaders.IDENTITY_USER_ID,
                                headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID))
                        .header(InternalServiceAuthHeaders.BODY_SHA256,
                                headers.get(InternalServiceAuthHeaders.BODY_SHA256))
                        .header(InternalServiceAuthHeaders.SIGNATURE, headers.get(InternalServiceAuthHeaders.SIGNATURE))
                        .content(body))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(mvcResult)).andExpect(status().isOk());

        assertNotNull(captured.get());
        assertTrue(captured.get().userTrusted());
        assertEquals("claims-user", captured.get().userId());
        assertEquals("orders", captured.get().projectCode());
        assertEquals(WorkflowExecutionIdentity.Source.EMBED_SESSION, captured.get().source());
    }

    @Test
    void signedInternalStreamPassesControlTimingAfterAuth() throws Exception {
        AtomicReference<TrustedControlTiming> capturedTiming = new AtomicReference<>();
        AtomicReference<Map<String, Object>> capturedBody = new AtomicReference<>();
        when(executionService.execute(any(), anyBoolean(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            capturedBody.set(inv.getArgument(0));
            capturedTiming.set(inv.getArgument(5));
            return Map.of("success", true, "answer", "stream-ok", "sessionId", "s1",
                    "metadata", Map.of("traceId", "t1"));
        });
        byte[] body = bodyBytesWithTiming("EMBED_SESSION", "claims-user", "你好",
                Map.of(
                        "control.sessionLookupMs", 12,
                        "control.userMessageAuditMs", 3,
                        "control.preRuntimeMs", 18));
        Map<String, String> headers = sign("EMBED_SESSION", "claims-user",
                System.currentTimeMillis(), UUID.randomUUID().toString(), body);
        MvcResult mvcResult = mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header(InternalServiceAuthHeaders.CALLER, headers.get(InternalServiceAuthHeaders.CALLER))
                        .header(InternalServiceAuthHeaders.TIMESTAMP, headers.get(InternalServiceAuthHeaders.TIMESTAMP))
                        .header(InternalServiceAuthHeaders.NONCE, headers.get(InternalServiceAuthHeaders.NONCE))
                        .header(InternalServiceAuthHeaders.IDENTITY_SOURCE,
                                headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE))
                        .header(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID))
                        .header(InternalServiceAuthHeaders.IDENTITY_USER_ID,
                                headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID))
                        .header(InternalServiceAuthHeaders.BODY_SHA256,
                                headers.get(InternalServiceAuthHeaders.BODY_SHA256))
                        .header(InternalServiceAuthHeaders.SIGNATURE, headers.get(InternalServiceAuthHeaders.SIGNATURE))
                        .content(body))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(mvcResult)).andExpect(status().isOk());

        assertNotNull(capturedTiming.get());
        assertEquals(12L, capturedTiming.get().sessionLookupMs());
        assertEquals(3L, capturedTiming.get().userMessageAuditMs());
        assertEquals(18L, capturedTiming.get().preRuntimeMs());
        assertFalse(capturedBody.get().containsKey("controlTiming"));
    }

    @Test
    void signedInternalStreamEmitsApprovalUiBeforeCompletingWaitingTurn() throws Exception {
        Map<String, Object> uiRequest = Map.of(
                "schemaVersion", "1.0",
                "interactionId", "approval-1",
                "component", "confirm",
                "message", "请确认停用班组3");
        when(executionService.execute(any(), anyBoolean(), any(), any(), any(), any(), any())).thenReturn(Map.of(
                "success", false,
                "answer", "请确认是否停用班组3",
                "sessionId", "s-approval",
                "uiRequest", uiRequest,
                "metadata", Map.of(
                        "code", "SUPERVISOR_CONFIRMATION_REQUIRED",
                        "interactionPending", true,
                        "interactionId", "approval-1")));
        byte[] body = bodyBytes("EMBED_SESSION", "claims-user", "请停用班组3");
        Map<String, String> headers = sign("EMBED_SESSION", "claims-user",
                System.currentTimeMillis(), UUID.randomUUID().toString(), body);

        MvcResult mvcResult = mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header(InternalServiceAuthHeaders.CALLER, headers.get(InternalServiceAuthHeaders.CALLER))
                        .header(InternalServiceAuthHeaders.TIMESTAMP, headers.get(InternalServiceAuthHeaders.TIMESTAMP))
                        .header(InternalServiceAuthHeaders.NONCE, headers.get(InternalServiceAuthHeaders.NONCE))
                        .header(InternalServiceAuthHeaders.IDENTITY_SOURCE,
                                headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE))
                        .header(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID))
                        .header(InternalServiceAuthHeaders.IDENTITY_USER_ID,
                                headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID))
                        .header(InternalServiceAuthHeaders.BODY_SHA256,
                                headers.get(InternalServiceAuthHeaders.BODY_SHA256))
                        .header(InternalServiceAuthHeaders.SIGNATURE, headers.get(InternalServiceAuthHeaders.SIGNATURE))
                        .content(body))
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult completed = mockMvc.perform(asyncDispatch(mvcResult))
                .andExpect(status().isOk())
                .andReturn();

        String streamed = completed.getResponse().getContentAsString();
        assertTrue(streamed.contains("event:ui.requested"));
        assertTrue(streamed.contains("event:turn.waiting"));
        assertTrue(streamed.contains("event:execution.completed"));
        assertFalse(streamed.contains("event:execution.error"));
        assertTrue(streamed.indexOf("event:ui.requested") < streamed.indexOf("event:execution.completed"));
    }

    @Test
    void unsignedInternalStreamWithControlTimingNeverCallsExecute() throws Exception {
        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(bodyBytesWithTiming("EMBED_SESSION", "claims-user", "hi",
                                Map.of("control.sessionLookupMs", 987654))))
                .andExpect(status().isUnauthorized());
        org.mockito.Mockito.verifyNoInteractions(executionService);
    }

    @Test
    void debugConfigTargetIsHonouredOnlyForPlatformConsoleIdentity() throws Exception {
        assertEquals(12L, streamDebugTarget("AGENT"));
        assertEquals(null, streamDebugTarget("EMBED_SESSION"));
    }

    private Long streamDebugTarget(String source) throws Exception {
        AtomicReference<Long> captured = new AtomicReference<>(-1L);
        AtomicReference<Map<String, Object>> capturedBody = new AtomicReference<>();
        when(executionService.execute(any(), anyBoolean(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            capturedBody.set(inv.getArgument(0));
            captured.set(inv.getArgument(6));
            return Map.of("success", true, "answer", "ok", "sessionId", "s1");
        });
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("agentId", "demo");
        runtimeBody.put("message", "hi");
        runtimeBody.put(RuntimeAgentExecutionService.DEBUG_CONFIG_VERSION_KEY, 12);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("body", runtimeBody);
        payload.put("identity", Map.of("source", source, "userId", "u1", "projectCode", "orders"));
        byte[] body = objectMapper.writeValueAsBytes(payload);
        Map<String, String> headers = sign(source, "u1", System.currentTimeMillis(), UUID.randomUUID().toString(), body);
        var builder = post(PATH).contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM).content(body);
        headers.forEach(builder::header);
        MvcResult mvcResult = mockMvc.perform(builder).andExpect(request().asyncStarted()).andReturn();
        mockMvc.perform(asyncDispatch(mvcResult)).andExpect(status().isOk());
        assertFalse(capturedBody.get().containsKey(RuntimeAgentExecutionService.DEBUG_CONFIG_VERSION_KEY));
        return captured.get();
    }

    private Map<String, String> sign(String source, String userId, long timestamp, String nonce, byte[] body) {
        return sign(PATH, source, userId, timestamp, nonce, body);
    }

    @Test void hostedExecutionRequiresSignedSourceAndKeepsItsEntryGrantOutOfModelInput() throws Exception {
        String path = "/internal/runtime/agents/execute";
        String user = "platform-user:7";
        var grant = new com.enterprise.ai.common.agent.HostedAgentAccess("d".repeat(32), "embed-" + "e".repeat(32),
                java.time.Instant.now().plusSeconds(600).getEpochSecond(), java.util.List.of("WMS"));
        byte[] bytes = objectMapper.writeValueAsBytes(Map.of("identity",Map.of("source","HOSTED_APP","userId",user),
                "body",Map.of("userId",user,"agentId","bot","agentConfigVersionId",20,"entryType","HOSTED_APP",
                        "message","stock","hostAccess",grant,"sessionId","other","projectCode","hr","roles",java.util.List.of("admin"))));
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(bytes);
        sign(path, "HOSTED_APP", user, System.currentTimeMillis(), UUID.randomUUID().toString(), bytes).forEach(request::header);
        when(executionService.execute(any(), anyBoolean(), any(), any(), any())).thenAnswer(inv -> {
            WorkflowExecutionIdentity identity = inv.getArgument(4);
            assertEquals(grant, identity.hostAccess());
            assertTrue(identity.isPersonal());
            assertFalse(identity.projectTrusted());
            Map<String,Object> body = inv.getArgument(0);
            assertEquals(Map.of("userId",user,"agentId","bot","entryType","HOSTED_APP","message","stock","tenantId","default",
                    "roles",java.util.List.of()),body);
            return Map.of("success", true);
        });
        mockMvc.perform(request).andExpect(status().isOk());
        var forged = post(path).contentType(MediaType.APPLICATION_JSON).content(bytes);
        sign(path,"PERSONAL_APP",user,System.currentTimeMillis(),UUID.randomUUID().toString(),bytes).forEach(forged::header);
        mockMvc.perform(forged).andExpect(status().isUnauthorized());
        var stream = post(PATH).contentType(MediaType.APPLICATION_JSON).content(bytes);
        sign("HOSTED_APP", user, System.currentTimeMillis(), UUID.randomUUID().toString(), bytes).forEach(stream::header);
        mockMvc.perform(stream).andExpect(status().isUnauthorized());
        verify(executionService).execute(any(), anyBoolean(), any(), any(), any());
    }

    @Test void personalExecutionRequiresSignedSourceAndNeverAcceptsSessionOrRolesFromTheBody() throws Exception {
        String path = "/internal/runtime/agents/execute";
        String user = "platform-user:7";
        byte[] bytes = objectMapper.writeValueAsBytes(Map.of("identity", Map.of("source", "PERSONAL_APP", "userId", user),
                "body", Map.of("userId", user, "agentId", "bot", "agentConfigVersionId", 20,
                        "entryType", "PERSONAL_APP", "sessionId", "stale", "message", "orders", "roles", java.util.List.of("root"))));
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(bytes);
        sign(path, "PERSONAL_APP", user, System.currentTimeMillis(), UUID.randomUUID().toString(), bytes)
                .forEach(request::header);
        when(executionService.execute(any(), anyBoolean(), any(), any(), any())).thenAnswer(inv -> {
            WorkflowExecutionIdentity identity = inv.getArgument(4);
            assertTrue(identity.isPersonal());
            assertEquals("bot", identity.personalRootId());
            assertEquals(20L, identity.personalVersionId());
            Map<String,Object> body = inv.getArgument(0);
            assertFalse(body.containsKey("sessionId"));
            assertEquals(java.util.List.of(), body.get("roles"));
            return Map.of("success", true);
        });
        mockMvc.perform(request).andExpect(status().isOk());
        var forged = post(path).contentType(MediaType.APPLICATION_JSON).content(bytes);
        sign(path, "AGENT", user, System.currentTimeMillis(), UUID.randomUUID().toString(), bytes).forEach(forged::header);
        mockMvc.perform(forged).andExpect(status().isUnauthorized());
        var stream = post(PATH).contentType(MediaType.APPLICATION_JSON).content(bytes);
        sign("PERSONAL_APP", user, System.currentTimeMillis(), UUID.randomUUID().toString(), bytes).forEach(stream::header);
        mockMvc.perform(stream).andExpect(status().isUnauthorized());
        verify(executionService).execute(any(), anyBoolean(), any(), any(), any());
    }

    private Map<String, String> sign(String path, String source, String userId, long timestamp, String nonce, byte[] body) {
        String digest = InternalServiceHmac.bodySha256Hex(body);
        String canonical = InternalServiceHmac.canonical(
                "POST", path, InternalServiceAuthHeaders.CALLER_CONTROL, source, "default", userId,
                String.valueOf(timestamp), nonce, digest);
        String signature = InternalServiceHmac.sign(SECRET, canonical);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_CONTROL);
        headers.put(InternalServiceAuthHeaders.TIMESTAMP, String.valueOf(timestamp));
        headers.put(InternalServiceAuthHeaders.NONCE, nonce);
        headers.put(InternalServiceAuthHeaders.IDENTITY_SOURCE, source);
        headers.put(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, "default");
        headers.put(InternalServiceAuthHeaders.IDENTITY_USER_ID, userId);
        headers.put(InternalServiceAuthHeaders.BODY_SHA256, digest);
        headers.put(InternalServiceAuthHeaders.SIGNATURE, signature);
        return headers;
    }

    private byte[] bodyBytes(String source, String userId, String message) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("body", Map.of("agentId", "demo", "message", message, "userId", "attacker"));
        payload.put("identity", Map.of("source", source, "userId", userId, "projectCode", "orders"));
        return objectMapper.writeValueAsBytes(payload);
    }

    private byte[] bodyBytesWithTiming(String source, String userId, String message,
                                       Map<String, Object> controlTiming) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("agentId", "demo");
        body.put("message", message);
        body.put("userId", "attacker");
        body.put("controlTiming", controlTiming);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("body", body);
        payload.put("identity", Map.of("source", source, "userId", userId, "projectCode", "orders"));
        return objectMapper.writeValueAsBytes(payload);
    }
}

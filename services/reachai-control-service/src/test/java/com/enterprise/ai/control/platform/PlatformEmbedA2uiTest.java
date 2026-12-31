package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.runtime.A2uiNegotiation;
import com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway;
import com.enterprise.ai.control.runtime.SseStreamRelay;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlatformEmbedA2uiTest {
    private static final String ID = "aui_" + "a".repeat(32);
    private static final String AUTH = "Bearer token";
    private static final Map<String, Object> UI = Map.of(
            "interactionId", ID, "component", "a2ui", "type", "AGENT_INPUT",
            "behavior", Map.of("blocking", true), "extension", Map.of("a2ui", Map.of("messages",
                    List.of(Map.of("version", "1.0", "createSurface", Map.of("surfaceId", "s"))))));
    private static final Map<String, Object> PENDING = Map.of("metadata", Map.of("code", "AGENT_INPUT_REQUIRED"),
            "answer", "请选择", "uiRequest", UI, "success", false);
    private final ObjectMapper json = new ObjectMapper();
    private final PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
    private final PlatformEmbedTurnLeaseService turns = mock(PlatformEmbedTurnLeaseService.class);
    private final PlatformEmbedChatEventService events = mock(PlatformEmbedChatEventService.class);
    private final RuntimeTrustedAgentExecutionGateway gateway = mock(RuntimeTrustedAgentExecutionGateway.class);
    private final PlatformEmbedTurnLeaseService.TurnAdmission admission =
            new PlatformEmbedTurnLeaseService.TurnAdmission(7L, 11L, 1L);
    private PlatformEmbedPublicController controller;

    @BeforeEach
    void setUp() {
        var tokens = mock(PlatformEmbedTokenService.class);
        var claims = new PlatformEmbedTokenClaims();
        claims.setExternalUserId("employee");
        claims.setAgentId("a");
        claims.setProjectCode("p"); claims.setAppId("p");
        claims.setTenantId("default");
        claims.setRoles(List.of("reader"));
        when(tokens.verify("token")).thenReturn(claims);
        var sessions = mock(PlatformEmbedSessionService.class);
        session.setSessionId("chat"); session.setAgentId("a"); session.setTenantId("default");
        session.setProjectCode("p"); session.setAppId("p"); session.setExternalUserId("employee");
        when(sessions.requireActiveSession("chat", claims)).thenReturn(session);
        when(turns.admitMessage(eq(session), any())).thenReturn(admission);
        when(turns.resumeInteraction(session, ID)).thenReturn(admission);
        when(turns.waiting(session, admission, ID)).thenReturn(true);
        when(turns.recordWaitingAnswer(eq(session), eq(admission), any(), any(), any())).thenReturn(true);
        when(turns.completeAndRecord(eq(session), eq(admission), any(), any(), any())).thenReturn(true);
        var relay = new PlatformEmbedStreamRelay(gateway, json);
        controller = new PlatformEmbedPublicController(tokens, sessions, events, null, null, gateway, relay, null);
        PlatformEmbedPublicControllerTest.bindActiveEmployee(controller);
        controller.setTurnLeaseService(turns);
    }

    @Test
    void disabledEmployeeCannotUseSignedClaims() {
        controller.setBusinessUserSyncService(mock(com.enterprise.ai.control.identity.BusinessUserSyncService.class));
        assertEquals(401, controller.chatOptions("Bearer token").getStatusCode().value());
        verifyNoInteractions(gateway);
    }

    @Test
    void optionsAreBoundToTokenBeforeFirstMessageAndOnlyExposePublicFields() throws Exception {
        assertEquals(401, controller.chatOptions(null).getStatusCode().value());
        verifyNoInteractions(gateway);
        when(gateway.chatOptions(argThat(body -> "a".equals(body.get("agentId"))
                && "p".equals(body.get("projectCode")) && List.of("reader").equals(body.get("roles"))),
                eq("EMBED_SESSION"), eq("default"), eq("employee"), notNull())).thenReturn(
                ResponseEntity.ok(Map.of("personalMemoryEnabled", true, "modelSelectionMode", "LIMITED",
                        "defaultModelInstanceId", "m2", "private", true,
                        "models", List.of(Map.of("id","m2","name","第二个","connection","private")))));
        var response = controller.chatOptions(AUTH);
        assertEquals("no-store", response.getHeaders().getCacheControl());
        var options = response.getBody().getData();
        assertTrue(options.personalMemoryEnabled());
        assertEquals("LIMITED",options.modelSelectionMode());
        assertEquals("第二个", options.models().get(0).name());
        assertFalse(json.writeValueAsString(options).contains("private"));
        verifyNoInteractions(turns);
    }

    @Test
    void invalidModelTypeFailsBeforeAdmissionAndRuntimeDenialsAreSafe() throws Exception {
        var malformed = json.readValue("""
                {"message":"查","modelInstanceId":["m1"]}
                """, PlatformEmbedPublicController.EmbedChatMessageRequest.class);
        assertEquals(400,controller.sendMessage("chat", AUTH, malformed).getStatusCode().value());
        assertEquals(400,controller.streamMessage("chat", AUTH, malformed).getStatusCode().value());
        verifyNoInteractions(turns, gateway);
        var denied = json.readValue("""
                {"message":"查","modelInstanceId":"m3"}
                """, PlatformEmbedPublicController.EmbedChatMessageRequest.class);
        when(gateway.executeTrusted(any(),eq("EMBED_SESSION"),any(),any(),any())).thenReturn(
                ResponseEntity.ok(Map.of("success",false,"metadata",Map.of("code","AGENT_MODEL_UNAVAILABLE"))));
        var response = controller.sendMessage("chat",AUTH,denied);
        assertEquals(422,response.getStatusCode().value());
        assertTrue(json.writeValueAsString(response.getBody()).contains("AGENT_MODEL_UNAVAILABLE"));
    }

    @Test
    void jsonBindsInputAndForwardsActionsWithIdempotencyWhileDisplayCompletes() throws Exception {
        var message = json.readValue("""
                {"message":"查询","a2uiVersion":"1.0","userId":"spoof","modelInstanceId":"m2","skipMemory":true,"usePersonalMemory":true}
                """, PlatformEmbedPublicController.EmbedChatMessageRequest.class);
        Map<String, Object> display = Map.of("answer", "结果", "uiRequest", Map.of("type", "AGENT_DISPLAY",
                "component", "a2ui", "interactionId", ID, "behavior", Map.of("blocking", false)));
        when(gateway.executeTrusted(any(), eq("EMBED_SESSION"), eq("default"), eq("employee"), any()))
                .thenReturn(ResponseEntity.ok(PENDING)).thenReturn(ResponseEntity.ok(display));
        var first = controller.sendMessage("chat", AUTH, message);
        assertEquals(UI, first.getBody().getData().uiRequest());
        verify(turns).waiting(session, admission, ID);
        verify(gateway).executeTrusted(argThat(b -> b.get("a2uiVersion") == A2uiNegotiation.V1
                && "m2".equals(b.get("modelInstanceId")) && Boolean.TRUE.equals(b.get("skipMemory")) && !b.containsKey("usePersonalMemory")
                && "employee".equals(b.get("userId"))), eq("EMBED_SESSION"), any(), eq("employee"), any());
        var submit = json.readValue("""
                {"a2uiVersion":"1.0","action":"submit","values":{"a2ui":{"version":"1.0","action":{"name":"submit",
                "surfaceId":"s","sourceComponentId":"choice","timestamp":"2026-01-01T00:00:00Z","context":{"x":"1"}}}},
                "idempotencyKey":"retry-1"}
                """, PlatformEmbedPublicController.EmbedInteractionSubmitRequest.class);
        var response = controller.submitInteraction("chat", ID, AUTH, submit);
        assertEquals(display.get("uiRequest"), response.getBody().getData().uiRequest());
        verify(gateway).executeTrusted(argThat(b -> b.get("a2uiVersion") == A2uiNegotiation.V1
                && !b.containsKey("skipMemory") && !b.containsKey("modelInstanceId")
                && ID.equals(b.get("interactionId")) && "retry-1".equals(b.get("idempotencyKey"))
                && Map.of("action", "submit", "values", submit.values()).equals(b.get("uiSubmit"))),
                eq("EMBED_SESSION"), any(), eq("employee"), any());
        verify(turns).completeAndRecord(session, admission, "结果", display, null);
    }

    @Test
    void streamPersistsInputBeforeShowingItAndAllowsCancellation() throws Exception {
        doAnswer(invocation -> {
            Map<String, Object> body = invocation.getArgument(0);
            assertSame(A2uiNegotiation.V1, body.get("a2uiVersion"));
            assertEquals(!body.containsKey("interactionId"), Boolean.TRUE.equals(body.get("skipMemory")));
            assertEquals(body.containsKey("interactionId") ? null : "m2", body.get("modelInstanceId"));
            ByteArrayOutputStream output = invocation.getArgument(5);
            SseStreamRelay.FrameHandler handler = invocation.getArgument(6);
            if (body.containsKey("interactionId")) {
                assertEquals(Map.of("action", "cancel", "values", Map.of()), body.get("uiSubmit"));
                handler.handle("execution.completed", "{\"answer\":\"已取消\"}", output);
            } else {
                handler.handle("ui.requested", json.writeValueAsString(UI), output);
                assertEquals(0, output.size());
                handler.handle("execution.completed", json.writeValueAsString(PENDING), output);
            }
            return null;
        }).when(gateway).streamTrusted(any(), eq("EMBED_SESSION"), eq("default"), eq("employee"), any(), any(), any());
        var output = new ByteArrayOutputStream();
        controller.streamMessage("chat", AUTH,
                new PlatformEmbedPublicController.EmbedChatMessageRequest("查", null, null, null, null, "1.0",
                        null, json.getNodeFactory().booleanNode(true), json.getNodeFactory().textNode("m2")))
                .getBody().writeTo(output);
        verify(turns).waiting(session, admission, ID);
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("event: ui.requested"));
        controller.streamSubmitInteraction("chat", ID, AUTH,
                new PlatformEmbedPublicController.EmbedInteractionSubmitRequest("cancel", Map.of(), "key", "1.0"))
                .getBody().writeTo(output);
        verify(turns).completeAndRecord(eq(session), eq(admission), eq("已取消"), any(), any());
    }

    @Test
    void badNegotiationCannotClaimInputAndRuntimeValidationIsRetryable() {
        var invalid = new PlatformEmbedPublicController.EmbedInteractionSubmitRequest("submit", Map.of());
        assertEquals(400, controller.submitInteraction("chat", ID, AUTH, invalid).getStatusCode().value());
        verify(turns, never()).resumeInteraction(any(), any());
        when(gateway.executeTrusted(any(), eq("EMBED_SESSION"), eq("default"), eq("employee"), any()))
                .thenReturn(ResponseEntity.badRequest().body(Map.of("metadata", Map.of("code", "AGENT_INPUT_INVALID"))));
        var response = controller.submitInteraction("chat", ID, AUTH,
                new PlatformEmbedPublicController.EmbedInteractionSubmitRequest("submit", Map.of(), "key", "1.0"));
        verify(turns).agentInputRejected(session, admission, "AGENT_INPUT_INVALID");
        assertEquals("AGENT_INPUT_INVALID", response.getBody().getData().metadata().get("code"));
    }

    @Test
    void historyReturnsOnlyTheCurrentVerifiedInputOnNegotiatedFirstPage() throws Exception {
        var page = new PlatformEmbedChatEventService.HistoryPage(List.of(), null, "7");
        when(events.history(eq(session), any(), eq(50), any())).thenReturn(page);
        var old = controller.history("chat", AUTH, null, null, 50, null).getBody().getData();
        assertFalse(json.valueToTree(old).has("pendingUiRequest"));
        assertNull(controller.history("chat", AUTH, 4L, 7L, 50, "1.0").getBody().getData().pendingUiRequest());
        verifyNoInteractions(gateway);
        var pending = new PlatformEmbedTurnLeaseService.PendingInput(ID, 11L, 1L);
        when(turns.pendingAgentInput(session, 7L)).thenReturn(pending);
        var serverUi = new java.util.LinkedHashMap<>(UI);
        serverUi.put("traceId", "private");
        when(gateway.activeEmbedInput(argThat(b -> b.get("a2uiVersion") == A2uiNegotiation.V1
                && ID.equals(b.get("interactionId")) && "chat".equals(b.get("sessionId"))
                && List.of("reader").equals(b.get("roles"))), eq("default"), eq("employee"), any()))
                .thenReturn(new RuntimeTrustedAgentExecutionGateway.ActiveInput(false,
                        Map.of("uiRequest", serverUi, "internal", "hidden")));
        var current = controller.history("chat", AUTH, null, null, 50, "1.0").getBody().getData();
        assertEquals(UI, current.pendingUiRequest());
        var fields = List.of(Map.of("key","month","kind","month"));
        var base = (Map<?,?>) UI.get("extension");
        serverUi.put("extension", Map.of("a2ui", base.get("a2ui"), "private", true,
                "typedInput", Map.of("version","1.0","fields",fields,"binding","private")));
        var restored = controller.history("chat", AUTH, null, null, 50, "1.0").getBody().getData();
        assertEquals(Map.of("a2ui",base.get("a2ui"),"typedInput",Map.of("version","1.0","fields",fields)),
                restored.pendingUiRequest().get("extension"));
        when(turns.pendingAgentInput(session, 7L)).thenReturn(pending).thenReturn(null);
        assertNull(controller.history("chat", AUTH, null, null, 50, "1.0").getBody().getData().pendingUiRequest());
    }

    @Test
    void unavailableInputDoesNotReleaseLeaseButConfirmedExpiryDoes() {
        var page = new PlatformEmbedChatEventService.HistoryPage(List.of(), null, "7");
        when(events.history(eq(session), any(), eq(50), any())).thenReturn(page);
        var pending = new PlatformEmbedTurnLeaseService.PendingInput(ID, 11L, 1L);
        when(turns.pendingAgentInput(session, 7L)).thenReturn(pending);
        when(gateway.activeEmbedInput(any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("not reachable"))
                .thenReturn(RuntimeTrustedAgentExecutionGateway.ActiveInput.UNAVAILABLE)
                .thenReturn(new RuntimeTrustedAgentExecutionGateway.ActiveInput(true, Map.of()));
        for (int i = 0; i < 2; i++) {
            assertEquals(page, controller.history("chat", AUTH, null, null, 50, "1.0").getBody().getData());
            verify(turns, never()).completeExpiredInput(any(), anyLong(), any());
        }
        assertEquals(page, controller.history("chat", AUTH, null, null, 50, "1.0").getBody().getData());
        verify(turns).completeExpiredInput(session, 7L, pending);
    }
}

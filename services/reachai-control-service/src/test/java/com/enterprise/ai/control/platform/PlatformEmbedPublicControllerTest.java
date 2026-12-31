package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import com.enterprise.ai.control.runtime.EmbedPageObservation;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PlatformEmbedPublicControllerTest {

    @Test
    void embedPayloadsUseOnlyTheCurrentFieldNames() throws Exception {
        var json = new ObjectMapper();
        var principal = json.readValue("""
                {"externalUserId":"u","userName":"employee","displayName":"ignored"}
                """, PlatformEmbedPublicController.BusinessPrincipal.class);
        assertEquals("employee", principal.userName());
        var message = json.readValue("""
                {"content":"not a message","text":"not a message"}
                """, PlatformEmbedPublicController.EmbedChatMessageRequest.class);
        assertEquals(null, message.message());
        var mapping = PlatformEmbedPublicController.class
                .getDeclaredMethods();
        var rebind = java.util.Arrays.stream(mapping).filter(m -> m.getName().equals("rebindPageBridge"))
                .findFirst().orElseThrow().getAnnotation(org.springframework.web.bind.annotation.PostMapping.class);
        assertEquals(List.of("/chat/sessions/{sessionId}/page-bridge/rebind-v2"), List.of(rebind.value()));
    }

    static void bindActiveEmployee(PlatformEmbedPublicController controller) {
        var directory = mock(BusinessUserSyncService.class);
        when(directory.activeBusinessUserId(eq("default"), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(java.util.Optional.of(7L));
        controller.setBusinessUserSyncService(directory);
    }

    private static PlatformEmbedPublicController testController(
            PlatformEmbedTokenService tokens, PlatformEmbedSessionService sessions, PlatformEmbedChatEventService events,
            CapabilityProxyClient capability, RuntimeProxyClient runtime,
            com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway trusted,
            PlatformEmbedStreamRelay relay, PlatformPageActionEventMapper pageEvents) {
        var controller = new PlatformEmbedPublicController(tokens, sessions, events, capability, runtime, trusted, relay, pageEvents);
        PlatformEmbedPublicControllerTest.bindActiveEmployee(controller);
        var leases = mock(PlatformEmbedTurnLeaseService.class);
        when(leases.admitMessage(any(), any())).thenAnswer(call -> {
            long epoch = events.recordUserMessage(call.getArgument(0), call.getArgument(1));
            return new PlatformEmbedTurnLeaseService.TurnAdmission(epoch, 1, 1);
        });
        when(leases.resumeInteraction(any(), any())).thenAnswer(call -> {
            long epoch = events.admitInteraction(call.getArgument(0), call.getArgument(1));
            return new PlatformEmbedTurnLeaseService.TurnAdmission(epoch, 1, 1);
        });
        when(leases.completeAndRecord(any(), any(), any(), any(), any())).thenAnswer(call -> {
            PlatformEmbedTurnLeaseService.TurnAdmission a = call.getArgument(1);
            events.recordAssistantMessage(call.getArgument(0), call.getArgument(2), call.getArgument(3), call.getArgument(4), a.epoch());
            return true;
        });
        when(leases.waiting(any(), any(), any())).thenAnswer(call -> {
            PlatformEmbedTurnLeaseService.TurnAdmission a = call.getArgument(1);
            events.bindInteraction(call.getArgument(0), call.getArgument(2), a.epoch());
            return true;
        });
        when(leases.recordWaitingAnswer(any(), any(), any(), any(), any())).thenAnswer(call -> {
            PlatformEmbedTurnLeaseService.TurnAdmission a = call.getArgument(1);
            events.recordAssistantMessage(call.getArgument(0), call.getArgument(2), call.getArgument(3), call.getArgument(4), a.epoch());
            return true;
        });
        controller.setTurnLeaseService(leases);
        controller.setContextClearService(mock(PlatformEmbedContextClearService.class));
        if (org.mockito.Mockito.mockingDetails(sessions).isMock()) {
            org.mockito.Mockito.doAnswer(call -> sessions.requireActiveSession(call.getArgument(0), call.getArgument(1)))
                    .when(sessions).requireActiveSessionForNavigationRebind(any(), any());
        }
        return controller;
    }

    @Test
    void routeParametersMatchOneNonemptySegmentWithoutRegexExpansion() {
        assertTrue(PlatformEmbedPublicController.routeMatches("/goods/detail/{goodsId}", "/goods/detail/10161"));
        assertTrue(PlatformEmbedPublicController.routeMatches("/goods/detail/:goodsId", "/goods/detail/10161/"));
        assertFalse(PlatformEmbedPublicController.routeMatches("/goods/detail/{goodsId}", "/goods/detail/"));
        assertFalse(PlatformEmbedPublicController.routeMatches("/goods/detail/{goodsId}", "/goods/detail/10161/extra"));
        assertFalse(PlatformEmbedPublicController.routeMatches("/goods/detail/{goodsId}", "/goods/detail/10161/extra/"));
        assertFalse(PlatformEmbedPublicController.routeMatches("/goods/detail/{goodsId}.html", "/goods/detail/10161xhtml"));
        assertFalse(PlatformEmbedPublicController.routeMatches("/goods/detail/{goodsId}", "/other/detail/10161"));
    }

    @Test
    void embedContextClearUsesVerifiedSessionOwnerAndPropagatesRuntimeFailure() {
        var properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        var tokens = new PlatformEmbedTokenService(new ObjectMapper(), properties);
        var sessions = mock(PlatformEmbedSessionService.class);
        var gateway = mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class);
        var controller = testController(tokens, sessions, mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class), gateway,
                mock(PlatformEmbedStreamRelay.class), mock(PlatformPageActionEventMapper.class));
        String token = tokens.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default").appId("erp").projectCode("erp").agentId("bot")
                .pageInstanceId("page-1").origin("http://localhost:5173")
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "user-1", "user-1", "Employee", List.of(), Map.of())).build()).token();
        var session = new PlatformEmbedSessionEntity();
        session.setSessionId("session-1"); session.setTenantId("default");
        session.setProjectCode("erp"); session.setExternalUserId("user-1");
        when(sessions.requireActiveSession(eq("session-1"), any())).thenReturn(session);
        when(gateway.clearTrusted(eq("session-1"), eq("EMBED_SESSION"), eq("default"), eq("user-1"), any()))
                .thenReturn(ResponseEntity.status(HttpStatus.CONFLICT).build());
        assertEquals(HttpStatus.CONFLICT, controller.clearSessionContext("session-1", "Bearer " + token).getStatusCode());
        verify(gateway).clearTrusted(eq("session-1"), eq("EMBED_SESSION"), eq("default"), eq("user-1"),
                argThat(owner -> "BUSINESS:erp".equals(owner.ownerDomain())));
        assertEquals(HttpStatus.UNAUTHORIZED, controller.clearSessionContext("session-1", "Bearer invalid").getStatusCode());
        verify(gateway, times(1)).clearTrusted(any(), any(), any(), any(), any());
    }

    @Test
    void hostedExchangeUsesVerifiedProjectAndSendsOnlyTheTextWithoutProjectHistory() throws Exception {
        var properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        var tokens = new PlatformEmbedTokenService(new ObjectMapper(), properties, mock(PlatformEmbedBusinessSessionRevocation.class));
        var sessions = mock(PlatformEmbedSessionService.class);
        var events = mock(PlatformEmbedChatEventService.class);
        var capability = mock(CapabilityProxyClient.class);
        var runtime = mock(RuntimeProxyClient.class);
        var trusted = mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class);
        var relay = mock(PlatformEmbedStreamRelay.class);
        var controller = testController(tokens, sessions, events, capability, runtime, trusted, relay, mock(PlatformPageActionEventMapper.class));
        var hosted = mock(HostedAgentEntry.class);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "hosted", hosted);
        var verifier = mock(CapabilityProjectRequestVerificationGateway.class);
        controller.setProjectRequestVerifier(verifier);
        when(capability.verifyEmbedTokenExchange(any(),any(),any(),any(),any())).thenReturn(ResponseEntity.ok(Map.of("tokenTtlSeconds",600)));
        when(runtime.listEmbedAgentIdentities("erp","embed-identity")).thenReturn(ResponseEntity.ok(List.of()));
        var grant = new EmbedApplicationGrants.Grant("a".repeat(32),1,"erp","bot",20,"EMBED","https://erp.example",
                List.of(7L),List.of("WMS"),"ACTIVE",1,2L,List.of());
        var login = "s".repeat(32);
        when(hosted.permit("erp","EMBED",grant.origin(),"default","employee",login,"bot"))
                .thenReturn(new HostedAgentEntry.Permit(grant,7,"Stock"));
        var request = new PlatformEmbedPublicController.EmbedTokenExchangeRequest("erp","bot","page","page-1","/",
                grant.origin(), new PlatformEmbedPublicController.BusinessPrincipal("employee","forged","Alice",
                List.of("admin"),Map.of("userId",77)),login,java.time.Instant.now().plusSeconds(90).getEpochSecond());
        var response = exchange(controller,"key",null,"1",null,"nonce",null,"signature",null,request);
        verify(verifier).verify(any());
        verify(capability).verifyEmbedTokenExchange(any(),any(),any(),any(),any());
        assertEquals(HttpStatus.OK,response.getStatusCode());
        var token = response.getBody().getData().token();
        var claims = tokens.verifyHosted(token);
        assertEquals(7L,claims.getHostUserId());
        assertEquals(grant.appId(),claims.getAppId());
        assertEquals("employee",claims.getGlobalUserId());
        assertTrue(claims.getRoles().isEmpty() && claims.getAttributes().isEmpty());
        var session = new PlatformEmbedSessionEntity();
        session.setSessionId("session");
        when(sessions.requireActiveSession(eq("session"),any())).thenReturn(session);
        when(hosted.run(eq(session),any(),eq("stock"),org.mockito.ArgumentMatchers.isNull())).thenReturn("3 units");
        var text = new PlatformEmbedPublicController.EmbedChatMessageRequest("stock",List.of(),null,
                new ObjectMapper().valueToTree(Map.of("projectCode","forged")));
        String auth = "Bearer " + token;
        var answer = controller.sendMessage("session",auth,text).getBody().getData();
        assertEquals("3 units",answer.answer());
        assertTrue(answer.metadata().isEmpty() && answer.toolCalls().isEmpty());
        var output = new ByteArrayOutputStream();
        controller.streamMessage("session",auth,text).getBody().writeTo(output);
        assertTrue(output.toString().contains("3 units"));
        assertFalse(output.toString().contains("forged"));
        assertEquals(HttpStatus.BAD_REQUEST,controller.sendMessage("session",auth,
                new PlatformEmbedPublicController.EmbedChatMessageRequest("stock",List.of("other"))).getStatusCode());
        assertTrue(controller.history("session",auth,null,null,20,null).getBody().getData().messages().isEmpty());
        verifyNoInteractions(events,relay,trusted);
    }

    @Test
    void exchangeAppliesTheSignedHostExpiryToTheIssuedToken() {
        var properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        var tokens = new PlatformEmbedTokenService(new ObjectMapper(), properties,
                java.time.Clock.fixed(java.time.Instant.ofEpochSecond(1000), java.time.ZoneOffset.UTC));
        var capability = mock(CapabilityProxyClient.class);
        var runtime = mock(RuntimeProxyClient.class);
        var controller = testController(tokens, mock(PlatformEmbedSessionService.class),
                mock(PlatformEmbedChatEventService.class), capability, runtime,
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), mock(PlatformPageActionEventMapper.class));
        controller.setProjectRequestVerifier(mock(CapabilityProjectRequestVerificationGateway.class));
        when(capability.verifyEmbedTokenExchange(any(), any(), any(), any(), any()))
                .thenReturn(ResponseEntity.ok(Map.of("tokenTtlSeconds", 600)));
        when(runtime.listEmbedAgentIdentities("erp", "embed-identity")).thenReturn(ResponseEntity.ok((Object) List.of(Map.of(
                "id", "agent", "keySlug", "bot", "projectCode", "erp", "enabled", true))));
        var request = new PlatformEmbedPublicController.EmbedTokenExchangeRequest("erp", "bot", "page",
                "page-1", "/", "http://localhost", new PlatformEmbedPublicController.BusinessPrincipal(
                "user", "user", "User", List.of(), Map.of()), null, 1030L);
        var response = exchange(controller, "key", null, "1", null, "nonce", null, "signature", null, request);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(30, response.getBody().getData().expiresIn());
        assertEquals(1030, tokens.verify(response.getBody().getData().token()).getExpiresAt());
        assertEquals(null, tokens.verify(response.getBody().getData().token()).getSdkInstanceBinding());
    }

    @Test
    void exchangeDistinguishesPolicyDenialFromUnavailableDependencies() {
        var capability = mock(CapabilityProxyClient.class);
        var runtime = mock(RuntimeProxyClient.class);
        var controller = testController(mock(PlatformEmbedTokenService.class),
                mock(PlatformEmbedSessionService.class), mock(PlatformEmbedChatEventService.class), capability, runtime,
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), mock(PlatformPageActionEventMapper.class));
        controller.setProjectRequestVerifier(mock(CapabilityProjectRequestVerificationGateway.class));
        var request = new PlatformEmbedPublicController.EmbedTokenExchangeRequest("erp", "bot", "page",
                "page-1", "/", "http://localhost", new PlatformEmbedPublicController.BusinessPrincipal(
                "user", "user", "User", List.of(), Map.of()));
        var feignDenial = mock(feign.FeignException.class);
        when(feignDenial.status()).thenReturn(403);
        when(capability.verifyEmbedTokenExchange(any(), any(), any(), any(), any()))
                .thenReturn(ResponseEntity.status(HttpStatus.FORBIDDEN).build())
                .thenThrow(feignDenial)
                .thenReturn(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build())
                .thenThrow(new IllegalStateException("sensitive upstream details"))
                .thenReturn(ResponseEntity.ok(Map.of("tokenTtlSeconds", 600)));
        when(runtime.listEmbedAgentIdentities("erp", "embed-identity"))
                .thenThrow(new IllegalStateException("sensitive runtime details"));

        var denied = exchange(controller, "key", null, "1", null, "nonce", null, "signature", null, request);
        var feignDenied = exchange(controller, "key", null, "1", null, "nonce", null, "signature", null, request);
        var serviceAuthUnavailable = exchange(controller, "key", null, "1", null, "nonce", null, "signature", null, request);
        var policyUnavailable = exchange(controller, "key", null, "1", null, "nonce", null, "signature", null, request);
        var runtimeUnavailable = exchange(controller, "key", null, "1", null, "nonce", null, "signature", null, request);

        assertEquals(HttpStatus.FORBIDDEN, denied.getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, feignDenied.getStatusCode());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, serviceAuthUnavailable.getStatusCode());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, policyUnavailable.getStatusCode());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, runtimeUnavailable.getStatusCode());
        assertFalse(policyUnavailable.getBody().getMessage().contains("sensitive"));
        assertFalse(runtimeUnavailable.getBody().getMessage().contains("sensitive"));
    }

    @Test
    void exchangeRejectsAgentWhoseProjectOwnershipIsMissing() {
        var properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        var tokens = new PlatformEmbedTokenService(new ObjectMapper(), properties);
        var capability = mock(CapabilityProxyClient.class);
        var runtime = mock(RuntimeProxyClient.class);
        var controller = testController(tokens, mock(PlatformEmbedSessionService.class),
                mock(PlatformEmbedChatEventService.class), capability, runtime,
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), mock(PlatformPageActionEventMapper.class));
        controller.setProjectRequestVerifier(mock(CapabilityProjectRequestVerificationGateway.class));
        when(capability.verifyEmbedTokenExchange(any(), any(), any(), any(), any()))
                .thenReturn(ResponseEntity.ok(Map.of("tokenTtlSeconds", 600)));
        when(runtime.listEmbedAgentIdentities("erp", "embed-identity")).thenReturn(ResponseEntity.ok((Object) List.of(Map.of(
                "id", "agent", "keySlug", "bot", "enabled", true))));
        var request = new PlatformEmbedPublicController.EmbedTokenExchangeRequest("erp", "bot", "page",
                "page-1", "/", "http://localhost", new PlatformEmbedPublicController.BusinessPrincipal(
                "user", "user", "User", List.of(), Map.of()), null, null);
        assertEquals(HttpStatus.FORBIDDEN,
                exchange(controller, "key", null, "1", null, "nonce", null, "signature", null, request).getStatusCode());
    }

    @Test
    void businessSessionRevocationRequiresBodyBoundProjectAuthentication() {
        var verifier = mock(CapabilityProjectRequestVerificationGateway.class);
        var revocation = mock(PlatformEmbedBusinessSessionRevocation.class);
        var properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        var controller = testController(new PlatformEmbedTokenService(new ObjectMapper(), properties),
                mock(PlatformEmbedSessionService.class), mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), mock(PlatformPageActionEventMapper.class));
        controller.setProjectRequestVerifier(verifier);
        controller.setBusinessSessionRevocation(revocation);
        byte[] body = ("{\"projectCode\":\"erp\",\"businessSessionId\":\""
                + "abcdefghijklmnopqrstuvwxyz0123456789ABCDE\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String digest = InternalServiceHmac.bodySha256Hex(body);
        assertEquals(HttpStatus.FORBIDDEN, controller.revokeBusinessSession(
                "key", "1", "nonce", "wrong", "signature", body).getStatusCode());
        verifyNoInteractions(verifier, revocation);
        assertEquals(HttpStatus.OK, controller.revokeBusinessSession(
                "key", "1", "nonce", digest, "signature", body).getStatusCode());
        verify(verifier).verify(argThat(request -> "erp".equals(request.projectCode())
                && "/api/embed/token/business-session/revoke".equals(request.path())
                && digest.equals(request.bodySha256())));
        verify(revocation).revoke("erp", "abcdefghijklmnopqrstuvwxyz0123456789ABCDE");
        org.mockito.Mockito.reset(verifier, revocation);
        when(verifier.verify(any())).thenThrow(new org.springframework.web.server.ResponseStatusException(
                HttpStatus.UNAUTHORIZED, "invalid signature"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.revokeBusinessSession("key", "1", "nonce", digest, "invalid", body));
        verifyNoInteractions(revocation);
    }

    @Test
    void embedMessageDoesNotPresentRuntimeFailureAsSuccessfulAnswer() {
        PlatformEmbedTokenProperties properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokens = new PlatformEmbedTokenService(new ObjectMapper(), properties);
        PlatformEmbedSessionService sessions = mock(PlatformEmbedSessionService.class);
        PlatformEmbedChatEventService events = mock(PlatformEmbedChatEventService.class);
        var gateway = mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class);
        PlatformEmbedPublicController controller = testController(tokens, sessions, events,
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class), gateway,
                mock(PlatformEmbedStreamRelay.class), mock(PlatformPageActionEventMapper.class));
        String token = tokens.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default").appId("erp").projectCode("erp").agentId("erp-bot")
                .pageInstanceId("page-1").origin("http://localhost:5173")
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "user-1", "user-1", "Employee", List.of(), Map.of()))
                .build()).token();
        PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
        session.setSessionId("session-1");
        session.setProjectCode("erp");
        session.setTenantId("default"); session.setAppId("erp");
        session.setAgentId("erp-bot");
        session.setExternalUserId("user-1");
        when(sessions.requireActiveSession(eq("session-1"), any())).thenReturn(session);
        when(gateway.executeTrusted(any(), eq("EMBED_SESSION"), any(), eq("user-1"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("success", false,
                        "answer", "Agent has no published Supervisor configuration: erp-bot",
                        "metadata", Map.of("code", "RUNTIME_AGENT_CONFIG_NOT_PUBLISHED"))));

        var result = controller.sendMessage("session-1", "Bearer " + token,
                new PlatformEmbedPublicController.EmbedChatMessageRequest("你好"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, result.getStatusCode());
        assertEquals(503, result.getBody().getCode());
        assertEquals("助手未能完成请求，请先核对业务记录，再决定是否重试。", result.getBody().getMessage());
        var interaction = controller.submitInteraction("session-1", "interaction-1", "Bearer " + token,
                new PlatformEmbedPublicController.EmbedInteractionSubmitRequest("confirm", Map.of()));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, interaction.getStatusCode());
        assertEquals(503, interaction.getBody().getCode());
        for (var failure : Map.of("INTERACTIVE_PLANNER_BUDGET", 422, "INTERACTIVE_PLANNER_RESPONSE", 502,
                "INTERACTIVE_PLANNER_TRANSPORT", 503, "INTERACTIVE_PLANNER_TIMEOUT", 504,
                "AGENT_INPUT_RESULT_UNAVAILABLE", 502, "INTERACTIVE_PRESENTATION_INCOMPLETE", 502,
                "SUPERVISOR_PUBLIC_FINAL_TOOL_CALL", 502).entrySet()) {
            when(gateway.executeTrusted(any(), eq("EMBED_SESSION"), any(), eq("user-1"), any()))
                    .thenReturn(ResponseEntity.ok(Map.of("success", false, "answer", "internal detail",
                            "metadata", Map.of("code", failure.getKey(), "diagnostic", "internal detail"))));
            var failed = controller.sendMessage("session-1", "Bearer " + token,
                    new PlatformEmbedPublicController.EmbedChatMessageRequest("查询"));
            assertEquals(failure.getValue(), failed.getStatusCode().value());
            assertEquals(failure.getValue(), failed.getBody().getCode());
            assertEquals(Map.of("code", failure.getKey()), failed.getBody().getData().metadata());
            assertEquals(null, failed.getBody().getData().answer());
            assertEquals(false, failed.getBody().getMessage().contains("internal detail"));
        }
        when(gateway.executeTrusted(any(), eq("EMBED_SESSION"), any(), eq("user-1"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("success", false,
                        "answer", "internal detail", "metadata", Map.of("code", "HTTP_API_WORKFLOW_RESULT_UNCONFIRMED"))));
        var unconfirmed = controller.sendMessage("session-1", "Bearer " + token,
                new PlatformEmbedPublicController.EmbedChatMessageRequest("再次查询"));
        assertEquals("操作结果尚未确认，请先核对业务记录，避免重复提交。", unconfirmed.getBody().getMessage());
        assertEquals("操作结果尚未确认，请先核对业务记录，避免重复提交。",
                PlatformEmbedPublicController.safeRuntimeFailureMessage("PAGE_BRIDGE_RESULT_UNCONFIRMED"));
        assertEquals("页面操作条件不满足，本次未完成，请检查输入后重试。",
                PlatformEmbedPublicController.safeRuntimeFailureMessage("PAGE_BRIDGE_PRECONDITION_FAILED"));
        assertEquals("本轮没有执行页面操作，请确认所需信息后重试。",
                PlatformEmbedPublicController.safeRuntimeFailureMessage("SUPERVISOR_PAGE_ACTION_NOT_EXECUTED"));
        when(gateway.executeTrusted(any(), eq("EMBED_SESSION"), any(), eq("user-1"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("success", false,
                        "answer", "internal detail", "metadata", Map.of("code", "SUPERVISOR_PLAN_INCOMPLETE"))));
        var incomplete = controller.submitInteraction("session-1", "interaction-1", "Bearer " + token,
                new PlatformEmbedPublicController.EmbedInteractionSubmitRequest("confirm", Map.of()));
        assertEquals("请求未能全部完成，请先核对已执行的操作，再调整条件重试。", incomplete.getBody().getMessage());
        verify(events).recordUserMessage(session, "你好");
        verify(events, never()).recordAssistantMessage(any(), any(), any(), any(), anyLong());
    }

    @Test
    void returnsOnlyValidPendingInteractionsFromNonStreamingEmbedCalls() {
        var properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        var tokens = new PlatformEmbedTokenService(new ObjectMapper(), properties);
        var sessions = mock(PlatformEmbedSessionService.class);
        var events = mock(PlatformEmbedChatEventService.class);
        var gateway = mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class);
        var controller = testController(tokens, sessions, events,
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class), gateway,
                mock(PlatformEmbedStreamRelay.class), mock(PlatformPageActionEventMapper.class));
        String token = tokens.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default").appId("erp").projectCode("erp").agentId("erp-bot")
                .pageInstanceId("page-1").origin("http://localhost:5173")
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "user-1", "user-1", "Employee", List.of(), Map.of()))
                .build()).token();
        var session = new PlatformEmbedSessionEntity();
        session.setSessionId("session-1");
        session.setProjectCode("erp");
        session.setTenantId("default"); session.setAppId("erp");
        session.setAgentId("erp-bot");
        session.setExternalUserId("user-1");
        when(sessions.requireActiveSession(eq("session-1"), any())).thenReturn(session);
        var ui = Map.of("interactionId", "interaction-1", "component", "confirm");
        for (String code : List.of("SUPERVISOR_CONFIRMATION_REQUIRED", "RUNTIME_GRAPH_INTERACTION_WAITING")) {
            when(gateway.executeTrusted(any(), eq("EMBED_SESSION"), any(), eq("user-1"), any()))
                    .thenReturn(ResponseEntity.ok(Map.of("success", false, "answer", "需要确认",
                            "metadata", Map.of("code", code), "uiRequest", ui)));
            var result = controller.sendMessage("session-1", "Bearer " + token,
                    new PlatformEmbedPublicController.EmbedChatMessageRequest("执行"));
            assertEquals(HttpStatus.OK, result.getStatusCode());
            assertEquals(ui, result.getBody().getData().uiRequest());
        }
        var next = controller.submitInteraction("session-1", "interaction-1", "Bearer " + token,
                new PlatformEmbedPublicController.EmbedInteractionSubmitRequest("confirm", Map.of()));
        assertEquals(HttpStatus.OK, next.getStatusCode());
        assertEquals(ui, next.getBody().getData().uiRequest());
        when(gateway.executeTrusted(any(), eq("EMBED_SESSION"), any(), eq("user-1"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("success", false,
                        "metadata", Map.of("code", "SUPERVISOR_CONFIRMATION_REQUIRED"),
                        "uiRequest", Map.of("component", "confirm"))));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, controller.sendMessage("session-1", "Bearer " + token,
                new PlatformEmbedPublicController.EmbedChatMessageRequest("执行")).getStatusCode());
        when(gateway.executeTrusted(any(), eq("EMBED_SESSION"), any(), eq("user-1"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("success", false,
                        "metadata", Map.of("code", "RUNTIME_EXECUTION_FAILED"), "uiRequest", ui)));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, controller.sendMessage("session-1", "Bearer " + token,
                new PlatformEmbedPublicController.EmbedChatMessageRequest("执行")).getStatusCode());
        when(gateway.executeTrusted(any(), eq("EMBED_SESSION"), any(), eq("user-1"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("success", false, "answer", "internal approval detail",
                        "metadata", Map.of("code", "SUPERVISOR_APPROVAL_INVALID"))));
        var conflict = controller.submitInteraction("session-1", "interaction-1", "Bearer " + token,
                new PlatformEmbedPublicController.EmbedInteractionSubmitRequest("confirm", Map.of()));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
        assertEquals("确认请求无效或已结束，请刷新对话查看结果", conflict.getBody().getMessage());
        verify(events, times(3)).recordAssistantMessage(eq(session), any(), any(), any(), anyLong());
    }

    @Test
    void rejectsMissingOrTamperedBodySignatureBeforeIdentityIsAccepted() {
        CapabilityProjectRequestVerificationGateway verifier = mock(CapabilityProjectRequestVerificationGateway.class);
        CapabilityProxyClient capability = mock(CapabilityProxyClient.class);
        PlatformEmbedTokenProperties properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        PlatformEmbedPublicController controller = testController(
                new PlatformEmbedTokenService(new ObjectMapper(), properties),
                mock(PlatformEmbedSessionService.class), mock(PlatformEmbedChatEventService.class),
                capability, mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), mock(PlatformPageActionEventMapper.class));
        controller.setProjectRequestVerifier(verifier);
        byte[] alteredBody = "{\"principal\":{\"externalUserId\":\"admin\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String originalDigest = InternalServiceHmac.bodySha256Hex("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(HttpStatus.FORBIDDEN, controller.exchangeToken("key", null, "1", null, "nonce", null,
                "legacy", null, originalDigest, "signed", alteredBody).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, controller.exchangeToken("key", null, "1", null, "nonce", null,
                "legacy", null, null, null, alteredBody).getStatusCode());
        verifyNoInteractions(verifier, capability);
    }

    @Test
    void rejectsMissingEmbedTokenSigningKey() {
        assertThrows(IllegalStateException.class,
                () -> new PlatformEmbedTokenService(new ObjectMapper(), new PlatformEmbedTokenProperties()));
    }

    @Test
    void createsEmbedChatSessionOnPublicEmbedRouteWithoutRetiredProxy() {
        PlatformEmbedSessionMapper sessionMapper = mock(PlatformEmbedSessionMapper.class);
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = new PlatformEmbedSessionService(sessionMapper, objectMapper);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                sessionService,
                mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class),
                mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class),
                mock(PlatformPageActionEventMapper.class));
        String token = tokenService.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default")
                .appId("bzjs12")
                .projectCode("bzjs12")
                .agentId("orders-bot")
                .pageKey("orders.list")
                .pageInstanceId("page-1")
                .route("/orders")
                .origin("http://localhost:5173")
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "user-1",
                        "global-1",
                        "Alice",
                        List.of("operator"),
                        Map.of("dept", "ops")))
                .build()).token();

        ResponseEntity<ApiResult<PlatformEmbedPublicController.EmbedChatSessionResponse>> response =
                controller.createSession(
                        "Bearer " + token,
                        new PlatformEmbedPublicController.EmbedChatSessionCreateRequest(
                                "orders.list",
                                "page-1",
                                "/orders",
                                List.of("search", "open"),
                                "1.0.0"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(200, response.getBody().getCode());
        assertNotNull(response.getBody().getData().sessionId());
        assertEquals("orders-bot", response.getBody().getData().agentId());
        assertEquals("user-1", response.getBody().getData().principal().get("externalUserId"));
        verify(sessionMapper).insert(argThat(session ->
                session.getSessionId() != null
                        && session.getSessionId().startsWith("embed-")
                        && "bzjs12".equals(session.getProjectCode())
                        && "orders-bot".equals(session.getAgentId())
                        && "orders.list".equals(session.getPageKey())
                        && "page-1".equals(session.getPageInstanceId())
                        && "ACTIVE".equals(session.getStatus())
                        && session.getBridgeActionsJson().contains("search")));
    }

    @Test
    void exchangesEmbedTokenThroughCapabilityVerificationAndRuntimeAgentCheck() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        CapabilityProxyClient capabilityProxyClient = mock(CapabilityProxyClient.class);
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        var sessions = mock(PlatformEmbedSessionService.class);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                sessions,
                mock(PlatformEmbedChatEventService.class),
                capabilityProxyClient,
                runtimeProxyClient,
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class),
                mock(PlatformPageActionEventMapper.class));
        BusinessUserSyncService businessUsers = mock(BusinessUserSyncService.class);
        controller.setBusinessUserSyncService(businessUsers);
        CapabilityProjectRequestVerificationGateway verifier = mock(CapabilityProjectRequestVerificationGateway.class);
        controller.setProjectRequestVerifier(verifier);
        when(capabilityProxyClient.verifyEmbedTokenExchange(
                eq("app-bzjs12"),
                eq("1700000000000"),
                eq("nonce-1"),
                eq("signature-1"),
                any())).thenReturn(ResponseEntity.ok(Map.of(
                "projectCode", "bzjs12",
                "appKey", "app-bzjs12",
                "tokenTtlSeconds", 900)));
        when(runtimeProxyClient.listEmbedAgentIdentities("bzjs12", "embed-identity")).thenReturn(ResponseEntity.ok((Object) List.of(Map.of(
                "id", "agent-1",
                "keySlug", "orders-bot",
                "projectCode", "bzjs12",
                "enabled", true))));

        ResponseEntity<ApiResult<PlatformEmbedPublicController.EmbedTokenExchangeResponse>> response =
                exchange(controller,
                        "app-bzjs12",
                        null,
                        "1700000000000",
                        null,
                        "nonce-1",
                        null,
                        "signature-1",
                        null,
                        new PlatformEmbedPublicController.EmbedTokenExchangeRequest(
                                "bzjs12",
                                "orders-bot",
                                "orders.list",
                                "page-1",
                                "/orders",
                                "http://localhost:5173",
                                new PlatformEmbedPublicController.BusinessPrincipal(
                                        "user-1",
                                        "global-1",
                                        "Alice",
                                        List.of("operator"),
                                        Map.of("dept", "ops")), null, null, "worker-1", "python"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(200, response.getBody().getCode());
        PlatformEmbedPublicController.EmbedTokenExchangeResponse data = response.getBody().getData();
        assertNotNull(data.token());
        assertEquals(900, data.expiresIn());
        assertEquals("orders-bot", data.sessionHint().get("agentId"));
        PlatformEmbedTokenClaims claims = tokenService.verify(data.token());
        assertEquals("bzjs12", claims.getProjectCode());
        String binding = PlatformEmbedE2eEvidenceService.sdkInstanceBinding("bzjs12", "python", "worker-1");
        assertEquals(binding, claims.getSdkInstanceBinding());
        assertEquals(Map.of("dept", "ops"), claims.getAttributes());
        assertFalse(objectMapper.valueToTree(claims).has("sdkInstanceBinding"));
        assertFalse(data.sessionHint().containsKey("sdkInstanceBinding"));
        var leases = mock(PlatformEmbedTurnLeaseService.class);
        controller.setTurnLeaseService(leases);
        when(businessUsers.activeBusinessUserId("default", "bzjs12", "user-1")).thenReturn(java.util.Optional.of(1L));
        var session = activeSession();
        when(sessions.create(any(), any(), any(), any(), any(), any())).thenReturn(session);
        var created = controller.createSession("Bearer " + data.token(),
                new PlatformEmbedPublicController.EmbedChatSessionCreateRequest(
                        "orders.list", "page-1", "/orders", List.of(), "web"));
        assertEquals(HttpStatus.OK, created.getStatusCode());
        verify(leases).startTracking(session, binding);
        assertEquals("orders-bot", claims.getAgentId());
        assertEquals("user-1", claims.getExternalUserId());
        assertEquals("default", claims.getTenantId());
        verify(verifier).verify(argThat(signed -> "bzjs12".equals(signed.projectCode())
                && "app-bzjs12".equals(signed.appKey())
                && "POST".equals(signed.method())
                && "/api/embed/token/exchange".equals(signed.path())
                && "1700000000000".equals(signed.timestamp())
                && "nonce-1".equals(signed.nonce())
                && signed.bodySha256().matches("[0-9a-f]{64}")
                && "body-signature".equals(signed.signature())));
        verify(businessUsers).sync(argThat(user -> "default".equals(user.tenantId())
                && "user-1".equals(user.externalUserId())));
        assertEquals("page-1", claims.getPageInstanceId());
        verify(capabilityProxyClient).verifyEmbedTokenExchange(
                eq("app-bzjs12"),
                eq("1700000000000"),
                eq("nonce-1"),
                eq("signature-1"),
                argThat(body -> "bzjs12".equals(body.get("projectCode"))
                        && "orders-bot".equals(body.get("agentId"))
                        && "http://localhost:5173".equals(body.get("origin"))));
    }

    @Test
    void rejectsLegacyPartitionBeforeCreatingBusinessIdentity() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        CapabilityProxyClient capabilityProxyClient = mock(CapabilityProxyClient.class);
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                mock(PlatformEmbedSessionService.class),
                mock(PlatformEmbedChatEventService.class),
                capabilityProxyClient,
                runtimeProxyClient,
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class),
                mock(PlatformPageActionEventMapper.class));
        BusinessUserSyncService businessUsers = mock(BusinessUserSyncService.class);
        controller.setBusinessUserSyncService(businessUsers);
        CapabilityProjectRequestVerificationGateway verifier = mock(CapabilityProjectRequestVerificationGateway.class);
        controller.setProjectRequestVerifier(verifier);
        when(capabilityProxyClient.verifyEmbedTokenExchange(
                eq("app-bzjs12"),
                eq("1700000000000"),
                eq("nonce-1"),
                eq("signature-1"),
                any())).thenReturn(ResponseEntity.ok(Map.of(
                "projectCode", "bzjs12",
                "appKey", "app-bzjs12",
                "tokenTtlSeconds", 900)));
        when(runtimeProxyClient.listEmbedAgentIdentities("bzjs12", "embed-identity")).thenReturn(ResponseEntity.ok((Object) List.of(Map.of(
                "id", "agent-1",
                "keySlug", "orders-bot",
                "projectCode", "bzjs12",
                "enabled", true))));

        ResponseEntity<ApiResult<PlatformEmbedPublicController.EmbedTokenExchangeResponse>> response =
                exchange(controller,
                        "app-bzjs12",
                        null,
                        "1700000000000",
                        null,
                        "nonce-1",
                        null,
                        "signature-1",
                        null,
                        new PlatformEmbedPublicController.EmbedTokenExchangeRequest(
                                "bzjs12",
                                "orders-bot",
                                "orders.list",
                                "page-1",
                                "/orders",
                                "http://localhost:5173",
                                new PlatformEmbedPublicController.BusinessPrincipal(
                                        "user-1",
                                        "global-1",
                                        "Alice",
                                        List.of("operator"),
                                        Map.of("dept", "ops", "tenantId", "42"))));

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        org.mockito.Mockito.verifyNoInteractions(businessUsers);
    }

    @Test
    void returnsForbiddenWhenCapabilityRejectsEmbedTokenExchange() {
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        CapabilityProxyClient capabilityProxyClient = mock(CapabilityProxyClient.class);
        PlatformEmbedPublicController controller = testController(
                new PlatformEmbedTokenService(new ObjectMapper(), tokenProperties),
                mock(PlatformEmbedSessionService.class),
                mock(PlatformEmbedChatEventService.class),
                capabilityProxyClient,
                mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class),
                mock(PlatformPageActionEventMapper.class));
        controller.setProjectRequestVerifier(mock(CapabilityProjectRequestVerificationGateway.class));
        var deniedByCapability = mock(feign.FeignException.class);
        when(deniedByCapability.status()).thenReturn(403);
        when(capabilityProxyClient.verifyEmbedTokenExchange(
                eq("app-bzjs12"),
                eq("1700000000000"),
                eq("nonce-1"),
                eq("bad-signature"),
                any())).thenThrow(deniedByCapability);

        ResponseEntity<ApiResult<PlatformEmbedPublicController.EmbedTokenExchangeResponse>> response =
                exchange(controller,
                        "app-bzjs12",
                        null,
                        "1700000000000",
                        null,
                        "nonce-1",
                        null,
                        "bad-signature",
                        null,
                        new PlatformEmbedPublicController.EmbedTokenExchangeRequest(
                                "bzjs12",
                                "orders-bot",
                                "orders.list",
                                "page-1",
                                "/orders",
                                "http://localhost:5173",
                                new PlatformEmbedPublicController.BusinessPrincipal(
                                        "user-1",
                                        null,
                                        "Alice",
                                        List.of(),
                                        Map.of())));

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals(403, response.getBody().getCode());
    }

    @Test
    void sendsEmbedChatMessageThroughRuntimeAndRecordsChatEvents() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        PlatformEmbedChatEventMapper chatEventMapper = mock(PlatformEmbedChatEventMapper.class);
        PlatformEmbedChatEventService chatEventService = new PlatformEmbedChatEventService(chatEventMapper, objectMapper);
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway trustedExecutionClient =
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                sessionService,
                chatEventService,
                mock(CapabilityProxyClient.class),
                runtimeProxyClient,
                trustedExecutionClient,
                mock(PlatformEmbedStreamRelay.class),
                mock(PlatformPageActionEventMapper.class));
        String token = tokenService.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default")
                .appId("bzjs12")
                .projectCode("bzjs12")
                .agentId("orders-bot")
                .pageKey("orders.list")
                .pageInstanceId("page-1")
                .route("/orders")
                .origin("http://localhost:5173")
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "user-1",
                        "global-1",
                        "Alice",
                        List.of("operator"),
                        Map.of("deptId", "dept-1", "deptName", "Operations", "region", "east")))
                .build()).token();
        PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
        session.setSessionId("embed-1");
        session.setTenantId("default");
        session.setAppId("bzjs12");
        session.setProjectCode("bzjs12");
        session.setAgentId("orders-bot");
        session.setExternalUserId("user-1");
        session.setGlobalUserId("global-1");
        session.setPageKey("orders.list");
        session.setPageInstanceId("page-1");
        session.setRoute("/orders");
        session.setOrigin("http://localhost:5173");
        session.setStatus("ACTIVE");
        when(sessionService.requireActiveSession(eq("embed-1"), any())).thenReturn(session);
        PlatformEmbedSessionMapper sessionMapper = mock(PlatformEmbedSessionMapper.class);
        chatEventService.setSessionMapper(sessionMapper);
        when(sessionMapper.selectOne(any())).thenReturn(session);
        when(chatEventMapper.insert(any())).thenAnswer(invocation -> {
            PlatformEmbedChatEventEntity event = invocation.getArgument(0);
            event.setId(1L);
            return 1;
        });
        when(trustedExecutionClient.executeTrusted(any(), eq("EMBED_SESSION"), any(), eq("user-1"), any())).thenReturn(ResponseEntity.ok(Map.of(
                "success", true,
                "sessionId", "embed-1",
                "answer", "订单已找到",
                "toolCalls", List.of("orders.search"),
                "metadata", Map.of("traceId", "trace-1"))));

        PageCatalogApplicationService catalog = mock(PageCatalogApplicationService.class);
        controller.setPageCatalog(catalog);
        PageView page = mock(PageView.class);
        when(page.projectCode()).thenReturn("bzjs12");
        when(page.pageKey()).thenReturn("orders.list");
        when(page.lifecycleStatus()).thenReturn("ACTIVE");
        when(page.routePattern()).thenReturn("/orders");
        when(page.name()).thenReturn("订单列表");
        when(catalog.findPageByKey("bzjs12", "orders.list")).thenReturn(java.util.Optional.of(page));
        var observation = objectMapper.valueToTree(Map.of(
                "version", 1, "boundPage", true, "projectCode", "forged", "pageKey", "forged",
                "title", "临时页面信息", "recent", List.of("点击 查询")));
        ResponseEntity<ApiResult<PlatformEmbedPublicController.EmbedChatMessageResponse>> response =
                controller.sendMessage(
                        "embed-1",
                        "Bearer " + token,
                        new PlatformEmbedPublicController.EmbedChatMessageRequest("查订单", null, null, observation));
        verify(catalog).findPageByKey("bzjs12", "orders.list");
        verify(trustedExecutionClient).executeTrusted(argThat(body ->
                        "bzjs12".equals(body.get("projectCode")) && "orders.list".equals(body.get("pageKey"))
                        && body.get(EmbedPageObservation.KEY) instanceof EmbedPageObservation
                        && !body.containsKey("pageObservation")),
                eq("EMBED_SESSION"), any(), eq("user-1"), any());
        verify(chatEventMapper, org.mockito.Mockito.never()).insert(argThat(event ->
                String.valueOf(event.getContent()).contains("临时页面信息")
                        || String.valueOf(event.getPayloadJson()).contains("临时页面信息")));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(200, response.getBody().getCode());
        assertEquals("订单已找到", response.getBody().getData().answer());
        assertEquals("embed-1", response.getBody().getData().sessionId());
        verify(trustedExecutionClient).executeTrusted(argThat(body -> body != null && "orders-bot".equals(body.get("agentId")) && "embed-1".equals(body.get("sessionId")) && "查订单".equals(body.get("message")) && "EMBED_CHAT".equals(body.get("intentHint"))), eq("EMBED_SESSION"), any(), eq("user-1"), any());
        verify(trustedExecutionClient).executeTrusted(argThat(body -> body != null
                        && !body.containsKey("managedExecutorRequested")
                        && "Alice".equals(body.get("userName"))
                        && List.of("operator").equals(body.get("roles"))
                        && "dept-1".equals(body.get("deptId"))
                        && "Operations".equals(body.get("deptName"))
                        && Map.of("deptId", "dept-1", "deptName", "Operations", "region", "east")
                        .equals(body.get("attributes"))),
                eq("EMBED_SESSION"), any(), eq("user-1"), any());
        verify(chatEventMapper, times(3)).insert(any());
        verify(chatEventMapper).insert(argThat(event ->
                "MESSAGE".equals(event.getEventType())
                        && "user".equals(event.getRole())
                        && "查订单".equals(event.getContent())));
        verify(chatEventMapper).insert(argThat(event ->
                "MESSAGE".equals(event.getEventType())
                        && "assistant".equals(event.getRole())
                        && "订单已找到".equals(event.getContent())
                        && "trace-1".equals(event.getTraceId())));
    }

    @Test
    void requiresAnExplicitActionBeforeResumingAnEmbedInteraction() {
        var tokens = mock(PlatformEmbedTokenService.class);
        var claims = mock(PlatformEmbedTokenClaims.class);
        var sessions = mock(PlatformEmbedSessionService.class);
        var session = new PlatformEmbedSessionEntity();
        session.setSessionId("embed-1");
        session.setExternalUserId("employee");
        when(claims.getTenantId()).thenReturn("default");
        when(claims.getProjectCode()).thenReturn("erp");
        when(claims.getExternalUserId()).thenReturn("employee");
        when(tokens.verify("valid")).thenReturn(claims);
        when(sessions.requireActiveSession("embed-1", claims)).thenReturn(session);
        var leases = mock(PlatformEmbedTurnLeaseService.class);
        var trusted = mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class);
        var relay = mock(PlatformEmbedStreamRelay.class);
        var controller = testController(tokens, sessions, mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class), trusted, relay,
                mock(PlatformPageActionEventMapper.class));
        controller.setTurnLeaseService(leases);

        for (String action : new String[]{null, "", "  \t"}) {
            var request = new PlatformEmbedPublicController.EmbedInteractionSubmitRequest(action, Map.of("confirm", true));
            var sync = controller.submitInteraction("embed-1", "wfi_review", "Bearer valid", request);
            var stream = controller.streamSubmitInteraction("embed-1", "wfi_review", "Bearer valid", request);
            assertEquals(HttpStatus.BAD_REQUEST, sync.getStatusCode());
            assertEquals(HttpStatus.BAD_REQUEST, stream.getStatusCode());
        }
        verifyNoInteractions(leases, trusted, relay);
    }

    @Test
    void submitsSupervisorConfirmationThroughTheAuthenticatedEmbedSession() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway trustedExecutionClient =
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                sessionService,
                mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class),
                runtimeProxyClient,
                trustedExecutionClient,
                mock(PlatformEmbedStreamRelay.class),
                mock(PlatformPageActionEventMapper.class));
        String token = tokenService.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default")
                .appId("bzjs12")
                .projectCode("bzjs12")
                .agentId("orders-bot")
                .pageInstanceId("page-1")
                .origin("http://localhost:5173")
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "user-1", "global-1", "Alice", List.of("operator"), Map.of()))
                .build()).token();
        PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
        session.setSessionId("embed-1");
        session.setTenantId("default");
        session.setAppId("bzjs12");
        session.setProjectCode("bzjs12");
        session.setAgentId("orders-bot");
        session.setExternalUserId("user-1");
        session.setGlobalUserId("global-1");
        session.setPageKey("orders.list");
        session.setPageInstanceId("page-1");
        session.setRoute("/orders");
        session.setOrigin("http://localhost:5173");
        session.setStatus("ACTIVE");
        when(sessionService.requireActiveSession(eq("embed-1"), any())).thenReturn(session);
        when(trustedExecutionClient.executeTrusted(any(), eq("EMBED_SESSION"), any(), eq("user-1"), any())).thenReturn(ResponseEntity.ok(Map.of(
                "success", true,
                "sessionId", "embed-1",
                "answer", "订单已更新",
                "metadata", Map.of("traceId", "trace-2", "code", "SUPERVISOR_COMPLETED"))));

        ResponseEntity<ApiResult<PlatformEmbedPublicController.EmbedChatMessageResponse>> response =
                controller.submitInteraction(
                        "embed-1",
                        "spv_1",
                        "Bearer " + token,
                        new PlatformEmbedPublicController.EmbedInteractionSubmitRequest(
                                "confirm", Map.of("confirm", true)));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("订单已更新", response.getBody().getData().answer());
        verify(trustedExecutionClient).executeTrusted(argThat(body -> body != null && "orders-bot".equals(body.get("agentId")) && "embed-1".equals(body.get("sessionId")) && "spv_1".equals(body.get("interactionId")) && "EMBED_INTERACTION_RESUME".equals(body.get("intentHint")) && "confirm".equals(((Map<?, ?>) body.get("uiSubmit")).get("action"))), eq("EMBED_SESSION"), any(), eq("user-1"), any());
    }

    @Test
    void streamsEmbedChatMessageThroughRuntimeProxyAndRecordsUserMessage() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        PlatformEmbedChatEventMapper chatEventMapper = mock(PlatformEmbedChatEventMapper.class);
        PlatformEmbedChatEventService chatEventService = new PlatformEmbedChatEventService(chatEventMapper, objectMapper);
        PlatformEmbedStreamRelay embedStreamRelay = mock(PlatformEmbedStreamRelay.class);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                sessionService,
                chatEventService,
                mock(CapabilityProxyClient.class),
                mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                embedStreamRelay,
                mock(PlatformPageActionEventMapper.class));
        String token = tokenService.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default")
                .appId("bzjs12")
                .projectCode("bzjs12")
                .agentId("orders-bot")
                .pageKey("orders.list")
                .pageInstanceId("page-1")
                .route("/orders")
                .origin("http://localhost:5173")
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "user-1",
                        "global-1",
                        "Alice",
                        List.of("operator"),
                        Map.of("dept", "ops")))
                .build()).token();
        PlatformEmbedSessionEntity session = activeSession();
        when(sessionService.requireActiveSession(eq("embed-1"), any())).thenReturn(session);
        PlatformEmbedSessionMapper sessionMapper = mock(PlatformEmbedSessionMapper.class);
        chatEventService.setSessionMapper(sessionMapper);
        when(sessionMapper.selectOne(any())).thenReturn(session);
        when(chatEventMapper.insert(any())).thenAnswer(invocation -> {
            PlatformEmbedChatEventEntity event = invocation.getArgument(0);
            event.setId(1L);
            return 1;
        });

        ResponseEntity<StreamingResponseBody> response = controller.streamMessage(
                "embed-1",
                "Bearer " + token,
                new PlatformEmbedPublicController.EmbedChatMessageRequest("查订单", null,
                        com.fasterxml.jackson.databind.node.BooleanNode.TRUE));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        response.getBody().writeTo(output);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(MediaType.TEXT_EVENT_STREAM, response.getHeaders().getContentType());
        assertEquals("no-cache", response.getHeaders().getCacheControl());
        assertEquals("no", response.getHeaders().getFirst("X-Accel-Buffering"));
        verify(embedStreamRelay).streamMessage(eq(session), argThat(body -> {
            if (!Boolean.TRUE.equals(body.get("managedExecutorRequested"))
                    || !"orders-bot".equals(body.get("agentId"))
                    || !"embed-1".equals(body.get("sessionId"))
                    || !"查订单".equals(body.get("message"))
                    || !"EMBED_CHAT".equals(body.get("intentHint"))
                    || !"EMBED".equals(body.get("entryType"))) {
                return false;
            }
            Object timing = body.get("controlTiming");
            if (!(timing instanceof Map<?, ?> map)) {
                return false;
            }
            return map.get("control.sessionLookupMs") instanceof Number
                    && map.get("control.userMessageAuditMs") instanceof Number
                    && map.get("control.preRuntimeMs") instanceof Number;
        }), eq(output), argThat(admission -> admission.epoch() == 1L), any(PlatformEmbedTurnLeaseService.class));
        verify(chatEventMapper).insert(argThat(event ->
                "MESSAGE".equals(event.getEventType())
                        && "user".equals(event.getRole())
                        && "查订单".equals(event.getContent())));
    }

    @Test
    void streamsEmbedInteractionSubmitThroughRuntimeProxy() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        PlatformEmbedStreamRelay embedStreamRelay = mock(PlatformEmbedStreamRelay.class);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                sessionService,
                mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class),
                mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                embedStreamRelay,
                mock(PlatformPageActionEventMapper.class));
        String token = embedToken(tokenService);
        PlatformEmbedSessionEntity session = activeSession();
        when(sessionService.requireActiveSession(eq("embed-1"), any())).thenReturn(session);

        ResponseEntity<StreamingResponseBody> response = controller.streamSubmitInteraction(
                "embed-1",
                "spv_1",
                "Bearer " + token,
                new PlatformEmbedPublicController.EmbedInteractionSubmitRequest(
                        "confirm", Map.of("confirm", true)));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        response.getBody().writeTo(output);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(embedStreamRelay).streamMessage(eq(session), argThat(body ->
                "spv_1".equals(body.get("interactionId"))
                        && "EMBED_INTERACTION_RESUME".equals(body.get("intentHint"))
                        && "EMBED".equals(body.get("entryType"))), eq(output),
                argThat(admission -> admission.epoch() == 0L), any(PlatformEmbedTurnLeaseService.class));
    }

    @Test
    void listsPendingPageActionsForActiveEmbedSessionWithoutRetiredProxy() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        PlatformPageActionEventMapper pageActionEventMapper = mock(PlatformPageActionEventMapper.class);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                sessionService,
                mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class),
                mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class),
                pageActionEventMapper);
        String token = embedToken(tokenService);
        PlatformEmbedSessionEntity session = activeSession();
        when(sessionService.requireActiveSession(eq("embed-1"), any())).thenReturn(session);
        PlatformPageActionEventEntity event = new PlatformPageActionEventEntity();
        event.setRequestId("req-1");
        event.setSessionId("embed-1"); bindEvent(event);
        event.setNodeId("node-1");
        event.setActionKey("orders.open");
        event.setParentRequestId("bridge-t1-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        event.setTitle("打开订单");
        event.setArgsJson("{\"orderId\":12}");
        event.setTargetPageKey("orders.list");
        event.setTargetPageInstanceId("page-1");
        event.setConfirmRequired(true);
        event.setStatus("REQUESTED");
        when(pageActionEventMapper.selectList(any())).thenReturn(List.of(event));

        ResponseEntity<ApiResult<List<PlatformEmbedPublicController.PageActionDispatchRequest>>> response =
                controller.listPendingPageActions("embed-1", "Bearer " + token, 10);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        PlatformEmbedPublicController.PageActionDispatchRequest request = response.getBody().getData().get(0);
        assertEquals("page.action.requested", request.type());
        assertEquals("req-1", request.requestId());
        assertEquals("orders.open", request.actionKey());
        assertEquals("page-1", request.target().get("pageInstanceId"));
        assertEquals(12, request.args().get("orderId"));
        assertEquals("orders.list", request.metadata().get("pageKey"));
        assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", request.metadata().get("traceId"));
        event.setParentRequestId("bridge-00000000-0000-0000-0000-000000000000");
        var legacy = controller.listPendingPageActions("embed-1", "Bearer " + token, 10).getBody().getData().get(0);
        assertFalse(legacy.metadata().containsKey("traceId"));
        event.setTargetPageInstanceId("PAGE-1");
        assertTrue(controller.listPendingPageActions("embed-1", "Bearer " + token, 10).getBody().getData().isEmpty());
        event.setTargetPageInstanceId("page-1");
        event.setTargetPageKey("orders.other");
        event.setCommandType("NAVIGATE");
        assertTrue(controller.listPendingPageActions("embed-1", "Bearer " + token, 10).getBody().getData().isEmpty());
    }

    @Test
    void foreignTenantAndCaseMismatchedPageActionsCannotBeListedClaimedOrCompleted() {
        var properties = new PlatformEmbedTokenProperties(); properties.setSecret("test-embed-token-secret");
        var tokens = new PlatformEmbedTokenService(new ObjectMapper(), properties);
        var sessions = mock(PlatformEmbedSessionService.class);
        var events = mock(PlatformPageActionEventMapper.class);
        var controller = testController(tokens, sessions, mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), events);
        var auth = "Bearer " + embedToken(tokens);
        when(sessions.requireActiveSession(eq("embed-1"), any())).thenReturn(activeSession());
        var event = new PlatformPageActionEventEntity();
        event.setId(42L); event.setSessionId("embed-1"); bindEvent(event); event.setTenantId("other-tenant");
        event.setRequestId("req-1"); event.setActionKey("orders.open"); event.setStatus("REQUESTED");
        when(events.selectList(any())).thenReturn(List.of(event));
        when(events.selectOne(any())).thenReturn(event);
        assertTrue(controller.listPendingPageActions("embed-1", auth, 10).getBody().getData().isEmpty());
        assertEquals(HttpStatus.NOT_FOUND, controller.claimPageAction("embed-1", "req-1", auth,
                new PlatformEmbedPublicController.PageActionClaimRequest("req-1", "orders.open")).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, controller.submitPageActionResult("embed-1", "req-1", auth,
                new PlatformEmbedPublicController.PageActionResultRequest("1.0", "page.action.result", "req-1",
                        "orders.open", "USER_CANCELLED", Map.of(), null, null, false)).getStatusCode());
        event.setTenantId("default"); event.setRequestId("REQ-1");
        assertEquals(HttpStatus.NOT_FOUND, controller.claimPageAction("embed-1", "req-1", auth,
                new PlatformEmbedPublicController.PageActionClaimRequest("req-1", "orders.open")).getStatusCode());
        verify(events, never()).update(any(), any());
    }

    @Test
    void rejectsInvalidPageActionReceiptsAndAcknowledgesOnlyCanonicalTerminalResults() {
        var properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        var mapper = new ObjectMapper();
        var tokens = new PlatformEmbedTokenService(mapper, properties);
        var sessions = mock(PlatformEmbedSessionService.class);
        var events = mock(PlatformPageActionEventMapper.class);
        var controller = testController(tokens, sessions, mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), events);
        var auth = "Bearer " + embedToken(tokens);
        when(sessions.requireActiveSession(eq("embed-1"), any())).thenReturn(activeSession());
        var event = new PlatformPageActionEventEntity();
        event.setId(42L);
        event.setSessionId("embed-1");
        bindEvent(event);
        event.setRequestId("req-1");
        event.setActionKey("orders.open");
        event.setStatus("EXECUTING");
        when(events.selectOne(any())).thenReturn(event);
        for (String invalid : new String[]{null, "", "  ", "WARN", " error ", "CANCELLED", "OTHER", "EXECUTING", "REQUESTED"}) {
            var response = controller.submitPageActionResult("embed-1", "req-1", auth,
                    new PlatformEmbedPublicController.PageActionResultRequest("1.0", "page.action.result", "req-1",
                            "orders.open", invalid, Map.of(), null, null, false));
            assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode(), invalid);
        }
        event.setStatus("REQUESTED");
        var success = new PlatformEmbedPublicController.PageActionResultRequest("1.0", "page.action.result", "req-1",
                "orders.open", "SUCCESS", Map.of(), null, null, true);
        assertEquals(HttpStatus.CONFLICT, controller.submitPageActionResult("embed-1", "req-1", auth, success).getStatusCode());
        verify(events, never()).update(any(), any());

        var cancellation = new PlatformEmbedPublicController.PageActionResultRequest("1.0", "page.action.result", "req-1",
                "orders.open", " user_cancelled ", Map.of("status", "CANCELLED"), null, null, false);
        when(events.update(any(), any())).thenAnswer(call -> {
            com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<?> update = call.getArgument(1);
            var values = update.getParamNameValuePairs().values();
            assertTrue(values.contains("USER_CANCELLED"));
            var json = mapper.readTree((String) values.stream()
                    .filter(v -> v instanceof String text && text.startsWith("{")).findFirst().orElseThrow());
            assertEquals("USER_CANCELLED", json.path("status").asText());
            assertEquals("CANCELLED", json.path("data").path("status").asText());
            return 1;
        });
        for (int i = 0; i < 2; i++) {
            var response = controller.submitPageActionResult("embed-1", "req-1", auth, cancellation);
            assertEquals(HttpStatus.OK, response.getStatusCode());
            assertEquals("USER_CANCELLED", response.getBody().getData().status());
            event.setStatus("USER_CANCELLED");
        }
        verify(events, times(1)).update(any(), any());
    }

    @Test
    void recordsPageActionResultForActiveEmbedSessionWithoutRetiredProxy() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        PlatformPageActionEventMapper pageActionEventMapper = mock(PlatformPageActionEventMapper.class);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                sessionService,
                mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class),
                mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class),
                pageActionEventMapper);
        String token = embedToken(tokenService);
        PlatformEmbedSessionEntity session = activeSession();
        when(sessionService.requireActiveSession(eq("embed-1"), any())).thenReturn(session);
        PlatformPageActionEventEntity event = new PlatformPageActionEventEntity();
        event.setRequestId("req-1");
        event.setSessionId("embed-1"); bindEvent(event);
        event.setActionKey("orders.open");
        event.setStatus("EXECUTING");
        when(pageActionEventMapper.selectOne(any())).thenReturn(event);
        when(pageActionEventMapper.update(any(), any())).thenReturn(1);

        ResponseEntity<ApiResult<PlatformEmbedPublicController.PageActionResultResponse>> response =
                controller.submitPageActionResult(
                        "embed-1",
                        "req-1",
                        "Bearer " + token,
                        new PlatformEmbedPublicController.PageActionResultRequest(
                                "1.0",
                                "page.action.result",
                                "req-1",
                                "orders.open",
                                "SUCCESS",
                                Map.of("opened", true),
                                null,
                                null,
                                false));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("SUCCESS", response.getBody().getData().status());
        verify(pageActionEventMapper).update(eq(null), any());
    }

    @Test
    void claimsARequestedPageActionBeforeBrowserSideEffects() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        PlatformPageActionEventMapper pageActionEventMapper = mock(PlatformPageActionEventMapper.class);
        PlatformEmbedPublicController controller = testController(
                tokenService, sessionService, mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), pageActionEventMapper);
        String token = embedToken(tokenService);
        when(sessionService.requireActiveSession(eq("embed-1"), any())).thenReturn(activeSession());
        PlatformPageActionEventEntity event = new PlatformPageActionEventEntity();
        event.setId(42L);
        event.setRequestId("req-claim");
        event.setSessionId("embed-1"); bindEvent(event);
        event.setActionKey("orders.enable");
        event.setParentRequestId("bridge-t1-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        event.setTargetPageKey("orders.list");
        event.setTargetPageInstanceId("page-1");
        event.setStatus("REQUESTED");
        var catalog = mock(PageCatalogApplicationService.class);
        var action = mock(ActionView.class);
        var page = mock(com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView.class);
        when(action.id()).thenReturn(1L); when(action.pageId()).thenReturn(1L); when(page.id()).thenReturn(1L);
        when(action.riskLevel()).thenReturn("READ");
        when(action.sourceType()).thenReturn("MANUAL");
        when(catalog.findPageForAction(1L)).thenReturn(java.util.Optional.of(page));
        event.setActionContractHash(PageActionContractFingerprint.of(action, page, objectMapper));
        when(catalog.findActiveActionAndPageForUpdate("bzjs12", "orders.list", "orders.enable"))
                .thenReturn(java.util.Optional.of(new PageCatalogApplicationService.LockedPageAction(page, action)));
        controller.setPageCatalog(catalog);
        when(pageActionEventMapper.selectOne(any())).thenReturn(event);
        when(pageActionEventMapper.update(any(), any())).thenReturn(1);

        ResponseEntity<ApiResult<PlatformEmbedPublicController.PageActionClaimResponse>> response =
                controller.claimPageAction(
                        "embed-1", "req-claim", "Bearer " + token,
                        new PlatformEmbedPublicController.PageActionClaimRequest(
                                "req-claim", "orders.enable"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(true, response.getBody().getData().claimed());
        assertEquals("EXECUTING", response.getBody().getData().status());
        assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", response.getBody().getData().traceId());

        // A buggy or stale producer cannot suppress confirmation for SDK-reported READ.
        when(action.sourceType()).thenReturn("SDK");
        event.setActionContractHash(PageActionContractFingerprint.of(action, page, objectMapper));
        event.setConfirmRequired(false);
        assertEquals(HttpStatus.CONFLICT, controller.claimPageAction("embed-1", "req-claim", "Bearer " + token,
                new PlatformEmbedPublicController.PageActionClaimRequest("req-claim", "orders.enable")).getStatusCode());
        when(action.sourceType()).thenReturn("MANUAL");

        // A request dispatched with the current confirmation floor remains claimable.
        event.setConfirmRequired(true);
        when(action.confirmRequired()).thenReturn(true);
        event.setActionContractHash(PageActionContractFingerprint.of(action, page, objectMapper));
        assertEquals(HttpStatus.OK, controller.claimPageAction("embed-1", "req-claim", "Bearer " + token,
                new PlatformEmbedPublicController.PageActionClaimRequest("req-claim", "orders.enable")).getStatusCode());
        event.setParentRequestId("bridge-00000000-0000-0000-0000-000000000000");
        var legacy = controller.claimPageAction("embed-1", "req-claim", "Bearer " + token,
                new PlatformEmbedPublicController.PageActionClaimRequest("req-claim", "orders.enable"));
        assertEquals(HttpStatus.OK, legacy.getStatusCode());
        assertEquals(null, legacy.getBody().getData().traceId());

        // A draft declaration is checked again after the confirmation wait.
        var effects = mock(PageActionEffectReviewService.class);
        var review = mock(PageActionEffectReviewService.ActiveApproval.class);
        when(review.active()).thenReturn(true); when(review.effect()).thenReturn("PAGE_LOCAL_DRAFT");
        when(review.approvalId()).thenReturn(7L); when(review.revision()).thenReturn(3L);
        when(review.catalogHash()).thenReturn(event.getActionContractHash());
        when(effects.resolveApprovedForUpdate("bzjs12", "orders.list", "orders.enable"))
                .thenReturn(java.util.Optional.of(review));
        controller.setPageActionEffectReviews(effects);
        event.setEffectApprovalId(7L); event.setEffectApprovalRevision(3L);
        assertEquals(HttpStatus.OK, controller.claimPageAction("embed-1", "req-claim", "Bearer " + token,
                new PlatformEmbedPublicController.PageActionClaimRequest("req-claim", "orders.enable")).getStatusCode());
        when(effects.resolveApprovedForUpdate("bzjs12", "orders.list", "orders.enable"))
                .thenReturn(java.util.Optional.empty());
        assertEquals(HttpStatus.CONFLICT, controller.claimPageAction("embed-1", "req-claim", "Bearer " + token,
                new PlatformEmbedPublicController.PageActionClaimRequest("req-claim", "orders.enable")).getStatusCode());
    }

    @Test
    void claimRejectsChangedCatalogPolicyBeforeStartingBusinessAction() {
        var properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        var tokens = new PlatformEmbedTokenService(new ObjectMapper(), properties);
        var sessions = mock(PlatformEmbedSessionService.class);
        var events = mock(PlatformPageActionEventMapper.class);
        var catalog = mock(PageCatalogApplicationService.class);
        var action = mock(ActionView.class);
        var page = mock(com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView.class);
        when(action.id()).thenReturn(1L); when(action.pageId()).thenReturn(1L); when(page.id()).thenReturn(1L);
        when(action.riskLevel()).thenReturn("READ");
        when(action.sourceType()).thenReturn("MANUAL");
        when(catalog.findPageForAction(1L)).thenReturn(java.util.Optional.of(page));
        var controller = testController(tokens, sessions, mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), events);
        controller.setPageCatalog(catalog);
        when(sessions.requireActiveSession(eq("embed-1"), any())).thenReturn(activeSession());
        var event = new PlatformPageActionEventEntity();
        event.setId(42L); event.setSessionId("embed-1"); bindEvent(event);
        event.setRequestId("req-1"); event.setActionKey("orders.enable");
        event.setTargetPageKey("orders.list"); event.setStatus("REQUESTED");
        event.setTargetPageInstanceId("page-1");
        event.setActionContractHash(PageActionContractFingerprint.of(action, page, new ObjectMapper()));
        when(events.selectOne(any())).thenReturn(event);
        when(catalog.findActiveActionAndPageForUpdate("bzjs12", "orders.list", "orders.enable"))
                .thenReturn(java.util.Optional.of(new PageCatalogApplicationService.LockedPageAction(page, action)));
        var auth = "Bearer " + embedToken(tokens);
        var claim = new PlatformEmbedPublicController.PageActionClaimRequest("req-1", "orders.enable");

        // The catalog was strengthened after this unconfirmed event was queued.
        event.setConfirmRequired(false);
        when(action.confirmRequired()).thenReturn(true);
        assertEquals(HttpStatus.CONFLICT, controller.claimPageAction("embed-1", "req-1", auth, claim).getStatusCode());
        // Even a confirmed event cannot run after the Agent loses access.
        event.setConfirmRequired(true);
        when(action.allowedAgentIds()).thenReturn(List.of("different-agent"));
        assertEquals(HttpStatus.CONFLICT, controller.claimPageAction("embed-1", "req-1", auth, claim).getStatusCode());
        // An inactive/missing action or page is returned as empty by the locked lookup.
        when(catalog.findActiveActionAndPageForUpdate("bzjs12", "orders.list", "orders.enable"))
                .thenReturn(java.util.Optional.empty());
        assertEquals(HttpStatus.CONFLICT, controller.claimPageAction("embed-1", "req-1", auth, claim).getStatusCode());
        verify(events, never()).update(any(), any());
    }

    @Test
    void legacyNavigationWithoutActionDeclarationCannotBeClaimed() {
        var properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        var tokens = new PlatformEmbedTokenService(new ObjectMapper(), properties);
        var sessions = mock(PlatformEmbedSessionService.class);
        var events = mock(PlatformPageActionEventMapper.class);
        var controller = testController(tokens, sessions, mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), events);
        when(sessions.requireActiveSession(eq("embed-1"), any())).thenReturn(activeSession());
        var event = new PlatformPageActionEventEntity();
        event.setId(42L); event.setSessionId("embed-1"); bindEvent(event);
        event.setRequestId("nav-1"); event.setCommandType("NAVIGATE");
        event.setActionKey(PlatformPageBridgeCommandService.NAVIGATE_ACTION); event.setStatus("REQUESTED");
        when(events.selectOne(any())).thenReturn(event);
        when(events.update(any(), any())).thenReturn(1);
        assertEquals(HttpStatus.CONFLICT, controller.claimPageAction("embed-1", "nav-1", "Bearer " + embedToken(tokens),
                new PlatformEmbedPublicController.PageActionClaimRequest("nav-1",
                        PlatformPageBridgeCommandService.NAVIGATE_ACTION)).getStatusCode());
    }

    @Test
    void claimExpiresOnlyDocumentNavigationAndFailsClosedWithoutTimestamp() {
        var properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        var tokens = new PlatformEmbedTokenService(new ObjectMapper(), properties);
        var sessions = mock(PlatformEmbedSessionService.class);
        var events = mock(PlatformPageActionEventMapper.class);
        var controller = testController(tokens, sessions, mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), events);
        when(sessions.requireActiveSession(eq("embed-1"), any())).thenReturn(activeSession());
        var event = new PlatformPageActionEventEntity();
        event.setId(42L); event.setSessionId("embed-1"); bindEvent(event);
        event.setRequestId("nav-1"); event.setCommandType("NAVIGATE");
        event.setActionKey(PlatformPageBridgeCommandService.NAVIGATE_ACTION); event.setStatus("REQUESTED");
        event.setTargetPageKey("orders.list");
        event.setTargetPageInstanceId("page-1");
        event.setArgsJson("{\"documentNavigation\":true,\"resumeActionKey\":\"orders.enable\"}");
        var catalog = mock(PageCatalogApplicationService.class);
        var action = mock(ActionView.class);
        var page = mock(com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView.class);
        when(action.id()).thenReturn(1L); when(action.pageId()).thenReturn(1L); when(page.id()).thenReturn(1L);
        when(action.riskLevel()).thenReturn("READ");
        when(action.sourceType()).thenReturn("MANUAL");
        when(catalog.findPageForAction(1L)).thenReturn(java.util.Optional.of(page));
        event.setActionContractHash(PageActionContractFingerprint.of(action, page, new ObjectMapper()));
        when(catalog.findActiveActionAndPageForUpdate("bzjs12", "orders.list", "orders.enable"))
                .thenReturn(java.util.Optional.of(new PageCatalogApplicationService.LockedPageAction(page, action)));
        controller.setPageCatalog(catalog);
        when(events.selectOne(any())).thenReturn(event);
        when(events.update(any(), any())).thenReturn(1);
        String authorization = "Bearer " + embedToken(tokens);
        var claim = new PlatformEmbedPublicController.PageActionClaimRequest("nav-1", PlatformPageBridgeCommandService.NAVIGATE_ACTION);
        event.setRequestedAt(java.time.LocalDateTime.now().minusMinutes(30).minusSeconds(1));
        assertEquals(HttpStatus.CONFLICT, controller.claimPageAction("embed-1", "nav-1", authorization, claim).getStatusCode());
        event.setRequestedAt(java.time.LocalDateTime.now().plusMinutes(1));
        assertEquals(HttpStatus.CONFLICT, controller.claimPageAction("embed-1", "nav-1", authorization, claim).getStatusCode());
        event.setRequestedAt(null);
        assertEquals(HttpStatus.CONFLICT, controller.claimPageAction("embed-1", "nav-1", authorization, claim).getStatusCode());
        verify(events, never()).update(any(), any());
        event.setRequestedAt(java.time.LocalDateTime.now().minusMinutes(29));
        assertEquals(HttpStatus.OK, controller.claimPageAction("embed-1", "nav-1", authorization, claim).getStatusCode());
        event.setArgsJson("{\"resumeActionKey\":\"orders.enable\"}");
        event.setRequestedAt(java.time.LocalDateTime.now().minusDays(1));
        assertEquals(HttpStatus.OK, controller.claimPageAction("embed-1", "nav-1", authorization, claim).getStatusCode());
    }

    @Test
    void rejectsALateResultWithoutOverwritingTheTimeoutTerminalState() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        PlatformPageActionEventMapper pageActionEventMapper = mock(PlatformPageActionEventMapper.class);
        PlatformEmbedPublicController controller = testController(
                tokenService, sessionService, mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), pageActionEventMapper);
        String token = embedToken(tokenService);
        when(sessionService.requireActiveSession(eq("embed-1"), any())).thenReturn(activeSession());
        PlatformPageActionEventEntity event = new PlatformPageActionEventEntity();
        event.setId(43L);
        event.setRequestId("req-timeout");
        event.setSessionId("embed-1"); bindEvent(event);
        event.setActionKey("orders.enable");
        event.setStatus("TIMEOUT");
        when(pageActionEventMapper.selectOne(any())).thenReturn(event);

        ResponseEntity<ApiResult<PlatformEmbedPublicController.PageActionResultResponse>> response =
                controller.submitPageActionResult(
                        "embed-1", "req-timeout", "Bearer " + token,
                        new PlatformEmbedPublicController.PageActionResultRequest(
                                "1.0", "page.action.result", "req-timeout", "orders.enable",
                                "SUCCESS", Map.of("enabled", true), null, null, true));

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals("TIMEOUT", event.getStatus());
    }

    @Test
    void rebindsAnActiveSessionAfterTheSourceNavigationAcknowledgement() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        PlatformPageActionEventMapper pageActionEventMapper = mock(PlatformPageActionEventMapper.class);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                sessionService,
                mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class),
                mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class),
                pageActionEventMapper);
        String token = tokenService.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default")
                .appId("bzjs12")
                .projectCode("bzjs12")
                .agentId("orders-bot")
                .pageKey("orders.audit")
                .pageInstanceId("page-2")
                .route("/orders/audit")
                .origin("http://localhost:5173")
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "user-1", "global-1", "Alice", List.of("operator"), Map.of()))
                .build()).token();
        PlatformEmbedSessionEntity session = activeSession();
        session.setPageKey("orders.list");
        session.setPageInstanceId("page-1");
        session.setRoute("/orders");
        PlatformPageActionEventEntity navigation = new PlatformPageActionEventEntity();
        navigation.setRequestId("navigate-1");
        navigation.setSessionId("embed-1"); bindEvent(navigation);
        navigation.setCommandType("NAVIGATE");
        navigation.setActionKey(PlatformPageBridgeCommandService.NAVIGATE_ACTION);
        navigation.setTargetPageKey("orders.audit");
        navigation.setTargetPageInstanceId("page-1");
        navigation.setTargetRoute("/orders/audit");
        // The source page can acknowledge router navigation before the target
        // component has registered its Page Bridge. The target rebind remains
        // valid while the navigation event is already SUCCESS.
        navigation.setStatus("SUCCESS");
        org.mockito.Mockito.doReturn(session).when(sessionService).requireActiveSessionForNavigationRebind(eq("embed-1"), any());
        when(pageActionEventMapper.selectOne(any())).thenReturn(navigation);
        when(pageActionEventMapper.updateById(any(PlatformPageActionEventEntity.class))).thenReturn(1);

        ResponseEntity<ApiResult<PlatformEmbedPublicController.PageBridgeRebindResponse>> response =
                controller.rebindPageBridge(
                        "embed-1",
                        "Bearer " + token,
                        new PlatformEmbedPublicController.PageBridgeRebindRequest(
                                "navigate-1",
                                "orders.audit",
                                "page-2",
                                "/orders/audit",
                                List.of("orders.audit.search"),
                                "1.0.0-SNAPSHOT"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("SUCCESS", navigation.getStatus());
        verify(sessionService).rebindBridgeAfterNavigation(
                eq(session), any(), eq("orders.audit"), eq("page-2"), eq("/orders/audit"),
                eq(List.of("orders.audit.search")), eq("1.0.0-SNAPSHOT"));
        verify(pageActionEventMapper).updateById(argThat(updated ->
                "SUCCESS".equals(updated.getStatus())
                        && updated.getResultJson().contains("\"pageInstanceId\":\"page-2\"")));
    }

    @Test
    void acceptsAConcreteTargetRouteForTheRegisteredParameterizedRoutePattern() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        PlatformPageActionEventMapper pageActionEventMapper = mock(PlatformPageActionEventMapper.class);
        PlatformEmbedPublicController controller = testController(
                tokenService, sessionService, mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class), mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class), pageActionEventMapper);
        String targetRoute = "/team-build/cycle-management/audit/dept-1/cycle-2";
        String token = tokenService.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default").appId("bzjs12").projectCode("bzjs12").agentId("orders-bot")
                .pageKey("team.cycle-audit").pageInstanceId("page-2").route(targetRoute)
                .origin("http://localhost:5173")
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "user-1", "global-1", "Alice", List.of(), Map.of()))
                .build()).token();
        PlatformEmbedSessionEntity session = activeSession();
        session.setPageKey("orders.list");
        session.setPageInstanceId("page-1");
        session.setRoute("/orders");
        PlatformPageActionEventEntity navigation = new PlatformPageActionEventEntity();
        navigation.setRequestId("navigate-2");
        navigation.setSessionId("embed-1"); bindEvent(navigation);
        navigation.setCommandType("NAVIGATE");
        navigation.setActionKey(PlatformPageBridgeCommandService.NAVIGATE_ACTION);
        navigation.setTargetPageKey("team.cycle-audit");
        navigation.setTargetPageInstanceId("page-1");
        navigation.setTargetRoute("/team-build/cycle-management/audit/:depart/:cycle");
        navigation.setStatus("EXECUTING");
        org.mockito.Mockito.doReturn(session).when(sessionService).requireActiveSessionForNavigationRebind(eq("embed-1"), any());
        when(pageActionEventMapper.selectOne(any())).thenReturn(navigation);
        when(pageActionEventMapper.updateById(any(PlatformPageActionEventEntity.class))).thenReturn(1);

        ResponseEntity<ApiResult<PlatformEmbedPublicController.PageBridgeRebindResponse>> response =
                controller.rebindPageBridge("embed-1", "Bearer " + token,
                        new PlatformEmbedPublicController.PageBridgeRebindRequest(
                                "navigate-2", "team.cycle-audit", "page-2", targetRoute, List.of(), "1.0.0"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("SUCCESS", navigation.getStatus());
    }

    @Test
    void acceptsStructuredBusinessTerminalPageActionResult() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlatformEmbedTokenProperties tokenProperties = new PlatformEmbedTokenProperties();
        tokenProperties.setSecret("test-embed-token-secret");
        PlatformEmbedTokenService tokenService = new PlatformEmbedTokenService(objectMapper, tokenProperties);
        PlatformEmbedSessionService sessionService = mock(PlatformEmbedSessionService.class);
        PlatformPageActionEventMapper pageActionEventMapper = mock(PlatformPageActionEventMapper.class);
        PlatformEmbedPublicController controller = testController(
                tokenService,
                sessionService,
                mock(PlatformEmbedChatEventService.class),
                mock(CapabilityProxyClient.class),
                mock(RuntimeProxyClient.class),
                mock(com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.class),
                mock(PlatformEmbedStreamRelay.class),
                pageActionEventMapper);
        String token = embedToken(tokenService);
        PlatformEmbedSessionEntity session = activeSession();
        when(sessionService.requireActiveSession(eq("embed-1"), any())).thenReturn(session);
        PlatformPageActionEventEntity event = new PlatformPageActionEventEntity();
        event.setRequestId("req-1");
        event.setSessionId("embed-1"); bindEvent(event);
        event.setActionKey("orders.open");
        event.setStatus("EXECUTING");
        when(pageActionEventMapper.selectOne(any())).thenReturn(event);
        when(pageActionEventMapper.update(any(), any())).thenReturn(1);

        ResponseEntity<ApiResult<PlatformEmbedPublicController.PageActionResultResponse>> response =
                controller.submitPageActionResult(
                        "embed-1",
                        "req-1",
                        "Bearer " + token,
                        new PlatformEmbedPublicController.PageActionResultRequest(
                                "1.0",
                                "page.action.result",
                                "req-1",
                                "orders.open",
                                "PRECONDITION_FAILED",
                                Map.of("selectedCount", 0),
                                "Select a row before opening details",
                                null,
                                false));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("PRECONDITION_FAILED", response.getBody().getData().status());
        verify(pageActionEventMapper).update(eq(null), any());
    }

    private String embedToken(PlatformEmbedTokenService tokenService) {
        return tokenService.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default")
                .appId("bzjs12")
                .projectCode("bzjs12")
                .agentId("orders-bot")
                .pageKey("orders.list")
                .pageInstanceId("page-1")
                .route("/orders")
                .origin("http://localhost:5173")
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "user-1",
                        "global-1",
                        "Alice",
                        List.of("operator"),
                        Map.of("dept", "ops")))
                .build()).token();
    }

    private static ResponseEntity<ApiResult<PlatformEmbedPublicController.EmbedTokenExchangeResponse>> exchange(
            PlatformEmbedPublicController controller, String appKey, String eafAppKey,
            String timestamp, String eafTimestamp, String nonce, String eafNonce,
            String signature, String eafSignature, PlatformEmbedPublicController.EmbedTokenExchangeRequest request) {
        try {
            byte[] body = new ObjectMapper().writeValueAsBytes(request);
            return controller.exchangeToken(appKey, eafAppKey, timestamp, eafTimestamp, nonce, eafNonce,
                    signature, eafSignature, InternalServiceHmac.bodySha256Hex(body), "body-signature", body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void bindEvent(PlatformPageActionEventEntity event) {
        event.setTenantId("default"); event.setAppId("bzjs12"); event.setAgentId("orders-bot");
    }

    private PlatformEmbedSessionEntity activeSession() {
        PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
        session.setSessionId("embed-1");
        session.setTenantId("default");
        session.setAppId("bzjs12");
        session.setProjectCode("bzjs12");
        session.setAgentId("orders-bot");
        session.setExternalUserId("user-1");
        session.setGlobalUserId("global-1");
        session.setPageKey("orders.list");
        session.setPageInstanceId("page-1");
        session.setRoute("/orders");
        session.setOrigin("http://localhost:5173");
        session.setStatus("ACTIVE");
        return session;
    }
}

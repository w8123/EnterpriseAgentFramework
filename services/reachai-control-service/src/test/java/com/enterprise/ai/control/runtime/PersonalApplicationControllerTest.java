package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalApplicationControllerTest {
    @Test void malformedProjectBindingCannotEnterThePersonalCatalog() {
        assertFalse(PersonalApplicationController.published("AGENT",Map.of("enabled",true,
                "activeConfigVersionId",7,"projectCode"," ")));
    }

    private final ResourceAccessService access = mock(ResourceAccessService.class);
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final RuntimeTrustedAgentExecutionGateway agents = mock(RuntimeTrustedAgentExecutionGateway.class);
    private final PlatformRequestAuthorization auth = new PlatformRequestAuthorization(mock(PlatformAuthorizationService.class));
    private final PlatformAuthenticatedSession employee = new PlatformAuthenticatedSession(
            new PlatformPrincipal(9L,"employee","员工"),"pls_9",null,List.of(),List.of(),List.of());
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final ObjectMapper json = new ObjectMapper();
    private final PersonalApplicationController controller = new PersonalApplicationController(auth,access,runtime,
            agents,new InternalServiceAuthSigner("test-application-signing-fixture"),json,
            new BusinessApplicationDirectory(access,runtime));
    private final Map<String,Object> agent = Map.of("id","a","enabled",true,"activeConfigVersionId",41,
            "name","制度问答","allowedRolesJson","hidden");

    PersonalApplicationControllerTest() {
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE,employee);
        when(access.isRegistered("AGENT","a")).thenReturn(true);
        when(access.isRegistered("WORKFLOW","w")).thenReturn(true);
        when(access.allowsPersonalUse(9L,"AGENT","a")).thenReturn(true);
        when(access.allowsPersonalUse(9L,"WORKFLOW","w")).thenReturn(true);
        when(runtime.listWorkflowVersions("w")).thenReturn(ResponseEntity.ok(
                List.of(Map.of("id",17,"workflowId","w","status","ACTIVE"))));
    }

    @Test void audienceOnlySeesPublishedIndependentApplicationsAndReceivesTheirAnswer() throws Exception {
        when(access.allowedIds(employee,"AGENT","USE")).thenReturn(Set.of("a","draft","project"));
        when(runtime.listAgents(null,null)).thenReturn(ResponseEntity.ok(List.of(agent,
                Map.of("id","draft","enabled",true),Map.of("id","project","enabled",true,"activeConfigVersionId",1,"projectCode","erp"),
                Map.of("id","other","enabled",true,"activeConfigVersionId",3))));
        assertEquals(List.of(new PersonalApplicationController.App("AGENT","a","制度问答",null)),controller.list(request));
        assertThrows(ResponseStatusException.class,() -> controller.run(request,"AGENT","a",Map.of("message","hello")));
        verifyNoInteractions(agents);
        when(access.allows(employee,"AGENT","a","USE")).thenReturn(true);
        when(runtime.getAgent("a")).thenReturn(ResponseEntity.ok(agent));
        when(agents.executeTrusted(argThat(body -> agent.get("activeConfigVersionId").equals(body.get("agentConfigVersionId"))),
                eq("PERSONAL_APP"),eq("default"),eq("platform-user:9")))
                .thenReturn(ResponseEntity.ok(Map.of("success",true,"answer","hello","trace","hidden")));
        assertThrows(ResponseStatusException.class,() -> controller.run(request,"AGENT","a",
                Map.of("message","hello","roles",List.of("admin"))));
        var result = controller.run(request,"AGENT","a",Map.of("message","hello"));
        assertEquals("{\"output\":\"hello\"}",json.writeValueAsString(result));
        when(runtime.getAgent("a")).thenReturn(ResponseEntity.ok(Map.of("id","a","enabled",false)));
        assertThrows(ResponseStatusException.class,() -> controller.run(request,"AGENT","a",Map.of("message","hello")));
    }

    @Test void signsWorkflowIdentityAndRejectsOverrides() {
        when(access.allows(employee,"WORKFLOW","w","USE")).thenReturn(true);
        when(runtime.getWorkflow("w")).thenReturn(ResponseEntity.ok(Map.of("id","w","status","ACTIVE")));
        assertThrows(ResponseStatusException.class,() -> controller.run(request,"WORKFLOW","w",
                Map.of("input", Map.of("params",Map.of("userId","other")))));
        when(runtime.runPersonalWorkflow(anyMap(),any())).thenAnswer(invocation -> {
            Map<String,String> headers = invocation.getArgument(0);
            assertEquals("platform-user:9",headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID));
            assertEquals(InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE));
            byte[] exact = invocation.getArgument(1);
            assertEquals(Map.of("workflowId","w","input",Map.of("question","leave")),json.readValue(exact,Map.class));
            return ResponseEntity.ok(Map.of("success",true,"answer","OK","traceId","hidden","workflowId","w","versionId",17));
        });
        assertEquals("OK",controller.run(request,"WORKFLOW","w",Map.of("input",Map.of("question","leave"))).output());
    }

    @Test void answerAndEmptyFallbackAreWithheldAcrossAudienceAndVersionChanges() throws Exception {
        when(access.allows(employee,"AGENT","a","USE")).thenReturn(true);
        when(runtime.getAgent("a")).thenReturn(ResponseEntity.ok(agent));
        var allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(access.allowsPersonalUse(9L,"AGENT","a")).thenAnswer(i -> allowed.get());
        when(agents.executeTrusted(any(),eq("PERSONAL_APP"),eq("default"),eq("platform-user:9")))
                .thenAnswer(i -> {
                    allowed.set(false);
                    return ResponseEntity.ok(Map.of("success",true,"answer","unreleased"));
                });
        assertEquals(403,assertThrows(ResponseStatusException.class,
                () -> controller.run(request,"AGENT","a",Map.of("message","hello"))).getStatusCode().value());
        allowed.set(true);
        when(runtime.getAgent("a")).thenReturn(ResponseEntity.ok(agent)).thenReturn(ResponseEntity.ok(
                Map.of("id","a","enabled",true,"activeConfigVersionId",42)));
        doReturn(ResponseEntity.ok(Map.of("success",true))).when(agents).executeTrusted(any(),any(),any(),any());
        assertEquals(403,assertThrows(ResponseStatusException.class,
                () -> controller.run(request,"AGENT","a",Map.of("message","hello"))).getStatusCode().value());
    }

    @Test void workflowChecksReturnedVersionAndLiveAudienceBeforeDelivering() {
        when(access.allows(employee,"WORKFLOW","w","USE")).thenReturn(true);
        when(runtime.getWorkflow("w")).thenReturn(ResponseEntity.ok(Map.of("id","w","status","ACTIVE")));
        var allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(access.allowsPersonalUse(9L,"WORKFLOW","w")).thenAnswer(i -> allowed.get());
        when(runtime.runPersonalWorkflow(anyMap(),any())).thenAnswer(i -> {
            allowed.set(false);
            return ResponseEntity.ok(Map.of("success",true,"answer","unreleased","workflowId","w","versionId",17));
        });
        var input = Map.<String,Object>of("input",Map.of());
        assertEquals(403,assertThrows(ResponseStatusException.class,
                () -> controller.run(request,"WORKFLOW","w",input)).getStatusCode().value());
        allowed.set(true);
        for (var stale : List.of(Map.of("workflowId","w","versionId",16), Map.of("workflowId","other","versionId",17),
                Map.of("workflowId","w"))) {
            var reply = new java.util.HashMap<String,Object>(stale);
            reply.put("success", true);
            reply.put("answer", "unreleased");
            doReturn(ResponseEntity.ok(reply)).when(runtime).runPersonalWorkflow(anyMap(),any());
            assertEquals(403,assertThrows(ResponseStatusException.class,
                    () -> controller.run(request,"WORKFLOW","w",input)).getStatusCode().value());
        }
    }

    @Test void lookupGatewaySignsTheMinimalRequestAndSendsNoMemoryOrUserData() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var received = new java.util.concurrent.atomic.AtomicReference<byte[]>();
        var digest = new java.util.concurrent.atomic.AtomicReference<String>();
        var source = new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/internal/runtime/agents/execution-target",exchange -> {
            received.set(exchange.getRequestBody().readAllBytes());
            digest.set(exchange.getRequestHeaders().getFirst(InternalServiceAuthHeaders.BODY_SHA256));
            source.set(exchange.getRequestHeaders().getFirst(InternalServiceAuthHeaders.IDENTITY_SOURCE));
            byte[] data = json.writeValueAsBytes(Map.of("id","canonical"));
            exchange.sendResponseHeaders(200,data.length);
            exchange.getResponseBody().write(data);
            exchange.close();
        });
        server.start();
        try {
            var gateway = new RuntimeTrustedAgentExecutionGateway(new InternalServiceAuthSigner("test-fixture"),
                    json,mock(RuntimeAgentStreamProxy.class),"http://127.0.0.1:" + server.getAddress().getPort());
            assertEquals("canonical",gateway.executionTarget("alias").getBody().get("id"));
            assertEquals(Map.of("lookup","alias"),json.readValue(received.get(),Map.class));
            assertEquals("AGENT",source.get());
            assertEquals(com.enterprise.ai.common.internalauth.InternalServiceHmac.bodySha256Hex(received.get()),digest.get());
        } finally {
            server.stop(0);
        }
    }

    @Test void aliasesCannotBypassUseOrGrantDebugRights() {
        var target = new RuntimeControllerFixture(runtime).execution(agents).build();
        var management = new RuntimeManagementAccess(auth,null);
        management.resourceAccess(access);
        target.setRuntimeManagementAccess(management);
        when(agents.executionTarget("alias")).thenReturn(ResponseEntity.ok(agent));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            assertThrows(ResponseStatusException.class,() -> target.executeAgent(null,Map.of("keySlug","alias","message","hi")));
            when(access.allows(employee,"AGENT","a","USE")).thenReturn(true);
            assertThrows(ResponseStatusException.class,() -> target.executeAgent(null,
                    Map.of("agentId","alias","debugConfigVersionId",31L,"targetId","other")));
            assertThrows(ResponseStatusException.class,() -> target.gatewayAgentChat("alias",Map.of("message","hi")));
            verify(agents,never()).executeTrusted(anyMap(),anyString(),anyString());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }
}

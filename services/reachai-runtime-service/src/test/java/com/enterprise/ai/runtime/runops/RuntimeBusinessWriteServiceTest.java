package com.enterprise.ai.runtime.runops;

import com.enterprise.ai.common.agent.BusinessWriteContract;
import com.enterprise.ai.common.agent.BusinessWriteContract.Command;
import com.enterprise.ai.common.capability.*;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialRuntime;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.enterprise.ai.runtime.runops.consolehttpapi.RuntimeHttpApiConnectionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeBusinessWriteServiceTest {
    private static final String HASH = "a".repeat(64);
    private final ObjectMapper json = new ObjectMapper();
    private final RuntimeCapabilityCatalogClient capability = mock(RuntimeCapabilityCatalogClient.class);
    private final RuntimeHttpApiConnectionService connections = mock(RuntimeHttpApiConnectionService.class);
    private final WorkflowHttpClient http = mock(WorkflowHttpClient.class);
    private final RuntimeRunLifecycleService runs = mock(RuntimeRunLifecycleService.class);
    private final RuntimeBusinessWriteService service = new RuntimeBusinessWriteService(capability, connections, http, runs, json);
    private final RuntimeBusinessWriteController endpoint = new RuntimeBusinessWriteController(service);
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @BeforeEach void setUp() {
        request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL, BusinessWriteContract.SOURCE, "east", "alice"));
    }

    private Command command(String kind, String ref) {
        return new Command(7L, "erp", kind, ref, "saveOrder", HASH, List.of("buyer"),
                Map.of("quantity", 5), "bot", "41", null, null);
    }

    private Map<String,Object> definition() {
        var result = new HashMap<String,Object>();
        result.put("qualifiedName", "erp.save");
        result.put("projectCode", "erp");
        result.put("projectId", 7L);
        result.put("enabled", true);
        result.put("sourceAvailability", "READY");
        result.put("assetType", "BUSINESS_METHOD");
        result.put("executionRevision", "b".repeat(64));
        result.put("assetId", 12L);
        result.put("acceptedRevisionId", 13L);
        result.put("bindingHash", "c".repeat(64));
        result.put("businessContractHash", "d".repeat(64));
        result.put("contractHash", HASH);
        result.put("sideEffect", "WRITE");
        return result;
    }

    @Test void sdkReceivesTheBoundEmployeeAndRevisionOnlyOnceForTheStableExecution() {
        var cmd = command("CAPABILITY", "erp.save");
        assertThrows(ResponseStatusException.class, () -> endpoint.execute(new MockHttpServletRequest(), cmd));
        when(capability.getToolDefinition(cmd.sourceRef())).thenReturn(definition());
        var ready = endpoint.preflight(request, cmd);
        assertEquals("READY", ready.status());
        verifyNoInteractions(runs);
        verify(capability, never()).invokeTool(any(), any());
        when(runs.claimBusinessWrite(anyString(), eq("execution-1"), eq("bot"), eq(41L),
                eq("CAPABILITY"), eq("erp.save"), any())).thenReturn(77L).thenThrow(new DuplicateKeyException("already claimed"));
        when(capability.invokeTool(eq("erp.save"), anyMap())).thenAnswer(call -> {
            Map<String,Object> wire = call.getArgument(1);
            var employee = (WorkflowExecutionIdentity) wire.get(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE);
            assertEquals("east", employee.tenantId());
            assertEquals("alice", employee.userId());
            assertEquals(List.of("buyer"), employee.roles());
            assertEquals("execution-1", wire.get("idempotencyKey"));
            var constraints = (Map<?,?>) wire.get("constraints");
            assertEquals("b".repeat(64), constraints.get("expectedExecutionRevision"));
            assertEquals(13L, constraints.get("expectedAcceptedRevisionId"));
            assertEquals(true, constraints.get("requireUserIdentity"));
            return new CapabilityInvocationResponse(CapabilityInvocationRequest.CONTRACT_VERSION, "execution-1",
                    "erp.save", null, null, CapabilityInvocationStatus.SUCCEEDED, true, Map.of("secret", "private"),
                    null, null, CapabilityInvocationFailureCategory.NONE, false, 4L, 1, null, Map.of());
        });
        var dispatch = cmd.dispatch("execution-1", ready.runtimeVersion());
        var result = endpoint.execute(request, dispatch);
        assertEquals("SUCCEEDED", result.status());
        assertFalse(result.toString().contains("private"));
        var replay = endpoint.execute(request, dispatch);
        assertEquals("UNKNOWN", replay.status());
        assertEquals(result.traceId(), replay.traceId());
        verify(capability).invokeTool(eq("erp.save"), anyMap());
    }

    @Test void failedChecksAndUncertainDispatchAreDiagnosableWithoutRawExceptions() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RuntimeBusinessWriteService.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var cmd = command("CAPABILITY", "erp.save");
            var error = new IllegalStateException("private-argument");
            when(capability.getToolDefinition(cmd.sourceRef())).thenThrow(error).thenReturn(definition());
            assertEquals("FAILED", endpoint.preflight(request, cmd).status());
            var ready = endpoint.preflight(request, cmd);
            var dispatch = cmd.dispatch("failed-claim", ready.runtimeVersion());
            when(runs.claimBusinessWrite(anyString(), anyString(), anyString(), anyLong(),
                    anyString(), anyString(), any())).thenThrow(error).thenReturn(71L);
            var unknown = endpoint.execute(request, dispatch);
            assertEquals("UNKNOWN", unknown.status());
            verify(capability, never()).invokeTool(any(), any());
            when(capability.invokeTool(any(), any())).thenThrow(error);
            doThrow(error).when(runs).finishBusinessWrite(anyString(), eq(71L), eq(false));
            assertEquals("UNKNOWN", endpoint.execute(request, cmd.dispatch("lost-reply", ready.runtimeVersion())).status());
            verify(capability).invokeTool(any(), any());
            var logs = appender.list.stream().map(e -> e.getFormattedMessage()).toList();
            for (String phase : List.of("preflight", "claim", "dispatch", "finish")) {
                assertTrue(logs.stream().anyMatch(line -> line.contains("phase=" + phase)), logs.toString());
            }
            assertTrue(logs.toString().contains(unknown.traceId()));
            assertFalse(logs.toString().contains("private-argument"));
            assertFalse(logs.toString().contains("quantity"));
            assertTrue(appender.list.stream().allMatch(e -> e.getThrowableProxy() == null));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test void unavailableOrReboundSdkCannotDispatch() {
        var cmd = command("CAPABILITY", "erp.save");
        var def = definition();
        when(capability.getToolDefinition(cmd.sourceRef())).thenReturn(def);
        var ready = endpoint.preflight(request, cmd);
        def.put("acceptedRevisionId", 14L);
        assertEquals("FAILED", endpoint.execute(request, cmd.dispatch("x1", ready.runtimeVersion())).status());
        for (String risk : List.of("READ", "IRREVERSIBLE")) {
            def.put("sideEffect", risk);
            assertEquals("FAILED", endpoint.preflight(request, cmd).status());
        }
        verifyNoInteractions(runs);
        verify(capability, never()).invokeTool(any(), any());
    }

    private Command httpCommand() {
        return command("HTTP_API", "http-api:erp:default:" + "a".repeat(64));
    }

    private HttpApiConsoleContracts.ExecutionContext configureHttp(String responses) throws Exception {
        var cmd = httpCommand();
        var contract = json.readTree("""
                {"identity":{"method":"POST","routeTemplate":"/orders",
                    "mappingConditions":{"consumes":["application/json"],"produces":["application/json"],"conditions":[]}},
                 "parameters":[],"requestBody":{"required":true,"contentTypes":["application/json"],
                    "schema":{"type":"object","properties":{"quantity":{"type":"integer"}},"required":["quantity"]}},
                 "responses":[%s],
                 "authentication":{"state":"UNKNOWN","schemes":[],"requiredHeaderNames":[]},"sideEffect":"WRITE"}
                """.formatted(responses));
        var owner = new HttpApiConsoleContracts.ExecutionContext(HttpApiConsoleContracts.VERSION, 17L, cmd.sourceRef(),
                7L, "erp", "default", "POST", "/orders", true, "ACCEPTED", null, HASH, HASH,
                "e".repeat(64), contract, false, "write", true, null);
        when(capability.getHttpApiMcpExecutionContext(cmd.sourceRef(), "erp"))
                .thenReturn(new HttpApiConsoleContracts.McpExecutionContext(owner, true));
        when(connections.view(owner)).thenReturn(new HttpApiConsoleContracts.ConnectionView(
                cmd.sourceRef(), 7L, "erp", "default", "https://erp.internal", "BEARER",
                "credential", "员工", HASH, 2L, "CONFIGURED", null, "https://erp.internal/orders", null,
                true, "PROJECT_DEFAULT", true, false, null, null));
        var bound = new RuntimeHttpApiConnectionService.ConnectionSnapshot(
                7L, "erp", "default", "https://erp.internal", "BEARER", "credential", 2L, "PROJECT_DEFAULT", 1L);
        when(connections.snapshot(owner)).thenReturn(bound);
        when(connections.selectedCredential("BEARER", "credential", owner))
                .thenReturn(new RuntimeWorkflowCredentialRuntime("credential", "员工", "BEARER", Map.of(), HASH));
        return owner;
    }

    @Test void httpWriteRequiresEmployeePreflightPinnedConnectionAndUnambiguousAcknowledgment() throws Exception {
        var cmd = httpCommand();
        var owner = configureHttp("""
                {"status":"200","schema":{"type":"object"},"contentTypes":["application/json"]}
                """);
        var bound = connections.snapshot(owner);
        doThrow(new IllegalStateException("no employee session")).doNothing().when(http).preflightEmployeeWrite(any());
        assertEquals("FAILED", endpoint.preflight(request, cmd).status());
        var ready = endpoint.preflight(request, cmd);
        assertEquals("READY", ready.status());
        verify(http, never()).execute(any());
        when(connections.snapshot(owner)).thenReturn(null);
        assertEquals("FAILED", endpoint.execute(request, cmd.dispatch("a", ready.runtimeVersion())).status());
        verifyNoInteractions(runs);
        when(connections.snapshot(owner)).thenReturn(bound);
        when(runs.claimBusinessWrite(any(), any(), any(), any(), any(), any(), any())).thenReturn(18L);
        when(http.execute(any())).thenAnswer(call -> {
            WorkflowHttpClient.HttpExecutionRequest actual = call.getArgument(0);
            assertTrue(actual.employeeTokenRequired());
            assertFalse(actual.followRedirects());
            assertEquals("alice", actual.identity().userId());
            assertEquals("https://erp.internal/orders", actual.url());
            return response(Map.of("code", 0));
        }).thenReturn(response(Map.of("code", 500)), response(Map.of("quantity", 5)))
                .thenThrow(new IllegalStateException("lost connection"));
        assertEquals("SUCCEEDED", endpoint.execute(request, cmd.dispatch("a", ready.runtimeVersion())).status());
        for (String id : List.of("b", "c", "d")) {
            assertEquals("UNKNOWN", endpoint.execute(request, cmd.dispatch(id, ready.runtimeVersion())).status());
        }
        verify(http, times(4)).execute(any());
        verify(capability, never()).invokeTool(any(), any());
    }

    @Test void onlyTheExactStatusMediaAndShapeCanAcknowledgeAnHttpWrite() throws Exception {
        var owner = configureHttp("""
                {"status":"200","schema":{"type":"array","items":{"type":"object"}},"contentTypes":["application/json"]},
                {"status":"201","schema":{"type":"object","required":["receipt"],
                    "properties":{"receipt":{"type":"integer","readOnly":true}}},"contentTypes":["application/json"]},
                {"status":"400","schema":{"type":"object"},"contentTypes":["application/json"]}
                """);
        var original = owner.acceptedContract().deepCopy();
        Map<String,Object> body = Map.of("success", true, "receipt", 42);
        assertHttpOutcome("UNKNOWN", response(body));
        assertHttpOutcome("UNKNOWN", response(201, "text/plain", body));
        assertHttpOutcome("UNKNOWN", response(201, "application/problem+json", body));
        assertHttpOutcome("UNKNOWN", response(201, "application/json", Map.of("success", true)));
        assertHttpOutcome("UNKNOWN", response(201, "application/json", Map.of("success", true, "receipt", "invalid")));
        assertHttpOutcome("SUCCEEDED", response(201, "Application/JSON; charset=utf-8", body));
        assertEquals(original, owner.acceptedContract());
    }

    @Test void noWildcardDuplicateOrAsynchronousStatusCanAcknowledgeAnHttpWrite() throws Exception {
        configureHttp("""
                {"status":"200","schema":{"type":"object"},"contentTypes":["application/json"]},
                {"status":"200","schema":{"type":"array"},"contentTypes":["application/json"]},
                {"status":"2XX","schema":{"type":"object"},"contentTypes":["application/json"]},
                {"status":"DEFAULT","schema":{"type":"object"},"contentTypes":["application/json"]},
                {"status":"202","schema":{"type":"object"},"contentTypes":["application/json"]},
                {"status":"207","schema":{"type":"object"},"contentTypes":["application/json"]}
                """);
        for (int status : List.of(200, 201, 202, 204, 206, 207, 299))
            assertHttpOutcome("UNKNOWN", response(status, "application/json", Map.of("success", true)));
    }

    @Test void conflictingOrPendingOutcomesStayUnknownAfterDispatch() throws Exception {
        configureHttp("""
                {"status":"200","schema":{"type":"object"},"contentTypes":["application/json"]}
                """);
        for (String flag : List.of("pending", "queued", "async", "processing", "partial", "failed"))
            assertHttpOutcome("UNKNOWN", response(Map.of("success", true, flag, true)));
        assertHttpOutcome("UNKNOWN", response(Map.of("code", 0, "completed", false)));
        assertHttpOutcome("UNKNOWN", response(Map.of("success", true, "statusCode", 202)));
        assertHttpOutcome("UNKNOWN", response(Map.of("success", true, "ok", false)));
        assertHttpOutcome("UNKNOWN", response(Map.of("code", 0, "state", "PENDING")));
        assertHttpOutcome("UNKNOWN", response(Map.of("success", true, "errors", List.of("not applied"))));
        assertHttpOutcome("UNKNOWN", response(Map.of("status", 200)));
        assertHttpOutcome("UNKNOWN", response(Map.of("errorCode", 0)));
        assertHttpOutcome("UNKNOWN", response(Map.of("code", 0, "errorCode", 500)));
        assertHttpOutcome("UNKNOWN", response(Map.of("success", true, "completed", "false")));
        assertHttpOutcome("SUCCEEDED", response(Map.of("success", true, "status", 200, "pending", false)));
    }

    private void assertHttpOutcome(String expected, WorkflowHttpClient.HttpExecutionResult result) {
        var cmd = httpCommand();
        var ready = endpoint.preflight(request, cmd);
        assertEquals("READY", ready.status());
        when(runs.claimBusinessWrite(any(), any(), any(), any(), any(), any(), any())).thenReturn(18L);
        when(http.execute(any())).thenReturn(result);
        String executionId = UUID.randomUUID().toString();
        var reply = endpoint.execute(request, cmd.dispatch(executionId, ready.runtimeVersion()));
        assertEquals(expected, reply.status(), result::toString);
        verify(runs).finishBusinessWrite(BusinessWriteContract.traceId(executionId), 18L, "SUCCEEDED".equals(expected));
    }

    private WorkflowHttpClient.HttpExecutionResult response(Map<String,Object> body) {
        return response(200, "application/json", body);
    }

    private WorkflowHttpClient.HttpExecutionResult response(int status, String type, Map<String,Object> body) {
        return new WorkflowHttpClient.HttpExecutionResult(true, "OK", status, Map.of(), "{}", body,
                type, 12L, 48, 0, "https://erp.internal/orders");
    }
}

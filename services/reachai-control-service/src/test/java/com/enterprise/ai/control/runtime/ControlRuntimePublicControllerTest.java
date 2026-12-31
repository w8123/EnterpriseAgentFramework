package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver;
import com.enterprise.ai.control.identity.PlatformBearerAuthService;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ControlRuntimePublicControllerTest {

    @Test
    void keepsPublicRuntimeRouteShapeOnControlService() throws Exception {
        Method executeAgent = ControlRuntimePublicController.class
                .getDeclaredMethod("executeAgent", String.class, Map.class);
        Method executeAgentDetailed = ControlRuntimePublicController.class
                .getDeclaredMethod("executeAgentDetailed", String.class, Map.class);
        Method executeAgentStream = ControlRuntimePublicController.class
                .getDeclaredMethod("executeAgentStream", String.class, Map.class);
        Method clearAgentSession = ControlRuntimePublicController.class
                .getDeclaredMethod("clearAgentSession", String.class, String.class);
        Method routeEvaluation = ControlRuntimePublicController.class.getDeclaredMethod("routeEvaluation", int.class);
        Method getTrace = ControlRuntimePublicController.class.getDeclaredMethod("getTrace", String.class);
        Method runOpsDetail = ControlRuntimePublicController.class.getDeclaredMethod("runOpsDetail", String.class);
        Method runOpsRecent = ControlRuntimePublicController.class
                .getDeclaredMethod("runOpsRecent", String.class, String.class, String.class, String.class,
                        String.class, String.class, String.class, int.class, int.class);
        Method runOpsOverview = ControlRuntimePublicController.class
                .getDeclaredMethod("runOpsOverview", String.class, int.class);
        Method runOpsDiagnostics = ControlRuntimePublicController.class
                .getDeclaredMethod("runOpsDiagnostics", String.class, String.class, String.class, String.class,
                        String.class, String.class, String.class, int.class, int.class);
        Method runOpsCompare = ControlRuntimePublicController.class
                .getDeclaredMethod("runOpsCompare", String.class, String.class);
        Method runOpsReplay = ControlRuntimePublicController.class
                .getDeclaredMethod("runOpsReplay", String.class, Map.class);
        Method gatewayAgentChat = ControlRuntimePublicController.class
                .getDeclaredMethod("gatewayAgentChat", String.class, Map.class);
        Method gatewayCatalog = ControlRuntimePublicController.class
                .getDeclaredMethod("gatewayCatalog", Long.class);
        Method listWorkflows = ControlRuntimePublicController.class
                .getDeclaredMethod("listWorkflows", Long.class, String.class, String.class, String.class,
                        String.class);
        Method searchWorkflows = ControlRuntimePublicController.class
                .getDeclaredMethod("searchWorkflows", Long.class, String.class, String.class, String.class,
                        String.class, String.class, Integer.class, Integer.class);
        Method createWorkflow = ControlRuntimePublicController.class
                .getDeclaredMethod("createWorkflow", Map.class);
        Method getWorkflow = ControlRuntimePublicController.class.getDeclaredMethod("getWorkflow", String.class);
        Method updateWorkflow = ControlRuntimePublicController.class
                .getDeclaredMethod("updateWorkflow", String.class, Map.class);
        Method deleteWorkflow = ControlRuntimePublicController.class.getDeclaredMethod("deleteWorkflow", String.class);
        Method graphNodeTypes = ControlRuntimePublicController.class.getDeclaredMethod("graphNodeTypes");
        Method validateWorkflowRuntime = ControlRuntimePublicController.class
                .getDeclaredMethod("validateWorkflowRuntime", Map.class);
        Method workflowWorkingCopy = ControlRuntimePublicController.class
                .getDeclaredMethod("workflowWorkingCopy", String.class);
        Method saveWorkflowWorkingCopy = ControlRuntimePublicController.class
                .getDeclaredMethod("saveWorkflowWorkingCopy", String.class, Map.class);
        Method debugWorkflowNode = ControlRuntimePublicController.class
                .getDeclaredMethod("debugWorkflowNode", Map.class);
        Method debugWorkflowRun = ControlRuntimePublicController.class
                .getDeclaredMethod("debugWorkflowRun", Map.class);
        Method createWorkflowAiCodingWorkflow = ControlRuntimePublicController.class
                .getDeclaredMethod("createWorkflowAiCodingWorkflow", Map.class, String.class);
        Method workflowAiCodingContext = ControlRuntimePublicController.class
                .getDeclaredMethod("workflowAiCodingContext", String.class);
        Method replaceWorkflowAiCodingResourceBindings = ControlRuntimePublicController.class
                .getDeclaredMethod("replaceWorkflowAiCodingResourceBindings", String.class, Map.class);
        Method validateWorkflowAiCoding = ControlRuntimePublicController.class
                .getDeclaredMethod("validateWorkflowAiCoding", String.class, Map.class);
        Method patchWorkflowAiCoding = ControlRuntimePublicController.class
                .getDeclaredMethod("patchWorkflowAiCoding", String.class, Map.class);
        Method runWorkflowAiCoding = ControlRuntimePublicController.class
                .getDeclaredMethod("runWorkflowAiCoding", String.class, Map.class);
        Method workflowAiCodingVersions = ControlRuntimePublicController.class
                .getDeclaredMethod("workflowAiCodingVersions", String.class);
        Method publishWorkflowAiCoding = ControlRuntimePublicController.class
                .getDeclaredMethod("publishWorkflowAiCoding", String.class, Map.class);
        Method workflowAiCodingRuns = ControlRuntimePublicController.class
                .getDeclaredMethod("workflowAiCodingRuns", String.class, Integer.class, Integer.class);
        Method workflowAiCodingRunDetail = ControlRuntimePublicController.class
                .getDeclaredMethod("workflowAiCodingRunDetail", String.class, String.class);
        Method workflowAiCodingPageAssistantCatalog = ControlRuntimePublicController.class
                .getDeclaredMethod("workflowAiCodingPageAssistantCatalog", String.class);
        Method validateWorkflowAiCodingPageAssistant = ControlRuntimePublicController.class
                .getDeclaredMethod("validateWorkflowAiCodingPageAssistant", String.class, Map.class);
        Method smokeTestWorkflowAiCodingPageAssistant = ControlRuntimePublicController.class
                .getDeclaredMethod("smokeTestWorkflowAiCodingPageAssistant", String.class, Map.class, String.class);
        Method listWorkflowVersions = ControlRuntimePublicController.class
                .getDeclaredMethod("listWorkflowVersions", String.class);
        Method publishWorkflowVersion = ControlRuntimePublicController.class
                .getDeclaredMethod("publishWorkflowVersion", String.class, Map.class);
        Method validateWorkflowVersion = ControlRuntimePublicController.class
                .getDeclaredMethod("validateWorkflowVersion", String.class);
        Method rollbackWorkflowVersion = ControlRuntimePublicController.class
                .getDeclaredMethod("rollbackWorkflowVersion", String.class, Long.class, Map.class);
        Method attachPageAssistantWorkflowTool = ControlRuntimePublicController.class
                .getDeclaredMethod("attachPageAssistantWorkflowTool", String.class, Map.class);
        Method listWorkflowCredentials = ControlRuntimePublicController.class
                .getDeclaredMethod("listWorkflowCredentials", Long.class, String.class);
        Method createWorkflowCredential = ControlRuntimePublicController.class
                .getDeclaredMethod("createWorkflowCredential", Map.class);
        Method updateWorkflowCredential = ControlRuntimePublicController.class
                .getDeclaredMethod("updateWorkflowCredential", Long.class, Map.class);
        Method deleteWorkflowCredential = ControlRuntimePublicController.class
                .getDeclaredMethod("deleteWorkflowCredential", Long.class);
        Method listAgents = ControlRuntimePublicController.class
                .getDeclaredMethod("listAgents", Long.class, String.class);
        Method createAgent = ControlRuntimePublicController.class.getDeclaredMethod("createAgent", Map.class);
        Method getAgent = ControlRuntimePublicController.class.getDeclaredMethod("getAgent", String.class);
        Method updateAgent = ControlRuntimePublicController.class.getDeclaredMethod("updateAgent", String.class, Map.class);
        Method deleteAgent = ControlRuntimePublicController.class.getDeclaredMethod("deleteAgent", String.class);
        Method createRuntimeDebugSession = ControlRuntimePublicController.class
                .getDeclaredMethod("createRuntimeDebugSession", Map.class);
        Method getRuntimeDebugSession = ControlRuntimePublicController.class
                .getDeclaredMethod("getRuntimeDebugSession", String.class);
        Method submitRuntimeDebugSession = ControlRuntimePublicController.class
                .getDeclaredMethod("submitRuntimeDebugSession", String.class, Map.class);
        Method cancelRuntimeDebugSession = ControlRuntimePublicController.class
                .getDeclaredMethod("cancelRuntimeDebugSession", String.class);
        Method createRuntimeDebugSessionStream = ControlRuntimePublicController.class
                .getDeclaredMethod("createRuntimeDebugSessionStream", Map.class);
        Method submitRuntimeDebugSessionStream = ControlRuntimePublicController.class
                .getDeclaredMethod("submitRuntimeDebugSessionStream", String.class, Map.class);
        Method listHumanApprovals = ControlRuntimePublicController.class
                .getDeclaredMethod("listHumanApprovals", String.class, String.class, int.class);

        assertArrayEquals(new String[] {"/api/runtime/agents/execute"},
                executeAgent.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/agents/execute/detailed"},
                executeAgentDetailed.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/agents/execute/stream"},
                executeAgentStream.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/agents/sessions/{sessionId}"},
                clearAgentSession.getAnnotation(DeleteMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/agents/route-evaluation"},
                routeEvaluation.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/traces/{traceId}"}, getTrace.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/traces/{traceId}"}, runOpsDetail.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/traces/recent"}, runOpsRecent.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/overview"}, runOpsOverview.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/diagnostics"}, runOpsDiagnostics.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/traces/{traceId}/compare/{candidateTraceId}"},
                runOpsCompare.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/traces/{traceId}/replay"},
                runOpsReplay.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/v1/agents/{key}/chat", "/gateway/agents/{key}/chat"},
                gatewayAgentChat.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/gateway/catalog"},
                gatewayCatalog.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows"}, listWorkflows.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/search"}, searchWorkflows.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows"}, createWorkflow.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{id}"}, getWorkflow.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{id}"}, updateWorkflow.getAnnotation(PutMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{id}"}, deleteWorkflow.getAnnotation(DeleteMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/graph-node-types"},
                graphNodeTypes.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/runtime-validation"},
                validateWorkflowRuntime.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{id}/working-copy"},
                workflowWorkingCopy.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{id}/working-copy"},
                saveWorkflowWorkingCopy.getAnnotation(PutMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/studio/debug-node"},
                debugWorkflowNode.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/studio/debug-run"},
                debugWorkflowRun.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/ai-coding/workflows"},
                createWorkflowAiCodingWorkflow.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/context"},
                workflowAiCodingContext.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/resource-bindings"},
                replaceWorkflowAiCodingResourceBindings.getAnnotation(PutMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/validate"},
                validateWorkflowAiCoding.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/patch"},
                patchWorkflowAiCoding.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/run"},
                runWorkflowAiCoding.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/versions"},
                workflowAiCodingVersions.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/publish"},
                publishWorkflowAiCoding.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/runs"},
                workflowAiCodingRuns.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/runs/{traceId}"},
                workflowAiCodingRunDetail.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/page-assistant/catalog"},
                workflowAiCodingPageAssistantCatalog.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/page-assistant/validate"},
                validateWorkflowAiCodingPageAssistant.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/ai-coding/page-assistant/smoke-test"},
                smokeTestWorkflowAiCodingPageAssistant.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/versions"},
                listWorkflowVersions.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/versions/publish"},
                publishWorkflowVersion.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/versions/validate"},
                validateWorkflowVersion.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{workflowId}/versions/{versionId}/rollback"},
                rollbackWorkflowVersion.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/{id}/page-assistant/attach-tool"},
                attachPageAssistantWorkflowTool.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/credentials"},
                listWorkflowCredentials.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/credentials"},
                createWorkflowCredential.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/credentials/{id}"},
                updateWorkflowCredential.getAnnotation(PutMapping.class).value());
        assertArrayEquals(new String[] {"/api/workflows/credentials/{id}"},
                deleteWorkflowCredential.getAnnotation(DeleteMapping.class).value());
        assertArrayEquals(new String[] {"/api/agents"}, listAgents.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/agents"}, createAgent.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/agents/{id}"}, getAgent.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/agents/{id}"}, updateAgent.getAnnotation(PutMapping.class).value());
        assertArrayEquals(new String[] {"/api/agents/{id}"}, deleteAgent.getAnnotation(DeleteMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/debug-sessions"},
                createRuntimeDebugSession.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/debug-sessions/{sessionId}"},
                getRuntimeDebugSession.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/debug-sessions/{sessionId}/submit"},
                submitRuntimeDebugSession.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/debug-sessions/{sessionId}/cancel"},
                cancelRuntimeDebugSession.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/debug-sessions/stream"},
                createRuntimeDebugSessionStream.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/debug-sessions/{sessionId}/submit/stream"},
                submitRuntimeDebugSessionStream.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/interactions/human-approvals"},
                listHumanApprovals.getAnnotation(GetMapping.class).value());
    }

    @Test
    void delegatesAgentExecutionToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        Map<String, Object> request = Map.of("agentId", "agent-1", "input", "hello");
        ResponseEntity<Map<String, Object>> delegated = ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(Map.of("traceId", "trace-1", "status", "RUNNING"));
        when(runtimeProxyClient.executeAgent(request)).thenReturn(delegated);

        ResponseEntity<Map<String, Object>> response = controller.executeAgent(null, request);

        assertEquals(delegated, response);
        verify(runtimeProxyClient).executeAgent(request);
    }

    @Test
    void dropsClientSuppliedRuntimeDebugTargetKey() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        Map<String, Object> request = new LinkedHashMap<>(Map.of("agentId", "agent-1", "input", "hello",
                ControlRuntimePublicController.DEBUG_CONFIG_VERSION_KEY, 12));
        when(runtimeProxyClient.executeAgent(any())).thenReturn(ResponseEntity.ok(Map.of()));

        controller.executeAgent(null, request);

        verify(runtimeProxyClient).executeAgent(Map.of("agentId", "agent-1", "input", "hello"));
    }

    @Test
    void debuggingAConfigVersionRequiresConsoleLogin() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        Map<String, Object> request = Map.of("agentId", "agent-1", "input", "hello", "debugConfigVersionId", 12);

        org.springframework.web.server.ResponseStatusException denied = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> controller.executeAgent(null, request));

        assertEquals(HttpStatus.UNAUTHORIZED, denied.getStatusCode());
        verify(runtimeProxyClient, never()).executeAgent(any());
    }

    @Test
    void delegatesDetailedAgentExecutionToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        Map<String, Object> request = Map.of("agentId", "agent-1", "message", "hello");
        ResponseEntity<Map<String, Object>> delegated = ResponseEntity.ok(Map.of("traceId", "trace-1", "status", "COMPLETED"));
        when(runtimeProxyClient.executeAgentDetailed(request)).thenReturn(delegated);

        ResponseEntity<Map<String, Object>> response = controller.executeAgentDetailed(null, request);

        assertEquals(delegated, response);
        verify(runtimeProxyClient).executeAgentDetailed(request);
    }

    @Test
    void delegatesTraceLookupToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        ResponseEntity<Map<String, Object>> delegated = ResponseEntity.ok(Map.of(
                "traceId", "trace-1",
                "status", "SUCCESS"
        ));
        when(runtimeProxyClient.getTrace("trace-1")).thenReturn(delegated);

        ResponseEntity<Map<String, Object>> response = controller.getTrace("trace-1");

        assertEquals(delegated, response);
        verify(runtimeProxyClient).getTrace("trace-1");
    }

    @Test
    void delegatesRouteEvaluationToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        ResponseEntity<Map<String, Object>> delegated = ResponseEntity.ok(Map.of(
                "days", 30,
                "traceCount", 7
        ));
        when(runtimeProxyClient.routeEvaluation(30)).thenReturn(delegated);

        ResponseEntity<Map<String, Object>> response = controller.routeEvaluation(30);

        assertEquals(delegated, response);
        verify(runtimeProxyClient).routeEvaluation(30);
    }

    @Test
    void delegatesRunOpsDetailToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        ResponseEntity<Map<String, Object>> delegated = ResponseEntity.ok(Map.of(
                "summary", Map.of("traceId", "trace-1", "status", "SUCCESS")
        ));
        when(runtimeProxyClient.runOpsDetail("trace-1")).thenReturn(delegated);

        ResponseEntity<Map<String, Object>> response = controller.runOpsDetail("trace-1");

        assertEquals(delegated, response);
        verify(runtimeProxyClient).runOpsDetail("trace-1");
    }

    @Test
    void delegatesRunOpsRecentToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        ResponseEntity<List<Map<String, Object>>> delegated = ResponseEntity.ok(
                List.of(Map.of("traceId", "trace-1")));
        when(runtimeProxyClient.runOpsRecent(
                "demoqa", "SUCCESS", "AGENT", "DEBUG", "agent-1", "user-1", null, 25, 14))
                .thenReturn(delegated);

        ResponseEntity<List<Map<String, Object>>> response = controller.runOpsRecent(
                "demoqa", "SUCCESS", "AGENT", "DEBUG", "agent-1", "user-1", null, 25, 14);

        assertEquals(delegated, response);
        verify(runtimeProxyClient).runOpsRecent(
                "demoqa", "SUCCESS", "AGENT", "DEBUG", "agent-1", "user-1", null, 25, 14);
    }

    @Test
    void delegatesRunOpsCompareToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        ResponseEntity<Map<String, Object>> delegated = ResponseEntity.ok(Map.of(
                "baseline", Map.of("traceId", "baseline"),
                "candidate", Map.of("traceId", "candidate")
        ));
        when(runtimeProxyClient.runOpsCompare("baseline", "candidate")).thenReturn(delegated);

        ResponseEntity<Map<String, Object>> response = controller.runOpsCompare("baseline", "candidate");

        assertEquals(delegated, response);
        verify(runtimeProxyClient).runOpsCompare("baseline", "candidate");
    }

    @Test
    void delegatesRunOpsDiagnosticsToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        ResponseEntity<Map<String, Object>> delegated = ResponseEntity.ok(Map.of(
                "failureClusters", java.util.List.of(),
                "versionComparisons", java.util.List.of()
        ));
        when(runtimeProxyClient.runOpsDiagnostics(
                "demoqa", "FAILED", "AGENT", "EMBED", "agent-1", "user-1", null, 25, 14))
                .thenReturn(delegated);

        ResponseEntity<Map<String, Object>> response = controller.runOpsDiagnostics(
                "demoqa", "FAILED", "AGENT", "EMBED", "agent-1", "user-1", null, 25, 14);

        assertEquals(delegated, response);
        verify(runtimeProxyClient).runOpsDiagnostics(
                "demoqa", "FAILED", "AGENT", "EMBED", "agent-1", "user-1", null, 25, 14);
    }

    @Test
    void relaysAgentExecutionStreamWithoutFeignBuffering() throws Exception {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        RuntimeAgentStreamProxy streamProxy = mock(RuntimeAgentStreamProxy.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).stream(streamProxy).build();
        Map<String, Object> request = Map.of("agentId", "agent-1", "message", "hello");
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> response =
                controller.executeAgentStream(null, request);
        response.getBody().writeTo(output);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("no-cache, no-transform", response.getHeaders().getCacheControl());
        assertEquals("no", response.getHeaders().getFirst("X-Accel-Buffering"));
        // Without Bearer, stream stays on the public untrusted Runtime path.
        verify(streamProxy).stream(request, output);
    }

    @Test
    void agentSyncWithBearerUsesSignedTrustedGateway() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        RuntimeTrustedAgentExecutionGateway gateway = mock(RuntimeTrustedAgentExecutionGateway.class);
        when(gateway.executionTarget("a1")).thenReturn(ResponseEntity.ok(Map.of("id", "a1", "projectCode", "orders")));
        PlatformBearerAuthService bearerAuthService = mock(PlatformBearerAuthService.class);
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(42L);
        user.setStatus("ACTIVE");
        when(bearerAuthService.resolveBearerPrincipal("Bearer tok")).thenReturn(Optional.of(PlatformPrincipal.fromUser(user)));
        when(gateway.executeTrusted(any(), eq("AGENT"), eq("mapped-42")))
                .thenReturn(ResponseEntity.ok(Map.of("success", true, "answer", "ok")));
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).execution(gateway).auth(bearerAuthService).build();

        ResponseEntity<Map<String, Object>> response = controller.executeAgent(
                "Bearer tok", Map.of("agentId", "a1", "message", "hi", "userId", "attacker"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(gateway).executeTrusted(any(), eq("AGENT"), eq("mapped-42"));
        verify(runtimeProxyClient, never()).executeAgent(any());
    }

    @Test
    void agentEntryPointsUseTheSameMappedOwnerAsPersonalMemoryManagement() throws Exception {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        RuntimeAgentStreamProxy streamProxy = mock(RuntimeAgentStreamProxy.class);
        RuntimeTrustedAgentExecutionGateway gateway = mock(RuntimeTrustedAgentExecutionGateway.class);
        when(gateway.executionTarget("a1")).thenReturn(ResponseEntity.ok(Map.of("id", "a1", "projectCode", "orders")));
        PlatformBearerAuthService bearerAuthService = mock(PlatformBearerAuthService.class);
        PersonalMemoryIdentityResolver identityResolver = mock(PersonalMemoryIdentityResolver.class);
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(42L);
        user.setUsername("mapped-user");
        when(bearerAuthService.resolveBearerPrincipal("Bearer tok")).thenReturn(Optional.of(PlatformPrincipal.fromUser(user)));
        when(identityResolver.resolveAttestedPlatformPrincipal(PlatformPrincipal.fromUser(user), null, "default"))
                .thenReturn(new PersonalMemoryIdentityResolver.PersonalMemoryPrincipal(
                        "default", "runtime-user-42", 42L, "mapped-user", null));
        when(gateway.executeTrusted(any(), eq("AGENT"), eq("runtime-user-42")))
                .thenReturn(ResponseEntity.ok(Map.of("success", true)));
        when(gateway.clearTrusted("s1", "AGENT", "default", "runtime-user-42"))
                .thenReturn(ResponseEntity.noContent().build());
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).stream(streamProxy).execution(gateway).auth(bearerAuthService).identities(identityResolver).build();

        ResponseEntity<Map<String, Object>> response = controller.executeAgent(
                "Bearer tok", Map.of("agentId", "a1", "message", "hi"));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        controller.executeAgentStream(
                "Bearer tok", Map.of("agentId", "a1", "message", "hi")).getBody().writeTo(output);
        ResponseEntity<Void> cleared = controller.clearAgentSession("Bearer tok", "s1");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(HttpStatus.NO_CONTENT, cleared.getStatusCode());
        verify(identityResolver, times(3)).resolveAttestedPlatformPrincipal(PlatformPrincipal.fromUser(user), null, "default");
        verify(gateway).executeTrusted(any(), eq("AGENT"), eq("runtime-user-42"));
        verify(gateway).streamTrusted(any(), eq("AGENT"), eq("runtime-user-42"), eq(output), any());
        verify(gateway).clearTrusted("s1", "AGENT", "default", "runtime-user-42");
    }

    @Test
    void agentStreamWithBearerUsesSignedInternalStream() throws Exception {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        RuntimeAgentStreamProxy streamProxy = mock(RuntimeAgentStreamProxy.class);
        RuntimeTrustedAgentExecutionGateway gateway = mock(RuntimeTrustedAgentExecutionGateway.class);
        when(gateway.executionTarget("a1")).thenReturn(ResponseEntity.ok(Map.of("id", "a1", "projectCode", "orders")));
        PlatformBearerAuthService bearerAuthService = mock(PlatformBearerAuthService.class);
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(42L);
        user.setStatus("ACTIVE");
        when(bearerAuthService.resolveBearerPrincipal("Bearer tok")).thenReturn(Optional.of(PlatformPrincipal.fromUser(user)));
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).stream(streamProxy).execution(gateway).auth(bearerAuthService).build();
        Map<String, Object> request = Map.of("agentId", "a1", "message", "hello");
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        controller.executeAgentStream("Bearer tok", request).getBody().writeTo(output);

        verify(gateway).streamTrusted(eq(Map.of("agentId", "a1", "message", "hello", "userId", "mapped-42",
                "tenantId", "default", "roles", List.of(),
                "metadata", Map.of("tenantId", "default", "roles", List.of(), "userId", "mapped-42"))),
                eq("AGENT"), eq("mapped-42"), eq(output), any());
        verify(streamProxy, never()).stream(any(Map.class), any());
    }

    @Test
    void relaysDebugSessionStreamsWithoutFeignBuffering() throws Exception {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        RuntimeDebugSessionGateway gateway = mock(RuntimeDebugSessionGateway.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        controller.setDebugSessionGateway(gateway);
        Map<String, Object> request = Map.of("targetType", "WORKFLOW_DRAFT");
        when(gateway.streamCreate(request)).thenReturn(ResponseEntity.ok(output -> output.write("create".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        when(gateway.streamSubmit("session-1", request)).thenReturn(ResponseEntity.ok(output -> output.write("submit".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        ByteArrayOutputStream createOutput = new ByteArrayOutputStream();
        ByteArrayOutputStream submitOutput = new ByteArrayOutputStream();

        controller.createRuntimeDebugSessionStream(request).getBody().writeTo(createOutput);
        controller.submitRuntimeDebugSessionStream("session-1", request).getBody().writeTo(submitOutput);

        assertEquals("create", createOutput.toString(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("submit", submitOutput.toString(java.nio.charset.StandardCharsets.UTF_8));
        verify(gateway).streamCreate(request);
        verify(gateway).streamSubmit("session-1", request);
    }

    @Test
    void clearsAgentSessionThroughTrustedIdentityBoundary() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        RuntimeTrustedAgentExecutionGateway gateway = mock(RuntimeTrustedAgentExecutionGateway.class);
        PlatformBearerAuthService bearerAuthService = mock(PlatformBearerAuthService.class);
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(42L);
        when(bearerAuthService.resolveBearerPrincipal("Bearer tok")).thenReturn(Optional.of(PlatformPrincipal.fromUser(user)));
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).execution(gateway).auth(bearerAuthService).build();
        ResponseEntity<Void> cleared = ResponseEntity.noContent().build();
        when(gateway.clearTrusted("s1", "AGENT", "default", "mapped-42")).thenReturn(cleared);

        assertEquals(cleared, controller.clearAgentSession("Bearer tok", "s1"));
        verify(gateway).clearTrusted("s1", "AGENT", "default", "mapped-42");
    }

    @Test
    void rejectsAgentSessionClearWithoutAuthenticatedUser() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        RuntimeTrustedAgentExecutionGateway gateway = mock(RuntimeTrustedAgentExecutionGateway.class);
        PlatformBearerAuthService bearerAuthService = mock(PlatformBearerAuthService.class);
        when(bearerAuthService.resolveBearerPrincipal(null)).thenReturn(Optional.empty());
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).execution(gateway).auth(bearerAuthService).build();

        ResponseEntity<Void> response = controller.clearAgentSession(null, "s1");

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        verify(gateway, never()).clearTrusted(any(), any(), any(), any());
    }

    @Test
    void delegatesGatewayAgentChatToRuntimeChatWithoutRetiredPlatformProxy() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("message", "hello");
        request.put("sessionId", "s1");
        request.put("userId", "u1");
        Map<String, Object> runtimeRequest = new LinkedHashMap<>(request);
        runtimeRequest.put("agentId", "orders-bot");
        runtimeRequest.put("intentHint", "AGENT_GATEWAY_CHAT");
        runtimeRequest.put("entryType", "GATEWAY");
        ResponseEntity<Object> delegated = ResponseEntity.ok(Map.of(
                "success", false,
                "answer", "hi",
                "sessionId", "s1"));
        when(runtimeProxyClient.executeAgent(runtimeRequest)).thenReturn(ResponseEntity.ok(Map.of(
                "success", false,
                "answer", "hi",
                "sessionId", "s1")));

        ResponseEntity<Object> response = controller.gatewayAgentChat("orders-bot", request);

        assertEquals(delegated.getBody(), response.getBody());
        assertFalse(request.containsKey("agentId"));
        assertFalse(request.containsKey("intentHint"));
        verify(runtimeProxyClient).executeAgent(runtimeRequest);
    }

    @Test
    @SuppressWarnings("unchecked")
    void delegatesGatewayCatalogToRuntimeAgentCatalogWithoutRetiredPlatformProxy() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        Map<String, Object> visible = new LinkedHashMap<>();
        visible.put("id", "agent-1");
        visible.put("keySlug", "orders-bot");
        visible.put("name", "Orders Bot");
        visible.put("projectCode", "orders");
        visible.put("visibility", "PUBLIC");
        visible.put("enabled", true);
        Map<String, Object> disabled = new LinkedHashMap<>(visible);
        disabled.put("id", "agent-2");
        disabled.put("enabled", false);
        Map<String, Object> privateAgent = new LinkedHashMap<>(visible);
        privateAgent.put("id", "agent-3");
        privateAgent.put("visibility", "PRIVATE");
        when(runtimeProxyClient.listAgents(7L, null))
                .thenReturn(ResponseEntity.ok(java.util.List.of(visible, disabled, privateAgent)));

        ResponseEntity<Object> response = controller.gatewayCatalog(7L);

        Map<String, Object> body = (Map<String, Object>) response.getBody();
        java.util.List<Map<String, Object>> agents = (java.util.List<Map<String, Object>>) body.get("agents");
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(1, agents.size());
        assertEquals("agent-1", agents.get(0).get("id"));
        assertEquals("orders-bot", agents.get(0).get("keySlug"));
        assertEquals("Orders Bot", agents.get(0).get("name"));
        assertEquals("orders", agents.get(0).get("projectCode"));
        assertEquals("PUBLIC", agents.get(0).get("visibility"));
        assertEquals(java.util.List.of(), body.get("capabilities"));
        verify(runtimeProxyClient).listAgents(7L, null);
    }

    @Test
    void delegatesWorkflowCrudToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        Map<String, Object> request = Map.of("keySlug", "orders", "name", "Orders");
        ResponseEntity<Object> list = ResponseEntity.ok(java.util.List.of(request));
        ResponseEntity<Object> created = ResponseEntity.status(HttpStatus.CREATED).body(request);
        ResponseEntity<Object> updated = ResponseEntity.ok(request);
        ResponseEntity<Object> found = ResponseEntity.ok(Map.of("id", "wf-1", "keySlug", "orders"));
        ResponseEntity<Object> deleted = ResponseEntity.noContent().build();
        when(runtimeProxyClient.listWorkflows(
                7L, "orders", "GENERAL", "USER", "DRAFT")).thenReturn(list);
        when(runtimeProxyClient.searchWorkflows(
                7L, "orders", "GENERAL", "USER", "DRAFT", "order", 1, 20)).thenReturn(list);
        when(runtimeProxyClient.createWorkflow(request)).thenReturn(created);
        when(runtimeProxyClient.getWorkflow("wf-1")).thenReturn(found);
        when(runtimeProxyClient.updateWorkflow("wf-1", request)).thenReturn(updated);
        when(runtimeProxyClient.deleteWorkflow("wf-1")).thenReturn(deleted);
        var lifecycle = mock(WorkflowExternalApiAccessService.class);
        controller.setWorkflowExternalApiAccessService(lifecycle);
        when(lifecycle.deleteWorkflow(eq("wf-1"), any())).thenAnswer(invocation ->
                invocation.<java.util.function.Supplier<ResponseEntity<Object>>>getArgument(1).get());

        assertEquals(list, controller.listWorkflows(
                7L, "orders", "GENERAL", "USER", "DRAFT"));
        assertEquals(list, controller.searchWorkflows(
                7L, "orders", "GENERAL", "USER", "DRAFT", "order", 1, 20));
        assertEquals(created, controller.createWorkflow(request));
        assertEquals(found, controller.getWorkflow("wf-1"));
        assertEquals(updated, controller.updateWorkflow("wf-1", request));
        assertEquals(deleted, controller.deleteWorkflow("wf-1"));
        verify(runtimeProxyClient).listWorkflows(
                7L, "orders", "GENERAL", "USER", "DRAFT");
        verify(runtimeProxyClient).searchWorkflows(
                7L, "orders", "GENERAL", "USER", "DRAFT", "order", 1, 20);
        verify(runtimeProxyClient).createWorkflow(request);
        verify(runtimeProxyClient, times(3)).getWorkflow("wf-1");
        verify(runtimeProxyClient).updateWorkflow("wf-1", request);
        verify(runtimeProxyClient).deleteWorkflow("wf-1");
    }

    @Test
    void delegatesWorkflowGraphNodeTypesToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        ResponseEntity<Object> delegated = ResponseEntity.ok(java.util.List.of(Map.of("type", "LLM")));
        when(runtimeProxyClient.graphNodeTypes()).thenReturn(delegated);

        ResponseEntity<Object> response = controller.graphNodeTypes();

        assertEquals(delegated, response);
        verify(runtimeProxyClient).graphNodeTypes();
    }

    @Test
    void delegatesWorkflowRuntimeValidationToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        when(runtimeProxyClient.getWorkflow("wf-1")).thenReturn(ResponseEntity.ok(
                Map.of("id", "wf-1", "projectId", 7L, "projectCode", "orders")));
        Map<String, Object> request = Map.of("workflowId", "wf-1");
        ResponseEntity<Object> delegated = ResponseEntity.ok(Map.of("valid", true));
        when(runtimeProxyClient.validateWorkflowRuntime(request)).thenReturn(delegated);

        ResponseEntity<Object> response = controller.validateWorkflowRuntime(request);

        assertEquals(delegated, response);
        verify(runtimeProxyClient).validateWorkflowRuntime(request);
    }

    @Test
    void delegatesWorkflowStudioStateAndSaveToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        when(runtimeProxyClient.getWorkflow("wf-1")).thenReturn(ResponseEntity.ok(
                Map.of("id", "wf-1", "projectId", 7L, "projectCode", "orders")));
        Map<String, Object> request = Map.of("graphSpecJson", "{}");
        ResponseEntity<Object> state = ResponseEntity.ok(Map.of("workflowId", "wf-1"));
        ResponseEntity<Object> saved = ResponseEntity.ok(Map.of("id", "wf-1"));
        when(runtimeProxyClient.workflowWorkingCopy("wf-1")).thenReturn(state);
        when(runtimeProxyClient.saveWorkflowWorkingCopy("wf-1", request)).thenReturn(saved);

        assertEquals(state, controller.workflowWorkingCopy("wf-1"));
        assertEquals(saved, controller.saveWorkflowWorkingCopy("wf-1", request));
        verify(runtimeProxyClient).workflowWorkingCopy("wf-1");
        verify(runtimeProxyClient).saveWorkflowWorkingCopy("wf-1", request);
    }

    @Test
    void delegatesWorkflowStudioDebugToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        when(runtimeProxyClient.getWorkflow("wf-1")).thenReturn(ResponseEntity.ok(
                Map.of("id", "wf-1", "projectId", 7L, "projectCode", "orders")));
        Map<String, Object> request = Map.of("workflowId", "wf-1", "nodeId", "n1");
        ResponseEntity<Object> node = ResponseEntity.ok(Map.of("nodeId", "n1", "status", "COMPLETED"));
        ResponseEntity<Object> run = ResponseEntity.ok(Map.of("workflowId", "wf-1", "status", "COMPLETED"));
        when(runtimeProxyClient.debugWorkflowNode(request)).thenReturn(node);
        when(runtimeProxyClient.debugWorkflowRun(request)).thenReturn(run);

        assertEquals(node, controller.debugWorkflowNode(request));
        assertEquals(run, controller.debugWorkflowRun(request));
        verify(runtimeProxyClient).debugWorkflowNode(request);
        verify(runtimeProxyClient).debugWorkflowRun(request);
    }

    @Test
    void delegatesWorkflowAiCodingToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        com.enterprise.ai.control.identity.ControlAiCodingAccessGuard aiCodingAccessGuard =
                mock(com.enterprise.ai.control.identity.ControlAiCodingAccessGuard.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).guard(aiCodingAccessGuard).build();
        Map<String, Object> request = Map.of("projectId", 7L, "keySlug", "orders", "name", "Orders");
        ResponseEntity<Object> delegated = ResponseEntity.ok(Map.of("workflow",
                Map.of("id", "wf-1", "projectId", 7L, "keySlug", "orders")));
        when(runtimeProxyClient.createWorkflowAiCodingWorkflow(request)).thenReturn(delegated);
        when(runtimeProxyClient.workflowAiCodingContext("wf-1")).thenReturn(delegated);
        when(runtimeProxyClient.replaceWorkflowAiCodingResourceBindings("wf-1", request)).thenReturn(delegated);
        when(runtimeProxyClient.validateWorkflowAiCoding("wf-1", request)).thenReturn(delegated);
        when(runtimeProxyClient.patchWorkflowAiCoding("wf-1", request)).thenReturn(delegated);
        when(runtimeProxyClient.runWorkflowAiCoding("wf-1", request)).thenReturn(delegated);
        when(runtimeProxyClient.workflowAiCodingVersions("wf-1")).thenReturn(delegated);
        when(runtimeProxyClient.publishWorkflowAiCoding("wf-1", request)).thenReturn(delegated);
        when(runtimeProxyClient.workflowAiCodingRuns("wf-1", 20, 7)).thenReturn(delegated);
        when(runtimeProxyClient.workflowAiCodingRunDetail("wf-1", "trace-1")).thenReturn(delegated);
        when(runtimeProxyClient.workflowAiCodingPageAssistantCatalog("wf-1")).thenReturn(delegated);
        when(runtimeProxyClient.validateWorkflowAiCodingPageAssistant("wf-1", request)).thenReturn(delegated);
        when(runtimeProxyClient.smokeTestWorkflowAiCodingPageAssistant("wf-1", request)).thenReturn(delegated);

        assertEquals(delegated, controller.createWorkflowAiCodingWorkflow(request, "rac_secret"));
        assertEquals(delegated, controller.workflowAiCodingContext("wf-1"));
        assertEquals(delegated, controller.replaceWorkflowAiCodingResourceBindings("wf-1", request));
        assertEquals(delegated, controller.validateWorkflowAiCoding("wf-1", request));
        assertEquals(delegated, controller.patchWorkflowAiCoding("wf-1", request));
        assertEquals(delegated, controller.runWorkflowAiCoding("wf-1", request));
        assertEquals(delegated, controller.workflowAiCodingVersions("wf-1"));
        assertEquals(delegated, controller.publishWorkflowAiCoding("wf-1", request));
        assertEquals(delegated, controller.workflowAiCodingRuns("wf-1", 20, 7));
        assertEquals(delegated, controller.workflowAiCodingRunDetail("wf-1", "trace-1"));
        assertEquals(delegated, controller.workflowAiCodingPageAssistantCatalog("wf-1"));
        assertEquals(delegated, controller.validateWorkflowAiCodingPageAssistant("wf-1", request));
        var smokeAccess = mock(RuntimeManagementAccess.class);
        controller.setRuntimeManagementAccess(smokeAccess);
        when(runtimeProxyClient.getWorkflow("wf-1")).thenReturn(ResponseEntity.ok(Map.of("projectCode", "orders")));
        assertEquals(delegated, controller.smokeTestWorkflowAiCodingPageAssistant("wf-1", request, null));
        verify(runtimeProxyClient).createWorkflowAiCodingWorkflow(request);
        verify(aiCodingAccessGuard).requireWorkflowCreateAccess(request, "rac_secret");
        verify(runtimeProxyClient).workflowAiCodingContext("wf-1");
        verify(runtimeProxyClient).replaceWorkflowAiCodingResourceBindings("wf-1", request);
        verify(runtimeProxyClient).validateWorkflowAiCoding("wf-1", request);
        verify(runtimeProxyClient).patchWorkflowAiCoding("wf-1", request);
        verify(runtimeProxyClient).runWorkflowAiCoding("wf-1", request);
        verify(runtimeProxyClient).workflowAiCodingVersions("wf-1");
        verify(runtimeProxyClient).publishWorkflowAiCoding("wf-1", request);
        verify(runtimeProxyClient).workflowAiCodingRuns("wf-1", 20, 7);
        verify(runtimeProxyClient).workflowAiCodingRunDetail("wf-1", "trace-1");
        verify(runtimeProxyClient).workflowAiCodingPageAssistantCatalog("wf-1");
        verify(runtimeProxyClient).validateWorkflowAiCodingPageAssistant("wf-1", request);
        verify(runtimeProxyClient).smokeTestWorkflowAiCodingPageAssistant("wf-1", request);
    }

    @Test
    void delegatesWorkflowVersionOperationsToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        RuntimeWorkflowReleaseGateway releaseGateway = mock(RuntimeWorkflowReleaseGateway.class);
        controller.setWorkflowReleaseGateway(releaseGateway);
        when(runtimeProxyClient.getWorkflow("wf-1")).thenReturn(ResponseEntity.ok(
                Map.of("id", "wf-1", "projectId", 7L, "projectCode", "orders")));
        var actor = controller.runtimeManagementAccess.require("workflow:publish");
        when(runtimeProxyClient.workflowWorkingCopy("wf-1")).thenReturn(ResponseEntity.ok(
                Map.of("id", "wf-1", "projectCode", "orders", "graphSpecJson", "{}")));
        Map<String, Object> request = Map.of("version", "v1.0.0");
        Map<String, Object> rollbackRequest = Map.of("reason", "restore");
        ResponseEntity<Object> versions = ResponseEntity.ok(java.util.List.of(Map.of("version", "v1.0.0")));
        ResponseEntity<Object> published = ResponseEntity.ok(Map.of("id", 1L));
        ResponseEntity<Object> validation = ResponseEntity.ok(Map.of("valid", true));
        ResponseEntity<Object> rolled = ResponseEntity.ok(Map.of("id", 1L));
        when(runtimeProxyClient.listWorkflowVersions("wf-1")).thenReturn(versions);
        when(releaseGateway.publish("wf-1", request, actor)).thenReturn(published);
        when(runtimeProxyClient.validateWorkflowVersion("wf-1")).thenReturn(validation);
        when(releaseGateway.rollback("wf-1", 1L, rollbackRequest, actor)).thenReturn(rolled);

        assertEquals(versions, controller.listWorkflowVersions("wf-1"));
        assertEquals(published, controller.publishWorkflowVersion("wf-1", request));
        assertEquals(validation, controller.validateWorkflowVersion("wf-1"));
        assertEquals(rolled, controller.rollbackWorkflowVersion("wf-1", 1L, rollbackRequest));
        verify(runtimeProxyClient).listWorkflowVersions("wf-1");
        verify(releaseGateway).publish("wf-1", request, actor);
        verify(runtimeProxyClient).validateWorkflowVersion("wf-1");
        verify(releaseGateway).rollback("wf-1", 1L, rollbackRequest, actor);
    }

    @Test
    void pageAssistantSyncUsesTheWorkflowProjectAndTheSessionActor() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        RuntimeManagementAccess access = mock(RuntimeManagementAccess.class);
        RuntimePageAssistantAttachmentGateway gateway = mock(RuntimePageAssistantAttachmentGateway.class);
        controller.setRuntimeManagementAccess(access);
        controller.setPageAssistantAttachmentGateway(gateway);
        var session = mock(com.enterprise.ai.control.identity.PlatformAuthenticatedSession.class);
        when(access.require(com.enterprise.ai.control.identity.PlatformPermissions.WORKFLOW_WRITE)).thenReturn(session);
        ResponseEntity<Object> workflow = ResponseEntity.ok(Map.of("id", "wf-1", "projectId", 7, "projectCode", "orders"));
        when(runtimeProxyClient.getWorkflow("wf-1")).thenReturn(workflow);
        Map<String, Object> request = Map.of("baseRevision", "a".repeat(64));
        ResponseEntity<Object> attached = ResponseEntity.ok(Map.of("workflowId", "wf-1", "published", true));
        ResponseEntity<Object> context = ResponseEntity.ok(Map.of("workflowId", "wf-1"));
        when(gateway.attach("wf-1", 7L, "orders", request, session)).thenReturn(attached);
        when(gateway.context("wf-1", 7L, "orders", session)).thenReturn(context);

        assertEquals(attached, controller.attachPageAssistantWorkflowTool("wf-1", request));
        assertEquals(context.getBody(), controller.pageAssistantAttachContext("wf-1").getBody());

        verify(access, times(2)).requireResponseProject(session, com.enterprise.ai.control.identity.PlatformPermissions.WORKFLOW_WRITE, workflow);
        verify(runtimeProxyClient, never()).attachPageAssistantWorkflowToolSigned(any(), any(), any());
    }

    @Test
    void pageAssistantSyncRejectsAWorkflowWithoutProject() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        RuntimeManagementAccess access = mock(RuntimeManagementAccess.class);
        RuntimePageAssistantAttachmentGateway gateway = mock(RuntimePageAssistantAttachmentGateway.class);
        controller.setRuntimeManagementAccess(access);
        controller.setPageAssistantAttachmentGateway(gateway);
        when(runtimeProxyClient.getWorkflow("wf-1")).thenReturn(ResponseEntity.ok(Map.of("id", "wf-1")));

        var failure = org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.attachPageAssistantWorkflowTool("wf-1", Map.of("createTarget", true)));
        assertEquals(HttpStatus.CONFLICT, failure.getStatusCode());
        org.mockito.Mockito.verifyNoInteractions(gateway);
    }

    @Test
    void delegatesWorkflowCredentialOperationsToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        Map<String, Object> request = Map.of("credentialRef", "cred_orders", "name", "Orders API");
        ResponseEntity<Object> list = ResponseEntity.ok(java.util.List.of(request));
        ResponseEntity<Object> created = ResponseEntity.ok(request);
        ResponseEntity<Object> updated = ResponseEntity.ok(request);
        ResponseEntity<Object> deleted = ResponseEntity.noContent().build();
        when(runtimeProxyClient.getWorkflowCredentialInternal(1L)).thenReturn(ResponseEntity.ok(
                Map.of("scope", "PROJECT", "projectId", 7L, "projectCode", "orders")));
        when(runtimeProxyClient.listWorkflowCredentials(7L, "orders")).thenReturn(list);
        when(runtimeProxyClient.createWorkflowCredential(request)).thenReturn(created);
        when(runtimeProxyClient.updateWorkflowCredential(1L, request)).thenReturn(updated);
        when(runtimeProxyClient.deleteWorkflowCredential(1L)).thenReturn(deleted);

        assertEquals(list, controller.listWorkflowCredentials(7L, "orders"));
        assertEquals(created, controller.createWorkflowCredential(request));
        assertEquals(updated, controller.updateWorkflowCredential(1L, request));
        assertEquals(deleted, controller.deleteWorkflowCredential(1L));
        verify(runtimeProxyClient).listWorkflowCredentials(7L, "orders");
        verify(runtimeProxyClient).createWorkflowCredential(request);
        verify(runtimeProxyClient).updateWorkflowCredential(1L, request);
        verify(runtimeProxyClient).deleteWorkflowCredential(1L);
    }

    @Test
    void delegatesAgentCrudToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        RuntimeManagementAccess access = mock(RuntimeManagementAccess.class);
        var actor = mock(PlatformAuthenticatedSession.class);
        when(access.require(PlatformPermissions.AGENT_WRITE)).thenReturn(actor);
        when(access.require(PlatformPermissions.AGENT_DELETE)).thenReturn(actor);
        when(access.require(PlatformPermissions.AGENT_READ)).thenReturn(actor);
        controller.setRuntimeManagementAccess(access);
        Map<String, Object> request = Map.of("id", "agent-1", "keySlug", "orders-agent", "name", "Orders Agent");
        ResponseEntity<Object> list = ResponseEntity.ok(java.util.List.of(request));
        ResponseEntity<Object> statistics = ResponseEntity.ok(Map.of(
                "totalAgents", 1,
                "enabledAgents", 1,
                "workflowToolAgents", 1));
        ResponseEntity<Object> created = ResponseEntity.ok(request);
        ResponseEntity<Object> found = ResponseEntity.ok(request);
        ResponseEntity<Object> updated = ResponseEntity.ok(request);
        ResponseEntity<Object> deleted = ResponseEntity.noContent().build();
        when(runtimeProxyClient.listAgents(7L, "orders")).thenReturn(list);
        when(runtimeProxyClient.getAgentStatistics(7L, "orders")).thenReturn(statistics);
        when(runtimeProxyClient.createAgent(request)).thenReturn(created);
        when(access.decorate(actor, "AGENT", created, true)).thenReturn(created);
        when(access.decorate(actor, "AGENT", found, false)).thenReturn(found);
        when(runtimeProxyClient.getAgent("agent-1")).thenReturn(found);
        when(runtimeProxyClient.updateAgent("agent-1", request)).thenReturn(updated);
        when(runtimeProxyClient.deleteAgent("agent-1")).thenReturn(deleted);

        assertEquals(list, controller.listAgents(7L, "orders"));
        assertEquals(statistics, controller.getAgentStatistics(7L, "orders"));
        assertEquals(created, controller.createAgent(request));
        assertEquals(found, controller.getAgent("agent-1"));
        assertEquals(updated, controller.updateAgent("agent-1", request));
        assertEquals(deleted, controller.deleteAgent("agent-1"));
        verify(runtimeProxyClient).listAgents(7L, "orders");
        verify(runtimeProxyClient).getAgentStatistics(7L, "orders");
        verify(runtimeProxyClient).createAgent(request);
        verify(access).requireCreate(actor, PlatformPermissions.AGENT_WRITE, request);
        verify(access).requireResponseProject(actor, PlatformPermissions.AGENT_READ, found);
        verify(access).requireResponseProject(actor, PlatformPermissions.AGENT_WRITE, found);
        verify(access).requireResponseProject(actor, PlatformPermissions.AGENT_DELETE, found);
        verify(runtimeProxyClient, times(3)).getAgent("agent-1");
        verify(runtimeProxyClient).updateAgent("agent-1", request);
        verify(runtimeProxyClient).deleteAgent("agent-1");
    }





    @Test
    void delegatesRuntimeDebugSessionsToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        RuntimeDebugSessionGateway gateway = mock(RuntimeDebugSessionGateway.class);
        controller.setDebugSessionGateway(gateway);
        Map<String, Object> request = Map.of("targetType", "WORKFLOW_DRAFT");
        ResponseEntity<Object> delegated = ResponseEntity.ok(Map.of("id", "s1", "status", "RUNNING"));
        when(gateway.create(request)).thenReturn(delegated);
        when(gateway.get("s1")).thenReturn(delegated);
        when(gateway.submit("s1", request)).thenReturn(delegated);
        when(gateway.cancel("s1")).thenReturn(delegated);

        assertEquals(delegated, controller.createRuntimeDebugSession(request));
        assertEquals(delegated, controller.getRuntimeDebugSession("s1"));
        assertEquals(delegated, controller.submitRuntimeDebugSession("s1", request));
        assertEquals(delegated, controller.cancelRuntimeDebugSession("s1"));
        verify(gateway).create(request);
        verify(gateway).get("s1");
        verify(gateway).submit("s1", request);
        verify(gateway).cancel("s1");
    }

    @Test
    void delegatesAgentInteractionsToRuntimeService() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        ResponseEntity<Object> delegated = ResponseEntity.ok(List.of(Map.of("id", 1L, "status", "PENDING")));
        when(runtimeProxyClient.listHumanApprovals("agent-7", "user-1", 25)).thenReturn(delegated);

        assertEquals(delegated, controller.listHumanApprovals("agent-7", "user-1", 25));
        verify(runtimeProxyClient).listHumanApprovals("agent-7", "user-1", 25);
    }

    @org.junit.jupiter.api.Test
    void runOpsOverviewEnforcesGlobalOrProjectScopedGrants() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
        RuntimeManagementAccess access = mock(RuntimeManagementAccess.class);
        controller.setRuntimeManagementAccess(access);

        ResponseEntity<Map<String, Object>> ok = ResponseEntity.ok(Map.of("totalRuns", 240));
        when(runtimeProxyClient.runOpsOverview(null, 7)).thenReturn(ok);
        when(runtimeProxyClient.runOpsOverview(List.of("ERP", "CRM"), 30)).thenReturn(ok);
        when(runtimeProxyClient.runOpsOverview(List.of("ERP"), 1)).thenReturn(ok);

        PlatformAuthenticatedSession globalSession = new PlatformAuthenticatedSession(
                null, "s-global", null, List.of(), List.of(PlatformPermissions.RUNOPS_READ),
                List.of(new com.enterprise.ai.control.identity.PlatformPermissionGrant(
                        PlatformPermissions.RUNOPS_READ, "GLOBAL", "*")));
        when(access.require(PlatformPermissions.RUNOPS_READ)).thenReturn(globalSession);
        assertEquals(ok, controller.runOpsOverview(null, 7));
        verify(runtimeProxyClient).runOpsOverview(null, 7);

        PlatformAuthenticatedSession projectSession = new PlatformAuthenticatedSession(
                null, "s-project", null, List.of(), List.of(PlatformPermissions.RUNOPS_READ),
                List.of(
                        new com.enterprise.ai.control.identity.PlatformPermissionGrant(
                                PlatformPermissions.RUNOPS_READ, "PROJECT", "ERP"),
                        new com.enterprise.ai.control.identity.PlatformPermissionGrant(
                                PlatformPermissions.RUNOPS_READ, "PROJECT", "CRM")));
        when(access.require(PlatformPermissions.RUNOPS_READ)).thenReturn(projectSession);
        assertEquals(ok, controller.runOpsOverview(null, 30));
        verify(runtimeProxyClient).runOpsOverview(List.of("ERP", "CRM"), 30);

        when(access.requireProject(PlatformPermissions.RUNOPS_READ, null, "ERP")).thenReturn(projectSession);
        assertEquals(ok, controller.runOpsOverview("ERP", 1));
        verify(runtimeProxyClient).runOpsOverview(List.of("ERP"), 1);
    }

    @org.junit.jupiter.api.Test
    void retiredAssetExecutionHasNoPublicRouteOrProxyMethod() {
        for (String name : new String[] {"executeRuntimeTool", "executeRuntimeComposition", "resumeRuntimeInteraction"}) {
            org.junit.jupiter.api.Assertions.assertThrows(NoSuchMethodException.class,
                    () -> ControlRuntimePublicController.class.getMethod(name, String.class, Map.class));
        }
    }
}

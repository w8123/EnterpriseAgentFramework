package com.enterprise.ai.runtime.mcp.application;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialRuntime;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.runops.consolehttpapi.RuntimeHttpApiConnectionService;
import com.enterprise.ai.runtime.trace.RuntimeToolCallLogMapper;
import com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter;
import com.enterprise.ai.runtime.trace.RuntimeTraceRootService;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanEntity;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanMapper;
import com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshotReader;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeMcpHttpApiExecutionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CONTRACT_HASH = "a".repeat(64);
    private static final String SOURCE_REV = "b".repeat(64);
    private static final String CRED_REV = "c".repeat(64);
    private static final String QUALIFIED_NAME =
            "http-api:erp:default:8f4e2b91c01234567890abcdef1234567890abcdef1234567890abcdef123456";

    private RuntimeCapabilityCatalogClient capabilityClient;
    private RuntimeHttpApiConnectionService httpApiConnections;
    private WorkflowHttpClient workflowHttpClient;
    private RuntimeRunLifecycleService runLifecycleService;
    private RuntimeTraceSpanMapper traceSpanMapper;
    private ExecutorService executor;
    private ScheduledExecutorService scheduler;
    private RuntimeMcpToolExecutionService service;

    @BeforeEach
    void setUp() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), "mcp-http-api-test"),
                RuntimeTraceSpanEntity.class);
        capabilityClient = mock(RuntimeCapabilityCatalogClient.class);
        httpApiConnections = mock(RuntimeHttpApiConnectionService.class);
        workflowHttpClient = mock(WorkflowHttpClient.class);
        runLifecycleService = mock(RuntimeRunLifecycleService.class);
        traceSpanMapper = mock(RuntimeTraceSpanMapper.class);
        executor = Executors.newFixedThreadPool(2);
        scheduler = Executors.newSingleThreadScheduledExecutor();
        doAnswer(invocation -> {
            RuntimeTraceSpanEntity span = invocation.getArgument(0);
            if (span.getId() == null) span.setId(200L);
            return 1;
        }).when(traceSpanMapper).insert(any(RuntimeTraceSpanEntity.class));
        when(runLifecycleService.beginMcp(any(), any(), any(), any(), any(), any(), anyMap(), anyMap(), any()))
                .thenReturn(88L);
        service = new RuntimeMcpToolExecutionService(
                capabilityClient,
                mock(RuntimeGraphSpecExecutor.class),
                new RuntimePublishedWorkflowSnapshotReader(mock(RuntimeWorkflowVersionMapper.class)),
                new RuntimeTraceRootService(traceSpanMapper, MAPPER),
                new RuntimeTraceEvidenceWriter(traceSpanMapper, mock(RuntimeToolCallLogMapper.class)),
                runLifecycleService,
                MAPPER,
                executor,
                scheduler,
                httpApiConnections,
                workflowHttpClient);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
        scheduler.shutdownNow();
    }

    @Test
    void configuredConnectionModeBindsFlatArgsRedactsSecretsAndHandlesHttp200BusinessRefusals() throws Exception {
        var owner = ownerContext(CONTRACT_HASH);
        when(capabilityClient.getHttpApiMcpExecutionContext(QUALIFIED_NAME, "erp"))
                .thenReturn(new HttpApiConsoleContracts.McpExecutionContext(owner, false));
        var view = new HttpApiConsoleContracts.ConnectionView(
                QUALIFIED_NAME, 7L, "erp", "default", "https://erp.internal", "BEARER",
                "cred-erp", "ERP Token", CRED_REV, 2L, "CONFIGURED", null,
                "https://erp.internal/api/quality/projects/{projectId}/issues", null,
                true, "PROJECT_DEFAULT", true, false, null, null);
        var snapshot = new RuntimeHttpApiConnectionService.ConnectionSnapshot(
                7L, "erp", "default", "https://erp.internal", "BEARER", "cred-erp", 2L,
                HttpApiConsoleContracts.ConnectionView.SOURCE_PROJECT_DEFAULT, 1L);
        var credential = new RuntimeWorkflowCredentialRuntime(
                "cred-erp", "ERP Token", "BEARER", Map.of("token", "top-secret-bearer-token-9999"), CRED_REV);
        when(httpApiConnections.view(owner)).thenReturn(view);
        when(httpApiConnections.snapshot(owner)).thenReturn(snapshot);
        when(httpApiConnections.selectedCredential("BEARER", "cred-erp", owner)).thenReturn(credential);

        when(workflowHttpClient.execute(any())).thenReturn(new WorkflowHttpClient.HttpExecutionResult(
                true, "OK", 200, Map.of(),
                "{\"total\":1,\"note\":\"top-secret-bearer-token-9999\"}",
                Map.of("total", 1, "note", "top-secret-bearer-token-9999"),
                "application/json", 12L, 48, 0, "https://erp.internal/api/quality/projects/42/issues"));

        var employee = WorkflowExecutionIdentity.fromMcpEmployee(
                "default", 7L, "erp", "emp-001", List.of("quality_auditor"));
        var request = new RuntimeMcpToolExecutionService.ExecutionRequest(
                "HTTP_API", QUALIFIED_NAME, null, "get_quality_issues",
                Map.of("projectId", "42", "statuses", "OPEN"),
                Map.of("publicationId", 5, "revisionNo", 1), 5_000L, CONTRACT_HASH);

        var outcome = service.execute(request, employee);

        assertTrue(outcome.success(), outcome.code());
        assertEquals("88", outcome.runId());
        Map<?, ?> data = (Map<?, ?>) outcome.output().get("data");
        assertEquals(1, data.get("total"));
        assertFalse(String.valueOf(data.get("note")).contains("top-secret-bearer-token-9999"));

        ArgumentCaptor<WorkflowHttpClient.HttpExecutionRequest> httpReq =
                ArgumentCaptor.forClass(WorkflowHttpClient.HttpExecutionRequest.class);
        verify(workflowHttpClient).execute(httpReq.capture());
        assertEquals("GET", httpReq.getValue().method());
        assertEquals("https://erp.internal/api/quality/projects/42/issues", httpReq.getValue().url());
        assertEquals("OPEN", httpReq.getValue().queryParams().get("statuses"));
        assertEquals("1", httpReq.getValue().queryParams().get("pageIndex"));
        assertEquals("10", httpReq.getValue().queryParams().get("pageSize"));
        assertFalse(httpReq.getValue().employeeTokenRequired());
        var personal = new RuntimeMcpToolExecutionService.ExecutionRequest(
                "HTTP_API", QUALIFIED_NAME, null, "get_quality_issues", request.arguments(),
                Map.of("aiToolKind", "ASSISTANT", "personalApplicationRead", true), 5_000L, CONTRACT_HASH);
        assertTrue(service.execute(personal, employee).success());
        verify(workflowHttpClient, org.mockito.Mockito.times(2)).execute(httpReq.capture());
        assertTrue(httpReq.getValue().employeeTokenRequired());
        assertFalse(httpReq.getValue().followRedirects());
        assertEquals(employee, httpReq.getValue().identity());
        verify(capabilityClient, never()).invokeTool(any(), anyMap());

        // HTTP 200 carrying a business failure envelope is reported as BUSINESS_REFUSED
        when(workflowHttpClient.execute(any())).thenReturn(new WorkflowHttpClient.HttpExecutionResult(
                true, "OK", 200, Map.of(),
                "{\"code\":500,\"msg\":\"分页参数超出上限\"}",
                Map.of("code", 500, "msg", "分页参数超出上限"),
                "application/json", 8L, 32, 0, "https://erp.internal/api/quality/projects/42/issues"));
        var refused = service.execute(request, employee);
        assertFalse(refused.success());
        assertEquals(CapabilityInvocationResponse.BUSINESS_REFUSED, refused.code());
        assertEquals("分页参数超出上限", refused.output().get("publicMessage"));
    }

    @Test
    void zeroConfigStarterMvcModeDelegatesToCapabilityWithPinnedContractAndEmployeeIdentity() throws Exception {
        var owner = ownerContext(CONTRACT_HASH);
        when(capabilityClient.getHttpApiMcpExecutionContext(QUALIFIED_NAME, "erp"))
                .thenReturn(new HttpApiConsoleContracts.McpExecutionContext(owner, true));
        when(httpApiConnections.view(owner)).thenReturn(new HttpApiConsoleContracts.ConnectionView(
                QUALIFIED_NAME, 7L, "erp", "default", null, null, null, null, null, null,
                "UNCONFIGURED", "尚未配置项目默认连接或本 API 覆盖连接", null, null,
                true, null, false, false, null, null));
        when(capabilityClient.invokeTool(eq(QUALIFIED_NAME), anyMap())).thenReturn(new CapabilityInvocationResponse(
                CapabilityInvocationRequest.CONTRACT_VERSION, "inv-mvc-1", QUALIFIED_NAME,
                null, null, CapabilityInvocationStatus.SUCCEEDED, true,
                Map.of("rows", List.of(Map.of("issueNo", "Q-2026-01"))),
                null, null, CapabilityInvocationFailureCategory.NONE, false, 9L, 1, null, Map.of()));

        var employee = WorkflowExecutionIdentity.fromMcpEmployee(
                "default", 7L, "erp", "emp-001", List.of("quality_auditor"));
        var request = new RuntimeMcpToolExecutionService.ExecutionRequest(
                "HTTP_API", QUALIFIED_NAME, null, "get_quality_issues",
                Map.of("projectId", 42), Map.of("publicationId", 5, "revisionNo", 1), 5_000L, CONTRACT_HASH);

        var outcome = service.execute(request, employee);

        assertTrue(outcome.success(), outcome.code());
        assertEquals(Map.of("rows", List.of(Map.of("issueNo", "Q-2026-01"))), outcome.output().get("data"));
        verify(capabilityClient).invokeTool(eq(QUALIFIED_NAME), org.mockito.ArgumentMatchers.argThat(inv ->
                Map.of("expectedContractHash", CONTRACT_HASH).equals(inv.get("constraints"))
                        && employee.equals(inv.get(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE))
                        && Map.of("projectId", 42).equals(inv.get("input"))));
        verify(workflowHttpClient, never()).execute(any());
    }

    @Test
    void blockedOverrideAndContractDriftAndCrossProjectCallsFailClosed() throws Exception {
        var owner = ownerContext(CONTRACT_HASH);
        when(capabilityClient.getHttpApiMcpExecutionContext(QUALIFIED_NAME, "erp"))
                .thenReturn(new HttpApiConsoleContracts.McpExecutionContext(owner, true));

        // 1. Cross-project caller denied before Capability lookup
        var foreignCaller = WorkflowExecutionIdentity.fromMcpEmployee(
                "default", 99L, "crm", "emp-001", List.of());
        var validReq = new RuntimeMcpToolExecutionService.ExecutionRequest(
                "HTTP_API", QUALIFIED_NAME, null, "get_quality_issues",
                Map.of("projectId", 42), Map.of(), 5_000L, CONTRACT_HASH);
        assertEquals("MCP_HTTP_API_PROJECT_SCOPE_DENIED", service.execute(validReq, foreignCaller).code());

        var employee = WorkflowExecutionIdentity.fromMcpEmployee(
                "default", 7L, "erp", "emp-001", List.of());

        // 2. Contract drift since MCP publication fails closed
        var staleHashReq = new RuntimeMcpToolExecutionService.ExecutionRequest(
                "HTTP_API", QUALIFIED_NAME, null, "get_quality_issues",
                Map.of("projectId", 42), Map.of(), 5_000L, "f".repeat(64));
        assertEquals("HTTP_API_PUBLISHED_CONTRACT_CHANGED", service.execute(staleHashReq, employee).code());

        // 3. BLOCKED configured connection never silently falls back to STARTER_MVC
        when(httpApiConnections.view(owner)).thenReturn(new HttpApiConsoleContracts.ConnectionView(
                QUALIFIED_NAME, 7L, "erp", "default", "https://erp.internal", "BEARER",
                "cred-deactivated", null, null, 3L, "BLOCKED", "项目凭据已停用", null, null,
                true, "OVERRIDE", false, true, 1L, null));
        assertEquals("HTTP_API_CONNECTION_NOT_READY", service.execute(validReq, employee).code());
        verify(capabilityClient, never()).invokeTool(any(), anyMap());
        verify(workflowHttpClient, never()).execute(any());
    }

    private static HttpApiConsoleContracts.ExecutionContext ownerContext(String hash) throws Exception {
        JsonNode contract = MAPPER.readTree("""
                {
                  "identity": {
                    "method": "GET",
                    "routeTemplate": "/api/quality/projects/{projectId}/issues",
                    "mappingConditions": { "consumes": [], "produces": ["application/json"], "conditions": [] }
                  },
                  "parameters": [
                    { "name": "projectId", "location": "PATH", "required": true, "schema": { "type": "integer" } },
                    { "name": "statuses", "location": "QUERY", "required": false, "schema": { "type": "array", "items": { "type": "string" } } },
                    { "name": "pageIndex", "location": "QUERY", "required": false, "schema": { "type": "integer" } },
                    { "name": "pageSize", "location": "QUERY", "required": false, "schema": { "type": "integer" } }
                  ],
                  "requestBody": null,
                  "responses": [
                    { "status": "200", "schema": { "type": "object" }, "contentTypes": ["application/json"] }
                  ],
                  "authentication": { "state": "UNKNOWN", "schemes": [], "requiredHeaderNames": [] },
                  "sideEffect": "READ_ONLY"
                }
                """);
        return new HttpApiConsoleContracts.ExecutionContext(
                HttpApiConsoleContracts.VERSION, 101L, QUALIFIED_NAME, 7L, "erp", "default",
                "GET", "/api/quality/projects/{projectId}/issues", true, "ACCEPTED", null,
                hash, hash, SOURCE_REV, contract, true, null, true, null);
    }
}

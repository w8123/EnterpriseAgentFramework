package com.enterprise.ai.runtime.mcp.application;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanEntity;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanMapper;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshotReader;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeMcpToolExecutionServiceTest {

    private RuntimeCapabilityCatalogClient capabilityClient;
    private RuntimeGraphSpecExecutor graphSpecExecutor;
    private RuntimeWorkflowVersionMapper versionMapper;
    private RuntimeTraceSpanMapper traceSpanMapper;
    private RuntimeRunLifecycleService runLifecycleService;
    private ExecutorService executor;
    private ScheduledExecutorService scheduler;
    private RuntimeMcpToolExecutionService service;

    @BeforeEach
    void setUp() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), "mcp-trace-test"), RuntimeTraceSpanEntity.class);
        capabilityClient = mock(RuntimeCapabilityCatalogClient.class);
        graphSpecExecutor = mock(RuntimeGraphSpecExecutor.class);
        versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        traceSpanMapper = mock(RuntimeTraceSpanMapper.class);
        runLifecycleService = mock(RuntimeRunLifecycleService.class);
        executor = Executors.newFixedThreadPool(2);
        scheduler = Executors.newSingleThreadScheduledExecutor();
        doAnswer(invocation -> {
            RuntimeTraceSpanEntity span = invocation.getArgument(0);
            if (span.getId() == null) span.setId(100L);
            return 1;
        }).when(traceSpanMapper).insert(any(RuntimeTraceSpanEntity.class));
        when(runLifecycleService.beginMcp(any(), any(), any(), any(), any(), any(), anyMap(), anyMap(), any()))
                .thenReturn(77L);
        service = new RuntimeMcpToolExecutionService(
                capabilityClient, graphSpecExecutor, new RuntimePublishedWorkflowSnapshotReader(versionMapper),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService(traceSpanMapper, new ObjectMapper()),
                new com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter(traceSpanMapper,
                        mock(com.enterprise.ai.runtime.trace.RuntimeToolCallLogMapper.class)),
                runLifecycleService, new ObjectMapper(), executor, scheduler, null, null);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
        scheduler.shutdownNow();
    }

    @Test
    void capabilityCreatesAndCompletesOneDurableRootWithStableIds() {
        when(capabilityClient.invokeTool(eq("orders.lookup"), anyMap()))
                .thenReturn(capabilitySuccess("orders.lookup", Map.of("orderId", 42)));

        var outcome = service.execute(request("CAPABILITY", "orders.lookup", null), identity(8L, "orders"));

        assertTrue(outcome.success());
        verify(capabilityClient).invokeTool(eq("orders.lookup"), org.mockito.ArgumentMatchers.argThat(
                invocation -> Map.of("expectedContractHash", "a".repeat(64)).equals(invocation.get("constraints"))));
        assertEquals("77", outcome.runId());
        assertNotNull(outcome.traceId());
        verify(runLifecycleService).finishMcp(eq(outcome.traceId()), eq(true), eq("OK"), eq(true), anyMap());
        ArgumentCaptor<RuntimeTraceSpanEntity> trace = ArgumentCaptor.forClass(RuntimeTraceSpanEntity.class);
        verify(traceSpanMapper).insert(trace.capture());
        assertEquals("MCP_TOOLS_CALL", trace.getValue().getSpanType());
        assertEquals("orders", trace.getValue().getProjectCode());
    }

    @Test
    void personalReadRequiresEmployeeAndPropagatesOnlyTheVerifiedIdentityToTheSdk() {
        var employee = WorkflowExecutionIdentity.fromMcpEmployee("east", 8L, "orders", "alice", List.of("buyer"));
        var request = new RuntimeMcpToolExecutionService.ExecutionRequest(
                "CAPABILITY", "orders.lookup", null, "orders_tool",
                Map.of("context", Map.of("employeeRoles", List.of("admin"))),
                Map.of("aiToolKind", "ASSISTANT", "personalApplicationRead", true), 5_000L, "a".repeat(64));
        var remote = WorkflowExecutionIdentity.fromMcpRemoteClient("east", 8L, "orders", "client");
        assertEquals("MCP_APPLICATION_EMPLOYEE_REQUIRED", service.execute(request, remote).code());
        verify(capabilityClient, never()).invokeTool(any(), anyMap());
        when(capabilityClient.invokeTool(eq("orders.lookup"), anyMap()))
                .thenReturn(capabilitySuccess("orders.lookup", Map.of("orderId", 42)));
        assertTrue(service.execute(request, employee).success());
        verify(capabilityClient).invokeTool(eq("orders.lookup"), org.mockito.ArgumentMatchers.argThat(
                invocation -> employee.equals(invocation.get(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE))
                        && !((Map<?, ?>) invocation.get("context")).containsKey("employeeRoles")));
    }

    @Test
    void capabilityReceivesTheDurableRootTraceInsteadOfCallerSuppliedTraceFields() {
        when(capabilityClient.invokeTool(eq("orders.lookup"), anyMap()))
                .thenReturn(capabilitySuccess("orders.lookup", Map.of("orderId", 42)));
        Map<String, Object> arguments = Map.of(
                "id", 42,
                "traceId", "forged-argument-trace",
                "supervisorTraceId", "forged-argument-supervisor",
                "context", Map.of("supervisorTraceId", "forged-nested-trace"));
        var request = new RuntimeMcpToolExecutionService.ExecutionRequest(
                "CAPABILITY", "orders.lookup", null, "orders_tool", arguments,
                Map.of("traceId", "forged-metadata-trace", "supervisorTraceId", "forged-metadata-supervisor"),
                5_000L, "a".repeat(64));

        var outcome = service.execute(request, identity(8L, "orders"));

        assertTrue(outcome.success());
        assertTrue(outcome.traceId().matches("mcp_[0-9a-f]{32}"));
        verify(capabilityClient).invokeTool(eq("orders.lookup"), org.mockito.ArgumentMatchers.argThat(
                invocation -> arguments.equals(invocation.get("input"))
                        && Map.of("supervisorTraceId", outcome.traceId()).equals(invocation.get("context"))));
        ArgumentCaptor<RuntimeTraceSpanEntity> trace = ArgumentCaptor.forClass(RuntimeTraceSpanEntity.class);
        verify(traceSpanMapper).insert(trace.capture());
        assertEquals(outcome.traceId(), trace.getValue().getTraceId());
        verify(runLifecycleService).beginMcp(eq(outcome.traceId()), any(), eq("CAPABILITY"),
                eq("orders.lookup"), any(), eq("orders_tool"), eq(arguments), anyMap(), any());
        verify(runLifecycleService).finishMcp(eq(outcome.traceId()), eq(true), eq("OK"), eq(true), anyMap());
    }

    @Test
    void workflowRejectsAProjectMismatchBeforeGraphExecutionAndStillClosesTheRoot() {
        RuntimeWorkflowVersionEntity version = new RuntimeWorkflowVersionEntity();
        version.setId(44L);
        version.setWorkflowId("wf-orders");
        version.setStatus("ACTIVE");
        version.setGraphSpecSnapshotJson("{\"nodes\":[],\"edges\":[]}");
        version.setSnapshotJson("{\"id\":\"wf-orders\",\"projectId\":9,\"projectCode\":\"billing\",\"defaultModelInstanceId\":null}");
        when(versionMapper.selectById(44L)).thenReturn(version);

        var outcome = service.execute(request("WORKFLOW", "wf-orders", 44L), identity(8L, "orders"));

        assertFalse(outcome.success());
        assertEquals("MCP_WORKFLOW_PROJECT_SCOPE_DENIED", outcome.code());
        assertEquals("77", outcome.runId());
        verify(graphSpecExecutor, never()).execute(any(), anyMap(),
                any(RuntimeGraphSpecExecutionEventSink.class),
                any(RuntimeGraphSpecExecutionCancellation.class),
                any(WorkflowExecutionIdentity.class));
        verify(runLifecycleService).finishMcp(eq(outcome.traceId()), eq(false),
                eq("MCP_WORKFLOW_PROJECT_SCOPE_DENIED"), eq(false), anyMap());
    }

    @Test
    void workflowExecutesThePinnedSnapshotAndPersistsNodeTraceChildren() {
        RuntimeWorkflowVersionEntity version = new RuntimeWorkflowVersionEntity();
        version.setId(44L);
        version.setWorkflowId("wf-orders");
        version.setStatus("ACTIVE");
        version.setGraphSpecSnapshotJson("{\"nodes\":[],\"edges\":[]}");
        version.setSnapshotJson("{\"id\":\"wf-orders\",\"projectId\":8,\"projectCode\":\"orders\",\"defaultModelInstanceId\":null}");
        when(versionMapper.selectById(44L)).thenReturn(version);
        when(graphSpecExecutor.execute(eq(version.getGraphSpecSnapshotJson()), anyMap(),
                any(RuntimeGraphSpecExecutionEventSink.class),
                any(RuntimeGraphSpecExecutionCancellation.class),
                any(WorkflowExecutionIdentity.class)))
                .thenReturn(new RuntimeGraphSpecExecutionResult(
                        true, "OK", "done", null, null, List.of(Map.of("nodeId", "start")),
                        Map.of("workflowNodeTraces", List.of(Map.of(
                                "nodeId", "start", "nodeType", "START", "status", "SUCCESS",
                                "startedAt", 1_000L, "endedAt", 1_010L, "latencyMs", 10)))));

        var outcome = service.execute(request("WORKFLOW", "wf-orders", 44L), identity(8L, "orders"));

        assertTrue(outcome.success());
        assertEquals("done", outcome.output().get("answer"));
        assertFalse(outcome.output().containsKey("steps"));
        verify(graphSpecExecutor).execute(eq(version.getGraphSpecSnapshotJson()), anyMap(),
                any(RuntimeGraphSpecExecutionEventSink.class),
                any(RuntimeGraphSpecExecutionCancellation.class), any(WorkflowExecutionIdentity.class));
        verify(traceSpanMapper, org.mockito.Mockito.atLeast(2)).insert(any(RuntimeTraceSpanEntity.class));
    }

    @Test void typedPublishedJavaMethodReturnsOnlyTheConfirmedTerminalBusinessValue() throws Exception {
        useRealWorkflowEngine();
        var version = publishModelWorkflow("null");
        var json = new ObjectMapper();
        var source = Map.of("source", "SDK", "projectCode", "orders", "graphCode", "quote");
        Map<String, Object> snapshot = new java.util.LinkedHashMap<>();
        snapshot.put("id", "wf-orders"); snapshot.put("projectId", 8); snapshot.put("projectCode", "orders"); snapshot.put("defaultModelInstanceId", null);
        snapshot.put("definitionAuthority", "SDK"); snapshot.put("creationChannel", "SDK_SYNC");
        snapshot.put("extraJson", json.writeValueAsString(Map.of("sdkGraph", source)));
        snapshot.put("outputSchemaJson", json.writeValueAsString(Map.of("type", "object", "properties",
                Map.of("orderId", Map.of("type", "integer")), "required", List.of("orderId"))));
        version.setSnapshotJson(json.writeValueAsString(snapshot));
        version.setGraphSpecSnapshotJson("""
                {"entryNodeId":"privateStep","exitNodeIds":["quote"],
                 "nodes":[{"id":"privateStep","type":"CODE","config":{"outputs":{"secret":"intermediate-only"}}},
                    {"id":"quote","type":"TOOL","ref":{"qualifiedName":"orders:quote","assetType":"BUSINESS_METHOD",
                     "assetId":8,"acceptedRevisionId":3,"projectCode":"orders","contractHash":"HASH","businessContractHash":"HASH",
                     "bindingHash":"HASH","executionRevision":"HASH"}}],"edges":[{"from":"privateStep","to":"quote"}]}
                """.replace("HASH", "a".repeat(64)));
        var good = capabilitySuccess("orders:quote", Map.of("orderId", 42));
        var extra = capabilitySuccess("orders:quote", Map.of("orderId", 42, "privateNote", "secret"));
        var nullData = capabilitySuccess("orders:quote", null);
        var jsonString = capabilitySuccess("orders:quote", json.writeValueAsString(Map.of("orderId", 42)));
        var privateFailure = new CapabilityInvocationResponse(CapabilityInvocationRequest.CONTRACT_VERSION, "inv",
                "orders:quote", null, null, CapabilityInvocationStatus.TECHNICAL_FAILED, false,
                Map.of("credential", "sensitive"), "private-code-from-upstream", "private-message",
                CapabilityInvocationFailureCategory.NONE, false, 1L, 1, null, Map.of());
        when(capabilityClient.invokeTool(eq("orders:quote"), anyMap())).thenReturn(good, extra, nullData, jsonString, nullData, privateFailure, nullData);
        var request = request("WORKFLOW", "wf-orders", 44L);
        var caller = identity(8L, "orders");

        var outcome = service.execute(request, caller);
        assertTrue(outcome.success(), outcome.code());
        assertEquals(Map.of("orderId", 42), outcome.output().get("data"));
        assertEquals(java.util.Set.of("workflowCode", "outputContract", "data"), outcome.output().keySet());
        assertEquals("quote", outcome.output().get("workflowCode"));
        assertEquals("77", outcome.runId());
        assertNotNull(outcome.traceId());

        for (int i = 0; i < 3; i++) {
            var mismatch = service.execute(request, caller);
            assertEquals("MCP_WORKFLOW_OUTPUT_CONTRACT_MISMATCH", mismatch.code());
            assertTrue(mismatch.output().isEmpty());
        }
        snapshot.put("outputSchemaJson", json.writeValueAsString(Map.of("type", "null")));
        version.setSnapshotJson(json.writeValueAsString(snapshot));
        var empty = service.execute(request, caller);
        assertTrue(empty.success(), empty.code());
        assertTrue(json.valueToTree(empty.output()).path("data").isNull());
        var failed = service.execute(request, caller);
        assertEquals("MCP_WORKFLOW_TOOL_FAILED", failed.code());
        assertTrue(failed.output().isEmpty());

        snapshot.put("outputSchemaJson", json.writeValueAsString(Map.of("type", "string", "nullable", true)));
        version.setSnapshotJson(json.writeValueAsString(snapshot));
        var nullable = service.execute(request, caller);
        assertTrue(nullable.success(), nullable.code());
        assertTrue(json.valueToTree(nullable.output()).path("data").isNull());
        assertEquals("4WsMDQzc5qSJrRrFu7dTTrPMpns60jgYpkDivOOXoUI", nullable.output().get("outputContract"));

        String code = CapabilityInvocationResponse.BUSINESS_REFUSED;
        String message = "无法查询这笔订单。";
        var refusal = new CapabilityInvocationResponse(CapabilityInvocationRequest.CONTRACT_VERSION, "inv",
                "orders:quote", null, null, CapabilityInvocationStatus.BUSINESS_FAILED, false, null, code, message,
                CapabilityInvocationFailureCategory.BUSINESS_RESPONSE, false, 1L, 1, null, Map.of("statusCode", 422));
        when(capabilityClient.invokeTool(eq("orders:quote"), anyMap())).thenReturn(refusal);
        // This graph ran another node first. It may not report the last node's message for the whole call.
        var partial = service.execute(request, caller);
        assertEquals("MCP_WORKFLOW_TOOL_FAILED", partial.code());
        assertTrue(partial.output().isEmpty());
        var graph = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(version.getGraphSpecSnapshotJson());
        graph.put("entryNodeId", "quote");
        ((com.fasterxml.jackson.databind.node.ArrayNode) graph.get("nodes")).remove(0);
        graph.putArray("edges");
        version.setGraphSpecSnapshotJson(graph.toString());
        var refused = service.execute(request, caller);
        assertFalse(refused.success());
        assertEquals(code, refused.code());
        assertEquals(Map.of("publicMessage", message), refused.output());
        assertEquals("77", refused.runId());
        assertNotNull(refused.traceId());
    }

    @Test void legacyPublicationWithoutCapabilityPinIsBlockedBeforeOutboundCall() {
        var request = new RuntimeMcpToolExecutionService.ExecutionRequest("CAPABILITY", "orders.lookup", null,
                "lookup", Map.of(), Map.of(), 5_000L, null);
        var outcome = service.execute(request, identity(8L, "orders"));
        assertEquals("CAPABILITY_PUBLISHED_CONTRACT_REQUIRED", outcome.code());
        verify(capabilityClient, never()).invokeTool(any(), anyMap());
    }

    @Test
    void realWorkflowEngineUsesPublishedDefaultAndIgnoresCallerModelOverrides() {
        RuntimeModelServiceClient model = useRealWorkflowEngine();
        publishModelWorkflow("\"published-model\"");
        var outcome = service.execute(new RuntimeMcpToolExecutionService.ExecutionRequest(
                "WORKFLOW", "wf-orders", 44L, "orders_tool",
                Map.of("modelInstanceId", "caller-model", "workflowDefaultModelInstanceId", "forged-default"),
                Map.of(), 5_000L, null), identity(8L, "orders"));

        assertTrue(outcome.success(), outcome.code());
        ArgumentCaptor<RuntimeModelServiceClient.ModelChatRequest> sent =
                ArgumentCaptor.forClass(RuntimeModelServiceClient.ModelChatRequest.class);
        verify(model).chat(sent.capture());
        assertEquals("published-model", sent.getValue().getModelInstanceId());
    }

    @Test
    void explicitNullPublishedModelCannotFallBackToCallerModel() {
        RuntimeModelServiceClient model = useRealWorkflowEngine();
        publishModelWorkflow("null");
        var outcome = service.execute(new RuntimeMcpToolExecutionService.ExecutionRequest(
                "WORKFLOW", "wf-orders", 44L, "orders_tool", Map.of("modelInstanceId", "caller-model"),
                Map.of(), 5_000L, null), identity(8L, "orders"));

        assertFalse(outcome.success());
        assertEquals("RUNTIME_GRAPH_MODEL_REQUIRED", outcome.code());
        verify(model, never()).chat(any());
    }

    @Test
    void missingExecutionSnapshotFailsBeforeGraphExecution() {
        RuntimeWorkflowVersionEntity version = publishModelWorkflow("null");
        version.setSnapshotJson("{\"projectId\":8,\"projectCode\":\"orders\"}");

        var outcome = service.execute(request("WORKFLOW", "wf-orders", 44L), identity(8L, "orders"));

        assertEquals("MCP_WORKFLOW_SNAPSHOT_INVALID", outcome.code());
        verify(graphSpecExecutor, never()).execute(any(), anyMap(), any(), any(), any(WorkflowExecutionIdentity.class));
    }

    private RuntimeWorkflowVersionEntity publishModelWorkflow(String modelJson) {
        RuntimeWorkflowVersionEntity version = new RuntimeWorkflowVersionEntity();
        version.setId(44L);
        version.setWorkflowId("wf-orders");
        version.setStatus("ACTIVE");
        version.setGraphSpecSnapshotJson("""
                {"entryNodeId":"llm","exitNodeIds":["llm"],
                 "nodes":[{"id":"llm","type":"LLM","config":{"messages":[{"role":"user","content":"hello"}]}}]}
                """);
        version.setSnapshotJson("{\"id\":\"wf-orders\",\"projectId\":8,\"projectCode\":\"orders\",\"defaultModelInstanceId\":" + modelJson + "}");
        when(versionMapper.selectById(44L)).thenReturn(version);
        return version;
    }

    private RuntimeModelServiceClient useRealWorkflowEngine() {
        RuntimeModelServiceClient model = mock(RuntimeModelServiceClient.class);
        RuntimeModelServiceClient.ModelChatData data = new RuntimeModelServiceClient.ModelChatData();
        data.setContent("answer");
        RuntimeModelServiceClient.ModelChatResult response = new RuntimeModelServiceClient.ModelChatResult();
        response.setCode(200);
        response.setData(data);
        when(model.chat(any())).thenReturn(response);
        RuntimeGraphSpecExecutor realEngine = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), model, capabilityClient, mock(RuntimeControlCatalogClient.class), null, null, null);
        service = new RuntimeMcpToolExecutionService(capabilityClient, realEngine, new RuntimePublishedWorkflowSnapshotReader(versionMapper),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService(traceSpanMapper, new ObjectMapper()),
                new com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter(traceSpanMapper,
                        mock(com.enterprise.ai.runtime.trace.RuntimeToolCallLogMapper.class)),
                runLifecycleService, new ObjectMapper(), executor, scheduler, null, null);
        return model;
    }

    private RuntimeMcpToolExecutionService.ExecutionRequest request(
            String kind, String sourceRef, Long versionId) {
        return new RuntimeMcpToolExecutionService.ExecutionRequest(
                kind, sourceRef, versionId, "orders_tool", Map.of("id", 42),
                Map.of("publicationId", 3, "revisionNo", 2, "environment", "test"), 5_000L, "a".repeat(64));
    }

    private WorkflowExecutionIdentity identity(Long projectId, String projectCode) {
        return WorkflowExecutionIdentity.fromMcpRemoteClient(
                "tenant-a", projectId, projectCode, "mcp-client-17");
    }

    private CapabilityInvocationResponse capabilitySuccess(String qualifiedName, Object data) {
        return new CapabilityInvocationResponse(
                CapabilityInvocationRequest.CONTRACT_VERSION,
                "inv-success", qualifiedName, null, null,
                CapabilityInvocationStatus.SUCCEEDED, true, data, null, null,
                CapabilityInvocationFailureCategory.NONE, false,
                1L, 1, null, Map.of());
    }
}

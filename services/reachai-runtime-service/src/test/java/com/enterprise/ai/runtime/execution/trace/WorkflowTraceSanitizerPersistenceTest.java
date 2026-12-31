package com.enterprise.ai.runtime.execution.trace;

import com.enterprise.ai.runtime.trace.WorkflowTraceSanitizer;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.execution.RuntimeAgentRunLifecyclePort.AgentTarget;
import com.enterprise.ai.runtime.runops.RuntimeGuardDecisionLogEntity;
import com.enterprise.ai.runtime.runops.RuntimeGuardDecisionLogMapper;
import com.enterprise.ai.runtime.runops.RuntimeRunEntity;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.runops.RuntimeRunMapper;
import com.enterprise.ai.runtime.supervisor.SupervisorExecutionTraceService;
import com.enterprise.ai.runtime.trace.RuntimeToolCallLogEntity;
import com.enterprise.ai.runtime.trace.RuntimeToolCallLogMapper;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanEntity;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WorkflowTraceSanitizerPersistenceTest {

    @Test
    void planSummaryUsesStructuredToolNamesWithoutPersistingPlanText() {
        String privateText = "private customer details and arguments";
        var plan = Map.<String, Object>of("summary", privateText,
                "steps", List.of(privateText),
                "workflowToolNames", List.of("yudao_product_filter", "bad name with private details"));
        var summary = WorkflowTraceSanitizer.sanitizePlanSummary(1, plan);
        assertEquals(1, summary.get("stepCount"));
        assertEquals(List.of("yudao_product_filter"), summary.get("toolNames"));
        assertFalse(summary.toString().contains(privateText));
    }

    @Test
    void preservesSafeInteractionVariantWithoutPersistingCardData() {
        String businessValue = uuid();

        Map<String, Object> sanitized = WorkflowTraceSanitizer.sanitizeNodeTrace(
                Map.of(
                        "nodeId", "present-output",
                        "nodeType", "INTERACTION",
                        "status", "SUCCESS",
                        "interactionType", "PRESENT_OUTPUT",
                        "uiRequest", Map.of(
                                "component", "list_card",
                                "data", List.of(Map.of(
                                        "name", businessValue)))));

        assertEquals("PRESENT_OUTPUT", sanitized.get("interactionType"));
        assertFalse(sanitized.containsKey("uiRequest"));
        assertFalse(String.valueOf(sanitized).contains(businessValue));
    }

    @Test
    void preservesBusinessTerminalClassificationWithoutPersistingHandlerMessage() {
        String handlerMessage = uuid();

        Map<String, Object> sanitized = WorkflowTraceSanitizer.sanitizeNodeTrace(Map.of(
                "nodeId", "page-action",
                "nodeType", "PAGE_ACTION",
                "status", "BUSINESS_TERMINAL",
                "outcomeClass", "BUSINESS_TERMINAL",
                "businessOutcome", "NO_DATA",
                "traceSummary", Map.of(
                        "actionKey", "orders.search",
                        "status", "NO_DATA",
                        "outcomeClass", "BUSINESS_TERMINAL",
                        "businessOutcome", "NO_DATA",
                        "total", 0,
                        "empty", true,
                        "message", handlerMessage,
                        "rows", List.of(Map.of("secret", handlerMessage)))));

        assertEquals("BUSINESS_TERMINAL", sanitized.get("outcomeClass"));
        assertEquals("NO_DATA", sanitized.get("businessOutcome"));
        assertTrue(String.valueOf(sanitized).contains("NO_DATA"));
        assertFalse(String.valueOf(sanitized).contains(handlerMessage));
    }

    @Test
    void preservesSafeCapabilityIdentityAndFailureTaxonomyOnly() {
        String rawArguments = uuid();
        Map<String, Object> sanitized = WorkflowTraceSanitizer.sanitizeNodeTrace(Map.ofEntries(
                Map.entry("nodeId", "tool"),
                Map.entry("nodeType", "TOOL"),
                Map.entry("nodeName", "Query order"),
                Map.entry("qualifiedName", "orders:query"),
                Map.entry("status", "FAILED"),
                Map.entry("failureCode", "CAPABILITY_CONNECTIVITY_FAILED"),
                Map.entry("failureCategory", "CONNECTIVITY"),
                Map.entry("retryableFailure", true),
                Map.entry("attempt", 2),
                Map.entry("maxAttempts", 3),
                Map.entry("rawArguments", rawArguments)));

        assertEquals("orders:query", sanitized.get("qualifiedName"));
        assertEquals("CONNECTIVITY", sanitized.get("failureCategory"));
        assertEquals(true, sanitized.get("retryableFailure"));
        assertEquals(2, sanitized.get("attempt"));
        assertFalse(sanitized.containsKey("rawArguments"));
        assertFalse(String.valueOf(sanitized).contains(rawArguments));
    }

    @Test
    void persistenceNeverReceivesRawCallerContentInAnyStringField() {
        RuntimeTraceSpanMapper spanMapper = mock(RuntimeTraceSpanMapper.class);
        RuntimeToolCallLogMapper toolLogMapper = mock(RuntimeToolCallLogMapper.class);
        RuntimeRunMapper runMapper = mock(RuntimeRunMapper.class);
        RuntimeGuardDecisionLogMapper guardLogMapper = mock(RuntimeGuardDecisionLogMapper.class);
        RuntimeRunLifecycleService lifecycle = new RuntimeRunLifecycleService(runMapper, new ObjectMapper());
        SupervisorExecutionTraceService service = new SupervisorExecutionTraceService(
                new com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter(spanMapper, toolLogMapper),
                lifecycle,
                new ObjectMapper(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService(spanMapper, new ObjectMapper()),
                new com.enterprise.ai.runtime.trace.RuntimeTraceSpanTerminationService(spanMapper));

        String message = uuid();
        String inputText = uuid();
        String knowledgeQuery = uuid();
        String hitContent = uuid();
        String httpBody = uuid();
        String queryParam = uuid();
        String q = uuid();
        String searchText = uuid();
        String customerValue = uuid();
        String planReason = uuid();
        String rejectionMessage = uuid();
        RuntimeAgentView agent = agent();
        RuntimeAgentConfigSnapshot config = config();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("message", message);
        input.put("input", inputText);
        input.put("sessionId", "session-1");
        input.put("agentId", agent.id());
        input.put("traceId", "trace-1");
        input.put("entryType", "API");

        SupervisorExecutionTraceService.TraceHandle handle = service.begin(agent, config, List.of(), input, null);
        service.plan(handle, agent, config, input, 1, Map.of(
                "reason", planReason,
                "steps", List.of(planReason), "workflowToolNames", List.of("wf_tool")));
        com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot deniedTool = com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot.builder()
                .toolName("wf_tool")
                .enabled(false)
                .build();
        var policy = new com.enterprise.ai.runtime.supervisor.SupervisorToolPolicyService(
                new com.enterprise.ai.runtime.runops.RuntimeGuardDecisionWriter(guardLogMapper),
                mock(com.enterprise.ai.runtime.supervisor.SupervisorApprovalInteractionService.class), new ObjectMapper());
        policy.evaluate(handle, agent, config, deniedTool, input,
                Map.of("q", q, "searchText", searchText, "customerValue", customerValue), null, null, com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext.none());

        Map<String, Object> resultMetadata = new LinkedHashMap<>();
        resultMetadata.put("answer", httpBody);
        resultMetadata.put("body", httpBody);
        resultMetadata.put("query", knowledgeQuery);
        resultMetadata.put("hits", List.of(Map.of("content", hitContent)));
        resultMetadata.put("workflowNodeTraces", List.of(
                Map.of(
                        "nodeId", "http1",
                        "nodeType", "HTTP_REQUEST",
                        "status", "FAILED",
                        "attempt", 2,
                        "latencyMs", 12,
                        "traceSummary", Map.of(
                                "statusCode", 500,
                                "body", httpBody,
                                "url", "https://user:pass@example.com/x?q=" + queryParam,
                                "bodyBytes", 42)),
                Map.of(
                        "nodeId", "knowledge1",
                        "nodeType", "KNOWLEDGE_RETRIEVAL",
                        "status", "SUCCESS",
                        "traceSummary", Map.ofEntries(
                                Map.entry("queryLength", knowledgeQuery.length()),
                                Map.entry("hitCount", 3),
                                Map.entry("topK", 5),
                                Map.entry("evidencePolicy", "REQUIRED"),
                                Map.entry("outcome", "HIT"),
                                Map.entry("empty", false),
                                Map.entry("route", "evidence"),
                                Map.entry("returnedHitCount", 3),
                                Map.entry("totalCostMs", 18L),
                                Map.entry("query", knowledgeQuery),
                                Map.entry("hits", List.of(Map.of("content", hitContent)))))));
        service.workflow(handle, agent, config, input, "wf_tool", "wf-1", 2L, "v1",
                Map.of(
                        "q", q,
                        "searchText", searchText,
                        "customerValue", customerValue,
                        "nested", Map.of("q", q),
                        "toolName", "wf_tool"),
                false, "RUNTIME_HTTP_STATUS_500", httpBody, 12L, resultMetadata, null);
        lifecycle.rejectAgent("rejected-trace",
                new AgentTarget(agent.id(), agent.keySlug(), agent.name(), agent.projectId(), agent.projectCode()),
                input, "AGENT_POLICY_DENIED", rejectionMessage, null);

        ArgumentCaptor<RuntimeTraceSpanEntity> spans = ArgumentCaptor.forClass(RuntimeTraceSpanEntity.class);
        ArgumentCaptor<RuntimeToolCallLogEntity> toolLogs = ArgumentCaptor.forClass(RuntimeToolCallLogEntity.class);
        ArgumentCaptor<RuntimeRunEntity> runs = ArgumentCaptor.forClass(RuntimeRunEntity.class);
        ArgumentCaptor<RuntimeGuardDecisionLogEntity> guardLogs =
                ArgumentCaptor.forClass(RuntimeGuardDecisionLogEntity.class);
        verify(spanMapper, atLeast(5)).insert(spans.capture());
        verify(toolLogMapper).insert(toolLogs.capture());
        verify(runMapper, atLeast(2)).insert(runs.capture());
        verify(guardLogMapper).insert(guardLogs.capture());

        var workflowNodes = spans.getAllValues().stream()
                .filter(span -> "WORKFLOW_NODE".equals(span.getSpanType())).toList();
        assertEquals(2, workflowNodes.size());
        assertTrue(workflowNodes.stream().allMatch(span -> "GRAPH_SPEC".equals(span.getRuntimeType())));
        RuntimeTraceSpanEntity planSpan = spans.getAllValues().stream()
                .filter(span -> "PLAN".equals(span.getSpanType()))
                .findFirst()
                .orElseThrow();
        assertFalse(planSpan.getInputSummary().contains(message));
        assertTrue(planSpan.getInputSummary().contains("\"inputType\":\"message\""));
        assertTrue(planSpan.getInputSummary().contains("\"messageLength\":" + message.length()));
        assertTrue(planSpan.getOutputSummary().contains("\"toolNames\":[\"wf_tool\"]"));

        String persisted = Stream.of(
                        stringFields(spans.getAllValues()),
                        stringFields(toolLogs.getAllValues()),
                        stringFields(runs.getAllValues()),
                        stringFields(guardLogs.getAllValues()))
                .flatMap(List::stream)
                .reduce("", String::concat);
        for (String sensitive : List.of(message, inputText, knowledgeQuery, hitContent, httpBody, queryParam,
                q, searchText, customerValue, planReason, rejectionMessage)) {
            assertFalse(persisted.contains(sensitive), () -> "Persisted sensitive value: " + sensitive);
        }
        assertTrue(persisted.contains("\"statusCode\":500"));
        assertTrue(persisted.contains("\"hitCount\":3"));
        assertTrue(persisted.contains("\"evidencePolicy\":\"REQUIRED\""));
        assertTrue(persisted.contains("\"outcome\":\"HIT\""));
        assertTrue(persisted.contains("\"route\":\"evidence\""));
        assertTrue(persisted.contains("\"returnedHitCount\":3"));
        assertTrue(persisted.contains("\"totalCostMs\":18"));
        assertTrue(persisted.contains("\"stepCount\":1"));
        assertTrue(persisted.contains("\"messageLength\":" + message.length()));
        assertTrue(persisted.contains("[rejected:AGENT_POLICY_DENIED]"));
    }

    private static List<String> stringFields(List<?> entities) {
        return entities.stream()
                .flatMap(entity -> java.util.Arrays.stream(entity.getClass().getDeclaredFields())
                        .filter(field -> field.getType() == String.class)
                        .map(field -> fieldValue(field, entity)))
                .toList();
    }

    private static String fieldValue(Field field, Object entity) {
        try {
            field.setAccessible(true);
            Object value = field.get(entity);
            return value == null ? "" : (String) value;
        } catch (IllegalAccessException ex) {
            throw new AssertionError(ex);
        }
    }

    private static RuntimeAgentView agent() {
        return new RuntimeAgentView(
                "agent-1", 1L, "demo", "agent", "Agent", null, "PROJECT", null, true,
                10L, 10L, 1, "ACTIVE", "AGENTSCOPE", 1, null, null, null, null, null, null, null);
    }

    private static RuntimeAgentConfigSnapshot config() {
        RuntimeAgentConfigSnapshot config = RuntimeAgentConfigSnapshot.builder()
                .id(10L)
                .versionNo(1)
                .policyProfile("STANDARD")
                .toolCatalogMode("ALLOW_LIST")
                .modelInstanceId("model-1")
                .build();
        return config;
    }

    private static String uuid() {
        return UUID.randomUUID().toString();
    }
}

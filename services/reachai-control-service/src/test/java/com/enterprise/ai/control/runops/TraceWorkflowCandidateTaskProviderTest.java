package com.enterprise.ai.control.runops;

import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.ArtifactContractRef;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.ArtifactEnvelope;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskDescriptor;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskTargetView;
import com.enterprise.ai.control.aicoding.provider.AiCodingContractResourceLoader;
import com.enterprise.ai.control.aicoding.provider.AiCodingArtifactApplicationUnconfirmedException;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TraceWorkflowCandidateTaskProviderTest {

    private final RuntimeProxyClient runtimeClient = mock(RuntimeProxyClient.class);
    private final TraceWorkflowCandidateEligibility eligibility =
            mock(TraceWorkflowCandidateEligibility.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final TraceWorkflowCandidateTaskProvider provider =
            new TraceWorkflowCandidateTaskProvider(
                    eligibility,
                    runtimeClient,
                    objectMapper,
                    new AiCodingContractResourceLoader(objectMapper));

    @BeforeEach
    void eligibleTrace() {
        var eligible =
                new TraceWorkflowCandidateEligibility.EligibilityView(
                        TraceWorkflowCandidateEligibility.ELIGIBILITY_SCHEMA,
                        "trace-1", "orders", true, List.of(), List.of(),
                        "wf-source", 22L, "v1.0.1",
                        objectMapper.createObjectNode());
        when(eligibility.evaluate("trace-1")).thenReturn(eligible);
        when(eligibility.evaluate(any(), eq("trace-1"))).thenReturn(eligible);
        when(runtimeClient.runOpsDetail("trace-1")).thenReturn(
                ResponseEntity.ok(Map.of(
                        "executionPath", List.of(Map.of(
                                "spanType", "WORKFLOW_NODE",
                                "status", "SUCCESS",
                                "nodeId", "read")))));
        when(runtimeClient.listWorkflowVersions("wf-source")).thenReturn(
                ResponseEntity.ok(List.of(Map.of(
                        "id", 22L,
                        "graphSpecSnapshotJson",
                        "{\"nodes\":[{\"id\":\"read\",\"type\":\"TOOL\","
                                + "\"ref\":{\"qualifiedName\":\"orders.read\"}}],"
                                + "\"edges\":[],\"entryNodeId\":\"read\","
                                + "\"exitNodeIds\":[\"read\"]}"))));
    }

    @Test
    void rejectsToolNotPresentInExecutedSourcePath() throws Exception {
        JsonNode content = candidate("orders.write", "TOOL");

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> provider.applyArtifact(
                        task(), artifact(content)));

        assertFalse(error.getMessage().isBlank());
    }

    @Test
    void rejectsUnsafeNodeTypeBeforeRuntimeWrite() throws Exception {
        JsonNode content = candidate("orders.read", "HTTP_REQUEST");

        assertThrows(IllegalArgumentException.class,
                () -> provider.applyArtifact(task(), artifact(content)));
    }

    @Test
    void rejectsLoopThatCouldAmplifyObservedReadCalls() throws Exception {
        JsonNode content = candidate("orders.read", "LOOP");

        assertThrows(IllegalArgumentException.class,
                () -> provider.applyArtifact(
                        task(),
                        artifact(content)));
    }

    @Test
    void createsDraftThroughRuntimeOwnedIdempotentEndpoint() throws Exception {
        var content = (com.fasterxml.jackson.databind.node.ObjectNode) candidate("orders.read", "TOOL");
        content.put("caller", "untrusted").put("tenantId", "untrusted").put("userId", "untrusted")
                .put("source", "untrusted").put("projectId", 99L).put("projectCode", "untrusted");
        content.withObject("/workflow").put("userId", "untrusted").put("sourceWorkflowVersionId", 99L);
        when(runtimeClient.validateWorkflowRuntime(any())).thenReturn(
                ResponseEntity.ok(Map.of(
                        "valid", true,
                        "errors", List.of(),
                        "warnings", List.of())));
        when(runtimeClient.createTraceWorkflowCandidateDraft(any())).thenReturn(
                ResponseEntity.ok(Map.of("workflow", Map.of(
                        "id", "wf-draft",
                        "keySlug", "candidate-ait123",
                        "name", "候选",
                        "status", "DRAFT"))));
        when(runtimeClient.validateWorkflowAiCoding(
                eq("wf-draft"), any())).thenReturn(
                ResponseEntity.ok(Map.of(
                        "valid", true,
                        "errors", List.of(),
                        "warnings", List.of())));
        when(runtimeClient.getWorkflow("wf-draft")).thenReturn(
                ResponseEntity.ok(Map.of(
                        "id", "wf-draft",
                        "updatedAt", "2026-08-13T12:00:00",
                        "graphSpecJson", content.path("workflow")
                                .path("graphSpec").toString())));

        var result = provider.applyArtifact(task(), artifact(content));

        assertEquals("wf-draft",
                result.domainResult().path("workflowCandidate")
                        .path("workflowId").asText());
        assertEquals("2026-08-13T12:00:00",
                result.domainResult().path("workflowCandidate")
                        .path("workflowUpdatedAt").asText());
        verify(runtimeClient).runOpsDetail("trace-1");
        verify(runtimeClient).createTraceWorkflowCandidateDraft(org.mockito.ArgumentMatchers.argThat(body ->
                "ait_123".equals(body.get("taskId")) && Long.valueOf(7).equals(body.get("projectId"))
                        && "orders".equals(body.get("projectCode")) && "trace-1".equals(body.get("sourceTraceId"))
                        && "wf-source".equals(body.get("sourceWorkflowId"))
                        && Long.valueOf(22).equals(body.get("sourceWorkflowVersionId"))
                        && "v1.0.1".equals(body.get("sourceWorkflowVersion"))
                        && java.util.Collections.disjoint(body.keySet(), List.of("source", "caller", "tenantId", "userId"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"schema", "traceId", "projectCode", "sourceWorkflowId",
            "sourceWorkflowVersionId", "sourceWorkflowVersion"})
    void changedSourceCannotSendAServiceDraftCommand(String field) throws Exception {
        var selected = task();
        var pinned = (com.fasterxml.jackson.databind.node.ObjectNode) selected.targets().get(0).snapshot();
        if (field.equals("sourceWorkflowVersionId")) {
            pinned.put(field, 23L);
        } else {
            pinned.put(field, "changed");
        }
        var content = candidate("orders.read", "TOOL");
        assertThrows(IllegalArgumentException.class, () -> provider.applyArtifact(selected, artifact(content)));
        verify(runtimeClient, org.mockito.Mockito.never()).listWorkflowVersions(any());
        verify(runtimeClient, org.mockito.Mockito.never()).createTraceWorkflowCandidateDraft(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPTY_CREATE", "MISSING_ID", "EMPTY_VALIDATION", "MISSING_VALID", "EMPTY_READBACK",
            "WRONG_READBACK_ID", "MISSING_GRAPH", "MISSING_REVISION"})
    void incompleteRemoteApplicationEvidenceMustRemainRetryable(String fault) throws Exception {
        JsonNode content = candidate("orders.read", "TOOL");
        when(runtimeClient.validateWorkflowRuntime(any())).thenReturn(ResponseEntity.ok(Map.of("valid", true)));
        when(runtimeClient.createTraceWorkflowCandidateDraft(any())).thenReturn(ResponseEntity.ok(
                fault.equals("EMPTY_CREATE") ? null : Map.of("workflow",
                        fault.equals("MISSING_ID") ? Map.of("status", "DRAFT") : Map.of("id", "wf-draft"))));
        when(runtimeClient.validateWorkflowAiCoding(eq("wf-draft"), any())).thenReturn(
                ResponseEntity.ok(fault.equals("EMPTY_VALIDATION") ? null
                        : fault.equals("MISSING_VALID") ? Map.of("errors", List.of()) : Map.of("valid", true)));
        var saved = new LinkedHashMap<String, Object>();
        saved.put("id", fault.equals("WRONG_READBACK_ID") ? "another-workflow" : "wf-draft");
        if (!fault.equals("MISSING_GRAPH")) saved.put("graphSpecJson", content.path("workflow").path("graphSpec").toString());
        if (!fault.equals("MISSING_REVISION")) saved.put("updatedAt", "2026-09-09T10:00:00");
        when(runtimeClient.getWorkflow("wf-draft")).thenReturn(ResponseEntity.ok(fault.equals("EMPTY_READBACK") ? null : saved));
        assertThrows(AiCodingArtifactApplicationUnconfirmedException.class,
                () -> provider.applyArtifact(task(), artifact(content)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void confirmedValidationFailureRemainsADomainRejection(boolean afterCreation) throws Exception {
        JsonNode content = candidate("orders.read", "TOOL");
        when(runtimeClient.validateWorkflowRuntime(any())).thenReturn(ResponseEntity.ok(Map.of("valid", afterCreation)));
        when(runtimeClient.createTraceWorkflowCandidateDraft(any()))
                .thenReturn(ResponseEntity.ok(Map.of("workflow", Map.of("id", "wf-draft"))));
        when(runtimeClient.validateWorkflowAiCoding(eq("wf-draft"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("valid", false)));
        if (afterCreation) {
            assertThrows(IllegalStateException.class,
                    () -> provider.applyArtifact(task(), artifact(content)));
        } else {
            assertFalse(provider.applyArtifact(task(), artifact(content)).applied());
            org.mockito.Mockito.verify(runtimeClient, org.mockito.Mockito.never()).createTraceWorkflowCandidateDraft(any());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"VERSIONS_NULL_RESPONSE", "VERSIONS_EMPTY_BODY", "VERSIONS_OBJECT",
            "PREFLIGHT_MISSING_VALID", "PREFLIGHT_STRING_VALID"})
    void incompletePreconditionsRemainUnconfirmedAndNeverCreateADraft(String fault) throws Exception {
        when(runtimeClient.validateWorkflowRuntime(any())).thenReturn(ResponseEntity.ok(
                fault.equals("PREFLIGHT_MISSING_VALID") ? Map.of("errors", List.of())
                        : fault.equals("PREFLIGHT_STRING_VALID") ? Map.of("valid", "true") : Map.of("valid", true)));
        if (fault.startsWith("VERSIONS_")) {
            when(runtimeClient.listWorkflowVersions("wf-source")).thenReturn(fault.equals("VERSIONS_NULL_RESPONSE")
                    ? null : ResponseEntity.ok(fault.equals("VERSIONS_EMPTY_BODY") ? null : Map.of("message", "unavailable")));
        }
        JsonNode content = candidate("orders.read", "TOOL");
        assertThrows(AiCodingArtifactApplicationUnconfirmedException.class,
                () -> provider.applyArtifact(task(), artifact(content)));
        org.mockito.Mockito.verify(runtimeClient, org.mockito.Mockito.never()).createTraceWorkflowCandidateDraft(any());
    }

    @Test
    void missingNodeEvidenceOrNestedSnapshotCannotAuthorizeTheFullGraph() throws Exception {
        var content = candidate("orders.read", "TOOL");
        for (var path : List.of(List.of(), List.of(Map.of("spanType", "WORKFLOW_NODE", "status", "SUCCESS")))) {
            when(runtimeClient.runOpsDetail("trace-1")).thenReturn(ResponseEntity.ok(Map.of("executionPath", path)));
            assertThrows(IllegalArgumentException.class, () -> provider.applyArtifact(task(), artifact(content)));
        }
        when(runtimeClient.runOpsDetail("trace-1")).thenReturn(ResponseEntity.ok(Map.of("executionPath",
                List.of(Map.of("spanType", "WORKFLOW_NODE", "status", "SUCCESS", "nodeId", "read")))));
        when(runtimeClient.listWorkflowVersions("wf-source")).thenReturn(ResponseEntity.ok(List.of(
                Map.of("id", 22L, "snapshotJson", "{\"graphSpec\":" + content.path("workflow").path("graphSpec") + "}"))));
        assertThrows(IllegalArgumentException.class, () -> provider.applyArtifact(task(), artifact(content)));
        verify(runtimeClient, org.mockito.Mockito.never()).createTraceWorkflowCandidateDraft(any());
    }

    @Test
    void confirmedMissingSourceVersionRemainsADomainRejection() throws Exception {
        when(runtimeClient.listWorkflowVersions("wf-source")).thenReturn(ResponseEntity.ok(List.of()));
        JsonNode content = candidate("orders.read", "TOOL");
        assertThrows(IllegalArgumentException.class,
                () -> provider.applyArtifact(task(), artifact(content)));
        org.mockito.Mockito.verify(runtimeClient, org.mockito.Mockito.never()).createTraceWorkflowCandidateDraft(any());
    }

    @Test
    void replayReadinessIgnoresSuccessFromAnOlderDraftDigest() throws Exception {
        String currentGraph = "{\"nodes\":[],\"edges\":[]}";
        String currentDigest = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                        .digest(currentGraph.getBytes(StandardCharsets.UTF_8)));
        JsonNode applicationResult = objectMapper.readTree("""
                {
                  "workflowCandidate": {
                    "workflowId": "wf-draft",
                    "graphSpecDigest": "%s",
                    "workflowUpdatedAt": "2026-08-13T12:00:00",
                    "validation": {"valid": true}
                  }
                }
                """.formatted(currentDigest));
        when(runtimeClient.getWorkflow("wf-draft")).thenReturn(
                ResponseEntity.ok(Map.of(
                        "id", "wf-draft",
                        "status", "DRAFT",
                        "updatedAt", "2026-08-13T12:00:00",
                        "graphSpecJson", currentGraph)));
        when(runtimeClient.validateWorkflowAiCoding(
                eq("wf-draft"), any())).thenReturn(
                ResponseEntity.ok(Map.of("valid", true)));
        when(runtimeClient.workflowAiCodingRuns("wf-draft", 20, 30))
                .thenReturn(ResponseEntity.ok(Map.of(
                        "workflowId", "wf-draft",
                         "runs", List.of(Map.of(
                                 "traceId", "old-trace",
                                 "startedAt", "2026-08-13T12:01:00",
                                 "status", "COMPLETED")))));
        when(runtimeClient.workflowAiCodingRunDetail(
                "wf-draft", "old-trace"))
                .thenReturn(ResponseEntity.ok(Map.of(
                        "detail", Map.of(
                                "snapshot", Map.of(
                                        "snapshot", Map.of(
                                                "graphSpecDigest",
                                                "old-digest"))))));

        var readiness = provider.readiness(
                task(), applicationResult);

        assertEquals("PENDING", readiness.stream()
                .filter(item -> "CANDIDATE_REPLAY".equals(item.key()))
                .findFirst()
                .orElseThrow()
                .status());
    }

    @Test
    void readinessBlocksWhenWorkflowRevisionChangesWithoutGraphChange()
            throws Exception {
        String currentGraph = "{\"nodes\":[],\"edges\":[]}";
        String currentDigest = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                        .digest(currentGraph.getBytes(StandardCharsets.UTF_8)));
        JsonNode applicationResult = objectMapper.readTree("""
                {
                  "workflowCandidate": {
                    "workflowId": "wf-draft",
                    "graphSpecDigest": "%s",
                    "workflowUpdatedAt": "2026-08-13T12:00:00"
                  }
                }
                """.formatted(currentDigest));
        when(runtimeClient.getWorkflow("wf-draft")).thenReturn(
                ResponseEntity.ok(Map.of(
                        "id", "wf-draft",
                        "status", "DRAFT",
                        "updatedAt", "2026-08-13T12:05:00",
                        "graphSpecJson", currentGraph)));
        when(runtimeClient.workflowAiCodingRuns("wf-draft", 20, 30))
                .thenReturn(ResponseEntity.ok(Map.of(
                        "workflowId", "wf-draft",
                        "runs", List.of())));

        var readiness = provider.readiness(
                task(), applicationResult);

        assertEquals("BLOCKED", readiness.stream()
                .filter(item -> "DRAFT_CREATED".equals(item.key()))
                .findFirst()
                .orElseThrow()
                .status());
    }

    private TaskDescriptor task() {
        var snapshot = objectMapper.createObjectNode()
                .put("schema", TraceWorkflowCandidateEligibility.ELIGIBILITY_SCHEMA)
                .put("traceId", "trace-1").put("projectCode", "orders")
                .put("sourceWorkflowId", "wf-source").put("sourceWorkflowVersionId", 22L)
                .put("sourceWorkflowVersion", "v1.0.1");
        snapshot.putObject("eligibilityFacts");
        return new TaskDescriptor(
                "ait_123", 7L, "orders", "RUNOPS_TRACE_TO_WORKFLOW",
                TraceWorkflowCandidateTaskProvider.TASK_KIND, "v1", "CODEX",
                "候选", "候选", "READ_WRITE", "RUNNING", objectMapper.createObjectNode(),
                List.of(new TaskTargetView(
                        null, "RUNTIME_RUN", "trace-1", "PRIMARY",
                        "READ_WRITE", snapshot)),
                null, null);
    }

    private ArtifactEnvelope artifact(JsonNode content) {
        return new ArtifactEnvelope(
                "reachai.ai-coding.artifact.v1",
                "event-1",
                "candidate-v1",
                new ArtifactContractRef(
                        TraceWorkflowCandidateTaskProvider.CONTRACT_KEY,
                        TraceWorkflowCandidateTaskProvider.CONTRACT_VERSION),
                content);
    }

    private JsonNode candidate(String qualifiedName, String type) throws Exception {
        String node = "TOOL".equals(type)
                ? "{\"id\":\"read\",\"type\":\"TOOL\",\"ref\":{\"qualifiedName\":\""
                + qualifiedName + "\"}}"
                : "{\"id\":\"request\",\"type\":\"" + type
                + "\",\"config\":{\"url\":\"https://example.invalid\"}}";
        return objectMapper.readTree("""
                {
                  "sourceTraceId":"trace-1",
                  "summary":"候选",
                  "workflow":{
                    "name":"候选",
                    "keySlug":"candidate",
                    "workflowKind":"GENERAL",
                    "graphSpec":{
                      "nodes":[%s],
                      "edges":[],
                      "entryNodeId":"read",
                      "exitNodeIds":["read"]
                    }
                  },
                  "acceptanceCriteria":["成功"],
                  "remainingQuestions":[]
                }
                """.formatted(node));
    }
}

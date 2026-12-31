package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient.SopSample;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ControlSopEvolutionControllerTest {
    private static final String GRAPH = """
            {"schemaVersion":2,"entryNodeId":"fetch","exitNodeIds":["answer"],"nodes":[
              {"id":"fetch","type":"TOOL","config":{"sopRequirement":"FIXED"}},
              {"id":"guide","type":"TEMPLATE","name":"使用说明","config":{"sopRequirement":"RECOMMENDED","template":"private"}},
              {"id":"top","type":"LIST_OPERATOR","config":{"source":"{{nodeOutput.fetch.items}}",
                  "operations":[{"type":"limit","count":1}]}},
              {"id":"answer","type":"ANSWER","config":{"template":"{{nodeOutput.top.items}}"}}],
             "edges":[{"from":"fetch","to":"guide"},{"from":"guide","to":"top","condition":"always"},{"from":"top","to":"answer","condition":"success"}]}
            """;
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final RuntimeManagementAccess access = mock(RuntimeManagementAccess.class);
    private final WorkflowSandboxBindingGuard guard = mock(WorkflowSandboxBindingGuard.class);
    private final ObjectMapper json = new ObjectMapper();
    private final SopCauseAnalysis analysis = mock(SopCauseAnalysis.class);
    private final ControlSopEvolutionController controller = new ControlSopEvolutionController(runtime, access, guard, json, analysis);
    private final Map<String,Object> copy = new HashMap<>();
    private final List<SopSample> samples = List.of(new SopSample("first", 1, "COMPLETED", 70, 10, true, null),
            new SopSample("second", 1, "FAILED", 10, 8, false, null));

    @BeforeEach void setUp() {
        copy.putAll(Map.of("workflowId", "wf", "projectCode", "demo", "revision", "rev",
                "definitionAuthority", "USER", "activeVersion", Map.of("id", 1),
                "hasUnpublishedChanges", false, "graphSpecJson", GRAPH, "canvasJson", "{}"));
        when(runtime.getAgent("agent")).thenReturn(ResponseEntity.ok(Map.of("id", "agent", "projectCode", "demo")));
        when(runtime.workflowWorkingCopy("wf")).thenReturn(ResponseEntity.ok(copy));
        when(runtime.listWorkflowAgentReferences("wf")).thenReturn(ResponseEntity.ok(Map.of("workflowId", "wf", "agents", List.of())));
        when(runtime.sopSamples(eq("demo"), anyMap())).thenReturn(samples);
        when(runtime.validateWorkflowRuntime(anyMap())).thenReturn(ResponseEntity.ok(Map.of("valid", true)));
        when(guard.guardConsoleWorkflowPayload(any(), anyMap(), eq("demo"), eq("wf"))).thenAnswer(i -> i.getArgument(1));
    }

    private ControlSopEvolutionController.Selection select(String proposal) {
        return new ControlSopEvolutionController.Selection("demo", "agent", "wf", 1, "lookup", "guide", "SKIP",
                30, "rev", proposal, proposal == null ? null : BooleanNode.TRUE);
    }

    @Test void previewAndExplicitConfirmationOnlyWriteTheVerifiedDraft() throws Exception {
        when(runtime.sopSamples(eq("demo"), anyMap())).thenReturn(List.of(samples.get(0), samples.get(1),
                new SopSample("third", 1, "COMPLETED", 10, 10, true, null),
                new SopSample("fourth", 1, "COMPLETED", 10, 10, true, null)));
        var preview = controller.preview(select(null));
        assertTrue(preview.canApply());
        assertEquals("IMPROVED", preview.historicalCases().get(0).outcome());
        assertEquals("REVIEW", preview.historicalCases().get(1).outcome());
        assertFalse(json.writeValueAsString(preview).contains("private"));
        verify(runtime, never()).saveReviewedSopDraft(any());
        when(runtime.saveReviewedSopDraft(anyMap())).thenAnswer(invocation -> {
            Map<String,Object> request = invocation.getArgument(0);
            assertEquals(preview.proposalId(), request.get("evidenceId"));
            @SuppressWarnings("unchecked") Map<String,Object> draft = (Map<String,Object>) request.get("draft");
            assertEquals("rev", draft.get("baseRevision"));
            assertEquals("{}", draft.get("canvasJson"));
            var graph = json.readTree((String)draft.get("graphSpecJson"));
            assertEquals(3, graph.path("nodes").size());
            assertEquals("top", graph.path("edges").get(0).path("to").textValue());
            assertEquals("FIXED", graph.at("/nodes/0/config/sopRequirement").textValue());
            return ResponseEntity.ok(Map.of("workflowId", "wf", "projectCode", "demo", "revision", "new",
                    "hasUnpublishedChanges", true));
        });
        var result = controller.apply(select(preview.proposalId()));
        assertEquals(Map.of("workflowId", "wf", "revision", "new", "evidenceId", preview.proposalId()), result.getBody());
        verify(access).requireProject(PlatformPermissions.WORKFLOW_WRITE, null, "demo");
        verify(runtime).saveReviewedSopDraft(anyMap());
    }

    @Test void noConfirmationAndChangedEvidenceCannotMutate() {
        when(runtime.sopSamples(eq("demo"), anyMap())).thenReturn(List.of(samples.get(0), samples.get(1),
                new SopSample("third", 1, "COMPLETED", 10, 10, true, null),
                new SopSample("fourth", 1, "COMPLETED", 10, 10, true, null)));
        assertThrows(ResponseStatusException.class, () -> controller.apply(select(null)));
        var preview = controller.preview(select(null));
        when(runtime.sopSamples(eq("demo"), anyMap())).thenReturn(List.of(samples.get(0)));
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> controller.apply(select(preview.proposalId()))).getStatusCode());
        copy.put("revision", "edited");
        assertThrows(ResponseStatusException.class, () -> controller.apply(select(preview.proposalId())));
        verify(runtime, never()).saveReviewedSopDraft(any());
    }

    @Test void blockedOnProtectedPathReferenceVersionOrUnpublishedChanges() {
        for (var graph : List.of(GRAPH.replace("LIST_OPERATOR", "HUMAN_APPROVAL"),
                GRAPH.replace("\"always\"", "\"UNCONDITIONAL\""),
                GRAPH.replace("\"source\":", "\"listConfig\":{},\"source\":"),
                GRAPH.replace("\"template\":\"{{nodeOutput.top", "\"answerConfig\":{},\"template\":\"{{nodeOutput.top"),
                GRAPH.replace("RECOMMENDED", "REQUIRED"), GRAPH.replace("nodeOutput.fetch", "nodeOutput.guide"),
                GRAPH.replace("LIST_OPERATOR", "HTTP_REQUEST"))) {
            copy.put("graphSpecJson", graph);
            assertFalse(controller.preview(select(null)).canApply());
        }
        copy.put("graphSpecJson", GRAPH);
        copy.put("hasUnpublishedChanges", true);
        assertFalse(controller.preview(select(null)).canApply());
        copy.put("hasUnpublishedChanges", false);
        copy.put("activeVersion", Map.of("id", 2));
        assertFalse(controller.preview(select(null)).canApply());
        var effects = controller.effects(select(null));
        assertEquals(50.0, effects.baseline().changeRate());
        assertEquals(40L, effects.baseline().avgLatencyMs());
        assertNull(effects.current().successRate());
        assertFalse(effects.sufficient());
        verify(runtime, never()).validateWorkflowRuntime(any());
    }

    @Test void wrongOwnerAndMissingGrantStopBeforeEvidenceRead() {
        copy.put("projectCode", "foreign");
        assertThrows(ResponseStatusException.class, () -> controller.preview(select(null)));
        when(access.requireProject(PlatformPermissions.WORKFLOW_WRITE, null, "demo"))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> controller.apply(select("obsolete"))).getStatusCode());
        verify(runtime, never()).sopSamples(any(), any());
    }

    @Test void onlyBoundedAndObservedSuccessfulListCountsAreApplied() throws Exception {
        assertFalse(SopDraftOptimizer.propose(json.readTree(GRAPH), "top", "ADJUST", samples).allowed());
        var candidate = SopDraftOptimizer.propose(json.readTree(GRAPH), "top", "ADJUST", List.of(
                new SopSample("m", 1, "COMPLETED", 10, 8, true, 3),
                new SopSample("n", 1, "COMPLETED", 10, 8, true, 3),
                new SopSample("x", 1, "COMPLETED", 10, 8, true, 3),
                new SopSample("y", 1, "FAILED", 10, 8, true, 4)));
        assertTrue(candidate.allowed());
        var sparse = new java.util.ArrayList<>(java.util.Collections.nCopies(99, samples.get(1)));
        sparse.add(new SopSample("only", 1, "COMPLETED", 1, 1, true, 5));
        assertFalse(SopDraftOptimizer.propose(json.readTree(GRAPH), "top", "ADJUST", sparse).allowed());
        assertFalse(SopDraftOptimizer.propose(json.readTree(GRAPH), "guide", "SKIP", sparse).allowed());
        assertEquals(3, json.readTree(candidate.graph()).at("/nodes/2/config/operations/0/count").intValue());
    }

    @Test void analysisUsesOnlyActiveAuthorizedModelAndEnumeratedAdvice() {
        var catalog = mock(ControlModelCatalogClient.class);
        var chat = mock(ControlModelChatClient.class);
        var resources = mock(ResourceAccessService.class);
        var service = new SopCauseAnalysis(runtime, catalog, resources, chat);
        var controller = new ControlSopEvolutionController(runtime, access, guard, json, service);
        when(runtime.getAgent("agent")).thenReturn(ResponseEntity.ok(Map.of("id", "agent", "projectCode", "demo",
                "activeConfigVersionId", 9, "enabled", true)));
        when(runtime.agentVersion("agent", 9L)).thenReturn(ResponseEntity.ok(Map.of("agentId", "agent", "id", 9,
                "status", "ACTIVE", "modelInstanceId", "m", "systemPrompt", "private")));
        when(catalog.get("m")).thenReturn(ResponseEntity.ok(Map.of("data", Map.of("id", "m", "projectCode", "demo"))));
        when(chat.chatForProject(any())).thenAnswer(invocation -> {
            ControlModelChatClient.ProjectChatRequest request = invocation.getArgument(0);
            assertEquals("demo", request.projectCode());
            assertEquals("m", request.modelInstanceId());
            assertNull(request.tools());
            assertFalse(request.messages().toString().contains("private"));
            assertFalse(request.messages().toString().contains("first"));
            return ApiResult.ok(new ControlModelChatClient.ProjectChatResponse("MIXED", null, null, null, null, null, "stop"));
        });
        assertEquals("MODEL", controller.analyze(select(null)).source());
        verify(access).requireProject(PlatformPermissions.MODEL_READ, null, "demo");
        doReturn(ApiResult.ok(new ControlModelChatClient.ProjectChatResponse("free text", null, null, null, null, null,
                "stop"))).when(chat).chatForProject(any());
        assertEquals("RULES", controller.analyze(select(null)).source());
        when(catalog.get("m")).thenReturn(ResponseEntity.ok(Map.of("data", Map.of("id", "m", "projectCode", "foreign"))));
        assertEquals("RULES", controller.analyze(select(null)).source());
        when(catalog.get("m")).thenReturn(ResponseEntity.ok(Map.of("data", Map.of("id", "m"))));
        assertTrue(controller.analyze(select(null)).advice().contains("模型授权"));
        verify(chat, times(2)).chatForProject(any());
        verify(runtime, never()).saveReviewedSopDraft(any());
    }
}

package com.enterprise.ai.runtime.eval;

import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.workflow.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeEvalWorkflowReviewTest {
    @Test void genericSuccessAndWeakJudgesAreNotBusinessEvidence() {
        var strict = List.<Map<String,Object>>of(Map.of("type","DETERMINISTIC_ASSERTIONS","required",true));
        var answer = Map.<String,Object>of("answerEquals","A4 纸可用库存 2 箱");
        assertDoesNotThrow(() -> RuntimeEvalWorkflowReview.requireBusinessAssertions(List.of(answer,
                Map.of("success",false,"code","NO_ACCESS")), strict));
        assertDoesNotThrow(() -> RuntimeEvalWorkflowReview.requireBusinessAssertions(List.of(
                Map.of("metadataEquals", Map.of("structuredOutput", Map.of("quantity", 0)))), strict));
        assertThrows(IllegalArgumentException.class, () -> RuntimeEvalWorkflowReview.requireBusinessAssertions(
                List.of(Map.of("success",false,"code","NO_ACCESS")), strict));
        for (var unsupported : List.<Map<String,Object>>of(Map.of("success",true),
                Map.of("answerContains",List.of("库存")), Map.of("answerEquals"," "),
                Map.of("metadataEquals",Map.of("status","COMPLETED")), Map.of("usedBusinessData",true),
                Map.of("metadataEquals",Map.of("interactionPending",false)),
                Map.of("metadataEquals",Map.of("structuredOutput",Map.of())),
                Map.of("success","false","answerEquals","错误"), Map.of("success",false,"answerEquals","错误"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> RuntimeEvalWorkflowReview.requireBusinessAssertions(List.of(answer, unsupported), strict));
        }
        assertThrows(IllegalArgumentException.class, () -> RuntimeEvalWorkflowReview.requireBusinessAssertions(
                List.of(answer), List.of(Map.of("type","DETERMINISTIC_ASSERTIONS","required",false))));
    }

    @Test void aNewerPendingExperimentOrUnrelatedBaselineCannotAuthorizeRelease() {
        var run = new RuntimeEvalExperimentEntity();
        run.setStatus("COMPLETED");
        run.setGateStatus("PASSED");
        run.setTaskCount(8);
        run.setCompletedTaskCount(8);
        var config = Map.<String,Object>of("reviewBaseline",12);
        assertTrue(RuntimeEvalWorkflowReview.result(run,config,12).passed());
        assertFalse(RuntimeEvalWorkflowReview.result(run,config,0).passed());
        run.setStatus("RUNNING");
        assertFalse(RuntimeEvalWorkflowReview.result(run,config,12).passed());
        run.setStatus("COMPLETED");
        run.setCompletedTaskCount(7);
        assertFalse(RuntimeEvalWorkflowReview.result(run,config,12).passed());
    }

    private RuntimeWorkflowDefinitionView view(RuntimeWorkflowDefinitionEntity entity) {
        return RuntimeWorkflowDefinitionView.builder().id(entity.getId()).projectId(entity.getProjectId())
                .projectCode(entity.getProjectCode()).graphSpecJson(entity.getGraphSpecJson())
                .updatedAt(entity.getUpdatedAt()).build();
    }

    @Test void publishedReceiptSurvivesManualEditsButDoesNotBlockFutureIndependentWork() throws Exception {
        try (var db = new RuntimeQueryTestDatabase(List.of("runtime_workflow_draft_submission",
                "runtime_workflow_release_event","runtime_eval_experiment"), RuntimeWorkflowDraftSubmissionMapper.class,
                RuntimeWorkflowReleaseEventMapper.class, RuntimeEvalExperimentMapper.class)) {
            var releases = db.mapper(RuntimeWorkflowReleaseEventMapper.class);
            var experiments = db.mapper(RuntimeEvalExperimentMapper.class);
            var json = new RuntimeEvalJsonSupport(new ObjectMapper());
            var gate = new RuntimeWorkflowImprovementReview(db.mapper(RuntimeWorkflowDraftSubmissionMapper.class),
                    releases, new RuntimeEvalWorkflowReview(experiments, json, org.mockito.Mockito.mock(RuntimeWorkflowEvalTargetQuery.class),
                    org.mockito.Mockito.mock(RuntimeEvalExperimentVariantMapper.class),
                    org.mockito.Mockito.mock(RuntimeEvalExperimentItemMapper.class)));
            var revision = LocalDateTime.parse("2026-12-25T12:34:56.123456");
            var wf = new RuntimeWorkflowDefinitionEntity();
            wf.setId("wf-review"); wf.setProjectId(4L); wf.setProjectCode("erp");
            wf.setUpdatedAt(revision); wf.setGraphSpecJson("{}");
            assertDoesNotThrow(() -> gate.requireEvaluated(wf, "{}", () -> null));
            gate.recordNew(view(wf),"agent");
            assertThrows(IllegalArgumentException.class, () -> gate.requireEvaluated(wf, "{}", () -> null));
            var run = new RuntimeEvalExperimentEntity();
            run.setTenantId("default"); run.setProjectCode("erp"); run.setName("test");
            run.setTargetType("WORKFLOW"); run.setTargetId("wf-review"); run.setDatasetVersionId(1L);
            run.setEvaluatorSuiteVersionId(1L); run.setRepeatCount(1); run.setVariantCount(1);
            run.setTaskCount(1); run.setCompletedTaskCount(1); run.setFailedTaskCount(0);
            run.setStatus("COMPLETED"); run.setGateStatus("PASSED"); run.setSummaryJson("{}");
            run.setGateConfigJson(json.canonicalJson(Map.of("workflowDraftRevision",revision.toString(),"reviewBaseline",0,
                    "reviewGraphDigest",RuntimeEvalRehearsalPlan.digest(json, Map.of(), Map.of()))));
            run.setCreatedAt(revision); run.setUpdatedAt(revision);
            experiments.insert(run);
            assertDoesNotThrow(() -> gate.requireEvaluated(wf, "{}", () -> null));
            var gateConfig = run.getGateConfigJson();
            var incomplete = json.readMap(gateConfig);
            incomplete.put("reviewGraphDigest", json.sha256("{}"));
            run.setGateConfigJson(json.canonicalJson(incomplete));
            experiments.updateById(run);
            assertThrows(IllegalArgumentException.class, () -> gate.requireEvaluated(wf, "{}", () -> null));
            run.setGateConfigJson(gateConfig);
            experiments.updateById(run);
            assertThrows(IllegalArgumentException.class,
                    () -> gate.requireEvaluated(wf, "{\"contract\":\"updated\"}", () -> null));
            var active = new RuntimeWorkflowVersionEntity();
            active.setId(99L);
            assertThrows(IllegalArgumentException.class, () -> gate.requireEvaluated(wf, "{}", () -> active));
            wf.setUpdatedAt(revision.plusSeconds(5));
            assertTrue(gate.pending(view(wf)).edited());
            assertThrows(IllegalArgumentException.class, () -> gate.requireEvaluated(wf, "{}", () -> null));
            var event = new RuntimeWorkflowReleaseEventEntity();
            event.setWorkflowId(wf.getId()); event.setBaseRevision(revision.minusSeconds(5).toString());
            event.setAction("PUBLISH"); event.setTargetVersionId(2L); event.setActor("reviewer"); event.setOccurredAt(revision);
            releases.insert(event);
            assertThrows(IllegalArgumentException.class, () -> gate.requireEvaluated(wf, "{}", () -> null));
            event.setId(null); event.setBaseRevision(revision.toString()); event.setTargetVersionId(3L);
            releases.insert(event);
            assertNull(gate.pending(view(wf)));
        }
    }
}

package com.enterprise.ai.runtime.eval;

import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentIdentityQuery;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowEvalTargetQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowPublishedVersionView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real snapshot, experiment SQL, deterministic scoring and release check. Only the executor result is simulated. */
class RuntimeEvalImprovementPipelineTest {
    @ParameterizedTest
    @ValueSource(longs = {0, 42})
    void pinsExactGraphAndRejectsNewerIncorrectBusinessAnswer(long baseline) throws Exception {
        try (var db = new RuntimeQueryTestDatabase(List.of("runtime_eval_target_snapshot",
                "runtime_eval_experiment", "runtime_eval_experiment_variant", "runtime_eval_experiment_item",
                "runtime_eval_score", "runtime_eval_task"), RuntimeEvalTargetSnapshotMapper.class,
                RuntimeEvalExperimentMapper.class, RuntimeEvalExperimentVariantMapper.class,
                RuntimeEvalExperimentItemMapper.class, RuntimeEvalScoreMapper.class, RuntimeEvalTaskMapper.class)) {
            var mapper = new ObjectMapper();
            var json = new RuntimeEvalJsonSupport(mapper);
            var experiments = db.mapper(RuntimeEvalExperimentMapper.class);
            var snapshots = new RuntimeEvalTargetSnapshotService(mock(RuntimeAgentExecutionContextResolver.class),
                    db.mapper(RuntimeEvalTargetSnapshotMapper.class), mapper);
            var query = mock(RuntimeWorkflowEvalTargetQuery.class);
            snapshots.setWorkflowEvalTargetQuery(query);
            var workflow = RuntimeWorkflowExecutionView.builder().id("wf").projectId(1L).projectCode("erp")
                    .name("库存").graphSpecJson("{\"nodes\":[]}").revision("r1").build();
            String pinned = "{\"nodes\":[{\"id\":\"answer\",\"type\":\"ANSWER\"}]}";
            when(query.findWorkflow("wf")).thenReturn(Optional.of(workflow));
            when(query.pinDraft("wf", "r1")).thenReturn(pinned);
            when(query.findVersion(42L)).thenReturn(Optional.of(RuntimeWorkflowPublishedVersionView.builder()
                    .workflowId("wf").id(42L).version("v1").status("ACTIVE")
                    .snapshotJson("{\"id\":\"wf\",\"projectId\":1,\"projectCode\":\"erp\",\"defaultModelInstanceId\":\"published\"}")
                    .graphSpecSnapshotJson(pinned)
                    .build()));

            var datasets = mock(RuntimeEvalDatasetService.class);
            var datasetMapper = mock(RuntimeEvalDatasetMapper.class);
            var version = new RuntimeEvalDatasetVersionEntity();
            version.setId(10L);
            version.setDatasetId(1L);
            version.setStatus("PUBLISHED");
            when(datasets.requiredVersion(10L)).thenReturn(version);
            var dataset = new RuntimeEvalDatasetEntity();
            dataset.setId(1L);
            dataset.setTenantId("default");
            dataset.setProjectCode("erp");
            dataset.setName("库存");
            dataset.setTargetType("WORKFLOW");
            dataset.setTargetId("wf");
            when(datasetMapper.selectById(1L)).thenReturn(dataset);
            var item = new RuntimeEvalDatasetItemEntity();
            item.setId(1L);
            var expected = Map.<String,Object>of("answerEquals", "2 箱");
            item.setExpectedJson(json.canonicalJson(expected));
            when(datasets.enabledItems(10L)).thenReturn(List.of(item));
            var suites = mock(RuntimeEvalEvaluatorSuiteService.class);
            var suite = new RuntimeEvalEvaluatorSuiteVersionEntity();
            var config = Map.<String,Object>of("evaluators", List.of(
                    Map.of("key","check","type","DETERMINISTIC_ASSERTIONS","required",true)));
            suite.setId(3L);
            suite.setConfigJson(json.canonicalJson(config));
            when(suites.resolve(null, "default", "reviewer")).thenReturn(suite);
            var service = new RuntimeEvalExperimentService(experiments,
                    db.mapper(RuntimeEvalExperimentVariantMapper.class), db.mapper(RuntimeEvalExperimentItemMapper.class),
                    db.mapper(RuntimeEvalScoreMapper.class), db.mapper(RuntimeEvalTaskMapper.class),
                    datasets, datasetMapper, suites, snapshots, mock(RuntimeAgentIdentityQuery.class), json);
            var review = new RuntimeEvalWorkflowReview(experiments, json, query,
                    db.mapper(RuntimeEvalExperimentVariantMapper.class), db.mapper(RuntimeEvalExperimentItemMapper.class));
            var judge = new RuntimeEvalDeterministicJudge(json);
            var request = new LinkedHashMap<String,Object>(Map.of(
                    "targetType","WORKFLOW", "targetId","wf", "projectCode","erp", "createdBy","reviewer",
                    "datasetVersionId",10L, "workflowDraftRevision","r1", "singleVariant",baseline == 0,
                    "baselineWorkflowVersionId",baseline, "candidateWorkflowVersionId",0L));
            for (String answer : List.of("2 箱", "20 箱")) {
                request.put("idempotencyKey", "inventory-" + answer);
                var created = service.create(request);
                long id = created.experiment().id();
                assertEquals(id, service.create(request).experiment().id());
                var conflict = new LinkedHashMap<>(request);
                conflict.put("targetId", "another-workflow");
                assertThrows(IllegalArgumentException.class, () -> service.create(conflict));
                assertFalse(review.latest("erp", "wf", "r1", baseline, pinned, false).passed());
                var result = judge.evaluate(Map.of("success",true,"answer",answer), expected, config, 30, Map.of());
                db.jdbc().update("""
                        UPDATE runtime_eval_experiment_item SET status='COMPLETED', runtime_success=1,
                            assertion_passed=?, score=?, elapsed_ms=30 WHERE experiment_id=?
                        """, result.passed(), result.score(), id);
                db.jdbc().update("UPDATE runtime_eval_task SET status='COMPLETED' WHERE experiment_id=?", id);
                service.refreshAndFinalize(id);
                var check = review.latest("erp", "wf", "r1", baseline, pinned, false);
                assertEquals(id, check.experimentId());
                assertEquals(answer.equals("2 箱"), check.passed(), check.message());
                assertFalse(review.latest("erp", "wf", "r2", baseline, pinned, false).passed());
                assertFalse(review.latest("erp", "wf", "r1", baseline, "{}", false).passed());
            }
        }
    }
}

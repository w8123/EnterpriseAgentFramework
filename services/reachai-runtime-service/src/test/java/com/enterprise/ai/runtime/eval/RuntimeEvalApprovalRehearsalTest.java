package com.enterprise.ai.runtime.eval;

import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentIdentityQuery;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsQueryService;
import com.enterprise.ai.runtime.supervisor.RuntimeAgentExecutionService;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.workflow.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** H2-backed dataset, leased worker, real graph, scoring and publication evidence. No business connector. */
class RuntimeEvalApprovalRehearsalTest {
    private static final String GRAPH = """
        {"schemaVersion":2,"entryNodeId":"start","exitNodeIds":["ok","cancel"],"nodes":[
          {"id":"start","type":"USER_INPUT","config":{"fields":[
            {"name":"orderId","type":"string","source":"input.orderId","required":true},
            {"name":"urgent","type":"boolean","source":"input.urgent","required":true}]}},
          {"id":"review","type":"HUMAN_APPROVAL","config":{"approverMode":"RUNNER"}},
          {"id":"submit","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"erp:submit","projectCode":"erp"},
           "config":{"inputMapping":{"orderId":"params.orderId","urgent":"params.urgent"}}},
          {"id":"ok","type":"ANSWER","config":{"template":"回执 {{ nodeOutput.submit.receipt }}"}},
          {"id":"cancel","type":"ANSWER","config":{"template":"已取消"}}
        ],"edges":[
          {"from":"start","to":"review","condition":"always"},
          {"from":"review","to":"submit","condition":"approved"},
          {"from":"review","to":"cancel","condition":"rejected"},
          {"from":"submit","to":"ok","condition":"always"}
        ]}
        """;
    private static final String REVISION = "2026-12-26T09:01";
    private static final String SECRET = "synthetic-order-id-0001";

    @ParameterizedTest
    @ValueSource(longs = {0, 42})
    void reviewRequiresAllScenariosExactArgumentsAndMatchingReceipts(long baseline) throws Exception {
        try (var db = new RuntimeQueryTestDatabase(List.of("runtime_eval_target_snapshot", "runtime_eval_dataset",
                "runtime_eval_dataset_version", "runtime_eval_dataset_item", "runtime_eval_evaluator_suite_version",
                "runtime_eval_experiment", "runtime_eval_experiment_variant", "runtime_eval_experiment_item",
                "runtime_eval_score", "runtime_eval_task", "runtime_workflow_version", "runtime_workflow_release_event",
                "runtime_workflow_draft_submission"), RuntimeWorkflowVersionMapper.class, RuntimeWorkflowReleaseEventMapper.class,
                RuntimeWorkflowDraftSubmissionMapper.class, RuntimeEvalTargetSnapshotMapper.class,
                RuntimeEvalDatasetMapper.class, RuntimeEvalDatasetVersionMapper.class, RuntimeEvalDatasetItemMapper.class,
                RuntimeEvalEvaluatorSuiteVersionMapper.class, RuntimeEvalExperimentMapper.class,
                RuntimeEvalExperimentVariantMapper.class, RuntimeEvalExperimentItemMapper.class,
                RuntimeEvalScoreMapper.class, RuntimeEvalTaskMapper.class)) {
            var mapper = new ObjectMapper().findAndRegisterModules();
            var json = new RuntimeEvalJsonSupport(mapper);
            var workflow = new RuntimeWorkflowDefinitionEntity();
            workflow.setId("wf");
            workflow.setProjectId(7L);
            workflow.setProjectCode("erp");
            workflow.setName("提交订单");
            workflow.setUpdatedAt(LocalDateTime.parse(REVISION));
            workflow.setGraphSpecJson(GRAPH);
            var definitions = mock(RuntimeWorkflowDefinitionMapper.class);
            when(definitions.selectById("wf")).thenReturn(workflow);
            var catalog = mock(RuntimeCapabilityCatalogClient.class);
            when(catalog.getToolDefinition("erp:submit")).thenReturn(Map.ofEntries(
                    Map.entry("name","submit"), Map.entry("qualifiedName","erp:submit"), Map.entry("sideEffect","WRITE"),
                    Map.entry("enabled",true), Map.entry("sourceAvailability","READY"), Map.entry("projectId",7L),
                    Map.entry("projectCode","erp"), Map.entry("assetType","BUSINESS_METHOD"), Map.entry("assetId",1L),
                    Map.entry("acceptedRevisionId",2L), Map.entry("contractHash","a".repeat(64)),
                    Map.entry("businessContractHash","b".repeat(64)), Map.entry("bindingHash","c".repeat(64)),
                    Map.entry("executionRevision","d".repeat(64))));
            var pins = new RuntimeCapabilityContractPins(catalog, mapper, org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowHttpApiService.class));
            var versions = db.mapper(RuntimeWorkflowVersionMapper.class);
            var published = new RuntimeWorkflowVersionEntity();
            String graph = pins.pin(GRAPH, workflow);
            published.setId(42L);
            published.setStatus("ACTIVE");
            published.setWorkflowId("wf");
            published.setVersion("v1");
            published.setGraphSpecSnapshotJson(graph);
            published.setSnapshotJson("""
                    {"id":"wf","workflowKind":"GENERAL","projectId":7,"projectCode":"erp","defaultModelInstanceId":null}
                    """);
            if (baseline > 0) versions.insert(published);
            var query = new RuntimeWorkflowEvalTargetReader(definitions, versions, pins);
            var identities = mock(RuntimeAgentIdentityQuery.class);
            var datasets = new RuntimeEvalDatasetService(db.mapper(RuntimeEvalDatasetMapper.class),
                    db.mapper(RuntimeEvalDatasetVersionMapper.class), db.mapper(RuntimeEvalDatasetItemMapper.class),
                    identities, mock(RuntimeRunOpsQueryService.class), json);
            datasets.setWorkflowEvalTargetQuery(query);
            var snapshots = new RuntimeEvalTargetSnapshotService(mock(RuntimeAgentExecutionContextResolver.class),
                    db.mapper(RuntimeEvalTargetSnapshotMapper.class), mapper);
            snapshots.setWorkflowEvalTargetQuery(query);
            var suites = db.mapper(RuntimeEvalEvaluatorSuiteVersionMapper.class);
            var experiments = db.mapper(RuntimeEvalExperimentMapper.class);
            var variants = db.mapper(RuntimeEvalExperimentVariantMapper.class);
            var items = db.mapper(RuntimeEvalExperimentItemMapper.class);
            var tasks = db.mapper(RuntimeEvalTaskMapper.class);
            var scores = db.mapper(RuntimeEvalScoreMapper.class);
            var service = new RuntimeEvalExperimentService(experiments, variants, items, scores, tasks, datasets,
                    db.mapper(RuntimeEvalDatasetMapper.class), new RuntimeEvalEvaluatorSuiteService(suites,json),
                    snapshots, identities, json);
            var external = mock(RuntimeCapabilityCatalogClient.class);
            var model = mock(RuntimeModelServiceClient.class);
            var control = mock(RuntimeControlCatalogClient.class);
            var agent = mock(RuntimeAgentExecutionService.class);
            var worker = new RuntimeEvalTaskWorker(tasks, experiments, variants, items, suites, datasets, snapshots,
                    agent, new RuntimeEvalDeterministicJudge(json),
                    new RuntimeEvalResultPersistenceService(items, variants, scores, tasks, json), service, json);
            worker.setGraphSpecExecutor(new RuntimeGraphSpecExecutor(mapper, model, external, control, null, null, null));
            var review = new RuntimeEvalWorkflowReview(experiments, json, query,
                    db.mapper(RuntimeEvalExperimentVariantMapper.class), db.mapper(RuntimeEvalExperimentItemMapper.class));
            var events = db.mapper(RuntimeWorkflowReleaseEventMapper.class);
            var gate = new RuntimeWorkflowImprovementReview(db.mapper(RuntimeWorkflowDraftSubmissionMapper.class), events, review);
            var draft = RuntimeWorkflowDefinitionView.builder().id("wf").projectId(7L).projectCode("erp")
                    .updatedAt(workflow.getUpdatedAt()).graphSpecJson(GRAPH).build();
            if (baseline == 0) {
                gate.recordNew(draft, "agent");
            } else {
                var state = mock(RuntimeWorkflowStudioService.WorkflowWorkingCopyState.class);
                when(state.activeVersion()).thenReturn(new RuntimeWorkflowStudioService.ActiveVersionSummary(
                        baseline, "v1", "ACTIVE", "user", LocalDateTime.now(), null));
                when(state.workflowId()).thenReturn(draft.getId());
                when(state.projectId()).thenReturn(draft.getProjectId());
                when(state.projectCode()).thenReturn(draft.getProjectCode());
                when(state.updatedAt()).thenReturn(draft.getUpdatedAt());
                when(state.hasUnpublishedChanges()).thenReturn(true);
                gate.recordSop(state, "f".repeat(64), "agent", baseline);
            }
            var store = mock(RuntimeWorkflowDefinitionService.class);
            when(store.lockForRelease("wf", REVISION)).thenReturn(workflow);
            var validation = mock(RuntimeWorkflowReleaseValidationService.class);
            when(validation.validate(workflow)).thenReturn(RuntimeWorkflowReleaseValidationResult.builder().build());
            var release = new RuntimeWorkflowVersionService(versions, store, validation, mapper, pins, events,
                    mock(RuntimeWorkflowReferenceIndex.class), gate);
            for (String mode : List.of("correct","argument","reject","receipt","missing","invalid","publish")) {
                boolean matches = "correct".equals(mode) || "publish".equals(mode);
                var blocked = assertThrows(IllegalArgumentException.class,
                        () -> release.publish("wf", "v2", "release", "admin", REVISION));
                assertTrue(blocked.getMessage().contains("流程改进评测"), blocked.getMessage());
                var expected = Map.of("success",true,"answerEquals","receipt".equals(mode) ? "回执 0" : "回执 22",
                        "rehearsal",Map.of("toolInputs",Map.of("submit",Map.of(
                                "orderId", "argument".equals(mode) ? "wrong" : SECRET, "urgent",false)),
                                "rejectAnswers", "missing".equals(mode) ? Map.of() :
                                        Map.of("review", "reject".equals(mode) ? "已拒绝" : "已取消")));
                var dataset = datasets.create(Map.of("targetType","WORKFLOW","targetId","wf","name","订单-" + mode,
                        "items",List.of(Map.of("itemKey","test","message","提交订单",
                                "input",Map.of("params", Map.of("orderId",SECRET, "urgent","invalid".equals(mode) ? "false" : false)),
                                "metadata",Map.of("rehearsal", Map.of("toolOutputs",Map.of("submit",Map.of("receipt",22)))),
                                "expected",expected))));
                var request = new LinkedHashMap<String,Object>(Map.of("targetType","WORKFLOW","targetId","wf",
                        "projectCode","erp","datasetVersionId",dataset.currentVersion().id(),"createdBy","reviewer",
                        "singleVariant",baseline == 0,"baselineWorkflowVersionId",baseline,"candidateWorkflowVersionId",0L));
                assertThrows(IllegalArgumentException.class, () -> service.create(request), "普通实验不能执行演练数据集");
                request.put("workflowDraftRevision", REVISION);
                if (List.of("missing", "invalid").contains(mode)) {
                    assertThrows(IllegalArgumentException.class, () -> service.create(request));
                    continue;
                }
                var experiment = service.create(request).experiment();
                assertFalse(review.latest("erp","wf",REVISION,baseline,graph,true).passed());
                for (int i = 0; i < (baseline == 0 ? 1 : 2); i++) {
                    var claimed = worker.claimNext();
                    assertNotNull(claimed);
                    worker.process(claimed);
                    var task = tasks.selectById(claimed.task().getId());
                    assertEquals("COMPLETED", task.getStatus(), task.toString());
                    var item = items.selectById(task.getExperimentItemId());
                    var report = json.map(json.readMap(item.getExecutionMetadataJson()).get("rehearsal"));
                    assertEquals(matches, report.get("passed"), report.toString());
                    var rows = json.mapList(report.get("scenarios"));
                    assertEquals(3, rows.size());
                    assertEquals(List.of("submit"), rows.get(0).get("calls"));
                    assertEquals(List.of(), rows.get(1).get("calls"));
                    assertEquals(List.of("submit"), rows.get(2).get("calls"));
                    assertFalse(item.getExecutionMetadataJson().contains(SECRET));
                    assertFalse(item.getEvaluatorResultsJson().contains(SECRET));
                }
                var check = review.latest("erp","wf",REVISION,baseline,graph,true);
                assertEquals(experiment.id(), check.experimentId());
                assertEquals(matches, check.passed(), check.message());
                if ("correct".equals(mode)) {
                    var row = experiments.selectById(experiment.id());
                    var saved = row.getGateConfigJson();
                    var obsolete = json.readMap(saved);
                    obsolete.put("rehearsalVersion", "unsupported");
                    row.setGateConfigJson(json.canonicalJson(obsolete));
                    experiments.updateById(row);
                    for (boolean rehearsal : List.of(true, false)) {
                        assertEquals("REHEARSAL_REQUIRED",
                                review.latest("erp","wf",REVISION,baseline,graph,rehearsal).state());
                    }
                    row.setGateConfigJson(saved);
                    experiments.updateById(row);
                    db.jdbc().update("UPDATE runtime_eval_experiment_item SET execution_metadata_json='{}' WHERE experiment_id=?", experiment.id());
                    assertEquals("INCOMPLETE", review.latest("erp","wf",REVISION,baseline,graph,true).state());
                    service.refreshAndFinalize(experiment.id());
                    assertFalse(review.latest("erp","wf",REVISION,baseline,graph,true).passed());
                }
            }
            assertTrue(gate.pending(draft).evaluation().passed());
            var active = release.publish("wf", "v2", "release", "admin", REVISION);
            assertEquals(active.getId(), versions.listActive("wf").get(0).getId());
            assertEquals(1, versions.listActive("wf").size());
            assertNull(gate.pending(draft));
            verifyNoInteractions(external, model, control, agent);
        }
    }

    @Test void cannotDowngradeAWritingGraphOrReplaceItsReviewWithAModelJudge() {
        var json = new RuntimeEvalJsonSupport(new ObjectMapper());
        var snapshot = new LinkedHashMap<String,Object>();
        snapshot.put("graphSpec", json.readMap(GRAPH));
        var contracts = Map.of("submit", Map.of("sideEffect","WRITE"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeEvalRehearsalPlan.fromSnapshot(json, snapshot));
        snapshot.put("reviewContracts", contracts);
        var plan = RuntimeEvalRehearsalPlan.fromSnapshot(json, snapshot);
        assertEquals(List.of("APPROVED", "REJECTED/review", "TOOL_FAILURE/submit"), plan.scenarioKeys());
        snapshot.put("graphSpec", json.readMap(GRAPH.replace("\"type\":\"USER_INPUT\"", "\"type\":\"LLM\"")));
        assertThrows(IllegalArgumentException.class, () -> RuntimeEvalRehearsalPlan.fromSnapshot(json, snapshot));
        snapshot.put("graphSpec", json.readMap(GRAPH.replace("HUMAN_APPROVAL", "TEMPLATE")));
        assertThrows(IllegalArgumentException.class, () -> RuntimeEvalRehearsalPlan.fromSnapshot(json, snapshot));
        snapshot.put("graphSpec", json.readMap(GRAPH.replace("review", "other")));
        assertThrows(IllegalArgumentException.class, () -> plan.requireCompatible(
                RuntimeEvalRehearsalPlan.fromSnapshot(json, snapshot)));
        snapshot.put("graphSpec", json.readMap(GRAPH));
        snapshot.put("reviewContracts", Map.of("submit", Map.of("sideEffect","READ_ONLY")));
        assertThrows(IllegalArgumentException.class, () -> plan.requireCompatible(
                RuntimeEvalRehearsalPlan.fromSnapshot(json, snapshot)));
        snapshot.put("reviewContracts", Map.of("submit", Map.of("sideEffect","UNKNOWN")));
        assertThrows(IllegalArgumentException.class, () -> RuntimeEvalRehearsalPlan.fromSnapshot(json, snapshot));
        assertThrows(IllegalArgumentException.class, () -> RuntimeEvalRehearsalPlan.requireLocalSuite(json,
                Map.of("evaluators", List.of(Map.of("type","DETERMINISTIC_ASSERTIONS"), Map.of("type","LLM_JUDGE")))));
    }

    @Test void rowIdsDoNotMaskHttpBindingChanges() {
        var json = new RuntimeEvalJsonSupport(new ObjectMapper());
        var contracts = Map.of("post", Map.of("sideEffect","WRITE", "bindingRevision","first"));
        var current = Map.of("nodes", List.of(Map.of("id","post","ref",Map.of("assetType","HTTP_API","definitionId",7))));
        var release = Map.of("nodes", List.of(Map.of("id","post","ref",Map.of("assetType","HTTP_API","definitionId",8))));
        assertEquals(RuntimeEvalRehearsalPlan.digest(json, current, contracts),RuntimeEvalRehearsalPlan.digest(json, release, contracts));
        assertNotEquals(RuntimeEvalRehearsalPlan.digest(json, current, contracts),
                RuntimeEvalRehearsalPlan.digest(json, release, Map.of("post",Map.of("sideEffect","WRITE","bindingRevision","second"))));
    }
}

package com.enterprise.ai.runtime.eval;

import com.enterprise.ai.runtime.agent.RuntimeAgentIdentityQuery;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsQueryService;
import com.enterprise.ai.runtime.workflow.RuntimeExecutionFeedbackService;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionStore;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowCheckpointService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeEvalDatasetFromFeedbackTest {

    @Test
    void importsExecutionFeedbackAndCheckpointParamsIntoNewImmutableDatasetVersion() {
        RuntimeEvalDatasetMapper datasetMapper = mock(RuntimeEvalDatasetMapper.class);
        RuntimeEvalDatasetVersionMapper versionMapper = mock(RuntimeEvalDatasetVersionMapper.class);
        RuntimeEvalDatasetItemMapper itemMapper = mock(RuntimeEvalDatasetItemMapper.class);
        RuntimeProjectWorkflowExecutionStore executionStore = mock(RuntimeProjectWorkflowExecutionStore.class);
        RuntimeExecutionFeedbackService feedbackService = mock(RuntimeExecutionFeedbackService.class);
        RuntimeWorkflowCheckpointService checkpointService = mock(RuntimeWorkflowCheckpointService.class);
        RuntimeEvalJsonSupport json = new RuntimeEvalJsonSupport(new ObjectMapper());

        RuntimeEvalDatasetService service = new RuntimeEvalDatasetService(
                datasetMapper,
                versionMapper,
                itemMapper,
                mock(RuntimeAgentIdentityQuery.class),
                mock(RuntimeRunOpsQueryService.class),
                json);
        service.setWorkflowExecutionStore(executionStore);
        service.setExecutionFeedbackService(feedbackService);
        service.setWorkflowCheckpointService(checkpointService);

        RuntimeEvalDatasetEntity dataset = new RuntimeEvalDatasetEntity();
        dataset.setId(5L);
        dataset.setTenantId("default");
        dataset.setProjectCode("crm-service");
        dataset.setTargetType("WORKFLOW");
        dataset.setTargetId("wf_refund");
        dataset.setName("Refund Regression");
        dataset.setStatus("ACTIVE");
        dataset.setVersionCount(0);
        dataset.setCreatedBy("tester");
        when(datasetMapper.selectByIdForUpdate(5L)).thenReturn(dataset);

        AtomicLong versionSeq = new AtomicLong(10L);
        List<RuntimeEvalDatasetVersionEntity> versions = new ArrayList<>();
        doAnswer(inv -> {
            RuntimeEvalDatasetVersionEntity v = inv.getArgument(0);
            v.setId(versionSeq.getAndIncrement());
            versions.add(v);
            return 1;
        }).when(versionMapper).insert(any());
        when(versionMapper.selectById(any())).thenAnswer(inv -> versions.stream()
                .filter(v -> v.getId().equals(inv.<Long>getArgument(0)))
                .findFirst().orElse(null));

        AtomicLong itemSeq = new AtomicLong(100L);
        List<RuntimeEvalDatasetItemEntity> items = new ArrayList<>();
        doAnswer(inv -> {
            RuntimeEvalDatasetItemEntity item = inv.getArgument(0);
            item.setId(itemSeq.getAndIncrement());
            items.add(item);
            return 1;
        }).when(itemMapper).insert(any());
        when(itemMapper.selectList(any())).thenAnswer(inv -> {
            Long currentVerId = dataset.getCurrentVersionId();
            return items.stream().filter(i -> i.getDatasetVersionId().equals(currentVerId)).toList();
        });

        // Seed v1
        service.createVersion(5L, Map.of(
                "changeNote", "v1 baseline",
                "items", List.of(Map.of(
                        "itemKey", "seed-1",
                        "message", "normal refund",
                        "input", Map.of("orderId", "ORD-1", "query", "normal refund"),
                        "expected", Map.of("success", true)))));

        RuntimeProjectWorkflowExecutionService.ExecutionView exec =
                mock(RuntimeProjectWorkflowExecutionService.ExecutionView.class);
        when(exec.executionId()).thenReturn("wfexec_9001");
        when(exec.workflowId()).thenReturn("wf_refund");
        when(exec.workflowCode()).thenReturn("refund_flow");
        when(exec.traceId()).thenReturn("tr_9001");
        when(exec.status()).thenReturn("COMPLETED");
        when(executionStore.findById("crm-service", "wfexec_9001")).thenReturn(Optional.of(exec));

        RuntimeWorkflowCheckpointService.CheckpointSummaryView cp0 =
                new RuntimeWorkflowCheckpointService.CheckpointSummaryView(
                        "wfcp_0", "wfexec_9001", null, 0, "BEFORE", "n1", "LLM", "n2",
                        "RECORDED", false, Map.of(), Map.of(), null, "2026-12-12T00:00:00Z");
        RuntimeWorkflowCheckpointService.CheckpointDetailView cp0Detail =
                new RuntimeWorkflowCheckpointService.CheckpointDetailView(
                        "wfcp_0", "wfexec_9001", null, "crm-service", "wf_refund", 1L,
                        0, "BEFORE", "n1", "LLM", "n2", "RECORDED", false,
                        Map.of(), Map.of("orderId", "ORD-99", "query", "冷链破损退款"),
                        Map.of(), Map.of(), null, null, "2026-12-12T00:00:00Z");
        when(checkpointService.listCheckpoints("crm-service", "wfexec_9001")).thenReturn(List.of(cp0));
        when(checkpointService.getCheckpoint("crm-service", "wfexec_9001", "wfcp_0")).thenReturn(cp0Detail);

        RuntimeExecutionFeedbackService.FeedbackView fb = new RuntimeExecutionFeedbackService.FeedbackView(
                "wffb_77",
                "wfexec_9001",
                "tr_9001",
                "crm-service",
                "wf_refund",
                "correctness",
                0.2,
                "badcase",
                "漏判冷链免举证条款",
                Map.of("expectedAnswer", "冷链生鲜破损可全额秒退"),
                "HUMAN_REVIEW",
                "reviewer_1",
                "2026-12-12T01:00:00Z");
        when(feedbackService.listFeedback("crm-service", "wfexec_9001"))
                .thenReturn(Map.of("items", List.of(fb)));

        RuntimeEvalDatasetVersionView v2 = service.createVersionFromFeedback(5L, Map.of(
                "projectCode", "crm-service",
                "executionId", "wfexec_9001",
                "feedbackId", "wffb_77"));

        assertEquals(2, v2.versionNo());
        assertEquals(2, v2.itemCount());
        RuntimeEvalDatasetItemView imported = v2.items().get(1);
        assertEquals("fb-wffb_77", imported.itemKey());
        assertEquals("ORD-99", imported.input().get("orderId"));
        assertEquals("冷链生鲜破损可全额秒退", imported.expected().get("answerEquals"));
        assertEquals("wffb_77", imported.metadata().get("feedbackId"));
        assertEquals("tr_9001", imported.sourceTraceId());

        // Re-importing updated expected answer for same feedbackId updates in-place -> v3 still has 2 items
        RuntimeEvalDatasetVersionView v3 = service.createVersionFromFeedback(5L, Map.of(
                "projectCode", "crm-service",
                "executionId", "wfexec_9001",
                "feedbackId", "wffb_77",
                "expected", Map.of("success", true, "answerContains", List.of("全额秒退"))));
        assertEquals(3, v3.versionNo());
        assertEquals(2, v3.itemCount());

        // Mismatched feedbackId throws clear IllegalArgumentException
        assertThrows(IllegalArgumentException.class, () -> service.createVersionFromFeedback(5L, Map.of(
                "projectCode", "crm-service",
                "executionId", "wfexec_9001",
                "feedbackId", "wffb_missing")));
    }
}

package com.enterprise.ai.runtime.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.InvalidDataAccessResourceUsageException;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeProjectWorkflowExecutionStoreTest {

    @org.junit.jupiter.api.extension.RegisterExtension
    final WorkflowPersistenceFixture persistence = new WorkflowPersistenceFixture();


    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void storageFailureCannotClaimOrReturnLocalEvidenceAndSharedMapperDeduplicates() {
        RuntimeProjectWorkflowExecutionMapper failingMapper = mock(RuntimeProjectWorkflowExecutionMapper.class);
        InvalidDataAccessResourceUsageException missingTable = new InvalidDataAccessResourceUsageException(
                "Table 'reach_ai.runtime_project_workflow_execution' doesn't exist");
        when(failingMapper.insert(any(RuntimeProjectWorkflowExecutionEntity.class))).thenThrow(missingTable);
        when(failingMapper.selectById(any())).thenThrow(missingTable);
        when(failingMapper.selectList(any())).thenThrow(missingTable);
        when(failingMapper.selectOne(any())).thenThrow(missingTable);

        RuntimeProjectWorkflowExecutionStore store = new RuntimeProjectWorkflowExecutionStore(failingMapper, objectMapper);

        RuntimeProjectWorkflowExecutionService.ExecutionView view = new RuntimeProjectWorkflowExecutionService.ExecutionView(
                "exec_101",
                "trace_101",
                "erp",
                "wf_1",
                "refund-flow",
                12L,
                "COMPLETED",
                true,
                false,
                "RUNTIME_GRAPH_EXECUTED",
                "done",
                Map.of("ok", true),
                "ans_1",
                "ANSWER",
                null,
                null,
                null,
                "2026-12-08T00:00:00Z",
                "2026-12-08T00:00:01Z",
                "idem-101",
                "ORD-101");

        var offline = store;
        var unavailable = org.junit.jupiter.api.Assertions.assertThrows(
                RuntimeProjectWorkflowExecutionService.ExecutionException.class,
                () -> offline.claimIdempotent(10L, "erp", "idem-101", "fp-101", view));
        assertEquals(503, unavailable.status());
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
                () -> new RuntimeProjectWorkflowExecutionStore(null, objectMapper));
        for (org.junit.jupiter.api.function.Executable query : List.<org.junit.jupiter.api.function.Executable>of(
                () -> offline.findById("erp", "exec_101"),
                () -> offline.findByWorkflowId("erp", "wf_1", "exec_101"),
                () -> offline.findOtelTrace("erp", "exec_101"),
                () -> offline.listByBusinessKey("erp", "ORD-101", 10))) {
            assertEquals(503, org.junit.jupiter.api.Assertions.assertThrows(
                    RuntimeProjectWorkflowExecutionService.ExecutionException.class, query).status());
        }
        var empty = new RuntimeProjectWorkflowExecutionStore(mock(RuntimeProjectWorkflowExecutionMapper.class), objectMapper);
        assertEquals(503, org.junit.jupiter.api.Assertions.assertThrows(
                RuntimeProjectWorkflowExecutionService.ExecutionException.class,
                () -> empty.claimIdempotent(10L, "erp", "idem-101", "fp-101", view)).status());
        store = persistence.executionStore(objectMapper);
        RuntimeProjectWorkflowExecutionStore.ClaimOutcome first = store.claimIdempotent(
                10L, "erp", "idem-101", "fp-101", view);
        assertTrue(first.claimed());

        RuntimeProjectWorkflowExecutionStore.ClaimOutcome duplicate = store.claimIdempotent(
                10L, "erp", "idem-101", "fp-101", view);
        assertFalse(duplicate.claimed());
        assertFalse(duplicate.conflict());
        assertEquals("exec_101", duplicate.existingView().executionId());

        RuntimeProjectWorkflowExecutionStore.ClaimOutcome conflict = store.claimIdempotent(
                10L, "erp", "idem-101", "fp-different", view);
        assertTrue(conflict.conflict());

        store.save(10L, "erp", view, "fp-101", "{\"traceId\":\"trace_101\"}");

        Optional<RuntimeProjectWorkflowExecutionService.ExecutionView> byId = store.findById("erp", "exec_101");
        assertTrue(byId.isPresent());
        assertEquals("ORD-101", byId.get().businessKey());

        Optional<RuntimeProjectWorkflowExecutionService.ExecutionView> byWf = store.findByWorkflowId("erp", "wf_1", "exec_101");
        assertTrue(byWf.isPresent());

        List<RuntimeProjectWorkflowExecutionService.ExecutionView> byBizKey = store.listByBusinessKey("erp", "ORD-101", 10);
        assertEquals(1, byBizKey.size());

        Optional<Map<String, Object>> trace = store.findOtelTrace("erp", "exec_101");
        assertTrue(trace.isPresent());
        assertEquals("trace_101", trace.get().get("traceId"));
    }
}

package com.enterprise.ai.runtime.workflow;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RuntimeWorkflowCheckpointStoreTest {

    @Test
    void requiresMapperAndCompleteCheckpointIdentity() {
        assertThrows(NullPointerException.class, () -> new RuntimeWorkflowCheckpointStore(null));
        var mapper = mock(RuntimeWorkflowCheckpointMapper.class);
        var store = new RuntimeWorkflowCheckpointStore(mapper);
        assertThrows(IllegalArgumentException.class, () -> store.save(null));
        assertThrows(IllegalArgumentException.class, () -> store.save(row(null, "p", "e", 1)));
        assertThrows(IllegalArgumentException.class, () -> store.save(row("id", " ", "e", 1)));
        assertThrows(IllegalArgumentException.class, () -> store.save(row("id", "p", null, 1)));
        verifyNoInteractions(mapper);
    }

    @Test
    void failedOrUnconfirmedInsertCannotCreateAReadableCheckpoint() {
        var mapper = mock(RuntimeWorkflowCheckpointMapper.class);
        var store = new RuntimeWorkflowCheckpointStore(mapper);
        var checkpoint = row("id", "p", "e", 2);
        checkpoint.setSideEffectCommitted(true);
        var failure = new DataAccessResourceFailureException("checkpoint write failed");
        when(mapper.insert(checkpoint)).thenThrow(failure).thenReturn(0);

        assertSame(failure, assertThrows(DataAccessResourceFailureException.class, () -> store.save(checkpoint)));
        assertThrows(IllegalStateException.class, () -> store.save(checkpoint));
        assertTrue(store.findById("p", "e", "id").isEmpty());
        assertTrue(store.findLatest("p", "e").isEmpty());
    }

    @Test
    void readFailureAfterSuccessfulWriteCannotReturnLocalHistoryOrAnEmptyResult() {
        var mapper = mock(RuntimeWorkflowCheckpointMapper.class);
        var store = new RuntimeWorkflowCheckpointStore(mapper);
        var saved = row("id", "p", "e", 1);
        when(mapper.insert(saved)).thenReturn(1);
        store.save(saved);
        assertNotNull(saved.getCreatedAt());
        var failure = new DataAccessResourceFailureException("checkpoint read failed");
        when(mapper.selectList(any())).thenThrow(failure);
        when(mapper.selectById("id")).thenThrow(failure);

        assertSame(failure, assertThrows(DataAccessResourceFailureException.class, () -> store.listByExecution("p", "e")));
        assertSame(failure, assertThrows(DataAccessResourceFailureException.class, () -> store.findLatest("p", "e")));
        assertSame(failure, assertThrows(DataAccessResourceFailureException.class, () -> store.findById("p", "e", "id")));
    }

    @Nested
    class PersistedHistory {
        @RegisterExtension
        final RuntimeWorkflowCheckpointFixture checkpoints = new RuntimeWorkflowCheckpointFixture();

        @Test
        void storesShareHistoryOrderedByStepThenCreationTimeWithinProjectAndExecution() {
            var writer = checkpoints.store();
            var reader = checkpoints.store();
            var latest = row("latest", "p", "e", 2);
            latest.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 1));
            latest.setSideEffectCommitted(true);
            var earlier = row("earlier", "p", "e", 2);
            earlier.setCreatedAt(latest.getCreatedAt().minusMinutes(1));
            writer.save(latest);
            writer.save(earlier);
            writer.save(row("first", "p", "e", 1));
            writer.save(row("other-project", "other", "e", 3));
            writer.save(row("other-execution", "p", "other", 4));

            assertEquals(List.of("first", "earlier", "latest"), reader.listByExecution("p", "e").stream()
                    .map(RuntimeWorkflowCheckpointEntity::getCheckpointId).toList());
            var found = reader.findLatest("p", "e").orElseThrow();
            assertEquals("latest", found.getCheckpointId());
            assertTrue(found.getSideEffectCommitted());
            assertTrue(reader.findById("p", "e", "other-project").isEmpty());
            assertTrue(reader.findById("p", "e", "other-execution").isEmpty());
        }

        @Test
        void duplicateWriteAndDeletedRowsNeverResurfaceFromProcessMemory() {
            var store = checkpoints.store();
            store.save(row("id", "p", "e", 1));
            assertThrows(DuplicateKeyException.class, () -> store.save(row("id", "p", "e", 2)));
            assertEquals(1, store.findById("p", "e", "id").orElseThrow().getStepIndex());
            assertEquals(1, checkpoints.mapper().deleteById("id"));
            assertTrue(store.findById("p", "e", "id").isEmpty());
            assertTrue(store.listByExecution("p", "e").isEmpty());
            assertTrue(store.findLatest("p", "e").isEmpty());
        }
    }

    private static RuntimeWorkflowCheckpointEntity row(String id, String project, String execution, int step) {
        var row = new RuntimeWorkflowCheckpointEntity();
        row.setCheckpointId(id);
        row.setProjectCode(project);
        row.setExecutionId(execution);
        row.setWorkflowId("workflow");
        row.setStepIndex(step);
        row.setPhase("AFTER_NODE");
        return row;
    }
}

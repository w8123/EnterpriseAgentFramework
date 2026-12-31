package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.util.List;
import java.util.concurrent.TimeUnit;

/** Isolated, per-test MyBatis stores backed by the current installation schema. */
public final class WorkflowPersistenceFixture implements AfterEachCallback {
    private RuntimeQueryTestDatabase database;

    private RuntimeQueryTestDatabase database() {
        if (database == null) {
            try {
                database = new RuntimeQueryTestDatabase(
                        List.of("runtime_project_workflow_execution", "runtime_workflow_conversation"),
                        RuntimeProjectWorkflowExecutionMapper.class, RuntimeWorkflowConversationMapper.class);
            } catch (Exception failure) {
                throw new IllegalStateException("Cannot initialize Workflow test persistence", failure);
            }
        }
        return database;
    }

    public RuntimeProjectWorkflowExecutionStore executionStore(ObjectMapper mapper) {
        return new RuntimeProjectWorkflowExecutionStore(
                database().mapper(RuntimeProjectWorkflowExecutionMapper.class), mapper);
    }

    public RuntimeWorkflowConversationService conversations(ObjectMapper mapper) {
        return new RuntimeWorkflowConversationService(
                database().mapper(RuntimeWorkflowConversationMapper.class), mapper);
    }

    public RuntimeProjectWorkflowExecutionService.ExecutionView awaitCompletion(
            RuntimeProjectWorkflowExecutionService service, String projectCode, String executionId, long timeoutMs) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        var latest = service.get(projectCode, executionId);
        while (("RUNNING".equals(latest.status()) || "CANCELLING".equals(latest.status())
                || "WAITING_INPUT".equals(latest.status())) && System.nanoTime() < deadline) {
            try {
                Thread.sleep(50L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for Workflow execution", interrupted);
            }
            latest = service.get(projectCode, executionId);
        }
        return latest;
    }

    @Override
    public void afterEach(ExtensionContext context) {
        if (database != null) {
            database.close();
            database = null;
        }
    }
}

package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.util.List;

/** Each test uses the production mapper against an isolated H2 checkpoint table. */
final class RuntimeWorkflowCheckpointFixture implements BeforeEachCallback, AfterEachCallback {
    private RuntimeQueryTestDatabase database;

    @Override
    public void beforeEach(ExtensionContext context) throws Exception {
        database = new RuntimeQueryTestDatabase(List.of("runtime_workflow_checkpoint"),
                RuntimeWorkflowCheckpointMapper.class);
    }

    RuntimeWorkflowCheckpointMapper mapper() {
        return database.mapper(RuntimeWorkflowCheckpointMapper.class);
    }

    RuntimeWorkflowCheckpointStore store() {
        return new RuntimeWorkflowCheckpointStore(mapper());
    }

    @Override
    public void afterEach(ExtensionContext context) {
        if (database != null) {
            database.close();
        }
    }
}

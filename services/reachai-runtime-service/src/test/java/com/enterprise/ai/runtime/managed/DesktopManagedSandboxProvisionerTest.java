package com.enterprise.ai.runtime.managed;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DesktopManagedSandboxProvisionerTest {
    private final String id = "mex_" + "1".repeat(32);
    private final String task = "ait_" + "a".repeat(24);
    private final ManagedExecutionEntity row = new ManagedExecutionEntity();
    @TempDir Path temp;
    private Path dir;
    private DesktopManagedSandboxProvisioner backend;

    @BeforeEach void setup() throws Exception {
        var jobs = Files.createDirectory(temp.resolve("jobs"));
        dir = Files.createDirectory(jobs.resolve(task));
        Files.createDirectory(dir.resolve("workspace"));
        var home = Files.createDirectory(temp.resolve("home"));
        var executable = ProcessHandle.current().info().command().orElseThrow();
        var mapper = mock(ManagedExecutionMapper.class);
        when(mapper.selectOne(any())).thenReturn(row);
        row.setExecutionId(id);
        row.setSourceType("AI_CODING_TASK");
        row.setSourceRef(task);
        row.setStatus("QUEUED");
        row.setTenantId("default");
        row.setProjectCode("LOCAL");
        row.setRequestedByUserId("7");
        row.setSandboxProfile("ANALYZE_READONLY");
        row.setExecutorProvider("CODEX");
        row.setObjectiveSha256("1".repeat(64));
        row.setAcceptanceProfile("PROJECT_DEFAULT");
        backend = new DesktopManagedSandboxProvisioner(mapper, new ObjectMapper(),
                ManagedExecutorPropertiesTest.properties(true, "LOCAL", "ANALYZE_READONLY", 1),
                jobs.toString(), executable, executable, executable, home.toString(), 18604);
    }

    private void stage() throws Exception {
        new ObjectMapper().writeValue(dir.resolve("binding.json").toFile(), Map.of(
                "taskId", task, "ownerUserId", "7", "projectCode", "LOCAL",
                "sourceRevision", "a".repeat(40), "objectiveSha256", row.getObjectiveSha256()));
    }

    private void prepare() {
        backend.prepare(id, "LOCAL", "CODEX", "PROJECT_DEFAULT");
    }

    @Test void requiresExplicitSingleUseOperatorBinding() throws Exception {
        assertTrue(backend.available());
        assertThrows(ManagedExecutionException.class, this::prepare);
        stage();
        prepare();
        Files.createFile(dir.resolve("dispatched"));
        assertThrows(ManagedExecutionException.class, this::prepare);
        assertThrows(ManagedExecutionException.class, () -> backend.checkWorkflow("LOCAL", "CODEX"));
    }

    @Test void rejectsOwnerTaskObjectiveAndProfileChanges() throws Exception {
        stage();
        row.setRequestedByUserId("8");
        assertThrows(ManagedExecutionException.class, this::prepare);
        row.setRequestedByUserId("7");
        row.setSourceRef("../workspace");
        assertThrows(ManagedExecutionException.class, this::prepare);
        row.setSourceRef(task);
        row.setSandboxProfile("WORKSPACE_PATCH");
        assertThrows(ManagedExecutionException.class, this::prepare);
        row.setSandboxProfile("ANALYZE_READONLY");
        row.setSourceType("WORKFLOW_NODE");
        assertThrows(ManagedExecutionException.class, this::prepare);
        row.setSourceType("AI_CODING_TASK");
        row.setObjectiveSha256("2".repeat(64));
        assertThrows(ManagedExecutionException.class, this::prepare);
    }
}

package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.sandbox.SandboxAdminConfigStore;
import com.enterprise.ai.runtime.sandbox.SandboxAdminException;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.EnvironmentConfig;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.PolicyConfig;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.SandboxConfigSnapshot;
import com.enterprise.ai.runtime.sandbox.SandboxConsumerService;
import com.enterprise.ai.runtime.sandbox.SandboxTaskCoordinator;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** In-memory coordinator fixture. Only the exact plan returned by verification can execute. */
final class SandboxTestConsumer {
    private SandboxTestConsumer() {}

    static SupervisorSkillScriptToolbox toolbox(SkillSandboxExecutor executor, ObjectMapper mapper, int calls) {
        var consumer = mock(SandboxConsumerService.class);
        var coordinator = mock(SandboxTaskCoordinator.class);
        var store = mock(SandboxAdminConfigStore.class);
        var env = new EnvironmentConfig("test", "test", "test", 1, 1, 5000, 65536,
                List.of("python", "node"), List.of(), List.of(), null, null, List.of());
        var snapshot = new SandboxConfigSnapshot(1, new PolicyConfig(1, false, 0, calls), List.of(env),
                List.of(), Map.of("test", env), Map.of(), false);
        var plan = new SandboxTaskCoordinator.BoundTaskPlan(snapshot, env, null, executor);
        when(coordinator.configStore()).thenReturn(store);
        when(store.currentSnapshot()).thenReturn(snapshot);
        when(coordinator.backendName()).thenAnswer(invocation -> executor.backendName());
        when(coordinator.available()).thenAnswer(invocation -> executor.available());
        when(consumer.verify(anyString(), anyString(), anyString(), anyList())).thenReturn(plan);
        doThrow(SandboxAdminException.badRequest("Shell is disabled by sandbox policy"))
                .when(consumer).verify(anyString(), anyString(), eq("shell"), anyList());
        when(coordinator.execute(same(plan), any(), anyString(), anyString(), anyString(), any(), any()))
                .thenAnswer(call -> {
                    call.<Runnable>getArgument(5).run();
                    BiFunction<Integer, Integer, SkillSandboxExecutor.ExecutionRequest> request = call.getArgument(6);
                    return executor.execute(request.apply(env.timeout(), env.out()));
                });
        return new SupervisorSkillScriptToolbox(mapper, coordinator, consumer);
    }
}

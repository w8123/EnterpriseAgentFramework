package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.sandbox.SandboxConsumerService;
import com.enterprise.ai.runtime.sandbox.SandboxAdminException;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Verified policy for tests that exercise a local executor without a worker registry. */
final class SandboxTestConsumer {
    private SandboxTestConsumer() {}

    static void enable(SupervisorSkillScriptToolbox toolbox, int calls) {
        var consumer = mock(SandboxConsumerService.class, RETURNS_DEEP_STUBS);
        when(consumer.verify(anyString(), anyString(), anyString(), anyList())
                .snapshot().policy().calls()).thenReturn(calls);
        doThrow(SandboxAdminException.badRequest("Shell is disabled by sandbox policy"))
                .when(consumer).verify(anyString(), anyString(), eq("shell"), anyList());
        toolbox.setSandboxConsumerService(consumer);
    }
}

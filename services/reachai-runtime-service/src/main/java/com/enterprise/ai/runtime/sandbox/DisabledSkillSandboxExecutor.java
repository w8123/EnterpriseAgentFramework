package com.enterprise.ai.runtime.sandbox;

/**
 * Fail-closed default executor used when {@code reachai.runtime.skill-sandbox.backend=disabled}.
 */
public final class DisabledSkillSandboxExecutor implements SkillSandboxExecutor {

    @Override
    public String backendName() {
        return "DISABLED";
    }

    @Override
    public boolean available() {
        return false;
    }

    @Override
    public ExecutionResult execute(ExecutionRequest request) {
        return ExecutionResult.failure(
                backendName(),
                request == null ? null : request.runtime(),
                request == null ? null : request.scriptPath(),
                "SKILL_SANDBOX_DISABLED",
                "Agent Skill script sandbox is disabled on this Runtime host",
                0L);
    }
}

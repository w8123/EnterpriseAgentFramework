package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.EnvironmentConfig;
import com.enterprise.ai.runtime.sandbox.SandboxTaskCoordinator.BoundTaskPlan;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionRequest;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionResult;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.WorkspaceInput;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Resolve a server-owned environment. Explicit assignments and Skill routes never silently fall back. */
@Service
public class SandboxConsumerService {
    private final SandboxTaskCoordinator coordinator;
    private final SkillSandboxWorkerRegistry workers;

    public SandboxConsumerService(SandboxTaskCoordinator coordinator) {
        this.coordinator = coordinator;
        this.workers = coordinator.workerRegistry();
    }

    public BoundTaskPlan verify(String skillIdentity, String environmentId, String runtime, List<String> required) {
        return resolve(skillIdentity, environmentId, runtime, required, false);
    }

    public BoundTaskPlan verifyCode(String source, String environmentId, String runtime) {
        if (!"python".equals(runtime) && !"node".equals(runtime)) {
            throw SandboxAdminException.badRequest("独立代码执行仅支持 Python 和 JavaScript");
        }
        return resolve(source, environmentId, runtime, List.of(), true);
    }

    private BoundTaskPlan resolve(String skill, String environmentId, String runtime, List<String> required, boolean code) {
        BoundTaskPlan first = coordinator.bindNewTask(skill, environmentId);
        var snapshot = first.snapshot();
        try {
            return check(first, runtime, required, code);
        } catch (SandboxAdminException primary) {
            if ((environmentId != null && !environmentId.isBlank()) || !first.environment().id().equals("default")) throw primary;
            for (var env : snapshot.environments()) {
                if (env.id().equals("default") || !env.skills().isEmpty()) continue;
                var plan = new BoundTaskPlan(snapshot, env, workers.worker(env.worker()), workers.executor(env.worker()));
                try {
                    return check(plan, runtime, required, code);
                } catch (SandboxAdminException notSuitable) {
                    // Continue only for unassigned automatic routing. Return the default diagnosis if none match.
                }
            }
            throw primary;
        }
    }

    private BoundTaskPlan check(BoundTaskPlan plan, String runtime, List<String> required, boolean code) {
        EnvironmentConfig env = plan.environment();
        if (plan.executor() == null || !plan.executor().available() || plan.workerDefinition() == null) {
            throw SandboxAdminException.unavailable("沙箱未启用或环境不可用：" + env.name());
        }
        if (runtime != null && !runtime.isBlank() && !coordinator.allowsRuntime(plan, runtime)) {
            throw SandboxAdminException.badRequest(env.name() + " 不允许执行 " + runtime);
        }
        Set<String> needed = new LinkedHashSet<>(env.required());
        if (required != null) needed.addAll(required);
        var inspection = workers.currentInspection(env.worker());
        var view = inspection.view();
        if (!"UP".equals(view.status())) {
            String detail = "opensandbox".equals(workers.baseProperties().backend()) && view.message() != null
                    ? "（" + view.message() + "）" : "";
            throw SandboxAdminException.unavailable(env.name() + " 执行节点未就绪" + detail);
        }
        if ("opensandbox".equals(workers.baseProperties().backend())
                && env.image() != null && !env.image().isBlank()
                && !workers.allowsOpenSandboxImage(env.image())) {
            throw SandboxAdminException.badRequest(env.name() + " 容器镜像不在部署允许的前缀白名单内");
        }
        if (code && !view.dynamicCode()) {
            throw SandboxAdminException.unavailable(env.name() + " 尚未启用独立代码执行，请联系管理员");
        }
        if (runtime != null && !runtime.isBlank() && view.allowedRuntimes() != null && !view.allowedRuntimes().contains(runtime)) {
            throw SandboxAdminException.badRequest(env.name() + " 执行节点未提供 " + runtime);
        }
        var effectiveComponents = "opensandbox".equals(workers.baseProperties().backend())
                ? workers.verifiedComponents(plan.workerDefinition(), env.image())
                : view.components();
        if (effectiveComponents != null) {
            for (var component : effectiveComponents) {
                if (component.available()) needed.remove(component.id());
                else if (component.id().equals(runtime)) throw SandboxAdminException.badRequest(env.name() + " 缺少 " + runtime);
            }
        }
        if (!needed.isEmpty()) throw SandboxAdminException.badRequest(env.name() + " 缺少所需组件：" + String.join("、", needed));
        return plan;
    }

    public ExecutionResult executeCode(WorkflowExecutionIdentity identity, String source, String environmentId,
                                       String runtime, String code, String stdin, WorkspaceInput workspace, Runnable cancel) {
        if (identity == null) throw SandboxAdminException.forbidden("缺少执行身份");
        if (code == null || code.isBlank() || code.getBytes(StandardCharsets.UTF_8).length > 65536) {
            throw SandboxAdminException.badRequest("程序不能为空或超过 64 KiB");
        }
        if (stdin != null && stdin.getBytes(StandardCharsets.UTF_8).length > 262144) {
            throw SandboxAdminException.badRequest("程序输入不能超过 256 KiB");
        }
        BoundTaskPlan plan = verifyCode(source, environmentId, runtime);
        String path = "python".equals(runtime) ? "main.py" : "main.js";
        return coordinator.execute(plan, identity, source, path, runtime, cancel,
                (timeout, output) -> new ExecutionRequest(source, null, null, null, List.of(), path, runtime,
                        List.of(), stdin, Map.of(), timeout, output, workspace), code);
    }
}

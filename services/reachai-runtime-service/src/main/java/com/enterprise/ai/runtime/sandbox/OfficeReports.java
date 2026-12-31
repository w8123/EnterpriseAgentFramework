package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import java.util.Locale;
import java.util.Set;

public final class OfficeReports {
    private OfficeReports() {}

    public static OfficeWorkspaceStore.Scope scope(WorkflowExecutionIdentity identity) {
        if (identity == null || !identity.canResolveUserAcl() || !identity.projectTrusted()
                || !(identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION
                || identity.source() == WorkflowExecutionIdentity.Source.AUTOMATION_EMPLOYEE)) {
            throw new IllegalArgumentException("报表仅支持已验证的员工身份");
        }
        return scope(identity.tenantId(), identity.userId(), identity.projectCode());
    }

    static OfficeWorkspaceStore.Scope scope(String tenant, String user, String project) {
        return new OfficeWorkspaceStore.Scope(tenant, user, project, "@office-reports", "@office-reports", 0);
    }

    @FunctionalInterface
    public interface AutomationPublisher {
        OfficeWorkspaceStore.Artifact publish(OfficeWorkspaceStore.Scope recipient,
                SkillSandboxExecutor.WorkspaceFile file, String skill, String runId);
    }

    private static final java.util.concurrent.ConcurrentMap<Object, AutomationPublisher> publishers =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** A report may leave a running automation only through its registered, lease-bound publisher. */
    public static <T> T during(WorkflowExecutionIdentity identity, AutomationPublisher publisher, java.util.function.Supplier<T> run) {
        Object handle = identity.automationHandle();
        if (handle == null || publishers.putIfAbsent(handle, publisher) != null) {
            throw new IllegalStateException("无效的自动化交付上下文");
        }
        try {
            return run.get();
        } finally {
            publishers.remove(handle, publisher);
        }
    }

    public static java.util.List<OfficeWorkspaceStore.Artifact> publish(OfficeWorkspaceStore store,
            WorkflowExecutionIdentity identity, java.util.List<SkillSandboxExecutor.WorkspaceFile> files,
            String skill, String runId) {
        var owner = scope(identity);
        if (identity.source() != WorkflowExecutionIdentity.Source.AUTOMATION_EMPLOYEE) {
            return store.publish(owner, files, skill, runId, java.util.List.of());
        }
        var publisher = publishers.get(identity.automationHandle());
        if (publisher == null) throw new IllegalStateException("自动化报表已失去执行租约");
        return files.stream().map(file -> publisher.publish(owner, file, skill, runId)).toList();
    }

    public static void validateName(String name) {
        OfficeFiles.upload(name, "");
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (!Set.of("txt", "json", "csv", "xlsx", "docx").contains(extension)) {
            throw new IllegalArgumentException("不支持的报表格式");
        }
    }
}

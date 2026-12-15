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

    public static void validateName(String name) {
        OfficeFiles.upload(name, "");
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (!Set.of("txt", "json", "csv", "xlsx", "docx").contains(extension)) {
            throw new IllegalArgumentException("不支持的报表格式");
        }
    }
}

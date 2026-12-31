package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.identity.BusinessWriteReviewAccess;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.port.McpWriteApprovalRepository;
import com.enterprise.ai.control.mcp.domain.employee.McpWriteApprovalStatus;
import com.enterprise.ai.control.work.PersonalWorkItem;
import com.enterprise.ai.control.work.PersonalWorkSource;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

@Component
@RequiredArgsConstructor
class McpApprovalWorkSource implements PersonalWorkSource {
    private final McpWriteApprovalRepository approvals;
    private final PersonalBusinessIdentity identities;
    private final McpHubManagementAccess access;

    public String name() { return "mcp"; }

    public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        var now = LocalDateTime.now();
        var projects = BusinessWriteReviewAccess.projects(actor);
        var employees = identities.personnel(actor.user().getId());
        var accounts = new HashMap<String,PersonalBusinessIdentity.Target>();
        for (var target : identities.activeTargets(actor.user().getId())) accounts.put(target.account().appId(), target);
        String reviewer = access.actor(actor);
        var items = new ArrayList<PersonalWorkItem>();
        for (var row : approvals.workRows(projects, reviewer, employees, now)) {
            var account = accounts.get(row.projectCode());
            boolean mine = employees.contains(row.businessUserId());
            if (mine && (account == null || account.businessUserId() != row.businessUserId()
                    || !account.tenant().equals(row.tenantId()) || !account.account().externalUserId().equals(row.externalUserId()))) continue;
            if (!mine && projects != null && !projects.contains(row.projectCode())) continue;
            var state = McpWriteApprovalStatus.valueOf(row.state());
            if (state == McpWriteApprovalStatus.PENDING && !now.isBefore(row.expiresAt())) state = McpWriteApprovalStatus.EXPIRED;
            boolean pending = state == McpWriteApprovalStatus.PENDING;
            if (!mine && !pending && !reviewer.equals(row.decidedBy())) continue;
            boolean active = pending || state == McpWriteApprovalStatus.EXECUTING;
            String status = switch (state) {
                case PENDING -> mine ? "等待他人审批" : "待我审批";
                case EXECUTING -> "已批准，执行中";
                case SUCCEEDED -> "执行成功";
                case FAILED -> "执行失败";
                case REJECTED -> "已驳回";
                case EXPIRED -> "已过期";
            };
            var time = state == McpWriteApprovalStatus.EXPIRED ? row.expiresAt() : row.updatedAt();
            items.add(new PersonalWorkItem(name(), String.valueOf(row.id()), row.projectCode(), row.tool(),
                    mine ? "我申请的员工写入" : "员工写入审批", pending && !mine ? "todo" : active ? "follow" : "done",
                    status, !active, state.name(), time == null ? 0L : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                    null, null).withException(state == McpWriteApprovalStatus.FAILED || state == McpWriteApprovalStatus.EXPIRED));
        }
        return items;
    }
}

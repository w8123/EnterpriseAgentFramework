package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.work.PersonalWorkItem;
import com.enterprise.ai.control.work.PersonalWorkSource;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

@Component
@RequiredArgsConstructor
class WorkflowApprovalWorkSource implements PersonalWorkSource {
    private final WorkflowApprovalGateway gateway;

    public String name() { return "workflow"; }

    public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        var items = new ArrayList<PersonalWorkItem>();
        var seen = new HashSet<String>();
        String cursor = null;
        do {
            var response = gateway.query(actor, "personal", 200, cursor, null);
            var body = response.getBody();
            if (!response.getStatusCode().is2xxSuccessful() || body == null || !(body.get("items") instanceof List<?> rows)) {
                throw new IllegalStateException("工作流待办不可用");
            }
            for (Object value : rows) {
                if (!(value instanceof Map<?,?> row) || !(row.get("interactionId") instanceof String id)
                        || !(row.get("actionable") instanceof Boolean)) throw new IllegalStateException("工作流待办格式不符");
                items.add(item(row, id));
            }
            cursor = (String) body.get("cursor");
            if (cursor != null && !seen.add(cursor)) throw new IllegalStateException("审批分页位置重复");
        } while (cursor != null);
        return items;
    }

    private PersonalWorkItem item(Map<?,?> row, String id) {
        String status = String.valueOf(row.get("status"));
        boolean owner = Boolean.TRUE.equals(row.get("owner"));
        boolean active = Boolean.TRUE.equals(row.get("actionable"));
        String label = switch (status) {
            case "PENDING" -> active ? "待我审批" : "等待审批";
            case "APPROVED" -> "已批准，等待发起人继续";
            case "REJECTED" -> "已拒绝，等待发起人继续";
            case "TIMED_OUT" -> "已超时，等待进入超时分支";
            case "CONTINUED_APPROVED" -> "已批准并继续流程";
            case "CONTINUED_REJECTED" -> "已拒绝并继续流程";
            case "CONTINUED_TIMEOUT" -> "已进入超时分支";
            case "WITHDRAWN" -> "已撤回";
            case "EXPIRED" -> "已过期";
            case "COMPLETED" -> "交互已结束";
            case "FAILED" -> "恢复失败";
            default -> "状态待核对";
        };
        boolean awaiting = Set.of("PENDING","APPROVED","REJECTED","TIMED_OUT").contains(status);
        return new PersonalWorkItem(name(), id, (String)row.get("projectCode"), (String)row.get("title"),
                active ? "工作流人工确认，审批仅记录决定" : owner ? "我发起的工作流" : "我处理的工作流审批",
                active ? "todo" : awaiting ? "follow" : "done", label, owner && !active && !"PENDING".equals(status),
                status + "-" + row.get("revision"), row.get("updatedAt") instanceof String time
                        ? LocalDateTime.parse(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() : 0L,
                owner ? (String)row.get("sessionId") : null, null)
                .withException(Set.of("TIMED_OUT", "CONTINUED_TIMEOUT", "EXPIRED", "FAILED").contains(status));
    }
}

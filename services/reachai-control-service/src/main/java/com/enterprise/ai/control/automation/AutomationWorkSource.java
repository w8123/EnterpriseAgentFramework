package com.enterprise.ai.control.automation;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.work.PersonalWorkItem;
import com.enterprise.ai.control.work.PersonalWorkSource;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.control.automation.AutomationManagementAccess.OPERATE;
import static com.enterprise.ai.control.automation.AutomationManagementAccess.READ;

/** Read only delivery evidence. Office artifacts still require an authorized employee session. */
@Component
@RequiredArgsConstructor
final class AutomationWorkSource implements PersonalWorkSource {
    static final String PATH = "/internal/runtime/automations/personal-work/items";
    private final RuntimeAutomationGateway runtime;
    private final AutomationManagementAccess access;
    private final ObjectMapper json;

    public String name() { return "automation"; }

    record Row(String automationKey, String projectCode, String name, String occurrenceId, String status,
               long updatedAt, List<String> receipts) {}

    public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        if (actor.permissionGrants().stream().noneMatch(g ->
                READ.equals(g.permissionCode()) || "*".equals(g.permissionCode()))) return List.of();
        var result = runtime.get(PATH, Map.of(), access.actorId(actor));
        if (!result.getStatusCode().is2xxSuccessful() || !(result.getBody() instanceof List<?>)) {
            throw new IllegalStateException("Automation personal work unavailable");
        }
        var rows = json.convertValue(result.getBody(), new TypeReference<List<Row>>() {});
        return rows.stream().filter(r -> r.projectCode() != null && !r.projectCode().isBlank()
                        && actor.hasResourcePermission(READ, "PROJECT", null, r.projectCode()))
                .map(r -> project(r, actor.hasResourcePermission(OPERATE, "PROJECT", null, r.projectCode())))
                .toList();
    }

    static PersonalWorkItem project(Row r, boolean operable) {
        boolean review = "REVIEW".equals(r.status());
        boolean active = Set.of("RUNNING", "PENDING", "LEASED", "RETRY").contains(r.status());
        boolean failed = Set.of("FAILED", "DEAD").contains(r.status());
        String status = switch (r.status()) {
            case "REVIEW" -> "待核对";
            case "REVIEWED" -> "已核对";
            case "SUCCEEDED" -> "执行完成";
            case "FAILED", "DEAD" -> "执行失败";
            case "PENDING" -> "等待执行";
            case "RETRY" -> "等待重试";
            case "CANCELLED" -> "已取消";
            case "SKIPPED" -> "已跳过";
            default -> "执行中";
        };
        String description = review ? "执行结果需要核对，请先查看运行记录，避免重复执行。" : "查看本次运行记录。";
        boolean receipts = !r.receipts().isEmpty();
        if (receipts) {
            long confirmed = r.receipts().stream().filter("DELIVERED"::equals).count();
            long errors = r.receipts().stream().filter("FAILED"::equals).count();
            long uncertain = r.receipts().size() - confirmed - errors;
            description = "报表箱已确认投递 " + confirmed + " 份"
                    + (errors > 0 ? "，失败 " + errors + " 份" : "")
                    + (uncertain > 0 ? "，尚未确认 " + uncertain + " 份" : "") + "。"
                    + (review || uncertain > 0 ? "请核对记录，避免重复发送。" : "");
        }
        return new PersonalWorkItem("automation", r.automationKey(), r.projectCode(), r.name(), description,
                review ? (operable ? "todo" : "follow") : active ? "follow" : "done", status,
                !active && (receipts || failed || review), r.status() + ":" + String.join(",", r.receipts()),
                r.updatedAt(), null, r.occurrenceId())
                .withException(failed || review || r.receipts().contains("FAILED"));
    }
}

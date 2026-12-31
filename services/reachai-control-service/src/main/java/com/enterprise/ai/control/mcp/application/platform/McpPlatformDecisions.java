package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiApprovalService.ApprovalView;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.Tool;
import com.enterprise.ai.control.mcp.application.port.McpDecisionView;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.domain.McpDomainException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.*;

/** Navigation and resumption only. A review path carries no authority and cannot submit a decision. */
final class McpPlatformDecisions {
    private static final int MAX_WAIT = 20;
    static final Map<String, Object> WAIT = Map.of("type", "integer", "minimum", 0, "maximum", MAX_WAIT,
            "default", 0, "description", "最多等待的秒数，超时或繁忙时返回当前状态。不要忙轮询。");
    // A slow human response must not occupy all HTTP workers. Saturation returns a normal status read.
    private static final Semaphore WAITERS = new Semaphore(16);

    private McpPlatformDecisions() {}

    static Map<String, Object> single(String id) {
        return decision("/me/work?tab=todo&reviews=" + URLEncoder.encode(id, StandardCharsets.UTF_8),
                "reachai_platform_approval_status", Map.of("approvalId", id, "waitSeconds", MAX_WAIT));
    }

    private static Map<String, Object> decision(String path, String tool, Map<String, Object> arguments) {
        var pending = McpDecisionView.pending("PLATFORM_APPROVAL", path, tool, arguments);
        pending.put("requiresOwner", true);
        return pending;
    }

    static ApprovalView status(PlatformAiApprovalService service, ConnectionIdentity actor, Map<String, Object> args) {
        String id = requiredText(args, "approvalId");
        int seconds = waitSeconds(args);
        if (seconds == 0) return service.status(actor, id);
        var ids = List.of(id);
        return await(service, actor, ids, seconds, service.statuses(actor, ids)).get(0);
    }

    record Group(List<ApprovalView> items) {}

    static Group group(PlatformAiApprovalService service, ConnectionIdentity actor, Map<String, Object> args) {
        if (!(args.get("approvalIds") instanceof List<?> raw) || raw.size() < 2 || raw.size() > 20) {
            throw new IllegalArgumentException("approvalIds requires 2 to 20 distinct IDs");
        }
        var ids = new ArrayList<String>();
        for (Object value : raw) {
            if (!(value instanceof String id) || id.length() != 36 || !UUID.fromString(id).toString().equals(id)
                    || ids.contains(id)) throw new IllegalArgumentException("invalid or repeated approvalId");
            ids.add(id);
        }
        int seconds = waitSeconds(args);
        var rows = service.statuses(actor, ids);
        service.checkPendingAdditions(actor, rows);
        return new Group(await(service, actor, ids, seconds, rows));
    }

    private static int waitSeconds(Map<String, Object> args) {
        int seconds = nonNegativeInt(args, "waitSeconds", 0);
        if (seconds > MAX_WAIT) throw new McpDomainException("MCP_PARAMS_INVALID", "waitSeconds exceeds its limit");
        return seconds;
    }

    // No transaction or database connection spans the wait. Recheck ownership on each read, including after a restart.
    private static List<ApprovalView> await(PlatformAiApprovalService service, ConnectionIdentity actor,
                                            List<String> ids, int seconds, List<ApprovalView> rows) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        if (seconds == 0 || rows.stream().noneMatch(row -> "PENDING".equals(row.status())) || !WAITERS.tryAcquire()) return rows;
        try {
            var initial = rows.stream().map(ApprovalView::status).toList();
            while (true) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) break;
                TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.SECONDS.toNanos(1), remaining));
                rows = service.statuses(actor, ids);
                if (!initial.equals(rows.stream().map(ApprovalView::status).toList())) break;
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } finally {
            WAITERS.release();
        }
        return rows;
    }

    static McpToolCallResult groupResult(ConnectionIdentity actor, McpToolCallResult response, Map<String, Tool> tools) {
        if (!response.success() || !(response.output().get("data") instanceof Group group)) return response;
        var output = new LinkedHashMap<String, Object>();
        var items = new ArrayList<Map<String, Object>>();
        var ids = new ArrayList<String>();
        for (ApprovalView view : group.items()) {
            var row = McpPlatformGatewayTools.approvalStatus(actor,
                    new McpToolCallResult(true, Map.of("data", view), null, null, null), tools);
            if (!row.success()) return row;
            items.add(row.output());
            if ("PENDING".equals(view.status())) ids.add(view.id());
        }
        output.put("items", items);
        if (!ids.isEmpty()) {
            output.put("decision", ids.size() == 1 ? single(ids.get(0)) :
                    decision("/me/work?tab=todo&reviews=" + String.join(",", ids),
                            "reachai_platform_approval_group", Map.of("approvalIds", group.items().stream().map(ApprovalView::id).toList(),
                                    "waitSeconds", MAX_WAIT)));
        }
        output.put("nextStep", "只执行 items 中有 approvedTool 的原申请。未选、过期和结果未知的项不得重放。");
        return new McpToolCallResult(true, output, null, null, null);
    }
}

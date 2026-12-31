package com.enterprise.ai.control.mcp.api.protocol;

import com.enterprise.ai.control.identity.PlatformAiApprovalService.ApprovalView;
import com.enterprise.ai.control.identity.PlatformAiCardPolicy;
import com.enterprise.ai.control.identity.PlatformAiManagedCardService;
import com.enterprise.ai.control.identity.PlatformAiReviewSessionService;
import com.enterprise.ai.control.mcp.application.port.McpDecisionView;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.TextNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Optional MCP Apps presentation. This credential domain can locate an approval, never decide it. */
@Component
public final class McpApprovalApp implements PlatformAiReviewSessionService.Availability {
    static final String TOOL = "reachai_review";
    static final String MANAGED_TOOL = "reachai_managed_review";
    private static final Pattern TASK_ID = Pattern.compile("ait_[0-9a-f]{24}");
    static final String URI_NAME = "ui://reachai/approval-v1.html";
    private static final String MIME = "text/html;profile=mcp-app";
    private static final String BASE_MARKER = "__REACHAI_REVIEW_BASE__";
    private static final String ORIGINS_MARKER = "__REACHAI_REVIEW_ORIGINS__";
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");
    private final String origin;
    private final Set<String> trustedOrigins;
    private final String html;

    public McpApprovalApp(@Value("${reachai.platform-ai.review-ui-base-url:}") String baseUrl,
                          @Value("${reachai.platform-ai.review-trusted-origins:}") String origins) {
        if (baseUrl.isBlank() && origins.isBlank()) {
            origin = null;
            trustedOrigins = Set.of();
            html = null;
            return;
        }
        URI base = checkedUrl(baseUrl.trim(), true);
        origin = originOf(base);
        var trusted = new HashSet<String>();
        for (String candidate : origins.split(",", -1)) trusted.add(originOf(checkedUrl(candidate.trim(), false)));
        trustedOrigins = Set.copyOf(trusted);
        String publicBase = origin + base.getRawPath().replaceFirst("/$", "");
        try {
            var resource = new ClassPathResource("ai-assist/apps/approval.html");
            String template = resource.getContentAsString(StandardCharsets.UTF_8);
            if (!template.contains(BASE_MARKER) || !template.contains(ORIGINS_MARKER)) {
                throw new IllegalStateException("approval UI configuration markers missing");
            }
            var allowed = JsonNodeFactory.instance.arrayNode();
            trustedOrigins.stream().sorted().forEach(allowed::add);
            html = template.replace(BASE_MARKER, TextNode.valueOf(publicBase).toString())
                    .replace(ORIGINS_MARKER, allowed.toString());
        } catch (IOException unavailable) {
            throw new IllegalStateException("approval UI resource missing", unavailable);
        }
    }

    @Override public boolean enabled() { return html != null; }
    public String origin() { return origin; }

    /** A browser Origin is a serialized origin, not a URL, wildcard or a comma-separated list. */
    @Override public boolean allowsOrigin(String candidate) {
        return candidate != null && trustedOrigins.contains(candidate);
    }

    private static URI checkedUrl(String raw, boolean allowPath) {
        URI uri;
        try { uri = URI.create(raw); }
        catch (IllegalArgumentException invalid) { throw invalidConfiguration(); }
        String host = uri.getHost();
        int port = uri.getPort();
        if (host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || host.contains("%") || host.endsWith(".") || port == 0 || port > 65535
                || !uri.getRawAuthority().equalsIgnoreCase(host + (port == -1 ? "" : ":" + port))
                || !("https".equalsIgnoreCase(uri.getScheme()) || ("http".equalsIgnoreCase(uri.getScheme())
                    && LOOPBACK.contains(host.toLowerCase(Locale.ROOT))))) throw invalidConfiguration();
        String path = uri.getRawPath();
        if (!path.isEmpty() && (!allowPath || !path.matches("(?:/(?!\\.{1,2}(?:/|$))[A-Za-z0-9._~-]+)*/?"))) {
            throw invalidConfiguration();
        }
        return uri;
    }

    private static IllegalArgumentException invalidConfiguration() {
        return new IllegalArgumentException("Set both reachai.platform-ai.review-ui-base-url and review-trusted-origins "
                + "to valid HTTPS addresses (HTTP only on loopback). Only the UI base may have a path.");
    }

    private static String originOf(URI uri) {
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        boolean standard = port == -1 || port == ("https".equals(scheme) ? 443 : 80);
        return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + (standard ? "" : ":" + port);
    }

    Map<String, Object> descriptor() {
        return Map.of("name", TOOL, "title", "在对话中审核 ReachAI 申请",
                "description", "只读展示本人审批卡片。传原申请编号，集中审核仅支持同批新增业务方法。只有本人在可信卡片或工作台确认后，原连接才能执行。不要传凭据。",
                "inputSchema", Map.of("type", "object", "additionalProperties", false,
                        "required", List.of("approvalIds"), "properties", Map.of("approvalIds",
                                Map.of("type", "array", "minItems", 1, "maxItems", 20, "uniqueItems", true,
                                        "items", Map.of("type", "string", "pattern", "^" + ID.pattern() + "$")))),
                "annotations", Map.of("readOnlyHint", true, "destructiveHint", false, "openWorldHint", false),
                "_meta", Map.of("ui", Map.of("resourceUri", URI_NAME)));
    }

    Map<String, Object> managedDescriptor() {
        return Map.of("name", MANAGED_TOOL, "title", "核对托管任务的审批和进度",
                "description", "用原任务编号只读查看本人发起的托管执行。等待审批时展示本人卡片，决定由执行器接收。不要传命令、凭据或审批决定。",
                "inputSchema", Map.of("type", "object", "additionalProperties", false,
                        "required", List.of("taskId"), "properties", Map.of("taskId",
                                Map.of("type", "string", "pattern", "^" + TASK_ID.pattern() + "$"))),
                "annotations", Map.of("readOnlyHint", true, "destructiveHint", false, "openWorldHint", false),
                "_meta", Map.of("ui", Map.of("resourceUri", URI_NAME)));
    }

    String managedTaskId(Map<String, Object> arguments) {
        if (!enabled() || arguments.size() != 1 || !(arguments.get("taskId") instanceof String id)
                || !TASK_ID.matcher(id).matches()) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "managed review requires only taskId");
        }
        return id;
    }

    /** Only locators cross the host boundary. The paired card fetches the actual command and digest separately. */
    McpToolCallResult managedResult(Long connectionId, String taskId, PlatformAiManagedCardService.Status status) {
        if (status == null || connectionId == null || connectionId != status.connectionId()
                || !taskId.equals(status.taskId()) || status.projectCode() == null
                || !status.projectCode().matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,95}")
                || status.executionId() == null || !status.executionId().matches("mex_[a-f0-9]{32}")) {
            throw new McpDomainException("MCP_INTERNAL_ERROR", "invalid managed task binding");
        }
        String path = "/registry/projects/" + status.projectCode() + "/sdk-access?workTask=" + taskId;
        var data = new LinkedHashMap<String, Object>();
        data.put("connectionId", connectionId);
        data.put("taskId", taskId);
        data.put("executionId", status.executionId());
        data.put("projectCode", status.projectCode());
        data.put("status", status.status());
        var out = new LinkedHashMap<String, Object>();
        out.put("kind", "MANAGED_EXECUTION");
        out.put("data", data);
        out.put("reviewPath", path);
        if ("WAITING_APPROVAL".equals(status.status()) && status.interactionId() != null
                && status.interactionId().matches("mei_[a-f0-9]{32}")) {
            data.put("interactionId", status.interactionId());
            var decision = McpDecisionView.pending("MANAGED_APPROVAL", path,
                    Map.of("executor", MANAGED_TOOL, "arguments", Map.of("taskId", taskId)));
            decision.put("requiresOwner", true);
            out.put("decision", decision);
            out.put("nextStep", "请本人在可信卡片或原任务中核对。执行器接收决定后自动继续，按 decision.resume 回读。不要代签或重开任务。");
        } else {
            out.put("nextStep", "请按原任务的实际状态跟进，任务完成后核对验收结果。");
        }
        return new McpToolCallResult(true, out, null, null, null);
    }

    Map<String, Object> resourceResult(String method, Map<String, Object> params) {
        if (!enabled()) throw new McpDomainException("MCP_METHOD_NOT_FOUND", "method not found");
        return switch (method) {
            case "resources/list" -> Map.of("resources", List.of(Map.of(
                    "uri", URI_NAME, "name", "ReachAI Approval", "mimeType", MIME)));
            case "resources/templates/list" -> Map.of("resourceTemplates", List.of());
            case "resources/read" -> {
                if (!URI_NAME.equals(params.get("uri"))) throw new McpDomainException("MCP_RESOURCE_NOT_FOUND", "unknown UI resource");
                var csp = Map.of("connectDomains", List.of(origin), "resourceDomains", List.of());
                yield Map.of("contents", List.of(Map.of("uri", URI_NAME, "mimeType", MIME, "text", html,
                        "_meta", Map.of("ui", Map.of("csp", csp)))));
            }
            default -> throw new McpDomainException("MCP_METHOD_NOT_FOUND", "method not found");
        };
    }

    /** Add a presentation hint only for typed approval results. Never infer it from arbitrary tool JSON. */
    McpToolCallResult present(McpToolCallResult result, boolean openingCard) {
        if (!enabled() || !result.success() || result.output() == null
                || !(result.output().get("decision") instanceof Map<?,?> decision)
                || !"PLATFORM_APPROVAL".equals(decision.get("kind"))) return result;
        List<String> ids = new ArrayList<>();
        if (result.output().get("data") instanceof ApprovalView view) {
            if (!PlatformAiCardPolicy.supports(view.action()) || !"PENDING".equals(view.status())) return result;
            ids.add(view.id());
        } else if (result.output().get("items") instanceof List<?> rows) {
            for (var item : rows) {
                if (!(item instanceof Map<?,?> row) || !(row.get("data") instanceof ApprovalView view)) return result;
                if ("PENDING".equals(view.status())) {
                    if (!"CAPABILITY_CHANGE_REVIEW".equals(view.action())) return result;
                    ids.add(view.id());
                }
            }
        }
        if (ids.isEmpty() || ids.size() > 20 || new HashSet<>(ids).size() != ids.size()
                || ids.stream().anyMatch(id -> id == null || !ID.matcher(id).matches())) return result;
        var out = new LinkedHashMap<>(result.output());
        if (!openingCard) {
            var enriched = new LinkedHashMap<Object,Object>(decision);
            enriched.put("card", Map.of("tool", TOOL, "arguments", Map.of("approvalIds", List.copyOf(ids))));
            out.put("decision", enriched);
        }
        out.put("nextStep", (openingCard ? "已请求展示卡片，请等待本人决定。" : "支持 MCP Apps 时按 decision.card 展示本人审批卡片。")
                + "卡片不可用或本人选择工作台时，提供 decision.reviewPath。按 decision.resume 回读实际状态，只执行已批准项的 approvedTool。");
        return new McpToolCallResult(true, out, result.runId(), result.traceId(), result.errorCode(), result.publishedName());
    }

    /** Dispatch a fixed read through the original platform permission, status and audit path. */
    Map<String, Object> readArguments(Map<String, Object> arguments) {
        if (!enabled() || arguments.size() != 1 || !(arguments.get("approvalIds") instanceof List<?> ids)
                || ids.isEmpty() || ids.size() > 20 || ids.stream().anyMatch(id -> !(id instanceof String s) || !ID.matcher(s).matches())
                || new HashSet<>(ids).size() != ids.size()) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "approvalIds requires 1–20 distinct approval IDs");
        }
        return ids.size() == 1
                ? Map.of("tool", "reachai_platform_approval_status", "arguments", Map.of("approvalId", ids.get(0)))
                : Map.of("tool", "reachai_platform_approval_group", "arguments", Map.of("approvalIds", List.copyOf(ids)));
    }
}

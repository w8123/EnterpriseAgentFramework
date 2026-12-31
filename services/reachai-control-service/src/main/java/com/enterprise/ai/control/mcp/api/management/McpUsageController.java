package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformProjectDirectory;
import com.enterprise.ai.control.mcp.application.usage.UsageQuery;
import com.enterprise.ai.control.mcp.application.usage.UsageEvidence;
import com.enterprise.ai.control.mcp.application.usage.UsageWindow;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.mcp.application.usage.AiAuditExportService;
import com.enterprise.ai.control.mcp.application.usage.AiCostService;
import com.enterprise.ai.control.mcp.application.usage.AiUsageService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** AI 使用情况: who used AI, with which tool, what they did and how write requests were decided. */
@RestController
@RequestMapping("/api/mcp/usage")
public class McpUsageController {

    private final AiUsageService service;
    private final McpHubManagementAccess access;
    private final AiCostService costService;
    private final AiAuditExportService auditExportService;
    private final PlatformAuthAuditService authAuditService;
    private PlatformProjectDirectory projectDirectory;

    public McpUsageController(AiUsageService service, McpHubManagementAccess access, AiCostService costService,
                              AiAuditExportService auditExportService, PlatformAuthAuditService authAuditService) {
        this.service = service;
        this.access = access;
        this.costService = costService;
        this.auditExportService = auditExportService;
        this.authAuditService = authAuditService;
    }

    @Autowired(required = false)
    void setProjectDirectory(PlatformProjectDirectory projectDirectory) {
        this.projectDirectory = projectDirectory;
    }

    /**
     * 导出审计记录（CSV，Excel 可直接打开）。不含请求、回答和参数内容；导出这件事本身也记一条审计。
     * 登录记录不属于某个业务系统，只有能看全平台的人在不选系统时才导出。
     */
    @GetMapping("/audit-export")
    public ResponseEntity<byte[]> auditExport(HttpServletRequest request,
                                              @RequestParam(required = false) Integer days,
                                              @RequestParam(required = false) String projectCode,
                                         @RequestParam(required = false) Long asOf) {
        PlatformAuthenticatedSession session = access.requireScoped(request, McpHubManagementAccess.READ, projectCode);
        boolean platformWide = !StringUtils.hasText(projectCode) && session.hasGlobalPermission(McpHubManagementAccess.READ);
        AiAuditExportService.Export export = auditExportService.export(UsageWindow.of(days, projectCode, asOf),
                readsRuns(session, projectCode), platformWide && session.hasGlobalPermission(PlatformPermissions.PLATFORM_READ));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("days", export.days());
        details.put("projectCode", export.projectCode() == null ? "ALL" : export.projectCode());
        details.put("rows", export.rows());
        details.put("truncated", export.truncated());
        details.put("notices", export.notices());
        authAuditService.record(session, "AI_USAGE_AUDIT_EXPORTED", "AI_USAGE",
                export.projectCode() == null ? "ALL" : export.projectCode(), details);
        String name = "AI审计记录-" + (export.projectCode() == null ? "全部系统" : export.projectCode()) + "-近"
                + export.days() + "天-" + LocalDate.now() + ".csv";
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"ai-audit.csv\"; filename*=UTF-8''" + encoded)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Audit-Rows", String.valueOf(export.rows()))
                .header("X-Audit-Truncated", String.valueOf(export.truncated()))
                .header("X-Audit-Notices", URLEncoder.encode(String.join(" ", export.notices()), StandardCharsets.UTF_8))
                .header("Access-Control-Expose-Headers", "Content-Disposition, X-Audit-Rows, X-Audit-Truncated, X-Audit-Notices")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(export.csv());
    }

    /** 费用：ReachAI 自己调模型花的 Token 和估算金额；数据来自运行记录，所以同样要能看运行记录。 */
    @GetMapping("/cost")
    public AiCostService.CostReport cost(HttpServletRequest request,
                                         @RequestParam(required = false) Integer days,
                                         @RequestParam(required = false) String projectCode,
                                         @RequestParam(required = false) Long asOf) {
        var session = access.requireScoped(request, PlatformPermissions.RUNOPS_READ, projectCode);
        var window = UsageWindow.of(days, projectCode, asOf);
        return costService.report(window, true, readsMcp(session, window.project()));
    }

    @GetMapping("/routes")
    public java.util.List<Map<String, Object>> routes(HttpServletRequest request,
            @RequestParam(required = false) Integer days, @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) Long asOf) {
        access.requireScoped(request, PlatformPermissions.RUNOPS_READ, projectCode);
        try {
            return costService.decisionRoutes(UsageWindow.of(days, projectCode, asOf), true);
        } catch (RuntimeException failure) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "运行记录暂时读取不到", failure);
        }
    }

    /** Short report for the authenticated platform MCP tool. Console pages use /query. */
    public AiUsageService.Report report(HttpServletRequest request, Integer days, String projectCode) {
        PlatformAuthenticatedSession session = access.requireScoped(request, McpHubManagementAccess.READ, projectCode);
        return service.report(days, projectCode, readsRuns(session, projectCode),
                code -> readsMcp(session, code), registeredProjects(session));
    }

    /** The embedded-chat part comes from run records, so it follows runops:read (global, or for that system). */
    static boolean readsRuns(PlatformAuthenticatedSession session, String projectCode) {
        if (session.hasGlobalPermission(PlatformPermissions.RUNOPS_READ)) {
            return true;
        }
        return StringUtils.hasText(projectCode) && session.hasResourcePermission(
                PlatformPermissions.RUNOPS_READ, "PROJECT", null, projectCode.trim());
    }

    private static boolean readsMcp(PlatformAuthenticatedSession session, String code) {
        return session.hasResourcePermission(McpHubManagementAccess.READ, "PROJECT", null, code);
    }

    private List<AiUsageService.SystemOption> registeredProjects(PlatformAuthenticatedSession session) {
        if (projectDirectory == null || session == null) {
            return List.of();
        }
        try {
            List<AiUsageService.SystemOption> options = new ArrayList<>();
            for (int offset = 0; offset < 500; offset += 100) {
                var page = projectDirectory.listProjects(session, offset, 100);
                if (page == null || !page.getStatusCode().is2xxSuccessful()
                        || !(page.getBody() instanceof Map<?, ?> body)
                        || !(body.get("projects") instanceof List<?> rows)) {
                    break;
                }
                for (Object item : rows) {
                    if (item instanceof Map<?, ?> row && row.get("projectCode") instanceof String code
                            && StringUtils.hasText(code) && (readsMcp(session, code) || readsRuns(session, code))) {
                        String trimmed = code.trim();
                        String name = row.get("name") instanceof String n && StringUtils.hasText(n)
                                ? n.trim()
                                : Objects.toString(row.get("projectCode"), trimmed);
                        options.add(new AiUsageService.SystemOption(trimmed, name));
                    }
                }
                if (!Boolean.TRUE.equals(body.get("hasMore")) || rows.isEmpty()) {
                    break;
                }
            }
            return options;
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    @GetMapping("/range")
    public AiUsageService.Range range(HttpServletRequest request, @RequestParam(defaultValue = "30") int days,
                                      @RequestParam(required = false) String projectCode) {
        var session = access.requireAnyScoped(request, projectCode, McpHubManagementAccess.READ, PlatformPermissions.RUNOPS_READ);
        var window = UsageWindow.of(days, projectCode, null);
        if (!readsMcp(session, window.project())) {
            // A cost-only viewer may see registered projects, never employee connection names.
            return new AiUsageService.Range(window.asOf(), registeredProjects(session));
        }
        return service.range(window, code -> readsMcp(session, code), registeredProjects(session));
    }

    @GetMapping("/query")
    public AiUsageService.Report query(HttpServletRequest request,
            @RequestParam(defaultValue = "30") int days, @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) Long asOf, @RequestParam(defaultValue = "overview") String view,
            @RequestParam(required = false) String keyword, @RequestParam(required = false) String channel,
            @RequestParam(required = false) String sort, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        var session = access.requireScoped(request, McpHubManagementAccess.READ, projectCode);
        if (!UsageQuery.isPageView(view)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown usage view");
        }
        var query = new UsageQuery(view, keyword, channel, sort, page, size);
        return service.query(UsageWindow.of(days, projectCode, asOf), readsRuns(session, projectCode),
                code -> readsMcp(session, code), query, registeredProjects(session));
    }


    @GetMapping("/evidence")
    public UsageEvidence.Page evidence(HttpServletRequest request, @RequestParam UsageEvidence.Kind kind,
            @RequestParam int days, @RequestParam(required = false) String projectCode, @RequestParam long asOf,
            @RequestParam(defaultValue = "false") boolean failures, @RequestParam(required = false) String tool,
            @RequestParam(required = false) Long connectionId, @RequestParam(required = false) Long businessUserId,
            @RequestParam(defaultValue = "false") boolean unassigned, @RequestParam(defaultValue = "0") int offset,
            @RequestParam(required = false) String tenantId, @RequestParam(required = false) String appId,
            @RequestParam(required = false) String userId, @RequestParam(required = false) String globalId) {
        var actor = access.requireScoped(request, McpHubManagementAccess.READ, projectCode);
        if (kind == UsageEvidence.Kind.CHAT && !readsRuns(actor, projectCode)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看运行记录");
        }
        var window = UsageWindow.of(days, projectCode, asOf);
        if (window.asOf() != asOf) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "统计范围已过期，请刷新报表");
        return service.evidence(new UsageEvidence.Query(window, kind, failures, tool, connectionId, businessUserId,
                unassigned, offset), tenantId, appId, userId, globalId);
    }

}

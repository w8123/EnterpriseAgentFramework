package com.enterprise.ai.control.activity;

import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.mcp.api.management.McpHubManagementAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 使用情况 ·「用户操作」: what employees do inside connected business systems. Reading follows the usage page
 * (mcp-hub:read); changing what is collected or recommended to employees needs a manager permission.
 */
@RestController
@RequestMapping("/api/mcp/usage/activity")
public class ActivityConsoleController {

    private final ActivityService service;
    private final ActivityInsightService insightService;
    private final McpHubManagementAccess access;
    private final PlatformAuthAuditService auditService;
    private ControlModelCatalogClient modelCatalogClient;
    private ResourceAccessService resources;

    public ActivityConsoleController(ActivityService service, ActivityInsightService insightService,
                                     McpHubManagementAccess access, PlatformAuthAuditService auditService) {
        this.service = service;
        this.insightService = insightService;
        this.access = access;
        this.auditService = auditService;
    }

    @Autowired
    void setModelAccess(ControlModelCatalogClient modelCatalogClient, ResourceAccessService resources) {
        this.modelCatalogClient = modelCatalogClient;
        this.resources = resources;
    }

    @GetMapping
    public ActivityService.Report report(HttpServletRequest request,
                                         @RequestParam(required = false) Integer days,
                                         @RequestParam(required = false) String projectCode) {
        String normalizedProject = StringUtils.hasText(projectCode) ? project(projectCode) : null;
        access.requireScoped(request, McpHubManagementAccess.READ, normalizedProject);
        return service.report(days, normalizedProject);
    }

    @GetMapping("/settings")
    public ActivityService.Setting setting(HttpServletRequest request, @RequestParam String projectCode) {
        String project = project(projectCode);
        access.requireScoped(request, McpHubManagementAccess.READ, project);
        return service.setting(project);
    }

    @PutMapping("/settings")
    public ActivityService.Setting updateSetting(HttpServletRequest request, @RequestParam String projectCode,
                                                 @RequestBody ActivityService.SettingCommand command) {
        String project = project(projectCode);
        PlatformAuthenticatedSession session = manager(request, project);
        ActivityService.Setting updated = service.updateSetting(project, command, access.actor(session));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("enabled", updated.enabled());
        details.put("captureSearch", updated.captureSearch());
        details.put("hideUserNames", updated.hideUserNames());
        details.put("retentionDays", updated.retentionDays());
        auditService.record(session, "ACTIVITY_SETTING_UPDATED", "ACTIVITY_SETTING", project, details);
        return updated;
    }

    @GetMapping("/insights")
    public List<ActivityInsightService.InsightView> insights(HttpServletRequest request,
                                                             @RequestParam String projectCode) {
        String project = project(projectCode);
        access.requireScoped(request, McpHubManagementAccess.READ, project);
        return insightService.list(project);
    }

    @PostMapping("/insights/generate")
    public ActivityInsightService.Generation generate(HttpServletRequest request, @RequestParam String projectCode,
                                                      @RequestBody(required = false) GenerateCommand command) {
        String project = project(projectCode);
        PlatformAuthenticatedSession session = manager(request, project);
        String modelInstanceId = command == null ? null : command.modelInstanceId();
        authorizeModelForProject(session, project, modelInstanceId);
        ActivityInsightService.Generation generation = insightService.generate(project,
                command == null ? null : command.days(),
                modelInstanceId,
                access.actor(session));
        auditService.record(session, "ACTIVITY_INSIGHTS_GENERATED", "ACTIVITY_INSIGHT", project,
                Map.of("days", generation.days(), "events", generation.events(), "ai", generation.ai()));
        return generation;
    }

    @PutMapping("/insights/{id}")
    public ActivityInsightService.InsightView updateInsight(HttpServletRequest request, @RequestParam String projectCode,
                                                            @PathVariable Long id,
                                                            @RequestBody ActivityInsightService.InsightCommand command) {
        String project = project(projectCode);
        PlatformAuthenticatedSession session = manager(request, project);
        ActivityInsightService.InsightView view = insightService.update(project, id, command, access.actor(session));
        auditService.record(session, "ACTIVITY_INSIGHT_UPDATED", "ACTIVITY_INSIGHT", String.valueOf(id),
                Map.of("projectCode", project, "status", view.status()));
        return view;
    }

    @DeleteMapping("/insights/{id}")
    public Map<String, Object> deleteInsight(HttpServletRequest request, @RequestParam String projectCode,
                                             @PathVariable Long id) {
        String project = project(projectCode);
        PlatformAuthenticatedSession session = manager(request, project);
        insightService.delete(project, id);
        auditService.record(session, "ACTIVITY_INSIGHT_DELETED", "ACTIVITY_INSIGHT", String.valueOf(id),
                Map.of("projectCode", project));
        return Map.of("deleted", true);
    }

    private PlatformAuthenticatedSession manager(HttpServletRequest request, String projectCode) {
        access.requireScoped(request, McpHubManagementAccess.READ, projectCode);
        return access.requireAnyScoped(request, projectCode,
                McpHubManagementAccess.MANAGE_WRITE_APPROVALS,
                McpHubManagementAccess.MANAGE_EMPLOYEE_CONNECTIONS);
    }

    void authorizeModelForProject(PlatformAuthenticatedSession session, String project, String modelInstanceId) {
        if (!StringUtils.hasText(modelInstanceId)) {
            return;
        }
        if (modelCatalogClient == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "模型目录服务不可用，无法校验模型归属");
        }
        ResponseEntity<Map<String, Object>> owner = modelCatalogClient.get(modelInstanceId.trim());
        if (owner == null || owner.getStatusCode().value() == 404) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "所选模型不存在");
        }
        if (!owner.getStatusCode().is2xxSuccessful() || owner.getBody() == null
                || !Integer.valueOf(200).equals(owner.getBody().get("code"))
                || !(owner.getBody().get("data") instanceof Map<?, ?> model)
                || !modelInstanceId.trim().equals(model.get("id"))
                || !"LLM".equals(model.get("modelType")) || !"ACTIVE".equals(model.get("status"))
                || !model.containsKey("projectCode")) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法校验模型归属");
        }
        Object rawProject = model.get("projectCode");
        boolean independent = rawProject == null || rawProject instanceof String s && s.isBlank();
        boolean allowed = independent
                ? session.hasGlobalPermission(PlatformPermissions.MODEL_MANAGE)
                    || resources.allows(session, "MODEL", modelInstanceId.trim(), "USE")
                : project.equals(rawProject)
                    && session.hasResourcePermission(PlatformPermissions.MODEL_READ, "PROJECT", null, project);
        if (!allowed) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号没有所选模型的使用权限");
        }
    }

    private static String project(String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先选择业务系统");
        }
        return ActivityIngressController.normalizeProjectCode(projectCode);
    }

    public record GenerateCommand(Integer days, String modelInstanceId) {
    }
}

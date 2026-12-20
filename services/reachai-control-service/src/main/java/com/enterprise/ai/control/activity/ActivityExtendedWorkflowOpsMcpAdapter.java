package com.enterprise.ai.control.activity;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.mcp.api.management.McpHubManagementAccess;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedWorkflowOpsPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Owning-module adapter for inspecting and generating employee-activity insights
 * through {@link ActivityConsoleController}.
 */
@Component
@RequiredArgsConstructor
final class ActivityExtendedWorkflowOpsMcpAdapter implements McpPlatformExtendedWorkflowOpsPort.ActivityInsightDelegate {

    private final ActivityConsoleController controller;
    private final McpHubManagementAccess access;
    private final PlatformDelegatedRequestScope scope;

    @Override
    public ResponseEntity<?> inspectInsights(PlatformAuthenticatedSession actor,
                                             String projectCode,
                                             Map<String, Object> arguments) {
        return scope.run(actor, request -> {
            String normalizedProject = ActivityIngressController.normalizeProjectCode(projectCode);
            access.requireScoped(request, McpHubManagementAccess.READ, normalizedProject);
            access.requireAnyScoped(request, normalizedProject,
                    McpHubManagementAccess.MANAGE_WRITE_APPROVALS,
                    McpHubManagementAccess.MANAGE_EMPLOYEE_CONNECTIONS);

            ActivityService.Setting setting = controller.setting(request, normalizedProject);
            List<ActivityInsightService.InsightView> insights = controller.insights(request, normalizedProject);
            List<Map<String, Object>> insightDigest = new ArrayList<>();
            if (insights != null) {
                for (ActivityInsightService.InsightView view : insights) {
                    // Omit usedCount so passive employee clicks do not invalidate a pending review.
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", view.id());
                    item.put("kind", view.kind());
                    item.put("status", view.status());
                    item.put("updatedAt", view.updatedAt());
                    insightDigest.add(item);
                }
            }

            Map<String, Object> state = new LinkedHashMap<>();
            state.put("projectCode", normalizedProject);
            state.put("setting", setting);
            state.put("insights", insightDigest);
            return ResponseEntity.ok(state);
        });
    }

    @Override
    public ResponseEntity<?> generateInsights(PlatformAuthenticatedSession actor,
                                              String projectCode,
                                              Map<String, Object> arguments) {
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        Integer days = args.get("days") instanceof Number n ? n.intValue() : null;
        String modelInstanceId = args.get("modelInstanceId") instanceof String s && !s.isBlank() ? s.trim() : null;
        return scope.run(actor, request -> {
            access.requireScoped(request, McpHubManagementAccess.READ,
                    ActivityIngressController.normalizeProjectCode(projectCode));
            return ResponseEntity.ok(controller.generate(
                    request,
                    projectCode,
                    new ActivityConsoleController.GenerateCommand(days, modelInstanceId)));
        });
    }
}

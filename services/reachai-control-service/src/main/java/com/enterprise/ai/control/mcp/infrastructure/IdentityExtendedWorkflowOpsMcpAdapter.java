package com.enterprise.ai.control.mcp.infrastructure;

import com.enterprise.ai.control.identity.BusinessUserDirectoryController;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedWorkflowOpsPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Primary {@link McpPlatformExtendedWorkflowOpsPort} implementation in {@code mcp.infrastructure}:
 * executes Business User directory inspection and updates via {@link BusinessUserDirectoryController}
 * and delegates Page Copilot, Activity Insight, and Runtime operations to their owning-module
 * sub-adapters without introducing cross-module cycles.
 */
@Component
@RequiredArgsConstructor
final class IdentityExtendedWorkflowOpsMcpAdapter implements McpPlatformExtendedWorkflowOpsPort {

    private static final int PAGE_SIZE = 200;
    private static final int MAX_SCAN_PAGES = 50;

    private final BusinessUserDirectoryController businessUsers;
    private final PlatformDelegatedRequestScope scope;
    private final ObjectMapper objectMapper;
    private final PageCopilotDelegate pageCopilot;
    private final ActivityInsightDelegate activityInsight;
    private final RuntimeWorkflowOpsDelegate runtimeWorkflowOps;

    @Override
    public ResponseEntity<?> call(PlatformAuthenticatedSession actor,
                                  Operation operation,
                                  String primaryId,
                                  String secondaryId,
                                  Map<String, Object> arguments) {
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        return switch (operation) {
            case PAGE_COPILOT_INSPECT -> pageCopilot.inspectProject(actor, parsePositiveLong(primaryId, "projectId"), args);
            case PAGE_COPILOT_PROVISION -> pageCopilot.provision(actor, parsePositiveLong(primaryId, "projectId"), args);
            case ACTIVITY_INSIGHTS_INSPECT -> activityInsight.inspectInsights(actor, primaryId, args);
            case ACTIVITY_INSIGHTS_GENERATE -> activityInsight.generateInsights(actor, primaryId, args);
            case BUSINESS_USER_INSPECT -> inspectBusinessUser(actor, parsePositiveLong(primaryId, "businessUserId"), secondaryId);
            case BUSINESS_USER_UPDATE -> updateBusinessUser(actor, parsePositiveLong(primaryId, "businessUserId"), args);
            case WORKFLOW_SDK_PARAM_INSPECT,
                 WORKFLOW_SDK_PARAM_UPDATE,
                 WORKFLOW_EXTERNAL_API_KEYS_INSPECT,
                 WORKFLOW_EXTERNAL_API_KEY_REVOKE,
                 FLOW_EVOLUTION_OVERVIEW,
                 FLOW_EVOLUTION_EXPERIENCE_LIST,
                 FLOW_EVOLUTION_SOP_PREVIEW,
                 FLOW_EVOLUTION_SOP_EFFECTS,
                 EVAL_EVALUATOR_SUITE_CREATE -> runtimeWorkflowOps.callRuntime(
                    actor, operation, primaryId, secondaryId, args);
        };
    }

    private ResponseEntity<?> inspectBusinessUser(PlatformAuthenticatedSession actor,
                                                  long businessUserId,
                                                  String tenantId) {
        requireGlobalBusinessUserManage(actor);
        String effectiveTenant = (tenantId == null || tenantId.isBlank()) ? "default" : tenantId.trim();
        return scope.run(actor, request -> {
            for (int page = 1; page <= MAX_SCAN_PAGES; page++) {
                ResponseEntity<BusinessUserDirectoryController.PageResult<BusinessUserDirectoryController.BusinessUserView>> pageRes =
                        businessUsers.listBusinessUsers(request, page, PAGE_SIZE, effectiveTenant, null, null);
                if (pageRes == null) {
                    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
                }
                if (!pageRes.getStatusCode().is2xxSuccessful() || pageRes.getBody() == null) {
                    return pageRes;
                }
                List<BusinessUserDirectoryController.BusinessUserView> records = pageRes.getBody().records();
                if (records != null) {
                    for (BusinessUserDirectoryController.BusinessUserView item : records) {
                        if (item != null && Objects.equals(item.id(), businessUserId)) {
                            return ResponseEntity.ok(item);
                        }
                    }
                }
                if (records == null || records.size() < PAGE_SIZE
                        || (long) page * PAGE_SIZE >= pageRes.getBody().total()) {
                    break;
                }
            }
            return ResponseEntity.notFound().build();
        });
    }

    private ResponseEntity<?> updateBusinessUser(PlatformAuthenticatedSession actor,
                                                 long businessUserId,
                                                 Map<String, Object> changes) {
        requireGlobalBusinessUserManage(actor);
        BusinessUserDirectoryController.BusinessUserUpdateCommand cmd = objectMapper.convertValue(
                changes, BusinessUserDirectoryController.BusinessUserUpdateCommand.class);
        return scope.run(actor, request -> businessUsers.updateBusinessUser(request, businessUserId, cmd));
    }

    private static void requireGlobalBusinessUserManage(PlatformAuthenticatedSession actor) {
        if (actor == null || actor.user() == null || actor.user().getId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session is required");
        }
        boolean wildcard = actor.permissions() != null && actor.permissions().contains(PlatformPermissions.ALL);
        boolean authorized = wildcard || (actor.hasGlobalPermission(PlatformPermissions.BUSINESS_USER_READ)
                && actor.hasGlobalPermission(PlatformPermissions.BUSINESS_USER_MANAGE));
        if (!authorized) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "global business user read and manage permissions are required");
        }
    }

    private static long parsePositiveLong(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        try {
            long val = Long.parseLong(raw.trim());
            if (val <= 0) {
                throw new IllegalArgumentException(field + " must be positive");
            }
            return val;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(field + " must be numeric");
        }
    }
}

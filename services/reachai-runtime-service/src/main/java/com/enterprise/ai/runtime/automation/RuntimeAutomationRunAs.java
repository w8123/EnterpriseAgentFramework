package com.enterprise.ai.runtime.automation;

import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.AutomationRunAsRequest;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.AutomationRunAsResolution;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Objects;

/** Explicit unattended delegation. A failed check never changes which principal is used. */
@Component
@RequiredArgsConstructor
@Slf4j
class RuntimeAutomationRunAs {
    static final String SERVICE_ACCOUNT = "SERVICE_ACCOUNT";
    static final String EMPLOYEE = "EMPLOYEE";
    static final String DENIED = "DENIED";

    private final RuntimeControlCatalogClient controlClient;

    Decision decide(RuntimeAutomationEntity automation, RuntimeAutomationVersionEntity version) {
        if (!pinned(version)) return denied("AUTOMATION_REAUTHORIZE_REQUIRED");
        Decision decision = resolve(automation, version);
        if (decision.identity() != null && !Objects.equals(version.getPrincipalId(), principal(automation, decision))) {
            return denied("AUTOMATION_ACCOUNT_CHANGED");
        }
        return decision;
    }

    static boolean pinned(RuntimeAutomationVersionEntity version) {
        if (version == null || !StringUtils.hasText(authorizedBy(version)) || !StringUtils.hasText(version.getPrincipalId())) {
            return false;
        }
        return Boolean.TRUE.equals(version.getRequireEmployee()) ? EMPLOYEE.equals(version.getPrincipalType())
                : Boolean.FALSE.equals(version.getRequireEmployee()) && SERVICE_ACCOUNT.equals(version.getPrincipalType());
    }

    static String principal(RuntimeAutomationEntity plan, Decision decision) {
        if (SERVICE_ACCOUNT.equals(decision.mode())) return "automation:" + plan.getAutomationKey();
        return "employee:" + RuntimeAutomationWebhookSupport.sha256Hex(String.join("\n",
                plan.getTenantId(), plan.getProjectCode(), decision.externalUserId()));
    }

    Decision resolve(RuntimeAutomationEntity automation, RuntimeAutomationVersionEntity version) {
        String actor = authorizedBy(version);
        if (!StringUtils.hasText(actor) || !StringUtils.hasText(automation.getProjectCode())) {
            return denied("AUTOMATION_RUN_AS_INVALID");
        }
        boolean employee = Boolean.TRUE.equals(version.getRequireEmployee());
        AutomationRunAsResolution resolution;
        try {
            resolution = controlClient.resolveAutomationRunAs(new AutomationRunAsRequest(
                    automation.getTenantId(), actor, automation.getProjectId(), automation.getProjectCode(),
                    version.getTargetType(), employee ? EMPLOYEE : SERVICE_ACCOUNT));
        } catch (RuntimeException unavailable) {
            log.warn("[Automation] run-as lookup failed for {}: {}",
                    automation.getAutomationKey(), unavailable.getClass().getSimpleName());
            return denied("AUTOMATION_RUN_AS_UNAVAILABLE");
        }
        if (resolution == null) return denied("AUTOMATION_RUN_AS_UNAVAILABLE");
        if (!resolution.resolved() && !"SERVICE_AUTHORIZED".equals(resolution.code())) return denied(resolution.code());
        if (!Objects.equals(automation.getTenantId(), resolution.tenantId())) return denied("AUTOMATION_RUN_AS_INVALID");
        if (!employee && "SERVICE_AUTHORIZED".equals(resolution.code())) {
            return new Decision(WorkflowExecutionIdentity.fromAutomation(
                    automation.getTenantId(), automation.getProjectId(), automation.getProjectCode(),
                    version.getPrincipalId()), SERVICE_ACCOUNT, resolution.code(), null);
        }
        if (!employee || !resolution.resolved() || !StringUtils.hasText(resolution.externalUserId())) {
            return denied("AUTOMATION_RUN_AS_INVALID");
        }
        return new Decision(WorkflowExecutionIdentity.fromAutomationEmployee(
                resolution.tenantId(), automation.getProjectId(), automation.getProjectCode(), resolution.externalUserId(),
                resolution.roles()), EMPLOYEE, resolution.code(), resolution.externalUserId());
    }

    private static Decision denied(String reason) {
        return new Decision(null, DENIED, reason, null);
    }

    static String authorizedBy(RuntimeAutomationVersionEntity version) {
        return version.getRunAsUserId();
    }

    static String serviceAccountHint(String reason) {
        return "此计划仅使用服务账号，不能以员工身份执行。请核对目标是否支持无人值守运行。";
    }

    record Decision(WorkflowExecutionIdentity identity, String mode, String reason, String externalUserId) {}
}

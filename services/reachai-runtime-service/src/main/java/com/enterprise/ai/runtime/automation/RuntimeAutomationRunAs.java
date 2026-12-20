package com.enterprise.ai.runtime.automation;

import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.AutomationRunAsRequest;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.AutomationRunAsResolution;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * An Automation runs as the employee who authorized its pinned version, in that person's account of the
 * target business system. Control re-checks the runtime user mapping and the business account before
 * every run. An unresolved identity is reported as a service account. Employee-only versions
 * stop before dispatch, while other versions may run with the service account's permissions.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class RuntimeAutomationRunAs {

    static final String SERVICE_ACCOUNT = "SERVICE_ACCOUNT";
    static final String EMPLOYEE = "EMPLOYEE";

    private final RuntimeControlCatalogClient controlClient;

    Decision decide(RuntimeAutomationEntity automation, RuntimeAutomationVersionEntity version) {
        WorkflowExecutionIdentity serviceAccount = WorkflowExecutionIdentity.fromAutomation(
                automation.getTenantId(), automation.getProjectId(), automation.getProjectCode(),
                version.getPrincipalId());
        String actor = authorizedBy(version);
        if (!StringUtils.hasText(actor) || !StringUtils.hasText(automation.getProjectCode())) {
            return new Decision(serviceAccount, SERVICE_ACCOUNT, "AUTOMATION_RUN_AS_INVALID", null);
        }
        AutomationRunAsResolution resolution;
        try {
            resolution = controlClient.resolveAutomationRunAs(new AutomationRunAsRequest(
                    automation.getTenantId(), actor, automation.getProjectId(),
                    automation.getProjectCode()));
        } catch (RuntimeException unavailable) {
            log.warn("[Automation] run-as lookup failed for {}: {}",
                    automation.getAutomationKey(), unavailable.getClass().getSimpleName());
            return new Decision(serviceAccount, SERVICE_ACCOUNT, "AUTOMATION_RUN_AS_UNAVAILABLE", null);
        }
        if (resolution == null || !resolution.resolved() || !StringUtils.hasText(resolution.externalUserId())) {
            return new Decision(serviceAccount, SERVICE_ACCOUNT,
                    resolution == null ? "AUTOMATION_RUN_AS_UNAVAILABLE" : resolution.code(), null);
        }
        WorkflowExecutionIdentity employee = WorkflowExecutionIdentity.fromAutomationEmployee(
                StringUtils.hasText(resolution.tenantId()) ? resolution.tenantId() : automation.getTenantId(),
                automation.getProjectId(), automation.getProjectCode(), resolution.externalUserId(),
                resolution.roles());
        return new Decision(employee, EMPLOYEE, resolution.code(), resolution.externalUserId());
    }

    static String authorizedBy(RuntimeAutomationVersionEntity version) {
        // Preserve the effective identity of versions predating explicit authorization.
        return StringUtils.hasText(version.getRunAsUserId()) ? version.getRunAsUserId() : version.getCreatedBy();
    }

    /** Plain-language reason a service-account run could not act as an employee. */
    static String serviceAccountHint(String reason) {
        String why = switch (reason == null ? "" : reason) {
            case "AUTOMATION_RUN_AS_NO_MAPPING" ->
                    "该版本的执行授权人，在这个业务系统里还没有「运行时用户映射」";
            case "AUTOMATION_RUN_AS_AMBIGUOUS" ->
                    "该版本的执行授权人，在这个业务系统里映射了不止一个账号，无法确定用哪一个";
            case "AUTOMATION_RUN_AS_ACCOUNT_INACTIVE" ->
                    "该版本的执行授权人映射的业务账号已停用或未同步";
            case "AUTOMATION_RUN_AS_UNAVAILABLE" -> "运行时暂时查不到运行身份";
            default -> "这个自动化没有可用的员工身份";
        };
        return "这一步需要员工身份，但本次自动化只能用服务账号运行：" + why
                + "。请平台管理员在「身份与权限 → 运行时用户映射」里为他绑定业务系统账号，或由有账号的维护人显式重新授权并启用新版本。";
    }

    record Decision(WorkflowExecutionIdentity identity, String mode, String reason, String externalUserId) {
    }
}

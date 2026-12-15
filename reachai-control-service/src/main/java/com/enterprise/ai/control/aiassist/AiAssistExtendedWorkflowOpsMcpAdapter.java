package com.enterprise.ai.control.aiassist;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedWorkflowOpsPort;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Owning-module adapter for Page Copilot inspection and owner-approved provisioning
 * through {@link ControlAiAssistProjectProvisioningController}.
 */
@Component
@RequiredArgsConstructor
final class AiAssistExtendedWorkflowOpsMcpAdapter implements McpPlatformExtendedWorkflowOpsPort.PageCopilotDelegate {

    private final ControlAiAssistProjectProvisioningController provisioningController;
    private final CapabilityProjectOnboardingClient capabilityClient;
    private final RuntimeProxyClient runtimeClient;
    private final PlatformDelegatedRequestScope scope;

    @Override
    public ResponseEntity<?> inspectProject(PlatformAuthenticatedSession actor,
                                            long projectId,
                                            Map<String, Object> arguments) {
        return scope.run(actor, request -> {
            try {
                Map<String, Object> project = capabilityClient.getProjectById(projectId);
                requireProvisionPermissions(request, projectId, project);
                String projectCode = String.valueOf(project.get("projectCode")).trim();
                String keySlug = ControlProjectAgentProvisioningService.pageCopilotKeySlug(projectCode, projectId);

                String existingAgentId = null;
                Object existingActiveConfigVersionId = null;
                Object existingEnabled = null;
                ResponseEntity<Object> agentsRes = runtimeClient.listAgents(projectId, projectCode);
                if (agentsRes != null && agentsRes.getStatusCode().is2xxSuccessful()
                        && agentsRes.getBody() instanceof Collection<?> items) {
                    for (Object raw : items) {
                        if (raw instanceof Map<?, ?> agent
                                && Objects.equals(keySlug, stringOrNull(agent.get("keySlug")))) {
                            existingAgentId = stringOrNull(agent.get("id"));
                            existingActiveConfigVersionId = agent.get("activeConfigVersionId");
                            existingEnabled = agent.get("enabled");
                            break;
                        }
                    }
                }

                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("projectId", projectId);
                summary.put("projectCode", projectCode);
                summary.put("name", stringOrNull(project.get("name")));
                summary.put("projectKind", stringOrNull(project.get("projectKind")));
                summary.put("environment", stringOrNull(project.get("environment")));
                summary.put("sdkRegistrationStatus", stringOrNull(project.get("sdkRegistrationStatus")));
                summary.put("keySlug", keySlug);
                summary.put("existingAgentId", existingAgentId);
                summary.put("existingActiveConfigVersionId", existingActiveConfigVersionId);
                summary.put("existingEnabled", existingEnabled);
                return ResponseEntity.ok(summary);
            } catch (FeignException.NotFound notFound) {
                return ResponseEntity.notFound().build();
            }
        });
    }

    @Override
    public ResponseEntity<?> provision(PlatformAuthenticatedSession actor,
                                       long projectId,
                                       Map<String, Object> arguments) {
        Map<String, Object> body = arguments == null ? Map.of() : arguments;
        return scope.run(actor, request -> {
            try {
                Map<String, Object> project = capabilityClient.getProjectById(projectId);
                requireProvisionPermissions(request, projectId, project);
                return provisioningController.provision(projectId, body, request);
            } catch (FeignException.NotFound notFound) {
                return ResponseEntity.notFound().build();
            }
        });
    }

    private static void requireProvisionPermissions(HttpServletRequest request,
                                                    long projectId,
                                                    Map<String, Object> project) {
        ControlAiAssistProjectController.requireProjectPermission(
                request, projectId, project, PlatformPermissions.PLATFORM_READ);
        ControlAiAssistProjectController.requireProjectPermission(
                request, projectId, project, PlatformPermissions.PLATFORM_WRITE);
        ControlAiAssistProjectController.requireProjectPermission(
                request, projectId, project, PlatformPermissions.AGENT_READ);
        ControlAiAssistProjectController.requireProjectPermission(
                request, projectId, project, PlatformPermissions.AGENT_WRITE);
        ControlAiAssistProjectController.requireProjectPermission(
                request, projectId, project, PlatformPermissions.AGENT_PUBLISH);
    }

    private static String stringOrNull(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }
}

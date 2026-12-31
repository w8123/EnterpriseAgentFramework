package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.resources.SdkAgentDependencies;
import com.enterprise.ai.common.resources.SdkAgentDependencies.Method;
import com.enterprise.ai.common.resources.SdkAgentDependencies.Workflow;
import com.enterprise.ai.control.resources.GrantedProjectModelCatalog;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.resources.ProjectResourceGrants;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@RestController
@RequiredArgsConstructor
public class SdkAgentReadinessController {
    private final RuntimeManagementAccess access;
    private final RuntimeProxyClient runtime;
    private final RuntimeAgentDraftGateway drafts;
    private final CapabilityProjectOnboardingClient capabilities;
    private final ProjectResourceGrants grants;
    private final GrantedProjectModelCatalog models;

    public record Model(String alias, String status) { }
    public record Readiness(String agentId, Long projectId, String projectCode, long sourceRevision, String configStatus,
                            boolean enabled, Model model, List<Workflow> workflows) { }

    @GetMapping("/api/agents/{agentId}/sdk-readiness")
    public ResponseEntity<Readiness> readiness(@PathVariable String agentId) {
        var session = access.require(PlatformPermissions.AGENT_READ);
        var response = runtime.getAgent(agentId);
        if (response == null) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        if (!response.getStatusCode().is2xxSuccessful()) throw new ResponseStatusException(response.getStatusCode());
        if (!(response.getBody() instanceof Map<?, ?> agent) || !agentId.equals(agent.get("id"))
                || !(agent.get("projectId") instanceof Number project) || !(agent.get("projectCode") instanceof String code))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        long id = project.longValue();
        access.requireProject(session, PlatformPermissions.AGENT_READ, id, code);
        access.requireProject(session, PlatformPermissions.WORKFLOW_READ, id, code);
        access.requireProject(session, PlatformPermissions.PLATFORM_READ, id, code);
        if (!"SDK".equals(agent.get("definitionAuthority"))) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var facts = drafts.sdkDependencies(agentId, id, code, session);
        if (facts == null || !agentId.equals(facts.agentId()) || !Objects.equals(id, facts.projectId())
                || !code.equals(facts.projectCode())) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        var states = unresolvedMethodStates(id, facts.workflows());
        var workflows = facts.workflows().stream().map(flow -> new Workflow(flow.code(), flow.id(), flow.name(), flow.revision(),
                flow.status(), flow.activeVersion(), flow.pinnedByActiveAgent(), flow.pinnedVersions(), flow.methods().stream().map(method ->
                    "NOT_READY".equals(method.status()) ? new Method(method.nodeId(), method.reference(),
                            states.getOrDefault(method.reference(), "UNKNOWN"), method.implementationRevision()) : method).toList())).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Readiness(agentId, id, code,
                facts.sourceRevision(), facts.configStatus(), facts.enabled(), new Model(facts.modelAlias(), modelStatus(facts)), workflows));
    }

    private String modelStatus(SdkAgentDependencies facts) {
        try {
            String granted = grants.requireDefinitionModel(facts.projectId(), facts.projectCode(), facts.modelAlias());
            if (!granted.equals(facts.modelTarget())) return "GRANT_CHANGED";
            models.resolveGrantedProjectModel(facts.projectCode(), granted);
            return "AVAILABLE";
        } catch (ResponseStatusException denied) {
            if (denied.getStatusCode().value() == 403) return "NOT_GRANTED";
            throw denied;
        } catch (IllegalArgumentException unavailable) {
            return "UNAVAILABLE";
        } catch (FeignException unavailable) {
            return Set.of(404, 410).contains(unavailable.status()) ? "UNAVAILABLE" : "UNKNOWN";
        }
    }

    private Map<String, String> unresolvedMethodStates(long projectId, List<Workflow> workflows) {
        List<String> names = workflows.stream().flatMap(flow -> flow.methods().stream())
                .filter(method -> "NOT_READY".equals(method.status())).map(Method::reference).distinct().toList();
        var states = new HashMap<String, String>();
        for (int offset = 0; offset < names.size(); offset += 50) {
            var batch = names.subList(offset, Math.min(offset + 50, names.size()));
            try {
                var result = capabilities.getBusinessMethodStates(projectId, batch);
                if (result == null || !(result.get("projectId") instanceof Number owner) || owner.longValue() != projectId
                        || !(result.get("items") instanceof List<?> rows)) continue;
                for (var item : rows) {
                    if (item instanceof Map<?, ?> row && row.get("name") instanceof String name && batch.contains(name)
                            && row.get("state") instanceof String state) {
                        // Accepted in the owner catalog, but the exact source or implementation pin is not ready.
                        states.put(name, switch (state) {
                            case "ACCEPTED" -> "CONTRACT_MISMATCH";
                            case "PENDING_REVIEW", "NOT_SYNCED", "DISABLED" -> state;
                            default -> "UNKNOWN";
                        });
                    }
                }
            } catch (FeignException unavailable) {
                // Preserve the remaining dependency facts; absent evidence is explicitly UNKNOWN.
            }
        }
        return states;
    }
}

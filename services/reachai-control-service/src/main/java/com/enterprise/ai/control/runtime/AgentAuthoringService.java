package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.normalizedLong;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.normalizedText;

/** Platform-session authoring shared by the HTTP console and the delegated MCP actor. */
@Service
@RequiredArgsConstructor
final class AgentAuthoringService {
    private final RuntimeProxyClient runtimeProxyClient;
    private final RuntimeManagementAccess runtimeManagementAccess;
    private final RuntimeAgentBindingGuard agentBindingGuard;
    private final RuntimeAgentDraftGateway agentDraftGateway;

    private record AgentDraftOwner(PlatformAuthenticatedSession session, Long projectId, String projectCode) {}

    ResponseEntity<Object> createAgent(Map<String, Object> body) {
        var actor = runtimeManagementAccess.require(PlatformPermissions.AGENT_WRITE);
        runtimeManagementAccess.requireCreate(actor, PlatformPermissions.AGENT_WRITE, body);
        return runtimeManagementAccess.decorate(actor, "AGENT", runtimeProxyClient.createAgent(body), true);
    }

    ResponseEntity<Object> updateAgent(String id,
                                              Map<String, Object> body) {
        PlatformAuthenticatedSession session = runtimeManagementAccess.require(PlatformPermissions.AGENT_WRITE);
        ResponseEntity<Object> current = runtimeProxyClient.getAgent(id);
        runtimeManagementAccess.requireResponseProject(session, PlatformPermissions.AGENT_WRITE, current);
        if (!current.getStatusCode().is2xxSuccessful()) return current;
        if (body != null && (body.containsKey("projectId") || body.containsKey("projectCode"))) {
            runtimeManagementAccess.checkAssignment(session, PlatformPermissions.AGENT_WRITE, current.getBody(), body);
        }
        agentBindingGuard.requireProjectMigrationAllowed(id, body);
        return runtimeProxyClient.updateAgent(id, body);
    }

    ResponseEntity<Object> deleteAgent(String id) {
        PlatformAuthenticatedSession session = runtimeManagementAccess.require(PlatformPermissions.AGENT_DELETE);
        ResponseEntity<Object> current = runtimeProxyClient.getAgent(id);
        runtimeManagementAccess.requireResponseProject(session, PlatformPermissions.AGENT_DELETE, current);
        if (!current.getStatusCode().is2xxSuccessful()) return current;
        var result = runtimeProxyClient.deleteAgent(id);
        runtimeManagementAccess.retire("AGENT", id, result);
        return result;
    }

    ResponseEntity<Object> listAgentConfigVersions(String agentId) {
        PlatformAuthenticatedSession session = runtimeManagementAccess.require(PlatformPermissions.AGENT_READ);
        ResponseEntity<Object> current = runtimeProxyClient.getAgent(agentId);
        if (current == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        runtimeManagementAccess.requireResponseProject(session, PlatformPermissions.AGENT_READ, current);
        if (!current.getStatusCode().is2xxSuccessful()) return current;
        return runtimeProxyClient.listAgentConfigVersions(agentId);
    }

    ResponseEntity<Object> detail(String agentId, Long versionId) {
        authorizeAgentDraft(agentId, PlatformPermissions.AGENT_READ);
        return runtimeProxyClient.agentVersion(agentId, versionId);
    }

    ResponseEntity<Object> history(String agentId, int page, int size) {
        authorizeAgentDraft(agentId, PlatformPermissions.AGENT_READ);
        return runtimeProxyClient.agentHistory(agentId, page, size);
    }

    ResponseEntity<Object> platformAgentDraftContext(String agentId) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_READ);
        return verifyAgentDraftResponse(agentId, owner, agentDraftGateway.context(
                agentId, owner.projectId(), owner.projectCode(), owner.session()));
    }

    ResponseEntity<Object> platformAgentConfigVersions(String agentId) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_READ);
        ResponseEntity<Object> response = agentDraftGateway.versions(
                agentId, owner.projectId(), owner.projectCode(), owner.session());
        if (response == null) return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        if (!response.getStatusCode().is2xxSuccessful()) return response;
        if (!(response.getBody() instanceof Map<?, ?> result) || !agentId.equals(result.get("agentId"))
                || !result.containsKey("projectId") || !result.containsKey("projectCode")
                || result.get("projectId") != null && !(result.get("projectId") instanceof Number)
                || result.get("projectCode") != null && !(result.get("projectCode") instanceof String)
                || !Objects.equals(owner.projectId(), normalizedLong(result.get("projectId")))
                || !Objects.equals(owner.projectCode(), normalizedText(result.get("projectCode")))
                || !(result.get("versions") instanceof List<?> versions)) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(versions);
    }

    ResponseEntity<Object> platformAgentPublicationContext(String agentId,
                                                                  Long versionId,
                                                                  String revision) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_PUBLISH);
        runtimeManagementAccess.requireAction(owner.session(), PlatformPermissions.AGENT_READ, agentId, owner.projectId(), owner.projectCode());
        return verifyAgentDraftResponse(agentId, owner, agentDraftGateway.publicationContext(
                agentId, owner.projectId(), owner.projectCode(), revision, versionId, owner.session()));
    }

    ResponseEntity<Object> platformAgentPublishApproved(HttpServletRequest request, String agentId, Long versionId,
                                                        String revision, Long projectId, String projectCode,
                                                        Map<String, Long> workflowVersions, String businessDigest) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_PUBLISH);
        runtimeManagementAccess.requireAction(owner.session(), PlatformPermissions.AGENT_READ, agentId, owner.projectId(), owner.projectCode());
        if (!Objects.equals(projectId, owner.projectId()) || !Objects.equals(projectCode, owner.projectCode())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("code", "AGENT_DRAFT_CHANGED"));
        }
        return publishChecked(request, owner, agentId, versionId, revision, workflowVersions, businessDigest);
    }

    private ResponseEntity<Object> publishChecked(HttpServletRequest request, AgentDraftOwner owner, String agentId,
                                                  Long versionId, String revision, Map<String, Long> versions,
                                                  String businessDigest) {
        agentBindingGuard.revalidateForPublish(request, agentId, versionId);
        var response = businessDigest == null ? agentDraftGateway.publishApproved(
                agentId, owner.projectId(), owner.projectCode(), revision, versionId, versions, owner.session())
                : agentDraftGateway.publishReviewed(agentId, owner.projectId(), owner.projectCode(), revision, versionId,
                        versions, owner.session(), businessDigest);
        return verifyAgentDraftResponse(agentId, owner, response);
    }

    ResponseEntity<Object> saveAgentDraftIfUnchanged(HttpServletRequest request,
                                                            String agentId,
                                                            Map<String, Object> body) {
        if (body == null || !Set.of("baseRevision", "changes", "identity").containsAll(body.keySet())
                || !(body.get("baseRevision") instanceof String revision) || !revision.matches("[a-f0-9]{64}")
                || !(body.get("changes") instanceof Map<?, ?> raw) || raw.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Agent draft revision and changes are required");
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        for (var entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Agent draft fields must be strings");
            }
            changes.put(key, entry.getValue());
        }
        ResponseEntity<Object> response = body.containsKey("identity")
                ? saveEditor(request, agentId, revision, changes, body.get("identity"))
                : platformAgentDraftSave(request, agentId, revision, changes);
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    private ResponseEntity<Object> saveEditor(HttpServletRequest request, String agentId, String revision,
                                              Map<String, Object> changes, Object raw) {
        if (!(raw instanceof Map<?, ?> fields)
                || !fields.keySet().equals(Set.of("name", "description", "allowedRoles", "projectId", "projectCode"))
                || !(fields.get("name") instanceof String)
                || !(fields.get("allowedRoles") instanceof List<?> roles) || roles.stream().anyMatch(r -> !(r instanceof String))
                || fields.get("description") != null && !(fields.get("description") instanceof String)
                || fields.get("projectId") != null && !(fields.get("projectId") instanceof Number)
                || fields.get("projectCode") != null && !(fields.get("projectCode") instanceof String)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Agent identity");
        }
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_WRITE);
        AgentDraftOwner target = new AgentDraftOwner(owner.session(), normalizedLong(fields.get("projectId")),
                normalizedText(fields.get("projectCode")));
        var identity = new LinkedHashMap<String, Object>();
        fields.forEach((key, value) -> identity.put((String) key, value));
        identity.put("projectId", target.projectId());
        identity.put("projectCode", target.projectCode());
        if (!owner.equals(target)) {
            if ((owner.projectId() == null && owner.projectCode() == null)
                    || (target.projectId() == null && target.projectCode() == null))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "不能通过编辑所属系统改变独立资源授权");
            runtimeManagementAccess.requireProject(owner.session(), PlatformPermissions.AGENT_WRITE,
                    target.projectId(), target.projectCode());
            agentBindingGuard.requireProjectMigrationAllowed(agentId, identity);
            if (changes.get("skills") instanceof Collection<?> skills && !skills.isEmpty()
                    || changes.get("remoteAgents") instanceof Collection<?> remotes && !remotes.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "迁移项目前请先解除 Skill 和外部 Agent 绑定");
            }
        }
        var attested = agentBindingGuard.assembleDraft(request, agentId, changes);
        return verifyAgentDraftResponse(agentId, target, agentDraftGateway.saveEditor(
                agentId, owner.projectId(), owner.projectCode(), revision, attested, identity, owner.session()));
    }

    ResponseEntity<Object> platformAgentDraftSave(HttpServletRequest request,
                                                         String agentId,
                                                         String revision,
                                                         Map<String, Object> changes) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_WRITE);
        Map<String, Object> attested = agentBindingGuard.assembleDraft(request, agentId, changes);
        return verifyAgentDraftResponse(agentId, owner, agentDraftGateway.save(
                agentId, owner.projectId(), owner.projectCode(), revision, attested, owner.session()));
    }

    ResponseEntity<Object> copyAgentDraftIfUnchanged(String agentId,
                                                            Long configVersionId,
                                                            Map<String, Object> body) {
        ResponseEntity<Object> response = platformAgentDraftCopy(agentId, configVersionId, checkedDraftRevision(body));
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    ResponseEntity<Object> platformAgentDraftCopy(String agentId,
                                                         Long configVersionId,
                                                         String revision) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_WRITE);
        return verifyAgentDraftResponse(agentId, owner, agentDraftGateway.copy(
                agentId, owner.projectId(), owner.projectCode(), revision, configVersionId, owner.session()));
    }

    ResponseEntity<Object> publishAgentDraftIfUnchanged(HttpServletRequest request,
                                                               String agentId,
                                                               Long configVersionId,
                                                               Map<String, Object> body) {
        if (body == null || !(body.get("workflowVersions") instanceof Map<?, ?> reviewed)
                || !(body.get("baseRevision") instanceof String revision) || !revision.matches("[a-f0-9]{64}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Review the current draft and Workflow versions first");
        }
        var versions = new LinkedHashMap<String, Long>();
        reviewed.forEach((key, value) -> {
            if (!(key instanceof String workflow) || !(value instanceof Number version) || version.longValue() < 1)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Workflow version");
            versions.put(workflow, version.longValue());
        });
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_PUBLISH);
        runtimeManagementAccess.requireAction(owner.session(), PlatformPermissions.AGENT_READ, agentId, owner.projectId(), owner.projectCode());
        Object digest = body.get("businessDigest");
        if (digest != null && (!(digest instanceof String value) || !value.matches("[a-f0-9]{64}")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先核对业务范围");
        ResponseEntity<Object> response = publishChecked(request, owner, agentId, configVersionId, revision, versions,
                (String) digest);
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    private static String checkedDraftRevision(Map<String, Object> body) {
        if (body == null || !body.keySet().equals(Set.of("baseRevision"))
                || !(body.get("baseRevision") instanceof String revision) || !revision.matches("[a-f0-9]{64}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Agent draft revision is required");
        }
        return revision;
    }

    private AgentDraftOwner authorizeAgentDraft(String agentId,
                                                       String permission) {
        PlatformAuthenticatedSession session = runtimeManagementAccess.require(permission);
        ResponseEntity<Object> current = runtimeProxyClient.getAgent(agentId);
        if (current == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if (!current.getStatusCode().is2xxSuccessful()) throw new ResponseStatusException(current.getStatusCode());
        runtimeManagementAccess.requireResponseProject(session, permission, current);
        if (!(current.getBody() instanceof Map<?, ?> agent) || !agentId.equals(agent.get("id"))
                || !agent.containsKey("projectId") || !agent.containsKey("projectCode")
                || agent.get("projectId") != null && !(agent.get("projectId") instanceof Number)
                || agent.get("projectCode") != null && !(agent.get("projectCode") instanceof String)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Agent owner response is invalid");
        }
        Long projectId = normalizedLong(agent.get("projectId"));
        String projectCode = normalizedText(agent.get("projectCode"));
        return new AgentDraftOwner(session, projectId, projectCode);
    }

    private static ResponseEntity<Object> verifyAgentDraftResponse(String agentId,
                                                                   AgentDraftOwner owner,
                                                                   ResponseEntity<Object> response) {
        if (response == null) return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        if (!response.getStatusCode().is2xxSuccessful()) return response;
        if (!(response.getBody() instanceof Map<?, ?> result) || !agentId.equals(result.get("agentId"))
                || !result.containsKey("projectId") || !result.containsKey("projectCode")
                || result.get("projectId") != null && !(result.get("projectId") instanceof Number)
                || result.get("projectCode") != null && !(result.get("projectCode") instanceof String)
                || !Objects.equals(owner.projectId(), normalizedLong(result.get("projectId")))
                || !Objects.equals(owner.projectCode(), normalizedText(result.get("projectCode")))
                || !(result.get("revision") instanceof String revision) || !revision.matches("[a-f0-9]{64}")) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
        return response;
    }

}

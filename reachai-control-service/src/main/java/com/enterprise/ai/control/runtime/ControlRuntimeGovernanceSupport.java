package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.enterprise.ai.control.runtime.ControlRuntimeExecutionAndEvalSupport.consoleActor;

final class ControlRuntimeGovernanceSupport {

    private ControlRuntimeGovernanceSupport() {
    }

    private record PageAssistantOwner(PlatformAuthenticatedSession session, Long projectId, String projectCode) { }

    private record AgentDraftOwner(PlatformAuthenticatedSession session, Long projectId, String projectCode) { }

    static PlatformAuthenticatedSession requireRuntimePermission(ControlRuntimePublicController c, String permission) {
        return c.runtimeManagementAccess == null ? null : c.runtimeManagementAccess.require(permission);
    }

    static PlatformAuthenticatedSession requireRuntimeProject(ControlRuntimePublicController c,
                                                              String permission,
                                                              Long projectId,
                                                              String projectCode) {
        return c.runtimeManagementAccess == null
                ? null
                : c.runtimeManagementAccess.requireProject(permission, projectId, projectCode);
    }

    static void requireRuntimeBodyProject(ControlRuntimePublicController c,
                                          PlatformAuthenticatedSession session,
                                          String permission,
                                          Map<String, Object> body) {
        if (c.runtimeManagementAccess != null) {
            c.runtimeManagementAccess.requireBodyProject(session, permission, body);
        }
    }

    static void requireRuntimeResponseProject(ControlRuntimePublicController c,
                                              PlatformAuthenticatedSession session,
                                              String permission,
                                              ResponseEntity<?> response) {
        if (c.runtimeManagementAccess != null) {
            c.runtimeManagementAccess.requireResponseProject(session, permission, response);
        }
    }

    static void requireWorkflowPayload(ControlRuntimePublicController c,
                                       PlatformAuthenticatedSession session,
                                       String permission,
                                       Map<String, Object> body) {
        if (c.runtimeManagementAccess == null) return;
        String workflowId = normalizedText(body == null ? null : body.get("workflowId"));
        if (StringUtils.hasText(workflowId)) {
            requireRuntimeResponseProject(c, session, permission, c.runtimeProxyClient.getWorkflow(workflowId));
            return;
        }
        requireRuntimeBodyProject(c, session, permission, body);
    }

    static void requireAgentPayload(ControlRuntimePublicController c,
                                    PlatformAuthenticatedSession session,
                                    String permission,
                                    Map<String, Object> body) {
        if (c.runtimeManagementAccess == null) return;
        String agentId = normalizedText(body == null ? null : body.get("targetId"));
        if (!StringUtils.hasText(agentId)) {
            agentId = normalizedText(body == null ? null : body.get("agentId"));
        }
        if (StringUtils.hasText(agentId)) {
            requireRuntimeResponseProject(c, session, permission, c.runtimeProxyClient.getAgent(agentId));
            return;
        }
        requireRuntimeBodyProject(c, session, permission, body);
    }

    static void requireExistingWorkflowWrite(ControlRuntimePublicController c,
                                             String workflowId,
                                             Map<String, Object> optionalMigrationBody) {
        if (c.runtimeManagementAccess == null) return;
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_WRITE);
        ResponseEntity<Object> current = c.runtimeProxyClient.getWorkflow(workflowId);
        requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_WRITE, current);
    }

    static ResponseEntity<Object> updateWorkflow(ControlRuntimePublicController c,
                                                 String id,
                                                 Map<String, Object> body) {
        if (c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_WRITE);
            ResponseEntity<Object> current = c.runtimeProxyClient.getWorkflow(id);
            requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_WRITE, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
            if (body != null && (body.containsKey("projectId") || body.containsKey("projectCode"))) {
                requireRuntimeBodyProject(c, session, PlatformPermissions.WORKFLOW_WRITE, body);
            }
        }
        return c.runtimeProxyClient.updateWorkflow(id, body);
    }

    static ResponseEntity<Object> applySdkParamOverrides(ControlRuntimePublicController c,
                                                         String id,
                                                         Map<String, Object> body) {
        if (c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_WRITE);
            ResponseEntity<Object> current = c.runtimeProxyClient.getWorkflow(id);
            requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_WRITE, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
        }
        return c.runtimeProxyClient.applySdkParamOverrides(id, body);
    }

    static ResponseEntity<Object> deleteWorkflow(ControlRuntimePublicController c, String id) {
        if (c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_WRITE);
            ResponseEntity<Object> current = c.runtimeProxyClient.getWorkflow(id);
            requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_WRITE, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
        }
        ResponseEntity<Object> response = c.runtimeProxyClient.deleteWorkflow(id);
        if (response != null && response.getStatusCode().is2xxSuccessful() && c.workflowExternalApiAccessService != null) {
            c.workflowExternalApiAccessService.deleteForWorkflow(id);
        }
        return response;
    }

    static ResponseEntity<Object> smokeTestWorkflowAiCodingPageAssistant(ControlRuntimePublicController c,
                                                                         String workflowId,
                                                                         Map<String, Object> body,
                                                                         String pageToken) {
        if (c.runtimeManagementAccess == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "workflow authorization is unavailable");
        }
        var actor = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_DEBUG);
        var workflow = c.runtimeProxyClient.getWorkflow(workflowId);
        if (workflow == null || !workflow.getStatusCode().is2xxSuccessful()) {
            return workflow == null ? ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build() : workflow;
        }
        requireRuntimeResponseProject(c, actor, PlatformPermissions.WORKFLOW_DEBUG, workflow);
        if (!StringUtils.hasText(pageToken)) {
            return c.runtimeProxyClient.smokeTestWorkflowAiCodingPageAssistant(workflowId, body);
        }
        String project = c.runtimeManagementAccess.projectCode(workflow.getBody());
        if (!StringUtils.hasText(project) || c.pageAssistantSmokeGateway == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "workflow project or page authorization is unavailable");
        }
        return c.pageAssistantSmokeGateway.execute(workflowId, project, pageToken, body);
    }

    static ResponseEntity<Object> platformPageAssistantAttachContext(ControlRuntimePublicController c, String id) {
        PageAssistantOwner owner = authorizePageAssistant(c, id);
        return c.pageAssistantAttachmentGateway.context(id, owner.projectId(), owner.projectCode(), owner.session());
    }

    static ResponseEntity<Object> platformAttachPageAssistant(ControlRuntimePublicController c,
                                                              String id,
                                                              Map<String, Object> body) {
        PageAssistantOwner owner = authorizePageAssistant(c, id);
        return c.pageAssistantAttachmentGateway.attach(id, owner.projectId(), owner.projectCode(), body, owner.session());
    }

    private static PageAssistantOwner authorizePageAssistant(ControlRuntimePublicController c, String id) {
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_WRITE);
        ResponseEntity<Object> workflow = c.runtimeProxyClient.getWorkflow(id);
        requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_WRITE, workflow);
        if (workflow == null || !(workflow.getBody() instanceof Map<?, ?> view) || !id.equals(view.get("id"))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found");
        }
        Long projectId = view.get("projectId") instanceof Number number ? number.longValue() : null;
        String projectCode = normalizedText(view.get("projectCode"));
        if (!StringUtils.hasText(projectCode)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Page Assistant has no project");
        }
        return new PageAssistantOwner(session, projectId, projectCode);
    }

    static ResponseEntity<Object> updateWorkflowCredential(ControlRuntimePublicController c,
                                                           Long id,
                                                           Map<String, Object> body) {
        PlatformAuthenticatedSession session = authorizeExistingWorkflowCredential(c, id);
        if (session != null && body != null) {
            requireRuntimeBodyProject(c, session, PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, body);
        }
        return c.runtimeProxyClient.updateWorkflowCredential(id, body);
    }

    static ResponseEntity<Object> deleteWorkflowCredential(ControlRuntimePublicController c, Long id) {
        authorizeExistingWorkflowCredential(c, id);
        return c.runtimeProxyClient.deleteWorkflowCredential(id);
    }

    private static PlatformAuthenticatedSession authorizeExistingWorkflowCredential(ControlRuntimePublicController c,
                                                                                    Long id) {
        if (c.runtimeManagementAccess == null) {
            return null;
        }
        PlatformAuthenticatedSession session = requireRuntimePermission(
                c, PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE);
        ResponseEntity<Object> existing = c.runtimeProxyClient.getWorkflowCredentialInternal(id);
        if (existing == null || existing.getStatusCode().value() == 404) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow credential not found");
        }
        if (!existing.getStatusCode().is2xxSuccessful() || !(existing.getBody() instanceof Map<?, ?> view)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Unable to inspect workflow credential scope");
        }
        String scope = normalizedText(view.get("scope"));
        if ("PROJECT".equalsIgnoreCase(scope)) {
            Long projectId = view.get("projectId") instanceof Number number ? number.longValue() : null;
            String projectCode = normalizedText(view.get("projectCode"));
            requireRuntimeProject(c, PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, projectId, projectCode);
        } else {
            requireRuntimeProject(c, PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, null, null);
        }
        return session;
    }

    static ResponseEntity<Object> updateAgent(ControlRuntimePublicController c,
                                              String id,
                                              Map<String, Object> body) {
        if (c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.AGENT_WRITE);
            ResponseEntity<Object> current = c.runtimeProxyClient.getAgent(id);
            requireRuntimeResponseProject(c, session, PlatformPermissions.AGENT_WRITE, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
            if (body != null && (body.containsKey("projectId") || body.containsKey("projectCode"))) {
                requireRuntimeBodyProject(c, session, PlatformPermissions.AGENT_WRITE, body);
            }
        }
        c.agentBindingGuard.requireProjectMigrationAllowed(id, body);
        return c.runtimeProxyClient.updateAgent(id, body);
    }

    static ResponseEntity<Object> deleteAgent(ControlRuntimePublicController c, String id) {
        if (c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.AGENT_WRITE);
            ResponseEntity<Object> current = c.runtimeProxyClient.getAgent(id);
            requireRuntimeResponseProject(c, session, PlatformPermissions.AGENT_WRITE, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
        }
        return c.runtimeProxyClient.deleteAgent(id);
    }

    static ResponseEntity<Object> listAgentConfigVersions(ControlRuntimePublicController c, String agentId) {
        if (c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.AGENT_READ);
            ResponseEntity<Object> current = c.runtimeProxyClient.getAgent(agentId);
            if (current == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            requireRuntimeResponseProject(c, session, PlatformPermissions.AGENT_READ, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
        }
        return c.runtimeProxyClient.listAgentConfigVersions(agentId);
    }

    static ResponseEntity<Object> platformAgentDraftContext(ControlRuntimePublicController c, String agentId) {
        AgentDraftOwner owner = authorizeAgentDraft(c, agentId, PlatformPermissions.AGENT_READ);
        return verifyAgentDraftResponse(agentId, owner, c.agentDraftGateway.context(
                agentId, owner.projectId(), owner.projectCode(), owner.session()));
    }

    static ResponseEntity<Object> platformAgentConfigVersions(ControlRuntimePublicController c, String agentId) {
        AgentDraftOwner owner = authorizeAgentDraft(c, agentId, PlatformPermissions.AGENT_READ);
        ResponseEntity<Object> response = c.agentDraftGateway.versions(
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

    static ResponseEntity<Object> platformAgentPublicationContext(ControlRuntimePublicController c,
                                                                  String agentId,
                                                                  Long versionId,
                                                                  String revision) {
        AgentDraftOwner owner = authorizeAgentDraft(c, agentId, PlatformPermissions.AGENT_PUBLISH);
        c.runtimeManagementAccess.requireProject(
                owner.session(), PlatformPermissions.AGENT_READ, owner.projectId(), owner.projectCode());
        return verifyAgentDraftResponse(agentId, owner, c.agentDraftGateway.publicationContext(
                agentId, owner.projectId(), owner.projectCode(), revision, versionId, owner.session()));
    }

    static ResponseEntity<Object> platformAgentPublishApproved(ControlRuntimePublicController c,
                                                               HttpServletRequest request,
                                                               String agentId,
                                                               Long versionId,
                                                               String revision,
                                                               Long projectId,
                                                               String projectCode,
                                                               Map<String, Long> workflowVersions) {
        AgentDraftOwner owner = authorizeAgentDraft(c, agentId, PlatformPermissions.AGENT_PUBLISH);
        c.runtimeManagementAccess.requireProject(
                owner.session(), PlatformPermissions.AGENT_READ, owner.projectId(), owner.projectCode());
        if (!Objects.equals(projectId, owner.projectId()) || !Objects.equals(projectCode, owner.projectCode())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("code", "AGENT_DRAFT_CHANGED"));
        }
        c.agentBindingGuard.revalidateForPublish(request, agentId, versionId);
        return verifyAgentDraftResponse(agentId, owner, c.agentDraftGateway.publishApproved(
                agentId, projectId, projectCode, revision, versionId, workflowVersions, owner.session()));
    }

    static ResponseEntity<Object> saveAgentDraftIfUnchanged(ControlRuntimePublicController c,
                                                            HttpServletRequest request,
                                                            String agentId,
                                                            Map<String, Object> body) {
        if (body == null || !body.keySet().equals(Set.of("baseRevision", "changes"))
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
        ResponseEntity<Object> response = platformAgentDraftSave(c, request, agentId, revision, changes);
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    static ResponseEntity<Object> platformAgentDraftSave(ControlRuntimePublicController c,
                                                         HttpServletRequest request,
                                                         String agentId,
                                                         String revision,
                                                         Map<String, Object> changes) {
        AgentDraftOwner owner = authorizeAgentDraft(c, agentId, PlatformPermissions.AGENT_WRITE);
        Map<String, Object> attested = c.agentBindingGuard.assembleDraft(request, agentId, changes);
        return verifyAgentDraftResponse(agentId, owner, c.agentDraftGateway.save(
                agentId, owner.projectId(), owner.projectCode(), revision, attested, owner.session()));
    }

    static ResponseEntity<Object> copyAgentDraftIfUnchanged(ControlRuntimePublicController c,
                                                            String agentId,
                                                            Long configVersionId,
                                                            Map<String, Object> body) {
        ResponseEntity<Object> response = platformAgentDraftCopy(c, agentId, configVersionId, checkedDraftRevision(body));
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    static ResponseEntity<Object> platformAgentDraftCopy(ControlRuntimePublicController c,
                                                         String agentId,
                                                         Long configVersionId,
                                                         String revision) {
        AgentDraftOwner owner = authorizeAgentDraft(c, agentId, PlatformPermissions.AGENT_WRITE);
        return verifyAgentDraftResponse(agentId, owner, c.agentDraftGateway.copy(
                agentId, owner.projectId(), owner.projectCode(), revision, configVersionId, owner.session()));
    }

    static ResponseEntity<Object> publishAgentDraftIfUnchanged(ControlRuntimePublicController c,
                                                               HttpServletRequest request,
                                                               String agentId,
                                                               Long configVersionId,
                                                               Map<String, Object> body) {
        String revision = checkedDraftRevision(body);
        AgentDraftOwner owner = authorizeAgentDraft(c, agentId, PlatformPermissions.AGENT_PUBLISH);
        c.agentBindingGuard.revalidateForPublish(request, agentId, configVersionId);
        ResponseEntity<Object> response = verifyAgentDraftResponse(agentId, owner, c.agentDraftGateway.publish(
                agentId, owner.projectId(), owner.projectCode(), revision, configVersionId, owner.session()));
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    private static String checkedDraftRevision(Map<String, Object> body) {
        if (body == null || !body.keySet().equals(Set.of("baseRevision"))
                || !(body.get("baseRevision") instanceof String revision) || !revision.matches("[a-f0-9]{64}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Agent draft revision is required");
        }
        return revision;
    }

    private static AgentDraftOwner authorizeAgentDraft(ControlRuntimePublicController c,
                                                       String agentId,
                                                       String permission) {
        if (c.runtimeManagementAccess == null || c.agentDraftGateway == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Agent draft service is unavailable");
        }
        PlatformAuthenticatedSession session = requireRuntimePermission(c, permission);
        ResponseEntity<Object> current = c.runtimeProxyClient.getAgent(agentId);
        if (current == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if (!current.getStatusCode().is2xxSuccessful()) throw new ResponseStatusException(current.getStatusCode());
        requireRuntimeResponseProject(c, session, permission, current);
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

    static ResponseEntity<Object> getAgentWorkflowFreshness(ControlRuntimePublicController c, String agentId) {
        PlatformAuthenticatedSession session = null;
        if (c.runtimeManagementAccess != null) {
            session = requireRuntimePermission(c, PlatformPermissions.AGENT_READ);
            ResponseEntity<Object> agent = c.runtimeProxyClient.getAgent(agentId);
            if (agent == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            requireRuntimeResponseProject(c, session, PlatformPermissions.AGENT_READ, agent);
            if (!agent.getStatusCode().is2xxSuccessful()) return agent;
        }
        ResponseEntity<Object> freshness = c.runtimeProxyClient.getAgentWorkflowFreshness(agentId);
        if (c.runtimeManagementAccess != null && freshness != null && freshness.getStatusCode().is2xxSuccessful()) {
            if (!(freshness.getBody() instanceof Map<?, ?> body) || !agentId.equals(body.get("agentId"))
                    || !body.containsKey("projectId") || !body.containsKey("projectCode")) {
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
            }
            requireRuntimeResponseProject(c, session, PlatformPermissions.AGENT_READ, freshness);
        }
        return freshness;
    }

    static ResponseEntity<Object> publishLatestAgentWorkflowVersions(ControlRuntimePublicController c,
                                                                     HttpServletRequest request,
                                                                     String agentId,
                                                                     Map<String, Object> body) {
        if (c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.AGENT_PUBLISH);
            requireRuntimeResponseProject(
                    c, session, PlatformPermissions.AGENT_PUBLISH, c.runtimeProxyClient.getAgent(agentId));
        }
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        Long expected = normalizedLong(body == null ? null : body.get("expectedActiveConfigVersionId"));
        runtimeBody.put("expectedActiveConfigVersionId", expected);
        runtimeBody.put("publishedBy", normalizedText(body == null ? null : body.get("publishedBy")));
        if (expected != null) {
            c.agentBindingGuard.revalidateForPublish(request, agentId, expected);
        }
        return c.runtimeProxyClient.publishLatestAgentWorkflowVersions(agentId, runtimeBody);
    }

    static ResponseEntity<Object> attachKnowledgeQaWorkflow(ControlRuntimePublicController c,
                                                            String agentId,
                                                            Map<String, Object> body) {
        boolean attachToAgent = body == null || !Boolean.FALSE.equals(body.get("attachToAgent"));
        if (c.runtimeManagementAccess != null) {
            String agentPermission = attachToAgent ? PlatformPermissions.AGENT_PUBLISH : PlatformPermissions.AGENT_WRITE;
            PlatformAuthenticatedSession session = requireRuntimePermission(c, agentPermission);
            ResponseEntity<Object> agent = c.runtimeProxyClient.getAgent(agentId);
            requireRuntimeResponseProject(c, session, agentPermission, agent);
            requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_PUBLISH, agent);
            requireRuntimePermission(c, PlatformPermissions.KNOWLEDGE_READ);
        }
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("attachToAgent", attachToAgent);
        runtimeBody.put("knowledgeBaseCode", normalizedText(body == null ? null : body.get("knowledgeBaseCode")));
        runtimeBody.put("knowledgeBaseName", normalizedText(body == null ? null : body.get("knowledgeBaseName")));
        runtimeBody.put("modelInstanceId", normalizedText(body == null ? null : body.get("modelInstanceId")));
        runtimeBody.put("publishedBy", normalizedText(body == null ? null : body.get("publishedBy")));
        return c.runtimeProxyClient.attachKnowledgeQaWorkflow(agentId, runtimeBody);
    }

    static ResponseEntity<Object> listPendingLearnedFlows(ControlRuntimePublicController c,
                                                          String projectCode,
                                                          Integer days) {
        String code = normalizedText(projectCode);
        PlatformAuthenticatedSession session = code == null
                ? requireRuntimePermission(c, PlatformPermissions.AGENT_READ)
                : requireRuntimeProject(c, PlatformPermissions.AGENT_READ, null, code);
        ResponseEntity<Object> response = c.runtimeProxyClient.listPendingLearnedFlows(code, days);
        if (c.runtimeManagementAccess == null || response == null || !(response.getBody() instanceof Collection<?> rows)) {
            return response;
        }
        List<Object> visible = new ArrayList<>();
        for (Object row : rows) {
            String rowProject = row instanceof Map<?, ?> map ? normalizedText(map.get("projectCode")) : null;
            if (c.runtimeManagementAccess.allowsProject(session, PlatformPermissions.AGENT_READ, rowProject)) {
                visible.add(row);
            }
        }
        return ResponseEntity.status(response.getStatusCode()).body(visible);
    }

    static ResponseEntity<Object> draftLearnedFlow(ControlRuntimePublicController c,
                                                   String agentId,
                                                   Map<String, Object> body) {
        requireLearnedFlowAccess(c, agentId, PlatformPermissions.AGENT_WRITE, PlatformPermissions.WORKFLOW_WRITE);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("sourceRef", normalizedText(body == null ? null : body.get("sourceRef")));
        return c.runtimeProxyClient.draftLearnedFlow(agentId, runtimeBody);
    }

    static ResponseEntity<Object> enableLearnedFlow(ControlRuntimePublicController c,
                                                    String agentId,
                                                    Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireLearnedFlowAccess(
                c, agentId, PlatformPermissions.AGENT_PUBLISH, PlatformPermissions.WORKFLOW_PUBLISH);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("sourceRef", normalizedText(body == null ? null : body.get("sourceRef")));
        String actor = session != null && session.user() != null && StringUtils.hasText(session.user().getUsername())
                ? session.user().getUsername().trim()
                : null;
        if (actor == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session is required");
        }
        runtimeBody.put("publishedBy", actor);
        return c.runtimeProxyClient.enableLearnedFlow(agentId, runtimeBody);
    }

    static ResponseEntity<Object> flowEvolutionOverview(ControlRuntimePublicController c,
                                                        String projectCode,
                                                        Integer days,
                                                        Boolean refresh) {
        String code = normalizedText(projectCode);
        PlatformAuthenticatedSession session = code == null
                ? requireRuntimePermission(c, PlatformPermissions.AGENT_READ)
                : requireRuntimeProject(c, PlatformPermissions.AGENT_READ, null, code);
        ResponseEntity<Object> response = c.runtimeProxyClient.flowEvolutionOverview(code, days, refresh);
        if (c.runtimeManagementAccess == null || response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Map<?, ?> body)) {
            return response;
        }
        Map<String, Object> filtered = stringKeyMap(body);
        if (body.get("projects") instanceof Collection<?> projects) {
            List<Object> visibleProjects = new ArrayList<>();
            for (Object item : projects) {
                String rowProject = item instanceof Map<?, ?> map ? normalizedText(map.get("projectCode")) : null;
                if (c.runtimeManagementAccess.allowsProject(session, PlatformPermissions.AGENT_READ, rowProject)) {
                    visibleProjects.add(item);
                }
            }
            filtered.put("projects", visibleProjects);
        }
        if (body.get("hotspots") instanceof Collection<?> hotspots) {
            List<Object> visibleHotspots = new ArrayList<>();
            int activeDirect = 0;
            int pending = 0;
            int errors = 0;
            for (Object item : hotspots) {
                if (!(item instanceof Map<?, ?> map)) continue;
                String rowProject = normalizedText(map.get("projectCode"));
                if (!c.runtimeManagementAccess.allowsProject(session, PlatformPermissions.AGENT_READ, rowProject)) {
                    continue;
                }
                visibleHotspots.add(item);
                String cat = normalizedText(map.get("category"));
                if ("DIRECT_COOL".equals(cat)) activeDirect++;
                else if ("REASONING_HOT".equals(cat) || "WRITE_CHAIN".equals(cat)) pending++;
                else if ("ERROR_HOT".equals(cat)) errors++;
            }
            filtered.put("hotspots", visibleHotspots);
            filtered.put("activeDirectFlowCount", activeDirect);
            filtered.put("pendingHotspotCount", pending);
            filtered.put("errorHotspotCount", errors);
        }
        return ResponseEntity.status(response.getStatusCode()).body(filtered);
    }

    static ResponseEntity<Object> crystallizeFlowEvolution(ControlRuntimePublicController c,
                                                           Map<String, Object> body) {
        Map<String, Object> safe = body == null ? Map.of() : body;
        String agentId = normalizedText(safe.get("agentId"));
        if (agentId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "agentId is required");
        }
        boolean autoEnable = Boolean.TRUE.equals(safe.get("autoEnable"));
        PlatformAuthenticatedSession session = autoEnable
                ? requireLearnedFlowAccess(c, agentId, PlatformPermissions.AGENT_PUBLISH, PlatformPermissions.WORKFLOW_PUBLISH)
                : requireLearnedFlowAccess(c, agentId, PlatformPermissions.AGENT_WRITE, PlatformPermissions.WORKFLOW_WRITE);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("agentId", agentId);
        runtimeBody.put("sourceRefs", safe.get("sourceRefs"));
        if (safe.get("title") != null) runtimeBody.put("title", safe.get("title"));
        runtimeBody.put("autoEnable", autoEnable);
        if (autoEnable) {
            String actor = session != null && session.user() != null && StringUtils.hasText(session.user().getUsername())
                    ? session.user().getUsername().trim()
                    : null;
            if (actor == null) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session is required");
            }
            runtimeBody.put("publishedBy", actor);
        }
        return c.runtimeProxyClient.crystallizeFlowEvolution(runtimeBody);
    }

    static ResponseEntity<Object> updateFlowEvolutionAutoEnable(ControlRuntimePublicController c,
                                                                HttpServletRequest request,
                                                                String projectCode,
                                                                Map<String, Object> body) {
        String code = normalizedText(projectCode);
        if (code == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectCode is required");
        }
        requireRuntimeProject(c, PlatformPermissions.AGENT_EVALUATE, null, code);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("autoEnableReadonlyFlows", body != null && Boolean.TRUE.equals(body.get("autoEnableReadonlyFlows")));
        runtimeBody.put("updatedBy", consoleActor(request));
        return c.runtimeProxyClient.updateFlowEvolutionAutoEnable(code, runtimeBody);
    }

    static PlatformAuthenticatedSession requireLearnedFlowAccess(ControlRuntimePublicController c,
                                                                 String agentId,
                                                                 String agentPermission,
                                                                 String workflowPermission) {
        if (c.runtimeManagementAccess == null) {
            return null;
        }
        PlatformAuthenticatedSession session = requireRuntimePermission(c, agentPermission);
        ResponseEntity<Object> agent = c.runtimeProxyClient.getAgent(agentId);
        requireRuntimeResponseProject(c, session, agentPermission, agent);
        if (workflowPermission != null) {
            requireRuntimeResponseProject(c, session, workflowPermission, agent);
        }
        return session;
    }

    static ResponseEntity<Object> generateHttpApiFlows(ControlRuntimePublicController c, Map<String, Object> body) {
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        Long projectId = safeBody.get("projectId") instanceof Number number ? number.longValue() : null;
        String projectCode = normalizedText(safeBody.get("projectCode"));
        boolean publish = Boolean.TRUE.equals(safeBody.get("publish"));
        PlatformAuthenticatedSession session = requireRuntimeProject(
                c, PlatformPermissions.WORKFLOW_WRITE, projectId, projectCode);
        if (session == null || session.user() == null || !StringUtils.hasText(session.user().getUsername())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session is required");
        }
        if (publish) {
            requireRuntimeProject(c, PlatformPermissions.WORKFLOW_PUBLISH, projectId, projectCode);
        }
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", projectId);
        runtimeBody.put("projectCode", projectCode);
        runtimeBody.put("apis", safeBody.get("apis"));
        runtimeBody.put("publish", publish);
        runtimeBody.put("publishedBy", session.user().getUsername().trim());
        return c.runtimeProxyClient.generateHttpApiFlows(runtimeBody);
    }

    static ResponseEntity<Object> refreshHttpApiFlowCredential(ControlRuntimePublicController c,
                                                               Map<String, Object> body) {
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        Long projectId = safeBody.get("projectId") instanceof Number number ? number.longValue() : null;
        String projectCode = normalizedText(safeBody.get("projectCode"));
        if (projectId == null || projectCode == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectId 和 projectCode 必填");
        }
        requireRuntimeProject(c, PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, projectId, projectCode);
        requireRuntimeProject(c, PlatformPermissions.WORKFLOW_PUBLISH, projectId, projectCode);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", projectId);
        runtimeBody.put("projectCode", projectCode);
        return c.runtimeProxyClient.refreshHttpApiFlowCredential(runtimeBody);
    }

    static ResponseEntity<Object> suggestHttpApiFlowNames(ControlRuntimePublicController c, Map<String, Object> body) {
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        Long projectId = safeBody.get("projectId") instanceof Number number ? number.longValue() : null;
        String projectCode = normalizedText(safeBody.get("projectCode"));
        if (projectCode == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectCode 必填");
        }
        requireRuntimeProject(c, PlatformPermissions.WORKFLOW_WRITE, projectId, projectCode);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectCode", projectCode);
        runtimeBody.put("apiIds", safeBody.get("apiIds"));
        return c.runtimeProxyClient.suggestHttpApiFlowNames(runtimeBody);
    }

    static ResponseEntity<Object> addHttpEgressHost(ControlRuntimePublicController c,
                                                    HttpServletRequest request,
                                                    Map<String, Object> body) {
        requireRuntimePermission(c, PlatformPermissions.PLATFORM_ADMIN);
        Map<String, Object> safe = new LinkedHashMap<>();
        safe.put("host", body == null ? null : body.get("host"));
        if (body != null && body.get("port") != null) {
            safe.put("port", body.get("port"));
        }
        if (body != null && body.get("projectCode") != null) {
            safe.put("projectCode", body.get("projectCode"));
        }
        safe.put("note", body == null ? null : body.get("note"));
        safe.put("createdBy", consoleActor(request));
        return c.runtimeProxyClient.addHttpEgressHost(safe);
    }

    static ResponseEntity<Object> listKnowledgeUsage(ControlRuntimePublicController c,
                                                     List<String> knowledgeBaseCodes) {
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_READ);
        ResponseEntity<Object> response = c.runtimeProxyClient.listKnowledgeUsage(knowledgeBaseCodes);
        if (c.runtimeManagementAccess == null || response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Collection<?> usages)) {
            return response;
        }
        List<Object> filtered = new ArrayList<>();
        for (Object usage : usages) {
            if (!(usage instanceof Map<?, ?> row)) continue;
            Map<String, Object> visibleUsage = stringKeyMap(row);
            List<Object> workflows = new ArrayList<>();
            int hidden = 0;
            if (row.get("workflows") instanceof Collection<?> rows) {
                for (Object candidate : rows) {
                    if (!(candidate instanceof Map<?, ?> workflow) || !c.runtimeManagementAccess.allowsProject(
                            session, PlatformPermissions.WORKFLOW_READ, normalizedText(workflow.get("projectCode")))) {
                        hidden++;
                        continue;
                    }
                    Map<String, Object> visibleWorkflow = stringKeyMap(workflow);
                    List<Object> agents = new ArrayList<>();
                    if (workflow.get("agents") instanceof Collection<?> agentRows) {
                        for (Object agent : agentRows) {
                            if (agent instanceof Map<?, ?> agentRow && c.runtimeManagementAccess.allowsProject(
                                    session, PlatformPermissions.AGENT_READ, normalizedText(agentRow.get("projectCode")))) {
                                agents.add(agentRow);
                            }
                        }
                    }
                    visibleWorkflow.put("agents", agents);
                    workflows.add(visibleWorkflow);
                }
            }
            visibleUsage.put("workflows", workflows);
            visibleUsage.put("hiddenWorkflowCount", hidden);
            filtered.add(visibleUsage);
        }
        return ResponseEntity.status(response.getStatusCode()).body(filtered);
    }

    static ResponseEntity<Object> listWorkflowAgentReferences(ControlRuntimePublicController c, String workflowId) {
        PlatformAuthenticatedSession session = null;
        if (c.runtimeManagementAccess != null) {
            session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_READ);
            requireRuntimeResponseProject(
                    c, session, PlatformPermissions.WORKFLOW_READ, c.runtimeProxyClient.getWorkflow(workflowId));
        }
        ResponseEntity<Object> response = c.runtimeProxyClient.listWorkflowAgentReferences(workflowId);
        if (c.runtimeManagementAccess == null || response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Map<?, ?> payload)) {
            return response;
        }
        Map<String, Object> filtered = stringKeyMap(payload);
        List<Object> visible = new ArrayList<>();
        int hidden = 0;
        int stale = 0;
        if (payload.get("agents") instanceof Collection<?> agents) {
            for (Object row : agents) {
                if (row instanceof Map<?, ?> agent && c.runtimeManagementAccess.allowsProject(
                        session, PlatformPermissions.AGENT_READ, normalizedText(agent.get("projectCode")))) {
                    visible.add(agent);
                    if (Boolean.TRUE.equals(agent.get("stale"))) stale++;
                } else {
                    hidden++;
                }
            }
        }
        filtered.put("agents", visible);
        filtered.put("staleCount", stale);
        filtered.put("hiddenAgentCount", hidden);
        return ResponseEntity.status(response.getStatusCode()).body(filtered);
    }

    static Map<String, Object> stringKeyMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    static String normalizedText(Object value) {
        String text = value == null ? null : String.valueOf(value).trim();
        return StringUtils.hasText(text) ? text : null;
    }

    static Long normalizedLong(Object value) {
        if (value instanceof Number number) return number.longValue();
        try {
            return value == null || !StringUtils.hasText(String.valueOf(value))
                    ? null : Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}

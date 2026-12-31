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


    static PlatformAuthenticatedSession requireRuntimePermission(ControlRuntimePublicController c, String permission) {
        return c.runtimeManagementAccess.require(permission);
    }

    static PlatformAuthenticatedSession requireRuntimeProject(ControlRuntimePublicController c,
                                                              String permission,
                                                              Long projectId,
                                                              String projectCode) {
        return c.runtimeManagementAccess.requireProject(permission, projectId, projectCode);
    }

    static void requireRuntimeBodyProject(ControlRuntimePublicController c,
                                          PlatformAuthenticatedSession session,
                                          String permission,
                                          Map<String, Object> body) {
        c.runtimeManagementAccess.requireBodyProject(session, permission, body);
    }

    static void requireRuntimeResponseProject(ControlRuntimePublicController c,
                                              PlatformAuthenticatedSession session,
                                              String permission,
                                              ResponseEntity<?> response) {
        c.runtimeManagementAccess.requireResponseProject(session, permission, response);
    }

    static List<String> resolveRunOpsOverviewProjects(ControlRuntimePublicController c, String requestedProjectCode) {
        return resolveOverviewProjects(c, PlatformPermissions.RUNOPS_READ, requestedProjectCode);
    }

    /** Only a global grant omits the Runtime project constraint. */
    static List<String> resolveOverviewProjects(ControlRuntimePublicController c, String permission,
                                                        String requestedProjectCode) {
        if (StringUtils.hasText(requestedProjectCode)) {
            String trimmed = requestedProjectCode.trim();
            requireRuntimeProject(c, permission, null, trimmed);
            return List.of(trimmed);
        }
        PlatformAuthenticatedSession session = requireRuntimePermission(c, permission);
        if (session.hasGlobalPermission(permission)) {
            return null;
        }
        List<String> allowed = session.permissionGrants().stream()
                .filter(grant -> ("*".equals(grant.permissionCode())
                        || permission.equals(grant.permissionCode()))
                        && "PROJECT".equalsIgnoreCase(grant.scopeType())
                        && StringUtils.hasText(grant.scopeValue()))
                .map(grant -> grant.scopeValue().trim())
                .distinct()
                .toList();
        if (allowed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "platform permission is required for the Runtime project: " + permission);
        }
        return allowed;
    }

    static void requireWorkflowPayload(ControlRuntimePublicController c,
                                       PlatformAuthenticatedSession session,
                                       String permission,
                                       Map<String, Object> body) {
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
                                             String workflowId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_WRITE);
        ResponseEntity<Object> current = c.runtimeProxyClient.getWorkflow(workflowId);
        requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_WRITE, current);
    }

    static ResponseEntity<Object> updateWorkflow(ControlRuntimePublicController c,
                                                 String id,
                                                 Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_WRITE);
        ResponseEntity<Object> current = c.runtimeProxyClient.getWorkflow(id);
        requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_WRITE, current);
        if (!current.getStatusCode().is2xxSuccessful()) return current;
        if (body != null && (body.containsKey("projectId") || body.containsKey("projectCode"))) {
            c.runtimeManagementAccess.checkAssignment(session, PlatformPermissions.WORKFLOW_WRITE, current.getBody(), body);
        }
        body = c.guardWorkflow(body, current.getBody(), false, id);
        return c.runtimeProxyClient.updateWorkflow(id, body);
    }

    static ResponseEntity<Object> applySdkParamOverrides(ControlRuntimePublicController c,
                                                         String id,
                                                         Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_WRITE);
        ResponseEntity<Object> current = c.runtimeProxyClient.getWorkflow(id);
        requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_WRITE, current);
        if (!current.getStatusCode().is2xxSuccessful()) return current;
        return c.runtimeProxyClient.applySdkParamOverrides(id, body);
    }

    static ResponseEntity<Object> deleteWorkflow(ControlRuntimePublicController c, String id) {
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_DELETE);
        String workflowId = id.trim();
        ResponseEntity<Object> response = c.workflowExternalApiAccessService.deleteWorkflow(workflowId, () -> {
            ResponseEntity<Object> current = c.runtimeProxyClient.getWorkflow(workflowId);
            if (current == null) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Missing workflow response");
            if (!current.getStatusCode().is2xxSuccessful()) return current;
            if (!(current.getBody() instanceof Map<?, ?> owner) || !workflowId.equals(owner.get("id"))) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Workflow identity mismatch");
            }
            requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_DELETE, current);
            return c.runtimeProxyClient.deleteWorkflow(workflowId);
        });
        c.runtimeManagementAccess.retire("WORKFLOW", workflowId, response);
        return response;
    }

    static ResponseEntity<Object> smokeTestWorkflowAiCodingPageAssistant(ControlRuntimePublicController c,
                                                                         String workflowId,
                                                                         Map<String, Object> body,
                                                                         String pageToken) {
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
        if (body != null) {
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

    static ResponseEntity<Object> getAgentWorkflowFreshness(ControlRuntimePublicController c, String agentId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.AGENT_READ);
        ResponseEntity<Object> agent = c.runtimeProxyClient.getAgent(agentId);
        if (agent == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        requireRuntimeResponseProject(c, session, PlatformPermissions.AGENT_READ, agent);
        if (!agent.getStatusCode().is2xxSuccessful()) return agent;
        ResponseEntity<Object> freshness = c.runtimeProxyClient.getAgentWorkflowFreshness(agentId);
        if (freshness != null && freshness.getStatusCode().is2xxSuccessful()) {
            if (!(freshness.getBody() instanceof Map<?, ?> body) || !agentId.equals(body.get("agentId"))
                    || !body.containsKey("projectId") || !body.containsKey("projectCode")) {
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
            }
            c.runtimeManagementAccess.requireAction(session, PlatformPermissions.AGENT_READ, agentId,
                    normalizedLong(body.get("projectId")), normalizedText(body.get("projectCode")));
        }
        return freshness;
    }

    static ResponseEntity<Object> publishLatestAgentWorkflowVersions(ControlRuntimePublicController c,
                                                                     HttpServletRequest request,
                                                                     String agentId,
                                                                     Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.AGENT_PUBLISH);
        requireRuntimeResponseProject(c, session, PlatformPermissions.AGENT_PUBLISH, c.runtimeProxyClient.getAgent(agentId));
        if (session == null || session.user() == null || session.user().getId() == null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        if (body == null || !(body.get("workflowVersions") instanceof Map<?, ?> pins))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Workflow versions are required");
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        Long expected = normalizedLong(body.get("expectedActiveConfigVersionId"));
        runtimeBody.put("expectedActiveConfigVersionId", expected);
        runtimeBody.put("workflowVersions", pins);
        runtimeBody.put("publishedBy", "platform-user:" + session.user().getId());
        if (expected != null) {
            c.agentBindingGuard.revalidateForPublish(request, agentId, expected);
        }
        return c.runtimeProxyClient.publishLatestAgentWorkflowVersions(agentId, runtimeBody);
    }

    static ResponseEntity<Object> attachKnowledgeQaWorkflow(ControlRuntimePublicController c,
                                                            String agentId,
                                                            Map<String, Object> body) {
        boolean attachToAgent = body == null || !Boolean.FALSE.equals(body.get("attachToAgent"));
        String kbCode = normalizedText(body == null ? null : body.get("knowledgeBaseCode"));
        String verifiedPublishedBy = null;
        Long expectedBaseId = null;
        PlatformAuthenticatedSession creator = null;
        String agentPermission = attachToAgent ? PlatformPermissions.AGENT_PUBLISH : PlatformPermissions.AGENT_WRITE;
        PlatformAuthenticatedSession session = requireRuntimePermission(c, agentPermission);
        ResponseEntity<Object> agent = c.runtimeProxyClient.getAgent(agentId);
        requireRuntimeResponseProject(c, session, agentPermission, agent);
        if (!agent.getStatusCode().is2xxSuccessful()) return agent;
        if (c.runtimeManagementAccess.independent(agent.getBody())) {
            creator = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_PUBLISH);
            c.runtimeManagementAccess.requireCreate(session, PlatformPermissions.WORKFLOW_WRITE, Map.of());
            c.runtimeManagementAccess.requireManage(session, "AGENT", agentId);
        } else {
            requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_PUBLISH, agent);
        }
        requireRuntimePermission(c, PlatformPermissions.KNOWLEDGE_READ);
        if (c.knowledgeCatalogPort == null || kbCode == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无法确认知识库使用范围");
        }
        {
            ResponseEntity<?> kbRead = c.knowledgeCatalogPort.read(
                    session,
                    com.enterprise.ai.control.mcp.application.port.McpPlatformKnowledgeCatalogPort.Operation.BASE_DETAIL,
                    Map.of("kbCode", kbCode));
            if (kbRead == null || !kbRead.getStatusCode().is2xxSuccessful()) {
                throw new org.springframework.web.server.ResponseStatusException(
                        kbRead == null ? org.springframework.http.HttpStatus.BAD_GATEWAY : kbRead.getStatusCode(),
                        "knowledge base is not readable in caller scope");
            }
            String project = c.runtimeManagementAccess.projectCode(agent.getBody());
            if (!(kbRead.getBody() instanceof com.fasterxml.jackson.databind.JsonNode kb)
                    || !kbCode.equals(kb.path("code").asText()) || !kb.path("id").canConvertToLong()
                    || kb.path("status").asInt() != 1
                    || !new com.enterprise.ai.common.knowledge.WorkflowKnowledgeScope(project,
                        creator == null ? null : kb.path("id").asLong(), creator != null).allows(
                        kb.path("id").asLong(), kb.path("scope").asText(),
                        kb.path("workspaceId").asText(null), kb.path("projectCode").asText(null))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "目标 Agent 所属项目无法使用该知识库");
            }
            expectedBaseId = kb.path("id").asLong();
            if (creator != null) {
                if (!expectedBaseId.toString().equals(normalizedText(body.get("knowledgeBaseId")))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "知识库身份已变更，请刷新");
                }
                c.runtimeManagementAccess.requireManage(session, "KNOWLEDGE", expectedBaseId.toString());
            }
        }
        if (session.user() != null) {
            verifiedPublishedBy = normalizedText(session.user().getDisplayName());
            if (verifiedPublishedBy == null) {
                verifiedPublishedBy = normalizedText(session.user().getUsername());
            }
        }
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("attachToAgent", attachToAgent);
        runtimeBody.put("knowledgeBaseCode", kbCode);
        if (expectedBaseId != null) runtimeBody.put("expectedBaseId", expectedBaseId);
        runtimeBody.put("knowledgeBaseName", normalizedText(body == null ? null : body.get("knowledgeBaseName")));
        runtimeBody.put("modelInstanceId", normalizedText(body == null ? null : body.get("modelInstanceId")));
        runtimeBody.put("publishedBy", verifiedPublishedBy);
        if (creator != null) {
            // Resolve the model before any write. Reusing a registered flow needs no new model grant.
            var inspection = new LinkedHashMap<>(runtimeBody);
            inspection.put("inspectOnly", true);
            var checked = c.runtimeProxyClient.attachKnowledgeQaWorkflow(agentId, inspection);
            if (!checked.getStatusCode().is2xxSuccessful()) return checked;
            if (!(checked.getBody() instanceof Map<?, ?> candidate)
                    || !(candidate.get("modelInstanceId") instanceof String model) || model.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "缺少问答模型身份");
            }
            String flowId = normalizedText(candidate.get("workflowId"));
            runtimeBody.put("modelInstanceId", model);
            if (flowId == null) {
                c.runtimeManagementAccess.requireManage(creator, "MODEL", model);
                var draft = new LinkedHashMap<>(runtimeBody);
                draft.put("prepareOnly", true);
                var prepared = c.runtimeProxyClient.attachKnowledgeQaWorkflow(agentId, draft);
                if (!prepared.getStatusCode().is2xxSuccessful()) return prepared;
                if (!(prepared.getBody() instanceof Map<?, ?> row) || !(row.get("workflowId") instanceof String newId)
                        || !model.equals(row.get("modelInstanceId")) || !Boolean.TRUE.equals(row.get("workflowCreated"))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "问答流程或模型已变更，请刷新");
                }
                flowId = newId;
                c.runtimeManagementAccess.registerQuestionFlow(creator, agentId, flowId, expectedBaseId.toString(), model);
            } else {
                c.runtimeManagementAccess.requireAction(creator, PlatformPermissions.WORKFLOW_PUBLISH, flowId, null, null);
            }
            c.runtimeManagementAccess.requireUse("AGENT", agentId, "WORKFLOW", flowId);
            c.runtimeManagementAccess.requireUse("WORKFLOW", flowId, "KNOWLEDGE", expectedBaseId.toString());
            c.runtimeManagementAccess.requireUse("WORKFLOW", flowId, "MODEL", model);
            runtimeBody.put("prepareOnly", false);
            runtimeBody.put("expectedWorkflowId", flowId);
        }
        return c.runtimeProxyClient.attachKnowledgeQaWorkflow(agentId, runtimeBody);
    }

    static ResponseEntity<Object> flowEvolutionOverview(ControlRuntimePublicController c,
                                                        String projectCode,
                                                        Integer days,
                                                        Boolean refresh) {
        List<String> scope = resolveOverviewProjects(c, PlatformPermissions.AGENT_READ, projectCode);
        if (scope != null && scope.stream().anyMatch(code -> code.contains(",") || "*".equals(code))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid project scope");
        }
        ResponseEntity<Object> response = c.runtimeProxyClient.flowEvolutionOverview(scope, days, refresh);
        if (scope == null || response == null || !response.getStatusCode().is2xxSuccessful()) return response;

        // Totals and trends precede the hotspot limit, so never recalculate them from the displayed rows.
        if (!(response.getBody() instanceof Map<?, ?> body)
                || !(body.get("projects") instanceof Collection<?> projects)
                || !(body.get("hotspots") instanceof Collection<?> hotspots)
                || !matchesOverviewScope(projects, scope, true) || !matchesOverviewScope(hotspots, scope, false)
                || !(body.get("sopSuggestions") instanceof Collection<?> suggestions)
                || !matchesOverviewScope(suggestions, scope, false)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "流程改进统计范围与授权项目不一致");
        }
        return response;
    }

    private static boolean matchesOverviewScope(Collection<?> rows, List<String> scope, boolean requireAll) {
        var returned = new java.util.HashSet<String>();
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row) || !(row.get("projectCode") instanceof String code)
                    || !scope.contains(code)) return false;
            returned.add(code);
        }
        return !requireAll || returned.containsAll(scope);
    }

    static ResponseEntity<Object> crystallizeFlowEvolution(ControlRuntimePublicController c,
                                                           Map<String, Object> body) {
        Map<String, Object> safe = body == null ? Map.of() : body;
        if (!safe.keySet().equals(Set.of("agentId", "projectCode", "days", "evidenceId", "sourceRefs"))
                || !(safe.get("agentId") instanceof String agentId) || agentId.isBlank()
                || !(safe.get("projectCode") instanceof String project) || project.isBlank()
                || !(safe.get("days") instanceof Integer days) || !Set.of(7, 30, 90).contains(days)
                || !(safe.get("evidenceId") instanceof String evidence) || !evidence.matches("[0-9a-f]{64}")
                || !(safe.get("sourceRefs") instanceof List<?> refs) || refs.isEmpty()
                || refs.stream().anyMatch(value -> !(value instanceof String ref) || ref.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请在流程改进页重新核对项目、周期和路径证据");
        }
        var access = c.runtimeManagementAccess;
        var session = access.requireProject(PlatformPermissions.AGENT_READ, null, project);
        access.requireProject(session, PlatformPermissions.AGENT_WRITE, null, project);
        access.requireProject(session, PlatformPermissions.WORKFLOW_WRITE, null, project);
        var agent = c.runtimeProxyClient.getAgent(agentId);
        if (agent == null || !agent.getStatusCode().is2xxSuccessful()
                || !project.equals(access.projectCode(agent.getBody()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "助手不属于所选项目或已不可用");
        }
        access.requireResponseProject(session, PlatformPermissions.AGENT_WRITE, agent);
        access.requireResponseProject(session, PlatformPermissions.WORKFLOW_WRITE, agent);
        return c.runtimeProxyClient.crystallizeFlowEvolution(Map.of(
                "agentId", agentId, "projectCode", project, "days", days, "evidenceId", evidence, "sourceRefs", refs));
    }

    static ResponseEntity<Object> updateFlowEvolutionAutoDraft(ControlRuntimePublicController c,
                                                               HttpServletRequest request,
                                                               String projectCode,
                                                               Map<String, Object> body) {
        String code = normalizedText(projectCode);
        if (code == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectCode is required");
        }
        c.runtimeManagementAccess.requireProject(PlatformPermissions.AGENT_PUBLISH, null, code);
        c.runtimeManagementAccess.requireProject(PlatformPermissions.WORKFLOW_PUBLISH, null, code);
        if (body == null || body.size() != 1 || !(body.get("autoDraftReadonlyFlows") instanceof Boolean draft)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请确认是否自动生成只读草稿");
        }
        return c.runtimeProxyClient.updateFlowEvolutionAutoDraft(code, Map.of(
                "autoDraftReadonlyFlows", draft, "updatedBy", consoleActor(request)));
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
        if (response == null || !response.getStatusCode().is2xxSuccessful()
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
                    if (!(candidate instanceof Map<?, ?> workflow) || !c.runtimeManagementAccess.allowsReference(
                                session, PlatformPermissions.WORKFLOW_READ, workflow, "id")) {
                        hidden++;
                        continue;
                    }
                    Map<String, Object> visibleWorkflow = stringKeyMap(workflow);
                    List<Object> agents = new ArrayList<>();
                    if (workflow.get("agents") instanceof Collection<?> agentRows) {
                        for (Object agent : agentRows) {
                            if (agent instanceof Map<?, ?> agentRow && c.runtimeManagementAccess.allowsReference(
                                session, PlatformPermissions.AGENT_READ, agentRow, "id")) {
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
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.WORKFLOW_READ);
        requireRuntimeResponseProject(
                c, session, PlatformPermissions.WORKFLOW_READ, c.runtimeProxyClient.getWorkflow(workflowId));
        ResponseEntity<Object> response = c.runtimeProxyClient.listWorkflowAgentReferences(workflowId);
        if (response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Map<?, ?> payload)) {
            return response;
        }
        Map<String, Object> filtered = stringKeyMap(payload);
        List<Object> visible = new ArrayList<>();
        int hidden = 0;
        int stale = 0;
        if (payload.get("agents") instanceof Collection<?> agents) {
            for (Object row : agents) {
                if (row instanceof Map<?, ?> agent && c.runtimeManagementAccess.allowsReference(
                                session, PlatformPermissions.AGENT_READ, agent, "agentId")) {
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

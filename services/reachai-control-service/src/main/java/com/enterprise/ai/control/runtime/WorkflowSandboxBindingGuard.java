package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract;
import com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.AttestedSkillSnapshot;
import com.enterprise.ai.control.agentskill.AgentSkillBindingSnapshotAssembler;
import com.enterprise.ai.control.agentskill.AgentSkillException;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strips untrusted client/model Skill snapshots from Workflow payloads, enforces sandbox and
 * script execution authorization gates, and injects server-attested {@link AttestedSkillSnapshot}
 * bindings using {@link AgentSkillBindingSnapshotAssembler}.
 */
@Component
@RequiredArgsConstructor
public class WorkflowSandboxBindingGuard {

    public static final String SCRIPT_APPROVE_PERMISSION = "skill:script:approve";

    private final AgentSkillBindingSnapshotAssembler skillSnapshotAssembler;
    private final PlatformAuthorizationService authorizationService;
    private final ObjectMapper objectMapper;

    void revalidate(HttpServletRequest request, Object current, String projectCode, String workflowId) {
        if (!(current instanceof Map<?, ?> working) || working.containsKey("data")
                || !(working.get("graphSpecJson") instanceof String graph) || !StringUtils.hasText(graph)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "无法复核 Workflow 工作副本");
        }
        guardConsoleWorkflowPayload(request, castMap(working), projectCode, workflowId);
    }

    public Map<String, Object> guardConsoleWorkflowPayload(HttpServletRequest request, Map<String, Object> payload,
                                                           String resolvedProjectCode, String workflowId) {
        if (payload == null || payload.isEmpty()) {
            return payload;
        }
        PlatformAuthenticatedSession session = currentSession(request);
        return sanitizeAndAttestPayload(request, session, false, payload, resolvedProjectCode, workflowId);
    }

    public Map<String, Object> guardAiCodingWorkflowPayload(
            Map<String, Object> payload,
            String verifiedProjectCode) {
        if (payload == null || payload.isEmpty()) {
            return payload;
        }
        return sanitizeAndAttestPayload(null, null, true, payload, verifiedProjectCode, null);
    }

    private Map<String, Object> sanitizeAndAttestPayload(
            HttpServletRequest request,
            PlatformAuthenticatedSession session,
            boolean aiCodingCaller,
            Map<String, Object> payload,
            String fallbackProjectCode, String workflowId) {
        String projectCode = workflowId == null ? resolveProjectCode(payload, fallbackProjectCode) : fallbackProjectCode;
        Map<String, Object> copy = new LinkedHashMap<>(payload);
        boolean changed = false;

        for (String graphKey : List.of("graphSpec", "graphSpecJson", "graph")) {
            if (copy.containsKey(graphKey) && copy.get(graphKey) != null) {
                Object sanitized = sanitizeGraphCarrier(
                        request, session, aiCodingCaller, copy.get(graphKey), projectCode, workflowId);
                copy.put(graphKey, sanitized);
                changed = true;
            }
        }
        if (copy.containsKey("workingCopy") && copy.get("workingCopy") instanceof Map<?, ?> wc) {
            Map<String, Object> sanitizedWc = sanitizeAndAttestPayload(
                    request, session, aiCodingCaller, castMap(wc), projectCode, workflowId);
            copy.put("workingCopy", sanitizedWc);
            changed = true;
        }
        if (copy.containsKey("node") && copy.get("node") instanceof Map<?, ?> nodeMap) {
            Map<String, Object> sanitizedNode = sanitizeAndAttestNode(
                    request, session, aiCodingCaller, castMap(nodeMap), projectCode, workflowId);
            copy.put("node", sanitizedNode);
            changed = true;
        }
        if (copy.containsKey("nodes") && copy.get("nodes") instanceof List<?> nodeList) {
            copy.put("nodes", sanitizeNodeList(request, session, aiCodingCaller, nodeList, projectCode, workflowId));
            changed = true;
        }
        return changed ? copy : payload;
    }

    private Object sanitizeGraphCarrier(
            HttpServletRequest request,
            PlatformAuthenticatedSession session,
            boolean aiCodingCaller,
            Object rawGraph,
            String projectCode, String workflowId) {
        if (rawGraph instanceof Map<?, ?> graphMap) {
            return sanitizeGraphMap(request, session, aiCodingCaller, castMap(graphMap), projectCode, workflowId);
        }
        if (rawGraph instanceof String graphJson && StringUtils.hasText(graphJson)) {
            Map<String, Object> parsed;
            try {
                parsed = objectMapper.readValue(graphJson, new TypeReference<Map<String, Object>>() {});
            } catch (JsonProcessingException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Workflow 图格式无效", ex);
            }
            if (parsed == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Workflow 图不能为空");
            Map<String, Object> sanitized = sanitizeGraphMap(request, session, aiCodingCaller, parsed, projectCode, workflowId);
            if (parsed.equals(sanitized)) return rawGraph;
            try {
                return objectMapper.writeValueAsString(sanitized);
            } catch (JsonProcessingException ex) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Workflow graphSpec serialization failed", ex);
            }
        }
        return rawGraph;
    }

    private Map<String, Object> sanitizeGraphMap(
            HttpServletRequest request,
            PlatformAuthenticatedSession session,
            boolean aiCodingCaller,
            Map<String, Object> graphMap,
            String projectCode, String workflowId) {
        Object rawNodes = graphMap.get("nodes");
        if (!(rawNodes instanceof List<?> nodes)) {
            return graphMap;
        }
        Map<String, Object> updated = new LinkedHashMap<>(graphMap);
        updated.put("nodes", sanitizeNodeList(request, session, aiCodingCaller, nodes, projectCode, workflowId));
        return updated;
    }

    private List<Object> sanitizeNodeList(
            HttpServletRequest request,
            PlatformAuthenticatedSession session,
            boolean aiCodingCaller,
            List<?> nodes,
            String projectCode, String workflowId) {
        List<Object> sanitizedNodes = new ArrayList<>(nodes.size());
        for (Object item : nodes) {
            if (item instanceof Map<?, ?> nodeMap) {
                sanitizedNodes.add(sanitizeAndAttestNode(
                        request, session, aiCodingCaller, castMap(nodeMap), projectCode, workflowId));
            } else {
                sanitizedNodes.add(item);
            }
        }
        return sanitizedNodes;
    }

    private Map<String, Object> sanitizeAndAttestNode(
            HttpServletRequest request,
            PlatformAuthenticatedSession session,
            boolean aiCodingCaller,
            Map<String, Object> node,
            String projectCode, String workflowId) {
        String rawType = WorkflowSandboxNodeContract.trimToNull(node.get("type"));
        String type = rawType == null ? "" : rawType.trim().toUpperCase(java.util.Locale.ROOT);
        Object rawConfigObj = node.get("config");
        Map<String, Object> rawConfig = rawConfigObj instanceof Map<?, ?> m ? castMap(m) : null;
        if (rawConfig != null && ((WorkflowSandboxNodeContract.NODE_TYPE_SKILL.equals(type) && rawConfig.containsKey("skillConfig"))
                || (WorkflowSandboxNodeContract.NODE_TYPE_CODE.equals(type) && rawConfig.containsKey("codeConfig")))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Workflow 节点字段必须直接写入 config");
        }
        // Always strip untrusted snapshot / approval markers on any node carrying them, especially SKILL/CODE
        Map<String, Object> cleanedConfig = rawConfig == null
                ? null
                : WorkflowSandboxNodeContract.stripUntrustedClientFields(rawConfig);

        if (WorkflowSandboxNodeContract.NODE_TYPE_CODE.equals(type)) {
            enforceCodeNodePermissions(session, aiCodingCaller, cleanedConfig);
            return replaceNodeConfig(node, cleanedConfig);
        }
        if (!WorkflowSandboxNodeContract.NODE_TYPE_SKILL.equals(type)) {
            if (cleanedConfig != rawConfig) {
                return replaceNodeConfig(node, cleanedConfig);
            }
            return node;
        }

        Map<String, Object> config = cleanedConfig == null ? new LinkedHashMap<>() : new LinkedHashMap<>(cleanedConfig);
        Map<String, Object> effective = WorkflowSandboxNodeContract.effectiveSkillConfig(config);
        String envId = WorkflowSandboxNodeContract.normalizeEnvironmentId(effective.get("environmentId"));
        if (StringUtils.hasText(envId)) {
            requireEnvironmentPinPermission(session, aiCodingCaller);
        }

        Long skillId = WorkflowSandboxNodeContract.positiveLong(effective.get("skillId"));
        Long skillVersionId = WorkflowSandboxNodeContract.positiveLong(effective.get("skillVersionId"));
        if (skillId == null || skillVersionId == null) {
            throw new AgentSkillException("SKILL_BINDING_INVALID", HttpStatus.BAD_REQUEST,
                    "Workflow SKILL node requires positive skillId and skillVersionId");
        }

        AttestedSkillSnapshot attested = attestSkillNode(
                request, session, aiCodingCaller, skillId, skillVersionId, effective, projectCode, workflowId);
        config.put(WorkflowSandboxNodeContract.ATTESTED_SNAPSHOT_KEY, attested.toMap());
        return replaceNodeConfig(node, config);
    }

    private void enforceCodeNodePermissions(
            PlatformAuthenticatedSession session,
            boolean aiCodingCaller,
            Map<String, Object> config) {
        if (!WorkflowSandboxNodeContract.requiresCodeAdmin(config)) {
            return;
        }
        if (aiCodingCaller || session == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "CODE SANDBOX execution mode requires platform:admin console authorization");
        }
        authorizationService.requireGlobalPermission(session, PlatformPermissions.PLATFORM_ADMIN);
    }

    private void requireEnvironmentPinPermission(
            PlatformAuthenticatedSession session,
            boolean aiCodingCaller) {
        if (aiCodingCaller || session == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Specifying sandbox environmentId requires platform:admin or skill:script:approve");
        }
        if (!hasGlobalPermission(session, PlatformPermissions.PLATFORM_ADMIN)
                && !hasGlobalPermission(session, SCRIPT_APPROVE_PERMISSION)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Specifying sandbox environmentId requires platform:admin or skill:script:approve");
        }
    }

    private AttestedSkillSnapshot attestSkillNode(
            HttpServletRequest request,
            PlatformAuthenticatedSession session,
            boolean aiCodingCaller,
            Long skillId,
            Long skillVersionId,
            Map<String, Object> effectiveSkillConfig,
            String projectCode, String workflowId) {
        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("skillId", skillId);
        selection.put("skillVersionId", skillVersionId);
        selection.put("scriptPolicy", "DENY");
        Map<String, Object> assembled = aiCodingCaller
                ? skillSnapshotAssembler.assembleForAiCodingProject(
                        Map.of("skills", List.of(selection)), projectCode)
                : workflowId != null && !StringUtils.hasText(projectCode)
                    ? skillSnapshotAssembler.assembleForApplication(
                            request, Map.of("skills", List.of(selection)), null, "WORKFLOW", workflowId)
                    : skillSnapshotAssembler.assemble(request, Map.of("skills", List.of(selection)), projectCode);

        List<?> skills = (List<?>) assembled.get("skills");
        Map<String, Object> base = castMap((Map<?, ?>) skills.get(0));
        boolean hasScripts = Boolean.TRUE.equals(base.get("hasScripts"));
        String mode = WorkflowSandboxNodeContract.normalizeSkillMode(effectiveSkillConfig.get("mode"));
        boolean requiresScriptApproval = WorkflowSandboxNodeContract.SKILL_MODE_SCRIPT.equals(mode) || hasScripts;

        boolean scriptApproved = false;
        if (requiresScriptApproval) {
            if (aiCodingCaller || session == null) {
                throw AgentSkillException.forbidden(
                        "AI Coding credentials cannot approve Workflow Skill script execution");
            }
            authorizationService.requireGlobalPermission(session, SCRIPT_APPROVE_PERMISSION);
            if ("INDEPENDENT".equals(base.get("visibility"))) {
                skillSnapshotAssembler.requireIndependentScriptApproval(session, skillId);
            }
            scriptApproved = true;
        }

        return new AttestedSkillSnapshot(
                WorkflowSandboxNodeContract.positiveLong(base.get("skillId")),
                WorkflowSandboxNodeContract.positiveLong(base.get("skillVersionId")),
                WorkflowSandboxNodeContract.trimToNull(base.get("publisher")),
                WorkflowSandboxNodeContract.trimToNull(base.get("name")),
                WorkflowSandboxNodeContract.trimToNull(base.get("displayName")),
                WorkflowSandboxNodeContract.trimToNull(base.get("visibility")),
                WorkflowSandboxNodeContract.trimToNull(base.get("projectCode")),
                WorkflowSandboxNodeContract.trimToNull(base.get("version")),
                WorkflowSandboxNodeContract.trimToNull(base.get("sourceSha256")),
                WorkflowSandboxNodeContract.trimToNull(base.get("contentTreeSha256")),
                base.get("sourceRoot") == null ? "" : String.valueOf(base.get("sourceRoot")),
                WorkflowSandboxNodeContract.trimToNull(base.get("packageManifestJson")),
                hasScripts,
                scriptApproved
        );
    }

    private boolean hasGlobalPermission(PlatformAuthenticatedSession session, String permission) {
        try {
            authorizationService.requireGlobalPermission(session, permission);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private PlatformAuthenticatedSession currentSession(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Object attr = request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        return attr instanceof PlatformAuthenticatedSession s ? s : null;
    }

    private String resolveProjectCode(Map<String, Object> payload, String fallbackProjectCode) {
        if (StringUtils.hasText(fallbackProjectCode)) {
            return fallbackProjectCode.trim();
        }
        String candidate = WorkflowSandboxNodeContract.trimToNull(payload.get("projectCode"));
        return candidate;
    }

    private Map<String, Object> replaceNodeConfig(Map<String, Object> node, Map<String, Object> config) {
        Map<String, Object> copy = new LinkedHashMap<>(node);
        if (config != null) {
            copy.put("config", config);
        }
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> raw) {
        Map<String, Object> map = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            if (k != null) {
                map.put(String.valueOf(k), v);
            }
        });
        return map;
    }
}

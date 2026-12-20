package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.a2a.application.remoteagent.A2aRemoteBindingSnapshotAssembler;
import com.enterprise.ai.control.agentskill.AgentSkillBindingSnapshotAssembler;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.market.AgentPluginCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Attests Agent bindings and sandbox privileges before draft saves, copies, publication and project migration. */
@org.springframework.stereotype.Component
final class RuntimeAgentBindingGuard {

    private static final String SCRIPT_APPROVE_PERMISSION = "skill:script:approve";
    private static final Pattern SANDBOX_ENV_ID = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,47}$");
    private static final Set<String> SANDBOX_FIELDS = Set.of(
            "enabled", "environmentId", "python", "javascript", "readFiles", "writeFiles", "reuseFiles");
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final List<String> AGENT_SKILL_ATTESTED_FIELDS = List.of(
            "skillId", "skillVersionId", "publisher", "name", "visibility", "projectCode",
            "version", "sourceSha256", "contentTreeSha256", "sourceRoot",
            "packageManifestJson", "riskReportJson", "hasScripts", "activationMode",
            "scriptPolicy", "required", "enabled", "priority");
    private static final List<String> A2A_REMOTE_ATTESTED_FIELDS = List.of(
            "principalId", "remoteAgentId", "remoteAgentRevisionId", "remoteAgentKey",
            "toolName", "description", "allowedSkillIds", "inputModes", "outputModes",
            "riskLevel", "permissionKey", "timeoutMs", "enabled", "priority");

    private final RuntimeProxyClient runtimeProxyClient;
    private final AgentSkillBindingSnapshotAssembler agentSkillBindingSnapshotAssembler;
    private A2aRemoteBindingSnapshotAssembler a2aRemoteBindingSnapshotAssembler;
    private AgentPluginCatalog plugins;

    @org.springframework.beans.factory.annotation.Autowired
    void setAgentPluginCatalog(AgentPluginCatalog plugins) {
        this.plugins = plugins;
    }

    private void checkPlugins(HttpServletRequest request, Map<String, Object> changes) {
        if (plugins == null) return;
        Object session = request == null ? null : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        plugins.validate(session instanceof PlatformAuthenticatedSession actor ? actor : null, changes);
    }

    RuntimeAgentBindingGuard(RuntimeProxyClient runtimeProxyClient,
                             AgentSkillBindingSnapshotAssembler agentSkillBindingSnapshotAssembler) {
        this.runtimeProxyClient = runtimeProxyClient;
        this.agentSkillBindingSnapshotAssembler = agentSkillBindingSnapshotAssembler;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setA2aRemoteBindingSnapshotAssembler(A2aRemoteBindingSnapshotAssembler assembler) {
        this.a2aRemoteBindingSnapshotAssembler = assembler;
    }

    Map<String, Object> assembleDraft(HttpServletRequest request, String agentId, Map<String, Object> body) {
        Map<String, Object> runtimeBody;
        if (agentSkillBindingSnapshotAssembler == null) {
            runtimeBody = body;
        } else {
            String agentProjectCode = body != null && body.containsKey("skills")
                    ? resolveAgentProjectCode(agentId) : null;
            runtimeBody = agentSkillBindingSnapshotAssembler.assemble(request, body, agentProjectCode);
        }
        if (a2aRemoteBindingSnapshotAssembler != null) {
            runtimeBody = a2aRemoteBindingSnapshotAssembler.assemble(
                    request, runtimeBody, agentId);
        }
        checkPlugins(request, runtimeBody);
        return attestSandbox(request, runtimeBody);
    }

    // Store a single copy in configJson. Both public form fields and raw JSON are untrusted.
    static Map<String, Object> attestSandbox(HttpServletRequest request, Map<String, Object> changes) {
        if (changes == null || (!changes.containsKey("sandbox") && !changes.containsKey("configJson"))) return changes;
        try {
            Object raw = changes.get("configJson");
            if (raw != null && !(raw instanceof String)) throw new IllegalArgumentException();
            var config = raw == null || raw.toString().isBlank() ? JSON.createObjectNode() : JSON.readTree(raw.toString());
            if (config == null || !config.isObject()) throw new IllegalArgumentException();
            JsonNode sandbox = changes.get("sandbox") != null ? JSON.valueToTree(changes.get("sandbox")) : config.get("sandbox");
            if (sandbox == null || sandbox.isNull()) return changes;
            if (!sandbox.isObject()) throw new IllegalArgumentException();
            sandbox.fields().forEachRemaining(field -> {
                if (!SANDBOX_FIELDS.contains(field.getKey())) throw new IllegalArgumentException();
                if (field.getKey().equals("environmentId")) {
                    if (!field.getValue().isTextual() || (!field.getValue().asText().isEmpty()
                            && !SANDBOX_ENV_ID.matcher(field.getValue().asText()).matches())) throw new IllegalArgumentException();
                } else if (!field.getValue().isBoolean()) throw new IllegalArgumentException();
            });
            var principal = request == null ? null : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
            boolean admin = principal instanceof PlatformAuthenticatedSession s && s.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN);
            boolean reviewer = principal instanceof PlatformAuthenticatedSession s && s.hasGlobalPermission(SCRIPT_APPROVE_PERMISSION);
            if ((sandbox.path("python").asBoolean() || sandbox.path("javascript").asBoolean()) && !admin) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅平台管理员可授权 AI 自主代码执行");
            }
            if (!sandbox.path("environmentId").asText("").isBlank() && !admin && !reviewer) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号只能自动匹配运行环境");
            }
            ((com.fasterxml.jackson.databind.node.ObjectNode) config).set("sandbox", sandbox);
            var result = new LinkedHashMap<>(changes);
            result.remove("sandbox");
            result.put("configJson", JSON.writeValueAsString(config));
            return result;
        } catch (IllegalArgumentException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Agent 沙箱配置或 configJson 格式错误");
        }
    }

    void requireProjectMigrationAllowed(String agentId, Map<String, Object> body) {
        if (agentSkillBindingSnapshotAssembler == null || body == null
                || (!body.containsKey("projectId") && !body.containsKey("projectCode"))) {
            return;
        }
        ResponseEntity<Object> currentResponse = runtimeProxyClient.getAgent(agentId);
        if (currentResponse == null || !currentResponse.getStatusCode().is2xxSuccessful()
                || !(currentResponse.getBody() instanceof Map<?, ?> current)) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Agent project scope could not be checked before update");
        }
        boolean projectCodeChanged = body.containsKey("projectCode")
                && !Objects.equals(normalizedText(current.get("projectCode")),
                normalizedText(body.get("projectCode")));
        boolean projectIdChanged = body.containsKey("projectId")
                && !Objects.equals(normalizedLong(current.get("projectId")),
                normalizedLong(body.get("projectId")));
        boolean projectChanged = projectCodeChanged || projectIdChanged;
        if (!projectChanged) return;

        ResponseEntity<Object> configResponse = runtimeProxyClient.listAgentConfigVersions(agentId);
        if (configResponse == null || !configResponse.getStatusCode().is2xxSuccessful()
                || !(configResponse.getBody() instanceof Collection<?> versions)) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Agent Skill scopes could not be checked before project migration");
        }
        if (hasProjectScopedSkill(versions)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Agent project cannot change while a saved config references a project-scoped Skill; "
                            + "remove an unpublished draft binding first, otherwise create a new Agent");
        }
    }

    private boolean hasProjectScopedSkill(Collection<?> versions) {
        for (Object version : versions) {
            if (!(version instanceof Map<?, ?> config)
                    || !(config.get("skills") instanceof Collection<?> skills)) {
                continue;
            }
            for (Object value : skills) {
                if (value instanceof Map<?, ?> skill
                        && "PROJECT".equalsIgnoreCase(normalizedText(skill.get("visibility")))) {
                    return true;
                }
            }
        }
        return false;
    }

    private String resolveAgentProjectCode(String agentId) {
        ResponseEntity<Object> response = runtimeProxyClient.getAgent(agentId);
        if (response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Map<?, ?> agent)) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Agent project scope could not be resolved before Skill binding");
        }
        Object value = agent.get("projectCode");
        return value instanceof String text && StringUtils.hasText(text) ? text.trim() : null;
    }

    void revalidateForPublish(HttpServletRequest request,
                              String agentId,
                              Long configVersionId) {
        if (agentSkillBindingSnapshotAssembler == null
                && a2aRemoteBindingSnapshotAssembler == null && plugins == null) {
            return;
        }
        var response = runtimeProxyClient.agentVersion(agentId, configVersionId);
        if (response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Map<?, ?> value)
                || !sameId(value.get("id"), configVersionId) || !agentId.equals(value.get("agentId"))) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Agent config could not be revalidated before publishing");
        }
        var target = stringKeyMap(value);
        checkPlugins(request, target);
        attestSandbox(request, target);
        if (agentSkillBindingSnapshotAssembler != null && target.containsKey("skills")) {
            Object rawSkills = target.get("skills");
            if (!(rawSkills instanceof Collection<?> skills)) {
                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "Agent config returned an invalid Skill binding snapshot");
            }
            if (!skills.isEmpty()) {
                Map<String, Object> canonical = agentSkillBindingSnapshotAssembler.assemble(
                        request, target, resolveAgentProjectCode(agentId));
                requireAttestedSkillSnapshots(skills, canonical.get("skills"));
            }
        }
        revalidateA2aRemoteBindingsForPublish(request, agentId, target);
    }

    private void revalidateA2aRemoteBindingsForPublish(
            HttpServletRequest request,
            String agentId,
            Map<String, Object> target) {
        if (a2aRemoteBindingSnapshotAssembler == null || !target.containsKey("remoteAgents")) return;
        Object persistedValue = target.get("remoteAgents");
        if (!(persistedValue instanceof Collection<?> persisted)) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Agent config returned an invalid A2A remote binding snapshot");
        }
        // The server-owned empty catalog has no remote snapshots to attest.
        // Ordinary Workflow-only publication must not require unrelated A2A management.
        if (persisted.isEmpty()) return;
        Map<String, Object> canonical = a2aRemoteBindingSnapshotAssembler.assemble(
                request, target, agentId);
        requireAttestedSnapshots(
                persisted, canonical.get("remoteAgents"), A2A_REMOTE_ATTESTED_FIELDS,
                "Agent A2A remote binding snapshot differs from the Control catalog; save the draft again before publishing");
    }

    private void requireAttestedSkillSnapshots(Collection<?> persisted, Object canonicalValue) {
        requireAttestedSnapshots(persisted, canonicalValue, AGENT_SKILL_ATTESTED_FIELDS,
                "Agent Skill binding snapshot differs from the Control catalog; save the draft again before publishing");
    }

    private void requireAttestedSnapshots(
            Collection<?> persisted,
            Object canonicalValue,
            List<String> fields,
            String conflictMessage) {
        if (!(canonicalValue instanceof Collection<?> canonical) || persisted.size() != canonical.size()) {
            throw snapshotConflict(conflictMessage);
        }
        var persistedIterator = persisted.iterator();
        var canonicalIterator = canonical.iterator();
        while (persistedIterator.hasNext()) {
            Object persistedValue = persistedIterator.next();
            Object canonicalEntry = canonicalIterator.next();
            if (!(persistedValue instanceof Map<?, ?> persistedMap)
                    || !(canonicalEntry instanceof Map<?, ?> canonicalMap)) {
                throw snapshotConflict(conflictMessage);
            }
            for (String field : fields) {
                if (!sameSnapshotValue(persistedMap.get(field), canonicalMap.get(field))) {
                    throw snapshotConflict(conflictMessage);
                }
            }
        }
    }

    private boolean sameSnapshotValue(Object persisted, Object canonical) {
        if (persisted instanceof Number persistedNumber && canonical instanceof Number canonicalNumber) {
            return new java.math.BigDecimal(persistedNumber.toString())
                    .compareTo(new java.math.BigDecimal(canonicalNumber.toString())) == 0;
        }
        return Objects.equals(persisted, canonical);
    }

    private ResponseStatusException snapshotConflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private boolean sameId(Object value, Long expected) {
        if (expected == null) return false;
        if (value instanceof Number number) return number.longValue() == expected;
        try {
            return value != null && Long.parseLong(String.valueOf(value)) == expected;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private Map<String, Object> stringKeyMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    private String normalizedText(Object value) {
        String text = value == null ? null : String.valueOf(value).trim();
        return StringUtils.hasText(text) ? text : null;
    }

    private Long normalizedLong(Object value) {
        if (value instanceof Number number) return number.longValue();
        try {
            return value == null || !StringUtils.hasText(String.valueOf(value))
                    ? null : Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}

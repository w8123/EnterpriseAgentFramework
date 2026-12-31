package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.model.AgentModelSelection;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.fasterxml.jackson.databind.node.ObjectNode;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery.Reference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

final class RuntimeAgentConfigValidator {

    static final Pattern TOOL_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{1,127}");
    static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    static final Set<String> SKILL_ACTIVATION_MODES = Set.of("MODEL_SELECTED", "ALWAYS", "EXPLICIT");
    static final Set<String> SKILL_SCRIPT_POLICIES = Set.of("DENY", "SANDBOX_REVIEWED");
    static final Set<String> SKILL_VISIBILITIES = Set.of("PRIVATE", "PROJECT", "SHARED", "PUBLIC", "INDEPENDENT");
    static final Set<String> A2A_RISK_LEVELS = Set.of("READ", "WRITE", "IRREVERSIBLE");
    static final Set<String> MANAGED_EXECUTOR_TOOLS = Set.of(
            "managed_executor.start", "managed_executor.status", "managed_executor.read_result");
    static final Set<String> MANAGED_EXECUTOR_CONFIG_FIELDS = Set.of(
            "enabled", "autoRouteEnabled", "allowedTools", "executorProvider", "sandboxProfile", "modelRef",
            "acceptanceProfile", "priority", "maxWallTimeSeconds", "approvalTimeoutSeconds",
            "maxDelegationsPerRun");
    static final Pattern MANAGED_EXECUTOR_IDENTIFIER = Pattern.compile("[A-Za-z0-9._:-]+");

    private RuntimeAgentConfigValidator() {
    }

    static boolean isValidSha256(String value) {
        return value != null && SHA256.matcher(value).matches();
    }

    static Optional<AgentModelSelection> validatePublishable(ObjectMapper objectMapper, RuntimeAgentConfigVersionEntity target) {
        if (!StringUtils.hasText(target.getSystemPrompt())) {
            throw new IllegalArgumentException("发布前请先填写 Agent 的系统提示词");
        }
        if (!StringUtils.hasText(target.getModelInstanceId())) {
            throw new IllegalArgumentException("发布前请先为 Agent 选择模型");
        }
        if (!RuntimeAgentToolCatalogMode.supported(target.getToolCatalogMode())) {
            throw new IllegalArgumentException("Agent toolCatalogMode must be ALLOW_LIST or PROJECT_CAPABILITIES");
        }
        validateConfigJson(objectMapper, target.getConfigJson());
        return AgentModelSelection.read(target.getConfigJson(), target.getModelInstanceId());
    }

    static void validateConfigJson(ObjectMapper objectMapper, String configJson) {
        if (!StringUtils.hasText(configJson)) return;
        try {
            JsonNode root = objectMapper.readTree(configJson);
            if (!root.isObject()) {
                throw new IllegalArgumentException("Agent configJson must be a JSON object");
            }
            AgentPolicyConfig.read(root);
            validateBusinessDiscovery(root.get("businessDiscovery"));
            validateManagedExecutorConfig(root.get("managedExecutor"));
            validateHandoffAgentsConfig(root.get("handoffAgents"));
            validateMiddlewareConfig(root.get("middleware"));
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Agent configJson must be valid JSON", ex);
        }
    }

    static void validateBusinessProject(ObjectMapper mapper, String json, String projectCode) {
        validateDraftBusinessProject(mapper, json, json, () -> projectCode);
    }

    static void pinBusinessScope(ObjectMapper mapper, RuntimeAgentConfigVersionEntity target, String project,
                                 AgentCapabilityScope reviewed) {
        if (!RuntimeAgentToolCatalogMode.projectCapabilities(target.getToolCatalogMode())) {
            if (reviewed != null) throw new RuntimeAgentDraftConflictException();
            return;
        }
        // Never trust a snapshot supplied through the draft JSON in lieu of signed publication facts.
        if (reviewed == null || reviewed.pins() == null || !reviewed.projectCode().equals(project))
            throw new RuntimeAgentDraftConflictException();
        try {
            ObjectNode root = StringUtils.hasText(target.getConfigJson())
                    ? (ObjectNode) mapper.readTree(target.getConfigJson()) : mapper.createObjectNode();
            ObjectNode settings = root.withObject("/businessDiscovery");
            var source = AgentCapabilityScope.selection(settings, project);
            if (!source.withPins(reviewed.pins()).equals(reviewed)) throw new RuntimeAgentDraftConflictException();
            for (var pin : reviewed.pins().entrySet()) {
                String key = pin.getKey();
                boolean enabled = key.startsWith("PAGE:") ? settings.path("pages").asBoolean()
                        : key.startsWith("ACTION:") ? settings.path("actions").asBoolean()
                        : settings.path("interfaces").asBoolean(true);
                if (!enabled || source.pins() != null && !source.pins().getOrDefault(key, List.of()).containsAll(pin.getValue())
                        || "CUSTOM".equals(source.mode()) && (source.exclude().contains(key)
                        || source.modules().isEmpty() && !source.include().contains(key)))
                    throw new RuntimeAgentDraftConflictException();
            }
            if (settings.path("scope") instanceof ObjectNode selection) {
                selection.set("pins", mapper.valueToTree(reviewed.pins()));
            } else {
                settings.set("scope", mapper.valueToTree(reviewed));
            }
            target.setConfigJson(mapper.writeValueAsString(root));
        } catch (java.io.IOException invalid) {
            throw new IllegalArgumentException("Agent configJson must be valid JSON", invalid);
        }
    }

    static void validateDraftBusinessProject(ObjectMapper mapper, String json, String previousConfig,
                                             java.util.function.Supplier<String> projectCode) {
        if (!StringUtils.hasText(json)) return;
        try {
            var settings = mapper.readTree(json).get("businessDiscovery");
            validateBusinessDiscovery(settings);
            if (settings == null || !settings.has("scope")) return;
            var scope = settings.path("scope");
            if (!scope.path("projectCode").asText().equals(projectCode.get()))
                throw new IllegalArgumentException("能力范围与当前项目不匹配，请重新选择");
            // Draft input can discard a snapshot to reselect, but only publication can mint one.
            if (scope.has("pins") && !Objects.equals(json, previousConfig)) {
                var previous = StringUtils.hasText(previousConfig)
                        ? AgentCapabilityScope.parse(mapper.readTree(previousConfig).at("/businessDiscovery/scope")) : null;
                if (!AgentCapabilityScope.parse(scope).equals(previous))
                    throw new IllegalArgumentException("固定范围只能沿用原版本，请按当前目录重新选择");
            }
        } catch (java.io.IOException invalid) {
            throw new IllegalArgumentException("Agent configJson must be valid JSON", invalid);
        }
    }

    private static void validateBusinessDiscovery(JsonNode config) {
        if (config == null) return;
        if (!config.isObject()) throw new IllegalArgumentException("businessDiscovery must be an object");
        AgentCapabilityScope.parse(config.get("scope"));
        com.enterprise.ai.common.agent.AgentBusinessSystem.read(config);
        com.enterprise.ai.common.agent.AgentBusinessSystem.writeRequests(config);
        com.enterprise.ai.common.agent.AgentCapabilityLoading.read(config);
        config.fields().forEachRemaining(entry -> {
            JsonNode value = entry.getValue();
            boolean valid = switch (entry.getKey()) {
                case "interfaces", "pages", "actions", "hybrid" -> value.isBoolean();
                case "scope", "systems", "sourceVersion", "ownerEnabled", "writeRequests", "strategy", "threshold" -> true;
                case "limit" -> value.isIntegralNumber() && value.canConvertToInt()
                        && value.intValue() >= 1 && value.intValue() <= 8;
                case "embeddingModelInstanceId", "rerankModelInstanceId" ->
                        value.isTextual() && value.asText().length() <= 160;
                default -> false;
            };
            if (!valid) throw new IllegalArgumentException("Invalid businessDiscovery field " + entry.getKey());
        });
    }

    static void validateManagedExecutorConfig(JsonNode config) {
        if (config == null || config.isMissingNode()) return;
        if (!config.isObject()) {
            throw new IllegalArgumentException("Agent managedExecutor config must be a JSON object");
        }
        config.fieldNames().forEachRemaining(field -> {
            if (!MANAGED_EXECUTOR_CONFIG_FIELDS.contains(field)) {
                throw new IllegalArgumentException("Agent managedExecutor config contains unsupported field: " + field);
            }
        });
        if (!config.path("enabled").isBoolean()) {
            throw new IllegalArgumentException("Agent managedExecutor.enabled must be boolean");
        }
        if (config.path("enabled").asBoolean() || config.has("executorProvider")) {
            String provider = requiredManagedIdentifier(config, "executorProvider", 32).toUpperCase(Locale.ROOT);
            if (!Set.of("CODEX", "OPENCODE", "DEEPSEEK_HARNESS", "ANTIGRAVITY").contains(provider)) {
                throw new IllegalArgumentException("Agent managedExecutor.executorProvider is invalid");
            }
        }
        if (!config.path("enabled").asBoolean()) return;
        if (config.has("autoRouteEnabled") && !config.path("autoRouteEnabled").isBoolean()) {
            throw new IllegalArgumentException("Agent managedExecutor.autoRouteEnabled must be boolean");
        }
        JsonNode tools = config.path("allowedTools");
        if (!tools.isArray() || tools.isEmpty()) {
            throw new IllegalArgumentException("Agent managedExecutor.allowedTools must be a non-empty array");
        }
        Set<String> names = new LinkedHashSet<>();
        for (JsonNode tool : tools) {
            String name = tool.isTextual() ? tool.asText() : null;
            if (!MANAGED_EXECUTOR_TOOLS.contains(name) || !names.add(name)) {
                throw new IllegalArgumentException("Agent managedExecutor.allowedTools contains an invalid tool");
            }
        }
        String profile = requiredManagedIdentifier(config, "sandboxProfile", 128);
        if (Set.of("ANTIGRAVITY", "DEEPSEEK_HARNESS").contains(config.path("executorProvider").asText("").trim().toUpperCase(Locale.ROOT))
                && !"ANALYZE_READONLY".equals(profile)) {
            throw new IllegalArgumentException("Headless agents require ANALYZE_READONLY");
        }
        if (!Set.of("ANALYZE_READONLY", "WORKSPACE_PATCH").contains(profile)) {
            throw new IllegalArgumentException("Agent managedExecutor.sandboxProfile is invalid");
        }
        requiredManagedIdentifier(config, "acceptanceProfile", 128);
        if (config.has("modelRef") && !config.path("modelRef").isNull()) {
            requiredManagedIdentifier(config, "modelRef", 128);
        }
        requiredManagedInteger(config, "maxWallTimeSeconds", 60, 14_400);
        requiredManagedInteger(config, "approvalTimeoutSeconds", 30, 1_800);
        optionalManagedInteger(config, "priority", -100, 100);
        if (config.has("maxDelegationsPerRun")) {
            requiredManagedInteger(config, "maxDelegationsPerRun", 1, 1);
        }
    }

    private static String requiredManagedIdentifier(JsonNode config, String field, int maximum) {
        JsonNode value = config.path(field);
        if (!value.isTextual()) {
            throw new IllegalArgumentException("Agent managedExecutor." + field + " is required");
        }
        String text = value.asText().trim();
        if (text.isEmpty() || text.length() > maximum || !MANAGED_EXECUTOR_IDENTIFIER.matcher(text).matches()) {
            throw new IllegalArgumentException("Agent managedExecutor." + field + " is invalid");
        }
        return text;
    }

    private static void requiredManagedInteger(JsonNode config, String field, int minimum, int maximum) {
        JsonNode value = config.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt()
                || value.intValue() < minimum || value.intValue() > maximum) {
            throw new IllegalArgumentException("Agent managedExecutor." + field + " is invalid");
        }
    }

    private static void optionalManagedInteger(JsonNode config, String field, int minimum, int maximum) {
        if (config.has(field)) requiredManagedInteger(config, field, minimum, maximum);
    }

    static void validateHandoffAgentsConfig(JsonNode handoff) {
        if (handoff == null || handoff.isMissingNode() || handoff.isNull()) return;
        if (!handoff.isArray() || handoff.size() > 16) {
            throw new IllegalArgumentException("Agent handoffAgents must be a JSON array with at most 16 targets");
        }
        for (JsonNode item : handoff) {
            if (item.isTextual()) {
                if (item.asText().trim().isEmpty()) {
                    throw new IllegalArgumentException("Agent handoffAgents entry cannot be blank");
                }
            } else if (item.isObject()) {
                boolean hasTarget = item.hasNonNull("agentCode") || item.hasNonNull("agentId") || item.hasNonNull("keySlug");
                if (!hasTarget) {
                    throw new IllegalArgumentException("Agent handoffAgents object requires agentCode, agentId, or keySlug");
                }
            } else {
                throw new IllegalArgumentException("Agent handoffAgents items must be strings or objects");
            }
        }
    }

    static void validateMiddlewareConfig(JsonNode mw) {
        if (mw == null || mw.isMissingNode() || mw.isNull()) return;
        if (!mw.isObject()) {
            throw new IllegalArgumentException("Agent middleware config must be a JSON object");
        }
        if (mw.hasNonNull("blockedRegexes")) {
            JsonNode arr = mw.get("blockedRegexes");
            if (!arr.isArray() || arr.size() > 16) {
                throw new IllegalArgumentException("Agent middleware.blockedRegexes must be an array of <= 16 patterns");
            }
            for (JsonNode p : arr) {
                if (!p.isTextual() || p.asText().length() > 256) {
                    throw new IllegalArgumentException("Agent middleware.blockedRegexes pattern is invalid");
                }
                Pattern.compile(p.asText());
            }
        }
        if (mw.hasNonNull("redactRegexes")) {
            JsonNode arr = mw.get("redactRegexes");
            if (!arr.isArray() || arr.size() > 16) {
                throw new IllegalArgumentException("Agent middleware.redactRegexes must be an array of <= 16 rules");
            }
            for (JsonNode r : arr) {
                if (!r.isObject() || !r.path("pattern").isTextual()) {
                    throw new IllegalArgumentException("Agent middleware.redactRegexes entry requires string pattern");
                }
                Pattern.compile(r.path("pattern").asText());
            }
        }
    }

    static String requireA2aRisk(String risk) {
        if (risk == null || !A2A_RISK_LEVELS.contains(risk)) {
            throw new IllegalArgumentException("A2A riskLevel must be READ, WRITE, or IRREVERSIBLE");
        }
        return risk;
    }

    static String workflowToolRisk(String risk, String apiFloor, String businessFloor, Boolean readOnly) {
        String value = risk == null
                ? "IRREVERSIBLE".equals(businessFloor) ? "IRREVERSIBLE"
                : "WRITE".equals(apiFloor) || "WRITE".equals(businessFloor) || Boolean.FALSE.equals(readOnly)
                ? "WRITE" : "READ"
                : requireWorkflowToolRisk(risk);
        assertApiRisk(apiFloor, value, readOnly);
        assertBusinessMethodRisk(businessFloor, value, readOnly);
        return value;
    }

    static String requireWorkflowToolRisk(String risk) {
        if (risk == null || !Set.of("READ", "PAGE_ACTION", "WRITE", "IRREVERSIBLE").contains(risk)) {
            throw new IllegalArgumentException("Agent Workflow Tool riskLevel is invalid");
        }
        return risk;
    }

    static void assertApiRisk(String ownerFloor, String risk, Boolean readOnly) {
        if ("WRITE".equals(ownerFloor) && (Boolean.TRUE.equals(readOnly)
                || risk != null && !("WRITE".equalsIgnoreCase(risk) || "IRREVERSIBLE".equalsIgnoreCase(risk)))) {
            throw new RuntimeAgentConfigService.HttpApiRiskDowngradeException();
        }
    }

    static void assertBusinessMethodRisk(String ownerFloor, String risk, Boolean readOnly) {
        if ("IRREVERSIBLE".equals(ownerFloor) && (Boolean.TRUE.equals(readOnly)
                || risk != null && !"IRREVERSIBLE".equalsIgnoreCase(risk))) {
            throw new IllegalArgumentException("BUSINESS_METHOD_WORKFLOW_RISK_DOWNGRADE: 不可逆业务方法不能降低风险级别");
        }
        if ("WRITE".equals(ownerFloor) && (Boolean.TRUE.equals(readOnly)
                || risk != null && !("WRITE".equalsIgnoreCase(risk) || "IRREVERSIBLE".equalsIgnoreCase(risk)))) {
            throw new IllegalArgumentException("BUSINESS_METHOD_WORKFLOW_RISK_DOWNGRADE: 写业务方法的 Workflow 不能标记为只读；旧版本请先重新发布");
        }
    }

    static void validatePinnedApiRisk(RuntimeAgentWorkflowToolMapper toolMapper,
                                      RuntimeWorkflowToolCatalogQuery workflowCatalog,
                                      RuntimeAgentConfigVersionEntity target,
                                      java.util.function.Consumer<RuntimeWorkflowToolCatalogQuery.Workflow> access) {
        var tools = toolMapper.selectList(Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                .eq(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, target.getId())
                .eq(RuntimeAgentWorkflowToolEntity::getEnabled, true));
        var catalog = workflowCatalog.pinned(tools.stream()
                .map(tool -> new Reference(tool.getWorkflowId(), tool.getWorkflowVersionId())).toList());
        for (var tool : tools) {
            var entry = catalog.get(new Reference(tool.getWorkflowId(), tool.getWorkflowVersionId()));
            if (entry == null || entry.version() == null || !entry.version().executable()) {
                throw new IllegalArgumentException("Agent Workflow Tool requires an executable pinned Workflow version");
            }
            access.accept(entry.workflow());
            workflowToolRisk(requireWorkflowToolRisk(tool.getRiskLevel()),
                    entry.version().httpApiRiskFloor(), entry.version().businessMethodRiskFloor(), tool.getReadOnly());
        }
    }

    static void validateSkillBindings(ObjectMapper objectMapper,
                                      RuntimeAgentSkillBindingMapper skillBindingMapper,
                                      RuntimeAgentConfigVersionEntity target,
                                      String agentProjectCode) {
        List<RuntimeAgentSkillBindingEntity> bindings = skillBindingMapper.selectList(
                Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                        .eq(RuntimeAgentSkillBindingEntity::getAgentId, target.getAgentId())
                        .eq(RuntimeAgentSkillBindingEntity::getAgentConfigVersionId, target.getId()));
        for (RuntimeAgentSkillBindingEntity binding : bindings) {
            String visibility = upperOrDefault(binding.getVisibility(), "");
            if (!SKILL_VISIBILITIES.contains(visibility)
                    || ("INDEPENDENT".equals(visibility) && (StringUtils.hasText(binding.getProjectCode())
                    || StringUtils.hasText(agentProjectCode)))
                    || ("PROJECT".equals(visibility) && !StringUtils.hasText(binding.getProjectCode()))) {
                throw new IllegalArgumentException(
                        "Agent Skill binding has an invalid scope: " + binding.getPublisher() + "/"
                                + binding.getStandardName());
            }
            if ("PROJECT".equals(visibility)
                    && !Objects.equals(trimToNull(binding.getProjectCode()), trimToNull(agentProjectCode))) {
                throw new IllegalArgumentException(
                        "Project-scoped Agent Skill no longer matches the Agent project: "
                                + binding.getPublisher() + "/" + binding.getStandardName());
            }
            if (Boolean.TRUE.equals(binding.getRequired()) && !Boolean.TRUE.equals(binding.getEnabled())) {
                throw new IllegalArgumentException(
                        "Required Agent Skill must be enabled: " + binding.getPublisher() + "/"
                                + binding.getStandardName());
            }
            requiredSha256(binding.getSourceSha256(), "Skill sourceSha256");
            requiredSha256(binding.getContentTreeSha256(), "Skill contentTreeSha256");
            validateSkillManifest(objectMapper, binding.getPackageManifestJson(), binding.getStandardName(),
                    binding.getSourceRoot(), binding.getSourceSha256(), binding.getContentTreeSha256());
            if (Boolean.TRUE.equals(binding.getHasScripts())
                    && !SKILL_SCRIPT_POLICIES.contains(upperOrDefault(binding.getScriptPolicy(), "DENY"))) {
                throw new IllegalArgumentException(
                        "Agent Skill with scripts has an invalid script policy: " + binding.getStandardName());
            }
        }
    }

    static void validateRemoteAgentBindings(ObjectMapper objectMapper,
                                            RuntimeAgentRemoteBindingMapper remoteAgentBindingMapper,
                                            RuntimeAgentWorkflowToolMapper toolMapper,
                                            RuntimeAgentConfigVersionEntity target) {
        List<RuntimeAgentRemoteBindingEntity> bindings = remoteAgentBindingMapper.selectList(
                Wrappers.<RuntimeAgentRemoteBindingEntity>lambdaQuery()
                        .eq(RuntimeAgentRemoteBindingEntity::getAgentId, target.getAgentId())
                        .eq(RuntimeAgentRemoteBindingEntity::getAgentConfigVersionId, target.getId()));
        for (RuntimeAgentRemoteBindingEntity binding : bindings) {
            if (binding.getPrincipalId() == null || binding.getPrincipalId() <= 0
                    || binding.getRemoteAgentId() == null || binding.getRemoteAgentId() <= 0
                    || binding.getRemoteAgentRevisionId() == null
                    || binding.getRemoteAgentRevisionId() <= 0) {
                throw new IllegalArgumentException("A2A binding contains an invalid fixed reference");
            }
            requireToolName(binding.getToolName());
            requiredText(binding.getRemoteAgentKeySnapshot(), 128, "A2A remoteAgentKey");
            requiredText(binding.getDescriptionSnapshot(), 2000, "A2A description");
            requiredText(binding.getPermissionKey(), 160, "A2A permissionKey");
            requireA2aRisk(binding.getRiskLevel());
            if (binding.getTimeoutMs() == null || binding.getTimeoutMs() < 1_000L
                    || binding.getTimeoutMs() > 600_000L) {
                throw new IllegalArgumentException("A2A binding timeout is invalid");
            }
            if (parseStringList(objectMapper, binding.getAllowedSkillIdsJson(), "allowedSkillIdsJson").isEmpty()
                    || parseStringList(objectMapper, binding.getInputModesJson(), "inputModesJson").isEmpty()
                    || parseStringList(objectMapper, binding.getOutputModesJson(), "outputModesJson").isEmpty()) {
                throw new IllegalArgumentException("A2A binding snapshots must not be empty");
            }
        }
        validateUniqueToolNames(objectMapper, toolMapper, remoteAgentBindingMapper, target);
    }

    static void validateUniqueToolNames(ObjectMapper objectMapper, RuntimeAgentWorkflowToolMapper toolMapper,
                                        RuntimeAgentRemoteBindingMapper remoteAgentBindingMapper,
                                        RuntimeAgentConfigVersionEntity target) {
        if (target == null || target.getId() == null) return;
        Set<String> names = new HashSet<>();
        for (var pin : MarketBinding.tools(objectMapper, target.getConfigJson())) names.add(pin.toolName());
        for (RuntimeAgentWorkflowToolEntity tool : toolMapper.selectList(
                Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                        .eq(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, target.getId()))) {
            if (!names.add(tool.getToolName())) {
                throw new IllegalArgumentException(
                        "duplicate Supervisor toolName in Agent config: " + tool.getToolName());
            }
        }
        for (RuntimeAgentRemoteBindingEntity binding : remoteAgentBindingMapper.selectList(
                Wrappers.<RuntimeAgentRemoteBindingEntity>lambdaQuery()
                        .eq(RuntimeAgentRemoteBindingEntity::getAgentConfigVersionId, target.getId()))) {
            if (!names.add(binding.getToolName())) {
                throw new IllegalArgumentException(
                        "A2A and Workflow toolName collision in Agent config: " + binding.getToolName());
            }
        }
    }

    static int positive(int value, String name) {
        if (value <= 0) throw new IllegalArgumentException(name + " must be greater than zero");
        return value;
    }

    static int nonNegative(int value, String name) {
        if (value < 0) throw new IllegalArgumentException(name + " must not be negative");
        return value;
    }

    static void requireToolName(String toolName) {
        if (!StringUtils.hasText(toolName) || !TOOL_NAME.matcher(toolName.trim()).matches()) {
            throw new IllegalArgumentException("invalid Agent Workflow Tool name: " + toolName);
        }
    }

    static String requiredText(String value, int maxLength, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(field + " is required");
        }
        String normalized = value.trim();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(field + " must not exceed " + maxLength + " characters");
        }
        return normalized;
    }

    static List<String> normalizedStringList(List<String> values, int maxLength, int maxItems, String field) {
        if (values == null) return List.of();
        if (values.size() > maxItems) {
            throw new IllegalArgumentException(field + " contains too many values");
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String value : values) {
            result.add(requiredText(value, maxLength, field));
        }
        return List.copyOf(result);
    }

    static String jsonStringList(ObjectMapper objectMapper, List<String> values) {
        try {
            return objectMapper.writeValueAsString(values == null ? List.of() : values);
        } catch (Exception failure) {
            throw new IllegalArgumentException("A2A binding snapshot could not be serialized", failure);
        }
    }

    static List<String> parseStringList(ObjectMapper objectMapper, String json, String field) {
        if (!StringUtils.hasText(json)) return List.of();
        try {
            var type = objectMapper.getTypeFactory().constructCollectionType(List.class, String.class);
            List<String> values = objectMapper.readValue(json, type);
            return normalizedStringList(values, 200, 64, "A2A " + field);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalArgumentException("A2A " + field + " is invalid JSON", failure);
        }
    }

    static String requiredSha256(String value, String field) {
        String normalized = requiredText(value, 64, field).toLowerCase(Locale.ROOT);
        if (!SHA256.matcher(normalized).matches()) {
            throw new IllegalArgumentException(field + " must be a lowercase SHA-256 digest");
        }
        return normalized;
    }

    static String normalizeSourceRoot(String value, String standardName) {
        String root = value == null ? "" : value.trim().replace('\\', '/');
        if (root.isEmpty()) {
            return root;
        }
        if (root.startsWith("/") || root.contains(":") || root.contains("../")
                || root.startsWith("./") || root.contains("//")) {
            throw new IllegalArgumentException("Skill sourceRoot must be a safe relative directory");
        }
        if (!root.endsWith("/")) {
            root = root + "/";
        }
        String withoutSlash = root.substring(0, root.length() - 1);
        String leaf = withoutSlash.substring(withoutSlash.lastIndexOf('/') + 1);
        if (!standardName.equals(leaf)) {
            throw new IllegalArgumentException("Skill sourceRoot must end with the standard Skill name");
        }
        return root;
    }

    static void validateSkillManifest(ObjectMapper objectMapper,
                                      String manifestJson,
                                      String standardName,
                                      String sourceRoot,
                                      String sourceSha256,
                                      String contentTreeSha256) {
        String value = requiredText(manifestJson, 2_000_000, "Skill packageManifestJson");
        try {
            JsonNode manifest = objectMapper.readTree(value);
            if (manifest == null || !manifest.isObject()) {
                throw new IllegalArgumentException("Skill packageManifestJson must be a JSON object");
            }
            requireManifestValue(manifest, "name", standardName);
            requireManifestValue(manifest, "sourceRoot", sourceRoot == null ? "" : sourceRoot);
            requireManifestValue(manifest, "sourceSha256", sourceSha256);
            requireManifestValue(manifest, "contentTreeSha256", contentTreeSha256);
            if (!manifest.path("files").isArray() || manifest.path("files").isEmpty()) {
                throw new IllegalArgumentException("Skill package manifest must contain files");
            }
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException("Skill packageManifestJson must be valid JSON", exception);
        }
    }

    private static void requireManifestValue(JsonNode manifest, String field, String expected) {
        if (!expected.equals(manifest.path(field).asText(null))) {
            throw new IllegalArgumentException("Skill package manifest " + field + " does not match the binding snapshot");
        }
    }

    static void validateOptionalJsonObject(ObjectMapper objectMapper, String value, String field) {
        if (!StringUtils.hasText(value)) {
            return;
        }
        try {
            if (!objectMapper.readTree(value).isObject()) {
                throw new IllegalArgumentException(field + " must be a JSON object");
            }
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException(field + " must be valid JSON", exception);
        }
    }

    static String upperOrDefault(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim().toUpperCase(Locale.ROOT) : fallback;
    }

    static String workflowToolName(String keySlug) {
        String source = StringUtils.hasText(keySlug) ? keySlug.trim() : "workflow_tool";
        String normalized = source.replaceAll("[^A-Za-z0-9_]", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
        if (normalized.isEmpty() || !Character.isLetter(normalized.charAt(0))) {
            normalized = "workflow_" + normalized;
        }
        if (normalized.length() < 2) normalized = "workflow_tool";
        return normalized.length() <= 128 ? normalized : normalized.substring(0, 128);
    }

    static String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    static String firstText(String first, String second) {
        return StringUtils.hasText(first) ? first.trim() : trimToNull(second);
    }
}

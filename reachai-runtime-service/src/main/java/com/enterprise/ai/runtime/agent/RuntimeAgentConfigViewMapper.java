package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigDraftRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigVersionView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentMemoryPolicyView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentPublicationIdentity;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.RemoteAgentBindingRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.RemoteAgentBindingView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.SkillBindingRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.SkillBindingView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.WorkflowToolRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.WorkflowToolView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery.Entry;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery.Reference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.A2A_RISK_LEVELS;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.SKILL_ACTIVATION_MODES;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.SKILL_SCRIPT_POLICIES;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.SKILL_VISIBILITIES;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.assertApiRisk;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.assertBusinessMethodRisk;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.firstText;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.jsonStringList;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.nonNegative;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.normalizeSourceRoot;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.normalizedStringList;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.parseStringList;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.positive;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.requireToolName;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.requiredSha256;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.requiredText;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.trimToNull;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.upperOrDefault;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.validateOptionalJsonObject;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.validateSkillManifest;

final class RuntimeAgentConfigViewMapper {

    static final int DEFAULT_TOTAL_TIMEOUT_MS = 300_000;
    static final int DEFAULT_WORKFLOW_TIMEOUT_MS = 180_000;
    static final int DEFAULT_PAGE_BRIDGE_TIMEOUT_MS = 30_000;

    private RuntimeAgentConfigViewMapper() {
    }

    static List<WorkflowToolView> toToolViews(RuntimeWorkflowToolCatalogQuery workflowCatalog,
                                              List<RuntimeAgentWorkflowToolEntity> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        Map<Reference, Entry> catalog = workflowCatalog.pinned(rows.stream()
                .map(row -> new Reference(row.getWorkflowId(), row.getWorkflowVersionId())).toList());
        List<WorkflowToolView> views = new ArrayList<>();
        for (RuntimeAgentWorkflowToolEntity row : rows) {
            Entry entry = catalog.get(new Reference(row.getWorkflowId(), row.getWorkflowVersionId()));
            var workflow = entry.workflow();
            var version = entry.version();
            views.add(new WorkflowToolView(
                    row.getId(),
                    row.getAgentId(),
                    row.getAgentConfigVersionId(),
                    row.getWorkflowId(),
                    workflow == null ? null : workflow.keySlug(),
                    workflow == null ? null : workflow.name(),
                    version == null ? null : version.version(),
                    version == null ? null : version.id(),
                    row.getToolName(),
                    row.getDescriptionOverride(),
                    firstText(row.getDescriptionOverride(), workflow == null ? null : workflow.description()),
                    row.getInputSchemaOverrideJson(),
                    firstText(row.getInputSchemaOverrideJson(), version == null ? null : version.inputSchemaJson()),
                    row.getOutputSchemaOverrideJson(),
                    firstText(row.getOutputSchemaOverrideJson(), version == null ? null : version.outputSchemaJson()),
                    row.getRiskLevel(),
                    row.getPermissionKey(),
                    row.getReadOnly(),
                    row.getEnabled(),
                    row.getPriority(),
                    row.getCreatedAt(),
                    row.getUpdatedAt()));
        }
        return List.copyOf(views);
    }

    static WorkflowToolRequest toRequest(WorkflowToolView tool) {
        return new WorkflowToolRequest(
                tool.workflowId(),
                tool.toolName(),
                tool.descriptionOverride(),
                tool.inputSchemaOverrideJson(),
                tool.outputSchemaOverrideJson(),
                tool.riskLevel(),
                tool.permissionKey(),
                tool.readOnly(),
                tool.enabled(),
                tool.priority());
    }

    static SkillBindingRequest toRequest(SkillBindingView skill) {
        return new SkillBindingRequest(
                skill.skillId(),
                skill.skillVersionId(),
                skill.publisher(),
                skill.name(),
                skill.displayName(),
                skill.version(),
                "PUBLISHED",
                skill.sourceSha256(),
                skill.contentTreeSha256(),
                skill.sourceRoot(),
                skill.packageManifestJson(),
                skill.riskReportJson(),
                skill.hasScripts(),
                skill.activationMode(),
                skill.scriptPolicy(),
                skill.required(),
                skill.enabled(),
                skill.priority(),
                skill.visibility(),
                skill.projectCode());
    }

    static RemoteAgentBindingRequest toRequest(RemoteAgentBindingView binding) {
        return new RemoteAgentBindingRequest(
                binding.principalId(), binding.remoteAgentId(), binding.remoteAgentRevisionId(),
                binding.remoteAgentKey(), binding.toolName(), binding.description(),
                binding.allowedSkillIds(), binding.inputModes(), binding.outputModes(),
                binding.riskLevel(), binding.permissionKey(), binding.timeoutMs(),
                binding.enabled(), binding.priority());
    }

    static RemoteAgentBindingView toView(ObjectMapper objectMapper, RuntimeAgentRemoteBindingEntity binding) {
        return new RemoteAgentBindingView(
                binding.getId(), binding.getAgentId(), binding.getAgentConfigVersionId(),
                binding.getPrincipalId(), binding.getRemoteAgentId(),
                binding.getRemoteAgentRevisionId(), binding.getRemoteAgentKeySnapshot(),
                binding.getToolName(), binding.getDescriptionSnapshot(),
                parseStringList(objectMapper, binding.getAllowedSkillIdsJson(), "allowedSkillIdsJson"),
                parseStringList(objectMapper, binding.getInputModesJson(), "inputModesJson"),
                parseStringList(objectMapper, binding.getOutputModesJson(), "outputModesJson"),
                binding.getRiskLevel(), binding.getPermissionKey(), binding.getTimeoutMs(),
                binding.getEnabled(), binding.getPriority(), binding.getCreatedAt(),
                binding.getUpdatedAt());
    }

    static SkillBindingView toView(RuntimeAgentSkillBindingEntity skill) {
        return new SkillBindingView(
                skill.getId(),
                skill.getAgentId(),
                skill.getAgentConfigVersionId(),
                skill.getSkillId(),
                skill.getSkillVersionId(),
                skill.getPublisher(),
                skill.getStandardName(),
                skill.getDisplayName(),
                skill.getVersion(),
                skill.getSourceSha256(),
                skill.getContentTreeSha256(),
                skill.getSourceRoot(),
                skill.getPackageManifestJson(),
                skill.getRiskReportJson(),
                skill.getHasScripts(),
                skill.getActivationMode(),
                skill.getScriptPolicy(),
                skill.getRequired(),
                skill.getEnabled(),
                skill.getPriority(),
                skill.getCreatedAt(),
                skill.getUpdatedAt(),
                skill.getVisibility(),
                skill.getProjectCode());
    }

    static AgentConfigVersionView toView(RuntimeAgentConfigVersionEntity entity,
                                         List<WorkflowToolView> tools,
                                         List<SkillBindingView> skills,
                                         List<RemoteAgentBindingView> remoteAgents) {
        return new AgentConfigVersionView(
                entity.getId(),
                entity.getAgentId(),
                entity.getVersionNo(),
                entity.getStatus(),
                entity.getRuntimeType(),
                entity.getSystemPrompt(),
                entity.getModelInstanceId(),
                entity.getMaxPlanSteps(),
                entity.getMaxWorkflowCalls(),
                entity.getMaxReplans(),
                entity.getTotalTimeoutMs(),
                entity.getWorkflowTimeoutMs(),
                entity.getPageBridgeTimeoutMs(),
                entity.getParallelReadOnly(),
                entity.getPolicyProfile(),
                entity.getToolCatalogMode(),
                entity.getConfigJson(),
                entity.getPublishedBy(),
                entity.getPublishedAt(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                tools,
                skills,
                remoteAgents,
                memoryView(entity));
    }

    static AgentMemoryPolicyView memoryView(RuntimeAgentConfigVersionEntity entity) {
        RuntimeAgentMemoryPolicy policy = RuntimeAgentMemoryPolicy.of(RuntimeAgentConfigSnapshot.fromEntity(entity));
        return new AgentMemoryPolicyView(policy.sessionMemoryEnabled(), policy.sessionMemoryWindow(),
                policy.personalMemoryRead(), policy.personalMemoryWrite());
    }

    static AgentPublicationIdentity publicationIdentity(RuntimeAgentEntity agent) {
        return new AgentPublicationIdentity(agent.getName(), agent.getKeySlug(), agent.getDescription(),
                agent.getVisibility(), agent.getAllowedRolesJson(), agent.getEnabled());
    }

    static void copyConfiguration(RuntimeAgentConfigVersionEntity source,
                                  RuntimeAgentConfigVersionEntity target) {
        target.setRuntimeType(source.getRuntimeType());
        target.setSystemPrompt(source.getSystemPrompt());
        target.setModelInstanceId(source.getModelInstanceId());
        target.setMaxPlanSteps(source.getMaxPlanSteps());
        target.setMaxWorkflowCalls(source.getMaxWorkflowCalls());
        target.setMaxReplans(source.getMaxReplans());
        target.setTotalTimeoutMs(source.getTotalTimeoutMs());
        target.setWorkflowTimeoutMs(source.getWorkflowTimeoutMs());
        target.setPageBridgeTimeoutMs(source.getPageBridgeTimeoutMs());
        target.setParallelReadOnly(source.getParallelReadOnly());
        target.setPolicyProfile(source.getPolicyProfile());
        target.setToolCatalogMode(source.getToolCatalogMode());
        target.setSessionMemoryEnabled(source.getSessionMemoryEnabled());
        target.setSessionMemoryWindow(source.getSessionMemoryWindow());
        target.setPersonalMemoryRead(source.getPersonalMemoryRead());
        target.setPersonalMemoryWrite(source.getPersonalMemoryWrite());
        target.setConfigJson(source.getConfigJson());
    }

    static void apply(AgentConfigDraftRequest request, RuntimeAgentConfigVersionEntity target) {
        if (StringUtils.hasText(request.runtimeType())) target.setRuntimeType(request.runtimeType().trim());
        if (request.systemPrompt() != null) target.setSystemPrompt(request.systemPrompt());
        if (request.modelInstanceId() != null) target.setModelInstanceId(trimToNull(request.modelInstanceId()));
        if (request.maxPlanSteps() != null) target.setMaxPlanSteps(positive(request.maxPlanSteps(), "maxPlanSteps"));
        if (request.maxWorkflowCalls() != null) target.setMaxWorkflowCalls(positive(request.maxWorkflowCalls(), "maxWorkflowCalls"));
        if (request.maxReplans() != null) target.setMaxReplans(nonNegative(request.maxReplans(), "maxReplans"));
        if (request.totalTimeoutMs() != null) target.setTotalTimeoutMs(positive(request.totalTimeoutMs(), "totalTimeoutMs"));
        if (request.workflowTimeoutMs() != null) target.setWorkflowTimeoutMs(positive(request.workflowTimeoutMs(), "workflowTimeoutMs"));
        if (request.pageBridgeTimeoutMs() != null) target.setPageBridgeTimeoutMs(positive(request.pageBridgeTimeoutMs(), "pageBridgeTimeoutMs"));
        if (request.parallelReadOnly() != null) target.setParallelReadOnly(request.parallelReadOnly());
        if (StringUtils.hasText(request.policyProfile())) target.setPolicyProfile(request.policyProfile().trim());
        if (StringUtils.hasText(request.toolCatalogMode())) target.setToolCatalogMode(request.toolCatalogMode().trim());
        if (request.configJson() != null) target.setConfigJson(request.configJson());
        AgentMemoryPolicyView memory = request.memory();
        if (memory != null) {
            if (memory.sessionMemoryEnabled() != null) target.setSessionMemoryEnabled(memory.sessionMemoryEnabled());
            if (memory.sessionMemoryWindow() != null) {
                target.setSessionMemoryWindow(RuntimeAgentMemoryPolicy.requireWindow(memory.sessionMemoryWindow()));
            }
            if (memory.personalMemoryRead() != null) target.setPersonalMemoryRead(memory.personalMemoryRead());
            if (memory.personalMemoryWrite() != null) {
                target.setPersonalMemoryWrite(RuntimeAgentMemoryPolicy.requireWrite(memory.personalMemoryWrite()));
            }
        }
    }

    static void applyDefaults(RuntimeAgentConfigVersionEntity target) {
        if (!StringUtils.hasText(target.getRuntimeType())) target.setRuntimeType("AGENTSCOPE");
        if (target.getMaxPlanSteps() == null) target.setMaxPlanSteps(6);
        if (target.getMaxWorkflowCalls() == null) target.setMaxWorkflowCalls(4);
        if (target.getMaxReplans() == null) target.setMaxReplans(2);
        if (target.getTotalTimeoutMs() == null) target.setTotalTimeoutMs(DEFAULT_TOTAL_TIMEOUT_MS);
        if (target.getWorkflowTimeoutMs() == null) target.setWorkflowTimeoutMs(DEFAULT_WORKFLOW_TIMEOUT_MS);
        if (target.getPageBridgeTimeoutMs() == null) target.setPageBridgeTimeoutMs(DEFAULT_PAGE_BRIDGE_TIMEOUT_MS);
        if (target.getParallelReadOnly() == null) target.setParallelReadOnly(true);
        if (!StringUtils.hasText(target.getPolicyProfile())) target.setPolicyProfile("STANDARD");
        if (!StringUtils.hasText(target.getToolCatalogMode())) target.setToolCatalogMode("ALLOW_LIST");
        if (target.getSessionMemoryEnabled() == null) {
            target.setSessionMemoryEnabled(RuntimeAgentMemoryPolicy.DEFAULT.sessionMemoryEnabled());
        }
        if (target.getSessionMemoryWindow() == null) {
            target.setSessionMemoryWindow(RuntimeAgentMemoryPolicy.DEFAULT.sessionMemoryWindow());
        }
        if (target.getPersonalMemoryRead() == null) {
            target.setPersonalMemoryRead(RuntimeAgentMemoryPolicy.DEFAULT.personalMemoryRead());
        }
        if (!StringUtils.hasText(target.getPersonalMemoryWrite())) {
            target.setPersonalMemoryWrite(RuntimeAgentMemoryPolicy.DEFAULT.personalMemoryWrite());
        }
    }

    static AgentConfigDraftRequest emptyDraft() {
        return new AgentConfigDraftRequest(null, null, null, null, null, null, null, null, null,
                null, null, null, null, null);
    }

    static void insertWorkflowTool(RuntimeAgentWorkflowToolMapper toolMapper,
                                   String agentId,
                                   Long configVersionId,
                                   WorkflowToolRequest request,
                                   Entry entry,
                                   int priority) {
        String workflowId = request.workflowId().trim();
        var workflow = entry.workflow();
        String toolName = firstText(request.toolName(), workflow.keySlug());
        RuntimeAgentWorkflowToolEntity entity = new RuntimeAgentWorkflowToolEntity();
        entity.setAgentId(agentId);
        entity.setAgentConfigVersionId(configVersionId);
        entity.setWorkflowId(workflowId);
        entity.setWorkflowVersionId(entry.version().id());
        entity.setToolName(toolName);
        entity.setDescriptionOverride(trimToNull(request.descriptionOverride()));
        entity.setInputSchemaOverrideJson(trimToNull(request.inputSchemaOverrideJson()));
        entity.setOutputSchemaOverrideJson(trimToNull(request.outputSchemaOverrideJson()));
        String ownerFloor = entry.version().httpApiRiskFloor();
        assertApiRisk(ownerFloor, request.riskLevel(), request.readOnly());
        String businessFloor = entry.version().businessMethodRiskFloor();
        assertBusinessMethodRisk(businessFloor, request.riskLevel(), request.readOnly());
        entity.setRiskLevel(firstText(request.riskLevel(), "IRREVERSIBLE".equals(businessFloor) ? "IRREVERSIBLE"
                : "WRITE".equals(ownerFloor) || "WRITE".equals(businessFloor) || Boolean.FALSE.equals(request.readOnly())
                        ? "WRITE" : "READ"));
        entity.setPermissionKey(firstText(request.permissionKey(), "workflow:" + workflow.keySlug()));
        entity.setReadOnly(request.readOnly() == null ? !("WRITE".equalsIgnoreCase(entity.getRiskLevel())
                || "IRREVERSIBLE".equalsIgnoreCase(entity.getRiskLevel())) : request.readOnly());
        entity.setEnabled(request.enabled() == null || request.enabled());
        entity.setPriority(priority);
        LocalDateTime now = LocalDateTime.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        toolMapper.insert(entity);
    }

    static void replaceSkills(ObjectMapper objectMapper,
                              RuntimeAgentSkillBindingMapper skillBindingMapper,
                              String agentId,
                              RuntimeAgentConfigVersionEntity draft,
                              List<SkillBindingRequest> requests) {
        if (!"DRAFT".equalsIgnoreCase(draft.getStatus())) {
            throw new IllegalArgumentException("published Agent Skill bindings are immutable");
        }
        skillBindingMapper.delete(Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                .eq(RuntimeAgentSkillBindingEntity::getAgentConfigVersionId, draft.getId()));
        if (requests == null || requests.isEmpty()) {
            return;
        }
        Map<String, Boolean> identities = new LinkedHashMap<>();
        Map<Long, Boolean> versionIds = new LinkedHashMap<>();
        int index = 0;
        for (SkillBindingRequest request : requests) {
            if (request == null || request.skillId() == null || request.skillVersionId() == null) {
                throw new IllegalArgumentException("skillId and skillVersionId are required for Agent Skill binding");
            }
            if (!"PUBLISHED".equalsIgnoreCase(request.catalogStatus())) {
                throw new IllegalArgumentException("Agent Skill binding requires a PUBLISHED catalog version");
            }
            String publisher = requiredText(request.publisher(), 64, "Skill publisher").toLowerCase(Locale.ROOT);
            String standardName = requiredText(request.name(), 64, "Skill name");
            String version = requiredText(request.version(), 64, "Skill version");
            String visibility = upperOrDefault(request.visibility(), "");
            if (!SKILL_VISIBILITIES.contains(visibility)) {
                throw new IllegalArgumentException("Skill visibility must be PRIVATE, PROJECT, SHARED, or PUBLIC");
            }
            String skillProjectCode = trimToNull(request.projectCode());
            if ("PROJECT".equals(visibility) && !StringUtils.hasText(skillProjectCode)) {
                throw new IllegalArgumentException("Project-scoped Agent Skill requires projectCode");
            }
            if (!"PROJECT".equals(visibility)) skillProjectCode = null;
            String sourceSha256 = requiredSha256(request.sourceSha256(), "Skill sourceSha256");
            String contentTreeSha256 = requiredSha256(request.contentTreeSha256(), "Skill contentTreeSha256");
            String sourceRoot = normalizeSourceRoot(request.sourceRoot(), standardName);
            validateSkillManifest(objectMapper, request.packageManifestJson(), standardName, sourceRoot,
                    sourceSha256, contentTreeSha256);
            validateOptionalJsonObject(objectMapper, request.riskReportJson(), "Skill riskReportJson");

            String identity = publisher + "/" + standardName;
            if (identities.putIfAbsent(identity, true) != null) {
                throw new IllegalArgumentException("duplicate Skill in Agent config: " + identity);
            }
            if (versionIds.putIfAbsent(request.skillVersionId(), true) != null) {
                throw new IllegalArgumentException("duplicate Skill version in Agent config: " + request.skillVersionId());
            }

            String activationMode = upperOrDefault(request.activationMode(), "MODEL_SELECTED");
            if (!SKILL_ACTIVATION_MODES.contains(activationMode)) {
                throw new IllegalArgumentException("Skill activationMode must be MODEL_SELECTED, ALWAYS, or EXPLICIT");
            }
            String scriptPolicy = upperOrDefault(request.scriptPolicy(), "DENY");
            if (!SKILL_SCRIPT_POLICIES.contains(scriptPolicy)) {
                throw new IllegalArgumentException("Skill scriptPolicy must be DENY or SANDBOX_REVIEWED");
            }

            RuntimeAgentSkillBindingEntity entity = new RuntimeAgentSkillBindingEntity();
            entity.setAgentId(agentId);
            entity.setAgentConfigVersionId(draft.getId());
            entity.setSkillId(request.skillId());
            entity.setSkillVersionId(request.skillVersionId());
            entity.setPublisher(publisher);
            entity.setStandardName(standardName);
            entity.setDisplayName(trimToNull(request.displayName()));
            entity.setVisibility(visibility);
            entity.setProjectCode(skillProjectCode);
            entity.setVersion(version);
            entity.setSourceSha256(sourceSha256);
            entity.setContentTreeSha256(contentTreeSha256);
            entity.setSourceRoot(sourceRoot);
            entity.setPackageManifestJson(request.packageManifestJson());
            entity.setRiskReportJson(trimToNull(request.riskReportJson()));
            entity.setHasScripts(Boolean.TRUE.equals(request.hasScripts()));
            entity.setActivationMode(activationMode);
            entity.setScriptPolicy(scriptPolicy);
            entity.setRequired(Boolean.TRUE.equals(request.required()));
            entity.setEnabled(request.enabled() == null || request.enabled());
            entity.setPriority(index);
            LocalDateTime now = LocalDateTime.now();
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            skillBindingMapper.insert(entity);
            index++;
        }
    }

    static void replaceRemoteAgents(ObjectMapper objectMapper,
                                    RuntimeAgentRemoteBindingMapper remoteAgentBindingMapper,
                                    String agentId,
                                    RuntimeAgentConfigVersionEntity draft,
                                    List<RemoteAgentBindingRequest> requests) {
        if (!"DRAFT".equalsIgnoreCase(draft.getStatus())) {
            throw new IllegalArgumentException("published Agent A2A bindings are immutable");
        }
        remoteAgentBindingMapper.delete(Wrappers.<RuntimeAgentRemoteBindingEntity>lambdaQuery()
                .eq(RuntimeAgentRemoteBindingEntity::getAgentConfigVersionId, draft.getId()));
        if (requests == null || requests.isEmpty()) return;
        Map<Long, Boolean> revisions = new LinkedHashMap<>();
        Map<String, Boolean> toolNames = new LinkedHashMap<>();
        int index = 0;
        for (RemoteAgentBindingRequest request : requests) {
            if (request == null || request.principalId() == null || request.principalId() <= 0
                    || request.remoteAgentId() == null || request.remoteAgentId() <= 0
                    || request.remoteAgentRevisionId() == null
                    || request.remoteAgentRevisionId() <= 0) {
                throw new IllegalArgumentException(
                        "principalId, remoteAgentId, and remoteAgentRevisionId are required for A2A binding");
            }
            String remoteAgentKey = requiredText(request.remoteAgentKey(), 128, "A2A remoteAgentKey");
            String toolName = requiredText(request.toolName(), 128, "A2A toolName");
            requireToolName(toolName);
            String description = requiredText(request.description(), 2000, "A2A description");
            List<String> allowedSkills = normalizedStringList(request.allowedSkillIds(), 200, 64, "A2A allowedSkillIds");
            List<String> inputModes = normalizedStringList(request.inputModes(), 128, 32, "A2A inputModes");
            List<String> outputModes = normalizedStringList(request.outputModes(), 128, 32, "A2A outputModes");
            if (allowedSkills.isEmpty() || inputModes.isEmpty() || outputModes.isEmpty()) {
                throw new IllegalArgumentException("A2A binding requires skill, input-mode, and output-mode allowlists");
            }
            if (revisions.putIfAbsent(request.remoteAgentRevisionId(), true) != null) {
                throw new IllegalArgumentException("duplicate remote Agent revision in Agent config");
            }
            if (toolNames.putIfAbsent(toolName, true) != null) {
                throw new IllegalArgumentException("duplicate A2A toolName in Agent config: " + toolName);
            }
            String risk = upperOrDefault(request.riskLevel(), "READ");
            if (!A2A_RISK_LEVELS.contains(risk)) {
                throw new IllegalArgumentException("A2A riskLevel must be READ, WRITE, or IRREVERSIBLE");
            }
            String permissionKey = requiredText(request.permissionKey(), 160, "A2A permissionKey");
            long timeoutMs = request.timeoutMs() == null ? 60_000L : request.timeoutMs();
            if (timeoutMs < 1_000L || timeoutMs > 600_000L) {
                throw new IllegalArgumentException("A2A timeoutMs must be between 1000 and 600000");
            }
            RuntimeAgentRemoteBindingEntity entity = new RuntimeAgentRemoteBindingEntity();
            entity.setAgentId(agentId);
            entity.setAgentConfigVersionId(draft.getId());
            entity.setPrincipalId(request.principalId());
            entity.setRemoteAgentId(request.remoteAgentId());
            entity.setRemoteAgentRevisionId(request.remoteAgentRevisionId());
            entity.setRemoteAgentKeySnapshot(remoteAgentKey);
            entity.setToolName(toolName);
            entity.setDescriptionSnapshot(description);
            entity.setAllowedSkillIdsJson(jsonStringList(objectMapper, allowedSkills));
            entity.setInputModesJson(jsonStringList(objectMapper, inputModes));
            entity.setOutputModesJson(jsonStringList(objectMapper, outputModes));
            entity.setRiskLevel(risk);
            entity.setPermissionKey(permissionKey);
            entity.setTimeoutMs(timeoutMs);
            entity.setEnabled(request.enabled() == null || request.enabled());
            entity.setPriority(index);
            LocalDateTime now = LocalDateTime.now();
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            remoteAgentBindingMapper.insert(entity);
            index++;
        }
    }

    static void copyActiveTools(RuntimeAgentWorkflowToolMapper toolMapper,
                                String agentId,
                                Long draftId,
                                List<RuntimeAgentWorkflowToolEntity> activeSnapshot) {
        for (RuntimeAgentWorkflowToolEntity source : activeSnapshot) {
            RuntimeAgentWorkflowToolEntity copy = new RuntimeAgentWorkflowToolEntity();
            copy.setAgentId(agentId);
            copy.setAgentConfigVersionId(draftId);
            copy.setWorkflowId(source.getWorkflowId());
            copy.setWorkflowVersionId(source.getWorkflowVersionId());
            copy.setToolName(source.getToolName());
            copy.setDescriptionOverride(source.getDescriptionOverride());
            copy.setInputSchemaOverrideJson(source.getInputSchemaOverrideJson());
            copy.setOutputSchemaOverrideJson(source.getOutputSchemaOverrideJson());
            copy.setRiskLevel(source.getRiskLevel());
            copy.setPermissionKey(source.getPermissionKey());
            copy.setReadOnly(source.getReadOnly());
            copy.setEnabled(source.getEnabled());
            copy.setPriority(source.getPriority());
            LocalDateTime now = LocalDateTime.now();
            copy.setCreatedAt(now);
            copy.setUpdatedAt(now);
            toolMapper.insert(copy);
        }
    }

    static void copyActiveSkills(RuntimeAgentSkillBindingMapper skillBindingMapper,
                                 String agentId,
                                 Long activeVersionId,
                                 Long draftId) {
        List<RuntimeAgentSkillBindingEntity> activeSnapshot = skillBindingMapper.selectList(
                Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                        .eq(RuntimeAgentSkillBindingEntity::getAgentId, agentId)
                        .eq(RuntimeAgentSkillBindingEntity::getAgentConfigVersionId, activeVersionId)
                        .orderByAsc(RuntimeAgentSkillBindingEntity::getPriority)
                        .orderByAsc(RuntimeAgentSkillBindingEntity::getId));
        for (RuntimeAgentSkillBindingEntity source : activeSnapshot) {
            RuntimeAgentSkillBindingEntity copy = new RuntimeAgentSkillBindingEntity();
            copy.setAgentId(agentId);
            copy.setAgentConfigVersionId(draftId);
            copy.setSkillId(source.getSkillId());
            copy.setSkillVersionId(source.getSkillVersionId());
            copy.setPublisher(source.getPublisher());
            copy.setStandardName(source.getStandardName());
            copy.setDisplayName(source.getDisplayName());
            copy.setVisibility(source.getVisibility());
            copy.setProjectCode(source.getProjectCode());
            copy.setVersion(source.getVersion());
            copy.setSourceSha256(source.getSourceSha256());
            copy.setContentTreeSha256(source.getContentTreeSha256());
            copy.setSourceRoot(source.getSourceRoot());
            copy.setPackageManifestJson(source.getPackageManifestJson());
            copy.setRiskReportJson(source.getRiskReportJson());
            copy.setHasScripts(source.getHasScripts());
            copy.setActivationMode(source.getActivationMode());
            copy.setScriptPolicy(source.getScriptPolicy());
            copy.setRequired(source.getRequired());
            copy.setEnabled(source.getEnabled());
            copy.setPriority(source.getPriority());
            LocalDateTime now = LocalDateTime.now();
            copy.setCreatedAt(now);
            copy.setUpdatedAt(now);
            skillBindingMapper.insert(copy);
        }
    }

    static void copyActiveRemoteAgents(RuntimeAgentRemoteBindingMapper remoteAgentBindingMapper,
                                       String agentId,
                                       Long activeVersionId,
                                       Long draftId) {
        for (RuntimeAgentRemoteBindingEntity source : remoteAgentBindingMapper.selectList(
                Wrappers.<RuntimeAgentRemoteBindingEntity>lambdaQuery()
                        .eq(RuntimeAgentRemoteBindingEntity::getAgentId, agentId)
                        .eq(RuntimeAgentRemoteBindingEntity::getAgentConfigVersionId, activeVersionId)
                        .orderByAsc(RuntimeAgentRemoteBindingEntity::getPriority)
                        .orderByAsc(RuntimeAgentRemoteBindingEntity::getId))) {
            RuntimeAgentRemoteBindingEntity copy = new RuntimeAgentRemoteBindingEntity();
            copy.setAgentId(agentId);
            copy.setAgentConfigVersionId(draftId);
            copy.setPrincipalId(source.getPrincipalId());
            copy.setRemoteAgentId(source.getRemoteAgentId());
            copy.setRemoteAgentRevisionId(source.getRemoteAgentRevisionId());
            copy.setRemoteAgentKeySnapshot(source.getRemoteAgentKeySnapshot());
            copy.setToolName(source.getToolName());
            copy.setDescriptionSnapshot(source.getDescriptionSnapshot());
            copy.setAllowedSkillIdsJson(source.getAllowedSkillIdsJson());
            copy.setInputModesJson(source.getInputModesJson());
            copy.setOutputModesJson(source.getOutputModesJson());
            copy.setRiskLevel(source.getRiskLevel());
            copy.setPermissionKey(source.getPermissionKey());
            copy.setTimeoutMs(source.getTimeoutMs());
            copy.setPriority(source.getPriority());
            copy.setEnabled(source.getEnabled());
            LocalDateTime now = LocalDateTime.now();
            copy.setCreatedAt(now);
            copy.setUpdatedAt(now);
            remoteAgentBindingMapper.insert(copy);
        }
    }
}

package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.model.AgentModelSelection;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketExecution;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigDraftRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigVersionView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigVersionsView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftEditCommand;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftEditView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftPublicationView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftVersionCommand;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.RemoteAgentBindingRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.RemoteAgentBindingView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.SkillBindingRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.SkillBindingView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.WorkflowToolRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.WorkflowToolView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowFreshnessViews.PublishLatestWorkflowsResult;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowFreshnessViews.WorkflowPinFreshness;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery.Entry;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery.Reference;
import com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract;
import com.enterprise.ai.runtime.sandbox.SandboxConsumerService;
import com.enterprise.ai.runtime.sandbox.SandboxSkillContract;
import com.fasterxml.jackson.databind.JsonNode;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.prompt.RuntimePromptReferences;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.firstText;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.isValidSha256;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.requireToolName;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.trimToNull;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigValidator.workflowToolName;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigViewMapper.apply;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigViewMapper.applyDefaults;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigViewMapper.copyConfiguration;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigViewMapper.memoryView;
import static com.enterprise.ai.runtime.agent.RuntimeAgentConfigViewMapper.publicationIdentity;

@Service
@RequiredArgsConstructor
public class RuntimeAgentConfigService {

    private final RuntimeAgentConfigVersionMapper configMapper;
    private final RuntimeAgentWorkflowToolMapper toolMapper;
    private final RuntimeAgentSkillBindingMapper skillBindingMapper;
    private final RuntimeAgentRemoteBindingMapper remoteAgentBindingMapper;
    private final RuntimeAgentMapper agentMapper;
    private final RuntimeWorkflowToolCatalogQuery workflowCatalog;
    private final ObjectMapper objectMapper;
    private RuntimeControlCatalogClient promptCatalog;
    private RuntimeModuleReferences moduleReferences;
    private RuntimeAgentDependencyGuard dependencyGuard;
    @Autowired
    private RuntimeAgentModels modelSelection;
    @Autowired(required = false)
    private RuntimeMarketExecution market;
    @org.springframework.beans.factory.annotation.Value("${eaf.agent.composition.pause-activation:false}")
    private boolean pauseActivation;

    private void requireMarketBindings(RuntimeAgentEntity agent, List<MarketBinding> pins, boolean mounted) {
        for (var pin : pins) {
            if (market == null) throw new IllegalArgumentException("市场服务不可用");
            market.requireAgent(agent.getId(), pin, mounted || "SDK".equalsIgnoreCase(agent.getDefinitionAuthority())
                    || !RuntimeAgentDependencyGuard.independent(agent.getId(), agent.getProjectId(), agent.getProjectCode()));
        }
    }

    @Autowired
    void setDependencyGuard(RuntimeAgentDependencyGuard guard) {
        this.dependencyGuard = guard;
    }

    @Autowired
    void setModuleReferences(RuntimeModuleReferences references) {
        this.moduleReferences = references;
    }

    private void checkModuleKeys(String agentId, String config) {
        if (!StringUtils.hasText(config)) return;
        try {
            var settings = objectMapper.readTree(config).path("businessDiscovery");
            for (var system : AgentBusinessSystem.read(settings)) {
                if (!system.scope().modules().isEmpty()) moduleReferences.checkSaved(system);
            }
            var modules = settings.at("/scope/modules");
            if (!modules.isObject()) return;
            for (var keys = modules.fieldNames(); keys.hasNext();) {
                if (keys.next().startsWith(AgentCapabilityScope.PROJECT_MODULE)) {
                    moduleReferences.checkSaved(requireAgent(agentId), config);
                    return;
                }
            }
        } catch (java.io.IOException invalid) {
            throw new IllegalArgumentException("无法解析模块范围", invalid);
        }
    }
    private ObjectProvider<AgentPlannerProfiles> plannerProfiles;

    @Autowired
    void setPlannerProfiles(ObjectProvider<AgentPlannerProfiles> profiles) {
        this.plannerProfiles = profiles;
    }

    @Autowired(required = false)
    private com.enterprise.ai.runtime.decision.DecisionEngines engines;
    @Autowired
    private com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery policyWorkflows;

    private RuntimeAgentPolicyBindings policies() {
        return new RuntimeAgentPolicyBindings(objectMapper, plannerProfiles, engines, policyWorkflows,
                this::requireAgent, this::snapshotTools);
    }

    @Autowired
    void setPromptCatalog(RuntimeControlCatalogClient promptCatalog) {
        this.promptCatalog = promptCatalog;
    }

    private RuntimeAgentDraftRevision draftRevision;
    private SandboxConsumerService sandboxConsumer;

    @Autowired
    void setSandboxConsumer(SandboxConsumerService sandboxConsumer) {
        this.sandboxConsumer = sandboxConsumer;
    }

    void verifySandbox(RuntimeAgentConfigVersionEntity target) {
        if (!StringUtils.hasText(target.getConfigJson())) return;
        try {
            var sandbox = objectMapper.readTree(target.getConfigJson()).path("sandbox");
            if (!sandbox.path("enabled").asBoolean(false)) return;
            if (sandboxConsumer == null) throw new IllegalStateException("沙箱服务不可用");
            String env = sandbox.path("environmentId").asText("");
            String source = "agent/" + target.getAgentId();
            boolean python = sandbox.path("python").asBoolean(false);
            boolean javascript = sandbox.path("javascript").asBoolean(false);
            if (python) sandboxConsumer.verifyCode(source, env, "python");
            if (javascript) sandboxConsumer.verifyCode(source, env, "node");
            boolean reviewed = false;
            for (var skill : skillBindingMapper.selectList(Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                    .eq(RuntimeAgentSkillBindingEntity::getAgentConfigVersionId, target.getId())
                    .eq(RuntimeAgentSkillBindingEntity::getAgentId, target.getAgentId()))) {
                if (Boolean.FALSE.equals(skill.getEnabled()) || !"SANDBOX_REVIEWED".equals(skill.getScriptPolicy())) continue;
                var requirements = SandboxSkillContract.parse(skill.getPackageManifestJson()).required();
                var runtimes = new java.util.LinkedHashSet<String>();
                for (var file : objectMapper.readTree(skill.getPackageManifestJson()).path("files")) {
                    String path = file.path("path").asText("");
                    if (!path.startsWith("scripts/") || !"SCRIPT".equals(file.path("kind").asText())) continue;
                    var runtime = WorkflowSandboxNodeContract.resolveRuntimeForScriptPath(path);
                    if (runtime != null) runtimes.add(runtime);
                }
                if (runtimes.isEmpty()) throw new IllegalArgumentException("Skill 未登记可执行脚本：" + skill.getStandardName());
                for (var runtime : runtimes) {
                    sandboxConsumer.verify(skill.getPublisher() + "/" + skill.getStandardName(), env, runtime, requirements);
                }
                reviewed = true;
            }
            if (!reviewed && !python && !javascript) sandboxConsumer.verify(source, env, null, List.of());
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalArgumentException("无法读取 Agent 沙箱配置或 Skill 清单", ex);
        }
    }

    @Autowired
    void setDraftRevision(RuntimeAgentDraftRevision draftRevision) {
        this.draftRevision = draftRevision;
    }

    public List<AgentConfigVersionView> list(String agentId) {
        requireAgent(agentId);
        return versions().load(agentId, "");
    }

    public record VersionPage(List<AgentConfigVersionView> items, long total) {}

    public VersionPage history(String agentId, int page, int size) {
        requireAgent(agentId);
        if (page < 1 || size < 1 || size > 50) throw new IllegalArgumentException("Invalid history page");
        var total = configMapper.selectCount(Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                .eq(RuntimeAgentConfigVersionEntity::getAgentId, agentId));
        return new VersionPage(versions().load(agentId, "LIMIT " + size + " OFFSET " + (page - 1L) * size), total);
    }

    public AgentConfigVersionView detail(String agentId, Long versionId) {
        return toView(requireVersion(agentId, versionId));
    }

    private RuntimeAgentVersionReader versions() {
        return new RuntimeAgentVersionReader(configMapper, toolMapper, skillBindingMapper,
                remoteAgentBindingMapper, workflowCatalog, objectMapper);
    }

    public Optional<RuntimeAgentConfigVersionEntity> find(Long configVersionId) {
        return configVersionId == null
                ? Optional.empty()
                : Optional.ofNullable(configMapper.selectById(configVersionId));
    }

    public Optional<RuntimeAgentConfigVersionEntity> resolveActive(String agentId) {
        RuntimeAgentEntity agent = requireAgent(agentId);
        if (agent.getActiveConfigVersionId() != null) {
            RuntimeAgentConfigVersionEntity active = configMapper.selectById(agent.getActiveConfigVersionId());
            if (active != null && agentId.equals(active.getAgentId()) && "ACTIVE".equalsIgnoreCase(active.getStatus())) {
                return Optional.of(active);
            }
        }
        return Optional.empty();
    }

    /** Immutable active configuration for callers outside the Agent persistence owner. */
    public Optional<RuntimeAgentConfigSnapshot> resolveActiveSnapshot(String agentId) {
        return resolveActive(agentId).map(RuntimeAgentConfigSnapshot::fromEntity);
    }

    public Optional<RuntimeAgentConfigVersionEntity> resolveDisplayConfig(String agentId) {
        RuntimeAgentConfigVersionEntity draft = configMapper.selectOne(
                Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                        .eq(RuntimeAgentConfigVersionEntity::getAgentId, agentId)
                        .eq(RuntimeAgentConfigVersionEntity::getStatus, "DRAFT")
                        .orderByDesc(RuntimeAgentConfigVersionEntity::getVersionNo)
                        .last("LIMIT 1"));
        return draft == null ? resolveActive(agentId) : Optional.of(draft);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentDraftEditView readEditableDraft(AgentDraftEditCommand command) {
        // The returned base and its revision must describe the same state even on READ_COMMITTED databases.
        RuntimeAgentEntity agent = requireExpectedProject(command);
        return draftEditView(agent);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentConfigVersionsView readVersionsForProject(AgentDraftEditCommand command) {
        RuntimeAgentEntity agent = requireExpectedProject(command);
        return new AgentConfigVersionsView(agent.getId(), agent.getProjectId(), agent.getProjectCode(), list(agent.getId()));
    }

    /** The Agent row serializes all draft writers; compare and save inside the same transaction. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentDraftEditView saveEditableDraft(AgentDraftEditCommand command) {
        RuntimeAgentEntity agent = requireExpectedProject(command);
        if (!isValidSha256(command.expectedRevision()) || command.changes() == null) {
            throw new IllegalArgumentException("Agent draft revision and changes are required");
        }
        AgentDraftEditView before = draftEditView(agent);
        if (!before.revision().equals(command.expectedRevision())) throw new RuntimeAgentDraftConflictException();
        agent.requireStudioWrite();
        if (command.identity() != null && RuntimeAgentIdentityEditor.apply(
                agentMapper, skillBindingMapper, objectMapper, agent, command.identity()))
            invalidateWriteGrants(agent.getId());
        writeDraft(agent.getId(), command.changes(), null);
        return draftEditView(requireAgent(agent.getId()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentDraftEditView copyEditableDraft(AgentDraftVersionCommand command) {
        RuntimeAgentEntity agent = requireExpectedVersion(command);
        requireMatchingRevision(agent, command.expectedRevision());
        copyToDraft(agent, command.configVersionId());
        return draftEditView(requireAgent(agent.getId()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentDraftEditView publishEditableDraft(AgentDraftVersionCommand command, String publishedBy) {
        RuntimeAgentEntity agent = requireExpectedVersion(command);
        // Project credentials cannot stand in for the console's reviewed write selection.
        if (command.businessScope() != null && !command.businessScope().writes().isEmpty())
            throw new RuntimeAgentDraftConflictException();
        AgentDraftEditView before = requireMatchingRevision(agent, command.expectedRevision());
        if (before.base() == null || !command.configVersionId().equals(before.base().id())
                || !"DRAFT".equalsIgnoreCase(before.base().status())) throw new RuntimeAgentDraftConflictException();
        publishPrepared(agent, requireVersion(agent.getId(), command.configVersionId()), publishedBy, true,
                null, command.businessScope(), List.of());
        return draftEditView(requireAgent(agent.getId()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentDraftPublicationView previewDraftPublication(AgentDraftVersionCommand command) {
        RuntimeAgentEntity agent = requireExpectedVersion(command);
        AgentDraftEditView draft = requireMatchingRevision(agent, command.expectedRevision());
        if (draft.base() == null || !command.configVersionId().equals(draft.base().id())
                || !"DRAFT".equals(draft.base().status())) throw new RuntimeAgentDraftConflictException();
        var target = requireVersion(agent.getId(), command.configVersionId());
        policies().verifyPlanner(target, agent, false);
        requireMarketBindings(agent, MarketBinding.tools(objectMapper, target.getConfigJson()),
                RuntimeAgentBusinessSystems.requiresControlledMarket(target.getConfigJson()));
        return new AgentDraftPublicationView(agent.getId(), agent.getProjectId(), agent.getProjectCode(),
                draft.revision(), draft.base(), agent.getActiveConfigVersionId(),
                previewWorkflowPins(agent, target), publicationIdentity(agent));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentDraftEditView publishApprovedDraft(AgentDraftApprovedPublishCommand command, String publishedBy) {
        if (command == null || command.workflowVersions() == null) {
            throw new IllegalArgumentException("Approved Workflow versions are required");
        }
        RuntimeAgentEntity agent = requireExpectedVersion(new AgentDraftVersionCommand(command.agentId(), command.projectId(),
                command.projectCode(), command.expectedRevision(), command.configVersionId()));
        AgentDraftEditView draft = requireMatchingRevision(agent, command.expectedRevision());
        if (draft.base() == null || !command.configVersionId().equals(draft.base().id())
                || !"DRAFT".equals(draft.base().status())) throw new RuntimeAgentDraftConflictException();
        publishPrepared(agent, requireVersion(agent.getId(), command.configVersionId()), publishedBy, true,
                command.workflowVersions(), command.businessScope(), command.businessSystems());
        return draftEditView(requireAgent(agent.getId()));
    }

    private RuntimeAgentEntity requireExpectedVersion(AgentDraftVersionCommand command) {
        if (command == null || command.configVersionId() == null || command.configVersionId() < 1) {
            throw new IllegalArgumentException("Agent config version is required");
        }
        return requireExpectedProject(new AgentDraftEditCommand(command.agentId(), command.projectId(),
                command.projectCode(), command.expectedRevision(), null, null));
    }

    private AgentDraftEditView requireMatchingRevision(RuntimeAgentEntity agent, String revision) {
        if (!isValidSha256(revision)) {
            throw new IllegalArgumentException("Agent draft revision is required");
        }
        AgentDraftEditView current = draftEditView(agent);
        if (!current.revision().equals(revision)) throw new RuntimeAgentDraftConflictException();
        return current;
    }

    private RuntimeAgentEntity requireExpectedProject(AgentDraftEditCommand command) {
        if (command == null || !StringUtils.hasText(command.agentId())) throw new IllegalArgumentException("agentId is required");
        RuntimeAgentEntity agent = requireLockedAgent(command.agentId());
        if (!Objects.equals(agent.getProjectId(), command.projectId())
                || !Objects.equals(agent.getProjectCode(), command.projectCode())) throw new RuntimeAgentDraftConflictException();
        return agent;
    }

    private AgentDraftEditView draftEditView(RuntimeAgentEntity agent) {
        if (draftRevision == null) throw new IllegalStateException("Agent draft revision service is unavailable");
        RuntimeAgentConfigVersionEntity base = resolveDisplayConfig(agent.getId()).orElse(null);
        Map<String, Object> material = new LinkedHashMap<>();
        material.put("agentId", agent.getId());
        material.put("projectId", agent.getProjectId());
        material.put("projectCode", agent.getProjectCode());
        material.put("config", base);
        material.put("activeConfigVersionId", agent.getActiveConfigVersionId());
        material.put("identity", publicationIdentity(agent));
        var choices = policies().plannerChoices(agent);
        var mainEngines = policies().engineChoices(agent);
        if (!mainEngines.isEmpty()) material.put("engineProfiles", mainEngines);
        if (!choices.isEmpty()) material.put("plannerProfiles", choices);
        if (base != null) {
            material.put("tools", snapshotTools(agent.getId(), base.getId()));
            material.put("skills", skillBindingMapper.selectList(Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                    .eq(RuntimeAgentSkillBindingEntity::getAgentId, agent.getId())
                    .eq(RuntimeAgentSkillBindingEntity::getAgentConfigVersionId, base.getId())
                    .orderByAsc(RuntimeAgentSkillBindingEntity::getPriority)
                    .orderByAsc(RuntimeAgentSkillBindingEntity::getId)));
            material.put("remoteAgents", remoteAgentBindingMapper.selectList(Wrappers.<RuntimeAgentRemoteBindingEntity>lambdaQuery()
                    .eq(RuntimeAgentRemoteBindingEntity::getAgentId, agent.getId())
                    .eq(RuntimeAgentRemoteBindingEntity::getAgentConfigVersionId, base.getId())
                    .orderByAsc(RuntimeAgentRemoteBindingEntity::getPriority)
                    .orderByAsc(RuntimeAgentRemoteBindingEntity::getId)));
        }
        return new AgentDraftEditView(agent.getId(), agent.getProjectId(), agent.getProjectCode(),
                draftRevision.of(material), base == null ? null : toView(base),
                resolveActive(agent.getId()).map(this::toView).orElse(null), publicationIdentity(agent), choices, mainEngines);
    }

    /** Only the project-authenticated registration owner calls this under the Agent row lock. */
    AgentConfigVersionView writeDraft(String agentId, AgentConfigDraftRequest request) {
        return writeDraft(agentId, request, null);
    }

    // MySQL DATETIME has second precision. Keep a strictly increasing revision even across fast edits or clock drift.
    private static LocalDateTime nextWriteRevision(LocalDateTime previous) {
        var now = LocalDateTime.now().withNano(0);
        return previous == null || previous.isBefore(now) ? now : previous.withNano(0).plusSeconds(1);
    }

    /** Caller holds the Agent row lock. Never rewrite published tools, read pins, status or configuration. */
    void invalidateWriteGrants(String agentId) {
        var versions = configMapper.selectList(Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                .eq(RuntimeAgentConfigVersionEntity::getAgentId, agentId)
                .in(RuntimeAgentConfigVersionEntity::getStatus, "DRAFT", "ACTIVE")
                .orderByAsc(RuntimeAgentConfigVersionEntity::getId).last("FOR UPDATE"));
        for (var version : versions) {
            try {
                if (!RuntimeAgentBusinessSystems.requestsWrites(version.getConfigJson())) continue;
            } catch (IllegalArgumentException unreadable) {
                // Disabling must remain possible even if an old snapshot can no longer be parsed.
                if (version.getConfigJson() == null || !version.getConfigJson().contains("\"writeRequests\"")) continue;
            }
            int changed = configMapper.update(null, Wrappers.<RuntimeAgentConfigVersionEntity>lambdaUpdate()
                    .eq(RuntimeAgentConfigVersionEntity::getAgentId, agentId)
                    .eq(RuntimeAgentConfigVersionEntity::getId, version.getId())
                    .set(RuntimeAgentConfigVersionEntity::getUpdatedAt, nextWriteRevision(version.getUpdatedAt())));
            if (changed != 1) throw new RuntimeAgentDraftConflictException();
        }
    }

    private AgentConfigVersionView writeDraft(String agentId, AgentConfigDraftRequest body,
                                              RuntimeAgentConfigVersionEntity copiedVersion) {
        RuntimeAgentConfigVersionEntity draft = configMapper.selectOne(
                Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                        .eq(RuntimeAgentConfigVersionEntity::getAgentId, agentId)
                        .eq(RuntimeAgentConfigVersionEntity::getStatus, "DRAFT")
                        .orderByDesc(RuntimeAgentConfigVersionEntity::getVersionNo)
                        .last("LIMIT 1"));
        boolean creating = draft == null;
        if (creating) {
            draft = new RuntimeAgentConfigVersionEntity();
            draft.setAgentId(agentId);
            draft.setVersionNo(nextVersionNo(agentId));
            draft.setStatus("DRAFT");
            RuntimeAgentConfigVersionEntity newDraft = draft;
            resolveActive(agentId).ifPresent(active -> copyConfiguration(active, newDraft));
            applyDefaults(draft);
            draft.setCreatedAt(LocalDateTime.now());
        }
        String previousConfig = (copiedVersion == null ? draft : copiedVersion).getConfigJson();
        apply(body, draft);
        applyDefaults(draft);
        policies().verifyPlanner(draft, null, true);
        boolean mounted = RuntimeAgentBusinessSystems.requiresControlledMarket(draft.getConfigJson());
        RuntimeAgentEntity sourceOwner = mounted ? requireAgent(agentId) : null;
        if (mounted) {
            RuntimeAgentBusinessSystems.draft(sourceOwner, draft,
                    copiedVersion != null || body.configJson() == null);
        }
        MarketBinding.tools(objectMapper, draft.getConfigJson());
        if (dependencyGuard != null && StringUtils.hasText(body.modelInstanceId())) {
            dependencyGuard.requireModel(requireAgent(agentId), draft.getModelInstanceId());
        }
        RuntimeAgentConfigValidator.validateDraftBusinessProject(objectMapper, draft.getConfigJson(), previousConfig,
                () -> requireAgent(agentId).getProjectCode());
        var now = LocalDateTime.now();
        if (RuntimeAgentBusinessSystems.requestsWrites(draft.getConfigJson())) {
            draft.setUpdatedAt(nextWriteRevision(draft.getUpdatedAt()));
        } else if (draft.getUpdatedAt() == null || draft.getUpdatedAt().isBefore(now)) {
            // Removing and later restoring the declaration must not rewind a newer write revision.
            draft.setUpdatedAt(now);
        }
        if (creating) {
            configMapper.insert(draft);
            copyActiveBindingsIfNeeded(agentId, draft.getId(), body.tools(), body.skills(), body.remoteAgents());
        } else {
            configMapper.updateById(draft);
        }
        checkModuleKeys(agentId, draft.getConfigJson());
        // Target grants cover the exact Workflow rows. Resolve SDK codes before review for write candidates.
        if (sourceOwner != null && "SDK".equals(sourceOwner.getDefinitionAuthority())
                && RuntimeAgentBusinessSystems.requestsWrites(draft.getConfigJson())) {
            replaceTools(agentId, draft, sdkWorkflowTools(sourceOwner, draft));
        } else if (body.tools() != null) {
            replaceTools(agentId, draft, body.tools());
        }
        if (body.skills() != null) {
            RuntimeAgentConfigViewMapper.replaceSkills(objectMapper, skillBindingMapper, agentId, draft, body.skills());
        }
        if (body.remoteAgents() != null) {
            RuntimeAgentConfigViewMapper.replaceRemoteAgents(
                    objectMapper, remoteAgentBindingMapper, agentId, draft, body.remoteAgents());
        }
        RuntimeAgentConfigValidator.validateUniqueToolNames(objectMapper, toolMapper, remoteAgentBindingMapper, draft);
        policies().verifyWorkflowPolicies(draft, false);
        var selection = AgentModelSelection.read(draft.getConfigJson(), draft.getModelInstanceId());
        if (selection.isPresent()) validateModels(requireAgent(agentId), draft, selection.get());
        return toView(draft, true);
    }

    /** Publish one attachment from ACTIVE while leaving the editable DRAFT and unrelated pins intact. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public WorkflowAttachmentPublication publishWorkflowAttachment(
            String agentId, WorkflowToolRequest request, String replacedWorkflowId, String modelInstanceId,
            String publishedBy, boolean preserveToolConfiguration, AgentConfigDraftRequest initialDefaults) {
        RuntimeAgentEntity agent = requireLockedAgent(agentId);
        agent.requireStudioWrite();
        if (request == null || !StringUtils.hasText(request.workflowId())) {
            throw new IllegalArgumentException("workflowId is required for Agent Workflow Tool");
        }
        String workflowId = request.workflowId().trim();
        Entry entry = requireActivePublishedWorkflow(workflowId);
        if (dependencyGuard != null) dependencyGuard.requireBinding(agent, entry.workflow());
        if (!entry.version().executable()) {
            throw new IllegalArgumentException("Agent Workflow Tool requires an executable published Workflow version: " + workflowId);
        }
        RuntimeAgentConfigVersionEntity active = resolveActive(agentId).orElse(null);
        if (active == null && initialDefaults == null) {
            throw new IllegalArgumentException("Publish the initial Agent configuration before attaching a Workflow");
        }
        List<RuntimeAgentWorkflowToolEntity> activeTools = active == null ? List.of() : snapshotTools(agentId, active.getId());
        String replacedId = trimToNull(replacedWorkflowId);
        String targetId = replacedId == null ? workflowId : replacedId;
        RuntimeAgentWorkflowToolEntity current = activeTools.stream()
                .filter(tool -> targetId.equals(tool.getWorkflowId())).findFirst().orElse(null);
        if (replacedId != null && (replacedId.equals(workflowId) || current == null
                || activeTools.stream().anyMatch(tool -> workflowId.equals(tool.getWorkflowId())))) {
            throw new IllegalArgumentException("replaceWorkflowId must name an attached Workflow and replacement Workflow must be different and unattached");
        }
        if (active != null && replacedId == null && current != null && preserveToolConfiguration
                && Objects.equals(current.getWorkflowVersionId(), entry.version().id())
                && Objects.equals(active.getModelInstanceId(), modelInstanceId)) {
            return new WorkflowAttachmentPublication(toView(active), true);
        }
        RuntimeAgentConfigVersionEntity candidate = new RuntimeAgentConfigVersionEntity();
        candidate.setAgentId(agentId);
        candidate.setVersionNo(nextVersionNo(agentId));
        candidate.setStatus("DRAFT");
        if (active != null) copyConfiguration(active, candidate);
        else apply(initialDefaults, candidate);
        candidate.setModelInstanceId(modelInstanceId);
        applyDefaults(candidate);
        if (active == null && RuntimeAgentToolCatalogMode.projectCapabilities(candidate.getToolCatalogMode()))
            throw new RuntimeAgentDraftConflictException();
        RuntimeAgentConfigValidator.validatePublishable(objectMapper, candidate);
        candidate.setCreatedAt(LocalDateTime.now());
        candidate.setUpdatedAt(candidate.getCreatedAt());
        configMapper.insert(candidate);
        copyActiveBindingsIfNeeded(agentId, candidate.getId(), null, null, null);
        RuntimeAgentWorkflowToolEntity copied = toolMapper.selectOne(Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                .eq(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, candidate.getId())
                .eq(RuntimeAgentWorkflowToolEntity::getWorkflowId, targetId));
        if (copied != null && replacedId == null && preserveToolConfiguration) {
            copied.setWorkflowVersionId(entry.version().id());
            copied.setUpdatedAt(LocalDateTime.now());
            toolMapper.updateById(copied);
        } else {
            int priority = request.priority() != null ? request.priority()
                    : current != null && current.getPriority() != null ? current.getPriority()
                    : activeTools.stream().map(RuntimeAgentWorkflowToolEntity::getPriority)
                            .filter(Objects::nonNull).max(Integer::compareTo).orElse(-1) + 1;
            if (copied != null) toolMapper.deleteById(copied.getId());
            requireToolName(request.toolName());
            RuntimeAgentConfigViewMapper.insertWorkflowTool(toolMapper, agentId, candidate.getId(), request, entry, priority);
        }
        RuntimeAgentConfigValidator.validateUniqueToolNames(objectMapper, toolMapper, remoteAgentBindingMapper, candidate);
        return new WorkflowAttachmentPublication(publishPrepared(agent, candidate, publishedBy, false), false);
    }

    public record WorkflowAttachmentPublication(AgentConfigVersionView config, boolean reused) { }

    /**
     * Publishes a copy of the ACTIVE configuration whose enabled Workflow tools
     * move to their current published versions. Everything else (prompt, model,
     * Skills, A2A bindings, unrelated pins and the editable DRAFT) is preserved.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PublishLatestWorkflowsResult publishLatestWorkflowVersions(
            String agentId, Long expectedActiveConfigVersionId, Map<String, Long> expectedUpdates, String publishedBy) {
        RuntimeAgentEntity agent = requireLockedAgent(agentId);
        agent.requireStudioWrite();
        if (expectedActiveConfigVersionId == null) {
            throw new IllegalArgumentException("expectedActiveConfigVersionId is required");
        }
        RuntimeAgentConfigVersionEntity active = resolveActive(agentId).orElse(null);
        if (active == null || !expectedActiveConfigVersionId.equals(active.getId())) {
            throw new RuntimeAgentConfigConflictException(
                    "Agent 的线上配置已变化，请刷新后再更新 Workflow 版本");
        }
        List<RuntimeAgentWorkflowToolEntity> activeTools = snapshotTools(agentId, active.getId()).stream()
                .filter(tool -> Boolean.TRUE.equals(tool.getEnabled()))
                .toList();
        Map<String, Entry> current = workflowCatalog.current(activeTools.stream()
                .map(RuntimeAgentWorkflowToolEntity::getWorkflowId).toList());
        Map<String, Entry> staleTargets = new LinkedHashMap<>();
        for (RuntimeAgentWorkflowToolEntity tool : activeTools) {
            Entry latest = current.get(tool.getWorkflowId());
            if (RuntimeAgentWorkflowFreshnessViews.isStale(tool.getWorkflowVersionId(), latest)) {
                staleTargets.put(tool.getWorkflowId(), latest);
            }
        }
        var actual = new LinkedHashMap<String, Long>();
        staleTargets.forEach((key, entry) -> actual.put(key, entry.version().id()));
        if (!actual.equals(expectedUpdates)) {
            throw new RuntimeAgentConfigConflictException("Workflow 发布版本已变化，请重新核对更新清单");
        }
        if (staleTargets.isEmpty()) {
            return new PublishLatestWorkflowsResult(false, toView(active), List.of());
        }
        Map<Reference, Entry> pinned = workflowCatalog.pinned(activeTools.stream()
                .filter(tool -> staleTargets.containsKey(tool.getWorkflowId()))
                .map(tool -> new Reference(tool.getWorkflowId(), tool.getWorkflowVersionId())).toList());

        RuntimeAgentConfigVersionEntity candidate = new RuntimeAgentConfigVersionEntity();
        candidate.setAgentId(agentId);
        candidate.setVersionNo(nextVersionNo(agentId));
        candidate.setStatus("DRAFT");
        copyConfiguration(active, candidate);
        applyDefaults(candidate);
        RuntimeAgentConfigValidator.validatePublishable(objectMapper, candidate);
        candidate.setCreatedAt(LocalDateTime.now());
        candidate.setUpdatedAt(candidate.getCreatedAt());
        configMapper.insert(candidate);
        copyActiveBindingsIfNeeded(agentId, candidate.getId(), null, null, null);

        List<WorkflowPinFreshness> updated = new ArrayList<>();
        for (RuntimeAgentWorkflowToolEntity copy : snapshotTools(agentId, candidate.getId())) {
            Entry latest = staleTargets.get(copy.getWorkflowId());
            if (latest == null || !Boolean.TRUE.equals(copy.getEnabled())) continue;
            RuntimeAgentConfigValidator.workflowToolRisk(RuntimeAgentConfigValidator.requireWorkflowToolRisk(copy.getRiskLevel()),
                    latest.version().httpApiRiskFloor(), latest.version().businessMethodRiskFloor(), copy.getReadOnly());
            Entry before = pinned.get(new Reference(copy.getWorkflowId(), copy.getWorkflowVersionId()));
            updated.add(new WorkflowPinFreshness(
                    copy.getWorkflowId(),
                    latest.workflow().keySlug(),
                    latest.workflow().name(),
                    copy.getToolName(),
                    copy.getWorkflowVersionId(),
                    before == null || before.version() == null ? null : before.version().version(),
                    latest.version().id(),
                    latest.version().version(),
                    true));
            copy.setWorkflowVersionId(latest.version().id());
            copy.setUpdatedAt(LocalDateTime.now());
            toolMapper.updateById(copy);
        }
        RuntimeAgentConfigValidator.validateUniqueToolNames(objectMapper, toolMapper, remoteAgentBindingMapper, candidate);
        AgentConfigVersionView published = publishPrepared(agent, candidate, publishedBy, false);
        return new PublishLatestWorkflowsResult(true, published, List.copyOf(updated));
    }

    private AgentConfigVersionView publishPrepared(RuntimeAgentEntity agent, RuntimeAgentConfigVersionEntity target,
                                                   String publishedBy, boolean refreshAllWorkflowPins) {
        return publishPrepared(agent, target, publishedBy, refreshAllWorkflowPins, null, null, List.of());
    }

    private AgentConfigVersionView publishPrepared(RuntimeAgentEntity agent, RuntimeAgentConfigVersionEntity target,
                                                   String publishedBy, boolean refreshAllWorkflowPins,
                                                   Map<String, Long> expectedWorkflowVersions,
                                                   AgentCapabilityScope businessScope, List<AgentBusinessSystem> businessSystems) {
        String agentId = agent.getId();
        if (!"DRAFT".equalsIgnoreCase(target.getStatus())) {
            throw new IllegalArgumentException("only DRAFT Agent config can be published");
        }
        var selection = RuntimeAgentConfigValidator.validatePublishable(objectMapper, target);
        if (dependencyGuard != null) dependencyGuard.requireModel(agent, target.getModelInstanceId());
        policies().verifyPlanner(target, agent, false);
        // Only publishApprovedDraft receives a revision-bound Workflow map from the reviewed Control command.
        if (pauseActivation && (RuntimeAgentBusinessSystems.requiresControlledMarket(target.getConfigJson())
                || !MarketBinding.tools(objectMapper, target.getConfigJson()).isEmpty()))
            throw new IllegalArgumentException("关联项目与市场组合暂停发布，当前线上版本继续生效");
        boolean writes = RuntimeAgentBusinessSystems.requestsWrites(target.getConfigJson());
        if (writes && expectedWorkflowVersions == null)
            throw new IllegalArgumentException("关联项目写入必须核对候选版本并经目标项目授权后发布");
        requireMarketBindings(agent, MarketBinding.tools(objectMapper, target.getConfigJson()),
                writes || RuntimeAgentBusinessSystems.mounted(target.getConfigJson()));
        RuntimeAgentConfigValidator.validateBusinessProject(objectMapper, target.getConfigJson(), agent.getProjectCode());
        // Workflow-only publications copy ACTIVE unchanged. Only a full publication may replace business dependencies.
        boolean mounted = RuntimeAgentBusinessSystems.pin(agent, target, businessSystems, refreshAllWorkflowPins);
        boolean owner = (!mounted && !writes || agent.getProjectId() != null)
                && RuntimeAgentBusinessSystems.ownerEnabled(target.getConfigJson());
        if (!owner && businessScope != null) throw new RuntimeAgentDraftConflictException();
        if (owner && refreshAllWorkflowPins) RuntimeAgentConfigValidator.pinBusinessScope(
                objectMapper, target, agent.getProjectCode(), businessScope);
        new RuntimePromptReferences(promptCatalog).agent(agent.getProjectId(),
                agent.getProjectCode() == null ? agent.getId() : null, target.getSystemPrompt());
        if ("SDK".equals(agent.getDefinitionAuthority())) {
            if (!writes) replaceTools(agent.getId(), target, sdkWorkflowTools(agent, target));
            else if (!previewWorkflowPins(agent, target).equals(expectedWorkflowVersions))
                throw new RuntimeAgentDraftConflictException();
        }
        if (refreshAllWorkflowPins) pinWorkflowVersions(target, expectedWorkflowVersions);
        policies().verifyWorkflowPolicies(target, true);
        RuntimeAgentConfigValidator.validatePinnedApiRisk(toolMapper, workflowCatalog, target, workflow -> {
            if (dependencyGuard != null) dependencyGuard.requireBinding(agent, workflow);
        });
        RuntimeAgentConfigValidator.validateSkillBindings(objectMapper, skillBindingMapper, target, agent.getProjectCode());
        verifySandbox(target);
        RuntimeAgentConfigValidator.validateRemoteAgentBindings(
                objectMapper, remoteAgentBindingMapper, toolMapper, target);
        selection.ifPresent(policy -> validateModels(agent, target, policy));
        target.setStatus("ACTIVE");
        target.setPublishedBy(trimToNull(publishedBy));
        target.setPublishedAt(LocalDateTime.now());
        // updateById explicitly writes the non-null updated_at back, suppressing ON UPDATE CURRENT_TIMESTAMP.
        // For approved writes published_at records activation while updated_at identifies the reviewed revision.
        if (!writes) target.setUpdatedAt(LocalDateTime.now());
        else if (target.getUpdatedAt() == null) throw new RuntimeAgentDraftConflictException();
        var published = toView(target, true);
        List<RuntimeAgentConfigVersionEntity> activeVersions = configMapper.selectList(
                Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                        .eq(RuntimeAgentConfigVersionEntity::getAgentId, agentId)
                        .eq(RuntimeAgentConfigVersionEntity::getStatus, "ACTIVE"));
        for (RuntimeAgentConfigVersionEntity active : activeVersions) {
            active.setStatus("ARCHIVED");
            active.setUpdatedAt(LocalDateTime.now());
            configMapper.updateById(active);
        }
        configMapper.updateById(target);
        checkModuleKeys(agentId, target.getConfigJson());
        agent.setActiveConfigVersionId(target.getId());
        agent.setUpdatedAt(LocalDateTime.now());
        agentMapper.update(null, Wrappers.<RuntimeAgentEntity>lambdaUpdate()
                .eq(RuntimeAgentEntity::getId, agentId)
                .set(RuntimeAgentEntity::getActiveConfigVersionId, target.getId())
                .set(RuntimeAgentEntity::getUpdatedAt, agent.getUpdatedAt()));
        return published;
    }

    /** Copies an immutable ACTIVE/ARCHIVED snapshot into the single editable draft. */
    private void copyToDraft(RuntimeAgentEntity agent, Long configVersionId) {
        agent.requireStudioWrite();
        String agentId = agent.getId();
        RuntimeAgentConfigVersionEntity source = requireVersion(agentId, configVersionId);
        if ("DRAFT".equalsIgnoreCase(source.getStatus())) {
            return;
        }

        RuntimeAgentConfigVersionEntity currentDraft = configMapper.selectOne(
                Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                        .eq(RuntimeAgentConfigVersionEntity::getAgentId, agentId)
                        .eq(RuntimeAgentConfigVersionEntity::getStatus, "DRAFT")
                        .orderByDesc(RuntimeAgentConfigVersionEntity::getVersionNo)
                        .last("LIMIT 1"));
        if (currentDraft != null) {
            toolMapper.delete(Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                    .eq(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, currentDraft.getId()));
            skillBindingMapper.delete(Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                    .eq(RuntimeAgentSkillBindingEntity::getAgentConfigVersionId, currentDraft.getId()));
            remoteAgentBindingMapper.delete(Wrappers.<RuntimeAgentRemoteBindingEntity>lambdaQuery()
                    .eq(RuntimeAgentRemoteBindingEntity::getAgentConfigVersionId, currentDraft.getId()));
            configMapper.deleteById(currentDraft.getId());
        }

        List<WorkflowToolRequest> tools = listTools(agentId, source.getId()).stream()
                .map(RuntimeAgentConfigViewMapper::toRequest)
                .toList();
        List<SkillBindingRequest> skills = listSkills(agentId, source.getId()).stream()
                .map(RuntimeAgentConfigViewMapper::toRequest)
                .toList();
        List<RemoteAgentBindingRequest> remoteBindings = listRemoteAgentBindings(agentId, source.getId()).stream()
                .map(RuntimeAgentConfigViewMapper::toRequest)
                .toList();
        writeDraft(agentId, new AgentConfigDraftRequest(
                source.getSystemPrompt(),
                source.getModelInstanceId(),
                source.getMaxPlanSteps(),
                source.getMaxWorkflowCalls(),
                source.getMaxReplans(),
                source.getTotalTimeoutMs(),
                source.getWorkflowTimeoutMs(),
                source.getPageBridgeTimeoutMs(),
                source.getParallelReadOnly(),
                source.getPolicyProfile(),
                source.getToolCatalogMode(),
                source.getConfigJson(),
                tools,
                skills,
                remoteBindings,
                memoryView(source)), source);
    }

    public List<RuntimeAgentWorkflowToolEntity> resolveActiveTools(String agentId,
                                                                  RuntimeAgentConfigVersionEntity config) {
        if (config == null || config.getId() == null || !agentId.equals(config.getAgentId())) {
            return List.of();
        }
        return toolMapper.selectList(Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                .eq(RuntimeAgentWorkflowToolEntity::getAgentId, agentId)
                .eq(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, config.getId())
                .eq(RuntimeAgentWorkflowToolEntity::getEnabled, true)
                .orderByAsc(RuntimeAgentWorkflowToolEntity::getPriority)
                .orderByAsc(RuntimeAgentWorkflowToolEntity::getId));
    }

    /** Read the same immutable versions as the runtime. Any workflow policy disables direct routing. */
    public List<WorkflowToolAttachmentState> listWorkflowToolStatesByConfigVersions(
            java.util.Collection<Long> configVersionIds) {
        return RuntimeAgentEvolutionBindings.read(configVersionIds, toolMapper, configMapper, objectMapper);
    }

    public record WorkflowToolAttachmentState(String agentId, String workflowId, boolean enabled,
                                              Long workflowVersionId, boolean usesPolicies, Long configVersionId) { }

    public List<WorkflowToolView> listTools(String agentId, Long configVersionId) {
        requireVersion(agentId, configVersionId);
        return RuntimeAgentConfigViewMapper.toToolViews(workflowCatalog, snapshotTools(agentId, configVersionId));
    }

    public List<SkillBindingView> listSkills(String agentId, Long configVersionId) {
        requireVersion(agentId, configVersionId);
        return skillViews(agentId, configVersionId);
    }

    private List<SkillBindingView> skillViews(String agentId, Long configVersionId) {
        return skillBindingMapper.selectList(Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                        .eq(RuntimeAgentSkillBindingEntity::getAgentId, agentId)
                        .eq(RuntimeAgentSkillBindingEntity::getAgentConfigVersionId, configVersionId)
                        .orderByAsc(RuntimeAgentSkillBindingEntity::getPriority)
                        .orderByAsc(RuntimeAgentSkillBindingEntity::getId))
                .stream()
                .map(RuntimeAgentConfigViewMapper::toView)
                .toList();
    }

    public List<RemoteAgentBindingView> listRemoteAgentBindings(String agentId, Long configVersionId) {
        requireVersion(agentId, configVersionId);
        return remoteViews(agentId, configVersionId);
    }

    private List<RemoteAgentBindingView> remoteViews(String agentId, Long configVersionId) {
        return remoteAgentBindingMapper.selectList(Wrappers.<RuntimeAgentRemoteBindingEntity>lambdaQuery()
                        .eq(RuntimeAgentRemoteBindingEntity::getAgentId, agentId)
                        .eq(RuntimeAgentRemoteBindingEntity::getAgentConfigVersionId, configVersionId)
                        .orderByAsc(RuntimeAgentRemoteBindingEntity::getPriority)
                        .orderByAsc(RuntimeAgentRemoteBindingEntity::getId))
                .stream()
                .map(row -> RuntimeAgentConfigViewMapper.toView(objectMapper, row))
                .toList();
    }

    @Transactional
    public void deleteAllForAgent(String agentId) {
        if (!StringUtils.hasText(agentId)) {
            return;
        }
        String normalizedAgentId = agentId.trim();
        agentMapper.lockById(normalizedAgentId);
        RuntimeAgentEntity identity = agentMapper.selectById(normalizedAgentId);
        if (identity != null) identity.requireStudioWrite();
        toolMapper.delete(Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                .eq(RuntimeAgentWorkflowToolEntity::getAgentId, normalizedAgentId));
        skillBindingMapper.delete(Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                .eq(RuntimeAgentSkillBindingEntity::getAgentId, normalizedAgentId));
        remoteAgentBindingMapper.delete(Wrappers.<RuntimeAgentRemoteBindingEntity>lambdaQuery()
                .eq(RuntimeAgentRemoteBindingEntity::getAgentId, normalizedAgentId));
        configMapper.delete(Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                .eq(RuntimeAgentConfigVersionEntity::getAgentId, normalizedAgentId));
    }

    private void replaceTools(String agentId,
                              RuntimeAgentConfigVersionEntity draft,
                              List<WorkflowToolRequest> requests) {
        if (!"DRAFT".equalsIgnoreCase(draft.getStatus())) {
            throw new IllegalArgumentException("published Agent tool catalog is immutable");
        }
        toolMapper.delete(Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                .eq(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, draft.getId()));
        if (requests == null || requests.isEmpty()) {
            return;
        }
        List<String> requestedIds = new ArrayList<>();
        for (WorkflowToolRequest request : requests) {
            if (request == null || !StringUtils.hasText(request.workflowId())) {
                throw new IllegalArgumentException("workflowId is required for Agent Workflow Tool");
            }
            requestedIds.add(request.workflowId().trim());
        }
        Map<String, Entry> catalog = workflowCatalog.current(requestedIds);
        RuntimeAgentEntity owner = dependencyGuard == null ? null : requireAgent(agentId);
        Map<String, Boolean> workflowIds = new LinkedHashMap<>();
        Map<String, Boolean> toolNames = new LinkedHashMap<>();
        int index = 0;
        for (WorkflowToolRequest request : requests) {
            String workflowId = request.workflowId().trim();
            Entry entry = catalog.get(workflowId);
            if (entry == null || !entry.activeWorkflow()) {
                throw new IllegalArgumentException("Agent Workflow Tool requires an ACTIVE workflow: " + workflowId);
            }
            if (entry.version() == null) {
                throw new IllegalArgumentException("Agent Workflow Tool requires a published workflow version: " + workflowId);
            }
            var workflow = entry.workflow();
            if (dependencyGuard != null) dependencyGuard.requireBinding(owner, workflow);
            String toolName = firstText(request.toolName(), workflow.keySlug());
            requireToolName(toolName);
            if (workflowIds.putIfAbsent(workflowId, true) != null) {
                throw new IllegalArgumentException("duplicate workflow in Agent tool catalog: " + workflowId);
            }
            if (toolNames.putIfAbsent(toolName, true) != null) {
                throw new IllegalArgumentException("duplicate toolName in Agent tool catalog: " + toolName);
            }
            RuntimeAgentConfigViewMapper.insertWorkflowTool(toolMapper, agentId, draft.getId(), request, entry, index);
            index++;
        }
    }

    private void copyActiveBindingsIfNeeded(String agentId,
                                            Long draftId,
                                            List<WorkflowToolRequest> requestedTools,
                                            List<SkillBindingRequest> requestedSkills,
                                            List<RemoteAgentBindingRequest> requestedBindings) {
        if (draftId == null) return;
        Optional<RuntimeAgentConfigVersionEntity> active = resolveActive(agentId);
        if (active.isEmpty()) return;
        Long activeVersionId = active.get().getId();
        if (requestedTools == null) {
            RuntimeAgentConfigViewMapper.copyActiveTools(
                    toolMapper, agentId, draftId, snapshotTools(agentId, activeVersionId));
        }
        if (requestedSkills == null) {
            RuntimeAgentConfigViewMapper.copyActiveSkills(skillBindingMapper, agentId, activeVersionId, draftId);
        }
        if (requestedBindings == null) {
            RuntimeAgentConfigViewMapper.copyActiveRemoteAgents(
                    remoteAgentBindingMapper, agentId, activeVersionId, draftId);
        }
    }

    private List<RuntimeAgentWorkflowToolEntity> snapshotTools(String agentId, Long configVersionId) {
        return toolMapper.selectList(Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                .eq(RuntimeAgentWorkflowToolEntity::getAgentId, agentId)
                .eq(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, configVersionId)
                .orderByAsc(RuntimeAgentWorkflowToolEntity::getPriority)
                .orderByAsc(RuntimeAgentWorkflowToolEntity::getId));
    }

    private AgentConfigVersionView toView(RuntimeAgentConfigVersionEntity entity) {
        return toView(entity, false);
    }

    private AgentConfigVersionView toView(RuntimeAgentConfigVersionEntity entity, boolean validateComposition) {
        var rows = snapshotTools(entity.getAgentId(), entity.getId());
        Map<Reference, Entry> entries = rows.isEmpty() ? Map.of() : workflowCatalog.pinned(rows.stream()
                .map(row -> new Reference(row.getWorkflowId(), row.getWorkflowVersionId())).toList());
        var view = RuntimeAgentConfigViewMapper.toView(entity, RuntimeAgentConfigViewMapper.toToolViews(rows, entries),
                skillViews(entity.getAgentId(), entity.getId()), remoteViews(entity.getAgentId(), entity.getId()));
        if (validateComposition) {
            var pins = MarketBinding.tools(objectMapper, entity.getConfigJson());
            var owner = pins.isEmpty() ? null : requireAgent(entity.getAgentId());
            boolean mounted = RuntimeAgentBusinessSystems.validateComposition(view, entries, owner != null
                    && !RuntimeAgentDependencyGuard.independent(owner.getId(), owner.getProjectId(), owner.getProjectCode()));
            if (!pins.isEmpty() && (mounted || "DRAFT".equals(entity.getStatus())))
                requireMarketBindings(owner, pins, mounted);
        }
        return view;
    }

    private RuntimeAgentEntity requireAgent(String agentId) {
        if (!StringUtils.hasText(agentId)) {
            throw new IllegalArgumentException("agentId is required");
        }
        RuntimeAgentEntity agent = agentMapper.selectById(agentId.trim());
        if (agent == null) {
            throw new IllegalArgumentException("agent not found: " + agentId);
        }
        return agent;
    }

    private RuntimeAgentEntity requireLockedAgent(String agentId) {
        if (!StringUtils.hasText(agentId)) throw new IllegalArgumentException("agentId is required");
        agentMapper.lockById(agentId.trim());
        return requireAgent(agentId);
    }

    private RuntimeAgentConfigVersionEntity requireVersion(String agentId, Long configVersionId) {
        if (configVersionId == null) {
            throw new IllegalArgumentException("configVersionId is required");
        }
        RuntimeAgentConfigVersionEntity version = configMapper.selectById(configVersionId);
        if (version == null || !agentId.equals(version.getAgentId())) {
            throw new IllegalArgumentException("Agent config version not found: " + configVersionId);
        }
        return version;
    }

    private Entry requireActivePublishedWorkflow(String workflowId) {
        Entry entry = workflowCatalog.current(List.of(workflowId)).get(workflowId);
        if (entry == null || !entry.activePublishedWorkflow()) {
            throw new IllegalArgumentException(
                    "Agent Workflow Tool requires an ACTIVE published workflow: " + workflowId);
        }
        return entry;
    }

    private void validateModels(RuntimeAgentEntity agent, RuntimeAgentConfigVersionEntity target, AgentModelSelection policy) {
        boolean tools = RuntimeAgentToolCatalogMode.projectCapabilities(target.getToolCatalogMode())
                || !enabledPublicationTools(target).isEmpty()
                || skillBindingMapper.selectCount(Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                        .eq(RuntimeAgentSkillBindingEntity::getAgentConfigVersionId, target.getId())
                        .eq(RuntimeAgentSkillBindingEntity::getEnabled, true)) > 0
                || remoteAgentBindingMapper.selectCount(Wrappers.<RuntimeAgentRemoteBindingEntity>lambdaQuery()
                        .eq(RuntimeAgentRemoteBindingEntity::getAgentConfigVersionId, target.getId())
                        .eq(RuntimeAgentRemoteBindingEntity::getEnabled, true)) > 0;
        modelSelection.validate(agent, target, tools, policy);
    }

    private List<RuntimeAgentWorkflowToolEntity> enabledPublicationTools(RuntimeAgentConfigVersionEntity target) {
        return toolMapper.selectList(Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                .eq(RuntimeAgentWorkflowToolEntity::getAgentId, target.getAgentId())
                .eq(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, target.getId())
                .eq(RuntimeAgentWorkflowToolEntity::getEnabled, true));
    }

    private Map<String, Long> previewWorkflowPins(RuntimeAgentEntity agent, RuntimeAgentConfigVersionEntity target) {
        if (!"SDK".equals(agent.getDefinitionAuthority())) {
            return publicationWorkflowVersions(enabledPublicationTools(target));
        }
        var versions = new LinkedHashMap<String, Long>();
        for (var tool : sdkWorkflowTools(agent, target)) {
            versions.put(tool.workflowId(), requireActivePublishedWorkflow(tool.workflowId()).version().id());
        }
        return versions;
    }

    private List<WorkflowToolRequest> sdkWorkflowTools(RuntimeAgentEntity agent, RuntimeAgentConfigVersionEntity target) {
        JsonNode codes;
        try {
            codes = objectMapper.readTree(target.getConfigJson()).path("sdkWorkflowCodes");
        } catch (Exception invalid) {
            throw new IllegalArgumentException("Invalid SDK Agent Workflow references", invalid);
        }
        if (!codes.isArray()) throw new IllegalArgumentException("Missing SDK Agent Workflow references");
        List<WorkflowToolRequest> tools = new ArrayList<>();
        for (JsonNode code : codes) {
            String id = workflowCatalog.resolveSdkWorkflow(agent.getProjectId(), agent.getProjectCode(), code.asText());
            Entry current = requireActivePublishedWorkflow(id);
            if (!current.version().executable()) throw new IllegalArgumentException("Workflow is not executable: " + code.asText());
            tools.add(new WorkflowToolRequest(id, workflowToolName(code.asText()), null, null, null, null,
                    "workflow:" + current.workflow().keySlug(), null, true, tools.size()));
        }
        return tools;
    }

    private Map<String, Long> publicationWorkflowVersions(List<RuntimeAgentWorkflowToolEntity> tools) {
        Map<String, Entry> catalog = workflowCatalog.current(tools.stream()
                .map(RuntimeAgentWorkflowToolEntity::getWorkflowId).toList());
        Map<String, Long> versions = new LinkedHashMap<>();
        for (var tool : tools) {
            Entry entry = catalog.get(tool.getWorkflowId());
            if (entry == null || !entry.activePublishedWorkflow() || !entry.version().executable() || entry.version().id() == null) {
                throw new IllegalArgumentException("Agent Workflow Tool requires an executable published Workflow version: " + tool.getWorkflowId());
            }
            RuntimeAgentConfigValidator.workflowToolRisk(RuntimeAgentConfigValidator.requireWorkflowToolRisk(tool.getRiskLevel()),
                    entry.version().httpApiRiskFloor(), entry.version().businessMethodRiskFloor(), tool.getReadOnly());
            versions.put(tool.getWorkflowId(), entry.version().id());
        }
        return versions;
    }

    private void pinWorkflowVersions(RuntimeAgentConfigVersionEntity target, Map<String, Long> expected) {
        List<RuntimeAgentWorkflowToolEntity> tools = enabledPublicationTools(target);
        Map<String, Long> versions = publicationWorkflowVersions(tools);
        if (expected != null && !versions.equals(expected)) throw new RuntimeAgentDraftConflictException();
        boolean reviewedWrites = RuntimeAgentBusinessSystems.requestsWrites(target.getConfigJson());
        for (RuntimeAgentWorkflowToolEntity tool : tools) {
            // A grant covers the reviewed Workflow dependency. Do not silently upgrade it or change the grant material.
            if (reviewedWrites) {
                if (!Objects.equals(tool.getWorkflowVersionId(), versions.get(tool.getWorkflowId())))
                    throw new RuntimeAgentDraftConflictException();
                continue;
            }
            tool.setWorkflowVersionId(versions.get(tool.getWorkflowId()));
            tool.setUpdatedAt(LocalDateTime.now());
            toolMapper.updateById(tool);
        }
    }

    private int nextVersionNo(String agentId) {
        RuntimeAgentConfigVersionEntity latest = configMapper.selectOne(
                Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                        .eq(RuntimeAgentConfigVersionEntity::getAgentId, agentId)
                        .orderByDesc(RuntimeAgentConfigVersionEntity::getVersionNo)
                        .last("LIMIT 1"));
        return latest == null || latest.getVersionNo() == null ? 1 : latest.getVersionNo() + 1;
    }

    public static final class HttpApiRiskDowngradeException extends IllegalArgumentException {
        public HttpApiRiskDowngradeException() {
            super("HTTP_API_WORKFLOW_RISK_DOWNGRADE: WRITE API Workflow cannot be read-only");
        }
    }
}

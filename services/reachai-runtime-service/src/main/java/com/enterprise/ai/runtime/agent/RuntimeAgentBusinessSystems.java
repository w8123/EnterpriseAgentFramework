package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigVersionView;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery.Reference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Objects;
import java.util.Map;

/** Boundaries shared by draft authoring, release, direct execution and Workflow tool dispatch. */
public final class RuntimeAgentBusinessSystems {
    private static final ObjectMapper JSON = new ObjectMapper();

    private RuntimeAgentBusinessSystems() {}

    private static JsonNode root(String raw) {
        if (raw == null || raw.isBlank()) return JSON.createObjectNode();
        try {
            return JSON.readTree(raw);
        } catch (java.io.IOException invalid) {
            throw new IllegalArgumentException("智能体配置无效", invalid);
        }
    }

    static boolean mounted(String config) {
        return !AgentBusinessSystem.read(root(config).path("businessDiscovery")).isEmpty();
    }

    public static boolean requestsWrites(String config) {
        return !AgentBusinessSystem.writeRequests(root(config).path("businessDiscovery")).isEmpty();
    }

    public static boolean requiresControlledMarket(String config) {
        var settings = root(config).path("businessDiscovery");
        return !AgentBusinessSystem.read(settings).isEmpty() || !AgentBusinessSystem.writeRequests(settings).isEmpty();
    }

    static List<RuntimeAgentView.MountedSystem> summary(RuntimeAgentConfigVersionEntity config) {
        if (config == null) return List.of();
        try {
            return AgentBusinessSystem.read(root(config.getConfigJson()).path("businessDiscovery")).stream()
                    .map(s -> new RuntimeAgentView.MountedSystem(s.projectId(), s.projectCode())).toList();
        } catch (IllegalArgumentException unreadable) {
            return List.of();
        }
    }

    static void draft(RuntimeAgentEntity agent, RuntimeAgentConfigVersionEntity target, boolean serverCopy) {
        var config = root(target.getConfigJson());
        var discovery = config.path("businessDiscovery");
        var systems = AgentBusinessSystem.read(discovery);
        if (systems.isEmpty() && AgentBusinessSystem.writeRequests(discovery).isEmpty()) return;
        requireSources(agent, target, discovery, systems);
        // Materialize the default before candidate review. Activation may add pins, not change the declaration.
        if (agent.getProjectId() != null && AgentBusinessSystem.ownerEnabled(discovery) && !discovery.has("scope")) {
            ((ObjectNode) discovery).set("scope", JSON.valueToTree(AgentCapabilityScope.selection(discovery, agent.getProjectCode())));
            target.setConfigJson(config.toString());
        }
        if (systems.stream().anyMatch(system -> system.scope().pins() != null)) {
            if (!serverCopy) throw new IllegalArgumentException("草稿不可指定系统发布版本，请重新核对业务范围");
            for (var item : discovery.path("systems")) ((ObjectNode) item.get("scope")).remove("pins");
            target.setConfigJson(config.toString());
        }
    }

    static boolean pin(RuntimeAgentEntity agent, RuntimeAgentConfigVersionEntity target,
                       List<AgentBusinessSystem> signed, boolean publishing) {
        var config = root(target.getConfigJson());
        var discovery = config.path("businessDiscovery");
        var systems = AgentBusinessSystem.read(discovery);
        if (!systems.isEmpty() || !AgentBusinessSystem.writeRequests(discovery).isEmpty())
            requireSources(agent, target, discovery, systems);
        if (systems.isEmpty()) {
            if (signed != null && !signed.isEmpty()) throw new RuntimeAgentDraftConflictException();
            return false;
        }
        if (publishing) {
            if (signed == null || signed.size() != systems.size()) throw new RuntimeAgentDraftConflictException();
            for (int i = 0; i < systems.size(); i++) {
                var draft = systems.get(i);
                var pinned = signed.get(i);
                if (pinned == null || draft.scope().pins() != null || pinned.scope().pins() == null
                        || pinned.scope().pins().isEmpty() || draft.projectId() != pinned.projectId()
                        || !pinned.scope().pins().keySet().containsAll(draft.scope().include())
                        || !draft.scope().withPins(pinned.scope().pins()).equals(pinned.scope())) {
                    throw new RuntimeAgentDraftConflictException();
                }
            }
            // Keep the reviewed order of source selections, including include/exclude arrays, across activation.
            for (int i = 0; i < signed.size(); i++) {
                var scope = (ObjectNode) discovery.path("systems").get(i).get("scope");
                scope.set("pins", JSON.valueToTree(signed.get(i).scope().pins()));
            }
            target.setConfigJson(config.toString());
        } else if (!frozen(systems)) {
            throw new RuntimeAgentDraftConflictException();
        }
        return true;
    }

    private static void requireSources(RuntimeAgentEntity owner, RuntimeAgentConfigVersionEntity target,
                                       JsonNode settings, List<AgentBusinessSystem> systems) {
        boolean independent = RuntimeAgentDependencyGuard.independent(owner.getId(), owner.getProjectId(), owner.getProjectCode());
        if (independent && AgentBusinessSystem.ownerEnabled(settings))
            throw new IllegalArgumentException("独立应用不能启用所属项目能力");
        if (!RuntimeAgentToolCatalogMode.projectCapabilities(target.getToolCatalogMode())
                || (independent ? "SDK".equalsIgnoreCase(owner.getDefinitionAuthority()) || settings.has("scope")
                    || settings.path("actions").asBoolean() || settings.path("pages").asBoolean()
                    || !systems.isEmpty() && !settings.path("interfaces").asBoolean(true)
                    : !validOwner(settings, systems, owner.getProjectId(), owner.getProjectCode())))
            throw new IllegalArgumentException("请核对项目归属、关联项目和已启用的业务能力，所属项目不能重复关联");
        for (var write : AgentBusinessSystem.writeRequests(settings)) {
            if (Objects.equals(owner.getProjectId(), write.projectId())
                    || write.projectCode().equalsIgnoreCase(owner.getProjectCode()))
                throw new IllegalArgumentException("所属项目写操作请在本项目能力中逐项选择");
        }
    }

    private static boolean validOwner(JsonNode settings, List<AgentBusinessSystem> systems, Long id, String code) {
        return id != null && id > 0 && code != null && !code.isBlank()
                && systems.stream().noneMatch(system -> system.projectId() == id || code.equalsIgnoreCase(system.projectCode()));
    }

    static boolean ownerEnabled(String config) {
        return AgentBusinessSystem.ownerEnabled(root(config).path("businessDiscovery"));
    }

    private static boolean frozen(List<AgentBusinessSystem> systems) {
        return systems.stream().allMatch(s -> s.scope().pins() != null && !s.scope().pins().isEmpty());
    }

    static boolean validateComposition(AgentConfigVersionView view, Map<Reference, RuntimeWorkflowToolCatalogQuery.Entry> entries,
                                       boolean projectMarket) {
        var config = root(view.configJson());
        var tools = view.tools().stream().filter(t -> Boolean.TRUE.equals(t.enabled())).toList();
        boolean mounted = projectMarket || !AgentBusinessSystem.read(config.path("businessDiscovery")).isEmpty()
                || !AgentBusinessSystem.writeRequests(config.path("businessDiscovery")).isEmpty()
                || tools.stream().map(t -> entries.get(new Reference(t.workflowId(), t.workflowVersionId())))
                .anyMatch(e -> e != null && e.version() != null && e.version().businessMounted());
        if (mounted) {
            allowComposition(config, view.skills().stream().anyMatch(s -> Boolean.TRUE.equals(s.enabled())),
                    view.remoteAgents().stream().anyMatch(a -> Boolean.TRUE.equals(a.enabled())));
            for (var tool : tools) {
                var entry = entries.get(new Reference(tool.workflowId(), tool.workflowVersionId()));
                if (!Boolean.TRUE.equals(tool.readOnly()) || !"READ".equals(tool.riskLevel())
                        || entry == null || entry.version() == null || !entry.version().localReadOnly())
                    throw new IllegalArgumentException("跨系统组合只能绑定经核验的本地只读流程");
            }
        }
        return mounted;
    }

    private static void allowComposition(JsonNode config, boolean skills, boolean remote) {
        // Market connections are separately checked against their approved parameters at save, publish and dispatch.
        if (skills || remote
                || !config.path("pluginBindings").isEmpty()
                || config.path("managedExecutor").path("enabled").asBoolean()
                || config.path("sandbox").path("enabled").asBoolean()
                || !config.at("/middleware/beforeModelCapability").asText("").isBlank()
                || !config.at("/middleware/afterModelCapability").asText("").isBlank()
                || !config.path("handoffAgents").isEmpty()) {
            throw new IllegalArgumentException("跨系统组合不能启用未核验的插件、远程委派、执行器、沙箱、能力钩子或 Skill 工具");
        }
    }

    public static boolean permitted(RuntimeAgentExecutionContext context, WorkflowExecutionIdentity identity) {
        var agent = context.agent();
        var target = context.config();
        boolean personal = identity != null && identity.isPersonal();
        if (personal && (!"AGENT".equals(identity.personalRootKind()) || identity.workflowId() != null
                || !agent.id().equals(identity.personalRootId()) || !agent.id().equals(target.getAgentId())
                || !Objects.equals(identity.personalVersionId(), target.getId())
                || !Objects.equals(target.getId(), agent.activeConfigVersionId()) || !"ACTIVE".equals(target.getStatus())
                || !RuntimeAgentDependencyGuard.independent(agent.id(), agent.projectId(), agent.projectCode()))) return false;
        boolean independent = RuntimeAgentDependencyGuard.independent(agent.id(), agent.projectId(), agent.projectCode());
        try {
            var config = root(target.getConfigJson());
            var discovery = config.path("businessDiscovery");
            var systems = AgentBusinessSystem.read(discovery);
            if (personal && identity.hostAccess() != null && (!identity.hostAccess().live() || systems.isEmpty()
                    || !systems.stream().map(AgentBusinessSystem::projectCode).toList()
                    .containsAll(identity.hostAccess().systems()))) return false;
            boolean indirect = independent && context.resolvedTargets().stream().anyMatch(t -> t.version() != null
                    && t.version().getGraphSpecSnapshotJson() != null && t.version().businessMounted());
            boolean linked = !systems.isEmpty() || !AgentBusinessSystem.writeRequests(discovery).isEmpty();
            if (!linked && !indirect) {
                return independent || config.path("marketTools").isEmpty() || permittedComposition(context, config);
            }
            if (!frozen(systems) || linked
                    && !RuntimeAgentToolCatalogMode.projectCapabilities(target.getToolCatalogMode())) return false;
            if (independent) {
                if (!personal || linked && AgentBusinessSystem.ownerEnabled(discovery) || discovery.has("scope") || discovery.path("pages").asBoolean()
                        || discovery.path("actions").asBoolean()) return false;
            } else {
                // Control may attest the embed before its owner is resolved. Never rebind an explicitly scoped caller.
                if (!validOwner(discovery, systems, agent.projectId(), agent.projectCode())
                        || identity == null || identity.source() != WorkflowExecutionIdentity.Source.EMBED_SESSION
                        || !identity.userTrusted() || identity.userId() == null || identity.userId().isBlank()
                        || (identity.projectId() != null || identity.projectCode() != null)
                            && !identity.authorizeProjectCredential(agent.projectId(), agent.projectCode())
                        || !agent.id().equals(target.getAgentId()) || !"ACTIVE".equals(target.getStatus())
                        || !Objects.equals(target.getId(), agent.activeConfigVersionId())) return false;
                if (AgentBusinessSystem.ownerEnabled(discovery)) {
                    var scope = AgentCapabilityScope.parse(discovery.get("scope"));
                    if (scope == null || scope.pins() == null || !agent.projectCode().equals(scope.projectCode())) return false;
                }
            }
            return permittedComposition(context, config);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean permittedComposition(RuntimeAgentExecutionContext context, JsonNode config) {
        allowComposition(config, !context.skills().isEmpty(), !context.remoteAgents().isEmpty());
        return context.resolvedTargets().stream().allMatch(t -> t.version() != null
                && Boolean.TRUE.equals(t.tool().getReadOnly()) && "READ".equals(t.tool().getRiskLevel())
                && t.version().localReadOnly());
    }
}

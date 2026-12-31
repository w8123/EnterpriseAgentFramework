package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.page.AssistantPageContract.Caller;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.AssistantDirectory;
import com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort;
import com.enterprise.ai.control.runtime.AgentPageCatalogPort.Item;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** Read the same source identities for editor, publication review and signed publication. No employee session is opened. */
@Service
@RequiredArgsConstructor
public class AgentBusinessPublication {
    private final EmployeeOperationService employees;
    private final AssistantCapabilityService interfaces;
    private final AgentCapabilityModulePort modules;
    private final AgentPageCatalogPort pages;
    private final ObjectMapper json;

    @org.springframework.beans.factory.annotation.Autowired
    private InternalToolDirectory providers;
    @org.springframework.beans.factory.annotation.Autowired
    private BusinessApplicationDirectory applications;

    public record Review(String digest, List<String> selected, List<String> writes, List<String> removed) {}
    public record Selection(AgentCapabilityScope scope, Review review, List<AgentBusinessSystem> systems) {
        public Selection(AgentCapabilityScope scope, Review review) { this(scope, review, List.of()); }
    }
    public record Operation(String key, String name, String version) {}
    public record Fixed(AgentCapabilityScope scope, List<Operation> operations) {}

    Map<String, Item> inventory(AssistantDirectory published, Caller caller, Long projectId, List<String> roles,
                                Map<String, Integer> visible, AgentCapabilityModulePort.Index index,
                                boolean includeInterfaces, boolean includePages, String publicationKeySlug) {
        Map<String, Item> items = new LinkedHashMap<>();
        if (includeInterfaces) for (var tool : published.tools()) {
            String ref = tool.sourceRef();
            String kind = tool.sourceKind().name();
            String key = kind + ":" + ref;
            boolean read = "READ".equalsIgnoreCase(tool.riskLevel());
            var groups = ("CAPABILITY".equals(kind) || "HTTP_API".equals(kind)) ? index.groupsFor(ref) : Map.<String, String>of();
            String version = interfaces.version(published.access(), published.revisionId(), tool);
            if (version == null) continue;
            var item = new Item(key, kind, tool.name(), index.titles().getOrDefault(ref, tool.name()),
                    tool.description(), read, !read && published.access().writeApprovalRequired(), groups,
                    visible.get(tool.name()), List.of(version));
            if (items.putIfAbsent(key, item) != null)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "内部授权目录中存在重复的能力来源");
        }
        if (includePages && published.pagesEnabled()) for (var row : pages.pageItems(caller, projectId, roles, index.pageGroups(), publicationKeySlug))
            items.put(row.key(), row);
        return items;
    }

    /** Only the response from the signed Runtime context call is accepted here. */
    public Selection resolve(Long id, String project, String agentId, Long version, String revision, Object context) {
        JsonNode current = json.valueToTree(context);
        var base = current.path("base");
        if (!revision.equals(current.path("revision").textValue()) || !agentId.equals(current.path("agentId").textValue())
                || !agentId.equals(base.path("agentId").textValue()) || !version.equals(base.path("id").asLong())
                || !"DRAFT".equals(base.path("status").textValue())) throw changed();
        if (!"PROJECT_CAPABILITIES".equalsIgnoreCase(base.path("toolCatalogMode").textValue())) return null;
        var raw = base.path("configJson").asText("");
        try {
            var settings = json.readTree(raw.isBlank() ? "{}" : raw).path("businessDiscovery");
            var systems = AgentBusinessSystem.read(settings);
            if (id == null ? project != null || current.hasNonNull("projectId") || current.hasNonNull("projectCode")
                    : project == null || !id.equals(current.path("projectId").asLong())
                            || !project.equals(current.path("projectCode").textValue())) throw changed();
            if (id == null && AgentBusinessSystem.ownerEnabled(settings))
                throw new IllegalArgumentException("独立应用不能启用所属项目能力");
            if (systems.stream().anyMatch(s -> Objects.equals(id, s.projectId())
                    || s.projectCode().equalsIgnoreCase(project))) throw changed();
            var owner = id != null && AgentBusinessSystem.ownerEnabled(settings)
                    ? resolveOwner(id, project, agentId, current, settings) : null;
            if (systems.isEmpty() && AgentBusinessSystem.writeRequests(settings).isEmpty()) {
                if (owner == null) throw changed();
                return owner;
            }
            var linked = resolveSystems(new Application("AGENT", agentId), systems);
            return combine(owner, linked, settings, agentId, version, id, project);
        } catch (IllegalStateException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "暂时无法核对项目业务目录，请稍后重新核对发布范围", unavailable);
        } catch (java.io.IOException | IllegalArgumentException malformed) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对 Agent 业务范围配置", malformed);
        }
    }

    private Selection resolveOwner(Long id, String project, String agentId, JsonNode current, JsonNode settings)
            throws java.io.IOException {
        var scope = AgentCapabilityScope.selection(settings, project);
        var directory = employees.assistantDirectory(project);
        Map<String, Item> items = Map.of();
        if (directory.isPresent()) {
            var published = directory.get();
            if (!project.equals(published.access().projectCode())
                    || !id.equals(published.access().projectId())) throw changed();
            var index = scope.usesModules() ? modules.index(id, project, false, scope.modules().keySet())
                    : AgentCapabilityModulePort.Index.empty();
            if (!index.complete()) throw changed();
            var caller = new Caller("default", project, "", agentId, null, List.of(), Map.of());
            items = inventory(published, caller, id, null, Map.of(), index, settings.path("interfaces").asBoolean(true),
                    settings.path("pages").asBoolean() || settings.path("actions").asBoolean(),
                    current.path("identity").path("keySlug").textValue());
        }
        return select(scope, settings, items);
    }

    private Selection combine(Selection owner, Selection linked, JsonNode settings, String agent,
                              Long version, Long id, String project) throws java.io.IOException {
        var selected = new ArrayList<>(linked.review().selected());
        var writes = new ArrayList<String>();
        var proofs = new ArrayList<Object>();
        proofs.add(linked.review().digest());
        if (owner != null) {
            selected.addAll(owner.review().selected());
            writes.addAll(owner.review().writes());
            proofs.add(owner.review().digest());
        }
        var requested = AgentBusinessSystem.writeRequests(settings);
        if (!requested.isEmpty()) {
            var candidate = applications.writeGrantVersion(agent, version.toString());
            proofs.add(candidate);
            for (var op : requested) {
                if (Objects.equals(id,op.projectId()) || op.projectCode().equalsIgnoreCase(project)) throw changed();
                var grant = providers.selectedWrite(agent,version.toString(),op.projectCode(),op.sourceKind(),op.sourceRef())
                        .filter(g -> g.projectId() == op.projectId() && candidate.equals(g.candidateDigest())
                                && g.policy() != null && g.policy() != InternalToolDirectory.WritePolicy.BLOCK
                                && (id == null ? g.permits("PERSONAL") || g.permits("HOSTED_APP") : g.permits("PROJECT_EMBED")))
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                                "请先由 " + op.projectCode() + " 核准候选版本 " + version + " 的写操作 " + op.sourceRef()));
                proofs.add(List.of(op,grant.revision(),grant.version(),grant.policy(),new TreeSet<>(grant.channels())));
                String rule = grant.policy().confirmation() ? "本人确认" : "";
                if (grant.policy().approval()) rule += rule.isEmpty() ? "审批" : "并审批";
                writes.add(op.projectCode() + " · " + grant.tool().name() + " · " + (rule.isEmpty() ? "直接办理" : rule));
            }
        }
        var digest = InternalServiceHmac.bodySha256Hex(json.writeValueAsBytes(proofs));
        return new Selection(owner == null ? null : owner.scope(),
                new Review(digest, List.copyOf(selected), List.copyOf(writes),
                        owner == null ? List.of() : owner.review().removed()),linked.systems());
    }

    private Selection resolveSystems(Application app, List<AgentBusinessSystem> systems) throws java.io.IOException {
        var fixed = new ArrayList<AgentBusinessSystem>();
        var selected = new ArrayList<String>();
        var digest = new TreeMap<String, Map<String, List<String>>>();
        for (var system : systems) {
            var pinned = pin(app, system);
            fixed.add(new AgentBusinessSystem(system.projectId(), system.projectCode(), pinned.scope()));
            digest.put(system.projectCode(), pinned.scope().pins());
            for (var op : pinned.operations()) selected.add(system.projectCode() + " · " + op.name() + " · " + op.key());
        }
        return new Selection(null, new Review(InternalServiceHmac.bodySha256Hex(json.writeValueAsBytes(digest)),
                List.copyOf(selected), List.of(), List.of()), List.copyOf(fixed));
    }

    /** Only a provider grant may supply names, type, risk, module membership and contract versions. */
    public Fixed pin(Application app, AgentBusinessSystem system) {
        var scope = system.scope();
        if (scope.pins() != null) throw changed();
        var published = employees.applicationDirectory(app, system.projectId(), system.projectCode())
                .orElseThrow(AgentBusinessPublication::changed);
        var index = scope.usesModules() ? modules.index(system.projectId(), system.projectCode(), false, scope.modules().keySet())
                : AgentCapabilityModulePort.Index.empty();
        if (!index.complete()) throw changed();
        Map<String, List<String>> pins = new TreeMap<>();
        var operations = new ArrayList<Operation>();
        for (var tool : published.tools()) {
            String kind = tool.sourceKind().name();
            String key = kind + ":" + tool.sourceRef();
            if (!("HTTP_API".equals(kind) || "CAPABILITY".equals(kind)) || !"READ".equals(tool.riskLevel())
                    || !scope.permits(system.projectCode(), key, true, index.groupsFor(tool.sourceRef()).keySet())) continue;
            String version = interfaces.version(published.access(), published.revisionId(), tool);
            if (version == null || pins.putIfAbsent(key, List.of(version)) != null) throw changed();
            operations.add(new Operation(key, tool.name(), version));
        }
        if (pins.isEmpty() || !pins.keySet().containsAll(scope.include())) throw changed();
        return new Fixed(scope.withPins(pins), List.copyOf(operations));
    }

    private Selection select(AgentCapabilityScope scope, JsonNode settings, Map<String, Item> items) throws java.io.IOException {
        var pins = new TreeMap<String, List<String>>();
        var selected = new ArrayList<String>();
        var writes = new ArrayList<String>();
        for (var item : items.values()) {
            if ("PAGE".equals(item.type()) && !settings.path("pages").asBoolean()
                    || "ACTION".equals(item.type()) && !settings.path("actions").asBoolean()) continue;
            String key = item.key();
            boolean write = !item.readOnly() && !"ACTION".equals(item.type());
            // An old include might have been a read. Only an explicit choice of this write contract can activate it.
            if (write && !("CUSTOM".equals(scope.mode()) && scope.include().contains(key)
                    && item.versions().get(0).equals(scope.writes().get(key)))) continue;
            var matches = item.versions().stream().filter(token ->
                    scope.permits(scope.projectCode(), key, item.readOnly(), item.groups().keySet(), token)).sorted().toList();
            if (matches.isEmpty()) continue;
            pins.put(key, matches);
            String label = item.title() + " · " + key;
            if (write) writes.add(label + (item.approval() ? " · 需审批" : " · 直接写入"));
            else selected.add(label);
        }
        var removed = new TreeSet<String>();
        if (scope.pins() != null) removed.addAll(scope.pins().keySet());
        if ("CUSTOM".equals(scope.mode())) removed.addAll(scope.include());
        removed.removeAll(pins.keySet());
        String digest = InternalServiceHmac.bodySha256Hex(json.writeValueAsBytes(pins));
        return new Selection(scope.withPins(pins), new Review(digest, selected, writes, List.copyOf(removed)));
    }

    public static ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Agent 业务目录或版本已变化，请重新核对发布范围");
    }
}

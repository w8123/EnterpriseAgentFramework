package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.agent.HostedAgentAccess;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.SearchResult;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallResult;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient.ProjectEntry;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;

import java.util.*;

/** One per employee turn. Never route a call by a model-supplied system, actor or source reference. */
final class SupervisorPersonalBusinessCatalog {
    private final RuntimePersonalBusinessClient client;
    private final List<AgentBusinessSystem> systems;
    private final String agent;
    private final String version;
    private final long platformUserId;
    private final HostedAgentAccess host;
    private ProjectEntry entry;
    private final Map<String, Target> routes = new java.util.concurrent.ConcurrentHashMap<>();
    private int offset;

    private record Target(AgentBusinessSystem system, String name, String kind, String ref, String revision) {}

    SupervisorPersonalBusinessCatalog(RuntimePersonalBusinessClient client, WorkflowExecutionIdentity identity,
                                      RuntimeAgentConfigSnapshot config, List<AgentBusinessSystem> systems) {
        boolean personal = identity.isPersonal();
        boolean trusted = personal
                ? "AGENT".equals(identity.personalRootKind()) && identity.personalRootId().equals(config.getAgentId())
                    && identity.personalVersionId().equals(config.getId())
                : identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION && identity.userTrusted()
                    && identity.projectTrusted() && identity.projectCode() != null && !identity.projectCode().isBlank();
        if (client == null || !trusted || identity.workflowId() != null || !"ACTIVE".equals(config.getStatus())
                || config.getId() == null || config.getAgentId() == null || config.getAgentId().isBlank()
                || systems.isEmpty() || systems.stream().anyMatch(s -> s.scope().pins() == null || s.scope().pins().isEmpty()))
            throw new IllegalArgumentException("请从个人应用入口重新发起查询");
        this.client = client;
        this.host = identity.hostAccess();
        this.systems = host == null ? systems : systems.stream().filter(s -> host.systems().contains(s.projectCode())).toList();
        if (this.systems.isEmpty()) throw new IllegalArgumentException("宿主未开放业务系统");
        this.agent = config.getAgentId();
        this.version = config.getId().toString();
        this.platformUserId = personal ? Long.parseLong(identity.userId().substring("platform-user:".length())) : 0;
        if (!personal) entry = new ProjectEntry(identity.tenantId(), identity.projectCode(), identity.userId(), null);
    }

    void bindSession(String sessionId) {
        if (entry != null && entry.sessionId() == null && sessionId != null && !sessionId.isBlank())
            entry = new ProjectEntry(entry.tenantId(), entry.projectCode(), entry.externalUserId(), sessionId);
    }

    SearchResult search(RuntimeAssistantCapabilityClient.SearchRequest request, Runnable checkCancelled,
                        RuntimeAssistantCapabilityClient owner) {
        var groups = new ArrayList<List<Map<String,Object>>>();
        var missing = new ArrayList<String>();
        var semantics = new LinkedHashMap<String,Object>();
        int total = 0;
        if (owner != null && entry != null) {
            checkCancelled.run();
            SearchResult local;
            try { local = owner.search(request); }
            catch (RuntimeException unavailable) { local = null; }
            if (local != null && local.available() && local.tools() != null) {
                var rows = new ArrayList<Map<String,Object>>();
                for (var row : local.tools()) {
                    if (!(row.get("name") instanceof String name) || name.isBlank()) continue;
                    var view = new LinkedHashMap<>(row);
                    view.put("system", entry.projectCode());
                    view.put("name", ownerAlias(name));
                    rows.add(view);
                }
                if (!rows.isEmpty() && local.projectSemantics() != null && !local.projectSemantics().isEmpty())
                    semantics.put(entry.projectCode(), local.projectSemantics());
                groups.add(rows);
                total += local.total();
            } else missing.add(entry.projectCode());
        }
        for (var system : systems) {
            checkCancelled.run();
            if (entry != null && entry.sessionId() == null) {
                missing.add(system.projectCode());
                continue;
            }
            SearchResult response;
            try {
                response = client.search(new RuntimePersonalBusinessClient.SearchRequest("AGENT", agent, version,
                        platformUserId, system.projectId(), system.projectCode(), system.scope().execution(),
                        request.query(), request.limit(), request.options(), request.catalog(), request.queries(), host, entry));
            } catch (RuntimeException unavailable) { response = null; }
            if (response == null || !response.available() || response.tools() == null) {
                missing.add(system.projectCode());
                continue;
            }
            var rows = new ArrayList<Map<String,Object>>();
            for (var row : response.tools()) {
                var view = register(system, row);
                if (view != null) rows.add(view);
            }
            if (!rows.isEmpty() && response.projectSemantics() != null && !response.projectSemantics().isEmpty())
                semantics.put(system.projectCode(), response.projectSemantics());
            if (rows.size() != response.tools().size()) missing.add(system.projectCode());
            total += response.total();
            groups.add(rows);
        }
        // Do not preload a partial catalog. Search can still return independently verified systems and explain gaps.
        if (request.catalog() && !missing.isEmpty()) return new SearchResult(false, null, 0, List.of());
        var merged = new ArrayList<Map<String,Object>>();
        int limit = request.limit();
        int start = request.catalog() ? 0 : offset++;
        for (int i = 0; i < limit && merged.size() < limit; i++) {
            boolean added = false;
            for (int j = 0; j < groups.size() && merged.size() < limit; j++) {
                var rows = groups.get((start + j) % groups.size());
                if (i < rows.size() && !rows.get(i).containsKey("prerequisiteFor")) {
                    merged.add(rows.get(i));
                    added = true;
                }
            }
            if (!added) break;
        }
        // Control appends prerequisites beyond the ranking limit. Carry them only for systems with selected hits.
        if (!request.catalog()) {
            var selected = new HashMap<String,Set<Map<String,String>>>();
            for (var row : merged) if (row.get("semanticCard") instanceof Map<?,?> card) {
                var needs = selected.computeIfAbsent((String)row.get("system"), ignored -> new HashSet<>());
                requiredKeys(card,needs);
                if (card.get("usages") instanceof List<?> uses)
                    for (var use : uses) if (use instanceof Map<?,?> item) requiredKeys(item,needs);
            }
            int extra = 0;
            for (var group : groups) for (var row : group) {
                if (extra < 4 && row.get("prerequisiteFor") instanceof List<?> reasons
                        && !Collections.disjoint(selected.getOrDefault(row.get("system"),Set.of()),reasons)) {
                    merged.add(row);
                    extra++;
                }
            }
        }
        return new SearchResult(!groups.isEmpty(), missing.isEmpty() ? null :
                "以下系统当前未能核实身份或能力，不能据此推断无数据或库存为零：" + String.join("、", missing),
                total, merged, semantics.isEmpty() ? Map.of() : Map.of("systems", semantics));
    }

    private static void requiredKeys(Map<?,?> card, Set<Map<String,String>> result) {
        if (card.get("accepts") instanceof List<?> entries)
            for (var item : entries) if (item instanceof Map<?,?> row && row.get("object") instanceof String key
                    && row.get("identifier") instanceof String id) result.add(Map.of("object",key,"identifier",id));
    }

    private Map<String,Object> register(AgentBusinessSystem system, Map<String,Object> row) {
        if (row == null || !"READ".equals(row.get("riskLevel")) || Boolean.TRUE.equals(row.get("requiresApproval"))
                || !(row.get("name") instanceof String name) || name.isBlank()
                || !(row.get("sourceKind") instanceof String kind) || !(row.get("sourceRef") instanceof String ref)
                || !(row.get("revision") instanceof String revision) || revision.isBlank()
                || !(row.get("version") instanceof String hash)
                || !system.scope().permits(system.projectCode(), kind + ":" + ref, true, List.of(), hash)) return null;
        var target = new Target(system, name, kind, ref, revision);
        String alias = "sys_" + system.projectId() + "_" + name;
        if (alias.length() > 128) alias = alias.substring(0, 90) + "_" +
                UUID.nameUUIDFromBytes(alias.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var previous = routes.putIfAbsent(alias, target);
        if (previous != null && !previous.equals(target)) return null;
        var view = new LinkedHashMap<>(row);
        view.put("name", alias);
        view.put("system", system.projectCode());
        return view;
    }

    // Reserve sys_ for attested linked routes, escaping actual owner tool names with either prefix.
    private static String ownerAlias(String name) {
        return name.startsWith("sys_") || name.startsWith("owner_") ? "owner_" + name : name;
    }

    boolean linked(String alias) { return entry == null || alias.startsWith("sys_"); }
    String ownerName(String alias) {
        if (linked(alias)) throw new IllegalArgumentException("关联项目操作不可由所属项目执行");
        return alias.startsWith("owner_") ? alias.substring("owner_".length()) : alias;
    }
    String source(String alias) { return linked(alias) ? routes.get(alias).system().projectCode() : entry.projectCode(); }
    String bindingScope(String alias) {
        if (!linked(alias)) return "owner:" + entry.projectCode();
        var target = routes.get(alias).system();
        return "linked:" + target.projectId() + ":" + target.projectCode();
    }

    CallResult call(String alias, String revision, Map<String,Object> arguments) {
        Target target = routes.get(alias);
        if (target == null || !target.revision().equals(revision)) throw new IllegalArgumentException("业务查询来源无效");
        var system = target.system();
        var result = client.call(new RuntimePersonalBusinessClient.CallRequest("AGENT", agent, version,
                platformUserId, system.projectId(), system.projectCode(), system.scope().execution(), target.name(),
                arguments, revision, null, null, null, null, null, null, host, entry));
        if (result == null || !result.success() || result.approvalPending() || !"READ".equals(result.riskLevel())
                || !target.kind().equals(result.sourceKind()) || !target.ref().equals(result.sourceRef()))
            return new CallResult(false, false, Map.of(), result != null && !result.success() ? result.errorCode()
                    : "PERSONAL_READ_UNAVAILABLE", "目标系统查询失败或当前身份无法核验，不能用其他系统代替或推定结果为零",
                    null, null, "READ", target.kind(), target.ref());
        return result;
    }
}

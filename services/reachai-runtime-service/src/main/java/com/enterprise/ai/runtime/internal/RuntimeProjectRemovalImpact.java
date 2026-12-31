package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.*;

/**
 * Read-only, Runtime-owned removal evidence. Inspect the saved versions, including rollback
 * candidates and disabled assets. The tool-name index cannot distinguish two source projects.
 */
@Service
@RequiredArgsConstructor
public class RuntimeProjectRemovalImpact {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public record Query(Long projectId, String projectCode) {}
    public record Evidence(Long projectId, String projectCode, boolean complete, Map<String, Long> counts) {}
    private record Workflow(String id, long version) {}
    private record Agent(String id, long version) {}

    @Transactional(readOnly = true)
    public Evidence inspect(Query query) {
        if (query == null || query.projectId() == null || query.projectId() <= 0
                || query.projectCode() == null || !query.projectCode().matches("[a-zA-Z0-9_.-]{1,96}")) {
            throw new IllegalArgumentException("业务系统标识无效");
        }
        var scan = new Scan(query);
        scan.owners();
        scan.workflows();
        scan.agents();
        return new Evidence(query.projectId(), query.projectCode(), scan.complete, Map.copyOf(scan.counts));
    }

    private final class Scan {
        private final Query source;
        private final Map<String, Long> counts = new HashMap<>();
        private final Set<String> ownedAgents = new HashSet<>();
        private final Set<String> ownedFlows = new HashSet<>();
        private final Set<String> otherAgents = new HashSet<>();
        private final Set<String> otherFlows = new HashSet<>();
        private final Set<Workflow> affected = new HashSet<>();
        private boolean complete = true;

        Scan(Query source) { this.source = source; }

        void count(String key) { counts.merge(key, 1L, Long::sum); }

        // Neither a reused code nor a changed ID may silently move a dependency.
        boolean matches(long id, String code) {
            if (id == source.projectId() && source.projectCode().equals(code)) return true;
            if (id == source.projectId() || source.projectCode().equalsIgnoreCase(code)) complete = false;
            return false;
        }

        void owners() {
            // Only independent applications can mount multiple systems. A broken working copy
            // belonging to a separate system is not evidence against removing this one.
            String assigned = " where project_id is not null or trim(project_code)<>''";
            db.query("select project_id,project_code,id from runtime_agent" + assigned, rs -> {
                if (matches(rs.getLong(1), rs.getString(2))) {
                    ownedAgents.add(rs.getString(3));
                    count("AGENT_OWNED");
                } else otherAgents.add(rs.getString(3));
            });
            db.query("select project_id,project_code,id from runtime_workflow" + assigned, rs -> {
                if (matches(rs.getLong(1), rs.getString(2))) {
                    ownedFlows.add(rs.getString(3));
                    count("WORKFLOW_OWNED");
                } else otherFlows.add(rs.getString(3));
            });
            String scope = " where project_id=? or lower(project_code)=lower(?)";
            db.query("select project_id,project_code,status from runtime_automation" + scope, rs -> {
                if (!matches(rs.getLong(1), rs.getString(2))) return;
                switch (rs.getString(3)) {
                    case "ACTIVE" -> count("AUTOMATION_ACTIVE");
                    case "DRAFT", "PAUSED" -> count("AUTOMATION_DISABLED");
                    case "COMPLETED", "ARCHIVED" -> count("AUTOMATION_HISTORY");
                    default -> complete = false;
                }
            }, source.projectId(), source.projectCode());
        }

        void workflows() {
            Map<Workflow, String> stages = new HashMap<>();
            Map<Workflow, Set<Workflow>> parents = new HashMap<>();
            pages("select id,graph_spec_json from runtime_workflow", rs -> {
                var draft = new Workflow(rs.getString(1), 0);
                stages.put(draft, "WORKFLOW_DRAFT");
                inspectGraph(draft, rs.getString(2), parents);
            });
            pages("select id,workflow_id,status,graph_spec_snapshot_json from runtime_workflow_version", rs -> {
                var release = new Workflow(rs.getString(2), rs.getLong(1));
                String stage = switch (rs.getString(3)) {
                    case "ACTIVE" -> "WORKFLOW_PUBLISHED";
                    case "RETIRED" -> "WORKFLOW_HISTORY";
                    default -> { complete = false; yield "WORKFLOW_HISTORY"; }
                };
                if (!stages.containsKey(new Workflow(release.id(), 0))) complete = false;
                stages.put(release, stage);
                inspectGraph(release, rs.getString(4), parents);
            });
            // Transitive closure over exact version pairs. A second path or a cycle never doubles a count.
            parents.forEach((target, callers) -> {
                if (!stages.containsKey(target) && callers.stream().anyMatch(c -> !otherFlows.contains(c.id()))) {
                    complete = false;
                }
            });
            var queue = new ArrayDeque<>(affected);
            while (!queue.isEmpty()) {
                Workflow item = queue.removeFirst();
                if (!ownedFlows.contains(item.id())) count(stages.get(item));
                for (Workflow parent : parents.getOrDefault(item, Set.of())) {
                    if (affected.add(parent)) queue.addLast(parent);
                }
            }
        }

        void inspectGraph(Workflow row, String raw, Map<Workflow, Set<Workflow>> parents) {
            if (ownedFlows.contains(row.id())) {
                affected.add(row);
                return;
            }
            // Keep cross-system edges in intact graphs even if a project changed owner.
            // Do not require a complete independent-application graph from a different system.
            boolean independent = !otherFlows.contains(row.id());
            if (raw == null || raw.isBlank()) {
                if (independent && row.version() != 0) complete = false;
                return;
            }
            try {
                GraphSpec graph = json.readValue(raw, GraphSpec.class);
                if (graph == null || graph.getNodes() == null) {
                    if (independent) complete = false;
                    return;
                }
                for (var node : graph.getNodes()) {
                    if (node == null) {
                        if (independent) complete = false;
                        continue;
                    }
                    if (BusinessReadBinding.present(node)) {
                        var binding = row.version() == 0 ? BusinessReadBinding.read(node) : BusinessReadBinding.published(node);
                        if (matches(binding.projectId(), binding.projectCode())) affected.add(row);
                    } else if ("SUB_WORKFLOW".equals(AgentGraphNodeType.normalize(node.getType()))) {
                        Workflow child = child(node);
                        if (child == null) {
                            if (independent && row.version() != 0) complete = false;
                        } else {
                            parents.computeIfAbsent(child, ignored -> new HashSet<>()).add(row);
                        }
                    }
                }
            } catch (IOException | IllegalArgumentException invalid) {
                if (independent) complete = false;
            }
        }

        void agents() {
            Map<Agent, String> stages = new HashMap<>();
            Set<Agent> references = new HashSet<>();
            pages("select id,agent_id,status,config_json from runtime_agent_config_version", rs -> {
                Agent config = new Agent(rs.getString(2), rs.getLong(1));
                if (ownedAgents.contains(config.id())) return;
                String stage = switch (rs.getString(3)) {
                    case "DRAFT" -> "AGENT_DRAFT";
                    case "ACTIVE" -> "AGENT_PUBLISHED";
                    case "ARCHIVED" -> "AGENT_HISTORY";
                    default -> { complete = false; yield "AGENT_HISTORY"; }
                };
                stages.put(config, stage);
                boolean independent = !otherAgents.contains(config.id());
                String raw = rs.getString(4);
                if (raw == null || raw.isBlank()) return;
                try {
                    JsonNode root = json.readTree(raw);
                    if (root == null || !root.isObject()) {
                        if (independent) complete = false;
                        return;
                    }
                    for (var system : AgentBusinessSystem.read(root.path("businessDiscovery"))) {
                        if (matches(system.projectId(), system.projectCode())) references.add(config);
                    }
                    for (var write : AgentBusinessSystem.writeRequests(root.path("businessDiscovery"))) {
                        if (matches(write.projectId(), write.projectCode())) references.add(config);
                    }
                } catch (IOException | IllegalArgumentException invalid) {
                    if (independent || raw.contains("\"systems\"") || raw.contains("\"writeRequests\"")) complete = false;
                }
            });
            db.query("select agent_id,agent_config_version_id,workflow_id,workflow_version_id from runtime_agent_workflow_tool",
                    (RowCallbackHandler) rs -> {
                        var agent = new Agent(rs.getString(1), rs.getLong(2));
                        if (ownedAgents.contains(agent.id())) return;
                        Workflow pinned = new Workflow(rs.getString(3), rs.getLong(4));
                        if (!affected.contains(pinned)) return;
                        if (stages.containsKey(agent)) references.add(agent);
                        else complete = false;
                    });
            for (Agent row : references) count(stages.get(row));
        }
    }

    private static Workflow child(GraphSpec.Node node) {
        var config = node.getConfig();
        if (config == null) return null;
        String id = field(config, "workflowId");
        String version = field(config, "versionId");
        if (id.isBlank() || version.isBlank()) return null;
        long pin = Long.parseLong(version);
        if (pin <= 0) throw new IllegalArgumentException("子流程版本无效");
        return new Workflow(id, pin);
    }

    private static String field(Map<String, Object> config, String key) {
        return Objects.toString(config.get(key), "").trim();
    }

    /** Bound graph/config payloads per query even when a JDBC driver buffers the full result. */
    private void pages(String projection, RowCallbackHandler row) {
        Object last = null;
        while (true) {
            var keys = new ArrayList<Object>(32);
            db.query(projection + (last == null ? "" : " where id > ?") + " order by id limit 32",
                    (RowCallbackHandler) rs -> {
                        row.processRow(rs);
                        keys.add(rs.getObject(1));
                    }, last == null ? new Object[0] : new Object[]{last});
            if (keys.size() < 32) return;
            last = keys.get(keys.size() - 1);
        }
    }
}

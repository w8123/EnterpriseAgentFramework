package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.runtime.BusinessApplicationDirectory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.*;

/** One immutable proposal covers exactly one release, entry point, origin, audience and set of sources. */
@Service
@RequiredArgsConstructor
public class EmbedApplicationGrants {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final PlatformAuthAuditService audit;
    private final BusinessApplicationDirectory applications;
    private final CapabilityProjectOnboardingClient projects;
    private final RuntimeProxyClient runtime;

    public record Proposal(String projectCode, long versionId, String channel, String origin,
                           List<Long> audience, List<String> systems, List<String> writeSystems) {
        public Proposal { writeSystems = writeSystems == null ? List.of() : List.copyOf(writeSystems); }
    }
    public record Grant(String id, long projectId, String projectCode, String agentId, long versionId, String channel,
                        String origin, List<Long> audience, List<String> systems, String status,
                        long proposedBy, Long approvedBy, List<String> writeSystems) {
        public String appId() { return "hosted:" + id; }
        boolean approved() { return "ACTIVE".equals(status) && approvedBy != null && approvedBy != proposedBy; }
    }

    List<Grant> byAgent(String agent) {
        return select("agent_id=?", agent).stream().filter(g -> agent.equals(g.agentId())).toList();
    }

    List<Grant> byHost(String code) {
        long host = projectId(code);
        return select("project_id=?", host).stream().filter(g -> code.equals(g.projectCode())).toList();
    }

    List<Grant> candidates(String project, String channel, String origin) {
        return select("project_code=? and channel=? and origin=? and status='ACTIVE'", project, channel, origin)
                .stream().filter(g -> g.approved() && project.equals(g.projectCode()) && channel.equals(g.channel())
                        && origin.equals(g.origin())).toList();
    }

    Grant get(String id) {
        return select("id=?", id).stream().filter(g -> g.id().equals(id)).findFirst().orElseThrow(EmbedApplicationGrants::denied);
    }

    private List<Grant> select(String where, Object... args) {
        return db.query("""
                select id,project_id,project_code,agent_id,version_id,channel,origin,audience_json,systems_json,
                       status,proposed_by,approved_by from control_embed_app_grant where
                """ + where + " order by created_at desc,id", (rs, n) -> {
            try {
                var scope = json.readTree(rs.getString(9));
                if (!scope.isObject() || !scope.path("read").isArray() || !scope.path("write").isArray()) throw denied();
                var reads = scope.get("read");
                var writes = List.of(json.treeToValue(scope.get("write"), String[].class));
                return new Grant(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getLong(5),
                        rs.getString(6), rs.getString(7), List.of(json.readValue(rs.getString(8), Long[].class)),
                        List.of(json.treeToValue(reads, String[].class)), rs.getString(10), rs.getLong(11),
                        rs.getObject(12, Long.class), writes);
            } catch (JsonProcessingException invalid) {
                throw denied();
            }
        }, args);
    }

    @Transactional
    public Grant propose(PlatformAuthenticatedSession actor, String agent, Proposal p) {
        if (p == null || !("EMBED".equals(p.channel()) || "PORTAL".equals(p.channel())) || !origin(p.origin())
                || p.audience() == null || p.audience().isEmpty() || p.audience().size() > 200
                || p.audience().stream().anyMatch(id -> id == null || id < 1)
                || new HashSet<>(p.audience()).size() != p.audience().size()
                || p.writeSystems().size() > 8 || new HashSet<>(p.writeSystems()).size() != p.writeSystems().size()
                || !p.writeSystems().isEmpty() && !"EMBED".equals(p.channel())
                || p.writeSystems().stream().anyMatch(s -> !s.matches("[A-Za-z0-9_.-]{1,96}"))
                || p.systems() == null || p.systems().isEmpty() && p.writeSystems().isEmpty() || p.systems().size() > 8
                || p.systems().stream().anyMatch(s -> s == null || !s.matches("[A-Za-z0-9_.-]{1,96}"))
                || new HashSet<>(p.systems()).size() != p.systems().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对入口、完整来源域、受众及查询或办理范围");
        }
        var grant = new Grant(UUID.randomUUID().toString().replace("-", ""), projectId(p.projectCode()), p.projectCode(),
                agent, p.versionId(), p.channel(), p.origin(), p.audience(), p.systems(), "PENDING", actor.user().getId(), null, p.writeSystems());
        verifyRelease(grant);
        try {
            db.update("""
                    insert into control_embed_app_grant
                    (id,project_id,project_code,agent_id,version_id,channel,origin,audience_json,systems_json,status,proposed_by)
                    values (?,?,?,?,?,?,?,?,?,?,?)
                    """, grant.id(), grant.projectId(), grant.projectCode(), agent, grant.versionId(), grant.channel(),
                    grant.origin(), json.writeValueAsString(grant.audience()), json.writeValueAsString(Map.of("read", grant.systems(), "write", grant.writeSystems())),
                    grant.status(), grant.proposedBy());
        } catch (JsonProcessingException invalid) {
            throw denied();
        }
        log(actor, grant, "PROPOSE");
        return grant;
    }

    @Transactional
    public Grant decide(PlatformAuthenticatedSession actor, Grant grant, String action) {
        int changed;
        if ("APPROVE".equals(action)) {
            if (grant.proposedBy() == actor.user().getId()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需由另一位宿主系统管理员批准");
            }
            verifyRelease(grant);
            if (candidates(grant.projectCode(), grant.channel(), grant.origin()).stream().anyMatch(g ->
                    g.agentId().equals(grant.agentId()) && g.versionId() == grant.versionId()
                    && !Collections.disjoint(g.audience(), grant.audience()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "此版本存在受众重叠的生效授权，请先撤销旧授权");
            }
            changed = db.update("""
                    update control_embed_app_grant set approved_by=?,status='ACTIVE',updated_at=CURRENT_TIMESTAMP
                    where id=? and status='PENDING' and approved_by is null
                    """, actor.user().getId(), grant.id());
        } else if ("REVOKE".equals(action)) {
            changed = db.update("""
                    update control_embed_app_grant set status='REVOKED',updated_at=CURRENT_TIMESTAMP
                    where id=? and status in ('PENDING','ACTIVE')
                    """, grant.id());
        } else throw denied();
        if (changed != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "授权状态已变化，请刷新");
        log(actor, grant, action);
        return get(grant.id());
    }

    private void log(PlatformAuthenticatedSession actor, Grant grant, String action) {
        audit.record(actor, "EMBED_APPLICATION_" + action, "AGENT", grant.agentId(), Map.of(
                "grantId", grant.id(), "projectCode", grant.projectCode(), "versionId", grant.versionId(),
                "channel", grant.channel(), "audienceCount", grant.audience().size(), "systems", grant.systems(), "writeSystems", grant.writeSystems()));
    }

    String verifyRelease(Grant g) {
        if (projectId(g.projectCode()) != g.projectId()) throw denied();
        String name = applications.activeAgentName(g.agentId(), g.versionId());
        var response = runtime.agentVersion(g.agentId(), g.versionId());
        if (!response.getStatusCode().is2xxSuccessful() || !(response.getBody() instanceof Map<?,?> row)
                || !(row.get("id") instanceof Number id) || id.longValue() != g.versionId()
                || !g.agentId().equals(row.get("agentId")) || !"ACTIVE".equals(row.get("status"))
                || !(row.get("configJson") instanceof String raw)) throw denied();
        try {
            var discovery = json.readTree(raw).path("businessDiscovery");
            if (AgentBusinessSystem.ownerEnabled(discovery)) throw denied();
            var codes = AgentBusinessSystem.read(discovery).stream()
                    .filter(s -> s.scope().pins() != null && !s.scope().pins().isEmpty())
                    .map(AgentBusinessSystem::projectCode).toList();
            if (!codes.containsAll(g.systems())) throw denied();
            if (!g.writeSystems().isEmpty() && !AgentBusinessSystem.writeRequests(discovery)
                    .stream().map(AgentBusinessSystem.WriteRequest::projectCode).toList().containsAll(g.writeSystems())) throw denied();
        } catch (JsonProcessingException | IllegalArgumentException invalid) {
            throw denied();
        }
        return name;
    }

    private long projectId(String code) {
        if (code == null || !code.matches("[A-Za-z0-9_.-]{1,96}")) throw denied();
        var project = projects.getProjectByCode(code);
        if (project == null || !code.equals(project.get("projectCode"))
                || !(project.get("projectId") instanceof Number id) || id.longValue() < 1) throw denied();
        return id.longValue();
    }

    static boolean origin(String text) {
        if (text == null || text.length() > 320) return false;
        try {
            URI uri = URI.create(text);
            return uri.getHost() != null && uri.getRawUserInfo() == null && uri.getPort() <= 65535
                    && ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())
                    && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost()))
                    && text.equals(uri.getScheme() + "://" + uri.getRawAuthority());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "宿主、应用版本或已发布的只读来源不可用");
    }
}

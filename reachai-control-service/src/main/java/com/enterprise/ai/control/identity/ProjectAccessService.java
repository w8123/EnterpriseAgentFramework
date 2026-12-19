package com.enterprise.ai.control.identity;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

import static com.enterprise.ai.control.identity.PersonnelDirectory.*;

/** Project membership is resolved on every authenticated request, never copied into permanent grants. */
@Service
@RequiredArgsConstructor
public class ProjectAccessService {
    private final JdbcTemplate db;

    static final String MANAGE = "project:member:manage";
    static final Set<String> DELEGABLE = Set.of("PROJECT_EDITOR","PROJECT_VIEWER");
    static final Set<String> PROJECT_ONLY = Set.of("PROJECT_ADMIN","PROJECT_EDITOR","PROJECT_VIEWER");

    record Rule(Long id, String name, Long orgId, Long positionId, Long teamId, boolean includeChildren,
                String roleCode, LocalDateTime expiresAt, boolean enabled, List<Long> matchedIds) {
        boolean live(LocalDateTime now) {
            return enabled && (expiresAt == null || expiresAt.isAfter(now));
        }

        boolean matches(Person person, Map<Long,Long> parents) {
            if (!"ACTIVE".equals(person.status())) return false;
            if (teamId != null && !person.teamIds().contains(teamId)) return false;
            if (orgId == null && positionId == null) return teamId != null;
            return person.appointments().stream().anyMatch(a ->
                    (positionId == null || positionId.equals(a.positionId()))
                    && (orgId == null || orgId.equals(a.orgId())
                        || includeChildren && PersonnelDirectory.contains(parents,orgId,a.orgId())));
        }
    }

    record ScopedRule(String project, long roleId, String roleName, Rule rule) {}

    List<ScopedRule> rules(String project) {
        String sql = """
                select a.*,r.role_code,r.role_name from control_project_access_rule a
                join control_platform_role r on r.id=a.role_id
                where r.role_kind='SYSTEM' and r.role_code in ('PROJECT_EDITOR','PROJECT_VIEWER') and r.status='ACTIVE'
                """;
        if (project != null) sql += " and a.project_code=?";
        else sql += " and a.enabled=true and (a.expires_at is null or a.expires_at>current_timestamp)";
        return db.query(sql + " order by a.id", (rs,n) -> new ScopedRule(rs.getString("project_code"),
                rs.getLong("role_id"),rs.getString("role_name"),
                new Rule(rs.getLong("id"),rs.getString("name"),rs.getObject("org_id",Long.class),
                        rs.getObject("position_id",Long.class),rs.getObject("team_id",Long.class),
                        rs.getBoolean("include_children"),rs.getString("role_code"),
                        rs.getObject("expires_at", LocalDateTime.class),rs.getBoolean("enabled"),new ArrayList<>())),
                project == null ? new Object[0] : new Object[]{project});
    }

    List<PlatformUserRoleEntity> effective(long id, List<PlatformUserRoleEntity> direct) {
        var denied = new HashSet<>(db.queryForList("select project_code from control_project_suspension where user_id=?",String.class,id));
        var expired = new HashSet<>(db.queryForList("""
                select e.grant_id from control_project_grant_expiry e join control_platform_user_role g on g.id=e.grant_id
                where g.user_id=? and e.expires_at<=current_timestamp
                """,Long.class,id));
        List<PlatformUserRoleEntity> result = new ArrayList<>();
        for (var grant : direct) {
            if ("PROJECT".equalsIgnoreCase(grant.getScopeType())
                    && (denied.contains(grant.getScopeValue()) || expired.contains(grant.getId()))) continue;
            result.add(grant);
        }
        var live = rules(null);
        if (live.isEmpty()) return result;
        var appointments = db.query("select org_id,nullif(position_id,0) from control_personnel_appointment where user_id=?",
                (rs,n) -> new Appointment(rs.getLong(1),rs.getObject(2,Long.class)),id);
        var teams = db.queryForList("select team_id from control_personnel_team where user_id=?",Long.class,id);
        var person = new Person(id,null,null,"ACTIVE",appointments,teams);
        Map<Long,Long> parents = new HashMap<>();
        if (!appointments.isEmpty() && live.stream().anyMatch(x -> x.rule().includeChildren())) {
            db.query("select id,parent_id from control_personnel_unit where kind='ORG'",
                    rs -> { parents.put(rs.getLong(1),rs.getLong(2)); });
        }
        for (var scoped : live) {
            if (denied.contains(scoped.project()) || !scoped.rule().matches(person,parents)) continue;
            PlatformUserRoleEntity derived = new PlatformUserRoleEntity();
            derived.setRoleId(scoped.roleId());
            derived.setUserId(id);
            derived.setScopeType("PROJECT");
            derived.setScopeValue(scoped.project());
            result.add(derived);
        }
        return result;
    }
}

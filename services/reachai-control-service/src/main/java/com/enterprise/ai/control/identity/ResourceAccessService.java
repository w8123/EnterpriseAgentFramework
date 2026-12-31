package com.enterprise.ai.control.identity;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.enterprise.ai.control.identity.ResourceAccessPolicy.*;

/**
 * Independent resources only. Callers retain their project, global and resource-state checks.
 * An absent registration, an empty project and a platform role never imply an ACL.
 */
@Service
@RequiredArgsConstructor
public class ResourceAccessService {
    private final JdbcTemplate db;
    private final PlatformAuthAuditService audit;

    public boolean canCreate(PlatformAuthenticatedSession session, String kind) {
        return permittedActions(session, kind).contains("WRITE");
    }

    public Set<String> registeredApplications(String kind) {
        return application(kind) ? registeredResourceIds(kind) : Set.of();
    }

    /** Internal ownership index for catalog filtering. User-visible results still require an access check. */
    public Set<String> registeredResourceIds(String kind) {
        if (!validKind(kind)) return Set.of();
        return Set.copyOf(db.queryForList("""
                select resource_id from control_resource_owner where resource_kind=? and retired_at is null
                """, String.class, kind));
    }

    public boolean isRegistered(String kind, String id) {
        return validKind(kind) && validId(id) && Integer.valueOf(1).equals(db.queryForObject("""
                select count(*) from control_resource_owner
                where resource_kind=? and resource_id=? and retired_at is null
                """, Integer.class, kind, id));
    }

    /** Invoked by the owning creation flow only, after the stable ID has been assigned. */
    @Transactional
    public void register(PlatformAuthenticatedSession session, String kind, String id) {
        if (!validKind(kind) || !validId(id)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "资源标识无效");
        if (!canCreate(session, kind)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "缺少创建资源的权限");
        // A concurrent account suspension must either see this asset or prevent registration.
        if (db.queryForList("select id from control_platform_user where id=? and status='ACTIVE' for update",
                Long.class, session.user().getId()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "负责人账号不可用");
        }
        try {
            db.update("""
                    insert into control_resource_owner(resource_kind,resource_id,owner_user_id)
                    values (?,?,?)
                    """, kind, id, session.user().getId());
        } catch (DuplicateKeyException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该资源标识已登记或已退役");
        }
        audit.record(session, "RESOURCE_REGISTERED", kind, id, Map.of("ownerUserId", session.user().getId()));
    }

    /** Enrol a newly generated private Q&A flow. Explicitly bind only its three direct edges. */
    @Transactional
    public void registerDerivedKnowledgeFlow(PlatformAuthenticatedSession session, String agentId, String workflowId,
                                             String baseId, String modelId) {
        if (!canCreate(session, "WORKFLOW") || !allows(session, "AGENT", agentId, "MANAGE")
                || !allows(session, "KNOWLEDGE", baseId, "MANAGE") || !allows(session, "MODEL", modelId, "MANAGE")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "快捷问答需要流程创建权限及相关资源的授权管理权限");
        }
        // A handover between the first policy check and writing these application grants must not
        // let the former owner expand access to an asset now managed by someone else.
        if (!admin(session)) {
            var locked = db.queryForList("""
                    select resource_id from control_resource_owner
                    where owner_user_id=? and retired_at is null and (
                        (resource_kind='AGENT' and resource_id=?)
                        or (resource_kind='KNOWLEDGE' and resource_id=?)
                        or (resource_kind='MODEL' and resource_id=?))
                    order by resource_kind,resource_id for update
                    """, String.class,session.user().getId(),agentId,baseId,modelId);
            if (locked.size() != 3) throw new ResponseStatusException(HttpStatus.CONFLICT,"关联资源负责人已变化");
        }
        register(session, "WORKFLOW", workflowId);
        grantDerivedUse(session, "AGENT", agentId, "WORKFLOW", workflowId);
        grantDerivedUse(session, "WORKFLOW", workflowId, "KNOWLEDGE", baseId);
        grantDerivedUse(session, "WORKFLOW", workflowId, "MODEL", modelId);
    }

    private void grantDerivedUse(PlatformAuthenticatedSession session, String appKind, String appId, String kind, String id) {
        int updated = db.update("""
                update control_resource_owner set revision=revision+1
                where resource_kind=? and resource_id=? and retired_at is null
                """, kind, id);
        if (updated != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "关联资源已变化");
        db.update("""
                insert into control_resource_grant
                (resource_kind,resource_id,subject_type,subject_id,action_code,granted_by)
                values (?,?,?,?,'USE',?)
                """, kind,id,appKind,appId,session.user().getId());
        audit.record(session, "RESOURCE_DERIVED_USE_GRANTED", kind, id, Map.of("appKind",appKind,"appId",appId));
    }

    /** The owning service calls this only after successful, authorized permanent deletion. */
    @Transactional
    public void unregister(String kind, String id) {
        if (!validKind(kind) || !validId(id)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "资源标识无效");
        int changed = db.update("""
                update control_resource_owner set retired_at=current_timestamp,revision=revision+1
                where resource_kind=? and resource_id=? and retired_at is null
                """, kind, id);
        if (changed == 0) return;
        db.update("delete from control_resource_grant where resource_kind=? and resource_id=?", kind, id);
        // A retired application also stops satisfying the registration join in allowsUse.
        audit.record(null, "RESOURCE_RETIRED", kind, id, Map.of());
    }

    public boolean allows(PlatformAuthenticatedSession session, String kind, String id, String action) {
        return action != null && actions(session, kind, id).contains(action);
    }

    /** Recheck a signed personal execution against live account, team and expiry facts. */
    public boolean allowsPersonalUse(long platformUserId, String kind, String id) {
        if (platformUserId <= 0 || !application(kind) || !validId(id)) return false;
        var allowed = new java.util.concurrent.atomic.AtomicBoolean();
        queryGrants(platformUserId, kind, id, false, System.currentTimeMillis(), row -> {
            if (id.equals(row.getString(1))
                    && (row.getLong(2) == platformUserId || "USE".equals(row.getString(3)))) allowed.set(true);
        });
        return allowed.get();
    }

    public Set<String> allowedIds(PlatformAuthenticatedSession session, String kind, String action) {
        if (action == null) return Set.of();
        return resolve(session, kind, null, false).entrySet().stream()
                .filter(e -> e.getValue().contains(action)).map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
    }

    public Set<String> actions(PlatformAuthenticatedSession session, String kind, String id) {
        if (!validId(id)) return Set.of();
        return resolve(session, kind, id, true).getOrDefault(id, Set.of());
    }

    public Map<String, Set<String>> actionsById(PlatformAuthenticatedSession session, String kind) {
        return resolve(session, kind, null, true);
    }

    /** Resolve the full scope before pagination, using current team membership and role ceilings. */
    private Map<String, Set<String>> resolve(PlatformAuthenticatedSession session, String kind, String id,
                                             boolean includeAdminManagement) {
        Set<String> ceiling = permittedActions(session, kind);
        if (ceiling.isEmpty()) return Map.of();
        long actor = session.user().getId();
        boolean administrator = includeAdminManagement && admin(session);
        Map<String, Set<String>> result = new HashMap<>();
        queryGrants(actor, kind, id, administrator, System.currentTimeMillis(), rs -> {
            String key = rs.getString(1);
            if (id != null && !id.equals(key)) return;
            boolean owner = actor == rs.getLong(2);
            String action = rs.getString(3);
            Set<String> granted = result.computeIfAbsent(key, ignored -> new HashSet<>());
            if (owner) granted.addAll(ceiling);
            if (administrator || (owner && ceiling.contains("WRITE"))) granted.add("MANAGE");
            if (action != null && ceiling.contains(action)) granted.add(action);
        });
        result.values().removeIf(Set::isEmpty);
        result.replaceAll((key, value) -> Set.copyOf(value));
        return Map.copyOf(result);
    }

    /** Inspection and the portal share live account, team, expiry and registration checks. */
    private void queryGrants(long actor, String kind, String id, boolean administrator, long now,
                             org.springframework.jdbc.core.RowCallbackHandler handler) {
        String sql = """
                select o.resource_id, o.owner_user_id, g.action_code, g.subject_type, g.subject_id, g.expires_at_ms
                from control_resource_owner o
                join control_platform_user u on u.id=? and u.status='ACTIVE'
                left join control_resource_grant g on g.resource_kind=o.resource_kind and g.resource_id=o.resource_id
                  and (g.expires_at_ms is null or g.expires_at_ms>?)
                  and ((g.subject_type='USER' and g.subject_id=?)
                    or (g.subject_type='TEAM' and g.subject_id in (
                        select concat('',t.team_id) from control_personnel_team t
                        join control_personnel_unit unit on unit.id=t.team_id and unit.kind='TEAM'
                        where t.user_id=?)))
                where o.resource_kind=? and o.retired_at is null
                  and (o.owner_user_id=? or g.action_code is not null or ?=1)
                """ + (id == null ? "" : " and o.resource_id=?");
        var args = new java.util.ArrayList<Object>(java.util.List.of(actor, now,
                Long.toString(actor), actor, kind, actor, administrator ? 1 : 0));
        if (id != null) args.add(id);
        db.query(sql, handler, args.toArray());
    }

    public record Dependency(String appKind, String appId, String kind, String id, int depth,
                             String expiresAt, boolean externalQuery) {}
    public record Inspection(boolean allowed, List<String> sources, List<Dependency> dependencies, boolean truncated) {}

    /** A grant is neither proof of a published binding nor permission to run as the user. */
    Inspection inspect(PlatformAuthenticatedSession actor, String kind, String id, long userId) {
        if (!application(kind) || userId <= 0 || !allows(actor, kind, id, "MANAGE")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "请先取得该应用的授权管理权限");
        }
        long now = System.currentTimeMillis();
        var sources = new java.util.LinkedHashSet<String>();
        queryGrants(userId, kind, id, false, now, rs -> {
            if (!id.equals(rs.getString(1))) return;
            if (userId == rs.getLong(2)) sources.add("应用负责人");
            if (!"USE".equals(rs.getString(3))) return;
            String source = "USER".equals(rs.getString(4)) ? "直接授予本人" : "团队 #" + rs.getString(5);
            long expires = rs.getLong(6);
            sources.add(rs.wasNull() ? source : source + "，到期时间 " + java.time.Instant.ofEpochMilli(expires));
        });
        var edges = new java.util.ArrayList<Dependency>();
        boolean truncated = collectDependencies(actor, kind, id, now, edges);
        return new Inspection(!sources.isEmpty(), List.copyOf(sources), List.copyOf(edges), truncated);
    }

    // After the root, only workflows can carry grants. Batch by level and stop at inaccessible boundaries.
    private boolean collectDependencies(PlatformAuthenticatedSession actor, String kind, String id, long now,
                                        List<Dependency> edges) {
        Set<String> current = Set.of(id);
        Set<String> visited = new HashSet<>();
        if ("WORKFLOW".equals(kind)) visited.add(id);
        var managed = actionsById(actor, "WORKFLOW");
        boolean incomplete = false;
        for (int depth = 1; !current.isEmpty() && depth <= 8; depth++) {
            String appKind = depth == 1 ? kind : "WORKFLOW";
            int level = depth;
            var args = new java.util.ArrayList<Object>(List.of(now, now, appKind));
            args.addAll(current);
            String sql = """
                    select g.subject_id,g.resource_kind,g.resource_id,g.expires_at_ms,x.action_code
                    from control_resource_grant g
                    join control_resource_owner a on a.resource_kind=g.subject_type and a.resource_id=g.subject_id
                    join control_resource_owner t on t.resource_kind=g.resource_kind and t.resource_id=g.resource_id
                    left join control_resource_grant x on x.resource_kind=g.resource_kind and x.resource_id=g.resource_id
                      and x.subject_type=g.subject_type and x.subject_id=g.subject_id and x.action_code='EXTERNAL_QUERY'
                      and (x.expires_at_ms is null or x.expires_at_ms>?)
                    where a.retired_at is null and t.retired_at is null and g.action_code='USE'
                      and (g.expires_at_ms is null or g.expires_at_ms>?) and g.subject_type=?
                      and g.subject_id in (%s)
                    order by g.subject_id,g.resource_kind,g.resource_id limit 201
                    """.formatted(String.join(",", java.util.Collections.nCopies(current.size(), "?")));
            var rows = db.query(sql, (rs,n) -> {
                long expiry = rs.getLong(4);
                String ends = rs.wasNull() ? null : java.time.Instant.ofEpochMilli(expiry).toString();
                String target = rs.getString(2);
                boolean external = "WORKFLOW".equals(appKind) && "KNOWLEDGE".equals(target) && rs.getString(5) != null;
                return new Dependency(appKind, rs.getString(1), target, rs.getString(3), level, ends, external);
            }, args.toArray());
            Set<String> next = new HashSet<>();
            for (Dependency edge : rows) {
                if (edges.size() == 200) return true;
                if (!validDependency(appKind, edge.appId(), edge.kind(), edge.id())) continue;
                edges.add(edge);
                if (!"WORKFLOW".equals(edge.kind()) || !visited.add(edge.id())) continue;
                if (managed.getOrDefault(edge.id(), Set.of()).contains("MANAGE")) next.add(edge.id());
                else incomplete = true;
            }
            current = next;
        }
        return incomplete || !current.isEmpty();
    }

    public Set<String> allowedDependencyIds(String appKind, String appId, String kind) {
        if (!application(appKind) || !validId(appId) || !validKind(kind) || "AGENT".equals(kind)) return Set.of();
        List<String> ids = db.queryForList("""
                select g.resource_id from control_resource_grant g
                join control_resource_owner app on app.resource_kind=g.subject_type and app.resource_id=g.subject_id
                join control_resource_owner target on target.resource_kind=g.resource_kind and target.resource_id=g.resource_id
                where app.retired_at is null and target.retired_at is null
                  and g.subject_type=? and g.subject_id=? and g.resource_kind=?
                  and g.action_code='USE' and (g.expires_at_ms is null or g.expires_at_ms>?)
                """, String.class, appKind, appId, kind, System.currentTimeMillis());
        return ids.stream().filter(id -> validDependency(appKind, appId, kind, id)).collect(Collectors.toUnmodifiableSet());
    }

    /** Application use never inherits a human's grants or the caller's project permissions. */
    public boolean allowsUse(String appKind, String appId, String resourceKind, String resourceId) {
        return allowsApplicationAction(appKind, appId, resourceKind, resourceId, "USE");
    }

    boolean allowsExternalQuery(String workflowId, String baseId) {
        return allowsApplicationAction("WORKFLOW", workflowId, "KNOWLEDGE", baseId, "EXTERNAL_QUERY");
    }

    private boolean allowsApplicationAction(String appKind, String appId, String resourceKind, String resourceId, String action) {
        if (!validDependency(appKind, appId, resourceKind, resourceId)) return false;
        return Integer.valueOf(1).equals(db.queryForObject("""
                select count(*) from control_resource_grant g
                join control_resource_owner app on app.resource_kind=g.subject_type and app.resource_id=g.subject_id
                join control_resource_owner target on target.resource_kind=g.resource_kind and target.resource_id=g.resource_id
                where app.retired_at is null and target.retired_at is null
                  and g.subject_type=? and g.subject_id=? and g.resource_kind=? and g.resource_id=?
                  and g.action_code=? and (g.expires_at_ms is null or g.expires_at_ms>?)
                """, Integer.class, appKind, appId, resourceKind, resourceId, action, System.currentTimeMillis()));
    }
}

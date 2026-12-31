package com.enterprise.ai.control.identity;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.*;

import static com.enterprise.ai.control.identity.ResourceAccessPolicy.*;

/** Registration belongs to the owning service. Only a platform administrator can hand over ownership. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/platform/resource-access")
public class ResourceAccessController {
    private final PlatformRequestAuthorization authorization;
    private final ResourceAccessService access;
    private final PlatformAuthorizationService roles;
    private final JdbcTemplate db;
    private final PlatformAuthAuditService audit;

    public record Resource(String id, String title) {}
    public record Candidate(String subjectType, Object subjectId, String subjectName) {}
    public record Grant(String subjectType, Object subjectId, String subjectName, List<String> actions, String expiresAt) {}
    public record Change(long revision, List<Grant> grants) {}
    public record View(String kind, String id, long revision, long ownerUserId, String ownerName,
                       List<Grant> grants, List<String> availableActions, boolean canTransfer) {}
    public record Transfer(long revision, long ownerUserId, long nextOwnerUserId, String reason) {}
    public record AffectedResource(String kind, String id, String title) {}
    public record Impacts(List<AffectedResource> resources, boolean truncated) {}
    private record Target(String kind, String id, long revision, long owner, String name) {}
    private record Subject(String type, String id) {
        Object externalId() { return application(type) ? id : Long.valueOf(id); }
    }
    private record Right(Subject subject, String action, Long expiresAtMs) {}
    private record GrantChange(List<Grant> grants, Set<Right> removed, Set<Right> added) {}

    private static final Map<String, String> TITLES = Map.of("AGENT", "智能体", "WORKFLOW", "工作流",
            "KNOWLEDGE", "知识库", "MODEL", "模型", "PROMPT", "提示词", "SKILL", "Skill");

    @GetMapping
    public List<Resource> resources(HttpServletRequest request, @RequestParam String kind) {
        PlatformAuthenticatedSession actor = authorization.requireAuthenticated(request);
        if (!validKind(kind)) throw bad("资源类型无效");
        return access.actionsById(actor, kind).entrySet().stream().filter(e -> e.getValue().contains("MANAGE"))
                .map(Map.Entry::getKey).sorted().map(id -> new Resource(id, title(kind, id))).toList();
    }

    @GetMapping("/impacts")
    @Transactional(readOnly = true)
    public Impacts impacts(HttpServletRequest request, @RequestParam String subjectType, @RequestParam long subjectId) {
        var actor = authorization.requireInteractive(request);
        if (!admin(actor) || db.queryForList("select id from control_platform_user where id=? and status='ACTIVE'",
                Long.class,actor.user().getId()).isEmpty() || roles.currentPermissionGrants(actor.user().getId()).stream()
                .noneMatch(g -> g.grantsGlobal(PlatformPermissions.PLATFORM_ADMIN))) throw denied();
        if (subjectId <= 0 || !("USER".equals(subjectType) || "TEAM".equals(subjectType))) {
            throw bad("请指定负责人或团队");
        }
        boolean person = "USER".equals(subjectType);
        String scope = person ? "o.owner_user_id=?" : """
                exists (select 1 from control_resource_grant g
                        where g.resource_kind=o.resource_kind and g.resource_id=o.resource_id
                        and g.subject_type='TEAM' and g.subject_id=?)
                """;
        var impacted = db.query("""
                select o.resource_kind,o.resource_id from control_resource_owner o
                where o.retired_at is null and
                """ + scope + " order by o.resource_kind,o.resource_id limit 101",
                (rs,n) -> new AffectedResource(rs.getString(1),rs.getString(2),title(rs.getString(1),rs.getString(2))),
                person ? subjectId : Long.toString(subjectId));
        return new Impacts(impacted.stream().limit(100).toList(), impacted.size() > 100);
    }

    @PostMapping("/{kind}/{id}/transfer")
    @Transactional
    public View transfer(HttpServletRequest request, @PathVariable String kind, @PathVariable String id,
                         @RequestBody Transfer command) {
        var actor = authorization.requireInteractive(request);
        if (!admin(actor)) throw denied();
        if (command == null || command.ownerUserId() <= 0 || command.nextOwnerUserId() <= 0
                || command.nextOwnerUserId() == command.ownerUserId()
                || command.reason() == null || command.reason().isBlank() || command.reason().strip().length() > 200) {
            throw bad("请指定不同的接任人，并填写不超过 200 字的交接原因");
        }
        long next = command.nextOwnerUserId();
        if (actor.user().getId() == next) throw denied();
        // Serialize against suspension/identity archival. Recheck roles after acquiring the user locks.
        var active = db.queryForList("""
                select id from control_platform_user where id in (?,?) and status='ACTIVE' order by id for update
                """, Long.class, actor.user().getId(), next);
        if (!active.contains(actor.user().getId()) || roles.currentPermissionGrants(actor.user().getId()).stream()
                .noneMatch(g -> g.grantsGlobal(PlatformPermissions.PLATFORM_ADMIN))) throw denied();
        if (!active.contains(next)) throw bad("接任人账号不可用");
        Target target = managed(actor, kind, id, true);
        if (command.ownerUserId() != target.owner() || command.revision() != target.revision()) throw changed();
        Set<String> eligible = roleActions(kind, roles.currentPermissionGrants(next));
        if (!eligible.containsAll(List.of("READ", "WRITE"))) {
            throw bad("接任人需要该类独立资源的查看和编辑权限");
        }
        var replaced = currentGrants(target).stream().filter(g -> "USER".equals(g.subjectType())
                && Long.valueOf(next).equals(g.subjectId())).toList();
        if (db.update("""
                update control_resource_owner set owner_user_id=?,revision=revision+1
                where resource_kind=? and resource_id=? and owner_user_id=? and revision=? and retired_at is null
                """, next, kind, id, target.owner(), target.revision()) != 1) throw changed();
        // Do not reassign any invocation, receipt, team, application grant or business identity.
        db.update("""
                delete from control_resource_grant
                where resource_kind=? and resource_id=? and subject_type='USER' and subject_id=?
                """,kind,id,Long.toString(next));
        audit.record(actor,"RESOURCE_OWNER_TRANSFERRED",kind,id,Map.of(
                "previousOwnerUserId",target.owner(),"ownerUserId",next,"revision",target.revision()+1,
                "reason",command.reason().strip(),"replacedGrants",replaced,
                "roleActions",eligible.stream().sorted().toList()));
        Target updated = managed(actor,kind,id,false);
        return view(actor,updated,currentGrants(updated));
    }

    @GetMapping("/{kind}/{id}")
    @Transactional(readOnly = true)
    public View get(HttpServletRequest request, @PathVariable String kind, @PathVariable String id) {
        var actor = authorization.requireAuthenticated(request);
        Target target = managed(actor, kind, id, false);
        return view(actor, target, currentGrants(target));
    }

    @GetMapping("/{kind}/{id}/candidates")
    public List<Candidate> candidates(HttpServletRequest request, @PathVariable String kind, @PathVariable String id,
                                      @RequestParam(defaultValue = "") String q) {
        var actor = authorization.requireAuthenticated(request);
        Target target = managed(actor, kind, id, false);
        if (q.length() > 128) throw bad("搜索条件过长");
        String query = q.strip().toLowerCase(Locale.ROOT);
        var candidates = new ArrayList<Candidate>();
        candidates.addAll(db.query("""
                select id,coalesce(nullif(display_name,''),username) from control_platform_user
                where status='ACTIVE' and id<>? and (locate(?,lower(display_name))>0
                    or locate(?,lower(username))>0 or concat('',id)=?)
                order by id limit 50
                """, (rs,n) -> new Candidate("USER",rs.getLong(1),rs.getString(2)),
                target.owner(), query,query,query));
        candidates.addAll(db.query("""
                select id,name from control_personnel_unit
                where kind='TEAM' and (locate(?,lower(name))>0 or concat('',id)=?) order by id limit 50
                """, (rs,n) -> new Candidate("TEAM",rs.getLong(1),rs.getString(2)),query,query));
        if (!"AGENT".equals(kind)) {
            for (String appKind : List.of("AGENT", "WORKFLOW")) {
                readableApplications(actor, appKind).stream()
                        .filter(appId -> validDependency(appKind, appId, kind, id))
                        .filter(appId -> title(appKind, appId).toLowerCase(Locale.ROOT).contains(query))
                        .sorted().limit(50).forEach(appId ->
                                candidates.add(new Candidate(appKind, appId, title(appKind, appId))));
            }
        }
        return candidates;
    }

    @GetMapping("/{kind}/{id}/inspection")
    @Transactional(readOnly = true)
    public ResourceAccessService.Inspection inspect(HttpServletRequest request, @PathVariable String kind,
                                                    @PathVariable String id, @RequestParam long userId) {
        return access.inspect(authorization.requireAuthenticated(request), kind, id, userId);
    }

    @PostMapping("/{kind}/{id}/preview")
    @Transactional(readOnly = true)
    public View preview(HttpServletRequest request, @PathVariable String kind, @PathVariable String id,
                        @RequestBody Change change) {
        var actor = authorization.requireAuthenticated(request);
        Target target = managed(actor, kind, id, false);
        return view(actor, target, validate(actor, target, change, false).grants());
    }

    @PutMapping("/{kind}/{id}")
    @Transactional
    public View replace(HttpServletRequest request, @PathVariable String kind, @PathVariable String id,
                        @RequestBody Change change) {
        var actor = authorization.requireAuthenticated(request);
        Target target = managed(actor, kind, id, true);
        GrantChange changes = validate(actor, target, change, true);
        int updated = db.update("""
                update control_resource_owner set revision=revision+1
                where resource_kind=? and resource_id=? and revision=? and retired_at is null
                """,kind,id,target.revision());
        if (updated != 1) throw changed();
        // Preserve the original grantor and timestamp of every untouched action, including inherited ones.
        if (!changes.removed().isEmpty()) {
            db.batchUpdate("""
                    delete from control_resource_grant where resource_kind=? and resource_id=?
                    and subject_type=? and subject_id=? and action_code=?
                    """, changes.removed().stream().map(r -> new Object[]{
                    kind,id,r.subject().type(),r.subject().id(),r.action()}).toList());
        }
        if (!changes.added().isEmpty()) {
            db.batchUpdate("""
                    insert into control_resource_grant
                    (resource_kind,resource_id,subject_type,subject_id,action_code,expires_at_ms,granted_by)
                    values (?,?,?,?,?,?,?)
                    """, changes.added().stream().map(r -> new Object[]{
                    kind,id,r.subject().type(),r.subject().id(),r.action(),r.expiresAtMs(),actor.user().getId()}).toList());
        }
        List<Grant> grants = changes.grants();
        long revision = target.revision() + 1;
        audit.record(actor, "RESOURCE_ACCESS_UPDATED", kind, id, Map.of("revision", revision,
                "subjects",grants.stream().map(g -> List.of(g.subjectType(), g.subjectId(), g.actions(),
                        Objects.toString(g.expiresAt(), ""))).toList()));
        return view(actor, new Target(kind,id,revision,target.owner(),target.name()), grants);
    }

    private Target managed(PlatformAuthenticatedSession actor, String kind, String id, boolean lock) {
        if (!access.allows(actor, kind, id, "MANAGE")) throw denied();
        var rows = db.query("""
                select o.revision,o.owner_user_id,coalesce(nullif(u.display_name,''),u.username)
                from control_resource_owner o left join control_platform_user u on u.id=o.owner_user_id
                where o.resource_kind=? and o.resource_id=? and o.retired_at is null
                """ + (lock ? " for update" : ""),
                (rs,n) -> new Target(kind,id,rs.getLong(1),rs.getLong(2),rs.getString(3)),kind,id);
        if (rows.size() != 1 || !admin(actor) && rows.get(0).owner() != actor.user().getId()) throw denied();
        return rows.get(0);
    }

    private static View view(PlatformAuthenticatedSession actor, Target t, List<Grant> grants) {
        return new View(t.kind(),t.id(),t.revision(),t.owner(),t.name(),grants,
                permittedActions(actor,t.kind()).stream().sorted().toList(),admin(actor));
    }

    private Set<Right> currentRights(Target t, boolean lock) {
        var rights = db.query("""
                select subject_type,subject_id,action_code,expires_at_ms from control_resource_grant
                where resource_kind=? and resource_id=? order by subject_type,subject_id,action_code
                """ + (lock ? " for update" : ""), (rs,n) ->
                new Right(new Subject(rs.getString(1),rs.getString(2)),rs.getString(3),rs.getObject(4,Long.class)),
                t.kind(),t.id());
        return new LinkedHashSet<>(rights);
    }

    private List<Grant> currentGrants(Target t) {
        Map<Subject,List<String>> actions = new LinkedHashMap<>();
        Map<Subject,String> expiries = new HashMap<>();
        for (Right right : currentRights(t,false)) {
            actions.computeIfAbsent(right.subject(), ignored -> new ArrayList<>()).add(right.action());
            if (right.expiresAtMs() != null) {
                expiries.put(right.subject(), Instant.ofEpochMilli(right.expiresAtMs()).toString());
            }
        }
        var names = names(actions.keySet(), false);
        return actions.entrySet().stream().map(e -> {
            Subject s = e.getKey();
            String name = application(s.type()) ? title(s.type(),s.id()) : names.getOrDefault(s,"已停用 #" + s.id());
            return new Grant(s.type(),s.externalId(),name,e.getValue(),expiries.get(s));
        }).toList();
    }

    private GrantChange validate(PlatformAuthenticatedSession actor, Target target, Change change, boolean lock) {
        if (change == null || change.revision() != target.revision()) throw changed();
        if (change.grants() == null || change.grants().size() > 200) throw bad("请提交完整授权列表，最多 200 个对象");
        Set<String> available = permittedActions(actor,target.kind());
        Map<Subject,Grant> grants = new LinkedHashMap<>();
        Map<String,Set<String>> apps = new HashMap<>();
        Set<Right> removed = currentRights(target,lock);
        Set<Right> added = new LinkedHashSet<>();
        Set<Subject> recipients = new HashSet<>();
        for (Grant grant : change.grants()) {
            if (grant == null || grant.subjectId() == null || grant.subjectType() == null
                    || grant.actions() == null || grant.actions().isEmpty()
                    || grant.actions().stream().anyMatch(Objects::isNull)
                    || new HashSet<>(grant.actions()).size() != grant.actions().size()) throw bad("请提供有效且不重复的授权动作");
            Subject subject = new Subject(grant.subjectType(),grant.subjectId().toString());
            if (grants.putIfAbsent(subject, grant) != null) throw bad("请合并同一对象的授权");
            if (application(subject.type())) {
                boolean knowledgeFlow = "WORKFLOW".equals(subject.type()) && "KNOWLEDGE".equals(target.kind());
                if (!(grant.subjectId() instanceof String) || !grant.actions().contains("USE")
                        || !grant.actions().stream().allMatch(a -> "USE".equals(a) || knowledgeFlow && "EXTERNAL_QUERY".equals(a))
                        || !validDependency(subject.type(),subject.id(),target.kind(),target.id())) {
                    throw bad("只能向可查看的其他已登记应用授予使用权限");
                }
            } else {
                if (grant.actions().contains("EXTERNAL_QUERY")) throw bad("外发查询授权仅面向工作流");
                if (!("USER".equals(subject.type()) || "TEAM".equals(subject.type()))
                        || !(grant.subjectId() instanceof Integer || grant.subjectId() instanceof Long)
                        || ((Number) grant.subjectId()).longValue() <= 0) throw bad("人员或团队标识无效");
                if ("USER".equals(subject.type()) && Long.toString(target.owner()).equals(subject.id())) {
                    throw bad("负责人无需重复授权");
                }
                if (!grant.actions().contains("READ") && !grant.actions().equals(List.of("USE"))) {
                    throw bad("协作权限需同时授予查看权限");
                }
            }
            Long expiry = expiry(grant.expiresAt());
            for (String action : grant.actions()) {
                // Only the exact stored subject, action and deadline can survive without a fresh grant.
                var right = new Right(subject, action, expiry);
                if (removed.remove(right)) continue;
                if (!available.contains(action)) throw bad("授权动作无效或超出当前权限");
                if (expiry != null && expiry <= System.currentTimeMillis()) throw bad("授权到期时间必须晚于当前时间");
                added.add(right);
                recipients.add(subject);
            }
            if (recipients.contains(subject) && application(subject.type())
                    && !apps.computeIfAbsent(subject.type(),type -> readableApplications(actor,type)).contains(subject.id())) {
                throw bad("只能向可查看的其他已登记应用授予使用权限");
            }
        }
        var names = names(grants.keySet(), lock);
        var normalized = grants.entrySet().stream().map(e -> {
            Subject s = e.getKey();
            Grant grant = e.getValue();
            String name = application(s.type()) ? title(s.type(),s.id()) : names.get(s);
            if (name == null && recipients.contains(s)) throw bad("人员已停用或授权对象不存在");
            if (name == null) name = "已停用 #" + s.id();
            return new Grant(s.type(),s.externalId(),name,grant.actions().stream().distinct().sorted().toList(),
                    grant.expiresAt() == null ? null : Instant.ofEpochMilli(expiry(grant.expiresAt())).toString());
        }).toList();
        return new GrantChange(normalized, removed, added);
    }

    private Map<Subject,String> names(Set<Subject> subjects, boolean lock) {
        Map<Subject,String> names = new HashMap<>();
        for (String type : List.of("USER","TEAM")) {
            List<Long> ids = subjects.stream().filter(s -> s.type().equals(type)).map(s -> Long.valueOf(s.id())).toList();
            if (ids.isEmpty()) continue;
            String lookup = "USER".equals(type)
                    ? "select id,coalesce(nullif(display_name,''),username) from control_platform_user where status='ACTIVE'"
                    : "select id,name from control_personnel_unit where kind='TEAM'";
            db.query(lookup + " and id in (" + String.join(",",Collections.nCopies(ids.size(),"?")) + ")"
                            + (lock ? " order by id for update" : ""),
                    rs -> { names.put(new Subject(type,rs.getString(1)),rs.getString(2)); }, ids.toArray());
        }
        return names;
    }

    private Set<String> readableApplications(PlatformAuthenticatedSession actor, String kind) {
        if (admin(actor)) {
            return Set.copyOf(db.queryForList("""
                    select resource_id from control_resource_owner where resource_kind=? and retired_at is null
                    """,String.class,kind));
        }
        return access.allowedIds(actor,kind,"READ");
    }

    private static String title(String kind, String id) {
        return TITLES.get(kind) + " #" + id;
    }

    private static Long expiry(String input) {
        if (input == null) return null;
        try {
            return Instant.parse(input).toEpochMilli();
        } catch (DateTimeException | ArithmeticException invalid) {
            throw bad("请提供带时区的有效到期时间");
        }
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT,"授权已变化，请刷新后重新确认");
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN,"无权管理该资源授权");
    }
}

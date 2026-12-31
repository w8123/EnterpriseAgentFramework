package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;

import static com.enterprise.ai.control.identity.PersonnelDirectory.*;
import static com.enterprise.ai.control.identity.ProjectAccessService.*;

@RestController
@RequestMapping("/api/platform/project-members")
@RequiredArgsConstructor
public class ProjectMembersController {
    private final PlatformRequestAuthorization auth;
    private final PlatformAuthAuditService audit;
    private final PersonnelDirectory directory;
    private final ProjectAccessService access;
    private final JdbcTemplate db;
    private final CapabilityProjectOnboardingClient projects;
    private final PlatformProjectDirectory catalog;

    record Project(String code, String name) {}
    record Role(String code, String name) {}
    record Grant(String roleCode, String roleName, String source, boolean editable, LocalDateTime expiresAt) {}
    record Member(long userId, List<Grant> grants, boolean suspended) {}
    record Detail(boolean platformAdmin, String revision, List<Person> people, List<Unit> units, List<Role> roles,
                  List<Rule> rules, List<Member> members) {}
    record Change(String projectCode, String revision, String reason, String action, Long userId,
                  String roleCode, LocalDateTime expiresAt, Rule rule) {}

    @GetMapping
    public List<Project> list(HttpServletRequest request) {
        var actor = auth.requirePermission(request,PlatformPermissions.PROJECT_MEMBER_MANAGE);
        var result = new ArrayList<Project>();
        for (int offset = 0; ; offset += 100) {
            var page = catalog.listProjects(actor,offset,100);
            if (!page.getStatusCode().is2xxSuccessful() || !(page.getBody() instanceof Map<?,?> body)
                    || !(body.get("projects") instanceof List<?> rows)) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"项目目录暂不可用");
            }
            for (var item : rows) {
                if (item instanceof Map<?,?> row && row.get("projectCode") instanceof String code
                        && actor.hasResourcePermission(PlatformPermissions.PROJECT_MEMBER_MANAGE,"PROJECT",null,code)) {
                    result.add(new Project(code,Objects.toString(row.get("name"),code)));
                }
            }
            if (!Boolean.TRUE.equals(body.get("hasMore")) || rows.isEmpty()) return result;
        }
    }

    private PlatformAuthenticatedSession requireProject(HttpServletRequest request, String code) {
        if ("*".equals(required(code,96))) throw bad("请指定单个项目");
        var actor = auth.requireResourcePermission(request,PlatformPermissions.PROJECT_MEMBER_MANAGE,"PROJECT",null,code);
        var project = projects.getProjectByCode(code);
        if (project == null || !code.equals(project.get("projectCode"))) throw bad("项目编码无效");
        return actor;
    }

    @GetMapping("/detail")
    @Transactional(readOnly=true)
    public Detail detail(HttpServletRequest request, @RequestParam String projectCode) {
        boolean admin = requireProject(request,projectCode).hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN);
        String revision = directory.revision();
        var people = directory.people();
        var units = directory.units();
        var roles = db.query("select role_code,role_name from control_platform_role where status='ACTIVE' and role_kind='SYSTEM' order by id",
                (rs,n) -> new Role(rs.getString(1),rs.getString(2))).stream()
                .filter(role -> allowed(admin,role.code()))
                .sorted(Comparator.comparingInt(role -> List.of("PROJECT_VIEWER","PROJECT_EDITOR","DEVELOPER","MANAGER","PROJECT_ADMIN").indexOf(role.code())))
                .toList();
        var suspended = new HashSet<>(db.queryForList(
                "select user_id from control_project_suspension where project_code=?",Long.class,projectCode));
        var members = new LinkedHashMap<Long,List<Grant>>();
        db.query("""
                select g.user_id,r.role_code,r.role_name,e.expires_at from control_platform_user_role g
                join control_platform_role r on g.role_id=r.id
                left join control_project_grant_expiry e on g.id=e.grant_id
                where g.scope_type='PROJECT' and g.scope_value=? and r.status='ACTIVE'
                and (e.expires_at is null or e.expires_at>current_timestamp) order by g.id
                """, rs -> {
            String code = rs.getString(2);
            members.computeIfAbsent(rs.getLong(1),k -> new ArrayList<>()).add(
                    new Grant(code,rs.getString(3),"DIRECT",allowed(admin,code),rs.getObject(4,LocalDateTime.class)));
        },projectCode);
        var parents = new HashMap<Long,Long>();
        units.forEach(unit -> parents.put(unit.id(),unit.parentId()));
        List<Rule> rules = new ArrayList<>();
        var now = LocalDateTime.now();
        for (var scoped : access.rules(projectCode)) {
            var rule = scoped.rule();
            rules.add(rule);
            for (var person : people) {
                if (!rule.matches(person,parents)) continue;
                rule.matchedIds().add(person.id());
                if (rule.live(now)) members.computeIfAbsent(person.id(),k -> new ArrayList<>()).add(
                        new Grant(rule.roleCode(),scoped.roleName(),rule.name(),false,rule.expiresAt()));
            }
        }
        suspended.forEach(id -> members.putIfAbsent(id,List.of()));
        return new Detail(admin,revision,people,units,roles,rules,members.entrySet().stream()
                .map(e -> new Member(e.getKey(),e.getValue(),suspended.contains(e.getKey()))).toList());
    }

    static boolean allowed(boolean admin, String role) {
        return role != null && (DELEGABLE.contains(role)
                || admin && Set.of("PROJECT_ADMIN", "DEVELOPER", "MANAGER").contains(role));
    }

    private long roleId(boolean admin, String code) {
        if (!allowed(admin,code)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"不可委派该角色");
        var rows = db.queryForList("select id from control_platform_role where role_code=? and role_kind='SYSTEM' and status='ACTIVE'",
                Long.class,code);
        if (rows.size()!=1) throw bad("项目角色不可用");
        return rows.get(0);
    }

    @PostMapping("/change")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void change(HttpServletRequest request, @RequestBody Change command) {
        String project = command.projectCode();
        var actor = requireProject(request,project);
        boolean admin = actor.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN);
        String reason = required(command.reason(),256);
        String action = required(command.action(),16);
        directory.lock(command.revision());
        var changes = new LinkedHashMap<String,Object>();
        changes.put("reason",reason);
        changes.put("action",action);
        if ("RULE".equals(action)) {
            saveRule(project,command.rule(),changes);
        } else {
            Long user = command.userId();
            if (user == null || !admin && user.equals(actor.user().getId())) throw bad("不可管理自身或未指定人员");
            var states = db.queryForList("select status from control_platform_user where id=? for update",String.class,user);
            if (states.isEmpty() || ("ADD".equals(action) && !"ACTIVE".equals(states.get(0)))) throw bad("人员不存在或已停用");
            changes.put("userId",user);
            if (!admin && db.queryForObject("""
                    select count(*) from control_platform_user_role g join control_platform_role r on g.role_id=r.id
                    left join control_project_grant_expiry e on e.grant_id=g.id
                    where g.user_id=? and g.scope_type='PROJECT' and g.scope_value=? and r.role_code='PROJECT_ADMIN'
                    and r.status='ACTIVE' and (e.expires_at is null or e.expires_at>current_timestamp)
                    """,Integer.class,user,project)>0) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"不能变更项目管理员");
            if ("SUSPEND".equals(action) || "RESUME".equals(action)) {
                boolean suspend = "SUSPEND".equals(action);
                if (suspend) db.update("insert into control_project_suspension(user_id,project_code) values(?,?)",user,project);
                else db.update("delete from control_project_suspension where user_id=? and project_code=?",user,project);
            } else {
                long role = roleId(admin,command.roleCode());
                changes.put("roleCode",command.roleCode());
                var ids = db.queryForList("""
                        select id from control_platform_user_role where user_id=? and scope_type='PROJECT'
                        and scope_value=? and role_id=? for update
                        """,Long.class,user,project,role);
                if ("ADD".equals(action)) {
                    future(command.expiresAt());
                    if (!ids.isEmpty()) {
                        int expired = db.update("delete from control_project_grant_expiry where grant_id=? and expires_at<=current_timestamp",ids.get(0));
                        if (expired==0) throw bad("该人员已有此直接授权");
                    } else {
                        db.update("insert into control_platform_user_role(user_id,role_id,scope_type,scope_value) values(?,?,'PROJECT',?)",
                                user,role,project);
                    }
                    if (command.expiresAt()!=null) db.update("""
                            insert into control_project_grant_expiry(grant_id,expires_at)
                            select id,? from control_platform_user_role where user_id=? and role_id=? and scope_type='PROJECT' and scope_value=?
                            """,command.expiresAt(),user,role,project);
                    changes.put("expiresAt",command.expiresAt());
                } else if ("REMOVE".equals(action) && ids.size()==1) {
                    db.update("delete from control_project_grant_expiry where grant_id=?",ids.get(0));
                    db.update("delete from control_platform_user_role where id=?",ids.get(0));
                } else throw bad("授权不存在或操作无效");
            }
        }
        audit.record(actor,"PROJECT_MEMBERS_"+action,"PROJECT",project,changes);
    }

    private void saveRule(String project, Rule rule, Map<String,Object> changes) {
        if (rule==null || rule.orgId()==null && rule.positionId()==null && rule.teamId()==null) throw bad("至少选择一个条件");
        String name = required(rule.name(),96);
        if ("DIRECT".equalsIgnoreCase(name)) throw bad("规则名称不可使用保留字");
        var units = directory.units();
        if (rule.orgId()!=null) requireUnit(units,rule.orgId(),"ORG");
        if (rule.positionId()!=null) requireUnit(units,rule.positionId(),"POSITION");
        if (rule.teamId()!=null) requireUnit(units,rule.teamId(),"TEAM");
        if (rule.enabled()) future(rule.expiresAt());
        long role = roleId(false,rule.roleCode());
        if (rule.id()==null) {
            db.update("""
                    insert into control_project_access_rule(project_code,name,org_id,position_id,team_id,include_children,role_id,expires_at,enabled)
                    values(?,?,?,?,?,?,?,?,?)
                    """,project,name,rule.orgId(),rule.positionId(),rule.teamId(),rule.includeChildren(),role,rule.expiresAt(),rule.enabled());
        } else {
            var old = access.rules(project).stream().filter(r -> r.rule().id().equals(rule.id())).findFirst()
                    .orElseThrow(() -> bad("当前项目中无此规则"));
            changes.put("before",old.rule());
            db.update("""
                    update control_project_access_rule set name=?,org_id=?,position_id=?,team_id=?,include_children=?,role_id=?,expires_at=?,enabled=?
                    where project_code=? and id=?
                    """,name,rule.orgId(),rule.positionId(),rule.teamId(),rule.includeChildren(),role,rule.expiresAt(),rule.enabled(),project,rule.id());
        }
        changes.put("after",new Rule(rule.id(),name,rule.orgId(),rule.positionId(),rule.teamId(),rule.includeChildren(),
                rule.roleCode(),rule.expiresAt(),rule.enabled(),List.of()));
    }

    private static void future(LocalDateTime value) {
        if (value!=null && !value.isAfter(LocalDateTime.now())) throw bad("到期时间必须晚于当前时间");
    }
}

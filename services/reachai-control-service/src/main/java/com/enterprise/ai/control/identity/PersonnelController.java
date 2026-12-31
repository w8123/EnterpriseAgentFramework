package com.enterprise.ai.control.identity;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;

import static com.enterprise.ai.control.identity.PersonnelDirectory.*;
import static com.enterprise.ai.control.identity.PersonnelImportService.*;

@RestController
@RequestMapping("/api/platform/personnel")
@RequiredArgsConstructor
public class PersonnelController {
    private final PersonnelDirectory directory;
    private final PersonnelImportService importer;
    private final PlatformRequestAuthorization auth;
    private final PlatformAuthorizationService authorization;
    private final PlatformAccountRoleController accounts;
    private final PlatformAuthAuditService audit;
    private final PlatformUserMapper users;
    private final PasswordEncoder encoder;
    private final ProjectAccessService access;
    private final JdbcTemplate db;

    private PlatformAuthenticatedSession admin(HttpServletRequest request) {
        return auth.requireGlobalPermission(request,PlatformPermissions.PLATFORM_ADMIN);
    }

    record Directory(String revision, List<Unit> units, List<Person> people, List<Profile> profiles,
                     List<Identity> identities, List<Long> connected) {}
    record UnitChange(String revision, Unit unit, boolean remove) {}
    record Assignment(String revision, String employeeNo, List<Appointment> appointments, List<Long> teamIds) {}
    record SignIn(String revision, String username, String password, String loginProvider, String loginSubject) {}
    record BoundAccount(String projectCode, String externalUserId) {}
    record Association(String revision, long businessId, long previousUserId, String reason, List<BoundAccount> accounts) {}
    record Disassociation(String revision, String reason, List<BoundAccount> accounts) {}
    record Effective(String role, String scope, String project, List<String> permissions) {}
    record Derived(String project, String rule, String role) {}

    @GetMapping
    @Transactional(readOnly=true)
    public Directory list(HttpServletRequest request) {
        admin(request);
        return new Directory(directory.revision(),directory.units(),directory.people(),directory.profiles(),directory.identities(),
                db.queryForList("select distinct user_id from control_platform_ai_connection where status='ACTIVE' and expires_at>current_timestamp",Long.class));
    }

    @PostMapping("/units")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void unit(HttpServletRequest request, @RequestBody UnitChange change) {
        var actor = admin(request);
        directory.lock(change.revision());
        Unit unit = change.unit();
        if (unit==null || change.remove() && unit.id()==null) throw bad("请选择目录项");
        var before = unit.id()==null ? null : requireUnit(directory.units(),unit.id(),unit.kind());
        if (change.remove()) directory.removeUnit(unit.id());
        else directory.saveUnit(unit);
        audit.record(actor,change.remove() ? "PERSONNEL_UNIT_REMOVED" : "PERSONNEL_UNIT_SAVED",unit.kind(),
                Objects.toString(unit.id(),unit.name()),Map.of("before",Objects.toString(before,""),"after",change.remove() ? "" : unit));
    }

    private List<Derived> derived(Person person) {
        var parents = new HashMap<Long,Long>();
        directory.units().forEach(u -> parents.put(u.id(),u.parentId()));
        var paused = db.queryForList("select project_code from control_project_suspension where user_id=?",String.class,person.id());
        return access.rules(null).stream().filter(r -> !paused.contains(r.project()) && r.rule().matches(person,parents))
                .map(r -> new Derived(r.project(),r.rule().name(),r.rule().roleCode())).toList();
    }

    private Person person(long id) {
        return directory.people().stream().filter(p -> p.id()==id).findFirst().orElseThrow(() -> bad("人员不存在"));
    }

    @PostMapping("/{id}/preview")
    @Transactional(readOnly=true)
    public Map<String,List<Derived>> preview(HttpServletRequest request, @PathVariable long id, @RequestBody Assignment command) {
        admin(request);
        var user = person(id);
        if (command.appointments()==null || command.teamIds()==null || command.appointments().stream().anyMatch(Objects::isNull)) throw bad("请检查任职");
        return Map.of("before",derived(user),"after",derived(new Person(id,user.name(),user.username(),user.status(),
                command.appointments(),command.teamIds())));
    }

    @PutMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void assign(HttpServletRequest request, @PathVariable long id, @RequestBody Assignment command) {
        var actor = admin(request);
        directory.lock(command.revision());
        var before = person(id);
        directory.assign(id,command.employeeNo(),"MANUAL",command.appointments(),command.teamIds());
        var after = person(id);
        audit.record(actor,"PERSONNEL_ASSIGNED","PLATFORM_USER",String.valueOf(id),
                Map.of("previousAppointments",before.appointments(),"appointments",after.appointments(),
                        "previousTeams",before.teamIds(),"teams",after.teamIds(),"before",derived(before),"after",derived(after)));
    }

    @GetMapping("/{id}/access")
    @Transactional(readOnly=true)
    public Map<String,?> effective(HttpServletRequest request, @PathVariable long id) {
        admin(request);
        var user = person(id);
        var grants = new ArrayList<Effective>();
        if ("ACTIVE".equals(user.status())) {
            for (var g : authorization.resolveRoleGrants(id)) {
                var codes = authorization.resolvePermissionGrants(List.of(g)).stream()
                        .map(PlatformPermissionGrant::permissionCode).sorted().toList();
                grants.add(new Effective(g.role().getRoleName(),g.scopeType(),g.scopeValue(),codes));
            }
        }
        return Map.of("grants",grants,"derived",derived(user),"suspended",db.queryForList(
                "select project_code from control_project_suspension where user_id=?",String.class,id));
    }

    @PostMapping("/{id}/sign-in")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void configure(HttpServletRequest request, @PathVariable long id, @RequestBody SignIn command) {
        var actor = admin(request);
        directory.lock(command.revision());
        var user = users.selectById(id);
        if (user==null || !Set.of("IAM","EXCEL","SDK").contains(user.getSourceProvider())
                || !"ACTIVE".equals(user.getStatus())) throw bad("仅可为未配置登录的在职人员开通登录");
        String username = accounts.normalizeUsername(command.username());
        boolean local = command.loginProvider()==null || command.loginProvider().isBlank();
        String source = local ? "LOCAL" : accounts.requireBusinessLoginProvider(command.loginProvider());
        String subject = local ? "local:"+username : required(command.loginSubject(),128);
        String password = local ? encoder.encode(accounts.validatePassword(command.password())) : null;
        db.update("update control_platform_user set username=?,source_provider=?,external_subject=?,password_hash=? where id=?",
                username,source,subject,password,id);
        audit.record(actor,"PERSONNEL_SIGN_IN_ENABLED","PLATFORM_USER",String.valueOf(id),Map.of("source",source));
    }

    // Account changes can arrive independently of a personnel-directory revision (for example, SDK sync).
    private void verifyAccounts(long businessId, List<BoundAccount> expected) {
        var current = db.query("""
                select app_id,external_user_id from control_external_user_binding
                where business_user_id=? order by id for update
                """, (rs,n) -> new BoundAccount(rs.getString(1),rs.getString(2)), businessId);
        if (expected == null || current.isEmpty() || current.size() != expected.size()
                || !new HashSet<>(current).equals(new HashSet<>(expected))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "业务账号已变化，请刷新后重新核对全部账号");
        }
    }

    @PostMapping("/{id}/associate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void associate(HttpServletRequest request, @PathVariable long id, @RequestBody Association command) {
        var actor = admin(request);
        directory.lock(command.revision());
        long from = command.previousUserId();
        String reason = required(command.reason(),256);
        if (id==from || !"ACTIVE".equals(person(id).status())) throw bad("请选择其他在职人员");
        var source = db.queryForList("""
                select u.id from control_platform_user u join control_personnel_identity i on u.id=i.user_id
                where u.source_provider='SDK' and u.status='ACTIVE' and u.id=? and i.business_user_id=?
                  and u.last_login_at is null and u.wecom_user_id is null and u.feishu_user_id is null
                  and not exists(select 1 from control_platform_login_session s where s.user_id=u.id)
                  and not exists(select 1 from control_platform_user_role g where g.user_id=u.id)
                  and not exists(select 1 from control_personnel_appointment a where a.user_id=u.id)
                  and not exists(select 1 from control_personnel_team t where t.user_id=u.id)
                  and not exists(select 1 from control_personnel_profile p where p.user_id=u.id)
                  and not exists(select 1 from control_personnel_identity j where j.user_id=u.id and j.business_user_id<>i.business_user_id)
                for update
                """,Long.class,from,command.businessId());
        if (source.size()!=1) throw bad("只能关联尚未登录、任职或授权的独立 SDK 档案");
        directory.requireHandoverComplete(from);
        if (!db.queryForList("""
                select resource_id from control_resource_grant where subject_type='USER' and subject_id=? limit 1 for update
                """,String.class,Long.toString(from)).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"独立 SDK 档案仍有资源授权，请先移除");
        }
        verifyAccounts(command.businessId(), command.accounts());
        db.update("update control_personnel_identity set user_id=? where business_user_id=? and user_id=?",id,command.businessId(),from);
        // Keep a unique archive key even when this same business subject is detached and associated again.
        db.update("update control_platform_user set status='INACTIVE',source_provider='ARCHIVED_SDK',external_subject=? where id=?",
                "archived:" + from, from);
        audit.record(actor,"PERSONNEL_IDENTITY_LINKED","PLATFORM_USER",String.valueOf(id),
                Map.of("previousUserId",from,"businessId",command.businessId(),"reason",reason));
    }

    @PostMapping("/{id}/identities/{businessId}/unbind")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void unbindIdentity(HttpServletRequest request, @PathVariable long id, @PathVariable long businessId,
                               @RequestBody Disassociation command) {
        var actor = admin(request);
        directory.lock(command.revision());
        String reason = required(command.reason(), 256);
        var currentUser = users.selectById(id);
        if (currentUser == null) throw bad("人员不存在");
        if (!detachable(currentUser.getSourceProvider(), currentUser.getExternalSubject(), businessId)) {
            throw bad("独立自动建档的业务身份无需解除关联");
        }
        var bound = db.queryForList(
                "select business_user_id from control_personnel_identity where user_id=? and business_user_id=? for update",
                Long.class, id, businessId);
        if (bound.size() != 1) throw bad("该业务身份未关联到此人员");
        verifyAccounts(businessId, command.accounts());
        var names = db.queryForList("select coalesce(display_name, global_user_id) from control_business_user where id=?",
                String.class, businessId);
        if (names.size() != 1) throw bad("业务身份不存在");
        String detachedName = names.get(0) == null || names.get(0).isBlank()
                ? "业务用户 #" + businessId
                : names.get(0);
        long detachedUserId = directory.provision("SDK", "business:" + businessId, detachedName,
                "ACTIVE".equals(currentUser.getStatus()) ? "ACTIVE" : "INACTIVE");
        db.update("update control_personnel_identity set user_id=? where business_user_id=? and user_id=?",
                detachedUserId, businessId, id);
        audit.record(actor, "PERSONNEL_IDENTITY_UNLINKED", "PLATFORM_USER", String.valueOf(id),
                Map.of("businessId", businessId, "detachedUserId", detachedUserId, "reason", reason));
    }

    @PostMapping("/import/preview")
    public Preview previewImport(HttpServletRequest request, @RequestBody Batch batch) {
        return importer.process(batch,"EXCEL",false,admin(request));
    }

    @PostMapping("/import/confirm")
    public Preview confirmImport(HttpServletRequest request, @RequestBody Batch batch) {
        return importer.process(batch,"EXCEL",true,admin(request));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String,String> duplicate() { return Map.of("message","名称、工号或登录身份已存在，请核对后重试"); }
}

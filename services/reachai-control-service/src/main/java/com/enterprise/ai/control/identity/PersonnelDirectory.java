package com.enterprise.ai.control.identity;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** One stable personnel key, independent sign-in credentials and business identities. */
@Service
@RequiredArgsConstructor
public class PersonnelDirectory {
    private final JdbcTemplate db;
    private final PlatformUserMapper users;

    public record Unit(Long id, String kind, Long parentId, String name) {}
    public record Appointment(Long orgId, Long positionId) {}
    public record Person(long id, String name, String username, String status,
                         List<Appointment> appointments, List<Long> teamIds) {}
    public record Identity(long userId, long businessId, String projectCode, String externalUserId, String status,
                           boolean detachable) {}
    public record Profile(long userId, String employeeNo, String origin) {}

    static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    static String required(String value, int limit) {
        if (value == null || value.isBlank() || value.strip().length() > limit) throw bad("字段为空或超过长度限制");
        return value.strip();
    }

    String revision() {
        return String.valueOf(db.queryForObject("select revision from control_personnel_version where id=1", Long.class));
    }

    void lock(String expected) {
        Long current = db.queryForObject("select revision from control_personnel_version where id=1 for update", Long.class);
        if (!String.valueOf(current).equals(expected)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "目录或授权已变更，请刷新后重新预览");
        }
        bump();
    }

    boolean activeBusinessOwner(long businessId) {
        return db.queryForObject("""
                select count(*) from control_personnel_identity i
                join control_platform_user u on i.user_id=u.id where i.business_user_id=? and u.status='ACTIVE'
                """,Integer.class,businessId)==1;
    }

    void filterExpired(List<PlatformUserRoleEntity> grants) {
        if (grants.isEmpty()) return;
        var expired = new HashSet<>(db.queryForList(
                "select grant_id from control_project_grant_expiry where expires_at<=current_timestamp",Long.class));
        grants.removeIf(g -> expired.contains(g.getId()));
    }

    void removeExpiry(Long grantId) {
        db.update("delete from control_project_grant_expiry where grant_id=?",grantId);
    }

    void bump() {
        db.update("update control_personnel_version set revision=revision+1 where id=1");
    }

    List<Unit> units() {
        return db.query("select id,kind,nullif(parent_id,0),name from control_personnel_unit order by id",
                (rs,n) -> new Unit(rs.getLong(1),rs.getString(2),rs.getObject(3,Long.class),rs.getString(4)));
    }

    List<Profile> profiles() {
        return db.query("select user_id,employee_no,origin from control_personnel_profile order by user_id",
                (rs,n) -> new Profile(rs.getLong(1),rs.getString(2),rs.getString(3)));
    }

    static boolean detachable(String provider, String subject, long businessId) {
        // SDK profiles can own other, subsequently associated identities too.
        return !"SDK".equalsIgnoreCase(provider) || !("business:" + businessId).equals(subject);
    }

    List<Identity> identities() {
        return db.query("""
                select i.user_id,b.id,e.app_id,e.external_user_id,
                case when b.status='ACTIVE' then e.status else b.status end,
                u.source_provider,u.external_subject
                from control_personnel_identity i join control_business_user b on i.business_user_id=b.id
                join control_platform_user u on u.id=i.user_id
                join control_external_user_binding e on b.id=e.business_user_id order by i.user_id,e.id
                """, (rs,n) -> new Identity(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getString(4),rs.getString(5),
                        detachable(rs.getString(6),rs.getString(7),rs.getLong(2))));
    }

    List<Person> people() {
        Map<Long,Person> result = new LinkedHashMap<>();
        db.query("select id,coalesce(display_name,username),username,status from control_platform_user where source_provider<>'ARCHIVED_SDK' order by id",
                rs -> { long id = rs.getLong(1);
                    result.put(id,new Person(id,rs.getString(2),rs.getString(3),rs.getString(4),new ArrayList<>(),new ArrayList<>())); });
        db.query("select user_id,org_id,nullif(position_id,0) from control_personnel_appointment order by user_id,org_id,position_id",
                rs -> { Person person = result.get(rs.getLong(1));
                    if (person != null) person.appointments().add(new Appointment(rs.getLong(2),rs.getObject(3,Long.class))); });
        db.query("select user_id,team_id from control_personnel_team order by user_id,team_id",
                rs -> { Person person = result.get(rs.getLong(1));
                    if (person != null) person.teamIds().add(rs.getLong(2)); });
        return List.copyOf(result.values());
    }

    static Unit requireUnit(List<Unit> units, Long id, String kind) {
        return units.stream().filter(u -> u.id().equals(id) && kind.equals(u.kind())).findFirst()
                .orElseThrow(() -> bad("组织、岗位或团队不存在"));
    }

    static boolean contains(Map<Long,Long> parents, Long root, Long child) {
        Set<Long> seen = new HashSet<>();
        while (child != null && seen.add(child)) {
            if (child.equals(root)) return true;
            child = parents.get(child);
        }
        return false;
    }

    void saveUnit(Unit unit) {
        if (unit == null || !Set.of("ORG","POSITION","TEAM").contains(required(unit.kind(),16))) throw bad("目录类型不正确");
        String name = required(unit.name(),96);
        if (name.contains("/")) throw bad("名称不能包含 /");
        var all = units();
        if (unit.parentId() != null) {
            if (!"ORG".equals(unit.kind())) throw bad("只有组织可以设置上级");
            requireUnit(all,unit.parentId(),"ORG");
            Map<Long,Long> parents = new HashMap<>();
            all.forEach(u -> parents.put(u.id(),u.parentId()));
            if (contains(parents,unit.id(),unit.parentId())) throw bad("不能将组织移到自身或下级");
        }
        long parent = unit.parentId() == null ? 0 : unit.parentId();
        if (unit.id() == null) {
            db.update("insert into control_personnel_unit(kind,parent_id,name) values(?,?,?)",unit.kind(),parent,name);
        } else {
            requireUnit(all,unit.id(),unit.kind());
            db.update("update control_personnel_unit set name=?,parent_id=? where id=?",name,parent,unit.id());
        }
    }

    /** Lock the same user row as registration and transfer before checking current ownership. */
    void requireHandoverComplete(long userId) {
        if (db.queryForList("select id from control_platform_user where id=? for update",
                Long.class,userId).isEmpty()) throw bad("人员不存在");
        if (!db.queryForList("""
                select resource_id from control_resource_owner
                where owner_user_id=? and retired_at is null limit 1 for update
                """,String.class,userId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"该人员仍是独立资源负责人，请先在资源授权中完成交接");
        }
    }

    void removeUnit(long id) {
        // Serialize with team grant replacement. Never leave a dangling team reference.
        if (!db.queryForList("select id from control_personnel_unit where id=? and kind='TEAM' for update",
                Long.class,id).isEmpty() && !db.queryForList("""
                select resource_id from control_resource_grant where subject_type='TEAM' and subject_id=? limit 1 for update
                """,String.class,Long.toString(id)).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"该团队仍有独立资源授权，请先在资源授权中移除");
        }
        int refs = db.queryForObject("""
                select (select count(*) from control_personnel_unit where parent_id=?)
                +(select count(*) from control_personnel_appointment where org_id=? or position_id=?)
                +(select count(*) from control_personnel_team where team_id=?)
                +(select count(*) from control_project_access_rule where org_id=? or position_id=? or team_id=?)
                """, Integer.class,id,id,id,id,id,id,id);
        if (refs > 0) throw bad("该项仍有下级、成员或授权规则引用，不能删除");
        if (db.update("delete from control_personnel_unit where id=?",id) != 1) throw bad("目录项不存在");
    }

    void assign(long id, String employeeNo, String origin, List<Appointment> appointments, List<Long> teams) {
        if (appointments == null || teams == null || appointments.size() > 100 || teams.size() > 500) throw bad("请检查任职与团队");
        var all = units();
        if (users.selectById(id) == null) throw bad("人员不存在");
        if (employeeNo != null && !employeeNo.isBlank()) {
            String number = required(employeeNo,64);
            var previous = db.queryForList("select employee_no from control_personnel_profile where user_id=?",String.class,id);
            if (previous.isEmpty()) {
                db.update("insert into control_personnel_profile(user_id,employee_no,origin) values(?,?,?)",id,number,origin);
            } else if (!number.equals(previous.get(0))) throw bad("已绑定的工号不可覆盖");
        }
        db.update("delete from control_personnel_appointment where user_id=?",id);
        for (Appointment a : new LinkedHashSet<>(appointments)) {
            if (a == null) throw bad("任职不能为空");
            requireUnit(all,a.orgId(),"ORG");
            if (a.positionId() != null) requireUnit(all,a.positionId(),"POSITION");
            db.update("insert into control_personnel_appointment(user_id,org_id,position_id) values(?,?,?)",
                    id,a.orgId(),a.positionId() == null ? 0 : a.positionId());
        }
        db.update("delete from control_personnel_team where user_id=?",id);
        for (Long team : new LinkedHashSet<>(teams)) {
            requireUnit(all,team,"TEAM");
            db.update("insert into control_personnel_team(user_id,team_id) values(?,?)",id,team);
        }
    }

    long provision(String source, String subject, String name, String status) {
        PlatformUserEntity person = new PlatformUserEntity();
        person.setUsername(source.toLowerCase(Locale.ROOT) + "_" + UUID.randomUUID().toString().replace("-",""));
        person.setDisplayName(required(name,128));
        person.setSourceProvider(source);
        person.setExternalSubject(subject);
        person.setStatus(status);
        users.insert(person);
        return person.getId();
    }

    /** Must run inside the transaction persisting the attested business binding. */
    void bindBusiness(BusinessUserEntity business) {
        Long key = business.getId();
        List<String> states = db.queryForList("""
                select u.status from control_personnel_identity i join control_platform_user u on i.user_id=u.id
                where i.business_user_id=?
                """, String.class,key);
        if (states.isEmpty()) {
            long person = provision("SDK","business:" + key,business.getDisplayName(),"ACTIVE");
            db.update("insert into control_personnel_identity(business_user_id,user_id) values(?,?)",key,person);
            bump();
        } else if (!"ACTIVE".equals(states.get(0))) {
            throw new BusinessUserSyncService.BusinessUserDisabledException(key);
        }
    }
}

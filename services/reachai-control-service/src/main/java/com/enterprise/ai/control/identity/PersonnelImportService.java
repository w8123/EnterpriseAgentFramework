package com.enterprise.ai.control.identity;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

import static com.enterprise.ai.control.identity.PersonnelDirectory.*;

@Service
@RequiredArgsConstructor
public class PersonnelImportService {
    private final PersonnelDirectory directory;
    private final PlatformAuthAuditService audit;
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    public record Row(String employeeNo, String name, String orgPath, String position, String team) {}
    public record Batch(List<Row> rows, String revision) {}
    public record Outcome(String employeeNo, String name, String action, String message) {}
    public record Preview(List<Outcome> rows, String revision) {}

    private static String trim(String text) { return text == null ? "" : text.strip(); }

    static Row normalize(Row r) {
        if (r == null) throw bad("空行");
        return new Row(trim(r.employeeNo()),trim(r.name()),trim(r.orgPath()),trim(r.position()),trim(r.team()));
    }

    static String validate(Row r, boolean duplicate) {
        if (duplicate) return "工号在本批次中重复";
        if (r.employeeNo().isBlank() || r.employeeNo().length()>64 || r.name().isBlank() || r.name().length()>128) return "请检查工号与姓名";
        if (r.orgPath().isBlank() && !r.position().isBlank()) return "岗位必须有对应组织";
        if (!r.orgPath().isBlank()) {
            String[] parts = r.orgPath().split("/",-1);
            if (parts.length>16 || Arrays.stream(parts).anyMatch(s -> s.isBlank() || s.length()>96)) return "组织路径无效";
        }
        if (r.position().length()>96 || r.team().length()>96 || r.position().contains("/") || r.team().contains("/")) return "岗位或团队名称无效";
        return null;
    }

    @Transactional
    public Preview process(Batch batch, String source, boolean confirm, PlatformAuthenticatedSession actor) {
        if (batch == null || batch.rows()==null || batch.rows().isEmpty() || batch.rows().size()>500) throw bad("每批需 1 至 500 人");
        var rows = batch.rows().stream().map(PersonnelImportService::normalize).toList();
        String revision = directory.revision();
        var profiles = new HashMap<String,Profile>();
        directory.profiles().forEach(p -> profiles.put(p.employeeNo(),p));
        var people = new HashMap<Long,Person>();
        directory.people().forEach(p -> people.put(p.id(),p));
        Map<String,Integer> counts = new HashMap<>();
        rows.forEach(r -> counts.merge(r.employeeNo(),1,Integer::sum));
        List<Outcome> result = new ArrayList<>();
        var units = new HashMap<String,Long>();
        var paths = new HashMap<Long,String>();
        var all = directory.units();
        all.forEach(u -> {
            String path = path(u,all);
            paths.put(u.id(),path);
            units.put(u.kind()+":"+path,u.id());
        });
        for (var row : rows) {
            var profile = profiles.get(row.employeeNo());
            var person = profile == null ? null : people.get(profile.userId());
            String error = validate(row,counts.get(row.employeeNo())>1);
            if (error==null && profile!=null && !source.equals(profile.origin()) && !("EXCEL".equals(source) && "MANUAL".equals(profile.origin()))) {
                error = "工号由其他来源维护，需人工核对";
            }
            if (error==null && profile!=null && (person==null || !"ACTIVE".equals(person.status()))) error="人员已停用，不能自动恢复";
            if (error==null && person!=null && person.appointments().size()>1 && !row.orgPath().isBlank()) error="存在多条任职，请在人员详情调整";
            if (error!=null) {
                result.add(new Outcome(row.employeeNo(),row.name(),"ERROR",error));
                continue;
            }
            var diff = new ArrayList<String>();
            if (person!=null && !row.name().equals(person.name())) diff.add("姓名 "+person.name()+" → "+row.name());
            if (!row.orgPath().isBlank()) {
                Appointment old = person==null || person.appointments().isEmpty() ? null : person.appointments().get(0);
                if (old==null || !row.orgPath().equals(paths.get(old.orgId()))
                        || !row.position().isEmpty() && !row.position().equals(paths.getOrDefault(old.positionId(),""))) {
                    diff.add("任职 → "+row.orgPath()+" "+row.position());
                }
            }
            if (!row.team().isBlank() && (person==null || person.teamIds().stream().noneMatch(id -> row.team().equals(paths.get(id))))) {
                diff.add("加入 "+row.team());
            }
            String action = person==null ? "CREATE" : diff.isEmpty() ? "SKIP" : "UPDATE";
            result.add(new Outcome(row.employeeNo(),row.name(),action,
                    diff.isEmpty() ? person==null ? "建档，暂未配置登录" : "无变化" : String.join("，",diff)));
        }
        String token = digest(List.of(revision,source,rows,result));
        if (!confirm) return new Preview(result,token);
        if (!token.equals(batch.revision())) throw bad("预览已过期，请重新核对");
        if (result.stream().anyMatch(r -> "ERROR".equals(r.action()))) throw bad("请先处理异常行");
        directory.lock(revision);
        List<Long> changed = new ArrayList<>();
        for (int n=0;n<rows.size();n++) {
            if ("SKIP".equals(result.get(n).action())) continue;
            Row row = rows.get(n);
            var profile = profiles.get(row.employeeNo());
            long id = profile==null ? directory.provision(source,"employee:"+row.employeeNo(),row.name(),"ACTIVE") : profile.userId();
            if (profile==null) {
                db.update("insert into control_personnel_profile(user_id,employee_no,origin) values(?,?,?)",id,row.employeeNo(),source);
            } else {
                db.update("update control_platform_user set display_name=? where id=?",row.name(),id);
            }
            if (!row.orgPath().isBlank()) {
                long parent = 0;
                String path = "";
                for (String part : row.orgPath().split("/")) {
                    path = path.isEmpty() ? part.strip() : path+"/"+part.strip();
                    parent = unit(units,"ORG",parent,part.strip(),path);
                }
                long previousPosition = profile==null ? 0L : people.get(id).appointments().stream()
                        .map(Appointment::positionId).filter(Objects::nonNull).findFirst().orElse(0L);
                long position = row.position().isBlank() ? previousPosition : unit(units,"POSITION",0,row.position(),row.position());
                db.update("delete from control_personnel_appointment where user_id=?",id);
                db.update("insert into control_personnel_appointment(user_id,org_id,position_id) values(?,?,?)",id,parent,position);
            }
            if (!row.team().isBlank()) {
                long team = unit(units,"TEAM",0,row.team(),row.team());
                if (profile==null || !people.get(id).teamIds().contains(team)) {
                    db.update("insert into control_personnel_team(user_id,team_id) values(?,?)",id,team);
                }
            }
            changed.add(id);
        }
        audit.record(actor,"PERSONNEL_"+source+"_SYNC","DIRECTORY",revision,Map.of("userIds",changed,"rows",rows.size(),"changed",changed.size()));
        return new Preview(result,token);
    }

    static String path(Unit item, List<Unit> all) {
        String path = item.name();
        Set<Long> seen = new HashSet<>();
        while (item.parentId()!=null && seen.add(item.id())) {
            item = requireUnit(all,item.parentId(),"ORG");
            path = item.name()+"/"+path;
        }
        return path;
    }

    private long unit(Map<String,Long> units, String kind, long parent, String name, String path) {
        return units.computeIfAbsent(kind+":"+path, ignored -> {
            db.update("insert into control_personnel_unit(kind,parent_id,name) values(?,?,?)",kind,parent,name);
            return db.queryForObject("select id from control_personnel_unit where kind=? and parent_id=? and name=?",
                    Long.class,kind,parent,name);
        });
    }

    private String digest(Object data) {
        try {
            byte[] bytes = mapper.writeValueAsString(data).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            throw new IllegalStateException("cannot fingerprint personnel preview",ex);
        }
    }
}

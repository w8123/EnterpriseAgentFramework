package com.enterprise.ai.control.memory;

import com.enterprise.ai.common.agent.HumanInteractionDefaults;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Only a separately authenticated owner can confirm the exact proposal. */
@Service
@RequiredArgsConstructor
public class PersonalMemoryProposalService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PersonalMemoryWriteGuard guard;
    private final PersonalMemorySettingsService settings;
    private final PersonalMemoryService memories;
    private final PersonalMemoryGroupService groups;
    @FunctionalInterface
    public interface ConnectionAccess {
        boolean valid(long id, PersonalMemoryPrincipal principal, String project);
    }
    private final ConnectionAccess connections;
    private static final String OWNER = "tenant_id=? AND owner_domain=? AND owner_id=?";
    private static final String LIVE = OWNER + " AND state='PENDING' AND expires_at>? AND generation=?";
    private static LocalDateTime now() { return LocalDateTime.now(ZoneOffset.UTC); }

    public record Change(String operation, Long memoryId, String revision, String kind, String title,
                         String content, List<String> tags, String project, String previous, String previousProject,
                         String sessionId, String agentId, Long groupId, String groupName, String groupRevision) {
        public Change(String operation, Long memoryId, String revision, String kind, String title, String content,
                      List<String> tags, String project, String previous, String previousProject, String sessionId, String agentId) {
            this(operation,memoryId,revision,kind,title,content,tags,project,previous,previousProject,sessionId,agentId,null,null,null);
        }
    }
    public record Pending(String id, Change change, Long connectionId, LocalDateTime expiresAt) {}
    public record PendingWork(String id, LocalDateTime createdAt) {}
    public record Receipt(String id, String state) {
        public String reviewMessage(String page) {
            return "PENDING".equals(state)
                    ? "请本人到" + page + "核对变更，在页面标注的「有效至」时间前确认或拒绝。"
                    : "该请求已处理，请到" + page + "查看。";
        }
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Receipt propose(PersonalMemoryPrincipal p, Long connection, String turn, Change input, Set<String> allowed) {
        long generation = guard.lock(p);
        var policy = settings.get(p);
        if (!policy.writeEnabled() || !policy.readEnabled() && !"SAVE".equals(input.operation())) throw blocked();
        if (input.project() != null && !allowed.contains(input.project())) throw blocked();
        boolean organize = Set.of("CREATE_GROUP","UPDATE_GROUP","DELETE_GROUP","ADD_PROJECT").contains(input.operation());
        if (!organize && !Set.of("SAVE","UPDATE","FORGET").contains(input.operation())) throw blocked();
        if (organize && (connection == null || p.platformUserId() == null)) throw blocked();
        var group = input.groupId() == null ? null : groups.groupsById(p).get(input.groupId());
        if (input.groupId() != null && group == null) throw blocked();
        if (("UPDATE_GROUP".equals(input.operation()) || "DELETE_GROUP".equals(input.operation())) && group == null) throw blocked();
        String target = group == null ? input.project() : group.getProjectCode();
        if (group != null && (p.platformUserId() == null || "SAVE".equals(input.operation()) && input.project() != null
                && !input.project().equals(target))) throw blocked();
        if (connection != null && !connections.valid(connection,p,target)) throw blocked();
        String content = organize || "FORGET".equals(input.operation()) ||
                ("UPDATE".equals(input.operation()) && input.content() == null)
                ? null : PersonalMemoryContentPolicy.validate(input.content());
        if (input.title() != null && !input.title().isBlank()) {
            if (input.title().length() > 256) throw blocked();
            PersonalMemoryContentPolicy.validate(input.title());
        }
        if (input.tags() != null) {
            if (input.tags().size() > 32) throw blocked();
            input.tags().forEach(PersonalMemoryContentPolicy::validate);
        }
        if (input.kind() != null && !Set.of("NOTE","RULE","PREFERENCE","FACT").contains(input.kind())) throw blocked();
        MemoryView current = null;
        if (!organize && !"SAVE".equals(input.operation())) {
            if (input.memoryId() == null || input.memoryId() < 1) throw blocked();
            current = memories.get(p, input.memoryId());
            if (current.projectCode() != null && !allowed.contains(current.projectCode())) throw blocked();
            if (input.revision() != null && !Objects.equals(input.revision(), current.revision())) throw blocked();
        }
        String operation = input.operation();
        if ("SAVE".equals(operation) && policy.readEnabled()) {
            var prior = memories.currentPreference(p,target,input.kind(),content);
            if (prior != null && !prior.content().equals(content)) {
                current = prior;
                operation = "UPDATE";
            }
        }
        Change change = new Change(operation, current == null ? null : current.id(),
                current == null ? null : current.revision(), input.kind(), input.title(), content,
                input.tags(), target, current == null ? null : current.content(), current == null ? null : current.projectCode(),
                input.sessionId(), input.agentId(), input.groupId(), group == null ? null : group.getName(),
                group == null ? null : PersonalMemoryGroupService.revision(group));
        String payload = encode(change);
        String key = PersonalMemoryService.sha256(encode(java.util.Arrays.asList(p.tenantId(),p.ownerDomain(),p.runtimeUserId(),
                generation, connection, turn, change)));
        LocalDateTime time = now();
        jdbc.update("DELETE FROM control_memory_proposal WHERE proposal_key=? AND expires_at<=?", key, time);
        var existing = jdbc.query("SELECT state FROM control_memory_proposal WHERE proposal_key=?",
                (rs, n) -> rs.getString(1), key);
        if (!existing.isEmpty()) return new Receipt(key, existing.get(0));
        if (jdbc.queryForObject("SELECT COUNT(*) FROM control_memory_proposal WHERE " + LIVE,
                Integer.class,p.tenantId(),p.ownerDomain(),p.runtimeUserId(),time,generation) >= 20)
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "请先处理已有的待确认记忆");
        jdbc.update("INSERT INTO control_memory_proposal(proposal_key,tenant_id,owner_domain,owner_id,generation,connection_id,"
                        + "state,payload_json,expires_at,created_at) VALUES (?,?,?,?,?,?,'PENDING',?,?,?)",
                key,p.tenantId(),p.ownerDomain(),p.runtimeUserId(),generation,connection,payload,
                time.plus(HumanInteractionDefaults.RESPONSE_WINDOW),time);
        return new Receipt(key,"PENDING");
    }

    public List<Pending> list(PersonalMemoryPrincipal p) {
        return pending(p, guard.generation(p));
    }

    /** The work feed needs neither proposal contents nor a guess about the confirmation window. */
    public List<PendingWork> pendingWork(PersonalMemoryPrincipal p) {
        long generation = guard.generation(p);
        return jdbc.query("SELECT proposal_key,created_at FROM control_memory_proposal WHERE "
                        + LIVE + " ORDER BY created_at DESC",
                (rs, n) -> new PendingWork(rs.getString(1), rs.getTimestamp(2).toLocalDateTime()),
                p.tenantId(),p.ownerDomain(),p.runtimeUserId(),now(),generation);
    }

    private List<Pending> pending(PersonalMemoryPrincipal p, long generation) {
        return jdbc.query("SELECT proposal_key,payload_json,connection_id,expires_at FROM control_memory_proposal WHERE "
                        + LIVE + " ORDER BY created_at DESC",
                (rs, n) -> new Pending(rs.getString(1), decode(rs.getString(2)),
                        rs.getObject(3) == null ? null : rs.getLong(3), rs.getTimestamp(4).toLocalDateTime()),
                p.tenantId(),p.ownerDomain(),p.runtimeUserId(),now(),generation);
    }

    public Receipt status(PersonalMemoryPrincipal p, long connection, String key) {
        return jdbc.query("SELECT state FROM control_memory_proposal WHERE " + OWNER +
                        " AND connection_id=? AND proposal_key=? AND generation=? AND expires_at>?",
                (rs,n) -> new Receipt(key,rs.getString(1)),p.tenantId(),p.ownerDomain(),p.runtimeUserId(),
                connection,key,guard.generation(p),now()).stream().findFirst().orElseThrow(PersonalMemoryProposalService::blocked);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Receipt decide(PersonalMemoryPrincipal owner, String key, boolean confirm) {
        long generation = guard.lock(owner);
        Pending proposal = pending(owner, generation).stream().filter(row -> row.id().equals(key)).findFirst().orElse(null);
        if (proposal == null) {
            return jdbc.query("SELECT state FROM control_memory_proposal WHERE " + OWNER
                            + " AND proposal_key=? AND generation=? AND expires_at>?",
                    (rs,n) -> new Receipt(key,rs.getString(1)),owner.tenantId(),owner.ownerDomain(),owner.runtimeUserId(),
                    key,generation,now()).stream().filter(r -> confirm ? Set.of("SAVED","UPDATED","UNCHANGED","FORGOTTEN").contains(r.state())
                            : "CANCELLED".equals(r.state())).findFirst().orElseThrow(PersonalMemoryProposalService::blocked);
        }
        Change c = proposal.change();
        String result = "CANCELLED";
        int claimed = jdbc.update("UPDATE control_memory_proposal SET payload_json=NULL,state='PROCESSING' WHERE proposal_key=? AND "
                + LIVE,key,owner.tenantId(),owner.ownerDomain(),owner.runtimeUserId(),now(),generation);
        if (claimed != 1) throw blocked();
        if (confirm) {
            var policy = settings.get(owner);
            if (!policy.writeEnabled() || !policy.readEnabled() && !"SAVE".equals(c.operation())) throw blocked();
            if (proposal.connectionId() != null &&
                    (!connections.valid(proposal.connectionId(),owner,c.project()) ||
                     c.previousProject() != null && !connections.valid(proposal.connectionId(),owner,c.previousProject()))) throw blocked();
            Set<String> original = c.previousProject() == null ? Set.of() : Set.of(c.previousProject());
            if (c.groupId() != null) {
                var group = groups.groupsById(owner).get(c.groupId());
                if (group == null || !Objects.equals(c.groupRevision(),PersonalMemoryGroupService.revision(group))) throw blocked();
            }
            if (proposal.connectionId() == null) {
                groups.requireVisibleProject(owner,c.project());
                groups.requireVisibleProject(owner,c.previousProject());
            }
            switch (c.operation()) {
                case "CREATE_GROUP" -> {
                    groups.createGroup(owner,new PersonalMemoryGroupService.CreateGroupCommand(c.project(),c.title(),c.kind()));
                    result = "SAVED";
                }
                case "UPDATE_GROUP" -> {
                    groups.updateGroup(owner,c.groupId(),new PersonalMemoryGroupService.UpdateGroupCommand(c.title(),c.kind(),c.groupRevision()));
                    result = "UPDATED";
                }
                case "DELETE_GROUP" -> {
                    groups.deleteGroup(owner,c.groupId(),c.groupRevision());
                    result = "FORGOTTEN";
                }
                case "ADD_PROJECT" -> {
                    groups.addProject(owner,c.project());
                    result = "SAVED";
                }
                case "SAVE" -> {
                    var saved = memories.remember(owner,new RememberCommand(c.kind(),
                            policy.readEnabled() ? PersonalMemoryIntent.preferenceKey(c.kind(),c.content()) : null,
                            c.title(),c.content(),c.tags(),null,
                            "proposal-" + key,proposal.connectionId() == null ? PersonalMemoryService.SOURCE_CONVERSATION
                            : PersonalMemoryService.SOURCE_AI_TOOL,c.sessionId(),null,c.agentId(),c.project(),c.groupId(), null));
                    if (saved.requiresConfirmation()) throw blocked();
                    result = saved.created() ? "SAVED" : "UNCHANGED";
                }
                case "UPDATE" -> {
                    var allowed = new java.util.HashSet<>(original);
                    Long group = c.groupId();
                    if (!Objects.equals(c.project(),c.previousProject())) {
                        if (c.project() != null) allowed.add(c.project());
                        if (group == null) group = groups.targetGroupId(owner, PersonalMemoryScope.of(c.project()),null,
                                c.kind() != null ? c.kind() : memories.get(owner,c.memoryId()).type());
                    }
                    memories.updateInProjects(owner,c.memoryId(),new UpdateCommand(c.kind(),c.title(),c.content(),
                            c.tags(),null,group,c.revision()),allowed);
                    result = "UPDATED";
                }
                case "FORGET" -> {
                    memories.forgetInProjects(owner,c.memoryId(),original,c.revision());
                    result = "FORGOTTEN";
                }
                default -> throw blocked();
            }
        }
        jdbc.update("UPDATE control_memory_proposal SET state=? WHERE proposal_key=?",result,key);
        return new Receipt(key,result);
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void purgeExpired() {
        jdbc.update("DELETE FROM control_memory_proposal WHERE expires_at<=?", now());
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException invalid) { throw blocked(); }
    }
    private Change decode(String value) {
        try { return json.readValue(value, Change.class); }
        catch (JsonProcessingException invalid) { throw blocked(); }
    }
    private static ResponseStatusException blocked() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "变更已失效或不可用，请刷新并核对原记录、连接和记忆开关");
    }
}

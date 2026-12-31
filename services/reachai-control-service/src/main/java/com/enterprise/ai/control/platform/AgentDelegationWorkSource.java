package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.work.PersonalWorkItem;
import com.enterprise.ai.control.work.PersonalWorkSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

import static com.enterprise.ai.control.platform.PersonalConversationService.DelegatedTurn;

/** Only attestable live business connections may restore a delegated agent's work. */
@Component
@RequiredArgsConstructor
final class AgentDelegationWorkSource implements PersonalWorkSource {
    private final PersonalConversationAccess access;
    private final PersonalConversationService conversations;
    private final HttpServletRequest request;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public String name() { return "delegation"; }

    public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        String credentials = request.getHeader("X-ReachAI-Employee-Sessions");
        if (!StringUtils.hasText(credentials) || db.queryForList("""
                select 1 from control_managed_execution_inbox where source_type='AGENT_DELEGATION' limit 1
                """, Integer.class).isEmpty()) return List.of();
        long user = actor.user().getId();
        var grants = access.grants(user, credentials, null);
        var bindings = new HashMap<String, DelegatedTurn>();
        conversations.forEachDelegatedTurn(user, grants, turn -> {
            if (!StringUtils.hasText(turn.trace())) return;
            var ref = sourceRef(turn);
            if (!bindings.containsKey(ref)) bindings.put(ref, turn);
            else if (!turn.equals(bindings.get(ref))) bindings.put(ref, null);
        });
        var keys = new ArrayList<>(bindings.keySet());
        var events = new HashMap<String, Event>();
        var jdbc = new NamedParameterJdbcTemplate(db);
        for (int from = 0; from < keys.size(); from += 300) {
            var batch = keys.subList(from, Math.min(from + 300, keys.size()));
            jdbc.query("""
                    select source_ref, tenant_id, project_code, execution_id, runtime_status, event_type, payload_json
                      from control_managed_execution_inbox
                     where source_type='AGENT_DELEGATION' and source_ref in (:refs)
                    """, Map.of("refs", batch), rs -> {
                var ref = rs.getString("source_ref");
                var turn = bindings.get(ref);
                if (turn == null) return;
                var chat = turn.grant().chat();
                if (!chat.tenantId().equals(rs.getString("tenant_id"))
                        || !chat.projectCode().equalsIgnoreCase(rs.getString("project_code"))) return;
                var event = event(turn, rs.getString("execution_id"), rs.getString("runtime_status"),
                        rs.getString("event_type"), rs.getString("payload_json"));
                if (event != null) events.merge(event.id(), event, Event::latest);
            });
        }
        return events.values().stream().map(Event::work).toList();
    }

    private static String hash(String value) {
        return InternalServiceHmac.bodySha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    // Mirror the Runtime source identity: published config version and the trusted trace of this assistant turn.
    static String sourceRef(DelegatedTurn turn) {
        return "acv:" + turn.grant().version() + ":trace:" + hash(turn.trace()).substring(0, 40);
    }

    Event event(DelegatedTurn turn, String id, String status, String eventType, String payload) {
        try {
            var data = json.readTree(payload);
            String expected = hash(sourceRef(turn) + "\n" + turn.grant().chat().externalUserId());
            if (!expected.equals(data.path("requesterProof").asText())) return null;
            String changed = data.path("changedAt").asText(null);
            if (!StringUtils.hasText(changed)) return null;
            LocalDateTime timestamp = LocalDateTime.parse(changed);
            // Only the creation receipt uses the same instant as Runtime's execution.createdAt.
            return new Event(turn, id, status, timestamp,
                    "MANAGED_EXECUTION_QUEUED".equals(eventType) ? timestamp : null);
        } catch (Exception invalid) {
            throw new IllegalStateException("Invalid managed execution receipt", invalid);
        }
    }

    record Event(DelegatedTurn turn, String id, String status, LocalDateTime changedAt, LocalDateTime delegatedAt) {
        static Event latest(Event a, Event b) {
            if (!a.turn.equals(b.turn) || !a.id.equals(b.id)) throw new IllegalStateException("Ambiguous delegation");
            var latest = a.changedAt.equals(b.changedAt)
                    ? (a.closed() || "QUEUED".equals(b.status) ? a : b)
                    : (a.changedAt.isAfter(b.changedAt) ? a : b);
            // Delivery may be out of order. Retain the exact queue receipt, never the first observed update.
            var created = a.delegatedAt == null ? b.delegatedAt : a.delegatedAt;
            if (b.delegatedAt != null && b.delegatedAt.isBefore(created)) created = b.delegatedAt;
            return new Event(latest.turn, latest.id, latest.status, latest.changedAt, created);
        }

        boolean closed() { return Set.of("SUCCEEDED","CANCELLED","FAILED","TIMED_OUT").contains(status); }

        PersonalWorkItem work() {
            String label = switch (status) {
                case "SUCCEEDED" -> "执行完成";
                case "CANCELLED" -> "已取消";
                case "FAILED" -> "执行失败";
                case "TIMED_OUT" -> "执行超时";
                case "WAITING_APPROVAL", "WAITING_USER" -> "等待处理";
                case "QUEUED", "REQUESTED" -> "等待执行";
                default -> "执行中";
            };
            return new PersonalWorkItem("delegation", id, turn.grant().chat().projectCode(),
                    turn.grant().name() + " · 异步任务", "可回到原对话核对委托内容与执行结果。",
                    closed() ? "done" : "follow", label, closed() && !"CANCELLED".equals(status),
                    status, changedAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), turn.session(), null,
                    null, "FAILED".equals(status) || "TIMED_OUT".equals(status),
                    delegatedAt == null ? null : delegatedAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
        }
    }
}

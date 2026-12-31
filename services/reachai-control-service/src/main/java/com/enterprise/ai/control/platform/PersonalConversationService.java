package com.enterprise.ai.control.platform;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

import static com.enterprise.ai.control.platform.PersonalConversationAccess.Grant;
import static com.enterprise.ai.control.platform.EmployeePortalAssistantController.PORTAL_ROUTE;

/** A transcript contains only current-epoch messages, never raw audit payloads or saved UI actions. */
@Service
@RequiredArgsConstructor
public class PersonalConversationService {
    private final JdbcTemplate db;
    private final PlatformEmbedSessionService sessions;
    private final PlatformEmbedTurnLeaseService turns;
    private final PlatformEmbedTokenService tokens;

    public record Summary(String id, String sessionId, String projectCode, String agentId, String agentName,
                          String title, String preview, LocalDateTime updatedAt, String source) {}
    public record Page(List<Summary> items, String nextBefore, List<String> available, Long total) {}
    public record Search(Long updatedFrom, Long updatedUntil, boolean matchAll, boolean includeTotal) {}
    public record Detail(Summary conversation, List<PlatformEmbedChatEventService.HistoryMessage> messages,
                         String nextBefore, String revision, boolean canResume, String reason) {}

    private record Entry(Summary summary, Grant grant, long embedId, long epoch, long revision,
                         long lastEvent, boolean resumable) {
        String stamp() { return revision + "." + lastEvent + "." + grant.version(); }
    }

    private static final String RELATIONS = """
              from control_personal_conversation c
              join control_embed_session s on s.id=c.embed_id and s.status='ACTIVE'
              join control_platform_user u on u.id=c.user_id and u.status='ACTIVE'
              join control_personnel_identity i on i.user_id=u.id and i.business_user_id=c.business_user_id
              join control_business_user b on b.id=i.business_user_id and b.status='ACTIVE' and b.tenant_id=s.tenant_id
              join control_external_user_binding e on e.id=c.binding_id and e.business_user_id=b.id and e.status='ACTIVE'
                 and e.app_id=s.project_code and e.external_user_id=s.external_user_id and e.tenant_id=s.tenant_id
              join control_embed_chat_event barrier on barrier.id=c.epoch and barrier.session_id=s.session_id
                 and barrier.event_type='CONTEXT_CLEAR' and barrier.role='COMPLETE'
              join control_embed_chat_event first_turn on first_turn.id=c.first_event_id and first_turn.role='user'
                 and first_turn.event_type='MESSAGE' and first_turn.session_id=s.session_id
              join control_embed_chat_event last_turn on last_turn.id=c.last_event_id and last_turn.role in ('user','assistant')
                 and last_turn.event_type='MESSAGE' and last_turn.session_id=s.session_id
            """;
    private static final String OWNER = """
             where c.user_id=:actor and c.owner_key in (:keys)
               and not exists (select 1 from control_embed_chat_event newer
                   where newer.session_id=s.session_id and newer.event_type='CONTEXT_CLEAR' and newer.id>c.epoch)
            """;

    private static final String VISIBLE = RELATIONS + OWNER;

    private static final String IDENTITY = """
            s.session_id,s.project_code,s.app_id,s.agent_id,s.tenant_id,s.external_user_id,s.global_user_id,
            first_turn.session_id as first_session,last_turn.session_id as last_session
            """;
    private static final String SELECT = """
            select c.*,s.origin,s.route,s.page_key,s.bridge_actions_json,s.business_session_id,s.expires_at,
                   left(first_turn.content,96) as title,left(last_turn.content,192) as preview,last_turn.created_at,
            """ + IDENTITY + VISIBLE;
    private static final String MATCH = """
             and (lower(s.project_code) like :term escape '!' or lower(s.agent_id) like :term escape '!'
             or exists (select 1 from control_personal_conversation_message r
                    join control_embed_chat_event m on m.id=r.event_id
                   where r.embed_id=c.embed_id and r.epoch=c.epoch and m.session_id=s.session_id and m.id>c.epoch
                     and m.event_type='MESSAGE' and m.role in ('user','assistant')
                     and lower(m.content) like :term escape '!'))
            """;

    @Transactional(readOnly = true)
    public Page list(long actor, Map<String, Grant> grants, String query, Long before, int limit) {
        return list(actor, grants, query, before, limit, new Search(null, null, false, false));
    }

    @Transactional(readOnly = true)
    public Page list(long actor, Map<String, Grant> grants, String query, Long before, int limit, Search search) {
        String text = query == null ? "" : query.strip();
        if (text.length() > 128 || before != null && before <= 0
                || search.updatedFrom() != null && search.updatedUntil() != null
                   && search.updatedFrom() >= search.updatedUntil()) throw badRequest();
        if (grants.isEmpty()) return new Page(List.of(), null, List.of(), search.includeTotal() ? 0L : null);
        int size = Math.min(60, Math.max(1, limit));
        Map<String,Object> params = parameters(actor, grants);
        StringBuilder filters = new StringBuilder();
        if (search.updatedFrom() != null) {
            filters.append(" and last_turn.created_at>=:fromTime");
            params.put("fromTime", localTime(search.updatedFrom()));
        }
        if (search.updatedUntil() != null) {
            filters.append(" and last_turn.created_at<:untilTime");
            params.put("untilTime", localTime(search.updatedUntil()));
        }
        if (!text.isEmpty()) {
            var terms = search.matchAll() ? text.split("\\s+") : new String[]{text};
            if (terms.length > 5) throw badRequest();
            for (int i = 0; i < terms.length; i++) {
                String name = "term" + i;
                filters.append(MATCH.replace(":term", ":" + name));
                params.put(name, "%" + terms[i].toLowerCase(Locale.ROOT).replace("!", "!!")
                        .replace("%", "!%").replace("_", "!_") + "%");
            }
        }
        StringBuilder sql = new StringBuilder(SELECT).append(filters);
        if (before != null) {
            sql.append(" and c.last_event_id<:before");
            params.put("before", before);
        }
        sql.append(" order by c.last_event_id desc limit :limit");
        params.put("limit", size + 1);
        var jdbc = new NamedParameterJdbcTemplate(db);
        var rows = jdbc.query(sql.toString(), params, (rs,n) -> entry(rs, grants, null));
        String next = rows.size() > size ? Long.toString(rows.get(size-1).lastEvent()) : null;
        Long total = null;
        if (search.includeTotal()) {
            // Count before the cursor. Recheck exact grants even for off-page rows. No transcript text is fetched.
            total = before == null && next == null ? (long) rows.size() : jdbc.query(
                    "select c.user_id,c.business_user_id,c.binding_id,c.owner_key," + IDENTITY + VISIBLE + filters,
                    params, rs -> {
                        long count = 0;
                        while (rs.next()) {
                            checkGrant(rs, grants);
                            count++;
                        }
                        return count;
                    });
        }
        return new Page(rows.stream().limit(size).map(Entry::summary).toList(), next,
                grants.values().stream().map(grant -> grant.chat().projectCode()).distinct().toList(), total);
    }

    private static LocalDateTime localTime(long milliseconds) {
        if (milliseconds < 0 || milliseconds > 253402300799999L) throw badRequest();
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(milliseconds), ZoneId.systemDefault());
    }

    @Transactional(readOnly = true)
    public Detail detail(long actor, Map<String, Grant> grants, String key, Long before, String origin) {
        if (before != null && before <= 0) throw badRequest();
        Entry entry = find(actor, grants, key, origin);
        var messages = db.query("""
                select m.id,m.role,m.content,m.created_at,m.session_id
                  from control_personal_conversation_message r join control_embed_chat_event m on m.id=r.event_id
                 where r.embed_id=? and r.epoch=? and m.id>? and m.id<? and m.session_id=?
                   and m.event_type='MESSAGE' and m.role in ('user','assistant')
                 order by m.id desc limit 101
                """, (rs, n) -> {
            if (!entry.summary().sessionId().equals(rs.getString("session_id"))) throw unavailable();
            return new PlatformEmbedChatEventService.HistoryMessage(rs.getString("id"), rs.getString("role"),
                    rs.getString("content"), rs.getObject("created_at", LocalDateTime.class));
        }, entry.embedId(), entry.epoch(), entry.epoch(), before == null ? Long.MAX_VALUE : before, entry.summary().sessionId());
        String next = messages.size() > 100 ? messages.get(99).id() : null;
        if (next != null) messages.remove(100);
        Collections.reverse(messages);
        // The reader must never claim a session or create a clear marker. The actual transfer
        // performs the full lease and epoch check again under the session lock.
        boolean eligible = entry.resumable() && appearsIdle(entry.summary().sessionId(), entry.epoch());
        String reason = eligible ? "" : entry.resumable()
                ? "对话可能还在处理或等你补充信息，请先查看原页面。"
                : "这段对话可回看。请回原业务页面继续操作，或在这里新建对话。";
        return new Detail(entry.summary(), messages, next, entry.stamp(), eligible, reason);
    }

    boolean appearsIdle(String sessionId, long epoch) {
        var result = db.queryForList("""
                select case when tracking.role='ACTIVE' and not exists (
                    select 1 from control_embed_chat_event pending
                    where pending.session_id=tracking.session_id and pending.event_type=?
                      and pending.id>? and (pending.role is null or pending.role<>'COMPLETE')
                ) then 1 else 0 end
                from control_embed_chat_event tracking
                where tracking.session_id=? and tracking.event_type=?
                order by tracking.id desc limit 1
                """, Integer.class, PlatformEmbedTurnLeaseService.LEASE, epoch, sessionId, PlatformEmbedTurnLeaseService.TRACKING);
        return !result.isEmpty() && result.get(0) == 1;
    }

    private Entry find(long actor, Map<String, Grant> grants, String key, String origin) {
        if (grants.isEmpty() || key == null || !key.matches("(?:embed-)?[a-f0-9]{32}")) throw unavailable();
        var params = parameters(actor, grants);
        params.put("key", key);
        var rows = new NamedParameterJdbcTemplate(db).query(SELECT + " and "
                        + (key.startsWith("embed-") ? "s.session_id=:key" : "c.conversation_id=:key"),
                params, (rs,n) -> entry(rs, grants, origin));
        if (rows.size() != 1) throw unavailable();
        Summary item = rows.get(0).summary();
        if (!key.equals(item.id()) && !key.equals(item.sessionId())) throw unavailable();
        return rows.get(0);
    }

    private static Map<String,Object> parameters(long actor, Map<String, Grant> grants) {
        var params = new HashMap<String,Object>();
        params.put("actor", actor);
        params.put("keys", grants.keySet());
        return params;
    }

    private static Grant checkGrant(ResultSet rs, Map<String,Grant> grants) throws SQLException {
        var grant = grants.get(rs.getString("owner_key"));
        if (grant == null || grant.owner().user() != rs.getLong("user_id")
                || grant.owner().businessUser() != rs.getLong("business_user_id")
                || grant.owner().binding() != rs.getLong("binding_id")) throw unavailable();
        var chat = grant.chat();
        String id = rs.getString("session_id");
        if (!chat.projectCode().equals(rs.getString("project_code")) || !chat.appId().equals(rs.getString("app_id"))
                || !chat.agentId().equals(rs.getString("agent_id")) || !chat.tenantId().equals(rs.getString("tenant_id"))
                || !chat.externalUserId().equals(rs.getString("external_user_id"))
                || !chat.globalUserId().equals(rs.getString("global_user_id"))
                || !id.equals(rs.getString("first_session")) || !id.equals(rs.getString("last_session"))) throw unavailable();
        return grant;
    }

    private static Entry entry(ResultSet rs, Map<String,Grant> grants, String origin) throws SQLException {
        var grant = checkGrant(rs, grants);
        var chat = grant.chat();
        String id = rs.getString("session_id");
        var summary = new Summary(rs.getString("conversation_id"), id, chat.projectCode(), chat.agentId(), grant.name(),
                rs.getString("title"), rs.getString("preview"), rs.getObject("created_at", LocalDateTime.class), rs.getString("source"));
        boolean samePortal = "PORTAL".equals(summary.source()) && PORTAL_ROUTE.equals(rs.getString("route"))
                && !StringUtils.hasText(rs.getString("page_key")) && "[]".equals(rs.getString("bridge_actions_json"))
                && origin != null && origin.equals(rs.getString("origin"))
                && StringUtils.hasText(chat.businessSessionId())
                && chat.businessSessionId().equals(rs.getString("business_session_id"))
                && rs.getObject("expires_at", LocalDateTime.class).isAfter(LocalDateTime.now());
        return new Entry(summary, grant, rs.getLong("embed_id"), rs.getLong("epoch"), rs.getLong("revision"),
                rs.getLong("last_event_id"), samePortal);
    }

    /** Explicit takeover of an idle, page-less portal session. Never migrate a host page or re-run a turn. */
    @Transactional
    public void resume(long actor, Map<String, Grant> grants, String id, String expected, String origin, String token) {
        var entry = find(actor, grants, id, origin);
        if (!entry.resumable() || !id.equals(entry.summary().id()) || !entry.stamp().equals(expected)) throw conflict();
        try {
            PlatformEmbedTokenClaims claims = tokens.verify(token);
            if (!claims.isEmployeePortal() || !PORTAL_ROUTE.equals(claims.getRoute()) || !origin.equals(claims.getOrigin())
                    || claims.getHostUserId() != null || StringUtils.hasText(claims.getPageKey())
                    || !StringUtils.hasText(claims.getPageInstanceId())
                    || !Objects.equals(claims.getGlobalUserId(), entry.grant().chat().globalUserId())
                    || !Objects.equals(claims.getRoles(), entry.grant().chat().roles())) throw unavailable();
            var session = sessions.requireActiveSessionForNavigationRebind(entry.summary().sessionId(), claims);
            if (!PORTAL_ROUTE.equals(session.getRoute()) || StringUtils.hasText(session.getPageKey())
                    || !"[]".equals(session.getBridgeActionsJson())
                    || Objects.equals(claims.getPageInstanceId(), session.getPageInstanceId())
                    || !Objects.equals(session.getGlobalUserId(), claims.getGlobalUserId())
                    || !Objects.equals(session.getId(), entry.embedId())) throw conflict();
            var idle = turns.idleSnapshot(session);
            if (idle.epoch() != entry.epoch() || db.update("""
                    update control_personal_conversation set revision=revision+1
                     where embed_id=? and conversation_id=? and revision=? and epoch=? and last_event_id=?
                       and user_id=? and owner_key=?
                    """, entry.embedId(), id, entry.revision(), entry.epoch(), entry.lastEvent(), actor,
                    entry.grant().owner().key()) != 1) throw conflict();
            sessions.rebindBridgeAfterNavigation(session, claims, null, claims.getPageInstanceId(), PORTAL_ROUTE, List.of(), null);
        } catch (PlatformEmbedTokenException invalid) {
            throw unavailable();
        } catch (IllegalStateException changed) {
            throw conflict();
        }
    }

    record DelegatedTurn(String session, Grant grant, String trace) {}

    /** Same owner, active permission and clear barrier as the transcript. Trace IDs never leave Control. */
    @Transactional(readOnly = true)
    void forEachDelegatedTurn(long actor, Map<String, Grant> grants, java.util.function.Consumer<DelegatedTurn> accept) {
        if (grants.isEmpty()) return;
        // Seek on the unique event ID. No transcript content, bridge JSON or bearer credentials are loaded.
        String sql = """
                select c.user_id,c.business_user_id,c.binding_id,c.owner_key,r.event_id,m.trace_id,
                       m.session_id as turn_session,
                """ + IDENTITY + RELATIONS + """
                join control_personal_conversation_message r on r.embed_id=c.embed_id and r.epoch=c.epoch
                join control_embed_chat_event m on m.id=r.event_id and m.session_id=s.session_id and m.id>c.epoch
                    and m.role='assistant' and m.event_type='MESSAGE' and m.trace_id is not null
                """ + OWNER + " and r.event_id<:cursor order by r.event_id desc limit :batch";
        final int batch = 300;
        var jdbc = new NamedParameterJdbcTemplate(db);
        var params = parameters(actor, grants);
        params.put("batch", batch);
        long cursor = Long.MAX_VALUE;
        record TurnRow(long id, DelegatedTurn turn) {}
        while (true) {
            params.put("cursor", cursor);
            var page = jdbc.query(sql, params, (rs,n) -> {
                var grant = checkGrant(rs, grants);
                String session = rs.getString("session_id");
                if (!session.equals(rs.getString("turn_session"))) throw unavailable();
                return new TurnRow(rs.getLong("event_id"), new DelegatedTurn(session, grant, rs.getString("trace_id")));
            });
            page.forEach(row -> accept.accept(row.turn()));
            if (page.size() < batch) return;
            cursor = page.get(batch - 1).id();
        }
    }

    private static ResponseStatusException badRequest() { return new ResponseStatusException(HttpStatus.BAD_REQUEST); }
    private static ResponseStatusException unavailable() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
    private static ResponseStatusException conflict() { return new ResponseStatusException(HttpStatus.CONFLICT); }
}

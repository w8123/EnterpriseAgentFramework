package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Index trusted Embed events in their existing transaction, never import unscoped audit history. */
@Service
@RequiredArgsConstructor
public class PersonalConversationIndex {
    private final JdbcTemplate db;
    private final PersonalBusinessIdentity identities;
    private final ObjectMapper json;

    record Owner(long user, long businessUser, long binding, String key) {}

    Owner owner(String tenant, String project, String external, String global, String agent, List<String> roles) {
        if (!StringUtils.hasText(tenant) || !StringUtils.hasText(project) || !StringUtils.hasText(external)
                || !StringUtils.hasText(agent) || !StringUtils.hasText(global)) return null;
        var matches = db.query("""
                select i.user_id, e.business_user_id, e.id
                  from control_external_user_binding e
                  join control_personnel_identity i on i.business_user_id=e.business_user_id
                 where e.tenant_id=? and e.app_id=? and e.external_user_id=? and e.status='ACTIVE'
                 limit 2
                """, (rs, n) -> new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)}, tenant, project, external);
        if (matches.size() != 1) return null;
        var ids = matches.get(0);
        var target = identities.resolve(ids[0], project).target();
        var attested = roles == null ? List.<String>of() : roles.stream().filter(StringUtils::hasText)
                .map(String::trim).distinct().sorted().toList();
        if (target == null || !tenant.equals(target.tenant()) || ids[1] != target.businessUserId()
                || !project.equals(target.account().appId()) || !external.equals(target.account().externalUserId())
                || !target.account().roles().containsAll(attested)) return null;
        try {
            var identity = List.of(tenant, project, external, global, agent, ids[0], ids[1], ids[2], attested);
            String key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(identity)));
            return new Owner(ids[0], ids[1], ids[2], key);
        } catch (Exception failure) {
            throw new IllegalStateException("cannot snapshot conversation owner", failure);
        }
    }

    void capture(PlatformEmbedSessionEntity session, PlatformEmbedTokenClaims claims) {
        if (claims.getHostUserId() != null || !Objects.equals(session.getProjectCode(), session.getAppId())) return;
        Owner owner = owner(session.getTenantId(), session.getProjectCode(), session.getExternalUserId(),
                session.getGlobalUserId(), session.getAgentId(), claims.getRoles());
        if (owner == null) return;
        boolean portal = claims.isEmployeePortal() && EmployeePortalAssistantController.PORTAL_ROUTE.equals(claims.getRoute())
                && !StringUtils.hasText(session.getPageKey()) && "[]".equals(session.getBridgeActionsJson());
        db.update("""
                insert into control_personal_conversation
                (embed_id,conversation_id,user_id,business_user_id,binding_id,owner_key,source)
                values (?,?,?,?,?,?,?)
                """, session.getId(), id(), owner.user(), owner.businessUser(), owner.binding(), owner.key(),
                portal ? "PORTAL" : "EMBED");
    }

    // An indexed tab must not append turns for a different owner after a business account change.
    void verifyOwner(PlatformEmbedSessionEntity session, PlatformEmbedTokenClaims claims) {
        if (claims.getHostUserId() != null) return;
        record Snapshot(String key, boolean portal) {}
        var owners = db.query("""
                select owner_key,source from control_personal_conversation where embed_id=?
                """, (rs,n) -> new Snapshot(rs.getString(1), "PORTAL".equals(rs.getString(2))), session.getId());
        if (owners.isEmpty()) return;
        var previous = owners.get(0);
        if (previous.portal() != claims.isEmployeePortal()) throw new PlatformEmbedTokenException("business entry changed");
        var current = owner(session.getTenantId(), session.getProjectCode(), session.getExternalUserId(),
                claims.getGlobalUserId(), session.getAgentId(), claims.getRoles());
        if (current == null || !previous.key().equals(current.key())) throw new PlatformEmbedTokenException("business identity changed");
    }

    // Called under the Embed session lock, as soon as its visibility barrier is inserted.
    void reset(long embedId, long epoch) {
        String reset = """
                update control_personal_conversation set epoch=?,conversation_id=?,first_event_id=null,last_event_id=null
                where embed_id=?
                """;
        String next = id();
        // The first turn creates a visibility barrier and appends its question in one transaction.
        // An empty-range DELETE on the non-unique message index can gap-lock another new session's
        // insert. Check emptiness in the parent row update, serialized with append on the same PK.
        if (db.update(reset + " and first_event_id is null and last_event_id is null", epoch, next, embedId) == 1) return;
        if (db.update(reset + " and (first_event_id is not null or last_event_id is not null)", epoch, next, embedId) == 1)
            db.update("delete from control_personal_conversation_message where embed_id=?", embedId);
    }

    void append(long embedId, long epoch, long eventId, boolean question) {
        // Exclude late completions, and never index an assistant response without a visible question.
        int updated = db.update("""
                update control_personal_conversation set last_event_id=?,
                    first_event_id=coalesce(first_event_id,?)
                where embed_id=? and epoch=? and (last_event_id is null or last_event_id<?)
                """ + (question ? "" : " and first_event_id is not null"), eventId, eventId, embedId, epoch, eventId);
        if (updated == 1) db.update("""
                insert into control_personal_conversation_message(event_id,embed_id,epoch) values(?,?,?)
                """, eventId, embedId, epoch);
    }

    private static String id() { return UUID.randomUUID().toString().replace("-", ""); }
}

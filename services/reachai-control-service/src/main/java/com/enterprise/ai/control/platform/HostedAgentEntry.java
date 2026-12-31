package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.agent.HostedAgentAccess;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.platform.EmbedApplicationGrants.Grant;
import com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** Translate a live host login into a single platform person. No caller-supplied global id, roles or target account. */
@Service
@RequiredArgsConstructor
public class HostedAgentEntry implements com.enterprise.ai.control.runtime.HostedAgentAccessPort {
    private final JdbcTemplate db;
    private final EmbedApplicationGrants grants;
    private final PersonalBusinessIdentity identities;
    private final ResourceAccessService resources;
    private final PlatformEmbedBusinessSessionRevocation logins;
    private final RuntimeTrustedAgentExecutionGateway execution;

    record Permit(Grant grant, long user, String name) {}
    public record Choice(String agentId, String name, List<String> systems) {}

    List<Choice> choices(EmployeePortalSessionService.ChatGrant chat, String origin) {
        if (chat == null || chat.sourceExpiresAt() == null || chat.businessSessionId() == null
                || !chat.sourceExpiresAt().isAfter(java.time.Instant.now())) return List.of();
        try {
            return available(chat.projectCode(), "PORTAL", origin, chat.tenantId(), chat.externalUserId(),
                    chat.businessSessionId(), null).stream()
                    .map(p -> new Choice(p.grant().agentId(), p.name(), p.grant().systems())).toList();
        } catch (PlatformEmbedTokenException | ResponseStatusException unavailable) {
            return List.of();
        }
    }

    Permit permit(String project, String channel, String origin, String tenant, String external, String login, String agent) {
        if (agent == null || agent.isBlank()) throw denied();
        var matches = available(project, channel, origin, tenant, external, login, agent);
        if (matches.size() != 1) throw denied();
        return matches.get(0);
    }

    private List<Permit> available(String project, String channel, String origin, String tenant,
                                   String external, String login, String agent) {
        long user = person(project, tenant, external, login);
        Map<String, Permit> found = new LinkedHashMap<>();
        for (var g : grants.candidates(project, channel, origin)) {
            if ((agent != null && !agent.equals(g.agentId())) || !g.audience().contains(user)
                    || !resources.allowsPersonalUse(user, "AGENT", g.agentId())) continue;
            String name;
            try {
                name = grants.verifyRelease(g);
            } catch (ResponseStatusException unavailable) {
                continue;
            }
            if (found.put(g.agentId(), new Permit(g, user, name)) != null) throw denied();
        }
        return List.copyOf(found.values());
    }

    private long person(String project, String tenant, String external, String login) {
        if (login == null || !"default".equals(tenant) || external == null || external.isBlank()) throw denied();
        try {
            logins.requireActive(project, login);
        } catch (PlatformEmbedTokenException revoked) {
            throw denied();
        }
        var matches = db.queryForList("""
                select u.id from control_platform_user u
                  join control_personnel_identity i on i.user_id=u.id
                  join control_business_user b on b.id=i.business_user_id
                  join control_external_user_binding e on e.business_user_id=b.id and e.tenant_id=b.tenant_id
                 where u.status='ACTIVE' and b.status='ACTIVE' and e.status='ACTIVE'
                   and e.app_id=? and e.tenant_id=? and e.external_user_id=? limit 2
                """, Long.class, project, tenant, external);
        if (matches.size() != 1) throw denied();
        long user = matches.get(0);
        var target = identities.resolve(user, project).target();
        if (target == null || !external.equals(target.account().externalUserId()) || !tenant.equals(target.tenant())) throw denied();
        return user;
    }

    Grant requireClaims(PlatformEmbedTokenClaims claims) {
        var p = permit(claims.getProjectCode(), claims.getHostChannel(), claims.getOrigin(), claims.getTenantId(),
                claims.getExternalUserId(), claims.getBusinessSessionId(), claims.getAgentId());
        if (!Objects.equals(claims.getHostUserId(), p.user()) || !p.grant().appId().equals(claims.getAppId())) throw denied();
        return p.grant();
    }

    /** Called from signed search and execution, including delegated workflow calls. */
    public void requireTarget(HostedAgentAccess host, long user, String kind, String agent, String version, String source) {
        if (!"AGENT".equals(kind) || !host.live() || !host.systems().contains(source)) throw denied();
        var grant = grants.get(host.grantId());
        if (!grant.approved() || !grant.agentId().equals(agent) || !Long.toString(grant.versionId()).equals(version)
                || !grant.systems().equals(host.systems()) || !grant.audience().contains(user)) throw denied();
        var rows = db.query("""
                select session_id,project_code,app_id,agent_id,origin,tenant_id,external_user_id,business_session_id
                  from control_embed_session where session_id=? and status='ACTIVE' and expires_at>?
                """, (rs, row) -> new Login(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8)), host.sessionId(), java.time.LocalDateTime.now());
        if (rows.size() != 1) throw denied();
        Login session = rows.get(0);
        if (!host.sessionId().equals(session.id()) || !grant.projectCode().equals(session.project())
                || !grant.appId().equals(session.app()) || !agent.equals(session.agent())
                || !grant.origin().equals(session.origin())) throw denied();
        var p = permit(session.project(), grant.channel(), session.origin(), session.tenant(), session.external(),
                session.login(), agent);
        if (p.user() != user || !p.grant().equals(grant)) throw denied();
    }

    private Login activeLogin(String project, String agent, String slug, String session) {
        if (session == null || session.isBlank() || agent == null || project == null) throw denied();
        var rows = db.query("""
                select session_id,project_code,app_id,agent_id,origin,tenant_id,external_user_id,business_session_id
                  from control_embed_session where session_id=? and status='ACTIVE' and expires_at>?
                """, (rs, row) -> new Login(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8)), session, java.time.LocalDateTime.now());
        if (rows.size() != 1) throw denied();
        var login = rows.get(0);
        if (!session.equals(login.id()) || !project.equals(login.project()) || !(agent.equals(login.agent()) || slug != null && slug.equals(login.agent()))) throw denied();
        return login;
    }

    public long requireProjectLogin(String project, String agent, String slug, String session, String tenant, String external, List<String> roles) {
        var login = activeLogin(project, agent, slug, session);
        if (login.app() == null || login.app().startsWith("hosted:")
                || tenant != null && !tenant.equals(login.tenant())
                || external != null && !external.equals(login.external())) throw denied();
        long user = person(project, login.tenant(), login.external(), login.login());
        if (!roles.isEmpty()) {
            var current = identities.resolve(user,project).target();
            if (current == null || !login.external().equals(current.account().externalUserId())
                    || !login.tenant().equals(current.tenant()) || Collections.disjoint(roles,current.account().roles())) throw denied();
        }
        return user;
    }

    public void requireWriteLogin(String project, String agent, String version, long user,
                                  String session, String target) {
        var grant = writeEntry(project, agent, version, user, session);
        if (target != null && !grant.writeSystems().contains(target)) throw denied();
    }

    @Override
    public void requireConditionRead(String project, String agent, String version, long user, String session, String source) {
        if (!writeEntry(project, agent, version, user, session).systems().contains(source)) throw denied();
    }

    private Grant writeEntry(String project, String agent, String version, long user, String session) {
        var login = activeLogin(project,agent,null,session);
        if (login.app() == null || !login.app().startsWith("hosted:")) throw denied();
        var grant = grants.get(login.app().substring(7));
        var permit = permit(project, grant.channel(), login.origin(), login.tenant(), login.external(), login.login(), agent);
        if (user != permit.user() || !grant.equals(permit.grant()) || !version.equals(Long.toString(grant.versionId()))
                || grant.writeSystems().isEmpty()) throw denied();
        return grant;
    }

    private record Login(String id, String project, String app, String agent, String origin,
                         String tenant, String external, String login) {}

    static final class ModelUnavailable extends RuntimeException {}

    String run(PlatformEmbedSessionEntity session, PlatformEmbedTokenClaims claims, String message, String model) {
        if (message == null || message.isBlank() || message.length() > 16000) throw denied();
        Grant grant = requireClaims(claims);
        // Form-only approvals never confer a text query or access to a read tool.
        if (grant.systems().isEmpty()) {
            if (!"EMBED".equals(grant.channel()) || grant.writeSystems().isEmpty()
                    || claims.getExpiresAt() <= java.time.Instant.now().getEpochSecond()) throw denied();
            requireWriteLogin(grant.projectCode(),grant.agentId(),Long.toString(grant.versionId()),
                    claims.getHostUserId(),session.getSessionId(),null);
            return "此入口仅支持表单办理。请在“办理业务”中选择操作并核对参数。未提交任何业务操作。";
        }
        var access = new HostedAgentAccess(grant.id(), session.getSessionId(), claims.getExpiresAt(), grant.systems());
        if (!access.live()) throw denied();
        String actor = "platform-user:" + claims.getHostUserId();
        var request = new LinkedHashMap<String,Object>(Map.of("agentId", grant.agentId(), "message", message, "entryType", "HOSTED_APP",
                "userId", actor, "tenantId", "default", "roles", List.of(), "agentConfigVersionId", grant.versionId(),
                "hostAccess", access));
        if (model != null) request.put("modelInstanceId", model);
        var result = execution.executeTrusted(request, "HOSTED_APP", "default", actor);
        var body = result == null ? null : result.getBody();
        if (body != null && ("AGENT_MODEL_UNAVAILABLE".equals(body.get("code"))
                || body.get("metadata") instanceof Map<?,?> meta && "AGENT_MODEL_UNAVAILABLE".equals(meta.get("code")))) {
            throw new ModelUnavailable();
        }
        if (body == null || !result.getStatusCode().is2xxSuccessful() || !Boolean.TRUE.equals(body.get("success"))
                || Boolean.TRUE.equals(body.get("waiting")) || !(body.get("answer") instanceof String answer) || answer.isBlank()) {
            throw denied();
        }
        // Buffer the answer until the original session, account, release and grant have all been checked again.
        requireTarget(access, claims.getHostUserId(), "AGENT", grant.agentId(), Long.toString(grant.versionId()),
                grant.systems().get(0));
        return answer;
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "宿主登录或助手使用授权无效");
    }
}

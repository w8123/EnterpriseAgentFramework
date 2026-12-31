package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.agent.HostedAgentAccess;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.platform.EmbedApplicationGrants.Grant;
import com.enterprise.ai.control.platform.EmbedApplicationGrants.Proposal;
import com.enterprise.ai.control.runtime.BusinessApplicationDirectory;
import com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HostedAgentEntryTest {
    private static final String ORIGIN = "https://hr.example";
    private static final String LOGIN = "s".repeat(32);
    private static final String SESSION = "embed-" + "a".repeat(32);
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
    private final ResourceAccessService access = mock(ResourceAccessService.class);
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final RuntimeTrustedAgentExecutionGateway execution = mock(RuntimeTrustedAgentExecutionGateway.class);
    private final CapabilityProjectOnboardingClient projects = mock(CapabilityProjectOnboardingClient.class);
    private final ObjectMapper json = new ObjectMapper();
    private final EmbedApplicationGrants grants = new EmbedApplicationGrants(db, json, mock(PlatformAuthAuditService.class),
            new BusinessApplicationDirectory(access, runtime), projects, runtime);
    private final PlatformEmbedBusinessSessionRevocation logins = new PlatformEmbedBusinessSessionRevocation(db);
    private final HostedAgentEntry hosted = new HostedAgentEntry(db, grants, new PersonalBusinessIdentity(db),
            access, logins, execution);

    @BeforeEach void setup() throws Exception {
        db.execute("""
                create table control_embed_app_grant (id varchar(32) primary key,project_id bigint,project_code varchar(128),
                 agent_id varchar(64),version_id bigint,channel varchar(16),origin varchar(320),audience_json text,
                 systems_json text,status varchar(16),proposed_by bigint,approved_by bigint,
                 created_at datetime default current_timestamp,updated_at datetime default current_timestamp)
                """);
        db.execute("""
                create table control_embed_session (session_id varchar, project_code varchar,app_id varchar,agent_id varchar,
                    origin varchar,tenant_id varchar,external_user_id varchar,business_session_id varchar,status varchar,expires_at datetime)
                """);
        db.execute("create table control_embed_token_revocation(jti varchar,reason varchar)");
        db.execute("create table control_platform_user(id bigint,status varchar)");
        db.execute("create table control_personnel_identity(user_id bigint,business_user_id bigint)");
        db.execute("create table control_business_user(id bigint,tenant_id varchar,status varchar)");
        db.execute("""
                create table control_external_user_binding(business_user_id bigint,tenant_id varchar,app_id varchar,
                    external_user_id varchar,external_user_name varchar,status varchar)
                """);
        db.execute("""
                create table control_external_user_role_binding(business_user_id bigint,tenant_id varchar,app_id varchar,
                    external_user_id varchar,role_code varchar,status varchar)
                """);
        db.update("insert into control_platform_user values(7,'ACTIVE'),(8,'ACTIVE')");
        db.update("insert into control_business_user values(1,'default','ACTIVE')");
        db.update("insert into control_personnel_identity values(7,1)");
        db.update("insert into control_external_user_binding values(1,'default','hr','employee','Alice','ACTIVE')");
        when(access.isRegistered("AGENT", "bot")).thenReturn(true);
        when(access.allowsPersonalUse(7L, "AGENT", "bot")).thenReturn(true);
        when(projects.getProjectByCode("hr")).thenReturn(Map.of("projectId", 1, "projectCode", "hr"));
        when(runtime.getAgent("bot")).thenReturn(ResponseEntity.ok(Map.of("id","bot","name","库存",
                "activeConfigVersionId",20,"enabled",true)));
        var key = "CAPABILITY:stock";
        var mount = new AgentBusinessSystem(2, "WMS", new AgentCapabilityScope("WMS", "CUSTOM", "READ",
                Map.of(), Set.of(key), Set.of()).withPins(Map.of(key, List.of("f".repeat(64)))));
        var config = json.writeValueAsString(Map.of("businessDiscovery", Map.of("sourceVersion", 2, "ownerEnabled", false, "systems", List.of(mount))));
        when(runtime.agentVersion("bot",20L)).thenReturn(ResponseEntity.ok(Map.of(
                "agentId","bot","id",20,"status","ACTIVE","configJson",config)));
    }

    private PlatformAuthenticatedSession operator(long user) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(user, "a", "a"), "session", null,
                List.of(), List.of(), List.of());
    }

    private Grant propose(String channel) {
        return grants.propose(operator(10), "bot", new Proposal("hr", 20, channel, ORIGIN, List.of(7L), List.of("WMS"), List.of()));
    }

    private HostedAgentEntry.Permit permit() {
        return hosted.permit("hr","EMBED",ORIGIN,"default","employee",LOGIN,"bot");
    }

    @Test void readOnlyHostRequiresExplicitReadAndWriteLists() throws Exception {
        var grant = propose("EMBED");
        var stored = json.readTree(db.queryForObject("select systems_json from control_embed_app_grant where id=?",
                String.class, grant.id()));
        assertEquals(json.valueToTree(Map.of("read", List.of("WMS"), "write", List.of())), stored);
        db.update("update control_embed_app_grant set systems_json=? where id=?", json.writeValueAsString(List.of("WMS")), grant.id());
        assertThrows(ResponseStatusException.class, () -> grants.get(grant.id()));
    }

    @Test void approvalRequiresSeparateActorCurrentReleaseAndLiveSinglePerson() {
        var grant = propose("EMBED");
        assertThrows(ResponseStatusException.class, this::permit);
        assertThrows(ResponseStatusException.class, () -> grants.decide(operator(10), grant, "APPROVE"));
        var approved = grants.decide(operator(11), grant, "APPROVE");
        assertEquals(approved, permit().grant());
        assertThrows(ResponseStatusException.class, () -> hosted.permit("hr","PORTAL",ORIGIN,"default","employee",LOGIN,"bot"));
        assertThrows(ResponseStatusException.class, () -> hosted.permit("hr","EMBED",ORIGIN + ".bad","default","employee",LOGIN,"bot"));
        assertThrows(ResponseStatusException.class, () -> hosted.permit("hr","EMBED",ORIGIN,"default","employee",null,"bot"));
        db.update("insert into control_personnel_identity values(8,1)");
        assertThrows(ResponseStatusException.class, this::permit);
        db.update("delete from control_personnel_identity where user_id=7");
        when(access.allowsPersonalUse(8L, "AGENT", "bot")).thenReturn(true);
        assertThrows(ResponseStatusException.class, this::permit);
        db.update("update control_personnel_identity set user_id=7");
        when(access.allowsPersonalUse(7L,"AGENT","bot")).thenReturn(false);
        assertThrows(ResponseStatusException.class, this::permit);
        when(access.allowsPersonalUse(7L,"AGENT","bot")).thenReturn(true);
        when(runtime.getAgent("bot")).thenReturn(ResponseEntity.ok(Map.of("id","bot","activeConfigVersionId",21,"enabled",true)));
        assertThrows(ResponseStatusException.class, this::permit);
    }

    @Test void eachCallRequiresTheSameSessionSourceAndGrantAndBuffersUntilRechecked() {
        var grant = grants.decide(operator(11), propose("EMBED"), "APPROVE");
        var ctx = new HostedAgentAccess(grant.id(), SESSION, Instant.now().plusSeconds(300).getEpochSecond(), List.of("WMS"));
        db.update("insert into control_embed_session values(?,'hr',?,'bot',?,'default','employee',?,'ACTIVE',?)",
                SESSION, grant.appId(), ORIGIN, LOGIN, LocalDateTime.now().plusMinutes(5));
        hosted.requireTarget(ctx,7,"AGENT","bot","20","WMS");
        assertThrows(ResponseStatusException.class, () -> hosted.requireTarget(ctx,7,"AGENT","bot","20","ERP"));
        assertThrows(ResponseStatusException.class, () -> hosted.requireTarget(ctx,7,"AGENT","bot","21","WMS"));
        var session = new PlatformEmbedSessionEntity();
        session.setSessionId(SESSION);
        var claims = new PlatformEmbedTokenClaims();
        claims.setProjectCode("hr"); claims.setHostChannel("EMBED"); claims.setOrigin(ORIGIN);
        claims.setTenantId("default"); claims.setExternalUserId("employee"); claims.setBusinessSessionId(LOGIN);
        claims.setAgentId("bot"); claims.setHostUserId(7L); claims.setAppId(grant.appId()); claims.setExpiresAt(ctx.expiresAt());
        when(execution.executeTrusted(anyMap(), eq("HOSTED_APP"), eq("default"), eq("platform-user:7"))).thenAnswer(inv -> {
            Map<String,Object> body = inv.getArgument(0);
            assertEquals(ctx, body.get("hostAccess"));
            assertFalse(body.containsKey("sessionId") || body.containsKey("projectCode"));
            assertEquals(List.of(), body.get("roles"));
            return ResponseEntity.ok(Map.of("success", true, "answer", "available", "metadata", Map.of("raw","private")));
        }).thenAnswer(inv -> {
            grants.decide(operator(10), grant, "REVOKE");
            return ResponseEntity.ok(Map.of("success", true, "answer", "must stay hidden"));
        });
        assertEquals("available", hosted.run(session, claims, "stock", null));
        assertThrows(ResponseStatusException.class, () -> hosted.run(session, claims, "stock", null));
        assertThrows(ResponseStatusException.class, () -> hosted.requireTarget(ctx,7,"AGENT","bot","20","WMS"));
    }

    @Test void conditionReadsRequireAnExplicitReadSourceEvenWhenTheHostCanWrite() throws Exception {
        var key = "CAPABILITY:stock";
        var mount = new AgentBusinessSystem(2, "WMS", new AgentCapabilityScope("WMS", "CUSTOM", "READ",
                Map.of(), Set.of(key), Set.of()).withPins(Map.of(key, List.of("f".repeat(64)))));
        var write = new AgentBusinessSystem.WriteRequest(3, "ERP","CAPABILITY","save");
        var config = json.writeValueAsString(Map.of("businessDiscovery",Map.of("sourceVersion",2,"ownerEnabled",false,
                "systems",List.of(mount),"writeRequests",List.of(write))));
        when(runtime.agentVersion("bot",20L)).thenReturn(ResponseEntity.ok(Map.of(
                "agentId","bot","id",20,"status","ACTIVE","configJson",config)));
        var proposal = new Proposal("hr",20,"EMBED",ORIGIN,List.of(7L),List.of("WMS"),List.of("ERP"));
        var grant = grants.decide(operator(11),grants.propose(operator(10),"bot",proposal),"APPROVE");
        db.update("insert into control_embed_session values(?,'hr',?,'bot',?,'default','employee',?,'ACTIVE',?)",
                SESSION,grant.appId(),ORIGIN,LOGIN,LocalDateTime.now().plusMinutes(5));
        hosted.requireWriteLogin("hr","bot","20",7L,SESSION,"ERP");
        hosted.requireConditionRead("hr","bot","20",7L,SESSION,"WMS");
        assertThrows(ResponseStatusException.class, () -> hosted.requireConditionRead("hr","bot","20",7L,SESSION,"ERP"));
        assertThrows(ResponseStatusException.class, () -> hosted.requireWriteLogin("hr","bot","20",7L,SESSION,"WMS"));
        logins.revoke("hr",LOGIN);
        assertThrows(ResponseStatusException.class, () -> hosted.requireConditionRead("hr","bot","20",7L,SESSION,"WMS"));
    }

    @Test void formOnlyGrantNeverCreatesAReadScopeOrCallsTheModel() throws Exception {
        var write = new AgentBusinessSystem.WriteRequest(3, "ERP","CAPABILITY","save");
        var config = json.writeValueAsString(Map.of("businessDiscovery",Map.of("sourceVersion",2,"ownerEnabled",false,"writeRequests",List.of(write))));
        when(runtime.agentVersion("bot",20L)).thenReturn(ResponseEntity.ok(Map.of(
                "agentId","bot","id",20,"status","ACTIVE","configJson",config)));
        var proposal = new Proposal("hr",20,"EMBED",ORIGIN,List.of(7L),List.of(),List.of("ERP"));
        var pending = grants.propose(operator(10),"bot",proposal);
        var grant = grants.decide(operator(11),pending,"APPROVE");
        db.update("insert into control_embed_session values(?,'hr',?,'bot',?,'default','employee',?,'ACTIVE',?)",
                SESSION,grant.appId(),ORIGIN,LOGIN,LocalDateTime.now().plusMinutes(5));
        var session = new PlatformEmbedSessionEntity();
        session.setSessionId(SESSION);
        var claims = new PlatformEmbedTokenClaims();
        claims.setProjectCode("hr"); claims.setHostChannel("EMBED"); claims.setOrigin(ORIGIN);
        claims.setTenantId("default"); claims.setExternalUserId("employee"); claims.setBusinessSessionId(LOGIN);
        claims.setAgentId("bot"); claims.setHostUserId(7L); claims.setAppId(grant.appId());
        claims.setExpiresAt(Instant.now().plusSeconds(300).getEpochSecond());
        assertTrue(hosted.run(session,claims,"查询订单",null).contains("仅支持表单办理"));
        verifyNoInteractions(execution);
        assertThrows(ResponseStatusException.class, () -> hosted.requireConditionRead("hr","bot","20",7L,SESSION,"ERP"));
        assertThrows(ResponseStatusException.class, () -> grants.propose(operator(10),"bot",
                new Proposal("hr",20,"PORTAL",ORIGIN,List.of(7L),List.of(),List.of("ERP"))));
    }

    @Test void portalNeedsSeparateGrantAndLogoutRemovesChoices() {
        var chat = new EmployeePortalSessionService.ChatGrant("default","hr","hr","original","employee","user",
                "Alice",List.of("admin"),Map.of(),LOGIN,Instant.now().plusSeconds(400));
        grants.decide(operator(11),propose("EMBED"),"APPROVE");
        assertTrue(hosted.choices(chat,ORIGIN).isEmpty());
        grants.decide(operator(11),propose("PORTAL"),"APPROVE");
        assertEquals(List.of(new HostedAgentEntry.Choice("bot","库存",List.of("WMS"))),hosted.choices(chat,ORIGIN));
        logins.revoke("hr", LOGIN);
        assertTrue(hosted.choices(chat,ORIGIN).isEmpty());
    }
}

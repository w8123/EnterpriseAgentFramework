package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService.EmployeeOwner;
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

/** H2 exercises actual directory queries. No connection to a developer or production database. */
class PersonalConversationServiceTest {
    private static final String SESSION = "embed-" + "1".repeat(32);
    private static final String PORTAL = "c".repeat(64);
    private static final String ORIGIN = "https://portal.example";
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
    private final ObjectMapper json = new ObjectMapper();
    private final PersonalConversationIndex index = new PersonalConversationIndex(db, new PersonalBusinessIdentity(db), json);
    private final PlatformEmbedSessionService sessions = mock(PlatformEmbedSessionService.class);
    private final PlatformEmbedTurnLeaseService turns = mock(PlatformEmbedTurnLeaseService.class);
    private final PlatformEmbedTokenService tokens = mock(PlatformEmbedTokenService.class);
    private final EmployeePortalSessionService portals = mock(EmployeePortalSessionService.class);
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final PersonalConversationAccess access = new PersonalConversationAccess(portals, index, runtime, json);
    private final PersonalConversationService service = new PersonalConversationService(db, sessions, turns, tokens);
    private final PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
    private final PlatformEmbedTokenClaims claims = new PlatformEmbedTokenClaims();

    @BeforeEach
    void prepare() {
        db.execute("create table control_platform_user(id bigint primary key,status varchar)");
        db.execute("create table control_personnel_identity(user_id bigint,business_user_id bigint)");
        db.execute("create table control_business_user(id bigint,tenant_id varchar,status varchar)");
        db.execute("create table control_external_user_binding(id bigint,tenant_id varchar,app_id varchar,business_user_id bigint,external_user_id varchar,external_user_name varchar,status varchar)");
        db.execute("create table control_external_user_role_binding(tenant_id varchar,app_id varchar,business_user_id bigint,external_user_id varchar,role_code varchar,status varchar)");
        db.execute("create table control_embed_session(id bigint,session_id varchar,project_code varchar,agent_id varchar,app_id varchar,tenant_id varchar,external_user_id varchar,global_user_id varchar,origin varchar,route varchar,page_key varchar,bridge_actions_json varchar,business_session_id varchar,expires_at timestamp,status varchar)");
        db.execute("create table control_embed_chat_event(id bigint primary key,session_id varchar,event_type varchar,role varchar,content varchar,created_at timestamp)");
        db.execute("create table control_personal_conversation(embed_id bigint primary key,conversation_id varchar,user_id bigint,business_user_id bigint,binding_id bigint,owner_key varchar,source varchar,epoch bigint,first_event_id bigint,last_event_id bigint,revision bigint default 0)");
        db.execute("create table control_personal_conversation_message(event_id bigint primary key,embed_id bigint,epoch bigint)");
        db.update("insert into control_platform_user values(1,'ACTIVE'),(2,'ACTIVE')");
        db.update("insert into control_personnel_identity values(1,3)");
        db.update("insert into control_business_user values(3,'default','ACTIVE')");
        db.update("insert into control_external_user_binding values(4,'default','erp',3,'worker','Worker','ACTIVE')");
        db.update("insert into control_external_user_role_binding values('default','erp',3,'worker','staff','ACTIVE')");
        db.update("insert into control_embed_session values(5,?,'erp','helper','erp','default','worker','global',?,'/my/ai-tools',null,'[]','login',?,'ACTIVE')",
                SESSION, ORIGIN, LocalDateTime.now().plusMinutes(5));
        session.setId(5L); session.setSessionId(SESSION); session.setProjectCode("erp"); session.setAppId("erp");
        session.setTenantId("default"); session.setExternalUserId("worker"); session.setGlobalUserId("global");
        session.setAgentId("helper"); session.setRoute("/my/ai-tools"); session.setBridgeActionsJson("[]");
        session.setPageInstanceId("old");
        claims.setRoles(List.of("staff")); claims.setRoute("/my/ai-tools"); claims.setOrigin(ORIGIN);
        claims.setGlobalUserId("global"); claims.setPageInstanceId("new"); claims.setEmployeePortal(true);
        var owner = new EmployeeOwner("default",3L,"erp","erp","worker","Worker",List.of("staff"));
        var grant = new EmployeePortalSessionService.ChatGrant("default","erp","erp","helper","worker",
                "global","Worker",List.of("staff"),Map.of(),"login",Instant.now().plusSeconds(60));
        when(portals.session(PORTAL)).thenReturn(Optional.of(
                new EmployeePortalSessionService.Issued(PORTAL,Instant.now().plusSeconds(60),owner,grant)));
        when(runtime.listAgents(null,"erp")).thenReturn(ResponseEntity.ok(List.of(Map.of(
                "projectCode","erp","id","helper","enabled",true,"activeConfigVersionId",9,"name","业务助手"))));
        index.capture(session, claims);
        db.update("insert into control_embed_chat_event values(4,?,'TURN_TRACKING','ACTIVE',null,current_timestamp)", SESSION);
        reset(6);
        append(7, 6, "采购退单", true);
        append(8, 6, "采购单 100% 已提交", false);
        append(9, 6, "还有哪些？", true);
    }

    private void reset(int id) {
        db.update("insert into control_embed_chat_event values(?,?,'CONTEXT_CLEAR','COMPLETE',null,current_timestamp)", id, SESSION);
        index.reset(5,id);
    }
    private void append(int id, int epoch, String text, boolean question) {
        db.update("insert into control_embed_chat_event values(?,?,'MESSAGE',?,?,current_timestamp)",
                id, SESSION, question ? "user" : "assistant",text);
        index.append(5,epoch,id,question);
    }

    @Test
    void newAndEmptySessionsAvoidMessageRangeDeletesWhileClearingPopulatedSessionsStillRemovesTheirIndex() {
        var deletes = new ArrayList<String>();
        var tracking = new JdbcTemplate(db.getDataSource()) {
            @Override public int update(String sql, Object... args) {
                if (sql.stripLeading().toLowerCase(Locale.ROOT).startsWith("delete ")) deletes.add(sql);
                return super.update(sql, args);
            }
        };
        var directory = new PersonalConversationIndex(tracking, new PersonalBusinessIdentity(tracking), json);
        session.setId(6L);
        directory.capture(session, claims);
        directory.reset(6, 10);
        directory.reset(6, 11);
        directory.reset(999, 12); // unindexed session
        assertTrue(deletes.isEmpty(), "first admission must not lock an empty message index range");
        directory.append(6, 11, 13, true);
        assertEquals(1, db.queryForObject("select count(*) from control_personal_conversation_message where embed_id=6", Integer.class));
        directory.reset(6, 14);
        directory.append(6, 11, 15, false); // late completion from the cleared epoch
        directory.append(6, 14, 16, false); // assistant without a question
        assertEquals(1, deletes.size());
        assertEquals(0, db.queryForObject("select count(*) from control_personal_conversation_message where embed_id=6", Integer.class));
        assertEquals(3, db.queryForObject("select count(*) from control_personal_conversation_message where embed_id=5", Integer.class));
        directory.append(6, 14, 17, true);
        assertEquals(17L, db.queryForObject("select event_id from control_personal_conversation_message where embed_id=6", Long.class));
    }

    @Test
    void searchFindsMiddleTurnButNeverWildcardsForeignBindingsOrClearedContent() {
        var grants = access.grants(1, PORTAL, "erp");
        var items = service.list(1, grants, "100%", null, 2).items();
        assertEquals(1, items.size());
        assertEquals("采购退单", items.get(0).title());
        assertEquals("还有哪些？", items.get(0).preview());
        assertTrue(service.list(1, grants, "_",null,2).items().isEmpty());
        assertTrue(service.list(2, grants, "",null,2).items().isEmpty());
        assertTrue(access.grants(2, PORTAL,null).isEmpty());
        assertTrue(access.grants(1, PORTAL,"other").isEmpty());
        assertTrue(access.grants(1, "",null).isEmpty());
        var detail = service.detail(1, grants, SESSION,null,ORIGIN);
        assertEquals(3, detail.messages().size());
        assertEquals("采购单 100% 已提交", detail.messages().get(1).text());
        reset(10);
        append(11,6,"迟到",false);
        assertTrue(service.list(1,grants,"",null,2).items().isEmpty());
        append(12,10,"新对话",true);
        assertTrue(service.list(1,grants,"采购",null,2).items().isEmpty());
        assertThrows(ResponseStatusException.class, () -> service.detail(1,grants,items.get(0).id(),null,ORIGIN));
        assertEquals(1,service.detail(1,grants,SESSION,null,ORIGIN).messages().size());
        db.update("update control_personnel_identity set user_id=2");
        assertTrue(service.list(1,grants,"",null,2).items().isEmpty());
        assertTrue(access.grants(1, PORTAL,null).isEmpty());
        assertTrue(service.list(2,access.grants(2,PORTAL,null),"",null,2).items().isEmpty());
    }

    @Test
    void filteredSearchCountsOnlyVisibleCurrentEpochAcrossPages() {
        var grants = access.grants(1, PORTAL, "erp");
        String other = "embed-" + "2".repeat(32);
        db.update("""
                insert into control_embed_session
                select 6,?,project_code,agent_id,app_id,tenant_id,external_user_id,global_user_id,origin,
                       route,page_key,bridge_actions_json,business_session_id,expires_at,status
                  from control_embed_session where id=5
                """, other);
        session.setId(6L);
        session.setSessionId(other);
        index.capture(session, claims);
        db.update("insert into control_embed_chat_event values(10,?,'CONTEXT_CLEAR','COMPLETE',null,current_timestamp)", other);
        index.reset(6,10);
        db.update("insert into control_embed_chat_event values(11,?,'MESSAGE','user','采购 100% 报表',current_timestamp)", other);
        index.append(6,10,11,true);
        var at = LocalDateTime.of(2026, 12, 25, 10, 30);
        long start = at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        db.update("update control_embed_chat_event set created_at=? where id=9", at);
        db.update("update control_embed_chat_event set created_at=? where id=11", at.plusSeconds(1));
        var filters = new PersonalConversationService.Search(start, start + 2000, true, true);
        var first = service.list(1, grants, "采购 100%", null, 1, filters);
        assertEquals(2L, first.total());
        assertEquals(other, first.items().get(0).sessionId());
        var second = service.list(1, grants, "采购 100%", Long.valueOf(first.nextBefore()), 1, filters);
        assertEquals(2L, second.total());
        assertEquals(SESSION, second.items().get(0).sessionId());
        assertNull(second.nextBefore());
        var until = new PersonalConversationService.Search(start, start + 1000, true, true);
        assertEquals(1L, service.list(1, grants, "采购 100%", null, 1, until).total());
        assertEquals(1, service.list(1, grants, "采购 100%", null, 10).items().size());
        assertEquals(0L, service.list(2, grants, "采购 100%", 10L, 1, filters).total());
        assertEquals(0L, service.list(1, Map.of(), "采购 100%", null, 1, filters).total());
        assertEquals(0L, service.list(1, grants, "采购 _", null, 1, filters).total());
        assertThrows(ResponseStatusException.class, () -> service.list(1, grants, "", null, 1,
                new PersonalConversationService.Search(start, start, false, true)));
        assertThrows(ResponseStatusException.class, () -> service.list(1, grants, "1 2 3 4 5 6", null, 1, filters));
        // Even off-page records are checked against the employee grant before contributing to the count.
        db.update("update control_embed_session set global_user_id='someone-else' where id=6");
        assertThrows(ResponseStatusException.class, () -> service.list(1, grants, "采购", 10L, 1, filters));
        db.update("update control_embed_session set global_user_id='global' where id=6");
        reset(12);
        var afterClear = service.list(1, grants, "采购 100%", 10L, 1, filters);
        assertEquals(1L, afterClear.total());
        assertTrue(afterClear.items().isEmpty());
        verifyNoInteractions(sessions, tokens, turns);
    }

    @Test
    void liveGrantsRequireActiveRolesAgentAndUnambiguousAccount() {
        db.update("update control_external_user_role_binding set status='DISABLED'");
        assertTrue(access.grants(1,PORTAL,null).isEmpty());
        db.update("update control_external_user_role_binding set status='ACTIVE'");
        db.update("insert into control_external_user_binding values(10,'default','erp',3,'worker2','Worker','ACTIVE')");
        assertTrue(access.grants(1,PORTAL,null).isEmpty());
        db.update("delete from control_external_user_binding where id=10");
        when(runtime.listAgents(null,"erp")).thenReturn(ResponseEntity.ok(List.of()));
        assertTrue(access.grants(1,PORTAL,null).isEmpty());
    }

    @Test
    void recomputesTheTenantAndRequiresPortalAttestationEvenOnAnIdenticalRoute() {
        db.update("update control_business_user set tenant_id='north'");
        db.update("update control_external_user_binding set tenant_id='north'");
        db.update("update control_external_user_role_binding set tenant_id='north'");
        assertTrue(access.grants(1,PORTAL,null).isEmpty());
        assertNotNull(index.owner("north","erp","worker","global","helper",List.of("staff")));
        claims.setEmployeePortal(false);
        assertThrows(PlatformEmbedTokenException.class, () -> index.verifyOwner(session,claims));
        session.setTenantId("north");
        session.setId(99L);
        index.capture(session, claims);
        assertEquals("EMBED",db.queryForObject("select source from control_personal_conversation where embed_id=99",String.class));
        index.verifyOwner(session,claims);
        db.update("update control_personnel_identity set user_id=2");
        assertThrows(PlatformEmbedTokenException.class, () -> index.verifyOwner(session,claims));
    }

    @Test
    void delegatedTurnScanTraversesPageBoundariesAndStillEnforcesOwnerAndEpoch() {
        var grants = access.grants(1, PORTAL, "erp");
        db.execute("alter table control_embed_chat_event add trace_id varchar(64)");
        db.update("update control_embed_chat_event set trace_id='ignored' where role='user'");
        db.update("""
                insert into control_embed_chat_event(id,session_id,event_type,role,created_at,trace_id)
                select x,?,'MESSAGE','assistant',current_timestamp,concat('trace-',x)
                from system_range(10,615)
                """,SESSION);
        db.update("insert into control_personal_conversation_message select x,5,6 from system_range(10,615)");
        var turns = new ArrayList<PersonalConversationService.DelegatedTurn>();
        service.forEachDelegatedTurn(1,grants,turns::add);
        assertEquals(606, turns.size());
        assertEquals(606, new HashSet<>(turns).size());
        assertEquals("trace-615", turns.get(0).trace());
        assertEquals("trace-10", turns.get(605).trace());
        turns.clear();
        service.forEachDelegatedTurn(2,grants,turns::add);
        assertTrue(turns.isEmpty());
        db.update("""
                insert into control_embed_chat_event(id,session_id,event_type,role,created_at)
                values(616,?,'CONTEXT_CLEAR','COMPLETE',current_timestamp)
                """, SESSION);
        service.forEachDelegatedTurn(1,grants,turns::add);
        assertTrue(turns.isEmpty());
    }

    @Test
    void waitingAndUntrackedSessionsAreReadableButNotOfferedForTransfer() {
        var grants = access.grants(1,PORTAL,null);
        db.update("insert into control_embed_chat_event values(10,?,'TURN_LEASE','WAITING',null,current_timestamp)", SESSION);
        var reading = service.detail(1,grants,SESSION,null,ORIGIN);
        assertFalse(reading.canResume());
        assertEquals(3,reading.messages().size());
        db.update("update control_embed_chat_event set role='COMPLETE' where id=10");
        assertTrue(service.detail(1,grants,SESSION,null,ORIGIN).canResume());
        db.update("insert into control_embed_chat_event values(11,?,'TURN_TRACKING','INACTIVE',null,current_timestamp)", SESSION);
        assertFalse(service.detail(1,grants,SESSION,null,ORIGIN).canResume());
        db.update("delete from control_embed_chat_event where id in (4,11)");
        assertFalse(service.detail(1,grants,SESSION,null,ORIGIN).canResume());
        verifyNoInteractions(tokens,turns,sessions);
    }

    @Test
    void resumeRequiresFreshRevisionAnIdlePortalAndMatchingLoginAndOrigin() {
        var grants = access.grants(1,PORTAL,null);
        var detail = service.detail(1,grants,SESSION,null,ORIGIN);
        assertTrue(detail.canResume());
        assertFalse(service.detail(1,grants,SESSION,null,"https://other.example").canResume());
        String id = detail.conversation().id();
        when(tokens.verify("valid")).thenReturn(claims);
        when(sessions.requireActiveSessionForNavigationRebind(SESSION, claims)).thenReturn(session);
        when(turns.idleSnapshot(session)).thenThrow(new IllegalStateException("busy"))
                .thenReturn(new PlatformEmbedTurnLeaseService.IdleSnapshot(6, 9));
        assertThrows(ResponseStatusException.class, () -> service.resume(1,grants,id,detail.revision(),ORIGIN,"valid"));
        service.resume(1,grants,id,detail.revision(),ORIGIN,"valid");
        verify(sessions).rebindBridgeAfterNavigation(session,claims,null,"new","/my/ai-tools",List.of(),null);
        assertThrows(ResponseStatusException.class, () -> service.resume(1,grants,id,detail.revision(),ORIGIN,"valid"));
        db.update("update control_embed_session set business_session_id='other'");
        assertFalse(service.detail(1,grants,SESSION,null,ORIGIN).canResume());
        db.update("update control_external_user_binding set id=50");
        assertThrows(PlatformEmbedTokenException.class, () -> index.verifyOwner(session, claims));
        assertTrue(service.list(1,access.grants(1,PORTAL,null),"",null,2).items().isEmpty());
    }
}

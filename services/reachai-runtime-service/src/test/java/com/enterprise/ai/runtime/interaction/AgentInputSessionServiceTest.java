package com.enterprise.ai.runtime.interaction;

import com.enterprise.ai.runtime.execution.RuntimeInteractionEventMapper;
import com.enterprise.ai.runtime.execution.RuntimeInteractionExpiryProcessor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionExpiryTracePort;
import com.enterprise.ai.runtime.execution.RuntimeInteractionSessionMapper;
import com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.enterprise.ai.runtime.execution.AgentInputSessionService.InputException;
import com.enterprise.ai.runtime.execution.AgentInputSessionService.Owner;
import com.enterprise.ai.runtime.execution.interaction.ReadArguments;
import com.enterprise.ai.runtime.interaction.a2ui.AgentSurface;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentInputSessionServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final String id = AgentInputSessionService.newId();
    private final Owner owner = new Owner("agent", 55L, "chat",
            WorkflowExecutionIdentity.fromEmbedSession("tenant", 16L, "erp", "employee"), 16L, "erp");
    private final RuntimeInteractionExpiryTracePort trace = mock(RuntimeInteractionExpiryTracePort.class);
    private RuntimeQueryTestDatabase db;
    private RuntimeInteractionSessionMapper sessions;
    private RuntimeInteractionExpiryProcessor expiry;
    private AgentInputSessionService service;

    @BeforeEach
    void start() throws Exception {
        db = new RuntimeQueryTestDatabase(List.of("runtime_interaction_session", "runtime_interaction_event"),
                RuntimeInteractionSessionMapper.class, RuntimeInteractionEventMapper.class);
        sessions = db.mapper(RuntimeInteractionSessionMapper.class);
        var records = new RuntimeWorkflowInteractionSessionService(sessions, db.mapper(RuntimeInteractionEventMapper.class), json);
        expiry = new RuntimeInteractionExpiryProcessor(sessions, records, trace, mock(RuntimeSupervisorApprovalService.class));
        service = new AgentInputSessionService(sessions, records, expiry,
                new DataSourceTransactionManager(db.jdbc().getDataSource()), 90);
    }

    @AfterEach
    void stop() {
        db.close();
    }

    @Test
    void formWaitsThirtyMinutesUnlessTheServerSpecifiesAnotherWindow() throws Exception {
        form();
        var row = sessions.selectById(id);
        assertEquals(1800, service.activeUiRequest(owner, id).get("ttlSeconds"));
        assertEquals(row.getCreateTime().plusMinutes(30), row.getExpiresAt());
        assertNull(row.getResumeDeadlineAt());
        assertTrue(expiry.findExpiredCandidates(row.getCreateTime().plusMinutes(29), 10).isEmpty());
        assertEquals(1, expiry.findExpiredCandidates(row.getExpiresAt(), 10).size());

        for (int minutes : List.of(30, 45)) {
            var another = AgentInputSessionService.newId();
            var input = AgentSurface.ask(another, json.readTree("""
                    {"title":"需要数量","fields":[{"key":"count","label":"数量","type":"integer"}]}
                    """), null, java.util.Map.of(), false);
            var request = new LinkedHashMap<>(input.request());
            if (minutes == 30) request.remove("ttlSeconds");
            else request.put("ttlSeconds", minutes * 60);
            bindCount(input);
            save(new AgentSurface.Input(request, input.binding()));
            var saved = sessions.selectById(another);
            assertEquals(saved.getCreateTime().plusMinutes(minutes), saved.getExpiresAt());
        }
    }

    @Test
    void bindsAChoiceToTheExactButtonAndNeverReturnsThePrivateMapping() throws Exception {
        var input = AgentSurface.ask(id, json.readTree("""
                {"title":"请选择客户","labelPath":"/label","valuePath":"/id","valueKey":"client"}
                """), json.readTree("""
                [{"label":"客户甲","id":"internal-id-a"},{"label":"客户乙","id":"internal-id-b"}]
                """), java.util.Map.of(), false);
        ReadArguments.bind(input.binding(), json.createObjectNode(),
                Map.of("properties", Map.of("client", Map.of("type", "string"))), "CAPABILITY");
        save(input);
        assertEquals(input.request(), service.activeUiRequest(owner, id));
        assertEquals(1800, input.request().get("ttlSeconds"));
        assertFalse(service.activeUiRequest(owner, id).toString().contains("internal-id-"));
        String ref = json.valueToTree(input.request()).at("/extension/a2ui/messages/0/createSurface/components/4/action/event/context/choiceRef").asText();
        assertFalse(ref.isEmpty());
        invalid(submit("choice2", Map.of("choiceRef", ref)));
        invalid(submit("choice1", Map.of("choiceRef", "internal-id-a")));
        invalid(submit("choice1", Map.of("choiceRef", ref, "agentId", "x")));
        var submit = submit("choice1", Map.of("choiceRef", ref));
        Map<String, Object> receipt = service.resume(owner, id, submit, reply -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals("trace", reply.traceId());
            assertEquals("RESUMING", sessions.selectById(id).getStatus());
            assertEquals(Map.of("client", "internal-id-a"), AgentUiTurn.restore(reply.continuation(), reply.values()).parameters());
            return Map.of("success", true, "answer", "完成", "steps", List.of("private"),
                    "metadata", Map.of("debug", "private", "traceId", "trace"));
        });
        assertEquals(Map.of("success", true, "answer", "完成", "metadata", Map.of("traceId", "trace")), receipt);
        assertTrue(service.activeUiRequest(owner, id).isEmpty());
        assertEquals(receipt, service.resume(owner, id, submit, reply -> fail("replayed action dispatched")));
        assertEquals("COMPLETED", sessions.selectById(id).getStatus());
        assertFalse(sessions.selectById(id).getResultJson().contains("private"));
        assertFalse(db.jdbc().queryForList("select payload_json from runtime_interaction_event").toString().contains(ref));
        assertEquals("AGENT_INPUT_CONFLICT", error(owner, with(submit, "idempotencyKey", "other")));
    }

    @Test
    void rejectsCrossScopeAndVersionAccessIncludingOnReplay() throws Exception {
        form();
        var request = submit("submit", Map.of("count", "9"));
        var others = List.of(
                new Owner("other", 55L, "chat", owner.identity(), 16L, "erp"),
                new Owner("agent", 56L, "chat", owner.identity(), 16L, "erp"),
                new Owner("agent", 55L, "other", owner.identity(), 16L, "erp"),
                new Owner("agent", 55L, "chat", WorkflowExecutionIdentity.fromEmbedSession("other", 16L, "erp", "employee"), 16L, "erp"),
                new Owner("agent", 55L, "chat", WorkflowExecutionIdentity.fromEmbedSession("tenant", 17L, "erp", "employee"), 17L, "erp"),
                new Owner("agent", 55L, "chat", WorkflowExecutionIdentity.fromEmbedSession("tenant", 16L, "other", "employee"), 16L, "other"),
                new Owner("agent", 55L, "chat", WorkflowExecutionIdentity.fromEmbedSession("tenant", 16L, "erp", "other"), 16L, "erp"),
                new Owner("agent", 55L, "chat", WorkflowExecutionIdentity.fromAgent("tenant", 16L, "erp", "employee"), 16L, "erp"));
        for (var other : others) {
            assertTrue(service.activeUiRequest(other, id).isEmpty());
            assertEquals("AGENT_INPUT_FORBIDDEN", error(other, request));
        }
        assertThrows(InputException.class, () -> new Owner("agent", 55L, "chat",
                WorkflowExecutionIdentity.fromAgent("tenant", 16L, "erp", null), 16L, "erp"));
        assertThrows(InputException.class, () -> new Owner("agent", 55L, "chat", owner.identity(), 17L, "erp"));
        assertEquals("AGENT_INPUT_FORBIDDEN", error(owner, with(request, "sessionId", "other")));
        assertEquals("WAITING_USER", sessions.selectById(id).getStatus());
        service.resume(owner, id, request, reply -> Map.of("answer", "ok"));
        assertEquals("AGENT_INPUT_FORBIDDEN", error(others.get(0), request));
    }

    @Test
    void verifiedEmbedRolesBindHistorySubmissionAndReplayRegardlessOfOrderOrDuplicates() throws Exception {
        var original = embedOwner("reader", "support", "reader");
        var equivalent = embedOwner("support", "reader");
        var revoked = embedOwner("support");
        var input = AgentSurface.ask(id, json.readTree("""
                {"title":"请选择客户","labelPath":"/label","valuePath":"/id","valueKey":"client"}
                """), json.readTree("""
                [{"label":"客户甲","id":"a"},{"label":"客户乙","id":"b"}]
                """), java.util.Map.of(), false);
        ReadArguments.bind(input.binding(), json.createObjectNode(),
                Map.of("properties", Map.of("client", Map.of("type", "string"))), "CAPABILITY");
        service.create(original, "trace", input.request(), Map.of("binding", input.binding()));
        assertEquals(input.request(), service.activeUiRequest(equivalent, id));
        assertTrue(service.activeUiRequest(revoked, id).isEmpty());
        assertTrue(service.activeUiRequest(owner, id).isEmpty());
        String ref = json.valueToTree(input.request()).at(
                "/extension/a2ui/messages/0/createSurface/components/4/action/event/context/choiceRef").asText();
        var request = submit("choice1", Map.of("choiceRef", ref));
        assertEquals("AGENT_INPUT_FORBIDDEN", error(revoked, request));
        var receipt = service.resume(equivalent, id, request, reply -> Map.of("answer", "客户甲"));
        assertEquals("AGENT_INPUT_FORBIDDEN", error(revoked, request));
        assertEquals(receipt, service.resume(original, id, request, reply -> fail("dispatched twice")));
    }

    private Owner embedOwner(String... roles) {
        return new Owner("agent", 55L, "chat",
                WorkflowExecutionIdentity.fromEmbedSession("tenant", 16L, "erp", "employee", List.of(roles)), 16L, "erp");
    }

    @Test
    void invalidSubmissionsDoNotConsumeTheWaitOrProduceAuditPayloads() throws Exception {
        form();
        invalid(submit("cancel", Map.of()));
        invalid(submit("submit", Map.of("count", "1", "extra", "x")));
        invalid(submit("submit", Map.of()));
        invalid(submit("submit", Map.of("count", " ")));
        invalid(submit("submit", Map.of("count", 5)));
        invalid(submit("submit", Map.of("count", "5".repeat(501))));
        invalid(submit("submit", Map.of("count", "2.5")));
        invalid(submit("submit", Map.of("count", Map.of("@path", "/values/count"))));
        invalid(event("submit", "submit", Map.of("count", "1"), "other"));
        invalid(event("confirm", "submit", Map.of("count", "1"), id));
        invalid(event("cancel", "cancel", Map.of("count", "1"), id));
        assertEquals(1, db.jdbc().queryForObject("select count(*) from runtime_interaction_event", Integer.class));
        var result = service.resume(owner, id, submit("submit", Map.of("count", "20")), reply -> {
            assertEquals(Map.of("count", "20"), reply.values());
            return Map.of("success", true);
        });
        assertEquals(Boolean.TRUE, result.get("success"));
        assertEquals("AGENT_INPUT_CONFLICT", error(owner, submit("submit", Map.of("count", "21"))));
    }

    @Test
    void cancelWithoutA2uiAndReplayFinishOnce() throws Exception {
        form();
        Map<String, Object> cancel = Map.of("uiSubmit", Map.of("action", "cancel", "values", Map.of()));
        var result = service.resume(owner, id, cancel, reply -> {
            assertTrue(reply.cancelled());
            assertTrue(reply.values().isEmpty());
            return Map.of("answer", "已取消");
        });
        assertEquals("CANCELLED", sessions.selectById(id).getStatus());
        assertEquals(result, service.resume(owner, id, cancel, reply -> fail("cancelled twice")));
        assertEquals("AGENT_INPUT_CONFLICT", error(owner, submit("submit", Map.of("count", "9"))));
    }

    @Test
    void changedEngineReportsCancellationAndReplaysTheSameReceipt() throws Exception {
        form();
        var request = submit("submit", Map.of("count", "9"));
        var response = service.resume(owner, id, request, reply -> {
            assertFalse(reply.cancelled());
            return Map.of("success", true, "answer", "运行引擎已变更，请重新发起查询。",
                    "metadata", Map.of("code", "AGENT_INPUT_CANCELLED", "interactionPending", false));
        });
        assertEquals("CANCELLED", sessions.selectById(id).getStatus());
        assertEquals(response, service.resume(owner, id, request, reply -> fail("dispatched after engine change")));
        assertTrue(service.activeUiRequest(owner, id).isEmpty());
    }

    @Test
    void cancellingWithTheSurfaceButtonDoesNotForwardAnyUserValues() throws Exception {
        form();
        var request = event("cancel", "cancel", Map.of(), id);
        var response = service.resume(owner, id, request, reply -> {
            assertTrue(reply.cancelled());
            assertTrue(reply.values().isEmpty());
            return Map.of("success", true, "answer", "已取消");
        });
        assertEquals(response, service.resume(owner, id, request, reply -> fail("dispatched twice")));
        assertEquals("CANCELLED", sessions.selectById(id).getStatus());
    }

    @Test
    void onlyOneConcurrentSubmissionCanDispatchAndAnExpiredResumeRejectsLateResults() throws Exception {
        form();
        var request = submit("submit", Map.of("count", "9"));
        CountDownLatch dispatched = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        var pending = CompletableFuture.supplyAsync(() -> assertThrows(InputException.class, () ->
                service.resume(owner, id, request, reply -> {
                    calls.incrementAndGet();
                    dispatched.countDown();
                    try {
                        assertTrue(release.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException ex) {
                        throw new AssertionError(ex);
                    }
                    return Map.of("success", true);
                })));
        try {
            assertTrue(dispatched.await(10, TimeUnit.SECONDS));
            assertEquals("AGENT_INPUT_CONFLICT", error(owner, request));
            LocalDateTime later = LocalDateTime.now().plusMinutes(2);
            var candidates = expiry.findExpiredCandidates(later, 5);
            assertEquals(1, candidates.size());
            assertTrue(expiry.expireOne(candidates.get(0), later));
            assertFalse(expiry.expireOne(candidates.get(0), later));
            verify(trace).expireAgentInputResume("trace", id, later);
        } finally {
            release.countDown();
        }
        assertEquals("AGENT_INPUT_RESUME_TIMEOUT", pending.get(10, TimeUnit.SECONDS).code());
        assertEquals(1, calls.get());
        assertEquals("EXPIRED", sessions.selectById(id).getStatus());
        assertEquals("AGENT_INPUT_RESUME_TIMEOUT", error(owner, request));
        assertTrue(service.activeUiRequest(owner, id).isEmpty());
        assertTrue(sessions.selectById(id).getResultJson().contains("UNKNOWN"));
    }

    @Test
    void onlyAnOwnedUnclaimedExpiryIsReportedAfterTheWaitingTransitionCommits() throws Exception {
        form();
        db.jdbc().update("update runtime_interaction_session set expires_at=? where id=?", LocalDateTime.now().minusDays(1), id);
        var wrongVersion = new Owner("agent", 56L, "chat", owner.identity(), 16L, "erp");
        assertTrue(service.activeUiRequest(wrongVersion, id).isEmpty());
        assertTrue(service.activeUiRequest(embedOwner("changed"), id).isEmpty());
        assertEquals("WAITING_USER", sessions.selectById(id).getStatus());
        assertEquals("AGENT_INPUT_EXPIRED", assertThrows(InputException.class, () -> service.activeUiRequest(owner, id)).code());
        assertEquals("EXPIRED", sessions.selectById(id).getStatus());
        assertNull(sessions.selectById(id).getResumeDeadlineAt());
        assertEquals("AGENT_INPUT_EXPIRED", assertThrows(InputException.class, () -> service.activeUiRequest(owner, id)).code());
        assertTrue(service.activeUiRequest(wrongVersion, id).isEmpty());
        assertTrue(service.activeUiRequest(embedOwner("changed"), id).isEmpty());
        assertEquals("AGENT_INPUT_EXPIRED", error(owner, submit("submit", Map.of("count", "2"))));
        verify(trace).expireWaitingInteraction(eq("trace"), eq(id), any());
    }

    @Test
    void engineFailureLeavesNoRetryAndNoInternalErrorInResponse() throws Exception {
        form();
        var request = submit("submit", Map.of("count", "2"));
        var failure = assertThrows(InputException.class, () -> service.resume(owner, id, request, reply -> {
            throw new IllegalStateException("private details");
        }));
        assertEquals("AGENT_INPUT_RESUME_FAILED", failure.code());
        assertFalse(failure.getMessage().contains("private details"));
        assertEquals("FAILED", sessions.selectById(id).getStatus());
        assertEquals("AGENT_INPUT_RESUME_FAILED", error(owner, request));
    }

    @Test
    void typedMonthRemainsBoundAfterDatabaseRoundTripAndInvalidSubmissionsStayOpen() throws Exception {
        var turn = new AgentUiTurn(service,owner,null,null,null,true);
        var months = java.util.stream.IntStream.range(0,35)
                .mapToObj(i -> java.time.YearMonth.of(2023,1).plusMonths(i).toString()).toList();
        turn.received(json,Map.of("data",months));
        var spec = json.readTree("""
              {"title":"选择期间","itemsPath":"/data","labelPath":"","valuePath":"","valueKey":"date",
               "fields":[{"key":"details","label":"展开明细"},{"key":"name","label":"查询姓名"}]}
              """);
        var schema = json.readValue("""
              {"properties":{"date":{"type":"string"},"details":{"type":"boolean"},
                "name":{"type":"string","x-reachai-visibleWhen":{"key":"details","value":true}}}}
              """, Map.class);
        var request = turn.ask("engine","trace","查看有数据的期间",
                new AgentUiTurn.Target("CAPABILITY","periods","3"),spec,0,schema, null);
        String surface = (String)request.get("interactionId");
        var hints = json.valueToTree(service.activeUiRequest(owner,surface)).at("/extension/typedInput/fields");
        assertEquals(35,hints.at("/2/options").size());
        var ref = hints.at("/2/options/34/value").textValue();
        for (var bad : List.of(Map.of("date","2025-11","name","","details","false"),
                Map.of("date",ref,"name","隐藏字段","details","false"),Map.of("date",ref,"name","","details","true"))) {
            assertEquals("AGENT_INPUT_INVALID",assertThrows(InputException.class,() -> service.resume(owner,surface,
                    event("submit","submit",Map.copyOf(bad),surface),r -> fail())).code());
            assertEquals("WAITING_USER",sessions.selectById(surface).getStatus());
        }
        var submit = event("submit","submit",Map.of("date",ref,"details","false","name",""),surface);
        var done = service.resume(owner,surface,submit,reply -> {
            assertEquals(Map.of("date","2025-11","details",false),
                    AgentUiTurn.restore(reply.continuation(),reply.values()).parameters());
            return Map.of("success",true,"answer","done");
        });
        assertEquals(done, service.resume(owner,surface,submit,reply -> fail("duplicate dispatch")));
    }

    private void form() throws Exception {
        var input = AgentSurface.ask(id, json.readTree("""
                {"title":"需要数量","fields":[{"key":"count","label":"数量","type":"integer"}]}
                """), null, java.util.Map.of(), false);
        bindCount(input);
        save(input);
    }

    private void bindCount(AgentSurface.Input input) {
        ReadArguments.bind(input.binding(), json.createObjectNode(),
                Map.of("properties", Map.of("count", Map.of("type", "integer"))), "CAPABILITY");
    }

    private void save(AgentSurface.Input input) {
        service.create(owner, "trace", input.request(), Map.of("binding", input.binding(), "workflowCalls", 0,
                "kind", "CAPABILITY", "name", "erp:products", "revision", "r1"));
    }

    private String error(Owner caller, Map<String, Object> request) {
        return assertThrows(InputException.class, () -> service.resume(caller, id, request,
                reply -> fail("untrusted or duplicate interaction dispatched"))).code();
    }

    private void invalid(Map<String, Object> request) {
        assertEquals("AGENT_INPUT_INVALID", error(owner, request));
        assertEquals("WAITING_USER", sessions.selectById(id).getStatus());
    }

    private Map<String, Object> submit(String source, Map<String, Object> context) {
        return event("submit", source, context, id);
    }

    private Map<String, Object> event(String name, String source, Map<String, Object> context, String surface) {
        var action = Map.of("name", name, "surfaceId", surface, "sourceComponentId", source,
                "timestamp", "2026-12-22T11:15:00Z", "context", context);
        return Map.of("idempotencyKey", "attempt", "sessionId", "chat", "uiSubmit",
                Map.of("action", name, "values", Map.of("a2ui", Map.of("version", "1.0", "action", action))));
    }

    private static Map<String, Object> with(Map<String, Object> values, String key, Object value) {
        Map<String, Object> result = new LinkedHashMap<>(values);
        result.put(key, value);
        return result;
    }

    @Test
    void returnedReadFailureIsNotACompletedQueryAndCannotBeRedispatched() throws Exception {
        form();
        var request = submit("submit", Map.of("count","2"));
        var failure = Map.<String,Object>of("success", false, "metadata", Map.of("code","AGENT_INPUT_QUERY_FAILED"));
        assertEquals(failure, service.resume(owner, id, request, reply -> failure));
        assertEquals("FAILED", sessions.selectById(id).getStatus());
        assertEquals("FAILED", db.jdbc().queryForObject("select event_type from runtime_interaction_event order by id desc limit 1", String.class));
        assertEquals(failure, service.resume(owner,id,request,reply -> fail("repeat")));
    }

    @Test
    void selectionKeepsFixedFiltersAndBindsAdditionalFieldsOnTheSameButton() throws Exception {
        var turn = new AgentUiTurn(service, owner, null, null, null, false);
        turn.received(json,List.of(Map.of("name","西","id",1),Map.of("name","东","id",2)));
        var spec = json.readTree("""
            {"title":"选择场地","valueKey":"venueId","labelPath":"/name","valuePath":"/id",
             "arguments":{"day":"2026-12-24"},"fields":[{"key":"people","type":"integer","label":"人数"}]}
            """);
        var schema = json.readValue("""
            {"type":"object","required":["day","venueId","people"],"properties":{
              "day":{"type":"string"},"venueId":{"type":"integer"},"people":{"type":"integer","minimum":1}}}
            """,Map.class);
        var request = turn.ask("engine", "trace","查明天排班",new AgentUiTurn.Target("CAPABILITY","calendar","v1"),spec,0,schema, null);
        var surface = (String)request.get("interactionId");
        var ref = json.valueToTree(request).findValue("choiceRef").textValue();
        assertFalse(request.toString().contains("2026-12-24"));
        for (var invalid : List.of(Map.of("choiceRef",ref,"people","0"),Map.of("choiceRef",ref,"people","2","day","later"))) {
            assertEquals("AGENT_INPUT_INVALID",assertThrows(InputException.class,()->service.resume(owner,surface,
                    event("submit","choice1",Map.copyOf(invalid),surface),r->fail())).code());
            assertEquals("WAITING_USER",sessions.selectById(surface).getStatus());
        }
        var submitted = event("submit","choice1",Map.of("choiceRef",ref,"people","3"),surface);
        service.resume(owner,surface,submitted,reply -> {
            var query = AgentUiTurn.restore(reply.continuation(),reply.values());
            assertEquals("2026-12-24",query.parameters().get("day"));
            assertEquals(1,query.parameters().get("venueId"));
            assertEquals(3L,query.parameters().get("people"));
            return Map.of("success",true,"answer","done");
        });
        assertEquals(true,service.receipt(owner,surface,submitted).get("success"));
        assertThrows(InputException.class,()->service.receipt(owner,surface,with(submitted,"idempotencyKey","different")));
    }

}

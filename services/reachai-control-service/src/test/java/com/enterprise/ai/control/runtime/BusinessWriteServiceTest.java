package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.common.agent.BusinessWriteContract;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.runtime.BusinessWriteExecutor.*;
import com.enterprise.ai.control.runtime.BusinessWriteService.*;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.WritePolicy;
import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class BusinessWriteServiceTest {
    @EnableTransactionManagement static class Transactions {}
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private final BusinessWriteExecutor executor = mock(BusinessWriteExecutor.class);
    private final BusinessWriteReviewAccess review = mock(BusinessWriteReviewAccess.class);
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final BusinessApplicationDirectory apps = mock(BusinessApplicationDirectory.class);
    private final AtomicLong clock = new AtomicLong(123456789L);
    private BusinessWriteService service;
    private JdbcTemplate db;
    private final Step erp = step(11, "erp");
    private final Step wms = step(12, "wms");
    private final Step notify = step(13, "notify");
    private final Draft draft = new Draft("request-00000001","returns","7",List.of(erp,wms,notify));
    private final Receipt ok = new Receipt("SUCCEEDED","OK","run","trace","order-1");
    private final PlatformAuthenticatedSession owner = session(9);
    private final PlatformAuthenticatedSession reviewer = session(20);

    private static Step step(long id, String code) {
        return new Step(id,code,"CAPABILITY",code+":submit","%064x".formatted(id), Map.of("order","secret-"+code));
    }
    private static PlatformAuthenticatedSession session(long user) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(user,"test","test"),"session",null,
                List.of(),List.of(),List.of());
    }
    @BeforeEach void setup() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        db = new JdbcTemplate(source);
        var schema = new SchemaManager(DatabaseVendor.MYSQL);
        for (var table : List.of("control_business_write_plan", "control_business_write_target")) {
            db.execute(schema.mysqlTableDdl(table).split(" ENGINE=")[0]);
        }
        var cipher = new PlatformAiApprovalCipher("local-test",Base64.getEncoder().encodeToString(new byte[32]));
        context.register(Transactions.class);
        context.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(source));
        context.registerBean(BusinessWriteStore.class, () -> new BusinessWriteStore(db, cipher, new ObjectMapper()));
        context.refresh();
        service = restart();
        when(apps.mayUse(anyLong(),any())).thenReturn(true);
        when(runtime.getAgent("returns")).thenReturn(ResponseEntity.ok(Map.of("id","returns","enabled",true,"activeConfigVersionId",7)));
        when(executor.options(9L,"returns","7")).thenReturn(draft.steps().stream().map(s -> new Option(
                s.projectId(),s.projectCode(),s.sourceKind(),s.sourceRef(),s.sourceRef(),s.version(),"{}",WritePolicy.CONFIRM_APPROVAL_RESUME, null)).toList());
        when(executor.preflight(eq(9L),eq("returns"),eq("7"),any())).thenReturn("current");
        when(review.current(eq(20L),anyString())).thenReturn(true);
        when(review.permits(anyList(),anyString())).thenReturn(true);
        when(executor.execute(eq(9L),eq("returns"),eq("7"),any(),eq("current"),anyString(),any())).thenReturn(ok);
    }
    @AfterEach void close() { context.close(); }
    private BusinessWriteService restart() {
        return new BusinessWriteService(context.getBean(BusinessWriteStore.class),executor,apps,runtime,review) {
            @Override long now() { return clock.get(); }
        };
    }

    private View act(View plan, String action) {
        return service.action(owner, plan.id(), new Action(plan.revision(),action,null,null));
    }
    private View decide(View plan, int index, String action, String evidence) {
        service.action(reviewer, plan.id(), new Action(plan.revision(),action,index,evidence));
        return service.get(owner,plan.id(),null);
    }
    private View ready() {
        var p = act(service.create(9,draft),"CONFIRM");
        for (int i=0; i<3; i++) p = decide(p,i,"APPROVE",null);
        assertEquals("READY",p.state());
        return p;
    }

    @Test void personalWorkCountsEveryAuthorizedPendingStepAndMovesDenialToOwnerReports() {
        clock.set(System.currentTimeMillis());
        var store = context.getBean(BusinessWriteStore.class);
        var mine = new BusinessWriteWorkSource(store, apps);
        var approvals = new BusinessReviewWorkSource(store, review);
        var grants = List.of(new PlatformPermissionGrant("*", "GLOBAL", "*"));
        var manager = new PlatformAuthenticatedSession(reviewer.user(), "session", null, List.of(), List.of("*"), grants);
        var self = new PlatformAuthenticatedSession(owner.user(), "session", null, List.of(), List.of("*"), grants);
        var draftView = service.create(9, draft);
        assertEquals("todo", mine.load(owner).get(0).state());
        var submitted = act(draftView, "CONFIRM");
        assertEquals("follow", mine.load(owner).get(0).state());
        assertTrue(approvals.load(self).isEmpty());
        assertTrue(approvals.load(reviewer).isEmpty());
        var items = approvals.load(manager);
        assertEquals(List.of("0", "1", "2"), items.stream().map(i -> i.step()).toList());
        assertFalse(items.toString().contains("secret-"));
        when(review.current(20L, "notify")).thenReturn(false);
        var approved = decide(submitted, 0, "APPROVE", null);
        assertEquals(List.of("1"), approvals.load(manager).stream().map(i -> i.step()).toList());
        decide(approved, 1, "DENY", null);
        assertTrue(approvals.load(manager).isEmpty());
        var result = mine.load(owner).get(0);
        assertEquals("done", result.state());
        assertTrue(result.report());
        assertEquals("已驳回", result.status());
    }

    private Option option(Step s, WritePolicy policy) {
        return new Option(s.projectId(), s.projectCode(), s.sourceKind(), s.sourceRef(), s.sourceRef(), s.version(), "{}", policy, null);
    }

    @Test void encryptedPayloadMissingWritePolicyIsRejected() throws Exception {
        var mapper = new ObjectMapper();
        var plan = service.create(9,draft);
        var store = context.getBean(BusinessWriteStore.class);
        var original = store.get(plan.id());
        var data = (com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(original.data());
        data.remove("entry");
        for (var item : data.path("steps")) ((com.fasterxml.jackson.databind.node.ObjectNode)item).remove("policy");
        assertThrows(com.fasterxml.jackson.core.JsonProcessingException.class,
                () -> mapper.treeToValue(data, BusinessWriteStore.Data.class));
        assertThrows(ResponseStatusException.class, () -> act(plan,"DIRECT"));
    }

    @Test void mixedPoliciesAreFrozenAndAutoDispatchWaitsForEveryRequiredApproval() {
        when(executor.options(9L,"returns","7")).thenReturn(List.of(option(erp,WritePolicy.DIRECT),
                option(wms,WritePolicy.CONFIRM_APPROVAL),option(notify,WritePolicy.APPROVAL)));
        var prepared = service.create(9,draft);
        assertEquals("CONFIRM",prepared.nextAction());
        assertThrows(ResponseStatusException.class, () -> act(prepared,"SUBMIT"));
        assertThrows(ResponseStatusException.class, () -> act(prepared,"DIRECT"));
        var submitted = act(prepared,"CONFIRM");
        assertThrows(ResponseStatusException.class, () -> decide(submitted,0,"APPROVE",null));
        assertThrows(ResponseStatusException.class, () -> service.get(reviewer, submitted.id(), "erp"));
        var partly = decide(submitted,1,"APPROVE",null);
        verify(executor,never()).execute(anyLong(),any(),any(),any(),any(),any(),any());
        service = restart();
        assertEquals("COMPLETED",decide(partly,2,"APPROVE",null).state());
        verify(executor,times(3)).execute(eq(9L),any(),any(),any(),any(),any(),any());
    }

    @Test void conditionsAreVerifiedBeforeCreatingApprovingAndDispatchingAndNoStaleApprovalCanResume() {
        var step = new Option(erp.projectId(),erp.projectCode(),erp.sourceKind(),erp.sourceRef(),
                erp.sourceRef(),erp.version(),"{}",WritePolicy.APPROVAL_RESUME,"数量必须等于正缺口");
        when(executor.options(9L,"returns","7")).thenReturn(List.of(step));
        var request = new Draft(draft.requestId(),"returns","7",List.of(erp));
        var changed = new ResponseStatusException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY);
        when(executor.preflight(9L,"returns","7",erp)).thenThrow(changed).thenReturn("current");
        assertThrows(ResponseStatusException.class, () -> service.create(9,request));
        assertEquals(0,db.queryForObject("select count(*) from control_business_write_plan",Integer.class));
        var review = act(service.create(9,request),"SUBMIT");
        assertEquals(step.condition(),review.steps().get(0).condition());
        when(executor.preflight(9L,"returns","7",erp)).thenReturn("changed","current");
        var stopped = decide(review,0,"APPROVE",null);
        assertEquals("BLOCKED",stopped.state());
        assertThrows(ResponseStatusException.class, () -> act(stopped,"EXECUTE"));
        var resubmitted = act(act(stopped,"RESUBMIT"),"SUBMIT");
        var ready = decide(resubmitted,0,"APPROVE",null);
        when(executor.preflight(9L,"returns","7",erp)).thenThrow(changed);
        var drifted = act(ready,"EXECUTE");
        assertEquals("BLOCKED",drifted.state());
        assertTrue(drifted.history().stream().anyMatch(e -> e.action().equals("CONDITION_STOPPED")));
        verify(executor,never()).execute(anyLong(),any(),any(),any(),any(),any(),any());
    }

    @Test void projectHostConfirmsAndResumesOneTargetOrderUsingOnlyTheTargetEmployee() {
        var identity = mock(PersonalBusinessIdentity.class);
        var gateway = mock(BusinessWriteGateway.class);
        var acl = mock(ControlToolAclDecisionService.class);
        var grants = mock(InternalToolDirectory.class);
        var account = new BusinessUserSyncService.BusinessSystemAccount("purchase","buyer-7","employee",List.of("buyer"));
        var target = new PersonalBusinessIdentity.Target("tenant-2",71L,account);
        when(identity.resolve(9L,"purchase")).thenReturn(new PersonalBusinessIdentity.Resolution(target,null));
        when(acl.decide(List.of("buyer"),15L,"purchase","TOOL","purchase:order")).thenReturn("ALLOW");
        var tool = new McpToolProjection("save","采购申请", """
                {"type":"object","properties":{"quantity":{"type":"integer","minimum":1}},"required":["quantity"]}
                """, McpPublicationItemKind.CAPABILITY,"purchase:order",null,"WRITE","c".repeat(64),"WRITE",1);
        var write = new InternalToolDirectory.Write(15L,"purchase",8,"a".repeat(64),tool,"e".repeat(64),
                WritePolicy.CONFIRM_APPROVAL_RESUME,Set.of("PROJECT_EMBED"), null);
        when(grants.writes("returns","7",null)).thenReturn(List.of(write));
        when(grants.selectedWrite("returns","7","purchase","CAPABILITY","purchase:order")).thenReturn(Optional.of(write));
        when(gateway.preflight(eq(target),any())).thenReturn(new BusinessWriteContract.Reply("READY","OK","d".repeat(64),null,null));
        when(gateway.execute(eq(target),any())).thenAnswer(invocation -> {
            BusinessWriteContract.Command command = invocation.getArgument(1);
            return new BusinessWriteContract.Reply("SUCCEEDED","OK",null,"41",BusinessWriteContract.traceId(command.executionId()));
        });
        var actual = new BusinessWriteExecutor(apps,identity,grants,acl,gateway,new ObjectMapper());
        var api = new BusinessWriteService(context.getBean(BusinessWriteStore.class),actual,apps,runtime,review);
        var host = new Entry(9L,"returns","7","PROJECT_EMBED","erp","session-1");
        var option = api.catalog(host).options().get(0);
        var step = new Step(15L,"purchase","CAPABILITY","purchase:order",option.version(),Map.of("quantity",3));
        var command = new Draft("purchase-request-001","returns","7",List.of(step));
        var preview = api.create(host, command);
        assertEquals("CONFIRM",preview.nextAction());
        assertEquals(preview.id(),api.create(host,command).id());
        assertThrows(ResponseStatusException.class,() -> api.get(
                new Entry(9L,"returns","7","PROJECT_EMBED","erp","session-2"),preview.id()));
        var pending = api.action(host,preview.id(),new Action(preview.revision(),"CONFIRM",null,null));
        assertEquals("REVIEW",pending.state());
        api.action(reviewer,pending.id(),new Action(pending.revision(),"APPROVE",0,null));
        var ready = api.get(host,pending.id());
        assertEquals("EXECUTE",ready.nextAction());
        var execute = new Action(ready.revision(),"EXECUTE",null,null);
        verify(gateway,never()).execute(any(),any());
        assertThrows(ResponseStatusException.class,() -> api.action(owner,ready.id(),execute));
        assertEquals("COMPLETED",api.action(host,ready.id(),execute).state());
        assertThrows(ResponseStatusException.class,() -> api.action(host,ready.id(),execute));
        verify(gateway,times(1)).execute(eq(target),argThat(c -> c.roles().equals(List.of("buyer"))
                && c.arguments().equals(Map.of("quantity",3))));
    }

    @Test void approvalOnlyNeedsSubmitButNotOwnerConfirmationOrResume() {
        when(executor.options(9L,"returns","7")).thenReturn(List.of(option(erp,WritePolicy.APPROVAL)));
        var prepared = service.create(9,new Draft(draft.requestId(),"returns","7",List.of(erp)));
        assertEquals("SUBMIT",prepared.nextAction());
        var review = act(prepared,"SUBMIT");
        assertEquals("COMPLETED",decide(review,0,"APPROVE",null).state());
        verify(executor).execute(eq(9L),any(),any(),any(),any(),any(),any());
    }

    @Test void directAndConfirmationOnlyRequireDistinctExplicitActions() {
        var policies = List.of(WritePolicy.DIRECT, WritePolicy.CONFIRM, WritePolicy.BLOCK);
        for (var policy : policies) {
            when(executor.options(9L,"returns","7")).thenReturn(List.of(option(erp,policy)));
            var request = new Draft(draft.requestId()+"-"+policy.ordinal(),"returns","7",List.of(erp));
            if (policy == WritePolicy.BLOCK) {
                assertThrows(ResponseStatusException.class, () -> service.create(9,request));
                continue;
            }
            var prepared = service.create(9,request);
            assertEquals("DRAFT",prepared.state());
            assertEquals(policy.name(),prepared.nextAction());
            assertThrows(ResponseStatusException.class, () -> act(prepared,"EXECUTE"));
            assertEquals("COMPLETED",act(prepared,policy.name()).state());
            assertThrows(ResponseStatusException.class, () -> act(prepared,policy.name()));
            assertEquals("COMPLETED",service.create(9,request).state());
        }
        verify(executor,times(2)).execute(eq(9L),any(),any(),any(),any(),any(),any());
    }

    @Test void aHostDraftIsBoundToItsOriginalEntryAndCannotBeConsumedViaPersonalRoutes() {
        var entry = new Entry(9L,"returns","7","PROJECT_EMBED","shop","session");
        when(executor.options(9L,"returns","7",entry)).thenReturn(List.of(option(erp,WritePolicy.CONFIRM)));
        when(executor.preflight(9L,"returns","7",erp,entry)).thenReturn("hostProof");
        var prepared = service.create(entry,new Draft(draft.requestId(),"returns","7",List.of(erp)));
        assertEquals("PROJECT_EMBED",prepared.channel());
        assertThrows(ResponseStatusException.class, () -> act(prepared,"CONFIRM"));
        assertNull(service.get(owner,prepared.id(),null).steps().get(0).arguments());
        assertThrows(ResponseStatusException.class, () -> service.get(
                new Entry(9L,"returns","7","PROJECT_EMBED","shop","another-session"),prepared.id()));
        when(executor.execute(eq(9L),any(),any(),eq(erp),eq("hostProof"),any(),any(),eq(entry))).thenReturn(ok);
        assertEquals("COMPLETED",service.action(entry,prepared.id(),new Action(prepared.revision(),"CONFIRM",null,null)).state());
        verify(executor,never()).execute(anyLong(),any(),any(),any(),any(),any(),any());
    }

    @Test void timeoutRestartManualReceiptAndRecoveryDoNotDuplicateTheOrder() {
        when(executor.execute(eq(9L),anyString(),anyString(),eq(wms),anyString(),anyString(),any()))
                .thenThrow(new IllegalStateException("lost response"));
        var p = ready();
        var paused = act(p,"EXECUTE");
        assertEquals("UNKNOWN",paused.state());
        assertEquals(List.of("SUCCEEDED","UNKNOWN","APPROVED"),paused.steps().stream().map(Detail::status).toList());
        assertEquals("order-1",paused.steps().get(0).receipt().businessRef());
        verify(executor, never()).execute(anyLong(),any(),any(),eq(notify),any(),any(),any());
        service = restart();
        assertThrows(ResponseStatusException.class, () -> act(p,"EXECUTE"));
        assertThrows(ResponseStatusException.class, () -> act(paused,"CANCEL"));
        assertThrows(ResponseStatusException.class, () -> act(paused,"RESUBMIT"));
        assertThrows(ResponseStatusException.class, () -> decide(paused,1,"VERIFIED_SUCCESS",null));
        assertThrows(ResponseStatusException.class, () -> service.create(9,new Draft("request-00000002","returns","7",List.of(wms))));
        assertEquals(1,db.queryForObject("select count(*) from control_business_write_plan",Integer.class));
        var checked = decide(paused,1,"VERIFIED_SUCCESS","warehouse-7");
        assertThrows(ResponseStatusException.class, () -> decide(paused,1,"VERIFIED_SUCCESS","warehouse-7"));
        var completed = act(checked,"EXECUTE");
        assertEquals("COMPLETED", completed.state());
        assertEquals("warehouse-7",completed.steps().get(1).receipt().businessRef());
        verify(executor,times(3)).execute(eq(9L),eq("returns"),eq("7"),any(),any(),any(),any());
        verify(executor,times(1)).execute(eq(9L),any(),any(),eq(erp),any(),any(),any());
        assertEquals(completed.id(),service.create(9,draft).id());
    }

    @Test void rejectedDeliveryNeedsFreshApprovalAndOnlyUnfinishedStepsRun() {
        when(executor.execute(eq(9L),anyString(),anyString(),eq(wms),anyString(),anyString(),any()))
                .thenReturn(new Receipt("UNKNOWN","TIMEOUT","run2","trace2",null)).thenReturn(ok);
        var p = act(ready(),"EXECUTE");
        var failed = decide(p,1,"VERIFIED_NOT_ACCEPTED","receipt-4");
        var renewed = act(act(failed,"RESUBMIT"),"CONFIRM");
        assertEquals(List.of("SUCCEEDED","PENDING","PENDING"),renewed.steps().stream().map(Detail::status).toList());
        assertThrows(ResponseStatusException.class, () -> act(renewed,"EXECUTE"));
        var again = decide(decide(renewed,1,"APPROVE",null),2,"APPROVE",null);
        var done = act(again,"EXECUTE");
        assertEquals("COMPLETED",done.state());
        assertNotEquals(p.steps().get(1).executionId(),done.steps().get(1).executionId());
        assertTrue(done.history().stream().anyMatch(h -> "receipt-4".equals(h.evidence())));
        verify(executor,times(1)).execute(eq(9L),any(),any(),eq(erp),any(),any(),any());
        verify(executor,times(2)).execute(eq(9L),any(),any(),eq(wms),any(),any(),any());
    }

    @Test void revokedAppCannotRecoverArgumentsOrHistoryViaAnActionOrRepeatedRequest() {
        var p = ready();
        when(apps.mayUse(eq(9L),any())).thenReturn(false);
        when(executor.preflight(eq(9L),any(),any(),any())).thenThrow(new IllegalStateException("access revoked"));
        var blocked = act(p,"EXECUTE");
        assertEquals("BLOCKED",blocked.state());
        for (var view : List.of(blocked, service.get(owner,p.id(),null), service.create(9,draft), act(blocked,"CANCEL"))) {
            assertTrue(view.history().isEmpty());
            assertTrue(view.steps().stream().allMatch(s -> s.arguments() == null && s.receipt() == null));
        }
        verify(executor,never()).execute(anyLong(),any(),any(),any(),any(),any(),any());
    }

    @Test void checksLatestApprovalAndDeadlineAfterRemotePreflight() {
        var plan = ready();
        when(executor.execute(eq(9L),any(),any(),eq(erp),any(),any(),any())).thenAnswer(invocation -> {
            java.util.function.BooleanSupplier check = invocation.getArgument(6);
            assertTrue(check.getAsBoolean());
            when(review.current(20L,"erp")).thenReturn(false);
            assertFalse(check.getAsBoolean());
            when(review.current(20L,"erp")).thenReturn(true);
            clock.addAndGet(TimeUnit.HOURS.toMillis(24));
            assertFalse(check.getAsBoolean());
            return new Receipt("FAILED", "NOT_DISPATCHED", null, null, null);
        });
        assertEquals("BLOCKED",act(plan,"EXECUTE").state());
        verify(executor,never()).execute(anyLong(),any(),any(),eq(wms),any(),any(),any());
    }

    @Test void revokedApproverAndExpiredConfirmationBlockBeforeFirstWrite() {
        var p = ready();
        when(review.current(20L,"notify")).thenReturn(false);
        var blocked = act(p,"EXECUTE");
        assertEquals("BLOCKED", blocked.state());
        var fresh = act(blocked,"RESUBMIT");
        clock.addAndGet(TimeUnit.HOURS.toMillis(25));
        assertThrows(ResponseStatusException.class, () -> act(fresh,"CONFIRM"));
        verify(executor,never()).execute(anyLong(),any(),any(),any(),any(),any(),any());
    }

    @Test void accountOrContractChangedOnSecondTargetBlocksFirstWrite() {
        var p = ready();
        when(executor.preflight(9,"returns","7",wms)).thenReturn("changed");
        assertEquals("BLOCKED",act(p,"EXECUTE").state());
        verify(executor,never()).execute(anyLong(),any(),any(),any(),any(),any(),any());
    }

    @Test void approvalScopeIsPerSystemAndRequesterCannotApproveOrChangeArguments() {
        var draftView = service.create(9,draft);
        assertFalse(db.queryForObject("select ciphertext from control_business_write_plan",String.class).contains("secret"));
        assertThrows(ResponseStatusException.class, () -> service.get(reviewer,draftView.id(),"erp"));
        var p = act(draftView,"CONFIRM");
        assertThrows(ResponseStatusException.class, () -> service.create(9,new Draft(draft.requestId(),"returns","7",List.of(erp))));
        assertThrows(ResponseStatusException.class, () -> service.get(reviewer,p.id(),null));
        assertThrows(ResponseStatusException.class, () -> service.action(owner,p.id(),new Action(p.revision(),"APPROVE",0,null)));
        when(review.current(20L,"wms")).thenReturn(false);
        assertThrows(ResponseStatusException.class, () -> decide(p,1,"APPROVE",null));
        assertThrows(ResponseStatusException.class, () -> service.list(reviewer,"wms",0));
        var approvals = service.list(reviewer,"erp",0);
        assertEquals(1,approvals.size());
        assertNull(approvals.get(0).steps().get(0).arguments());
        var own = service.get(reviewer,p.id(),"erp");
        assertEquals(1,own.steps().size());
        assertEquals("secret-erp",own.steps().get(0).arguments().get("order"));
        assertFalse(own.toString().contains("secret-wms"));
        assertEquals("DENIED",decide(p,0,"DENY",null).state());
        assertThrows(ResponseStatusException.class, () -> service.get(reviewer,p.id(),"erp"));
        assertThrows(ResponseStatusException.class, () -> decide(p,0,"APPROVE",null));
    }

    private int pendingKeys() {
        return db.queryForObject("select count(*) from control_business_write_target where pending_key is not null", Integer.class);
    }

    @Test void expiryDoesNotDependOnAnActiveOwnerAndRejectsTheOldConfirmation() {
        var prior = service.create(9,draft);
        assertEquals(3,pendingKeys());
        clock.addAndGet(TimeUnit.DAYS.toMillis(7));
        service = restart();
        when(apps.mayUse(anyLong(), any())).thenReturn(false);
        service.expireAbandoned();
        service.expireAbandoned();
        assertEquals(0,pendingKeys());
        assertTrue(service.list(reviewer,"erp",0).isEmpty());
        assertThrows(ResponseStatusException.class, () -> act(prior,"CONFIRM"));
        when(apps.mayUse(anyLong(), any())).thenReturn(true);
        var expired = service.get(owner,prior.id(),null);
        assertEquals("EXPIRED",expired.state());
        assertEquals(prior.revision()+1,expired.revision());
        assertEquals(List.of("CREATED","EXPIRED"),expired.history().stream().map(History::action).toList());
        assertEquals(0L,expired.history().get(1).actor());
        assertEquals(expired.id(),service.create(9,draft).id());
        var renewed = act(expired,"RESUBMIT");
        assertEquals(3,pendingKeys());
        assertEquals("REVIEW",act(renewed,"CONFIRM").state());
        verify(executor,never()).execute(anyLong(),any(),any(),any(),any(),any(),any());
    }

    @Test void concurrentSweepFinishingFirstDoesNotRejectFreshApplication() {
        var prior = service.create(9,draft);
        clock.addAndGet(TimeUnit.HOURS.toMillis(25));
        var store = context.getBean(BusinessWriteStore.class);
        var snapshot = store.get(prior.id());
        var racing = mock(BusinessWriteStore.class,org.mockito.AdditionalAnswers.delegatesTo(store));
        doAnswer(call -> {
            service.expireAbandoned();
            return snapshot;
        }).when(racing).get(prior.id());
        var foreground = new BusinessWriteService(racing,executor,apps,runtime,review) {
            @Override long now() { return clock.get(); }
        };
        var fresh = foreground.create(9,new Draft("request-00000002","returns","7",List.of(wms)));
        verify(racing).get(prior.id());
        assertEquals("DRAFT",fresh.state());
        assertEquals("EXPIRED",service.get(owner,prior.id(),null).state());
        assertEquals(1,pendingKeys());
    }

    @Test void immediateReapplicationExpiresOnlyTheOldPlanAndReopenIsAtomic() {
        var prior = act(service.create(9,draft),"CONFIRM");
        var fresh = new Draft("request-00000002","returns","7",List.of(wms));
        assertThrows(ResponseStatusException.class, () -> service.create(9,fresh));
        assertEquals(3,pendingKeys());
        clock.addAndGet(TimeUnit.HOURS.toMillis(25));
        var replacement = service.create(9,fresh);
        var expired = service.get(owner,prior.id(),null);
        assertEquals("EXPIRED",expired.state());
        assertEquals(1,pendingKeys());
        // The first step can be reserved but the second is already held by the replacement.
        assertEquals(409,assertThrows(ResponseStatusException.class, () -> act(expired,"RESUBMIT")).getStatusCode().value());
        assertEquals(expired.revision(),service.get(owner,prior.id(),null).revision());
        assertEquals(1,pendingKeys());
        assertEquals("DRAFT",service.get(owner,replacement.id(),null).state());
        act(replacement,"CANCEL");
        assertEquals("DRAFT",act(expired,"RESUBMIT").state());
        assertEquals(3,pendingKeys());
    }

    @Test void sweepNeverReleasesUnconfirmedDispatchOrRepeatsSuccessfulSteps() {
        when(executor.execute(eq(9L),anyString(),anyString(),eq(wms),anyString(),anyString(),any()))
                .thenReturn(new Receipt("UNKNOWN","TIMEOUT","run2","trace2",null)).thenReturn(ok);
        var paused = act(ready(),"EXECUTE");
        clock.addAndGet(TimeUnit.DAYS.toMillis(2));
        service.expireAbandoned();
        assertEquals("UNKNOWN",service.get(owner,paused.id(),null).state());
        assertEquals(3,pendingKeys());
        assertThrows(ResponseStatusException.class, () -> service.create(9,new Draft("request-00000002","returns","7",List.of(wms))));
        var blocked = decide(paused,1,"VERIFIED_NOT_ACCEPTED","verified-2");
        assertEquals("BLOCKED",blocked.state());
        service.expireAbandoned();
        assertEquals(0,pendingKeys());
        var expired = service.get(owner,paused.id(),null);
        assertEquals("order-1", expired.steps().get(0).receipt().businessRef());
        var submitted = act(act(expired,"RESUBMIT"),"CONFIRM");
        assertEquals(2,pendingKeys());
        var ready = decide(decide(submitted,1,"APPROVE",null),2,"APPROVE",null);
        assertEquals("COMPLETED",act(ready,"EXECUTE").state());
        verify(executor,times(1)).execute(eq(9L),any(),any(),eq(erp),any(),any(),any());
        assertEquals(0,pendingKeys());
    }

    @Test void sweepPreservesSendingAfterProcessLoss() {
        var p = ready();
        when(executor.execute(eq(9L),any(),any(),eq(erp),any(),any(),any())).thenThrow(new AssertionError("simulated crash"));
        assertThrows(AssertionError.class, () -> act(p,"EXECUTE"));
        clock.addAndGet(TimeUnit.DAYS.toMillis(3));
        service = restart();
        service.expireAbandoned();
        assertEquals("SENDING",service.get(owner,p.id(),null).state());
        assertEquals(3,pendingKeys());
    }

    @Test void parallelReopenAndNewApplicationCannotBothClaimSteps() throws Exception {
        var p = ready();
        clock.addAndGet(TimeUnit.HOURS.toMillis(25));
        service.expireAbandoned();
        var expired = service.get(owner,p.id(),null);
        assertEquals("EXPIRED",expired.state());
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var results = new ArrayList<Future<String>>();
            for (boolean reopen : List.of(true,false)) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        return (reopen ? act(expired,"RESUBMIT")
                                : service.create(9,new Draft("request-00000002","returns","7",draft.steps()))).state();
                    } catch (ResponseStatusException conflict) {
                        assertEquals(409,conflict.getStatusCode().value());
                        return "CONFLICT";
                    }
                }));
            }
            start.countDown();
            assertEquals(Set.of("DRAFT","CONFLICT"),Set.of(results.get(0).get(10,TimeUnit.SECONDS),
                    results.get(1).get(10,TimeUnit.SECONDS)));
            assertEquals(3,pendingKeys());
            assertEquals(1,db.queryForObject("select count(distinct plan_id) from control_business_write_target where pending_key is not null",Integer.class));
        } finally { pool.shutdownNow(); }
    }

    @Test void parallelDispatchClaimsExactlyOnce() throws Exception {
        var p = ready();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<String> run = () -> {
                start.await();
                try { return act(p,"EXECUTE").state(); }
                catch(ResponseStatusException stale) { return "STALE"; }
            };
            var a = pool.submit(run);
            var b = pool.submit(run);
            start.countDown();
            assertEquals(Set.of("STALE","COMPLETED"),Set.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS)));
            verify(executor,times(3)).execute(eq(9L),any(),any(),any(),any(),any(),any());
        } finally { pool.shutdownNow(); }
    }

    @Test void processLossAfterClaimCannotBeReplayed() {
        var p = ready();
        when(executor.execute(eq(9L),any(),any(),eq(erp),any(),any(),any())).thenThrow(new AssertionError("simulated crash"));
        assertThrows(AssertionError.class, () -> act(p,"EXECUTE"));
        service = restart();
        var pending = service.get(owner,p.id(),null);
        assertEquals("SENDING",pending.state());
        assertThrows(ResponseStatusException.class, () -> act(pending,"EXECUTE"));
        assertThrows(ResponseStatusException.class, () -> decide(pending,0,"VERIFIED_SUCCESS","order-7"));
        clock.addAndGet(TimeUnit.HOURS.toMillis(1));
        var recovered = decide(pending,0,"VERIFIED_SUCCESS","order-7");
        assertEquals("COMPLETED",act(recovered,"EXECUTE").state());
        verify(executor,times(1)).execute(eq(9L),any(),any(),eq(erp),any(),any(),any());
    }
}

package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.capability.InputDefaultPolicy;
import com.enterprise.ai.control.capability.InputDefaultCatalog;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.*;
import com.enterprise.ai.control.mcp.application.port.McpCallAuditRepository;
import com.enterprise.ai.control.mcp.application.port.McpRuntimeExecutionGateway;
import com.enterprise.ai.control.mcp.application.port.McpRuntimeExecutionGateway.EmployeeToolExecutionCommand;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnection;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnectionStatus;
import com.enterprise.ai.control.mcp.domain.employee.AiToolKind;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.memory.*;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalInputDefaultDispatchTest {
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:input_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
    private final ObjectMapper json = new ObjectMapper();
    private final InputDefaultCatalog catalog = mock(InputDefaultCatalog.class);
    private final PersonalMemorySettingsService settings = mock(PersonalMemorySettingsService.class);
    private final PersonalMemoryService memories = mock(PersonalMemoryService.class);
    private final PersonalMemoryWriteGuard guard = new PersonalMemoryWriteGuard(db);
    private final PersonalInputDefaultStore store = new PersonalInputDefaultStore(db,json);
    private final PersonalInputDefaultApplier applier = new PersonalInputDefaultApplier(store,settings,catalog,guard);
    private final ControlToolAclDecisionService acl = mock(ControlToolAclDecisionService.class);
    private final McpRuntimeExecutionGateway gateway = mock(McpRuntimeExecutionGateway.class);
    private final McpCallAuditRepository audit = mock(McpCallAuditRepository.class);
    private final EmployeeOperationService operations = spy(new EmployeeOperationService(null,null,null,null,
            acl,gateway,audit,null,json,null));
    private final PersonalInputDefaultService service = new PersonalInputDefaultService(store,applier,guard,memories,operations);
    private final AssistantCapabilityService assistant = new AssistantCapabilityService(operations,json, new BusinessHybridSearch(null, "", ""),
                (id, code, catalog, rules) -> com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort.Index.empty(),
                new AssistantSemanticContext(null, null));
    private final List<EmployeeToolExecutionCommand> sent = new ArrayList<>();
    private final PersonalMemoryPrincipal engineering = PersonalMemoryPrincipal.business("org","User","engineering");
    private final PersonalMemoryPrincipal school = PersonalMemoryPrincipal.business("org","User","school");
    private final String hash = "a".repeat(64);

    PersonalInputDefaultDispatchTest() {
        db.execute("""
                create table control_personal_input_default(
                    id bigint auto_increment primary key,tenant_id varchar(96),owner_domain varchar(128),owner_id varchar(128),
                    project_code varchar(96),environment varchar(128),source_kind varchar(24),source_ref varchar(768),
                    target_key char(64),field_key varchar(128),label varchar(128),value_json varchar(2000),
                    binding_hash char(64),revision bigint,enabled tinyint,expires_at datetime,updated_at datetime,
                    unique(tenant_id,owner_domain,owner_id,target_key))
                """);
        db.execute("""
                create table control_memory_write_guard(guard_key varchar(80) primary key,generation bigint,
                  memory_id bigint, request_digest char(64), created_at datetime, expires_at datetime)
                """);
        when(settings.get(any())).thenReturn(PersonalMemorySettingsService.Settings.INHERIT);
        when(acl.decide(any(),anyLong(),any(),any(),any())).thenReturn(ControlToolAclDecisionService.DECISION_ALLOW);
        when(gateway.executeAsEmployee(any())).thenAnswer(call -> {
            sent.add(call.getArgument(0));
            return new McpRuntimeExecutionGateway.ExecutionOutcome(true,"OK",Map.of(),null,null,null);
        });
        operations.setInputDefaults(applier);
    }

    private McpToolProjection register(PersonalMemoryPrincipal owner, String kind, String ref, boolean declared) {
        return register(owner,kind,ref,declared,true);
    }

    private McpToolProjection register(PersonalMemoryPrincipal owner, String kind, String ref, boolean declared,
                                       boolean affectsScope) {
        String project = owner.ownerDomain().substring(9);
        var p = new InputDefaultPolicy(project,kind,ref,"test",hash,hash,1,List.of(
                new InputDefaultPolicy.Field("period","统计粒度",List.of("DAY","WEEK","MONTH"),true,affectsScope)));
        var tool = new McpToolProjection("summary","d","{\"type\":\"object\"}",McpPublicationItemKind.valueOf(kind),
                ref,null,"READ",hash,"READ",1).withInputDefaults(declared ? p : null);
        when(catalog.currentPolicy(project,kind,ref)).thenReturn(p);
        when(acl.decideAll(any(),anyLong(),eq(project),any()))
                .thenReturn(Map.of(ref,ControlToolAclDecisionService.DECISION_ALLOW));
        doReturn(declared ? List.of(p) : List.of()).when(operations).permittedDefaultTools(owner.tenantId(),project,owner.runtimeUserId());
        var system = new SystemSession(new Access(9L, project, project, true, EmployeeOperationService.NO_PUBLICATION, null, Map.of()),new Revision(1L,1,List.of(tool)),
                new BusinessSystemAccount(project,owner.runtimeUserId(),"员工",List.of("r")),false);
        var connection = new AiToolConnection(1L,owner.tenantId(),7L,project,owner.runtimeUserId(),"员工",
                AiToolKind.ASSISTANT,"private",AiToolConnectionStatus.ACTIVE,null,null,null,List.of(new AiToolConnection.ConnectedSystem(project,0)));
        EmployeeSession session = new EmployeeSession(connection,List.of(system),Map.of(tool.name(),new ExposedTool(tool,system)));
        doReturn(Optional.of(session)).when(operations).assistantSession(owner.tenantId(),project,owner.runtimeUserId());
        doReturn(Optional.of(session)).when(operations).openAssistant(owner.tenantId(), project, owner.runtimeUserId(), false, tool.name());
        return tool;
    }

    private static PersonalInputDefaultApplier.Context ctx(String turn) {
        return new PersonalInputDefaultApplier.Context(1,"EMBED_SESSION",true,"agent","session",turn);
    }

    private AssistantCapabilityService.CallResult call(McpToolProjection tool, String turn, Map<String,Object> args) {
        return callWithContext(tool,turn == null ? null : ctx(turn),args);
    }

    private AssistantCapabilityService.CallResult callWithContext(McpToolProjection tool,
            PersonalInputDefaultApplier.Context context, Map<String,Object> args) {
        var project = tool.sourceRef().contains("school") ? "school" : "engineering";
        String version = assistant.version(new Access(9L, project, project, true, EmployeeOperationService.NO_PUBLICATION, null, Map.of()),1L,tool);
        var scope = new AgentCapabilityScope(project,"ALL","ALL",Map.of(),Set.of(),Set.of(),Map.of(),
                Map.of(tool.sourceKind()+":"+tool.sourceRef(), List.of(version)));
        var caller = new AssistantCapabilityService.Caller("org",project,"User",true,scope,"1");
        return assistant.call(caller,"summary",args,context);
    }

    private PersonalInputDefaultService.Change command(PersonalMemoryPrincipal owner, String value) {
        var o = service.list(owner).options().get(0);
        return new PersonalInputDefaultService.Change(null,0L,o.bindingHash(),value,true,null);
    }

    @Test void twoSourcesCanUseSameValueWithoutSharingOrOverwritingAndOnlyRealDispatchGetsAReceipt() {
        var sdk = register(engineering,"CAPABILITY","engineering.issueSummary",true);
        var api = register(school,"HTTP_API","http-api:school:test:courses",true);
        var saved = service.save(engineering,command(engineering,"MONTH"));
        assertTrue(call(api,"0",Map.of()).appliedDefaults().isEmpty());
        assertEquals(Map.of(),sent.get(0).arguments());
        assertEquals(List.of("统计粒度"),call(sdk,"1",Map.of()).appliedDefaults());
        assertEquals("MONTH",sent.get(1).arguments().get("period"));
        assertEquals(sdk.sourceRef(),sent.get(1).sourceRef());
        assertEquals("CAPABILITY",sent.get(1).sourceKind());
        assertEquals("engineering",sent.get(1).projectCode());
        assertEquals("User",sent.get(1).externalUserId());
        assertTrue(call(sdk,"2",Map.of("period","WEEK")).appliedDefaults().isEmpty());
        assertEquals("WEEK",sent.get(2).arguments().get("period"));
        assertEquals("MONTH",store.list(engineering).get(0).value());
        var daily = new PersonalInputDefaultService.Change(saved.id(),1L,saved.bindingHash(),"DAY",true,null);
        assertEquals(2,service.save(engineering,daily).revision());
        assertThrows(ResponseStatusException.class, () -> service.save(engineering,daily));
        assertEquals("INPUT_DEFAULT_RECONFIRM",call(sdk,"1",Map.of()).errorCode());
        assertEquals(3,sent.size());
        assertTrue(call(sdk,"3",Map.of()).success());
        assertEquals("DAY",sent.get(3).arguments().get("period"));
        var other = service.save(school,command(school,"MONTH"));
        assertTrue(call(api,"4",Map.of()).success());
        assertEquals("MONTH",sent.get(4).arguments().get("period"));
        assertEquals(api.sourceRef(),sent.get(4).sourceRef());
        assertEquals("HTTP_API",sent.get(4).sourceKind());
        assertEquals("school",sent.get(4).projectCode());
        assertThrows(ResponseStatusException.class, () -> service.delete(engineering,other.id(),other.revision()));
        assertEquals(1,store.deleteAll(engineering));
        assertEquals(1,store.countActive(school));
        assertEquals(0,store.countActive(PersonalMemoryPrincipal.business("org","user","school")));
        assertTrue(store.hasScopedOwnerData("org","User"));
        service.delete(school,other.id(),other.revision());
        assertFalse(store.hasScopedOwnerData("org","User"));
    }

    @Test void plannerCannotReplaceAnAppliedScopeDuringTheSameTurnButMayPageOrOverrideNextTurn() {
        var tool = register(engineering,"CAPABILITY","engineering.summary",true);
        service.save(engineering,command(engineering,"MONTH"));
        assertTrue(call(tool,"first",Map.of()).success());
        assertEquals("INPUT_DEFAULT_RECONFIRM",call(tool,"first",Map.of("period","DAY")).errorCode());
        assertEquals(1,sent.size());
        assertTrue(call(tool,"first",Map.of("page",2)).success());
        assertEquals(Map.of("period","MONTH","page",2),sent.get(1).arguments());
        assertTrue(call(tool,"next",Map.of("period","DAY")).success());
        assertEquals(Map.of("period","DAY"),sent.get(2).arguments());
    }

    @Test void httpAliasesCannotReplaceAnAppliedScopeWithinATurn() {
        var tool = register(school,"HTTP_API","http-api:school:test:classes",true);
        service.save(school,command(school,"MONTH"));
        assertTrue(call(tool,"first",Map.of()).success());
        assertEquals("INPUT_DEFAULT_RECONFIRM",call(tool,"first",Map.of("queryParams.period","DAY")).errorCode());
        assertEquals("INPUT_DEFAULT_RECONFIRM",call(tool,"first",Map.of("queryParams",Map.of("period","DAY"))).errorCode());
        assertEquals("INPUT_DEFAULT_RECONFIRM",call(tool,"first",Map.of("queryParams","invalid")).errorCode());
        assertEquals(1,sent.size());
        assertTrue(call(tool,"next",Map.of("queryParams",Map.of("period","DAY"))).success());
    }

    @Test void contextOutageStopsOnlyMissingScopeConditionsAndNeverReadsPrivateValues() {
        var unavailable = new PersonalInputDefaultApplier.Context(2,"EMBED_SESSION",false,"agent","session","turn");
        var sdk = register(engineering,"CAPABILITY","engineering.summary",true);
        var api = register(school,"HTTP_API","http-api:school:test:classes",true);
        assertTrue(unavailable.trusted());
        assertFalse(new PersonalInputDefaultApplier.Context(2,"EMBED_SESSION",true,"agent","session","turn").trusted());
        assertFalse(new PersonalInputDefaultApplier.Context(1,"EMBED_SESSION",false,"agent","session","turn").trusted());
        assertFalse(new PersonalInputDefaultApplier.Context(2,"AGENT",false,"agent","session","turn").trusted());
        assertFalse(new PersonalInputDefaultApplier.Context(2,"EMBED_SESSION",false,"agent","session","").trusted());
        for (var tool : List.of(sdk,api)) {
            var refused = callWithContext(tool,unavailable,Map.of());
            assertEquals("INPUT_DEFAULT_RECONFIRM",refused.errorCode());
            assertFalse(refused.success());
            assertTrue(refused.appliedDefaults().isEmpty());
        }
        assertTrue(sent.isEmpty());
        var explicit = Map.<String,Object>of("queryParams",Map.of("period","DAY"));
        assertTrue(callWithContext(api,unavailable,explicit).success());
        assertEquals(explicit,sent.get(0).arguments());
        var display = register(engineering,"CAPABILITY","engineering.display",true,false);
        assertTrue(callWithContext(display,unavailable,Map.of()).success());
        var undeclared = register(engineering,"CAPABILITY","engineering.none",false);
        assertTrue(callWithContext(undeclared,unavailable,Map.of()).success());
        assertEquals(3,sent.size());
        assertEquals(Map.of(),sent.get(1).arguments());
        assertEquals(Map.of(),sent.get(2).arguments());
        verifyNoInteractions(settings,catalog);
        assertEquals(0,db.queryForObject("select count(*) from control_memory_write_guard",Integer.class));
    }

    @Test void undeclaredAndNonInteractiveCallsDoNotConsumeDefaults() {
        var tool = register(engineering,"CAPABILITY","engineering.search",false);
        assertTrue(service.list(engineering).options().isEmpty());
        assertTrue(call(tool,"1",Map.of("k",1)).success());
        assertEquals(Map.of("k",1),sent.get(0).arguments());
        verifyNoInteractions(settings);
        var configured = register(engineering,"CAPABILITY","engineering.search",true);
        assertThrows(ResponseStatusException.class, () -> service.save(engineering,command(engineering,"BOGUS")));
        service.save(engineering,command(engineering,"MONTH"));
        assertTrue(call(configured,null,Map.of()).appliedDefaults().isEmpty());
        assertEquals(Map.of(),sent.get(1).arguments());
        when(settings.get(engineering)).thenReturn(new PersonalMemorySettingsService.Settings(false,true,true));
        assertTrue(call(configured,"2",Map.of()).appliedDefaults().isEmpty());
        assertEquals(Map.of(),sent.get(2).arguments());
        when(acl.decide(any(),anyLong(),any(),any(),any())).thenReturn("DENY");
        assertFalse(call(configured,"3",Map.of()).success());
        assertEquals(3,sent.size());
    }

    @Test void differentAssetsOfOneOwnerCanStoreTheSameValueAndOldCommandsCannotRecreateAfterErase() {
        register(engineering,"CAPABILITY","engineering.issueSummary",true);
        var first = command(engineering,"MONTH");
        service.save(engineering,first);
        register(engineering,"CAPABILITY","engineering.activitySummary",true);
        var second = command(engineering,"MONTH");
        var active = service.save(engineering,second);
        assertEquals(2,store.countActive(engineering));
        assertEquals(0,store.countActive(PersonalMemoryPrincipal.business("another","User","engineering")));
        assertThrows(ResponseStatusException.class, () -> service.save(engineering,second));
        db.update("update control_personal_input_default set expires_at='2000-01-01 00:00:00' where id=?",active.id());
        assertEquals(1,store.countActive(engineering));
        assertEquals(1,store.expireDue(8));
        assertEquals(0,store.expireDue(8));
        assertEquals(2,store.deleteAll(engineering));
        db.update("update control_memory_write_guard set generation=generation+1");
        assertThrows(ResponseStatusException.class, () -> service.save(engineering,second));
        assertTrue(service.list(engineering).items().isEmpty());
    }

    @Test void expiryScrubsTheValueWithoutSilentlyWideningQueriesAndCanBeRenewed() {
        var tool = register(engineering,"CAPABILITY","engineering.summary",true);
        var saved = service.save(engineering,command(engineering,"MONTH"));
        db.update("update control_personal_input_default set expires_at='2000-01-01 00:00:00' where id=?",saved.id());
        assertNull(service.list(engineering).items().get(0).value());
        assertEquals("INPUT_DEFAULT_RECONFIRM",call(tool,"before",Map.of()).errorCode());
        assertEquals(1,store.expireDue(8));
        assertEquals("null",db.queryForObject("select value_json from control_personal_input_default",String.class));
        assertEquals(0,store.expireDue(8));
        assertEquals(0,store.countActive(engineering));
        assertEquals("INPUT_DEFAULT_RECONFIRM",call(tool,"after",Map.of()).errorCode());
        assertTrue(sent.isEmpty());
        assertTrue(call(tool,"explicit",Map.of("period","DAY")).success());
        var renewed = service.save(engineering,new PersonalInputDefaultService.Change(
                saved.id(),saved.revision(),saved.bindingHash(),"WEEK",true,null));
        assertTrue(call(tool,"renewed",Map.of()).success());
        assertEquals("WEEK",sent.get(1).arguments().get("period"));
        assertTrue(service.delete(engineering,renewed.id(),renewed.revision()));
        assertTrue(call(tool,"deleted",Map.of()).success());
        assertEquals(Map.of(),sent.get(2).arguments());
    }

    @Test void httpStructuredSelectionsTakePriorityAndChangedScopePolicyStopsAnImplicitCall() {
        var api = register(school,"HTTP_API","http-api:school:test:classes",true);
        service.save(school,command(school,"MONTH"));
        for (Map<String,Object> args : List.<Map<String,Object>>of(Map.of("queryParams.period","DAY"),
                Map.of("queryParams",Map.of("period","DAY")))) {
            assertSame(args,applier.apply(school,"school",api.inputDefaults(),ctx("nested"),args).arguments());
        }
        var old = api.inputDefaults();
        var changed = new InputDefaultPolicy(old.projectCode(),old.sourceKind(),old.sourceRef(),old.environment(),
                old.assetHash(),old.contractHash(),2,old.fields());
        when(catalog.currentPolicy("school",old.sourceKind(),old.sourceRef())).thenReturn(changed);
        assertEquals("INPUT_DEFAULT_RECONFIRM",call(api,"r1",Map.of()).errorCode());
        assertTrue(sent.isEmpty());
        assertTrue(call(api,"r2",Map.of("period","DAY")).success());
        assertEquals(1,sent.size());
        assertEquals("DAY",sent.get(0).arguments().get("period"));
    }

    @Test void environmentAndFieldIdentityAreIndependentOfLabelsAndValueTypes() {
        var ref = "http-api:library:test:shelves";
        var owner = PersonalMemoryPrincipal.business("org","Reader","library");
        var field = new InputDefaultPolicy.Field("descending","Absteigend",List.of(false,true),true,false);
        var test = new InputDefaultPolicy("library","HTTP_API",ref,"test",hash,hash,1,List.of(field));
        var other = new InputDefaultPolicy("library","HTTP_API",ref,"live",hash,hash,1,List.of(field));
        doReturn(List.of(test)).when(operations).permittedDefaultTools("org","library","Reader");
        when(catalog.currentPolicy("library","HTTP_API",ref)).thenReturn(test);
        var option = service.list(owner).options().get(0);
        assertThrows(ResponseStatusException.class, () -> service.save(owner,
                new PersonalInputDefaultService.Change(null,0L,option.bindingHash(),"false",true,null)));
        var item = service.save(owner,new PersonalInputDefaultService.Change(null,0L,option.bindingHash(),false,true,null));
        var used = applier.apply(owner,"library",test,ctx("1"),Map.of());
        assertEquals(Map.of("descending",false),used.arguments());
        assertEquals(List.of("Absteigend"),used.labels());
        when(catalog.currentPolicy("library","HTTP_API",ref)).thenReturn(other);
        assertTrue(applier.apply(owner,"library",other,ctx("2"),Map.of()).arguments().isEmpty());
        when(catalog.currentPolicy("library","HTTP_API",ref)).thenReturn(test);
        service.save(owner,new PersonalInputDefaultService.Change(item.id(),item.revision(),item.bindingHash(),false,false,null));
        assertTrue(applier.apply(owner,"library",test,ctx("3"),Map.of()).arguments().isEmpty());
    }

    @Test void valueDomainAndAuthorityMustRemainValidAndExplicitInputsCannotBeOverwritten() {
        var tool = register(engineering,"CAPABILITY","engineering.search",true);
        var item = service.save(engineering,command(engineering,"MONTH"));
        for (Object explicit : Arrays.asList(false,0,null,"")) {
            var values = new HashMap<String,Object>();
            values.put("period",explicit);
            assertSame(values,applier.apply(engineering,"engineering",tool.inputDefaults(),ctx("q"),values).arguments());
        }
        assertTrue(applier.apply(engineering,"school",tool.inputDefaults(),ctx("q"),Map.of()).labels().isEmpty());
        when(catalog.currentPolicy("engineering","CAPABILITY",tool.sourceRef())).thenThrow(new IllegalStateException());
        assertThrows(PersonalInputDefaultApplier.ReconfirmationRequired.class,
                () -> applier.apply(engineering,"engineering",tool.inputDefaults(),ctx("s"),Map.of()));
        assertTrue(service.list(engineering).unavailable());
        assertTrue(service.delete(engineering,item.id(),item.revision()));
    }
}

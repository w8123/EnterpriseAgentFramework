package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.capability.ApiMarketConnectionController;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.runtime.PersonalApplicationController;
import com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.ResponseEntity;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.enterprise.ai.control.identity.PlatformPermissions.*;
import static com.enterprise.ai.control.identity.ResourceAccessController.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ResourceAccessServiceTest {
    private JdbcTemplate db;
    private ResourceAccessService access;
    private ResourceAccessController controller;
    private final PlatformAuthorizationService roles = mock(PlatformAuthorizationService.class);
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final PlatformAuthenticatedSession admin = new PlatformAuthenticatedSession(
            new PlatformPrincipal(5L,"admin","管理员"), "pls_admin",java.time.LocalDateTime.now().plusHours(1),List.of(),List.of("*"),
            List.of(new PlatformPermissionGrant("*","GLOBAL","*")));
    private final PlatformAuthenticatedSession creator = user(1,AGENT_READ,AGENT_WRITE,AGENT_DEBUG,WORKFLOW_READ,WORKFLOW_WRITE);
    private final PlatformAuthenticatedSession other = user(2,AGENT_READ,AGENT_WRITE,AGENT_PUBLISH);
    private final PlatformAuthenticatedSession employee = user(3);

    @BeforeEach
    void setup() throws Exception {
        db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:resources_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa",""));
        var path = Path.of("../../sql/initV2.sql");
        String sql = Files.readString(Files.exists(path) ? path : Path.of("sql/initV2.sql"));
        for (String table : List.of("control_resource_owner", "control_resource_grant")) {
            var ddl = Pattern.compile("(?s)CREATE TABLE IF NOT EXISTS " + table + " .*?\\) ENGINE=InnoDB").matcher(sql);
            assertTrue(ddl.find(),table);
            db.execute(ddl.group().replace(" COLLATE utf8mb4_bin","").replace(" ENGINE=InnoDB",""));
        }
        db.execute("create table control_platform_user(id bigint primary key,status varchar(24),username varchar(64),display_name varchar(64))");
        db.execute("create table control_personnel_unit(id bigint primary key,kind varchar(16),name varchar(64))");
        db.execute("create table control_personnel_team(user_id bigint,team_id bigint)");
        db.update("insert into control_platform_user values (1,'ACTIVE','a','甲'),(2,'ACTIVE','b','乙'),(3,'ACTIVE','c','丙'),(4,'INACTIVE','d','丁')");
        db.update("insert into control_personnel_unit values (81,'TEAM','协作组'),(82,'POSITION','岗位')");
        db.update("insert into control_personnel_team values (2,81),(3,81)");
        db.update("insert into control_platform_user values(5,'ACTIVE','admin','管理员')");
        when(roles.currentPermissionGrants(5L)).thenReturn(admin.permissionGrants());
        access = new ResourceAccessService(db,audit);
        controller = new ResourceAccessController(new PlatformRequestAuthorization(roles),
                access,roles,db,audit);
        access.register(creator,"AGENT","CaseA");
        access.register(creator,"WORKFLOW","CaseA");
    }

    @Test void registrationIndexExcludesRetiredAndOtherKindsAndDoesNotGrantAccess() {
        var author = user(1, MODEL_MANAGE);
        access.register(author, "MODEL", "private-model");
        assertEquals(Set.of("private-model"), access.registeredResourceIds("MODEL"));
        assertTrue(access.registeredApplications("MODEL").isEmpty());
        assertEquals(Set.of("CaseA"), access.registeredApplications("AGENT"));
        assertTrue(access.registeredResourceIds("UNKNOWN").isEmpty());
        assertTrue(access.allowedIds(other, "MODEL", "READ").isEmpty());
        access.unregister("MODEL", "private-model");
        assertTrue(access.registeredResourceIds("MODEL").isEmpty());
    }

    @Test void incompleteAndExpiredSessionsCannotOperateOnIndependentResources() {
        for (var expiry : new java.time.LocalDateTime[]{null, java.time.LocalDateTime.now().minusHours(1)}) {
            var invalid = new PlatformAuthenticatedSession(creator.user(), "pls_test", expiry,
                    creator.roles(), creator.permissions(), creator.permissionGrants());
            assertFalse(ResourceAccessPolicy.interactive(invalid));
            assertFalse(access.canCreate(invalid, "AGENT"));
            assertTrue(access.allowedIds(invalid, "AGENT", "READ").isEmpty());
        }
    }

    @Test void creationIsPrivateAndDelegationsNeverAcquireNewActions() {
        assertFalse(access.canCreate(other,"WORKFLOW"));
        assertTrue(access.canCreate(creator,"AGENT"));
        assertFalse(creator.hasResourcePermission(AGENT_WRITE,"PROJECT",null,"erp"));
        assertFalse(creator.hasGlobalPermission(AGENT_WRITE));
        var projectOnly = new PlatformAuthenticatedSession(creator.user(),"pls_project",java.time.LocalDateTime.now().plusHours(1),List.of(),
                creator.permissions(),creator.permissions().stream()
                        .map(p -> new PlatformPermissionGrant(p,"PROJECT","erp")).toList());
        assertFalse(access.canCreate(projectOnly,"AGENT"));
        assertFalse(access.allows(projectOnly,"AGENT","CaseA","WRITE"));
        assertFalse(access.allows(projectOnly,"AGENT","CaseA","MANAGE"));
        assertThrows(ResponseStatusException.class,() -> access.register(projectOnly,"AGENT","new"));
        assertThrows(ResponseStatusException.class,() -> access.register(employee,"AGENT","x"));
        assertThrows(ResponseStatusException.class,() -> access.register(other,"AGENT","CaseA"));
        assertFalse(access.allows(other,"AGENT","CaseA","READ"));
        assertFalse(access.allows(creator,"AGENT","casea","READ"));
        assertFalse(access.allows(creator,"AGENT","CaseA","PUBLISH"));
        assertTrue(access.allows(creator,"AGENT","CaseA","MANAGE"));
        assertEquals(Set.of("CaseA"),access.allowedIds(creator,"AGENT","WRITE"));
        assertEquals(1,controller.resources(request(creator),"AGENT").size());
        assertTrue(controller.resources(request(other),"AGENT").isEmpty());
        var ai = new PlatformAuthenticatedSession(creator.user(),"pai_1",java.time.LocalDateTime.now().plusHours(1),List.of(),
                creator.permissions(),creator.permissionGrants());
        assertFalse(access.canCreate(ai,"AGENT"));
        assertTrue(access.actionsById(ai,"AGENT").isEmpty());
        assertThrows(ResponseStatusException.class,() -> controller.get(request(ai),"AGENT","CaseA"));
    }

    @Test void previewIsReadOnlyAndAChangedRevisionCannotOverwriteGrants() {
        var request = request(creator);
        Change change = new Change(1,List.of(grant("TEAM",81,"READ","WRITE"),grant("USER",3,"USE")));
        assertEquals(2,controller.preview(request,"AGENT","CaseA",change).grants().size());
        assertFalse(access.allows(other,"AGENT","CaseA","WRITE"));
        assertEquals(2,controller.replace(request,"AGENT","CaseA",change).revision());
        assertEquals(409,assertThrows(ResponseStatusException.class,() ->
                controller.replace(request,"AGENT","CaseA",change)).getStatusCode().value());
        assertEquals(Set.of("READ","WRITE"),access.actions(other,"AGENT","CaseA"));
        assertEquals(Set.of("USE"),access.actions(employee,"AGENT","CaseA"));
        assertEquals(Set.of("READ"),access.actions(user(2,AGENT_READ),"AGENT","CaseA"));
        assertFalse(access.allows(employee,"WORKFLOW","CaseA","USE"));
        assertThrows(ResponseStatusException.class,() -> controller.candidates(request(other),"AGENT","CaseA",""));
        assertEquals(2,controller.get(request,"AGENT","CaseA").grants().size());
        db.update("delete from control_personnel_team where user_id=2");
        assertTrue(access.actionsById(other,"AGENT").isEmpty());
        controller.replace(request,"AGENT","CaseA",new Change(2,List.of()));
        assertTrue(access.allowedIds(employee,"AGENT","USE").isEmpty());
    }

    @Test void marketOptionsFollowTeamEditingRightsButNeverPersonalUseOrAnIdenticalWorkflowId() {
        var runtime = mock(RuntimeProxyClient.class);
        var market = new ApiMarketConnectionController(
                new PlatformRequestAuthorization(mock(PlatformAuthorizationService.class)), access, runtime,
                new InternalServiceAuthSigner("registered-app-test-signing"), mock(PlatformAuthAuditService.class),
                new ObjectMapper());
        var owner = request(creator);
        Map<String,Object> agent = Map.of("appKind","AGENT","appId","CaseA");
        Map<String,Object> flow = Map.of("appKind","WORKFLOW","appId","CaseA");
        var change = new Change(1,List.of(grant("TEAM",81,"READ","WRITE"),grant("USER",3,"USE")));
        controller.replace(owner,"AGENT","CaseA",change);
        assertTrue(access.allows(employee,"AGENT","CaseA","USE"));
        assertThrows(ResponseStatusException.class, () -> market.options(request(employee), agent));
        assertThrows(ResponseStatusException.class, () -> market.options(request(other), flow));
        assertThrows(ResponseStatusException.class, () -> market.options(request(other),
                Map.of("appKind","AGENT","appId","casea")));
        verifyNoInteractions(runtime);

        when(runtime.getAgent("CaseA")).thenReturn(ResponseEntity.ok(Map.of("id","CaseA")));
        when(runtime.marketConnectionsOptions(anyMap(),any())).thenReturn(ResponseEntity.ok(List.of()));
        assertTrue(market.options(request(other), agent).getStatusCode().is2xxSuccessful());
        db.update("delete from control_personnel_team where user_id=2");
        assertThrows(ResponseStatusException.class, () -> market.options(request(other), agent));
        assertTrue(market.options(owner, agent).getStatusCode().is2xxSuccessful());
        access.unregister("AGENT","CaseA");
        assertThrows(ResponseStatusException.class, () -> market.options(owner, agent));
        assertTrue(access.isRegistered("WORKFLOW","CaseA"));
        verify(runtime,times(2)).marketConnectionsOptions(anyMap(),any());
    }

    @Test void derivedFlowsGrantOnlyDirectDependenciesToRegisteredApplications() {
        var author = user(1,AGENT_WRITE,WORKFLOW_WRITE,MODEL_MANAGE,KNOWLEDGE_WRITE);
        access.register(author,"MODEL","m");
        access.register(author,"KNOWLEDGE","kb");
        assertThrows(ResponseStatusException.class,() ->
                access.registerDerivedKnowledgeFlow(creator,"CaseA","wf","kb","m"));
        assertFalse(access.isRegistered("WORKFLOW","wf"));
        access.registerDerivedKnowledgeFlow(author,"CaseA","wf","kb","m");
        assertTrue(access.allowsUse("AGENT","CaseA","WORKFLOW","wf"));
        assertTrue(access.allowsUse("WORKFLOW","wf","KNOWLEDGE","kb"));
        assertEquals(Set.of("m"),access.allowedDependencyIds("WORKFLOW","wf","MODEL"));
        assertFalse(access.allowsUse("AGENT","CaseA","MODEL","m"));
        assertFalse(access.allowsUse("AGENT","CaseA","KNOWLEDGE","kb"));
    }

    @Test void personalAudienceIsIndependentOfDelegatedWorkflowUseEvenWithTheSameIdentifier() {
        var runtime = mock(RuntimeProxyClient.class);
        var agents = mock(RuntimeTrustedAgentExecutionGateway.class);
        var portal = new PersonalApplicationController(new PlatformRequestAuthorization(mock(PlatformAuthorizationService.class)),
                access, runtime, agents, new InternalServiceAuthSigner("test-application-signing-fixture"), new ObjectMapper(),
                new com.enterprise.ai.control.runtime.BusinessApplicationDirectory(access,runtime));
        Map<String,Object> agent = Map.of("id","CaseA","enabled",true,"activeConfigVersionId",12,"name","制度问答");
        Map<String,Object> flow = Map.of("id","CaseA","status","ACTIVE","name","制度检索");
        when(runtime.listAgents(null, null)).thenReturn(ResponseEntity.ok(List.of(agent)));
        when(runtime.listWorkflows(null,null,null,null,"ACTIVE")).thenReturn(ResponseEntity.ok(List.of(flow)));
        when(runtime.getAgent("CaseA")).thenReturn(ResponseEntity.ok(agent));
        when(runtime.getWorkflow("CaseA")).thenReturn(ResponseEntity.ok(flow));
        when(agents.executeTrusted(anyMap(),eq("PERSONAL_APP"),eq("default"),eq("platform-user:3")))
                .thenReturn(ResponseEntity.ok(Map.of("success",true,"answer","助手回答")));
        when(runtime.listWorkflowVersions("CaseA")).thenReturn(ResponseEntity.ok(List.of(
                Map.of("id",31,"workflowId","CaseA","status","ACTIVE"))));
        when(runtime.runPersonalWorkflow(anyMap(),any()))
                .thenReturn(ResponseEntity.ok(Map.of("success",true,"answer","直接检索结果","workflowId","CaseA","versionId",31)));
        var author = request(creator);
        var employeeRequest = request(employee);
        var message = Map.<String,Object>of("message","年假如何申请");
        var viaAgent = grant("AGENT","CaseA","USE");
        controller.replace(author,"AGENT","CaseA",new Change(1,List.of(grant("TEAM",81,"USE"))));
        controller.replace(author,"WORKFLOW","CaseA",new Change(1,List.of(viaAgent)));
        assertEquals(List.of("AGENT"), portal.list(employeeRequest).stream().map(PersonalApplicationController.App::kind).toList());
        assertTrue(access.allowsPersonalUse(3L, "AGENT", "CaseA"));
        assertFalse(access.allowsPersonalUse(3L, "WORKFLOW", "CaseA"));
        assertEquals("助手回答",portal.run(employeeRequest,"AGENT","CaseA",message).output());
        assertTrue(access.allowsUse("AGENT","CaseA","WORKFLOW","CaseA"));
        assertEquals(403,assertThrows(ResponseStatusException.class,
                () -> portal.run(employeeRequest,"WORKFLOW","CaseA",message)).getStatusCode().value());
        verify(runtime,never()).runPersonalWorkflow(anyMap(),any());

        controller.replace(author,"WORKFLOW","CaseA",new Change(2,List.of(viaAgent,grant("USER",3,"USE"))));
        assertEquals(2,portal.list(employeeRequest).size());
        assertEquals("直接检索结果",portal.run(employeeRequest,"WORKFLOW","CaseA",message).output());
        when(agents.executeTrusted(anyMap(),eq("PERSONAL_APP"),eq("default"),eq("platform-user:3")))
                .thenAnswer(call -> {
                    db.update("delete from control_personnel_team where user_id=3");
                    return ResponseEntity.ok(Map.of("success",true,"answer","已离开团队"));
                });
        assertEquals(403,assertThrows(ResponseStatusException.class,
                () -> portal.run(employeeRequest,"AGENT","CaseA",message)).getStatusCode().value());
        assertFalse(access.allowsPersonalUse(3L, "AGENT", "CaseA"));
        assertTrue(access.allowsPersonalUse(3L, "WORKFLOW", "CaseA"));
        assertEquals(List.of("WORKFLOW"),portal.list(employeeRequest).stream().map(PersonalApplicationController.App::kind).toList());
        assertThrows(ResponseStatusException.class, () -> portal.run(employeeRequest,"AGENT","CaseA",message));
        when(runtime.runPersonalWorkflow(anyMap(),any())).thenAnswer(call -> {
            controller.replace(author,"WORKFLOW","CaseA",new Change(3,List.of(viaAgent)));
            return ResponseEntity.ok(Map.of("success",true,"answer","已撤销直接授权","workflowId","CaseA","versionId",31));
        });
        assertEquals(403,assertThrows(ResponseStatusException.class,
                () -> portal.run(employeeRequest,"WORKFLOW","CaseA",message)).getStatusCode().value());
        assertTrue(portal.list(employeeRequest).isEmpty());
        assertThrows(ResponseStatusException.class, () -> portal.run(employeeRequest,"WORKFLOW","CaseA",message));
        verify(runtime,times(2)).runPersonalWorkflow(anyMap(),any());
        assertTrue(access.allowsUse("AGENT","CaseA","WORKFLOW","CaseA"));
    }

    @Test void inspectionExplainsOnlyLiveUseAndFollowsManageableGrantsWithoutExecutingAnything() {
        var author = user(1, AGENT_WRITE, AGENT_READ, WORKFLOW_WRITE, WORKFLOW_READ, KNOWLEDGE_WRITE);
        var manager = request(author);
        access.register(author,"KNOWLEDGE","kb");
        controller.replace(manager,"AGENT","CaseA",new Change(1,List.of(grant("TEAM",81,"USE"))));
        controller.replace(manager,"WORKFLOW","CaseA",new Change(1,List.of(grant("AGENT","CaseA","USE"))));
        controller.replace(manager,"KNOWLEDGE","kb",new Change(1,List.of(grant("WORKFLOW","CaseA","USE","EXTERNAL_QUERY"))));
        assertThrows(ResponseStatusException.class, () -> controller.inspect(request(employee),"AGENT","CaseA",3));
        assertThrows(ResponseStatusException.class, () -> controller.inspect(manager,"KNOWLEDGE","kb",3));
        var check = controller.inspect(manager,"AGENT","CaseA",3);
        assertTrue(check.allowed());
        assertEquals(List.of("团队 #81"),check.sources());
        assertFalse(check.truncated());
        assertEquals(2,check.dependencies().size());
        assertEquals(1,check.dependencies().get(0).depth());
        assertEquals("kb",check.dependencies().get(1).id());
        assertEquals(2,check.dependencies().get(1).depth());
        assertTrue(check.dependencies().get(1).externalQuery());
        assertFalse(controller.inspect(manager,"WORKFLOW","CaseA",3).allowed());
        var limited = controller.inspect(request(user(1,AGENT_WRITE)),"AGENT","CaseA",3);
        assertTrue(limited.truncated());
        assertEquals(1,limited.dependencies().size());
        db.update("update control_resource_grant set expires_at_ms=1 where subject_type='TEAM' or action_code='EXTERNAL_QUERY'");
        var revoked = controller.inspect(manager,"AGENT","CaseA",3);
        assertFalse(revoked.allowed());
        assertFalse(revoked.dependencies().get(1).externalQuery());
        assertEquals(2,controller.get(manager,"AGENT","CaseA").revision());
    }

    @Test void externalQueriesAreNotImpliedByUseOrDelegableToHumans() {
        var actor = user(1,KNOWLEDGE_WRITE,WORKFLOW_READ);
        access.register(actor, "KNOWLEDGE", "kb");
        var request = request(actor);
        controller.replace(request,"KNOWLEDGE","kb",new Change(1,List.of(grant("WORKFLOW","CaseA","USE"))));
        assertFalse(access.allowsExternalQuery("CaseA", "kb"));
        assertThrows(ResponseStatusException.class, () -> controller.replace(request,"KNOWLEDGE","kb",
                new Change(2,List.of(grant("WORKFLOW","CaseA","EXTERNAL_QUERY")))));
        assertThrows(ResponseStatusException.class, () -> controller.replace(request,"KNOWLEDGE","kb",
                new Change(2,List.of(grant("USER",2,"USE","EXTERNAL_QUERY")))));
        controller.replace(request,"KNOWLEDGE","kb",
                new Change(2,List.of(grant("WORKFLOW","CaseA","USE","EXTERNAL_QUERY"))));
        assertTrue(access.allowsExternalQuery("CaseA", "kb"));
        access.unregister("WORKFLOW", "CaseA");
        assertFalse(access.allowsExternalQuery("CaseA", "kb"));
    }

    @Test void appUseIsExplicitAndBothEndpointsMustRemainRegistered() {
        var request = request(creator);
        String expiry = Instant.now().plusSeconds(120).toString();
        var grant = new Grant("AGENT","CaseA",null,List.of("USE"),expiry);
        assertTrue(controller.candidates(request,"WORKFLOW","CaseA","Case").stream()
                .anyMatch(c -> c.subjectType().equals("AGENT") && c.subjectId().equals("CaseA")));
        assertFalse(access.allowsUse("AGENT","CaseA","WORKFLOW","CaseA"));
        controller.replace(request,"WORKFLOW","CaseA",new Change(1,List.of(grant)));
        assertTrue(access.allowsUse("AGENT","CaseA","WORKFLOW","CaseA"));
        assertFalse(access.allowsUse("AGENT","casea","WORKFLOW","CaseA"));
        db.update("update control_resource_grant set expires_at_ms=1");
        assertFalse(access.allowsUse("AGENT","CaseA","WORKFLOW","CaseA"));
        controller.replace(request,"WORKFLOW","CaseA",new Change(2,List.of(grant)));
        access.unregister("AGENT","CaseA");
        assertFalse(access.isRegistered("AGENT","CaseA"));
        assertFalse(access.allowsUse("AGENT","CaseA","WORKFLOW","CaseA"));
        assertThrows(ResponseStatusException.class, () -> access.register(other,"AGENT","CaseA"));
    }

    @Test void rejectsUnsupportedDelegationAndChecksTheRoleCeilingOnBothSides() {
        var request = request(creator);
        for (Grant invalid : List.of(grant("TEAM",82,"READ"),grant("TEAM",81,"READ","MANAGE"),
                grant("USER",1,"USE"),grant("USER",4,"READ"),grant("USER",3,"READ","PUBLISH"),
                grant("AGENT","CaseA","READ"),grant("WORKFLOW","CaseA","USE"),
                grant("AGENT","private","USE"),grant("TEAM",81,"WRITE"))) {
            assertThrows(ResponseStatusException.class,() ->
                    controller.replace(request,"WORKFLOW","CaseA",new Change(1,List.of(invalid))));
        }
        var admin = new PlatformAuthenticatedSession(other.user(),"pls_admin",java.time.LocalDateTime.now().plusHours(1),List.of(),List.of("*"),
                List.of(new PlatformPermissionGrant("*","GLOBAL","*")));
        assertTrue(access.allows(admin,"AGENT","CaseA","MANAGE"));
        assertFalse(access.allows(admin,"AGENT","CaseA","USE"));
        controller.replace(request(admin),"AGENT","CaseA",new Change(1,List.of(
                grant("USER",2,"READ","PUBLISH","DEBUG","DELETE"))));
        assertEquals(Set.of("PUBLISH","READ"),access.actions(other,"AGENT","CaseA"));
    }

    @Test void transferOnlyChangesTheSelectedResourceAndItsOwnerSpecificGrant() {
        when(roles.currentPermissionGrants(2L)).thenReturn(other.permissionGrants());
        var actor = request(admin);
        var before = controller.replace(request(creator),"AGENT","CaseA",new Change(1,List.of(
                grant("USER",2,"READ"),grant("USER",3,"USE"),grant("TEAM",81,"USE","READ"))));
        assertFalse(before.canTransfer());
        assertTrue(controller.get(actor,"AGENT","CaseA").canTransfer());
        assertEquals(2,controller.impacts(actor,"USER",1).resources().size());
        assertEquals(List.of(new AffectedResource("AGENT","CaseA","智能体 #CaseA")),
                controller.impacts(actor,"TEAM",81).resources());
        var updated = controller.transfer(actor,"AGENT","CaseA",new Transfer(2,1,2,"人员调整"));
        assertEquals(3,updated.revision());
        assertEquals(2,updated.ownerUserId());
        assertEquals("乙",updated.ownerName());
        assertEquals(2,updated.grants().size());
        assertTrue(access.allows(other,"AGENT","CaseA","MANAGE"));
        assertTrue(access.allows(other,"AGENT","CaseA","PUBLISH"));
        assertFalse(access.allows(other,"AGENT","CaseA","DEBUG"));
        assertFalse(access.allows(creator,"AGENT","CaseA","MANAGE"));
        assertFalse(access.allowsPersonalUse(1,"AGENT","CaseA"));
        assertTrue(access.allowsPersonalUse(3,"AGENT","CaseA"));
        assertTrue(access.allows(creator,"WORKFLOW","CaseA","MANAGE"));
        assertEquals("WORKFLOW",controller.impacts(actor,"USER",1).resources().get(0).kind());
        assertEquals("AGENT",controller.impacts(actor,"USER",2).resources().get(0).kind());
        assertThrows(ResponseStatusException.class, () -> controller.replace(request(creator),"AGENT","CaseA",
                new Change(3,List.of())));
        verify(audit).record(eq(admin),eq("RESOURCE_OWNER_TRANSFERRED"),eq("AGENT"),eq("CaseA"),argThat(data ->
                Long.valueOf(1).equals(data.get("previousOwnerUserId")) && Long.valueOf(2).equals(data.get("ownerUserId"))
                        && Long.valueOf(3).equals(data.get("revision")) && "人员调整".equals(data.get("reason"))));
    }

    @Test void successorCanRevokeEmployeeWithoutRegrantingInheritedTeamActions() {
        when(roles.currentPermissionGrants(2L)).thenReturn(other.permissionGrants());
        String expiry = Instant.ofEpochMilli(System.currentTimeMillis() + 300_000).toString();
        Grant team = new Grant("TEAM",81,"ignored",List.of("READ","DEBUG"), expiry);
        controller.replace(request(creator),"AGENT","CaseA",
                new Change(1,List.of(grant("USER",3,"USE"),team)));
        controller.transfer(request(admin),"AGENT","CaseA",new Transfer(2,1,2,"换岗"));
        assertTrue(access.allowsPersonalUse(3,"AGENT","CaseA"));
        assertFalse(access.allows(other,"AGENT","CaseA","DEBUG"));
        var original = db.queryForList("select * from control_resource_grant where subject_type='TEAM' order by action_code");
        var keep = new Change(3,List.of(team));
        var next = request(other);
        var preview = controller.preview(next,"AGENT","CaseA",keep);
        assertEquals(List.of(new Grant("TEAM",81L,"协作组",List.of("DEBUG","READ"),expiry)),preview.grants());
        assertTrue(access.allowsPersonalUse(3,"AGENT","CaseA"));
        var result = controller.replace(next,"AGENT","CaseA",keep);
        assertEquals(preview.grants(),result.grants());
        assertEquals(4,result.revision());
        assertFalse(access.allowsPersonalUse(3,"AGENT","CaseA"));
        assertEquals(original,db.queryForList("select * from control_resource_grant order by action_code"));
        assertThrows(ResponseStatusException.class,()->controller.replace(next,"AGENT","CaseA",keep));

        db.update("insert into control_personnel_unit values(83,'TEAM','新团队')");
        for (Grant mutation : List.of(
                new Grant("TEAM",83,null,team.actions(),expiry),
                new Grant("USER",3,null,team.actions(),expiry),
                new Grant("TEAM",81,null,team.actions(),Instant.parse(expiry).plusSeconds(1).toString()),
                new Grant("TEAM",81,null,team.actions(),null),
                new Grant("TEAM",81,null,List.of("READ","DEBUG","DELETE"),expiry))) {
            var invalid = new Change(4,List.of(mutation));
            assertThrows(ResponseStatusException.class,()->controller.preview(next,"AGENT","CaseA",invalid));
            assertThrows(ResponseStatusException.class,()->controller.replace(next,"AGENT","CaseA",invalid));
        }
        assertEquals(original,db.queryForList("select * from control_resource_grant order by action_code"));
        // Removing an inherited right cannot make it available for a later grant.
        controller.replace(next,"AGENT","CaseA",new Change(4,List.of(
                new Grant("TEAM",81,null,List.of("READ"),expiry))));
        assertThrows(ResponseStatusException.class,()->controller.replace(next,"AGENT","CaseA",new Change(5,List.of(team))));
        assertEquals(1L,db.queryForObject("select granted_by from control_resource_grant",Long.class));
    }

    @Test void successorCanRetainButNotExtendAnApplicationGrantWithoutReadAccess() {
        var successor = user(2, WORKFLOW_READ, WORKFLOW_WRITE);
        when(roles.currentPermissionGrants(2L)).thenReturn(successor.permissionGrants());
        Grant agent = new Grant("AGENT","CaseA",null,List.of("USE"),Instant.now().plusSeconds(300).toString());
        controller.replace(request(creator),"WORKFLOW","CaseA",new Change(1,List.of(agent,grant("USER",3,"USE"))));
        controller.transfer(request(admin),"WORKFLOW","CaseA",new Transfer(2,1,2,"换岗"));
        assertFalse(access.allows(successor,"AGENT","CaseA","READ"));
        var next = request(successor);
        controller.replace(next,"WORKFLOW","CaseA",new Change(3,List.of(agent)));
        assertFalse(access.allowsPersonalUse(3,"WORKFLOW","CaseA"));
        assertTrue(access.allowsUse("AGENT","CaseA","WORKFLOW","CaseA"));
        assertThrows(ResponseStatusException.class,()->controller.replace(next,"WORKFLOW","CaseA",
                new Change(4,List.of(grant("AGENT","CaseA","USE")))));
        controller.replace(next,"WORKFLOW","CaseA",new Change(4,List.of()));
        assertFalse(access.allowsUse("AGENT","CaseA","WORKFLOW","CaseA"));
    }

    @Test void transferRejectsSelfDelegationStaleOwnersAndProjectOnlyOrInactiveRecipients() {
        var handoff = new Transfer(1,1,2,"交接");
        var actor = request(admin);
        var delegated = new PlatformAuthenticatedSession(admin.user(),"pai_1",java.time.LocalDateTime.now().plusHours(1),List.of(),
                admin.permissions(),admin.permissionGrants());
        for (var noAccess : List.of(creator,other,employee,delegated)) {
            assertThrows(ResponseStatusException.class, () -> controller.transfer(request(noAccess),"AGENT","CaseA",handoff));
            assertThrows(ResponseStatusException.class, () -> controller.impacts(request(noAccess),"USER",1));
        }
        for (var invalid : List.of(new Transfer(1,1,1,"原负责人"),new Transfer(1,1,5,"管理员本人"),
                new Transfer(1,1,4,"停用人员"),new Transfer(1,1,2,"  "),new Transfer(1,1,3,"无编辑权"))) {
            assertThrows(ResponseStatusException.class, () -> controller.transfer(actor,"AGENT","CaseA",invalid));
        }
        when(roles.currentPermissionGrants(2L)).thenReturn(List.of(
                new PlatformPermissionGrant(AGENT_READ,"PROJECT","erp"),
                new PlatformPermissionGrant(AGENT_WRITE,"PROJECT","erp")));
        assertThrows(ResponseStatusException.class, () -> controller.transfer(actor,"AGENT","CaseA",handoff));
        when(roles.currentPermissionGrants(2L)).thenReturn(other.permissionGrants());
        for (var stale : List.of(new Transfer(2,1,2,"修订冲突"),new Transfer(1,3,2,"负责人变化"))) {
            assertEquals(409,assertThrows(ResponseStatusException.class, () ->
                    controller.transfer(actor,"AGENT","CaseA",stale)).getStatusCode().value());
        }
        assertThrows(ResponseStatusException.class, () -> controller.transfer(actor,"WORKFLOW","CaseA",handoff));
        when(roles.currentPermissionGrants(5L)).thenReturn(List.of());
        assertThrows(ResponseStatusException.class, () -> controller.transfer(actor,"AGENT","CaseA",handoff));
        assertThrows(ResponseStatusException.class, () -> controller.impacts(actor,"USER",1));
        assertEquals(1,controller.get(request(creator),"AGENT","CaseA").revision());
        verify(audit,never()).record(any(),eq("RESOURCE_OWNER_TRANSFERRED"),any(),any(),any());
        assertThrows(ResponseStatusException.class, () -> access.register(user(4,AGENT_WRITE),"AGENT","inactive"));
    }

    @Test void simultaneousHandoverCommitsOnceAndRejectsTheStaleAttempt() throws Exception {
        when(roles.currentPermissionGrants(2L)).thenReturn(other.permissionGrants());
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.getDataSource()));
        var start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Callable<Integer> action = () -> {
            start.await();
            try {
                tx.execute(s -> controller.transfer(request(admin),"AGENT","CaseA",new Transfer(1,1,2,"交接")));
                return 200;
            } catch (ResponseStatusException stale) {
                return stale.getStatusCode().value();
            }
        };
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(action);
            var b = pool.submit(action);
            start.countDown();
            assertEquals(Set.of(200,409),Set.of(a.get(10,java.util.concurrent.TimeUnit.SECONDS),
                    b.get(10,java.util.concurrent.TimeUnit.SECONDS)));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(2,controller.get(request(admin),"AGENT","CaseA").revision());
        verify(audit,times(1)).record(eq(admin),eq("RESOURCE_OWNER_TRANSFERRED"),any(),any(),any());
    }

    @Test void impactListIsBoundedAndRetiredResourcesAreExcluded() {
        for (int i=0; i<99; i++) {
            db.update("insert into control_resource_owner(resource_kind,resource_id,owner_user_id) values('AGENT',?,1)",
                    "agent"+i);
        }
        var result = controller.impacts(request(admin),"USER",1);
        assertEquals(100,result.resources().size());
        assertTrue(result.truncated());
        db.update("update control_resource_owner set retired_at=current_timestamp where resource_id='agent0'");
        assertFalse(controller.impacts(request(admin),"USER",1).truncated());
        assertThrows(ResponseStatusException.class, () -> controller.impacts(request(admin),"ORG",1));
    }

    @Test void auditFailureRollsBackOwnerAndExplicitGrantTogether() {
        when(roles.currentPermissionGrants(2L)).thenReturn(other.permissionGrants());
        var previous = controller.replace(request(creator),"AGENT","CaseA",new Change(1,List.of(grant("USER",2,"READ"))));
        doThrow(new IllegalStateException("audit")).when(audit).record(any(),eq("RESOURCE_OWNER_TRANSFERRED"),any(),any(),any());
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.getDataSource()));
        assertThrows(IllegalStateException.class, () -> tx.execute(s ->
                controller.transfer(request(admin),"AGENT","CaseA",new Transfer(2,1,2,"交接"))));
        assertEquals(previous,controller.get(request(creator),"AGENT","CaseA"));
    }

    private static Grant grant(String type, Object id, String... actions) {
        return new Grant(type,id,null,List.of(actions),null);
    }

    private static PlatformAuthenticatedSession user(long id, String... permissions) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(id,"user" + id,"测试"),"pls_" + id,java.time.LocalDateTime.now().plusHours(1),
                List.of(),List.of(permissions),Arrays.stream(permissions)
                .map(p -> new PlatformPermissionGrant(p,"INDEPENDENT","*")).toList());
    }

    private static MockHttpServletRequest request(PlatformAuthenticatedSession actor) {
        var request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE,actor);
        return request;
    }
}

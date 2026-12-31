package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.control.runtime.BusinessApplicationDirectory;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.runtime.PersonalBusinessController;
import com.enterprise.ai.control.runtime.PersonalBusinessController.*;
import com.enterprise.ai.control.mcp.application.port.*;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Release;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.runtime.AgentBusinessPublication;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalBusinessControllerTest {
    private static final Application APP = new Application("AGENT", "bot");
    private static final Application FLOW = new Application("WORKFLOW", "child");
    private static final Application PARENT = new Application("WORKFLOW", "parent");
    private final ObjectMapper json = new ObjectMapper();
    private final ControlInternalServiceAuthVerifier auth = mock(ControlInternalServiceAuthVerifier.class);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final ResourceAccessService access = mock(ResourceAccessService.class);
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final InternalToolDirectory providers = mock(InternalToolDirectory.class);
    private final ControlToolAclDecisionService acl = mock(ControlToolAclDecisionService.class);
    private final McpPublicationRepository mcp = mock(McpPublicationRepository.class);
    private final McpRuntimeExecutionGateway gateway = mock(McpRuntimeExecutionGateway.class);
    private final McpCallAuditRepository audit = mock(McpCallAuditRepository.class);
    private final PlatformAuthAuditService events = mock(PlatformAuthAuditService.class);
    private final BusinessApplicationDirectory directory = new BusinessApplicationDirectory(access, runtime);
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:personal_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
    private final EmployeeOperationService employees = new EmployeeOperationService(
            new AiToolConnectionServiceTest.FakeConnections(), new AiToolConnectionServiceTest.FakeAccess(), mcp,
            mock(BusinessUserSyncService.class), acl, gateway, audit, new McpWriteApprovalServiceTest.FakeApprovals(),
            json, providers);
    private final AssistantCapabilityService operations = new AssistantCapabilityService(employees, json, new BusinessHybridSearch(null, "", ""),
                (id, code, catalog, rules) -> com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort.Index.empty(),
                new AssistantSemanticContext(null, null));
    private final AgentBusinessPublication publication = new AgentBusinessPublication(employees, operations, null, null, json);
    private final PersonalBusinessController endpoint = new PersonalBusinessController(
            auth, json, directory, new PersonalBusinessIdentity(db), publication, operations, events);

    @BeforeEach void setup() throws Exception {
        db.execute("create table control_platform_user(id bigint, status varchar)");
        db.execute("create table control_personnel_identity(user_id bigint, business_user_id bigint)");
        db.execute("create table control_business_user(id bigint, tenant_id varchar, status varchar)");
        db.execute("create table control_external_user_binding(tenant_id varchar, business_user_id bigint, app_id varchar,"
                + " external_user_id varchar, external_user_name varchar, status varchar)");
        db.execute("create table control_external_user_role_binding(tenant_id varchar, business_user_id bigint,"
                + "app_id varchar, external_user_id varchar, role_code varchar, status varchar)");
        db.update("insert into control_platform_user values (9,'ACTIVE')");
        db.update("insert into control_personnel_identity values (9,71),(9,72)");
        db.update("insert into control_business_user values (71,'east','ACTIVE'),(72,'north','ACTIVE')");
        db.update("insert into control_external_user_binding values ('east',71,'erp','7','A','ACTIVE'),"
                + "('north',72,'wms','8','A','ACTIVE')");
        db.update("insert into control_external_user_role_binding values ('east',71,'erp','7','buyer','ACTIVE'),"
                + "('north',72,'wms','8','warehouse','ACTIVE'),('north',71,'erp','7','admin','ACTIVE')");
        when(access.isRegistered("AGENT", "bot")).thenReturn(true);
        when(access.allowsPersonalUse(9L, "AGENT", "bot")).thenReturn(true);
        when(runtime.getAgent("bot")).thenReturn(ResponseEntity.ok(Map.of("id","bot","enabled",true,"activeConfigVersionId",91)));
        for (var item : List.of(new Application("AGENT", "bot"), FLOW)) {
            when(providers.active(item, "erp")).thenReturn(Optional.of(release(11, "erp")));
            when(providers.active(item, "wms")).thenReturn(Optional.of(release(12, "wms")));
        }
        when(providers.activeOperation(any(Application.class),anyString(),anyString()))
                .thenAnswer(call -> providers.active(call.getArgument(0, Application.class),call.getArgument(1, String.class)));
        var released = List.of(new AgentBusinessSystem(11, "erp", readScope("erp")),
                new AgentBusinessSystem(12, "wms", readScope("wms"))).stream().map(system ->
                new AgentBusinessSystem(system.projectId(), system.projectCode(), publication.pin(APP, system).scope())).toList();
        String config = json.writeValueAsString(Map.of("businessDiscovery",
                Map.of("sourceVersion", 2, "ownerEnabled", false, "systems", released)));
        when(runtime.agentVersion("bot", 91L)).thenReturn(ResponseEntity.ok(Map.of(
                "agentId", "bot", "id", 91, "status", "ACTIVE", "configJson", config)));
        when(acl.decideAll(eq(List.of("buyer")), eq(11L), eq("erp"), any())).thenReturn(Map.of("erp.query", "ALLOW"));
        when(acl.decideAll(eq(List.of("warehouse")), eq(12L), eq("wms"), any())).thenReturn(Map.of("wms.query", "ALLOW"));
        when(acl.decide(List.of("buyer"), 11L, "erp", "TOOL", "erp.query")).thenReturn("ALLOW");
        when(acl.decide(List.of("warehouse"), 12L, "wms", "TOOL", "wms.query")).thenReturn("ALLOW");
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true, "OK", Map.of("count", 0), "run", "trace", null));
    }

    @Test void personalReadRequiresTheCurrentPublishedPins() throws Exception {
        var scope = pin("erp");
        assertFalse(call(scope.withPins(Map.of("CAPABILITY:erp.query", List.of("3".repeat(64))))).success());
        when(runtime.agentVersion("bot", 91L)).thenReturn(ResponseEntity.ok(Map.of(
                "agentId", "bot", "id", 91, "status", "ACTIVE", "configJson", "{}")));
        assertFalse(call(scope).success());
        verifyNoInteractions(gateway);
    }

    @Test void twoSameNamedOperationsArePinnedAndRunAsDifferentVerifiedEmployees() throws Exception {
        var systems = List.of(new AgentBusinessSystem(11,"erp", readScope("erp")),
                new AgentBusinessSystem(12, "wms", readScope("wms")));
        var config = json.writeValueAsString(Map.of("businessDiscovery",
                Map.of("sourceVersion", 2, "ownerEnabled", false, "systems", systems)));
        String revision = "a".repeat(64);
        var selected = publication.resolve(null, null, "bot", 91L, revision, Map.of(
                "agentId","bot","revision",revision,"base",Map.of("id",91,"agentId","bot","status","DRAFT",
                        "toolCatalogMode","PROJECT_CAPABILITIES","configJson",config)));
        assertEquals(2, selected.review().selected().size());
        var erp = selected.systems().get(0).scope().execution();
        var wms = selected.systems().get(1).scope().execution();
        assertEquals(Set.of("CAPABILITY:erp.query"), erp.pins().keySet());
        assertEquals(Set.of("CAPABILITY:wms.query"), wms.pins().keySet());
        var found = search(erp);
        assertEquals(1,found.tools().size());
        assertEquals("READ", found.tools().get(0).get("riskLevel"));
        assertEquals(erp.pins().get("CAPABILITY:erp.query").get(0), found.tools().get(0).get("version"));
        assertTrue(call(erp).success());
        assertEquals(0, call(wms).output().get("count"));
        verify(gateway).executeAsEmployee(argThat(c -> c.personalApplicationRead() && c.projectId()==11 && c.tenantId().equals("east")
                && c.externalUserId().equals("7") && c.employeeRoles().equals(List.of("buyer"))));
        verify(gateway).executeAsEmployee(argThat(c -> c.personalApplicationRead() && c.projectId()==12 && c.tenantId().equals("north")
                && c.externalUserId().equals("8") && c.employeeRoles().equals(List.of("warehouse"))));
        verify(audit, times(2)).append(argThat(entry -> entry.responseBody() == null));
        verifyNoInteractions(mcp);
    }

    @Test void projectAgentReliesOnTheOriginalHostSessionAndOnlyItsPublishedLinkedScope() throws Exception {
        var host = mock(com.enterprise.ai.control.runtime.HostedAgentAccessPort.class);
        org.springframework.test.util.ReflectionTestUtils.setField(directory, "hosted", host);
        when(host.requireProjectLogin("erp","bot","buyer","embed-session","default","source",List.of())).thenReturn(9L);
        when(runtime.getAgent("bot")).thenReturn(ResponseEntity.ok(Map.of("id","bot","enabled",true,
                "projectId",11,"projectCode","erp","keySlug","buyer","activeConfigVersionId",91)));
        when(access.allowsPersonalUse(9L,"AGENT","bot")).thenReturn(false);
        var source = new AgentBusinessSystem(12,"wms",readScope("wms"));
        String revision = "a".repeat(64);
        String config = json.writeValueAsString(Map.of("businessDiscovery", Map.of("sourceVersion",2,
                "ownerEnabled",false,"systems",List.of(source))));
        var selected = publication.resolve(11L,"erp","bot",91L,revision,Map.of(
                "agentId","bot","revision",revision,"projectId",11,"projectCode","erp","base",Map.of(
                "id",91,"agentId","bot","status","DRAFT","toolCatalogMode","PROJECT_CAPABILITIES","configJson",config)));
        String published = json.writeValueAsString(Map.of("businessDiscovery",Map.of("sourceVersion",2,
                "ownerEnabled",false,"systems",selected.systems())));
        var active = new HashMap<String,Object>(Map.of("agentId","bot","id",91,"status","ACTIVE","configJson",published));
        when(runtime.agentVersion("bot",91L)).thenReturn(ResponseEntity.ok(active));
        var wms = selected.systems().get(0).scope().execution();
        var entry = new ProjectEntry("default","erp","source","embed-session");
        var body = new CallRequest("AGENT","bot","91",0L,12,"wms",wms,"query",Map.of(),"2",
                null,null,null,null,null,null,null,entry);
        assertTrue(endpoint.call(request,json.writeValueAsBytes(body)).success());
        assertFalse(call(wms).success());
        active.put("configJson",config);
        assertFalse(endpoint.call(request,json.writeValueAsBytes(body)).success());
        verify(gateway,times(1)).executeAsEmployee(argThat(c -> c.projectId()==12 && c.tenantId().equals("north")
                && c.externalUserId().equals("8") && c.employeeRoles().equals(List.of("warehouse"))));
    }

    @Test void failedReadNeverReturnsPartialOutputOrLooksLikeAnEmptyResult() throws Exception {
        var scope = pin("erp");
        var cases = Map.of("MCP_CAPABILITY_EXECUTION_TIMED_OUT", "BUSINESS_READ_TIMEOUT",
                "RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED", "BUSINESS_LOGIN_REQUIRED",
                "MCP_TOOL_ACL_DENIED", "BUSINESS_READ_DENIED", "provider-internal-error", "BUSINESS_READ_UNAVAILABLE");
        for (var entry : cases.entrySet()) {
            when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                    false, "FAILED", Map.of("count", 0), "run", "trace", entry.getKey()));
            var result = call(scope);
            assertFalse(result.success());
            assertEquals(entry.getValue(), result.errorCode());
            assertTrue(result.output().isEmpty());
            assertFalse(result.message().contains(entry.getKey()));
        }
    }

    @Test void missingAmbiguousDisabledAndRevokedAccountsFailWithoutAnotherSystemsCredentials() throws Exception {
        var scope = pin("erp");
        db.update("insert into control_external_user_binding values('north',72,'erp','7','other','ACTIVE')");
        assertTrue(search(scope).message().contains("多个"));
        assertFalse(call(scope).success());
        db.update("update control_external_user_binding set status='DISABLED' where app_id='erp'");
        assertTrue(search(scope).message().contains("未关联"));
        db.update("update control_external_user_binding set status='ACTIVE' where app_id='erp' and tenant_id='east'");
        db.update("delete from control_external_user_role_binding where role_code='buyer'");
        assertFalse(call(scope).success());
        db.update("delete from control_personnel_identity where business_user_id=71");
        assertFalse(call(scope).success());
        verifyNoInteractions(gateway,mcp);
    }

    @Test void signedEnvelopeAndApplicationRevisionAndUseAreRecheckedBeforeEachOperation() throws Exception {
        var scope = pin("erp");
        var raw = json.writeValueAsBytes(Map.of("tenantId","spoof","externalUserId","other"));
        assertThrows(ResponseStatusException.class, () -> endpoint.call(request,raw));
        verify(auth).requireRuntime(request,raw);
        doThrow(new SecurityException()).when(auth).requireRuntime(request,raw);
        assertThrows(SecurityException.class, () -> endpoint.call(request,raw));
        when(access.allowsPersonalUse(9L, "AGENT", "bot")).thenReturn(false);
        assertFalse(call(scope).success());
        when(access.allowsPersonalUse(9L, "AGENT", "bot")).thenReturn(true);
        when(providers.active(APP, "erp")).thenReturn(Optional.empty());
        assertFalse(call(scope).success());
        when(providers.active(APP, "erp")).thenReturn(Optional.of(release(11, "erp")));
        when(runtime.getAgent("bot")).thenReturn(ResponseEntity.ok(Map.of("id","bot","enabled",true,"activeConfigVersionId",92)));
        assertFalse(call(scope).success());
        verifyNoInteractions(gateway);
    }

    @Test void delegatedWorkflowRequiresActiveVersionAndEveryDependencyWithoutGrantingPersonalUse() {
        for (Application a : List.of(FLOW, PARENT)) {
            when(access.isRegistered(a.kind(), a.id())).thenReturn(true);
            when(runtime.getWorkflow(a.id())).thenReturn(ResponseEntity.ok(Map.of("id",a.id(),"status","ACTIVE")));
        }
        when(runtime.listWorkflowVersions("child")).thenReturn(ResponseEntity.ok(
                List.of(Map.of("workflowId","child","id",32,"status","ACTIVE"))));
        when(access.allowsUse("AGENT","bot","WORKFLOW","parent")).thenReturn(true);
        when(access.allowsUse("WORKFLOW","parent","WORKFLOW","child")).thenReturn(true);
        when(runtime.listWorkflowVersions("parent")).thenReturn(ResponseEntity.ok(
                List.of(Map.of("workflowId","parent","id",17,"status","ACTIVE"),
                        Map.of("workflowId","parent","id",16,"status","RETIRED"))));
        directory.requireExecution(9, FLOW, "32", APP, "91", PARENT, "17");
        assertThrows(ResponseStatusException.class, () -> directory.requireExecution(9, FLOW, "32", APP, null, PARENT, "17"));
        assertThrows(ResponseStatusException.class, () -> directory.requireExecution(9, FLOW, "32", APP, "90", PARENT, "17"));
        assertThrows(ResponseStatusException.class, () -> directory.requireExecution(9, FLOW, "32", APP, "91", PARENT, null));
        assertThrows(ResponseStatusException.class, () -> directory.requireExecution(9, FLOW, "32", APP, "91", PARENT, "16"));
        assertThrows(ResponseStatusException.class, () -> directory.requireExecution(9, APP, "91", null, "91", null, null));
        assertThrows(ResponseStatusException.class, () -> directory.requireExecution(9, FLOW, "32", null, null, null, null));
        assertThrows(ResponseStatusException.class, () -> directory.requireExecution(9, FLOW, "31", APP, "91", PARENT, "17"));
        when(access.allowsUse("AGENT","bot","WORKFLOW","parent")).thenReturn(false);
        assertThrows(ResponseStatusException.class, () -> directory.requireExecution(9, FLOW, "32", APP, "91", PARENT, "17"));
    }

    private static Release release(long id, String project) {
        var read = new McpToolProjection("query", "查询", "{}", McpPublicationItemKind.CAPABILITY,
                project+".query",null,"READ","a".repeat(64),"READ",1);
        var write = new McpToolProjection("save","写入","{}", McpPublicationItemKind.CAPABILITY,
                project+".save",null,"WRITE","b".repeat(64),"WRITE",1);
        return new Release(id, project, 2, true, List.of(read,write), Map.of());
    }

    private static AgentCapabilityScope readScope(String project) {
        return new AgentCapabilityScope(project, "ALL", "READ", Map.of(), Set.of(), Set.of());
    }

    private AgentCapabilityScope pin(String code) throws Exception {
        var command = new PinRequest("AGENT","bot",11L,code,readScope(code));
        return endpoint.pin(request, json.writeValueAsBytes(command)).scope().execution();
    }

    private AssistantCapabilityService.SearchResult search(AgentCapabilityScope scope) throws Exception {
        var body = new SearchRequest("AGENT","bot","91",9L,11L,"erp",scope,null,10,null,true,null,null,null);
        return endpoint.search(request, json.writeValueAsBytes(body));
    }

    private AssistantCapabilityService.CallResult call(AgentCapabilityScope scope) throws Exception {
        var body = new CallRequest("AGENT","bot","91",9L,scope.projectCode().equals("erp") ? 11L : 12L,
                scope.projectCode(),scope,"query",Map.of(),"2",null,null,null,null,null,null,null,null);
        return endpoint.call(request, json.writeValueAsBytes(body));
    }
}

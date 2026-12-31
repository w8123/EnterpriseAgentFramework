package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.control.client.capability.CapabilitySemanticClient;
import com.enterprise.ai.control.mcp.application.employee.*;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnection;
import com.enterprise.ai.runtime.client.control.RuntimeAgentSkillInternalAuthFeignConfig;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.business.RuntimeBusinessReadService;
import feign.Feign;
import feign.RequestInterceptor;
import org.springframework.beans.BeanUtils;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import java.io.IOException;
import java.net.URI;
import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.control.runtime.BusinessApplicationDirectory;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.runtime.PersonalBusinessController;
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
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import org.mockito.ArgumentCaptor;
import static com.enterprise.ai.runtime.supervisor.SupervisorProjectCapabilityToolbox.*;

/** Exercise Feign, MVC, signatures, employee resolution and a real supervisor session in process. */
class PersonalBusinessBoundaryIntegrationTest {
    private final ObjectMapper json = new ObjectMapper();
    private static final String SECRET = UUID.randomUUID().toString();
    private final Set<String> nonces = new HashSet<>();
    private final ControlInternalServiceAuthVerifier auth = new ControlInternalServiceAuthVerifier(
            (caller,nonce,now,ttl,max) -> nonces.add(nonce), SECRET, "", 300, 600, 10000, 1048576);
    private final AiToolConnectionRepository connections = mock(AiToolConnectionRepository.class);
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
            connections, mock(McpEmployeeAccessRepository.class), mcp,
            mock(BusinessUserSyncService.class), acl, gateway, audit, mock(McpWriteApprovalRepository.class),
            json, providers);
    private final AssistantCapabilityService operations = capabilityService();

    private AssistantCapabilityService capabilityService() throws ReflectiveOperationException {
        // Control keeps its semantic context package-private.
        var semanticType = Class.forName(AssistantCapabilityService.class.getPackageName() + ".AssistantSemanticContext");
        var semantics = BeanUtils.instantiateClass(semanticType.getDeclaredConstructor(
                CapabilitySemanticClient.class, PageSemanticDirectory.class), null, null);
        AgentCapabilityModulePort modules = (id, code, catalog, rules) -> AgentCapabilityModulePort.Index.empty();
        return AssistantCapabilityService.class.getConstructor(EmployeeOperationService.class, ObjectMapper.class,
                BusinessHybridSearch.class, AgentCapabilityModulePort.class, semanticType)
                .newInstance(employees, json, new BusinessHybridSearch(null, "", ""), modules, semantics);
    }

    private final AgentBusinessPublication publication = new AgentBusinessPublication(employees, operations, null, null, json);
    private final PersonalBusinessController endpoint = new PersonalBusinessController(
            auth, json, directory, new PersonalBusinessIdentity(db), publication, operations, events);

    PersonalBusinessBoundaryIntegrationTest() throws Exception {}

    @BeforeEach void setup() {
        when(connections.create(any(), anyString())).thenAnswer(inv -> {
            AiToolConnection c = inv.getArgument(0);
            return new AiToolConnection(100L, c.tenantId(), c.businessUserId(), c.appId(), c.externalUserId(),
                    c.userName(), c.toolKind(), c.keyPrefix(), c.state(), c.expiresAt(), c.lastUsedAt(), c.createdAt(), c.systems());
        });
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
        for (var item : List.of(new Application("AGENT", "bot"))) {
            when(providers.active(item, "erp")).thenReturn(Optional.of(release(11, "erp")));
            when(providers.active(item, "wms")).thenReturn(Optional.of(release(12, "wms")));
        }
        when(providers.activeOperation(any(Application.class), anyString(), eq("query")))
                .thenAnswer(call -> providers.active(call.getArgument(0, Application.class),
                        call.getArgument(1, String.class)));
        when(acl.decideAll(eq(List.of("buyer")), eq(11L), eq("erp"), any())).thenReturn(Map.of("erp.query", "ALLOW"));
        when(acl.decideAll(eq(List.of("warehouse")), eq(12L), eq("wms"), any())).thenReturn(Map.of("wms.query", "ALLOW"));
        when(acl.decide(List.of("buyer"), 11L, "erp", "TOOL", "erp.query")).thenReturn("ALLOW");
        when(acl.decide(List.of("warehouse"), 12L, "wms", "TOOL", "wms.query")).thenReturn("ALLOW");
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true, "OK", Map.of("count", 0), "run", "trace", null));
    }

    private static Release release(long id, String project) {
        var read = new McpToolProjection("query", "查询", "{}", McpPublicationItemKind.CAPABILITY,
                project+".query",null,"READ","a".repeat(64),"READ",1);
        var write = new McpToolProjection("save","写入","{}", McpPublicationItemKind.CAPABILITY,
                project+".save",null,"WRITE","b".repeat(64),"WRITE",1);
        return new Release(id, project, 2, true, List.of(read, write), Map.of());
    }

    private static AgentCapabilityScope readScope(String project) {
        return new AgentCapabilityScope(project, "ALL", "READ", Map.of(), Set.of(), Set.of());
    }

    @Test void workflowReadUsesExactPublishedVersionAndLosesAccessWithDelegation() {
        when(access.isRegistered("WORKFLOW", "flow")).thenReturn(true);
        when(access.allowsUse("AGENT", "bot", "WORKFLOW", "flow")).thenReturn(true);
        when(runtime.getWorkflow("flow")).thenReturn(ResponseEntity.ok(Map.of("id","flow","status","ACTIVE")));
        when(runtime.listWorkflowVersions("flow")).thenReturn(ResponseEntity.ok(
                List.of(Map.of("workflowId","flow","id",32,"status","ACTIVE"))));
        var flow = new Application("WORKFLOW", "flow");
        when(providers.active(flow, "wms")).thenReturn(Optional.of(release(12, "wms")));
        var client = client();
        var reads = new RuntimeBusinessReadService(client);
        var op = client.pin(new RuntimePersonalBusinessClient.PinRequest("WORKFLOW","flow",12,"wms",readScope("wms")))
                .operations().get(0);
        var node = GraphSpec.Node.builder().id("stock").type("TOOL")
                .ref(GraphSpec.CapabilityRef.builder().kind("TOOL").projectCode("wms")
                        .qualifiedName("internal-read:wms:" + op.key()).build())
                .config(Map.of("businessBinding", Map.of("projectId",12,"projectCode","wms",
                        "key",op.key(),"version",op.version()),"inputMapping",Map.of())).build();
        reads.publish("flow",node);
        var agent = WorkflowExecutionIdentity.personalAgent("platform-user:9","bot",91L);
        var selected = agent.forWorkflow("flow",32L);
        assertEquals(Map.of("count",0),reads.invoke(selected,node,Map.of()).output());
        assertFalse(reads.invoke(agent.forWorkflow("flow",31L),node,Map.of()).success());
        var stale = WorkflowExecutionIdentity.personalAgent("platform-user:9","bot",90L);
        assertFalse(reads.invoke(stale.forWorkflow("flow",32L),node,Map.of()).success());
        when(access.isRegistered("WORKFLOW", "parent")).thenReturn(true);
        when(access.allowsUse("AGENT", "bot", "WORKFLOW", "parent")).thenReturn(true);
        when(access.allowsUse("WORKFLOW", "parent", "WORKFLOW", "flow")).thenReturn(true);
        when(runtime.getWorkflow("parent")).thenReturn(ResponseEntity.ok(Map.of("id","parent","status","ACTIVE")));
        when(runtime.listWorkflowVersions("parent")).thenReturn(ResponseEntity.ok(
                List.of(Map.of("workflowId","parent","id",44,"status","ACTIVE"),
                        Map.of("workflowId","parent","id",43,"status","RETIRED"))));
        assertTrue(reads.invoke(agent.forWorkflow("parent",44L).forWorkflow("flow",32L),node,Map.of()).success());
        assertFalse(reads.invoke(agent.forWorkflow("parent",43L).forWorkflow("flow",32L),node,Map.of()).success());
        assertFalse(reads.invoke(stale.forWorkflow("parent",44L).forWorkflow("flow",32L),node,Map.of()).success());
        assertFalse(reads.invoke(WorkflowExecutionIdentity.personal("platform-user:9","flow",32L),node,Map.of()).success());
        when(access.allowsUse("AGENT","bot","WORKFLOW","flow")).thenReturn(false);
        assertFalse(reads.invoke(selected,node,Map.of()).success());
        verify(gateway,times(2)).executeAsEmployee(any());
    }

    private RuntimePersonalBusinessClient client() {
        var mvc = MockMvcBuilders.standaloneSetup(endpoint).build();
        RequestInterceptor signer = ReflectionTestUtils.invokeMethod(new RuntimeAgentSkillInternalAuthFeignConfig(),
                "runtimeAgentSkillInternalAuthInterceptor", SECRET);
        return Feign.builder().contract(new SpringMvcContract()).requestInterceptor(signer)
                .encoder((v,t,r) -> {
                    try { r.body(json.writeValueAsString(v)); }
                    catch (IOException e) { throw new IllegalStateException(e); }
                })
                .decoder((response, type) -> json.readValue(response.body().asInputStream(), json.constructType(type)))
                .client((request, options) -> {
                    var post = MockMvcRequestBuilders.post(URI.create(request.url()).getPath())
                            .content(request.body()).contentType("application/json");
                    request.headers().forEach((name,values) -> values.forEach(v -> post.header(name,v)));
                    try {
                        var result = mvc.perform(post).andReturn().getResponse();
                        return feign.Response.builder().request(request).status(result.getStatus())
                                .headers(Map.of()).body(result.getContentAsByteArray()).build();
                    } catch (Exception e) { throw new IOException(e); }
                }).target(RuntimePersonalBusinessClient.class, "http://control.local");
    }

    private static String text(ToolResultBlock result) {
        return ((TextBlock) result.getOutput().get(0)).getText();
    }

    @Test void projectEmbedRechecksLiveLoginAndUsesTheTargetAccountAcrossTheSignedBoundary() throws Exception {
        db.update("update control_business_user set tenant_id='default' where id=71");
        db.update("update control_external_user_binding set tenant_id='default' where business_user_id=71");
        db.update("update control_external_user_role_binding set tenant_id='default' where app_id='erp' and tenant_id='east'");
        db.execute("""
                create table control_embed_session (session_id varchar, project_code varchar, app_id varchar,
                    agent_id varchar, origin varchar, tenant_id varchar, external_user_id varchar,
                    business_session_id varchar, status varchar, expires_at timestamp)
                """);
        db.update("insert into control_embed_session values ('turn','erp','erp-app','bot','https://erp.example',"
                + "'default','7','business-login','ACTIVE',?)", java.time.LocalDateTime.now().plusHours(1));
        var hosted = new com.enterprise.ai.control.platform.HostedAgentEntry(db,null,
                new PersonalBusinessIdentity(db),access,
                mock(com.enterprise.ai.control.platform.PlatformEmbedBusinessSessionRevocation.class),null);
        ReflectionTestUtils.setField(directory,"hosted",hosted);
        when(runtime.getAgent("bot")).thenReturn(ResponseEntity.ok(Map.of("id","bot","enabled",true,
                "projectId",11,"projectCode","erp","activeConfigVersionId",91)));
        var pin = publication.pin(new Application("AGENT","bot"),new AgentBusinessSystem(12,"wms",readScope("wms")));
        var settings = Map.of("sourceVersion",2,"ownerEnabled",false,"systems",List.of(new AgentBusinessSystem(12,"wms",pin.scope())));
        String config = json.writeValueAsString(Map.of("businessDiscovery",settings));
        when(runtime.agentVersion("bot",91L)).thenReturn(ResponseEntity.ok(Map.of("id",91,"agentId","bot",
                "status","ACTIVE","configJson",config)));
        var toolbox = new SupervisorProjectCapabilityToolbox(mock(RuntimeAssistantCapabilityClient.class),json);
        toolbox.setPersonalClient(client());
        var context = mock(Host.class);
        when(context.ownerProjectCode()).thenReturn("erp");
        var session = toolbox.open(RuntimeAgentConfigSnapshot.builder().agentId("bot").id(91L).status("ACTIVE")
                        .toolCatalogMode("PROJECT_CAPABILITIES").configJson(config).build(),
                WorkflowExecutionIdentity.fromEmbedSession("default",11L,"erp","7"),context);
        session.bindPages("turn","bot",List.of("buyer"),"查询库存","trace");
        var found = text(session.invoke(SEARCH_TOOL,Map.of("query","查询")));
        assertTrue(found.contains("sys_12_query"),found);
        assertFalse(found.contains("sys_12_save"));
        var result = text(session.invoke(CALL_TOOL,Map.of("name","sys_12_query")));
        assertTrue(result.contains("count"),result);
        db.update("update control_embed_session set status='REVOKED'");
        assertFalse(text(session.invoke(CALL_TOOL,Map.of("name","sys_12_query"))).contains("count"));
        var calls = ArgumentCaptor.forClass(McpRuntimeExecutionGateway.EmployeeToolExecutionCommand.class);
        verify(gateway).executeAsEmployee(calls.capture());
        assertEquals("north",calls.getValue().tenantId());
        assertEquals("wms",calls.getValue().projectCode());
        assertEquals("8",calls.getValue().externalUserId());
        assertEquals(List.of("warehouse"),calls.getValue().employeeRoles());
    }

    @Test void agentAndWorkflowReturnTheSameWarehouseRowsAndStopAtRevocation() throws Exception {
        var employee = WorkflowExecutionIdentity.personalAgent("platform-user:9", "bot", 91L);
        var input = Map.<String, Object>of("sku", "M-17", "asOf", "2026-12-01");
        var stock = Map.<String, Object>of("items", List.of(
                Map.of("warehouse", "北仓", "available", 7),
                Map.of("warehouse", "南仓", "available", 24),
                Map.of("warehouse", "西仓", "available", 0)), "total", 3);
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true, "OK", stock, "run-stock", "trace-stock", null));
        when(access.isRegistered("WORKFLOW", "flow")).thenReturn(true);
        when(access.allowsUse("AGENT", "bot", "WORKFLOW", "flow")).thenReturn(true);
        when(runtime.getWorkflow("flow")).thenReturn(ResponseEntity.ok(Map.of("id", "flow", "status", "ACTIVE")));
        when(runtime.listWorkflowVersions("flow")).thenReturn(ResponseEntity.ok(
                List.of(Map.of("workflowId", "flow", "id", 32, "status", "ACTIVE"))));
        when(providers.active(new Application("WORKFLOW", "flow"), "wms")).thenReturn(Optional.of(release(12, "wms")));
        var client = client();
        var agentPin = client.pin(new RuntimePersonalBusinessClient.PinRequest("AGENT", "bot", 12, "wms", readScope("wms")));
        var settings = Map.of("sourceVersion", 2, "ownerEnabled", false, "systems", List.of(new AgentBusinessSystem(12, "wms", agentPin.scope())),
                "strategy", "SEARCH", "interfaces", true);
        var config = RuntimeAgentConfigSnapshot.builder().agentId("bot").id(91L).status("ACTIVE")
                .toolCatalogMode("PROJECT_CAPABILITIES")
                .configJson(json.writeValueAsString(Map.of("businessDiscovery", settings))).build();
        when(runtime.agentVersion("bot", 91L)).thenReturn(ResponseEntity.ok(Map.of(
                "id", 91, "agentId", "bot", "status", "ACTIVE", "configJson", config.getConfigJson())));
        var toolbox = new SupervisorProjectCapabilityToolbox(mock(RuntimeAssistantCapabilityClient.class), json);
        toolbox.setPersonalClient(client);
        var session = toolbox.open(config, employee, mock(Host.class));
        assertTrue(text(session.invoke(SEARCH_TOOL, Map.of("query", "查询"))).contains("sys_12_query"));
        var request = Map.<String, Object>of("name", "sys_12_query", "arguments", input);
        var direct = json.readTree(text(session.invoke(CALL_TOOL, request)));
        assertTrue(direct.path("success").asBoolean(), direct::toString);
        assertEquals(json.valueToTree(stock), direct.path("output"));

        var op = client.pin(new RuntimePersonalBusinessClient.PinRequest("WORKFLOW", "flow", 12, "wms", readScope("wms")))
                .operations().get(0);
        var node = GraphSpec.Node.builder().id("stock").type("TOOL")
                .ref(GraphSpec.CapabilityRef.builder().kind("TOOL").projectCode("wms")
                        .qualifiedName("internal-read:wms:" + op.key()).build())
                .config(Map.of("businessBinding", Map.of("projectId", 12, "projectCode", "wms",
                        "key", op.key(), "version", op.version()), "inputMapping", Map.of())).build();
        var reads = new RuntimeBusinessReadService(client);
        reads.publish("flow", node);
        var flow = employee.forWorkflow("flow", 32L);
        var viaWorkflow = reads.invoke(flow, node, input);
        assertTrue(viaWorkflow.success());
        assertEquals(stock, viaWorkflow.output());

        db.update("update control_external_user_binding set status='DISABLED' where app_id='wms'");
        assertFalse(reads.invoke(flow, node, input).success());
        assertFalse(text(session.invoke(CALL_TOOL, request)).contains("available"));
        var calls = ArgumentCaptor.forClass(McpRuntimeExecutionGateway.EmployeeToolExecutionCommand.class);
        verify(gateway, times(2)).executeAsEmployee(calls.capture());
        for (var call : calls.getAllValues()) {
            assertEquals("wms", call.projectCode());
            assertEquals("8", call.externalUserId());
            assertEquals("wms.query", call.sourceRef());
            assertEquals(input, call.arguments());
        }
    }

    @Test void personalAgentReachesBothEmployeesThroughSignedHttpAndRevocationStopsOnlyWms() throws Exception {
        var client = client();
        var toolbox = new SupervisorProjectCapabilityToolbox(mock(RuntimeAssistantCapabilityClient.class), json);
        toolbox.setPersonalClient(client);
        var systems = new ArrayList<AgentBusinessSystem>();
        for (String code : List.of("erp", "wms")) {
            long id = code.equals("erp") ? 11L : 12L;
            var pin = client.pin(new RuntimePersonalBusinessClient.PinRequest("AGENT","bot",id,code,readScope(code)));
            assertEquals(1, pin.operations().size());
            systems.add(new AgentBusinessSystem(id,code,pin.scope()));
        }
        var settings = Map.of("sourceVersion", 2, "ownerEnabled", false, "systems",systems,"strategy","SEARCH","interfaces",true);
        var config = RuntimeAgentConfigSnapshot.builder().agentId("bot").id(91L).status("ACTIVE")
                .toolCatalogMode("PROJECT_CAPABILITIES")
                .configJson(json.writeValueAsString(Map.of("businessDiscovery",settings))).build();
        when(runtime.agentVersion("bot", 91L)).thenReturn(ResponseEntity.ok(Map.of(
                "id", 91, "agentId", "bot", "status", "ACTIVE", "configJson", config.getConfigJson())));
        var session = toolbox.open(config, WorkflowExecutionIdentity.personalAgent("platform-user:9","bot",91L), mock(Host.class));
        var found = text(session.invoke(SEARCH_TOOL, Map.of("query","查询")));
        assertTrue(found.contains("sys_11_query") && found.contains("sys_12_query"), found);
        assertFalse(found.contains("sys_12_save"));
        for (String name : List.of("sys_11_query","sys_12_query")) {
            var result = text(session.invoke(CALL_TOOL, Map.of("name",name)));
            assertTrue(result.contains("count"), result);
        }
        db.update("update control_external_user_binding set status='DISABLED' where app_id='wms'");
        assertFalse(text(session.invoke(CALL_TOOL, Map.of("name","sys_12_query"))).contains("count"));
        assertTrue(text(session.invoke(CALL_TOOL, Map.of("name","sys_11_query"))).contains("count"));
        var calls = ArgumentCaptor.forClass(McpRuntimeExecutionGateway.EmployeeToolExecutionCommand.class);
        verify(gateway, times(3)).executeAsEmployee(calls.capture());
        assertEquals(List.of("east/erp/7/[buyer]", "north/wms/8/[warehouse]", "east/erp/7/[buyer]"),
                calls.getAllValues().stream().map(c -> c.tenantId()+"/"+c.projectCode()+"/"+c.externalUserId()+"/"+c.employeeRoles()).toList());
        assertTrue(nonces.size() >= 8);
    }
}

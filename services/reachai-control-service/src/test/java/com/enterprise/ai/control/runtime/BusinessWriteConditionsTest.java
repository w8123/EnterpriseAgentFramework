package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.agent.BusinessWriteContract.MarketCondition;
import com.enterprise.ai.common.agent.BusinessWriteContract.MarketEvidence;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity.Resolution;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity.Target;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService.CallResult;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.Access;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.AssistantDirectory;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.*;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessWriteConditionsTest {
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final EmployeeOperationService employees = mock(EmployeeOperationService.class);
    private final AssistantCapabilityService reads = mock(AssistantCapabilityService.class);
    private final AgentBusinessPublication publication = mock(AgentBusinessPublication.class);
    private final PersonalBusinessIdentity identities = mock(PersonalBusinessIdentity.class);
    private final HostedAgentAccessPort hosted = mock(HostedAgentAccessPort.class);
    private final ObjectMapper json = new ObjectMapper();
    private final ControlToolAclDecisionService acl = mock(ControlToolAclDecisionService.class);
    private final BusinessWriteGateway gateway = mock(BusinessWriteGateway.class);
    private final BusinessApplicationDirectory apps = mock(BusinessApplicationDirectory.class);
    private final BusinessWriteConditions conditions = new BusinessWriteConditions(runtime,employees,reads,
            publication,identities,hosted,acl,gateway,apps,null,json);
    private final Application app = new Application("AGENT","bot");
    private final Map<String,Object> args = Map.of("body",Map.of("sku","item","quantity",36,"comment","private"));
    private final String pin = "a".repeat(64);
    private final McpToolProjection order = new McpToolProjection("order","采购申请","""
            {"type":"object","properties":{"body":{"type":"object","properties":{
                "sku":{"type":"string"},"quantity":{"type":"integer"},"comment":{"type":"string"}}}}}
            """,McpPublicationItemKind.CAPABILITY,"erp:order",null,"WRITE","b".repeat(64),"WRITE",1);
    private WriteCondition condition;

    private ConditionRead query(String project) {
        return new ConditionRead(project, "wms".equals(project) ? "HTTP_API" : "CAPABILITY",
                "wms".equals(project) ? "http-api:wms:default:" + "a".repeat(64) : project + ":source",
                Map.of("sku","body.sku"),"data.amount",List.of("data.revision"),null);
    }
    private AgentBusinessSystem mount(long id, String project) {
        var source = query(project);
        var tool = new McpToolProjection(project,"库存","""
                {"type":"object","properties":{"sku":{"type":"string"}},"required":["sku"]}
                """,McpPublicationItemKind.valueOf(source.sourceKind()),source.sourceRef(),null,"READ",pin,"READ",1);
        var access = new Access(id,project,project,true,0L,app);
        when(employees.applicationDirectory(app,id,project)).thenReturn(Optional.of(new AssistantDirectory(
                access,3L,List.of(tool),false)));
        when(reads.version(access,3L,tool)).thenReturn(pin);
        when(acl.decide(List.of("buyer"),id,project,"TOOL",source.sourceRef())).thenReturn("ALLOW");
        when(identities.resolve(9L,project)).thenReturn(new Resolution(new Target("east",id + 10,
                new BusinessSystemAccount(project,"account","测试",List.of("buyer"))),null));
        var scope = new AgentCapabilityScope(project,"CUSTOM","READ",Map.of(),Set.of(source.key()),Set.of())
                .withPins(Map.of(source.key(),List.of(pin)));
        return new AgentBusinessSystem(id,project,scope);
    }
    private CallResult result(String project, Object value, int revision) {
        var source = query(project);
        return new CallResult(true,false,Map.of("data",Map.of("amount",value,"revision",revision)),
                null,null,"run","trace","READ",source.sourceKind(),source.sourceRef());
    }
    private void reply(String code, CallResult result) {
        when(reads.call(any(),eq(code),anyMap())).thenReturn(result);
    }
    @BeforeEach void setup() throws Exception {
        var config = json.writeValueAsString(Map.of("businessDiscovery",Map.of("sourceVersion",2,
                "systems",List.of(mount(1,"erp"),mount(2,"wms"))),"marketTools",List.of(Map.of(
                "connectionId",71,"connectionRevision",8,"operationId",9,"sourceRevision",pin))));
        when(runtime.agentVersion("bot",7L)).thenReturn(ResponseEntity.ok(Map.of("agentId","bot",
                "id",7,"status","ACTIVE","configJson",config)));
        condition = conditions.pin("bot","7",order,new WriteCondition("body.quantity",query("erp"),query("wms")));
        reply("erp",result("erp",100,1));
        reply("wms",result("wms",64,1));
    }
    private Object observe() { return conditions.verify(9L,"bot","7",null,condition,args); }

    private void owner(boolean enabled, boolean interfaces, boolean pinned, String risk) throws Exception {
        var erp = mount(1,"erp");
        var linked = employees.applicationDirectory(app,1,"erp").orElseThrow().tools().get(0);
        var access = new Access(1L,"erp","erp",true,0L,null);
        var tool = new McpToolProjection("erp","需求",linked.inputSchemaJson(),linked.sourceKind(),
                linked.sourceRef(),null,risk,pin,risk,1);
        when(employees.assistantDirectory("erp")).thenReturn(Optional.of(new AssistantDirectory(access,3L,List.of(tool),false)));
        when(reads.version(access,3L,tool)).thenReturn(pin);
        when(apps.requireRecipient(app)).thenAnswer(i -> Map.of("projectId",1L,"projectCode","erp"));
        var scope = pinned ? erp.scope() : new AgentCapabilityScope("erp","CUSTOM","READ",
                Map.of(),Set.of(query("erp").key()),Set.of());
        var config = json.writeValueAsString(Map.of("businessDiscovery",Map.of("sourceVersion",2,"ownerEnabled",enabled,
                "interfaces",interfaces,"scope",scope,"systems",List.of(mount(2,"wms")))));
        when(runtime.agentVersion("bot",7L)).thenReturn(ResponseEntity.ok(Map.of("agentId","bot",
                "id",7,"status","ACTIVE","configJson",config)));
    }

    @Test void ownerDemandCanBeCombinedWithLinkedStockOnlyUnderTheOriginalProjectLogin() throws Exception {
        owner(true,true,true,"READ");
        condition = conditions.pin("bot","7",order,new WriteCondition("body.quantity",query("erp"),query("wms")));
        var entry = new BusinessWriteService.Entry(9L,"bot","7","PROJECT_EMBED","erp","session");
        assertThrows(ResponseStatusException.class,this::observe);
        assertThrows(ResponseStatusException.class,() -> conditions.verify(9L,"bot","7",entry,condition,args));
        verify(reads,never()).callOwnerCondition(any(),anyString(),anyMap());
        when(apps.projectEmployee(app,"7","erp","session","east","account")).thenReturn(9L);
        when(reads.callOwnerCondition(any(),eq("erp"),anyMap())).thenReturn(result("erp",100,2));
        assertNotNull(conditions.verify(9L,"bot","7",entry,condition,args));
        verify(reads).callOwnerCondition(argThat(c -> c.readOnly() && c.personal().platformUserId() == 9
                && c.scope().pins().equals(Map.of("CAPABILITY:erp:source",List.of(pin)))),eq("erp"),eq(Map.of("sku","item")));
        verify(reads,never()).call(any(),eq("erp"),anyMap());
        owner(true,true,false,"READ");
        assertThrows(ResponseStatusException.class,() -> conditions.verify(9L,"bot","7",entry,condition,args));
        owner(true,true,true,"WRITE");
        assertThrows(ResponseStatusException.class,() -> conditions.verify(9L,"bot","7",entry,condition,args));
        owner(false,true,true,"READ");
        assertThrows(ResponseStatusException.class,() -> conditions.verify(9L,"bot","7",entry,condition,args));
        owner(true,false,true,"READ");
        assertThrows(ResponseStatusException.class,() -> conditions.verify(9L,"bot","7",entry,condition,args));
        verify(reads,times(1)).callOwnerCondition(any(),anyString(),anyMap());
    }

    @Test void projectedReadsArePinnedToTheAgentAndFreezeBothOperandsAndDeclaredRevision() {
        assertEquals(pin,condition.primary().version());
        var initial = observe();
        verify(reads).call(argThat(c -> c.readOnly() && c.scope().pins().equals(Map.of(query("wms").key(),List.of(pin)))
                && c.personal().platformUserId() == 9L && c.personal().app().equals(app) && "3".equals(c.revision())),
                eq("wms"),eq(Map.of("sku","item")));
        reply("wms",result("wms",64,2));
        assertNotEquals(initial,observe());
        reply("erp",result("erp",101,1));
        reply("wms",result("wms",65,1));
        assertNotEquals(initial,observe());
        var direct = conditions.pin("bot","7",order,new WriteCondition("body.quantity",query("wms"),null));
        reply("wms",result("wms",36,3));
        assertNotNull(conditions.verify(9L,"bot","7",null,direct,args));
        verifyNoInteractions(gateway);
    }

    @Test void requiredMarketReadCanOnlyUseTheFrozenConnectionAndNoWriteArguments() {
        var row = new ConditionRead("","MARKET_API","71",Map.of(),"data.available",List.of(),null);
        assertEquals(List.of(new BusinessWriteConditions.MarketOption("71","9","8")),conditions.marketOptions("bot","7"));
        when(gateway.pinMarket(new MarketCondition("bot","7",71,"data.available",null))).thenReturn(pin);
        condition = conditions.pin("bot","7",order,new WriteCondition("body.quantity",query("erp"),row));
        assertEquals(pin,condition.subtract().version());
        verify(gateway,never()).readMarket(anyLong(),any());
        var fixed = new MarketCondition("bot","7",71,"data.available",pin);
        var correct = new MarketEvidence(pin,java.math.BigDecimal.valueOf(64));
        when(gateway.readMarket(9L,fixed)).thenReturn(correct,
                new MarketEvidence(pin,java.math.BigDecimal.valueOf(90)),
                new MarketEvidence("e".repeat(64),correct.value())).thenThrow(new IllegalStateException("revoked"));
        assertNotNull(observe());
        assertThrows(ResponseStatusException.class,this::observe);
        assertThrows(ResponseStatusException.class,this::observe);
        assertThrows(ResponseStatusException.class,this::observe);
        verify(gateway,times(4)).readMarket(9L,fixed);
    }

    @Test void rejectMarketArgumentMappingAndCustomRequestBeforeAnyGatewayCall() {
        for (var read : List.of(
                new ConditionRead("","MARKET_API","71",Map.of("q","body.sku"),"data.available",List.of(),null),
                new ConditionRead("erp","MARKET_API","71",Map.of(),"data.available",List.of(),null),
                new ConditionRead("","MARKET_API","https://invalid.example",Map.of(),"data.available",List.of(),null),
                new ConditionRead("","MARKET_API","71",Map.of(),"data.available",List.of("data.note"),null),
                new ConditionRead("","MARKET_API","71",Map.of(),"data.token",List.of(),null))) {
            assertThrows(ResponseStatusException.class,() -> conditions.pin("bot","7",order,
                    new WriteCondition("body.quantity",read,null)));
        }
        verifyNoInteractions(gateway);
    }

    @Test void zeroOrChangedGapMistypedResultAndUnavailableDataNeverSatisfyTheCondition() {
        for (var amount : List.of(90,100,120,"64",-1)) {
            reply("wms",result("wms",amount,1));
            assertThrows(ResponseStatusException.class,this::observe);
        }
        reply("wms",result("erp",64,1));
        assertThrows(ResponseStatusException.class,this::observe);
        reply("wms",new CallResult(false,false,Map.of(),"TIMEOUT","provider detail",null,null));
        var error = assertThrows(ResponseStatusException.class,this::observe);
        assertFalse(error.getMessage().contains("provider detail"));
    }

    @Test void deniedHostOrMissingPublicationNeverFallsBackToPersonalReads() {
        var entry = new BusinessWriteService.Entry(9L,"bot","7","HOSTED_APP","hr","s");
        doThrow(BusinessWriteStore.denied()).when(hosted).requireConditionRead("hr","bot","7",9L,"s","erp");
        assertThrows(ResponseStatusException.class,() -> conditions.verify(9L,"bot","7",entry,condition,args));
        when(employees.applicationDirectory(app,1L,"erp")).thenReturn(Optional.empty());
        assertThrows(ResponseStatusException.class,this::observe);
        verify(reads,never()).call(any(),anyString(),anyMap());
    }

    @Test void lossOfReadAccessDuringTheSecondCallInvalidatesTheFirstObservation() {
        when(reads.call(any(),eq("wms"),anyMap())).thenAnswer(call -> {
            when(acl.decide(List.of("buyer"),1L,"erp","TOOL","erp:source")).thenReturn("DENY");
            return result("wms",64,1);
        });
        assertThrows(ResponseStatusException.class,this::observe);
    }

    @Test void noArbitrarySourceExpressionsIdentityOrUnboundInput() {
        for (var query : List.of(query("unknown"),
                new ConditionRead("erp","CAPABILITY","erp:source",Map.of("url","body.sku"),"amount",List.of(),null),
                new ConditionRead("erp","CAPABILITY","erp:source",Map.of("sku","body.token"),"amount",List.of(),null),
                new ConditionRead("erp","CAPABILITY","erp:source",Map.of("sku","body.sku"),"$.amount[*]",List.of(),null),
                new ConditionRead("erp","CAPABILITY","erp:source",Map.of(),"amount",List.of(),null))) {
            assertThrows(ResponseStatusException.class,() -> conditions.pin("bot","7",order,
                    new WriteCondition("body.quantity",query,null)));
        }
        verify(reads,never()).call(any(),anyString(),anyMap());
    }
}

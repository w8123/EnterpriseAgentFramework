package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecToolContract;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallResult;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient.*;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.business.RuntimeBusinessReadService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeBusinessReadWorkflowTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RuntimePersonalBusinessClient owner = mock(RuntimePersonalBusinessClient.class);
    private final RuntimeBusinessReadService reads = new RuntimeBusinessReadService(owner);
    private final RuntimeCapabilityCatalogClient project = mock(RuntimeCapabilityCatalogClient.class);
    private final RuntimeControlCatalogClient control = mock(RuntimeControlCatalogClient.class);
    private final RuntimeGraphSpecExecutor engine = new RuntimeGraphSpecExecutor(json, null, project, control, null, null, null);
    private final RuntimeCapabilityContractPins publisher = new RuntimeCapabilityContractPins(project, json, org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowHttpApiService.class));
    private final RuntimeWorkflowDefinitionEntity flow = new RuntimeWorkflowDefinitionEntity();
    private final List<CallRequest> calls = new ArrayList<>();
    private boolean revoked;

    private GraphSpec.Node source(String code) {
        boolean erp = "erp".equals(code);
        String key = (erp ? "CAPABILITY:" : "HTTP_API:") + "lookup";
        return GraphSpec.Node.builder().id(code).type("TOOL")
                .ref(GraphSpec.CapabilityRef.builder().kind("TOOL").projectCode(code)
                        .qualifiedName("internal-read:" + code + ":" + key).build())
                .config(Map.of("businessBinding", Map.of("projectId", erp ? 11 : 22, "projectCode",code,
                                "key", key, "version", (erp ? "a" : "b").repeat(64)), "inputMapping",Map.of("sku","s1"))).build();
    }

    @BeforeEach void setup() throws Exception {
        flow.setId("orders");
        flow.setWorkflowKind("GENERAL");
        flow.setExecutionEngine("GRAPH_SPEC");
        flow.setGraphSpecJson(json.writeValueAsString(GraphSpec.builder().node(source("erp")).node(source("wms"))
                .entryNodeId("erp").edge(GraphSpec.Edge.builder().from("erp").to("wms").build())
                .exitNodeIds(List.of("wms")).build()));
        ReflectionTestUtils.setField(publisher,"businessReads",reads);
        engine.setBusinessReads(reads);
        when(owner.pin(any())).thenAnswer(inv -> {
            PinRequest req = inv.getArgument(0);
            assertEquals("orders",req.id());
            boolean erp = req.projectId() == 11L;
            assertEquals(erp ? "erp" : "wms", req.projectCode());
            String hash = (erp ? "a" : revoked ? "c" : "b").repeat(64);
            String key = (erp ? "CAPABILITY:" : "HTTP_API:") + "lookup";
            return new PinResult(req.scope().withPins(Map.of(key,List.of(hash))), List.of(new Operation(key,"lookup",hash)));
        });
        when(owner.call(any())).thenAnswer(inv -> {
            CallRequest req = inv.getArgument(0);
            calls.add(req);
            boolean erp = req.projectId() == 11L;
            return new CallResult(true,false,erp ? Map.of("orders",3) : Map.of("stock",0),
                    null,null,null,null,"READ",erp ? "CAPABILITY" : "HTTP_API","lookup");
        });
    }

    @Test void twoSourcesWithTheSameNameUseExactPinsAndNeverReuseAPreviousResult() {
        String graph = publisher.pin(flow.getGraphSpecJson(), flow);
        assertTrue(RuntimeBusinessWorkflowPolicy.readOnly(graph));
        GraphSpecToolContract.requirePublishedPins(graph);
        publisher.validatePinned(graph);
        var id = WorkflowExecutionIdentity.personal("platform-user:5","orders",9L);
        var result = engine.execute(graph, Map.of("platformUserId", 42,"projectCode","fake"),id);
        assertTrue(result.success(), result.code());
        assertEquals(List.of("erp","wms"),calls.stream().map(CallRequest::projectCode).toList());
        assertTrue(calls.stream().allMatch(r -> r.platformUserId()==5 && "9".equals(r.version())
                && "orders".equals(r.id()) && r.rootKind()==null && r.rootVersion()==null
                && r.parentVersion()==null && "lookup".equals(r.toolName())));
        assertTrue(result.answer().contains("0"));
        revoked=true;
        assertFalse(engine.execute(graph, Map.of(),id).success());
        assertEquals(List.of("erp","wms","erp"),calls.stream().map(CallRequest::projectCode).toList());
        assertThrows(IllegalArgumentException.class, () -> publisher.pin(flow.getGraphSpecJson(), flow));
        verifyNoInteractions(project);
    }

    @Test void publishedBusinessAliasFeedsTheNextOperationWithoutChangingItsPinOrIdentity() throws Exception {
        var graph = json.readValue(flow.getGraphSpecJson(), GraphSpec.class);
        var erp = graph.getNodes().get(0);
        var wms = graph.getNodes().get(1);
        erp.getConfig().put("outputAlias", "inventory");
        wms.getConfig().put("inputMapping", Map.of("quantity", "var.inventory.orders"));
        var validation = new RuntimeWorkflowReleaseValidationService(control, json,
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class));
        ReflectionTestUtils.setField(validation, "businessReads", reads);
        var report = validation.validateProposed(flow, graph);
        assertTrue(report.valid(), report.errors().toString());
        String published = publisher.pin(json.writeValueAsString(graph), flow);
        GraphSpecToolContract.requirePublishedPins(published);
        publisher.validatePinned(published);
        var result = engine.execute(published, Map.of(), WorkflowExecutionIdentity.personal("platform-user:5", "orders", 9L));
        assertTrue(result.success(), result.code());
        assertEquals(List.of("erp", "wms"), calls.stream().map(CallRequest::projectCode).toList());
        assertEquals(Map.of("quantity", 3), calls.get(1).arguments());
        assertTrue(calls.stream().allMatch(r -> r.platformUserId() == 5 && "9".equals(r.version())));

        revoked = true;
        assertFalse(engine.execute(published, Map.of(), WorkflowExecutionIdentity.personal("platform-user:5", "orders", 9L)).success());
        assertEquals(List.of("erp", "wms", "erp"), calls.stream().map(CallRequest::projectCode).toList());
    }

    @Test void aliasesStillFollowTheWorkflowNamespaceAndCannotIntroduceOtherConfig() throws Exception {
        var validation = new RuntimeWorkflowReleaseValidationService(control, json,
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class));
        ReflectionTestUtils.setField(validation, "businessReads", reads);
        var graph = json.readValue(flow.getGraphSpecJson(), GraphSpec.class);
        var erp = graph.getNodes().get(0);
        var wms = graph.getNodes().get(1);
        wms.getConfig().put("outputAlias", "inventory");
        for (String invalid : List.of("inventory", "sys", "__identity", "a.b")) {
            erp.getConfig().put("outputAlias", invalid);
            assertFalse(validation.validateProposed(flow, graph).valid(), invalid);
        }
        erp.getConfig().put("outputAlias", List.of("alias"));
        assertThrows(IllegalArgumentException.class, () -> BusinessReadBinding.read(erp));
        erp.getConfig().put("outputAlias", "orders");
        erp.getConfig().put("credentialRef", 1);
        assertThrows(IllegalArgumentException.class, () -> BusinessReadBinding.read(erp));
    }

    @Test void cannotBorrowSessionOrChooseACredentialAndDelegationIsExplicit() {
        String graph = publisher.pin(flow.getGraphSpecJson(),flow);
        assertFalse(engine.execute(graph, Map.of("userTrusted",true,"userId","platform-user:5"),
                WorkflowExecutionIdentity.fromAgent("default", null,null,"platform-user:5").forWorkflow("orders")).success());
        assertFalse(engine.execute(flow.getGraphSpecJson(), Map.of(),
                WorkflowExecutionIdentity.personal("platform-user:5","orders",9L)).success());
        assertTrue(calls.isEmpty());
        var id = WorkflowExecutionIdentity.personalAgent("platform-user:8","helper",3L);
        assertThrows(IllegalArgumentException.class, () -> WorkflowExecutionIdentity.forAgentExecution(11L,"erp",id));
        assertTrue(engine.execute(graph,Map.of(),id.forWorkflow("orders",9L)).success());
        assertTrue(calls.stream().allMatch(r -> "AGENT".equals(r.rootKind()) && "helper".equals(r.rootId())
                && "3".equals(r.rootVersion()) && r.parentVersion() == null));
        calls.clear();
        var delegated = id.forWorkflow("parent", 5L).forWorkflow("orders", 9L);
        assertTrue(engine.execute(graph, Map.of("rootVersion", "66", "parentVersion", "88"), delegated).success());
        assertTrue(calls.stream().allMatch(r -> "3".equals(r.rootVersion()) && "parent".equals(r.parentId())
                && "5".equals(r.parentVersion()) && "9".equals(r.version())));
        var forged = source("erp");
        forged.setConfig(Map.of("businessBinding",forged.getConfig().get("businessBinding"),"credentialRef",1,"inputMapping",Map.of()));
        assertThrows(IllegalArgumentException.class, () -> BusinessReadBinding.read(forged));
    }

    @Test void validationRejectsForeignProjectsAndEgress() throws Exception {
        var validation = new RuntimeWorkflowReleaseValidationService(control,json,
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class));
        ReflectionTestUtils.setField(validation,"businessReads",reads);
        GraphSpec graph = json.readValue(flow.getGraphSpecJson(), GraphSpec.class);
        var report = validation.validateProposed(flow,graph);
        assertTrue(report.valid(),report.errors().toString());
        flow.setProjectCode("erp");
        assertFalse(validation.validateProposed(flow,graph).valid());
        flow.setProjectCode(null);
        graph.getNodes().get(1).setType("HTTP_REQUEST");
        graph.getNodes().get(1).setConfig(Map.of("url","https://example.invalid/"));
        assertFalse(RuntimeBusinessWorkflowPolicy.readOnly(graph));
        assertFalse(validation.validateProposed(flow,graph).valid());
    }
}

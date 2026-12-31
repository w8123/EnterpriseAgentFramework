package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.capability.HttpApiDraftTrialPolicy;
import com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy;
import com.enterprise.ai.control.capability.CapabilityReviewGateway;
import com.enterprise.ai.control.capability.CatalogReadAuthorization;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ControlWorkflowReadOnlyTrialControllerTest {
    @Test void httpOwnerReadUsesTheOriginalInvokeGrantWithoutIntroducingPlatformRead() {
        assertEquals(HttpStatus.OK, controller.run(input()).getStatusCode());
        verify(owner).getHttpApi(1L, "42", CatalogReadAuthorization.resourceBody(session, PlatformPermissions.CAPABILITY_INVOKE));
        verify(access, never()).require(PlatformPermissions.PLATFORM_READ);
        verify(access, never()).requireProject(session, PlatformPermissions.PLATFORM_READ, 41L, "orders");
    }
    private final ObjectMapper json = new ObjectMapper();
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final CapabilityReviewGateway owner = mock(CapabilityReviewGateway.class);
    private final RuntimeManagementAccess access = mock(RuntimeManagementAccess.class);
    private final ControlToolAclDecisionService acl = mock(ControlToolAclDecisionService.class);
    private final ControlWorkflowReadOnlyTrialGateway gateway = mock(ControlWorkflowReadOnlyTrialGateway.class);
    private final PlatformPrincipal user = mock(PlatformPrincipal.class);
    private final PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(user, "isolated", null,
            List.of("implementer"), List.of(), List.of(new com.enterprise.ai.control.identity.PlatformPermissionGrant(
                    PlatformPermissions.CAPABILITY_INVOKE, "PROJECT", "orders")));
    private ControlWorkflowReadOnlyTrialController controller;
    private Map<String, Object> summary;
    private Map<String, Object> contract;
    private static final String API_REF = "http-api:orders:dev:" + "a".repeat(64);
    private static final String GRAPH = """
            {"schemaVersion":2,"nodes":[{"id":"api","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"%s"},
              "config":{"httpApiAssetId":1,"inputMapping":{"pathParams.id":"params.id"}}},
              {"id":"variable","type":"VARIABLE_ASSIGN","config":{"assignments":{"state":"nodeOutput.api.state"}}}],
              "edges":[{"from":"api","to":"variable"}],"entryNodeId":"api","exitNodeIds":["variable"]}
            """.formatted(API_REF);

    @BeforeEach void prepare() {
        when(user.getId()).thenReturn(42L);
        when(access.require(anyString())).thenReturn(session);
        when(runtime.workflowWorkingCopy("wf-api")).thenReturn(ResponseEntity.ok(Map.of(
                "workflowId", "wf-api", "projectId", 41L, "projectCode", "orders", "revision", "saved-r1",
                "status", "DRAFT", "graphSpecJson", GRAPH)));
        summary = new LinkedHashMap<>(Map.of("id", 1L, "projectId", 41L, "projectCode", "orders",
                "qualifiedName", API_REF, "environment", "dev", "httpMethod", "GET",
                "sourceConfirmed", true, "sourceStatus", "ACCEPTED", "acceptedContractHash", "a".repeat(64)));
        summary.put("candidateContractHash", "a".repeat(64)); summary.put("sourceSetRevision", "b".repeat(64));
        contract = new LinkedHashMap<>(Map.of("identity", Map.of("method", "GET", "routeTemplate", "/orders/{id}"),
                "sideEffect", "READ_ONLY", "parameters", List.of(Map.of("name", "id", "location", "PATH",
                        "required", true, "schema", Map.of("type", "string")))));
        contract.put("responses", List.of(Map.of("schema", Map.of("type", "object"),
                "contentTypes", List.of("application/json"))));
        contract.put("authentication", Map.of("state", "UNKNOWN"));
        when(owner.getHttpApi(org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.eq("42"), org.mockito.ArgumentMatchers.anyMap())).thenAnswer(call -> ResponseEntity.ok()
                .header(CatalogReadAuthorization.SCOPE, "PROJECT").header(CatalogReadAuthorization.PROJECT_ID, "41")
                .header(CatalogReadAuthorization.PROJECT_CODE, "orders").body(Map.of("summary", summary,
                "acceptedContract", contract)));
        when(acl.decide(session.roles(), 41L, "orders", "TOOL", API_REF)).thenReturn("ALLOW");
        when(gateway.run(any())).thenReturn(ResponseEntity.ok(Map.of("success", true)));
        controller = new ControlWorkflowReadOnlyTrialController(runtime, owner, access, acl, gateway, json);
    }

    private Map<String, Object> input() {
        return new LinkedHashMap<>(Map.of("workflowId", "wf-api", "expectedRevision", "saved-r1",
                "inputParams", Map.of("id", "O-321")));
    }

    @Test void browserCannotSupplyTrustGraphPinsActorOrCredentials() {
        for (String name : List.of("graphSpecJson", "projectId", "platformActorId", "allowedTargets", "credentialRef", "identity", "deadlineEpochMs", "platformTrialTraceId")) {
            var body = input(); body.put(name, "forged");
            assertEquals(HttpStatus.BAD_REQUEST, controller.run(body).getStatusCode());
        }
        var objectMessage = input(); objectMessage.put("message", Map.of("text", "forged"));
        assertEquals(HttpStatus.BAD_REQUEST, controller.run(objectMessage).getStatusCode());
        verifyNoInteractions(runtime, owner, acl, gateway);
    }

    @Test void sessionPermissionAndProjectGrantDenialsNeverSign() {
        when(access.require(PlatformPermissions.WORKFLOW_DEBUG)).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        assertThrows(ResponseStatusException.class, () -> controller.run(input()));
        doReturn(session).when(access).require(PlatformPermissions.WORKFLOW_DEBUG);
        when(access.require(PlatformPermissions.CAPABILITY_INVOKE)).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThrows(ResponseStatusException.class, () -> controller.run(input()));
        doReturn(session).when(access).require(PlatformPermissions.CAPABILITY_INVOKE);
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(access)
                .requireProject(session, PlatformPermissions.WORKFLOW_DEBUG, 41L, "orders");
        assertThrows(ResponseStatusException.class, () -> controller.run(input()));
        verifyNoInteractions(owner, acl, gateway);
    }

    @Test void revisionOwnerSourceReadOnlyAndAclAreAllFailClosed() {
        var old = input(); old.put("expectedRevision", "old");
        assertEquals(HttpStatus.CONFLICT, controller.run(old).getStatusCode());
        summary.put("projectCode", "other");
        assertEquals(HttpStatus.CONFLICT, controller.run(input()).getStatusCode());
        summary.put("projectCode", "orders"); summary.put("sourceConfirmed", false);
        assertEquals(HttpStatus.CONFLICT, controller.run(input()).getStatusCode());
        summary.put("sourceConfirmed", true); summary.put("candidateContractHash", "c".repeat(64));
        assertEquals(HttpStatus.CONFLICT, controller.run(input()).getStatusCode());
        summary.put("candidateContractHash", "a".repeat(64));
        for (String sideEffect : List.of("WRITE", "UNKNOWN", "")) {
            contract.put("sideEffect", sideEffect);
            assertEquals(HttpStatus.CONFLICT, controller.run(input()).getStatusCode());
        }
        contract.put("sideEffect", "READ_ONLY");
        when(acl.decide(anyList(), anyLong(), anyString(), anyString(), anyString())).thenReturn("DENY_NO_MATCH");
        assertEquals(HttpStatus.FORBIDDEN, controller.run(input()).getStatusCode());
        verifyNoInteractions(gateway);
    }

    @Test void buildsOneAttestedCommandOnlyFromSavedOwnerAndRealSession() {
        assertEquals(HttpStatus.OK, controller.run(input()).getStatusCode());
        var captor = ArgumentCaptor.forClass(WorkflowReadOnlyTrialPolicy.TrialCommand.class);
        verify(gateway).run(captor.capture());
        var command = captor.getValue();
        assertEquals("42", command.platformActorId()); assertEquals(41L, command.projectId());
        assertEquals("saved-r1", command.expectedRevision());
        assertEquals(HttpApiDraftTrialPolicy.graphSha256(GRAPH), command.graphSha256());
        assertEquals(Map.of("id", "O-321"), command.inputParams());
        assertEquals(List.of(WorkflowReadOnlyTrialPolicy.AllowedTarget.httpApi(new WorkflowReadOnlyTrialPolicy.Target(
                "api", null, 1L, API_REF, "HTTP_API"), "dev", "a".repeat(64), "b".repeat(64))),
                command.allowedTargets());
        assertEquals(WorkflowReadOnlyTrialPolicy.VERSION, command.contractVersion());
        assertNull(command.message());
        assertTrue(command.deadlineEpochMs() <= System.currentTimeMillis() + WorkflowReadOnlyTrialPolicy.MAX_DURATION_MS);
    }

    @Test void forwardsStructuredBusinessInputsWithoutFlattening() {
        var body = input();
        var page = Map.of("pageNo", 1, "pageSize", 10, "filters", List.of("螺丝", "螺母"));
        body.put("inputParams", Map.of("pageReqVO", page));
        assertEquals(HttpStatus.OK, controller.run(body).getStatusCode());
        var captor = ArgumentCaptor.forClass(WorkflowReadOnlyTrialPolicy.TrialCommand.class);
        verify(gateway).run(captor.capture());
        assertEquals(Map.of("pageReqVO", page), captor.getValue().inputParams());
    }

    private static final String MULTI_STEP = """
            {"schemaVersion":2,"nodes":[{"id":"input","type":"USER_INPUT","config":{}},
              {"id":"method","name":"查询产品","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"orders:normalize"},"config":{}},
              {"id":"extract","type":"PARAMETER_EXTRACT","config":{"extractMode":"expression",
               "fields":[{"name":"productId","expression":"nodeOutput.method.productId","type":"string"}]}},
              {"id":"api","name":"查询库存","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"%s"},
               "config":{"httpApiAssetId":1,"inputMapping":{"pathParams.id":"var.productId"}}},
              {"id":"answer","type":"ANSWER","config":{}}],"edges":[],"entryNodeId":"input","exitNodeIds":["answer"]}
            """.formatted(API_REF);

    @Test void wholeDraftPinsEveryReadOnlyTargetAndForwardsTheMessage() {
        prepareMethod();
        when(runtime.workflowWorkingCopy("wf-api")).thenReturn(ResponseEntity.ok(Map.of("workflowId", "wf-api",
                "projectId", 41L, "projectCode", "orders", "revision", "saved-r1", "status", "PUBLISHED",
                "graphSpecJson", MULTI_STEP)));
        var body = input(); body.put("message", "查一下螺丝的库存");
        assertEquals(HttpStatus.OK, controller.run(body).getStatusCode());
        var captor = ArgumentCaptor.forClass(WorkflowReadOnlyTrialPolicy.TrialCommand.class);
        verify(gateway).run(captor.capture());
        var command = captor.getValue();
        assertEquals(List.of("method", "api"), command.allowedTargets().stream()
                .map(WorkflowReadOnlyTrialPolicy.AllowedTarget::nodeId).toList());
        assertEquals("查一下螺丝的库存", command.message());
        assertEquals(HttpApiDraftTrialPolicy.graphSha256(MULTI_STEP), command.graphSha256());
        verify(acl).decide(session.roles(), 41L, "orders", "TOOL", "orders:normalize");
        verify(acl).decide(session.roles(), 41L, "orders", "TOOL", API_REF);
    }

    @Test void anyWriteTargetOrSideEffectNodeRefusesTheWholeDraftNamingTheNode() {
        Map<String, Object> method = prepareMethod();
        when(runtime.workflowWorkingCopy("wf-api")).thenReturn(ResponseEntity.ok(Map.of("workflowId", "wf-api",
                "projectId", 41L, "projectCode", "orders", "revision", "saved-r1", "status", "DRAFT",
                "graphSpecJson", MULTI_STEP)));
        method.put("sideEffect", "WRITE");
        var write = controller.run(input());
        assertEquals(HttpStatus.CONFLICT, write.getStatusCode());
        var body = (Map<?, ?>) write.getBody();
        assertEquals("BUSINESS_METHOD_TRIAL_READ_ONLY_REQUIRED", body.get("errorCode"));
        assertEquals("method", body.get("failedNodeId"));
        assertTrue(String.valueOf(body.get("errorMessage")).contains("「查询产品」"));
        method.put("sideEffect", "READ_ONLY");
        contract.put("sideEffect", "WRITE");
        var api = (Map<?, ?>) controller.run(input()).getBody();
        assertEquals("HTTP_API_TRIAL_READ_ONLY_REQUIRED", api.get("errorCode"));
        assertTrue(String.valueOf(api.get("errorMessage")).contains("「查询库存」"));

        when(runtime.workflowWorkingCopy("wf-api")).thenReturn(ResponseEntity.ok(Map.of("workflowId", "wf-api",
                "projectId", 41L, "projectCode", "orders", "revision", "saved-r1", "status", "DRAFT",
                "graphSpecJson", MULTI_STEP.replace("\"type\":\"ANSWER\"", "\"name\":\"打开单据\",\"type\":\"PAGE_ACTION\""))));
        var page = controller.run(input());
        assertEquals(HttpStatus.CONFLICT, page.getStatusCode());
        var pageBody = (Map<?, ?>) page.getBody();
        assertEquals("WORKFLOW_TRIAL_GRAPH_UNSUPPORTED", pageBody.get("errorCode"));
        assertTrue(String.valueOf(pageBody.get("errorMessage")).contains("「打开单据」（页面动作）"), String.valueOf(pageBody));
        assertEquals(1, ((List<?>) pageBody.get("blockedNodes")).size());
        verifyNoInteractions(gateway);
    }

    private Map<String, Object> prepareMethod() {
        String graph = """
                {"schemaVersion":2,"nodes":[{"id":"method","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"orders:normalize"},
                "config":{"inputMapping":{"orderNo":"params.orderNo"}}},
                {"id":"variable","type":"VARIABLE_ASSIGN","config":{"assignments":{"normalized":"nodeOutput.method"}}}],
                "edges":[{"from":"method","to":"variable"}],"entryNodeId":"method","exitNodeIds":["variable"]}
                """;
        when(runtime.workflowWorkingCopy("wf-api")).thenReturn(ResponseEntity.ok(Map.of("workflowId", "wf-api",
                "projectId", 41L, "projectCode", "orders", "revision", "saved-r1", "status", "DRAFT", "graphSpecJson", graph)));
        Map<String, Object> method = new LinkedHashMap<>();
        method.put("contractVersion", 1); method.put("name", "orders_normalize"); method.put("qualifiedName", "orders:normalize");
        method.put("sourceQualifiedName", "orders:normalize"); method.put("assetType", "BUSINESS_METHOD");
        method.put("projectId", 41L); method.put("projectCode", "orders"); method.put("enabled", true);
        method.put("sourceAvailability", "READY"); method.put("currentContractHash", "a".repeat(64));
        method.put("acceptedContractHash", "a".repeat(64)); method.put("sourceContractHash", "a".repeat(64));
        method.put("sideEffect", "READ_ONLY"); method.put("credentialAvailable", true);
        method.put("executionRevision", "c".repeat(64));
        method.put("businessIdentityRequired", false); method.put("executable", true); method.put("responseType", "String");
        method.put("parameters", List.of(Map.of("name", "orderNo", "type", "String", "required", true, "children", List.of(), "metadata", Map.of())));
        when(owner.getBusinessMethodInvocationContext("orders:normalize", "42")).thenAnswer(call -> ResponseEntity.ok(method));
        when(acl.decide(session.roles(), 41L, "orders", "TOOL", "orders:normalize")).thenReturn("ALLOW");
        return method;
    }
    private Map<String, Object> methodInput() {
        return Map.of("workflowId", "wf-api", "expectedRevision", "saved-r1", "inputParams", Map.of("orderNo", "A-1024"));
    }
    @Test void methodCommandUsesOwnerHashesNameProjectAndExactAcl() {
        prepareMethod(); assertEquals(HttpStatus.OK, controller.run(methodInput()).getStatusCode());
        var command = ArgumentCaptor.forClass(WorkflowReadOnlyTrialPolicy.TrialCommand.class); verify(gateway).run(command.capture());
        var target = command.getValue().allowedTargets().get(0);
        assertEquals("BUSINESS_METHOD", target.assetType()); assertEquals("orders_normalize", target.methodName());
        assertEquals("a".repeat(64), target.acceptedContractHash()); assertEquals("a".repeat(64), target.sourceContractHash());
        assertEquals("c".repeat(64), target.executionRevision());
        assertNull(target.environment()); assertNull(target.sourceSetRevision());
        verify(acl).decide(session.roles(), 41L, "orders", "TOOL", "orders:normalize");
    }
    @Test void methodOwnerDriftCannotSignAnExecutionCommand() {
        Map<String, Object> method = prepareMethod();
        for (var change : Map.<String, Object>of("enabled", false, "sourceAvailability", "DRIFT", "sideEffect", "UNKNOWN",
                "credentialAvailable", false, "businessIdentityRequired", true, "sourceContractHash", "b".repeat(64),
                "acceptedContractHash", "b".repeat(64), "projectId", 99L, "assetType", "UNCLASSIFIED", "executionRevision", "").entrySet()) {
            Object previous = method.put(change.getKey(), change.getValue());
            assertEquals(HttpStatus.CONFLICT, controller.run(methodInput()).getStatusCode(), change.getKey());
            method.put(change.getKey(), previous);
        }
        when(acl.decide(session.roles(), 41L, "orders", "TOOL", "orders:normalize")).thenReturn("DENY_NO_MATCH");
        assertEquals(HttpStatus.FORBIDDEN, controller.run(methodInput()).getStatusCode()); verifyNoInteractions(gateway);
    }
}

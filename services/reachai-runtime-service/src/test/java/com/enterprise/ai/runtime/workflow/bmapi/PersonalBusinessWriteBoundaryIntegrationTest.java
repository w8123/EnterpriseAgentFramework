package com.enterprise.ai.runtime.workflow.bmapi;

import com.enterprise.ai.common.agent.BusinessWriteContract;
import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialRuntime;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialService;
import com.enterprise.ai.runtime.execution.http.EmployeeBusinessTokenSource;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpEgressPolicy;
import com.enterprise.ai.runtime.internalauth.InMemoryInternalAuthNonceStore;
import com.enterprise.ai.runtime.internalauth.InternalServiceAuthFilter;
import com.enterprise.ai.runtime.internalauth.InternalServiceAuthProperties;
import com.enterprise.ai.runtime.internalauth.InternalServiceAuthVerifier;
import com.enterprise.ai.runtime.runops.RuntimeBusinessWriteController;
import com.enterprise.ai.runtime.runops.RuntimeBusinessWriteService;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.runops.consolehttpapi.RuntimeHttpApiConnectionService;
import com.enterprise.ai.runtime.workflow.bmapi.BusinessMethodWorkflowMcpE2eIntegrationTest.LoopbackBridge;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Write;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.WritePolicy;
import com.enterprise.ai.control.mcp.infrastructure.runtime.CapabilityItemContractResolver;
import com.enterprise.ai.control.runtime.BusinessApplicationDirectory;
import com.enterprise.ai.control.runtime.BusinessWriteExecutor;
import com.enterprise.ai.control.runtime.BusinessWriteExecutor.Step;
import com.enterprise.ai.control.runtime.BusinessWriteGateway;
import com.enterprise.ai.runtime.workflow.bmapi.BusinessMethodWorkflowMcpE2eIntegrationTest.Fixture;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real loopback HTTP, signature verification, Capability owner and SDK. Only synthetic orders in the isolated fixture. */
class PersonalBusinessWriteBoundaryIntegrationTest {
    private static final String AGENT = "sales";
    private static final String VERSION = "57";
    private static final long USER = 9L;
    private static final String EMPLOYEE = "employee-9";
    private static final String TENANT = "east";
    private static final List<String> ROLES = List.of("bmapi-fixture-role");
    private static final String PROJECT = "bmapi2d";
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    private BusinessWriteExecutor executor(Write write, ControlToolAclDecisionService acl, BusinessWriteGateway gateway) {
        var use = mock(ResourceAccessService.class);
        when(use.allowsPersonalUse(USER, "AGENT", AGENT)).thenReturn(true);
        when(use.isRegistered("AGENT", AGENT)).thenReturn(true);
        var runtime = mock(RuntimeProxyClient.class);
        when(runtime.getAgent(AGENT)).thenReturn(ResponseEntity.ok(Map.of(
                "id", AGENT, "enabled", true, "activeConfigVersionId", Long.parseLong(VERSION))));
        when(runtime.agentVersion(AGENT, Long.parseLong(VERSION))).thenReturn(ResponseEntity.ok(Map.of(
                "id", Long.parseLong(VERSION), "status", "ACTIVE", "agentId", AGENT, "configJson", "{}")));
        var people = mock(PersonalBusinessIdentity.class);
        var account = new BusinessSystemAccount(PROJECT, EMPLOYEE, "测试员工", ROLES);
        when(people.resolve(USER, PROJECT)).thenReturn(new PersonalBusinessIdentity.Resolution(
                new PersonalBusinessIdentity.Target(TENANT, 33L, account), null));
        var grants = mock(InternalToolDirectory.class);
        when(grants.writes(AGENT, VERSION, null)).thenReturn(List.of(write));
        when(grants.selectedWrite(AGENT, VERSION, PROJECT, write.tool().sourceKind().name(), write.tool().sourceRef()))
                .thenReturn(Optional.of(write));
        return new BusinessWriteExecutor(new BusinessApplicationDirectory(use, runtime), people, grants, acl, gateway, json);
    }

    private Step step(BusinessWriteExecutor executor, Map<String,Object> arguments) {
        var options = executor.options(USER, AGENT, VERSION);
        assertEquals(1, options.size());
        var option = options.get(0);
        return new Step(option.projectId(), option.projectCode(), option.sourceKind(), option.sourceRef(),
                option.version(), arguments);
    }

    @Test void approvedSdkWriteReachesOneVerifiedEmployeeAndCannotBeReplayedAfterReceiptLoss() throws Exception {
        try (var fixture = new Fixture(json)) {
            fixture.startWriteFixture();
            fixture.registerWriteMethods(true);
            fixture.grantWriteAcl();
            String ref = StatefulWriteBusinessFixture.QUALIFIED_NAME;
            var definition = fixture.sourceToolDefinition(ref);
            assertEquals(PROJECT, definition.get("projectCode"));
            assertEquals("BUSINESS_METHOD", definition.get("assetType"));
            assertEquals("WRITE", definition.get("sideEffect"));
            assertEquals("READY", definition.get("sourceAvailability"));
            assertTrue(String.valueOf(definition.get("executionRevision")).matches("[a-f0-9]{64}"));
            long owner = ((Number) definition.get("projectId")).longValue();
            var upstream = mock(CapabilityProxyClient.class);
            when(upstream.getToolDefinition(ref)).thenReturn(ResponseEntity.ok(definition));
            var tool = new CapabilityItemContractResolver(upstream, json).resolve(ref, owner, PROJECT);
            var executor = executor(new Write(owner, PROJECT, 1, "a".repeat(64), tool,
                    "b".repeat(64), WritePolicy.CONFIRM_APPROVAL_RESUME, java.util.Set.of("PERSONAL"), null), fixture.personalWriteAcl(),
                    fixture.personalWriteGateway());
            var step = step(executor, Map.of("orderNo", "TEST-51", "note", "isolated approved note"));
            String proof = executor.preflight(USER, AGENT, VERSION, step);
            fixture.assertPersonalWrite(0, TENANT, EMPLOYEE, ROLES);
            var execution = "dispatch-" + UUID.randomUUID();
            var receipt = executor.execute(USER, AGENT, VERSION, step, proof, execution, () -> true);
            assertEquals("SUCCEEDED", receipt.status(), receipt.toString());
            assertNotNull(receipt.runId());
            assertFalse(receipt.toString().contains("isolated approved note"));
            fixture.assertPersonalWrite(1, TENANT, EMPLOYEE, ROLES);
            var duplicate = executor.execute(USER, AGENT, VERSION, step, proof, execution, () -> true);
            assertEquals("UNKNOWN", duplicate.status());
            assertEquals(receipt.traceId(), duplicate.traceId());
            fixture.assertPersonalWrite(1, TENANT, EMPLOYEE, ROLES);
            fixture.dropNextWriteSdkResponse();
            var lost = "dispatch-" + UUID.randomUUID();
            var uncertain = executor.execute(USER, AGENT, VERSION, step, proof, lost, () -> true);
            assertEquals("UNKNOWN", uncertain.status());
            fixture.assertPersonalWrite(2, TENANT, EMPLOYEE, ROLES);
            assertEquals("UNKNOWN", executor.execute(USER, AGENT, VERSION, step, proof, lost, () -> true).status());
            fixture.assertPersonalWrite(2, TENANT, EMPLOYEE, ROLES);
            fixture.setWriteAcl(false);
            assertEquals("FAILED", executor.execute(USER, AGENT, VERSION, step, proof, "after-revocation", () -> true).status());
            fixture.setWriteAcl(true);
            fixture.syncWriteDrift();
            assertEquals("FAILED", executor.execute(USER, AGENT, VERSION, step, proof, "after-source-change", () -> true).status());
            fixture.assertPersonalWrite(2, TENANT, EMPLOYEE, ROLES);
        }
    }

    @RestController
    static final class LocalOrders {
        final List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile int status = 200;
        volatile Map<String,Object> reply = Map.of("success", true);

        @PostMapping("/orders")
        ResponseEntity<Map<String,Object>> create(@RequestHeader("Authorization") String authorization,
                                                   @RequestBody Map<String,Object> body) {
            calls.add((authorization.equals("Bearer employee-fixture") ? "employee" : "incorrect")
                    + ":" + body.get("quantity"));
            return ResponseEntity.status(status).body(reply);
        }
    }

    @Test void directHttpUsesStrictEmployeeCredentialsAndRequiresAConfirmedBusinessResult() throws Exception {
        var orders = new LocalOrders();
        var transport = mock(RuntimeCapabilityCatalogClient.class);
        var connections = mock(RuntimeHttpApiConnectionService.class);
        var credentials = mock(RuntimeWorkflowCredentialService.class);
        var tokens = mock(EmployeeBusinessTokenSource.class);
        var http = new WorkflowHttpClient(json, WorkflowHttpEgressPolicy.permissiveForTests(), credentials, tokens);
        var runs = mock(RuntimeRunLifecycleService.class);
        when(runs.claimBusinessWrite(anyString(), anyString(), eq(AGENT), eq(57L), eq("HTTP_API"), anyString(), any()))
                .thenReturn(88L);
        var controller = new RuntimeBusinessWriteController(new RuntimeBusinessWriteService(
                transport, connections, http, runs, json));
        String isolatedKey = "isolated-fixture-" + UUID.randomUUID();
        var properties = new InternalServiceAuthProperties(isolatedKey, "", 300, 600, 1000, 1048576, new org.springframework.mock.env.MockEnvironment());
        var verification = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(
                properties, new InMemoryInternalAuthNonceStore()), properties);
        try (var target = LoopbackBridge.start(MockMvcBuilders.standaloneSetup(orders).build());
             var runtime = LoopbackBridge.start(MockMvcBuilders.standaloneSetup(controller).addFilters(verification).build())) {
            var gateway = new BusinessWriteGateway(json, new InternalServiceAuthSigner(isolatedKey), runtime.baseUrl());
            String ref = "http-api:" + PROJECT + ":default:" + "a".repeat(64);
            String hash = "a".repeat(64);
            var contract = json.readTree("""
                    {"identity":{"method":"POST","routeTemplate":"/orders",
                        "mappingConditions":{"consumes":["application/json"],"produces":["application/json"],"conditions":[]}},
                     "parameters":[],"requestBody":{"required":true,"contentTypes":["application/json"],
                        "schema":{"type":"object","properties":{"quantity":{"type":"integer"}},"required":["quantity"]}},
                     "responses":[{"status":"200","schema":{"type":"object"},"contentTypes":["application/json"]}],
                     "authentication":{"state":"UNKNOWN","schemes":[],"requiredHeaderNames":[]},"sideEffect":"WRITE"}
                    """);
            var owner = new HttpApiConsoleContracts.ExecutionContext(HttpApiConsoleContracts.VERSION, 18L, ref,
                    7L, PROJECT, "default", "POST", "/orders", true, "ACCEPTED", null,
                    hash, hash, "b".repeat(64), contract, false, "write", true, null);
            when(transport.getHttpApiMcpExecutionContext(ref, PROJECT))
                    .thenReturn(new HttpApiConsoleContracts.McpExecutionContext(owner, false));
            when(connections.view(owner)).thenReturn(new HttpApiConsoleContracts.ConnectionView(
                    ref, 7L, PROJECT, "default", target.baseUrl(), "BEARER", "cred", "员工", hash, 3L,
                    "CONFIGURED", null, target.baseUrl() + "/orders", null,
                    true, "OVERRIDE", false, true, 1L, null));
            when(connections.snapshot(owner)).thenReturn(new RuntimeHttpApiConnectionService.ConnectionSnapshot(
                    7L, PROJECT, "default", target.baseUrl(), "BEARER", "cred", 3L, "OVERRIDE", 1L));
            var credential = new RuntimeWorkflowCredentialRuntime("cred", "员工", "BEARER",
                    Map.of("token", "project-fixture"), hash);
            when(connections.selectedCredential("BEARER", "cred", owner)).thenReturn(credential);
            when(credentials.resolve(eq("cred"), any())).thenReturn(Optional.of(credential));
            var acl = mock(ControlToolAclDecisionService.class);
            when(acl.decide(ROLES, 7L, PROJECT, "TOOL", ref)).thenReturn("ALLOW");
            var tool = new McpToolProjection("create", "新增测试订单", """
                    {"type":"object","properties":{"quantity":{"type":"integer"}},"required":["quantity"]}
                    """, McpPublicationItemKind.HTTP_API, ref, null, "WRITE", hash, "WRITE", 1);
            var executor = executor(new Write(7L, PROJECT, 1, hash, tool,
                    "b".repeat(64), WritePolicy.CONFIRM_APPROVAL_RESUME, java.util.Set.of("PERSONAL"), null), acl, gateway);
            var step = step(executor, Map.of("quantity", 3));
            when(tokens.resolve(any())).thenReturn(EmployeeBusinessTokenSource.Resolution.NONE);
            assertThrows(ResponseStatusException.class, () -> executor.preflight(USER, AGENT, VERSION, step));
            when(tokens.resolve(any())).thenReturn(new EmployeeBusinessTokenSource.Resolution(
                    EmployeeBusinessTokenSource.PREFERRED, List.of(target.baseUrl()), "employee-fixture"));
            String proof = executor.preflight(USER, AGENT, VERSION, step);
            assertTrue(orders.calls.isEmpty());
            assertEquals(2, runtime.requestsFor("POST", BusinessWriteContract.CHECK));
            assertEquals(0, runtime.requestsFor("POST", BusinessWriteContract.EXECUTE));
            assertEquals(BusinessWriteContract.SOURCE, runtime.lastIdentitySource());
            assertEquals("SUCCEEDED", executor.execute(USER, AGENT, VERSION, step, proof, "http-1", () -> true).status());
            orders.status = 202;
            assertEquals("UNKNOWN", executor.execute(USER, AGENT, VERSION, step, proof, "http-2", () -> true).status());
            orders.status = 200;
            orders.reply = Map.of("data", Map.of("quantity", 3));
            assertEquals("UNKNOWN", executor.execute(USER, AGENT, VERSION, step, proof, "http-3", () -> true).status());
            orders.reply = Map.of("code", 500, "success", true);
            assertEquals("UNKNOWN", executor.execute(USER, AGENT, VERSION, step, proof, "http-4", () -> true).status());
            orders.reply = Map.of("status", 200, "data", Map.of("quantity", 3));
            assertEquals("UNKNOWN", executor.execute(USER, AGENT, VERSION, step, proof, "http-5", () -> true).status());
            orders.reply = Map.of("success", true, "pending", true);
            assertEquals("UNKNOWN", executor.execute(USER, AGENT, VERSION, step, proof, "http-6", () -> true).status());
            when(tokens.resolve(any())).thenReturn(EmployeeBusinessTokenSource.Resolution.NONE);
            assertEquals("FAILED", executor.execute(USER, AGENT, VERSION, step, proof, "http-7", () -> true).status());
            assertEquals(Collections.nCopies(6, "employee:3"), orders.calls);
            assertEquals(6, runtime.requestsFor("POST", BusinessWriteContract.EXECUTE));
            verify(tokens, atLeastOnce()).resolve(argThat(actor -> actor != null && TENANT.equals(actor.tenantId())
                    && EMPLOYEE.equals(actor.userId()) && PROJECT.equals(actor.projectCode()) && ROLES.equals(actor.roles())));
        } finally {
            http.close();
        }
    }
}

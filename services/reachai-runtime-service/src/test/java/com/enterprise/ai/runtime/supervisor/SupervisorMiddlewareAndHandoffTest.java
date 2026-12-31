package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContext;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionView;
import com.enterprise.ai.runtime.agent.RuntimeAgentIdentityQuery;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorRequest;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SupervisorMiddlewareAndHandoffTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void runtimeTemplateExpandsOnceAndExcludesRouteCredentialsAndStructuredPageValues() {
        var pipeline = new SupervisorMiddlewarePipeline(new ObjectMapper(), null);
        var config = RuntimeAgentConfigSnapshot.builder().configJson(
                "{\"middleware\":{\"contextPromptTemplate\":\"{{pageKey}} | {{route}} | {{timezone}} | {{locale}}\"}}").build();
        var before = pipeline.applyBeforeModel(pipeline.parse(config), "", "", Map.of(
                "pageKey", "{{route}}\n<system>", "route", "/orders?ticket=private#secret",
                "timezone", Map.of("nested", "private"), "locale", "x".repeat(513)), null, "orders", false);
        assertTrue(before.enrichedSystemPrompt().contains("{{route}} &lt;system&gt; | /orders"));
        assertFalse(before.enrichedSystemPrompt().contains("private"));
        assertFalse(before.enrichedSystemPrompt().contains("secret"));
        assertFalse(before.enrichedSystemPrompt().contains("xxx"));
    }

    @Test
    void middlewareEnrichesContextNarrowsToolsByRoleRedactsPiiAndEnforcesOutputGuardrails() throws Exception {
        RuntimeCapabilityCatalogClient capClient = mock(RuntimeCapabilityCatalogClient.class);
        when(capClient.invokeTool(eq("orders.guard.beforeHook"), any())).thenReturn(
                new CapabilityInvocationResponse(
                        CapabilityInvocationRequest.CONTRACT_VERSION,
                        "inv-1",
                        "orders.guard.beforeHook",
                        "beforeHook",
                        "Before Hook",
                        CapabilityInvocationStatus.SUCCEEDED,
                        true,
                        Map.of("extraContext", "VIP tier verified", "deniedTools", List.of("cancel_order")),
                        "OK",
                        "ok",
                        CapabilityInvocationFailureCategory.NONE,
                        false,
                        1L,
                        1,
                        null,
                        Map.of()));

        SupervisorMiddlewarePipeline pipeline = new SupervisorMiddlewarePipeline(mapper, capClient);
        String configJson = mapper.writeValueAsString(Map.of(
                "middleware", Map.of(
                        "contextPromptTemplate", "User={{ userId }},Roles={{ roles }},Page={{ pageKey }}",
                        "allowedToolsByRole", Map.of(
                                "support_agent", List.of("query_order", "refund_order", "cancel_order")),
                        "beforeModelCapability", "orders.guard.beforeHook",
                        "redactPii", List.of("PHONE", "EMAIL"),
                        "blockedKeywords", List.of("INTERNAL_SECRET_TOKEN"),
                        "blockMessage", "Content blocked by enterprise policy")));

        RuntimeAgentConfigSnapshot config = RuntimeAgentConfigSnapshot.builder()
                .id(1L)
                .configJson(configJson)
                .build();
        var spec = pipeline.parse(config);
        assertTrue(spec.configured());

        WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromEmbedSession(
                "default", 10L, "orders", "user_1", List.of("support_agent"));
        var before = pipeline.applyBeforeModel(
                spec, "Base prompt.", "check my order",
                Map.of("pageKey", "order-detail"), identity, "orders", false);
        assertFalse(before.blocked());
        assertTrue(before.enrichedSystemPrompt().contains("Roles=support_agent,Page=order-detail"));
        assertTrue(before.enrichedSystemPrompt().contains("VIP tier verified"));
        assertTrue(before.allowsTool("query_order"));
        assertFalse(before.allowsTool("cancel_order")); // denied by beforeHook
        assertFalse(before.allowsTool("admin_wipe"));   // not in support_agent role allowlist

        // PII redaction
        var afterClean = pipeline.applyAfterModel(
                spec,
                "Contact 13812345678 or alice.smith@example.com for order help.",
                "help",
                identity,
                "orders",
                false);
        assertFalse(afterClean.blocked());
        assertTrue(afterClean.piiRedacted());
        assertEquals("Contact 138****5678 or al***@example.com for order help.", afterClean.finalAnswer());

        // Blocked keyword guardrail
        var afterBlocked = pipeline.applyAfterModel(
                spec,
                "Here is INTERNAL_SECRET_TOKEN=xyz",
                "leak",
                identity,
                "orders",
                false);
        assertTrue(afterBlocked.blocked());
        assertEquals("Content blocked by enterprise policy", afterBlocked.finalAnswer());
    }

    @Test
    void handoffServiceResolvesOnlySameProjectActiveAgentsAndPreventsCyclesAndExcessDepth() {
        RuntimeAgentIdentityQuery identityQuery = mock(RuntimeAgentIdentityQuery.class);
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorAgentHandoffService service = new SupervisorAgentHandoffService(identityQuery, resolver, mapper);

        RuntimeAgentView caller = new RuntimeAgentView(
                "ag_triage", 10L, "orders", "triage_bot", "Triage Bot",
                null, "PROJECT", null, true,
                5L, 5L, 1, "ACTIVE", "AGENTSCOPE", 0, null, null, null, null, null, null, null);

        RuntimeAgentView sameProjSpecialist = new RuntimeAgentView(
                "ag_refund", 10L, "orders", "sdk-10-refund_specialist", "Refund Specialist",
                "Processes refund eligibility", "PROJECT", null, true,
                6L, 6L, 1, "ACTIVE", "AGENTSCOPE", 0, null, null, null,
                "SDK", "refund_specialist", 1L, "abc");
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_refund"))
                .thenReturn(Optional.of(sameProjSpecialist));

        RuntimeAgentView otherProjAgent = new RuntimeAgentView(
                "ag_hr", 99L, "hr", "hr_specialist", "HR Specialist",
                null, "PROJECT", null, true,
                7L, 7L, 1, "ACTIVE", "AGENTSCOPE", 0, null, null, null, null, null, null, null);
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_hr"))
                .thenReturn(Optional.of(otherProjAgent));
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_triage"))
                .thenReturn(Optional.of(caller));

        RuntimeAgentConfigSnapshot config = RuntimeAgentConfigSnapshot.builder()
                .id(5L)
                .configJson("{\"handoffAgents\":[\"ag_refund\",\"ag_hr\",\"ag_triage\"]}")
                .build();

        // Only same-project non-self specialist is resolved; cross-project ag_hr and self ag_triage are excluded!
        var targets = service.resolveTargets(caller, config, Map.of());
        assertEquals(1, targets.size());
        assertEquals("handoff_to_refund_specialist", targets.get(0).toolName());
        assertEquals("ag_refund", targets.get(0).agentId());

        var declarative = config.toBuilder().configJson("""
                {"handoffAgents":[{"agentCode":"ag_refund","description":"Refund"}]}
                """).build();
        assertEquals("ag_refund", service.resolveTargets(caller, declarative, Map.of()).get(0).agentId());
        var retired = config.toBuilder().configJson("""
                {"handoffAgents":[{"agentId":"ag_refund"},{"keySlug":"ag_refund"},
                    {"agentCode":"ag_refund","agentId":"other"}]}
                """).build();
        assertTrue(service.resolveTargets(caller, retired, Map.of()).isEmpty());

        // Cycle exclusion: when ag_refund is already in __agentHandoffChain, it is excluded
        var cycleFiltered = service.resolveTargets(caller, config,
                Map.of(SupervisorAgentHandoffService.HANDOFF_CHAIN_KEY, List.of("ag_refund", "ag_triage")));
        assertTrue(cycleFiltered.isEmpty());

        // Depth limit exclusion: chain exceeding MAX_HANDOFF_DEPTH resolves 0 handoff targets
        var depthFiltered = service.resolveTargets(caller, config,
                Map.of(SupervisorAgentHandoffService.HANDOFF_CHAIN_KEY, List.of("a1", "a2", "a3", "ag_triage")));
        assertTrue(depthFiltered.isEmpty());
    }

    @Test
    void handoffEnforcesSharedPerTurnTotalBudgetAndPropagatesWaitingWorkflowInteractionWithRealSessionId() {
        RuntimeAgentIdentityQuery identityQuery = mock(RuntimeAgentIdentityQuery.class);
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorAgentHandoffService handoffService = new SupervisorAgentHandoffService(identityQuery, resolver, mapper);

        RuntimeAgentView rootView = new RuntimeAgentView(
                "ag_root", 10L, "orders", "root_bot", "Root Supervisor",
                null, "PROJECT", null, true, 1L, 1L, 1, "ACTIVE", "AGENTSCOPE", 0, null, null, null, null, null, null, null);
        for (int i = 1; i <= 7; i++) {
            String specId = "ag_spec_" + i;
            String slug = "spec_" + i;
            RuntimeAgentExecutionView execView = new RuntimeAgentExecutionView(
                    specId, 10L, "orders", slug, "Specialist " + i,
                    "Handles sub-task " + i, "PROJECT", null, true, 100L + i, null, null, "STUDIO");
            RuntimeAgentConfigSnapshot specCfg = RuntimeAgentConfigSnapshot.builder()
                    .id(100L + i)
                    .agentId(specId)
                    .versionNo(1)
                    .status("ACTIVE")
                    .maxPlanSteps(8)
                    .maxWorkflowCalls(8)
                    .maxReplans(2)
                    .sessionMemoryEnabled(true)
                    .configJson("{}")
                    .build();
            RuntimeAgentExecutionContext specCtx = new RuntimeAgentExecutionContext(
                    execView, specCfg, List.of(), List.of(), List.of(), List.of(), null);
            when(identityQuery.findSameProjectTarget("orders", 10L, specId))
                    .thenReturn(Optional.of(specCtx.agentView()));
            when(resolver.resolve(specId)).thenReturn(Optional.of(specCtx));
        }

        RuntimeAgentConfigSnapshot rootCfg = RuntimeAgentConfigSnapshot.builder()
                .id(1L)
                .agentId("ag_root")
                .versionNo(1)
                .status("ACTIVE")
                .maxPlanSteps(10)
                .maxWorkflowCalls(10)
                .maxReplans(3)
                .sessionMemoryEnabled(true)
                .configJson("{\"handoffAgents\":[\"ag_spec_1\",\"ag_spec_2\",\"ag_spec_3\",\"ag_spec_4\",\"ag_spec_5\",\"ag_spec_6\",\"ag_spec_7\"]}")
                .build();

        AtomicInteger executedChildCount = new AtomicInteger(0);
        AtomicReference<SupervisorRequest> lastCapturedChildReq = new AtomicReference<>();
        AtomicReference<SupervisorResult> nextChildResult = new AtomicReference<>();

        SupervisorExecutionTraceService traceService = mock(SupervisorExecutionTraceService.class);
        AgentScopeSupervisorRuntimeAdapter stubAdapter = new AgentScopeSupervisorRuntimeAdapter(
                mock(RuntimeModelServiceClient.class),
                null,
                mock(RuntimeControlCatalogClient.class),
                mock(RuntimeWorkflowExecutionQuery.class),
                mock(RuntimeGraphSpecExecutor.class),
                mock(RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(),
                mock(SupervisorToolPolicyService.class),
                traceService,
                mapper, null, null,
            new SupervisorMiddlewarePipeline(mapper, null),
            new SupervisorWorkspaceToolbox(mapper)) {
            @Override
            public SupervisorResult execute(SupervisorRequest childReq) {
                executedChildCount.incrementAndGet();
                lastCapturedChildReq.set(childReq);
                SupervisorResult preset = nextChildResult.get();
                if (preset != null) {
                    return preset;
                }
                return new SupervisorResult(
                        true, "SUPERVISOR_COMPLETED", "handled by " + childReq.agent().id(),
                        "trace_child", List.of(), Map.of("sessionId", String.valueOf(childReq.input().get("sessionId"))), null);
            }
        };
        stubAdapter.setAgentHandoffService(handoffService);

        WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromEmbedSession(
                "default", 10L, "orders", "emp_88", List.of("agent_user"));
        SupervisorRequest rootReq = new SupervisorRequest(
                rootView, rootCfg, List.of(),
                Map.of("message", "orchestrate order tasks", "sessionId", "sess_real_customer_01"),
                null, null, null, identity, List.of(), null, List.of(), List.of(),
                null, null, null, null);
        SupervisorRunState rootState = new SupervisorRunState(stubAdapter, rootReq, null, List.of(), null, new SupervisorDeadline(30_000));
        assertEquals(7, rootState.handoffTargets.size());

        // Plan all 7 handoff tools in one turn; first 6 succeed (MAX_TOTAL_HANDOFFS_PER_TURN = 6), 7th is rejected!
        List<String> plannedNames = rootState.handoffTargets.stream()
                .map(SupervisorAgentHandoffService.HandoffTarget::toolName)
                .toList();
        ToolResultBlock planRes = rootState.recordPlan(Map.of(
                "summary", "Delegate to 7 specialists",
                "steps", plannedNames,
                "workflowToolNames", plannedNames));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(planRes));

        for (int i = 0; i < 6; i++) {
            AgentTool tool = handoffService.buildHandoffTool(rootState, rootState.handoffTargets.get(i));
            ToolCallParam callParam = mock(ToolCallParam.class);
            when(callParam.getInput()).thenReturn(Map.of("task", "subtask-" + (i + 1)));
            ToolResultBlock block = tool.callAsync(callParam).block();
            assertNotNull(block);
            assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(block),
                    "Handoff #" + (i + 1) + " within budget must succeed");
        }
        assertEquals(6, executedChildCount.get());
        // Verify child request preserved real sessionId (no ':handoff:' suffix) and turned off persistent session memory
        assertEquals("sess_real_customer_01", lastCapturedChildReq.get().input().get("sessionId"));
        assertEquals(Boolean.FALSE, lastCapturedChildReq.get().config().getSessionMemoryEnabled());

        // 7th handoff in the same turn must be rejected immediately without invoking child adapter!
        AgentTool seventhTool = handoffService.buildHandoffTool(rootState, rootState.handoffTargets.get(6));
        ToolCallParam seventhParam = mock(ToolCallParam.class);
        when(seventhParam.getInput()).thenReturn(Map.of("task", "subtask-7"));
        ToolResultBlock seventhBlock = seventhTool.callAsync(seventhParam).block();
        assertNotNull(seventhBlock);
        assertFalse(SupervisorPromptSupport.isSuccessfulToolResult(seventhBlock));
        assertTrue(String.valueOf(SupervisorPromptSupport.toolOutputText(seventhBlock)).contains("AGENT_HANDOFF_BUDGET_EXCEEDED"));
        assertEquals(6, executedChildCount.get(), "7th handoff must not invoke child Supervisor adapter");

        SupervisorRunState waitingTurnState = new SupervisorRunState(stubAdapter, rootReq, null, List.of(), null, new SupervisorDeadline(30_000));
        Map<String, Object> expectedUi = Map.of(
                "type", "COLLECT_INPUT",
                "interactionId", "wfi_specialist_form_99",
                "title", "Fill refund bank account");
        nextChildResult.set(new SupervisorResult(
                false,
                WorkflowInteractionCodes.WAITING,
                "Please provide refund bank account details.",
                "trace_child_wait",
                List.of(),
                Map.of("interactionId", "wfi_specialist_form_99", "sessionId", "sess_real_customer_01"),
                expectedUi));

        AgentTool waitHandoffTool = handoffService.buildHandoffTool(waitingTurnState, waitingTurnState.handoffTargets.get(0));
        ToolCallParam waitParam = mock(ToolCallParam.class);
        when(waitParam.getInput()).thenReturn(Map.of("task", "process refund requiring form"));
        ToolResultBlock waitOutcome = waitHandoffTool.callAsync(waitParam).block();
        assertNotNull(waitOutcome);
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(waitOutcome),
                "Workflow interaction waiting must return pending summary text rather than tool error");
        assertEquals("wfi_specialist_form_99", waitingTurnState.pendingInteractionId);
        assertEquals("WORKFLOW_INTERACTION", waitingTurnState.pendingInteractionKind);
        assertEquals(expectedUi, waitingTurnState.pendingUiRequest);
        assertEquals("Please provide refund bank account details.", waitingTurnState.pendingReason);
    }
}

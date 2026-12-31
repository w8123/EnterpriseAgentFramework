package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContext;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionView;
import com.enterprise.ai.runtime.agent.RuntimeAgentIdentityQuery;
import com.enterprise.ai.runtime.agent.RuntimeAgentMemoryPolicy;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.InputDefaults;
import com.enterprise.ai.runtime.client.control.RuntimePersonalMemoryClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalMemoryClient.ToolResponse;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.TrustedPersonalMemoryContext;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorRequest;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorResult;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeMemoryAccessTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final RuntimePersonalMemoryClient client = mock(RuntimePersonalMemoryClient.class);
    private final RuntimeMemoryAccess access = new RuntimeMemoryAccess(client, mapper);
    private final RuntimeAgentView root = new RuntimeAgentView("a", 10L, "alpha", "root", "Root",
            null, "PROJECT", null, true, 1L, 1L, 1, "ACTIVE", "AGENTSCOPE", 0, null, null, null, null, null, null, null);
    private final WorkflowExecutionIdentity actor = WorkflowExecutionIdentity.fromEmbedSession(
            "default", 10L, "alpha", "CaseUser", List.of("agent_user"));
    private final RuntimeAgentConfigSnapshot config = RuntimeAgentConfigSnapshot.builder().id(1L).agentId("a")
            .versionNo(1).status("ACTIVE").maxPlanSteps(8).maxWorkflowCalls(8).maxReplans(2)
            .sessionMemoryEnabled(true).personalMemoryRead(true).personalMemoryWrite("EXPLICIT")
            .configJson("{\"handoffAgents\":[\"detail\"]}").build();

    private static Map<String,Object> body(String original) {
        return new LinkedHashMap<>(Map.of("message", original, "sessionId", "s", "traceId", "trace", "__memoryTurnId", "t"));
    }

    private static ToolResponse context(boolean read, boolean write) {
        return new ToolResponse(true, "CONTEXT", null, null, null, null, null, null, null, List.of(),
                false, null, Map.of("schema", "reachai-personal-memory-context-v1", "memories", List.of(
                Map.of("id", 5, "type", "PREFERENCE", "projectCode", "alpha", "content", "PREF_PRIVATE", "revision", "9"),
                Map.of("id", 6, "type", "NOTE", "projectCode", "beta", "content", "wrong"))), read, write, null, null);
    }

    @Test
    void contextIsCheckedEveryTimeAndDoesNotBroadenAnySwitch() {
        when(client.execute(any())).thenReturn(context(true, true), context(false, false)).thenThrow(new IllegalStateException());
        var first = access.resolve(root, config, actor, body("查询"), false);
        assertEquals(1, first.context().memories().size());
        assertEquals("9", first.context().memories().get(0).revision());
        assertTrue(first.grant().defaults());
        assertTrue(first.grant().write());
        var next = access.resolve(root, config, actor, body("查询"), false);
        assertFalse(next.grant().read());
        assertFalse(next.grant().write());
        assertFalse(next.grant().defaultsUnavailable());
        assertTrue(next.context().isEmpty());
        var unavailable = access.resolve(root, config, actor, body("查询"), false);
        assertEquals("UNAVAILABLE", unavailable.status());
        assertTrue(unavailable.grant().defaultsUnavailable());
        assertFalse(unavailable.grant().defaults());
        assertFalse(unavailable.grant().write());
        verify(client, times(3)).execute(argThat(request -> "CONTEXT".equals(request.operation())
                && "CaseUser".equals(request.userId()) && "alpha".equals(request.projectCode())));
    }

    @Test
    void failedLookupRequiresReconfirmationOnlyForEligibleEmbeddedReads() {
        var failure = new ToolResponse(false, null, null, null, null, null, null, null, null, List.of(),
                false, "UNAVAILABLE",
                        Map.of(), null, null, null, null);
        var missingRead = new ToolResponse(true, "CONTEXT", null, null, null, null, null, null, null, List.of(),
                false, null, Map.of(), null, true, null, null);
        when(client.execute(any())).thenReturn(failure, null, missingRead).thenThrow(new IllegalStateException("timeout"));
        for (int i = 0; i < 4; i++) {
            var turn = access.resolve(root, config, actor, body("查询"), i % 2 != 0);
            assertEquals("UNAVAILABLE", turn.status());
            assertTrue(turn.context().isEmpty());
            assertTrue(turn.grant().defaultsUnavailable());
            assertEquals("t", turn.grant().turnId());
            assertNull(turn.grant().original());
            assertFalse(turn.grant().read() || turn.grant().write() || turn.grant().defaults());
            assertEquals(turn.grant(), turn.grant().forChild(config, actor));
            assertEquals(RuntimeMemoryAccess.Grant.NONE, turn.grant().restrict(config, actor, true));
            assertEquals(RuntimeMemoryAccess.Grant.NONE, turn.grant().forChild(
                    config.toBuilder().personalMemoryRead(false).build(), actor));
        }
        var platform = WorkflowExecutionIdentity.fromAgent("default", null, null, "42");
        var other = WorkflowExecutionIdentity.fromEmbedSession("default", 10L, "beta", "CaseUser");
        assertFalse(access.resolve(root, config, platform, body("查询"), false).grant().defaultsUnavailable());
        assertFalse(access.resolve(root, config, other, body("查询"), false).grant().defaultsUnavailable());
        assertFalse(access.resolve(root, config, actor, body("查询全部"), false).grant().defaultsUnavailable());
        assertFalse(access.resolve(root, config.toBuilder().personalMemoryRead(false).build(),
                actor, body("查询"), false).grant().defaultsUnavailable());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failedLookupOnlySendsARestrictionAndBypassesCachedRoutes(boolean unavailable) {
        when(client.execute(any())).thenReturn(unavailable ? null : context(true, true));
        var input = body("查询");
        var turn = access.resolve(root, config, actor, input, false);
        var request = new SupervisorRequest(root, config, List.of(), input, null, null, null, actor, List.of(),
                turn.context(), List.of(), List.of(), null, null, null, turn.grant());
        var adapter = new AgentScopeSupervisorRuntimeAdapter(mock(RuntimeModelServiceClient.class), null,
                mock(RuntimeControlCatalogClient.class), mock(RuntimeWorkflowExecutionQuery.class),
                mock(RuntimeGraphSpecExecutor.class), mock(RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(), mock(SupervisorToolPolicyService.class),
                mock(SupervisorExecutionTraceService.class), mapper, null, null,
            new SupervisorMiddlewarePipeline(mapper, null),
            new SupervisorWorkspaceToolbox(mapper));
        adapter.setPersonalMemoryToolbox(new SupervisorPersonalMemoryToolbox(client, mapper));
        var trace = new SupervisorExecutionTraceService.TraceHandle("trace", "span", 1L, java.time.LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("alpha", "default", "alpha", "AGENTSCOPE"));
        var state = new SupervisorRunState(adapter, request, trace, List.of(), null, new SupervisorDeadline(30000));
        assertEquals(new InputDefaults(unavailable ? 2 : 1, "EMBED_SESSION", !unavailable, "a", "s", "t"),
                state.capabilityHost().inputDefaults());
        assertEquals(unavailable, state.personalMemory == null);
        assertNull(SupervisorTurnFinalizer.directFlowRouteKey(adapter, state));
    }

    @Test
    void untrustedMismatchOrResumeNeverReadsOrWrites() {
        var disabled = config.toBuilder().personalMemoryRead(false).personalMemoryWrite("OFF").build();
        assertFalse(access.resolve(root, disabled, actor, body("hi"), false).grant().read());
        for (var entry : List.of("AUTOMATION", "DEBUG", "EVAL", "API", "REPLAY", "HOSTED_APP", "MCP", "A2A")) {
            var input = body("请记住这个设定");
            input.put("entryType", entry);
            assertEquals(RuntimeMemoryAccess.Grant.NONE, access.resolve(root, config, actor, input, false).grant());
        }
        var input = body("查询");
        input.put("userInput", "请记住这个设定");
        assertFalse(access.resolve(root, config, actor, input, false).grant().write());
        input.remove("userInput");
        input.put("interactionId", "resume");
        assertFalse(access.resolve(root, config, actor, input, false).grant().write());
        var other = WorkflowExecutionIdentity.fromEmbedSession("default", 10L, "beta", "CaseUser");
        assertTrue(access.resolve(root, config, other, body("查询"), false).context().isEmpty());
        verifyNoInteractions(client);
    }

    @Test
    void skipReadPlannerAndTemporaryClearingApplyToActualDispatch() {
        when(client.execute(any())).thenReturn(context(true, true));
        var skip = body("查询");
        skip.put("skipMemory", true);
        assertEquals(RuntimeMemoryAccess.Grant.NONE, access.resolve(root, config, actor, skip, false).grant());
        assertEquals(RuntimeMemoryAccess.Grant.NONE,
                access.resolve(root, config, actor, body("本轮不要使用记忆，帮我查询"), false).grant());
        verifyNoInteractions(client);
        var clear = access.resolve(root, config, actor, body("查询全部，不用默认条件"), false);
        assertFalse(clear.grant().defaults());
        var planner = access.resolve(root, config, actor, body("查询"), true);
        assertTrue(planner.grant().defaults());
        assertFalse(planner.grant().write());
        assertTrue(planner.context().isEmpty());
        verify(client).execute(argThat(request -> "permissions".equals(request.scope())
                && request.userMessage() == null && !request.allowWrite()));
        var suppression = access.resolve(root, config, actor, body("以后不要记住我说的任何内容"), false);
        assertFalse(suppression.grant().write());
        assertTrue(suppression.receipt().isEmpty(), "A normal context response cannot confirm a settings change");
    }

    @ParameterizedTest
    @ValueSource(strings = {"这次别用", "本轮不读", "本轮不读记忆", "本次请别用，照常查询", "这次别用了。"})
    void temporaryOptOutSkipsRetrievalAndAllDefaults(String message) {
        for (boolean readOnlyPlanner : List.of(false, true)) {
            var turn = access.resolve(root, config, actor, body(message), readOnlyPlanner);
            assertEquals("SKIPPED", turn.status());
            assertEquals(RuntimeMemoryAccess.Grant.NONE, turn.grant());
            assertTrue(turn.context().isEmpty());
            assertTrue(turn.receipt().isEmpty());
        }
        verifyNoInteractions(client);
    }

    @ParameterizedTest
    @ValueSource(strings = {"查询本月数据", "翻译“请记住我的习惯”", "如果用户说请记住该怎么办", "他说明天请记住", "请不要保存记忆"})
    void modelAloneCannotAuthorizeMutation(String original) {
        var session = new SupervisorPersonalMemoryToolbox(client, mapper).open(root, RuntimeAgentMemoryPolicy.of(config),
                actor, "s", "trace", false, () -> null, null, new RuntimeMemoryAccess.Grant(true, true, true, original, "id"), null);
        var save = session.tools().stream().filter(t -> t.getName().endsWith("_save")).findFirst().orElseThrow();
        var result = save.callAsync(ToolCallParam.builder().input(Map.of("content", "改为默认", "userMessage", "请记住")).build()).block();
        assertTrue(SupervisorPromptSupport.toolOutputText(result).contains("MEMORY_EXPLICIT_REQUEST_REQUIRED"));
        assertTrue(session.actions().isEmpty());
        verifyNoInteractions(client);
    }

    @Test
    void writeOnlyExposesOnlyNewSaveAndPendingIsNotACommit() {
        when(client.execute(any())).thenReturn(context(true, true),
                new ToolResponse(true, "PENDING", null, "NOTE", "PROJECT", "Alpha", null, null,
                        "待本人确认", List.of(), false, null, null, null, null, null, "pending-1"));
        var writeOnly = config.toBuilder().personalMemoryRead(false).build();
        var turn = access.resolve(root, writeOnly, actor, body("请记住本周提前提交"), false);
        assertTrue(turn.context().isEmpty());
        var session = new SupervisorPersonalMemoryToolbox(client, mapper).open(root, RuntimeAgentMemoryPolicy.of(writeOnly),
                actor, "s", "trace", false, () -> null, null, turn.grant(), turn.context());
        assertEquals(List.of("reachai_memory_save"), session.tools().stream().map(AgentTool::getName).toList());
        var result = session.tools().get(0).callAsync(ToolCallParam.builder().input(
                Map.of("content", "本周提前提交", "requestId", "forged", "userMessage", "forged")).build()).block();
        assertTrue(SupervisorPromptSupport.toolOutputText(result).contains("PENDING"));
        assertEquals("pending-1", session.actions().get(0).get("pendingId"));
        verify(client).execute(argThat(req -> "SAVE".equals(req.operation()) && !req.allowRead()
                && "请记住本周提前提交".equals(req.userMessage()) && !"forged".equals(req.requestId())));
    }

    @Test
    void revisionsComeFromAttestedDataAndAnAmbiguousOutcomeStopsFurtherWrites() {
        when(client.execute(any())).thenReturn(context(true, true)).thenThrow(new IllegalStateException());
        var turn = access.resolve(root, config, actor, body("请修改我的默认展示偏好"), false);
        var session = new SupervisorPersonalMemoryToolbox(client, mapper).open(root, RuntimeAgentMemoryPolicy.of(config),
                actor, "s", "trace", false, () -> null, null, turn.grant(), turn.context());
        var update = session.tools().stream().filter(t -> t.getName().endsWith("_update")).findFirst().orElseThrow();
        for (int n = 0; n < 2; n++) {
            update.callAsync(ToolCallParam.builder().input(Map.of("memoryId", 5, "expectedRevision", "forged",
                    "content", "简洁")).build()).block();
        }
        verify(client, times(1)).execute(argThat(req -> "UPDATE".equals(req.operation()) && "9".equals(req.expectedRevision())));
        verify(client, times(2)).execute(any());
        assertEquals("UNKNOWN", session.actions().get(0).get("action"));
    }

    @ParameterizedTest
    @CsvSource({"true,false", "false,true", "true,true"})
    void specialistsCanOnlyNarrowAccessAndNeverOwnWrites(boolean rootRead, boolean specialistRead) {
        var directory = mock(RuntimeAgentIdentityQuery.class);
        var resolver = mock(RuntimeAgentExecutionContextResolver.class);
        var handoff = new SupervisorAgentHandoffService(directory, resolver, mapper);
        var specialist = new RuntimeAgentExecutionView("detail", 10L, "alpha", "detail_bot", "Detail", "Detail",
                "PROJECT", null, true, 2L, null, null, "STUDIO");
        var childConfig = config.toBuilder().id(2L).agentId("detail").personalMemoryRead(specialistRead).configJson("{}").build();
        var target = new RuntimeAgentExecutionContext(specialist, childConfig, List.of(), List.of(), List.of(), List.of(), null);
        when(directory.findSameProjectTarget("alpha", 10L, "detail")).thenReturn(Optional.of(target.agentView()));
        when(resolver.resolve("detail")).thenReturn(Optional.of(target));
        var captured = new AtomicReference<SupervisorRequest>();
        var adapter = new AgentScopeSupervisorRuntimeAdapter(mock(RuntimeModelServiceClient.class), null,
                mock(RuntimeControlCatalogClient.class), mock(RuntimeWorkflowExecutionQuery.class),
                mock(RuntimeGraphSpecExecutor.class), mock(RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(), mock(SupervisorToolPolicyService.class),
                mock(SupervisorExecutionTraceService.class), mapper, null, null,
            new SupervisorMiddlewarePipeline(mapper, null),
            new SupervisorWorkspaceToolbox(mapper)) {
            @Override public SupervisorResult execute(SupervisorRequest child) {
                captured.set(child);
                return new SupervisorResult(true, "SUPERVISOR_COMPLETED", "done", "trace-child", List.of(),
                        Map.of("personalMemoryActions", List.of(Map.of("action", "APPLIED", "appliedDefaults", List.of("显示方式")))), null);
            }
        };
        adapter.setAgentHandoffService(handoff);
        adapter.setPersonalMemoryToolbox(new SupervisorPersonalMemoryToolbox(client, mapper));
        when(client.execute(any())).thenReturn(context(true, true));
        var input = body("查询");
        input.put("history", "PRIVATE_HISTORY");
        input.put("summary", "PRIVATE_SUMMARY");
        var rootConfig = config.toBuilder().personalMemoryRead(rootRead).build();
        var turn = access.resolve(root, rootConfig, actor, input, false);
        var request = new SupervisorRequest(root, rootConfig, List.of(), input, null, null, null, actor, List.of(),
                turn.context(), List.of(), List.of(), null, null, null, turn.grant());
        var trace = new SupervisorExecutionTraceService.TraceHandle("trace", "span", 1L, java.time.LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("alpha", "default", "alpha", "AGENTSCOPE"));
        var state = new SupervisorRunState(adapter, request, trace, List.of(), null, new SupervisorDeadline(30000));
        var h = state.handoffTargets.get(0);
        state.recordPlan(Map.of("summary", "detail", "steps", List.of(h.toolName()), "workflowToolNames", List.of(h.toolName())));
        var result = handoff.buildHandoffTool(state, h).callAsync(ToolCallParam.builder()
                .input(Map.of("task", rootRead ? "task PREF_PRIVATE" : "task", "contextSummary", "PREF_PRIVATE")).build()).block();
        assertNotNull(captured.get(), SupervisorPromptSupport.toolOutputText(result));
        var child = captured.get();
        var childState = new SupervisorRunState(adapter, child, trace, List.of(), null, new SupervisorDeadline(30000));
        String prompt = SupervisorPromptSupport.systemPrompt(mapper, child, childState, "Detail", Set.of());
        boolean permitted = rootRead && specialistRead;
        assertEquals(permitted, prompt.contains("PREF_PRIVATE"));
        assertEquals(!permitted, prompt.contains("cannot access them this turn"));
        assertFalse(child.input().toString().contains("PRIVATE_"));
        assertEquals(permitted, child.input().toString().contains("PREF_PRIVATE"));
        assertEquals(permitted, childState.personalMemory != null);
        if (permitted) {
            assertEquals(List.of("reachai_memory_search"), childState.personalMemory.tools().stream().map(AgentTool::getName).toList());
        }
        assertFalse(child.memoryGrant().write());
        assertEquals(permitted, child.memoryGrant().forChild(config, actor).read());
        assertEquals(permitted ? 1 : 0, state.appliedDefaults.size());
    }
}

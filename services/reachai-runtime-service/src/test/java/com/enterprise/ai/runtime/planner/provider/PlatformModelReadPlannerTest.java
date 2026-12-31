package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.decision.DecisionEngines;
import com.enterprise.ai.runtime.planner.DecisionProvider;
import com.enterprise.ai.runtime.decision.DecisionSettings;

import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelUsage;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PlatformModelReadPlannerTest {
    private static final ReadPlanner.Context CONTEXT = new ReadPlanner.Context("trace-7", "room-demo", "model-pinned");
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final RuntimeAgentExecutionCancellation NOOP = RuntimeAgentExecutionCancellation.NOOP;
    private static final String DECISION = "{\"action\":\"search\",\"arguments\":\"{}\",\"answer\":\"\"}";
    private final RuntimeModelServiceClient gateway = mock(RuntimeModelServiceClient.class);
    private final RuntimeModelUsageRecorder usage = mock(RuntimeModelUsageRecorder.class);
    private final PlatformModelReadPlanner provider = new PlatformModelReadPlanner(gateway, usage);

    @AfterEach void close() { provider.shutdown(); }

    private ReadPlanner.Session session() { return provider.create(Map.of()).open(CONTEXT); }

    @Test void internalNodeDecisionUsesOnlyPublishedModelAndNeverBecomesASelectableProfile() {
        var engines = new DecisionEngines(java.util.List.of(provider), new DecisionSettings(Map.of()),
                new PlannerSettings(Map.of()));
        assertTrue(engines.choices("room-demo", "assistant").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> engines.require("@platform", "room-demo", "assistant"));
        var result = response(new ModelUsage(15, 9, 24));
        result.getData().setContent("{\"action\":\"FOLLOW\",\"arguments\":{},\"answer\":\"\"}");
        when(gateway.chat(any())).thenReturn(result);
        try (var node = engines.openPlatform("room-demo", "assistant", "model-pinned", "trace-7")) {
            var next = node.decide(Map.of("model", "spoof"), java.util.List.of("FOLLOW"), TIMEOUT, NOOP);
            assertEquals("FOLLOW", next.action());
            assertEquals(15L, node.usage().get("inputTokens"));
        }
        var sent = ArgumentCaptor.forClass(ModelChatRequest.class);
        verify(gateway).chat(sent.capture());
        assertEquals("model-pinned", sent.getValue().getModelInstanceId());
        assertEquals("room-demo", sent.getValue().getProjectCode());
        assertEquals(DecisionProvider.INSTRUCTIONS, sent.getValue().getMessages().get(0).getContent());
        assertNull(sent.getValue().getTools());
        verify(usage).record("trace-7", "AGENT", "model-pinned", 15, 9);
    }

    private ModelChatResult response(ModelUsage tokens) {
        return new ModelChatResult(200, "ok", new ModelChatData(DECISION, "provider-name", "provider",
                tokens, "private reasoning", null, "stop"));
    }

    @Test
    void onlyThePublishedModelAndProjectAreUsedAndEachDecisionIsMetered() {
        when(gateway.chat(any())).thenReturn(response(new ModelUsage(15, 9, 24)));
        assertEquals("platform-model", provider.type());
        assertEquals("PLATFORM_MODEL", provider.engine());
        String prompt = "{\"modelInstanceId\":\"spoofed\",\"projectCode\":\"other\",\"callSource\":\"WORKFLOW\"}";
        try (var session = session()) {
            assertFalse(session.incremental());
            assertEquals(0, session.processStarts());
            for (int i = 0; i < 2; i++) {
                assertEquals(new ReadPlanner.Reply(DECISION, 15, 9), session.decide(prompt, TIMEOUT, NOOP));
            }
        }
        var sent = ArgumentCaptor.forClass(ModelChatRequest.class);
        verify(gateway, times(2)).chat(sent.capture());
        for (var request : sent.getAllValues()) {
            assertEquals("model-pinned", request.getModelInstanceId());
            assertEquals("room-demo", request.getProjectCode());
            assertEquals("AGENT", request.getCallSource());
            assertEquals("system", request.getMessages().get(0).getRole());
            assertEquals("user", request.getMessages().get(1).getRole());
            assertEquals(prompt, request.getMessages().get(1).getContent());
            assertNull(request.getTools());
            assertNull(request.getToolChoice());
            assertEquals(Map.of("type", "json_object"), request.getOptions().get("response_format"));
        }
        verify(usage, times(2)).record("trace-7", "AGENT", "model-pinned", 15, 9);
    }

    @Test
    void rejectsOverridesMissingPinsAndUnmeteredProjectsBeforeDispatch() {
        for (String key : new String[]{"modelInstanceId", "model", "baseUrl", "temperature", "apiKey"}) {
            assertThrows(IllegalArgumentException.class, () -> provider.create(Map.of(key, "untrusted")));
        }
        var planner = provider.create(Map.of());
        assertThrows(IllegalArgumentException.class, () -> planner.open(new ReadPlanner.Context("t", "demo", "")));
        assertThrows(IllegalArgumentException.class, () -> planner.open(new ReadPlanner.Context("t", "bad/project", "model")));
        assertThrows(IllegalArgumentException.class, () -> planner.open(new ReadPlanner.Context("", "demo", "model")));
        assertThrows(IllegalArgumentException.class, () -> session().decide(" ", TIMEOUT, NOOP));
        assertThrows(IllegalStateException.class, () -> session().decide("test", Duration.ZERO, NOOP));
        var cancelled = new RuntimeAgentExecutionCancellation();
        cancelled.cancel();
        assertThrows(RuntimeAgentExecutionCancellation.CancellationSignal.class,
                () -> session().decide("test", TIMEOUT, cancelled));
        verifyNoInteractions(gateway, usage);
    }

    @Test
    void deniedCallsFailuresAndMissingUsageFailClosedWithoutLeakingDetailsOrRetrying() {
        when(gateway.chat(any())).thenReturn(new ModelChatResult(403, "private rejection", null))
                .thenThrow(new IllegalStateException("private gateway diagnostics"))
                .thenReturn(response(null), response(new ModelUsage(0, 0, 0)), response(new ModelUsage(10, 0, 10)));
        for (int i = 0; i < 5; i++) {
            var failure = assertThrows(IllegalStateException.class, () -> session().decide("test", TIMEOUT, NOOP));
            assertEquals("PLATFORM_MODEL_FAILED", failure.getMessage());
            assertNull(failure.getCause());
        }
        verify(gateway, times(5)).chat(any());
        verifyNoInteractions(usage);
    }

    @Test
    void unusableModelOutputIsStillBilledButNeverDispatched() {
        var truncated = response(new ModelUsage(10, 5, 15));
        truncated.getData().setFinishReason("length");
        var toolCall = response(new ModelUsage(10, 5, 15));
        toolCall.getData().setToolCalls(JsonNodeFactory.instance.arrayNode().add("untrusted"));
        when(gateway.chat(any())).thenReturn(truncated, toolCall);
        for (var issue : java.util.List.of(ReadPlanner.Issue.OUTPUT_LIMIT, ReadPlanner.Issue.FORBIDDEN_EVENT)) {
            var rejected = assertThrows(ReadPlanner.RejectedResponse.class, () -> session().decide("test", TIMEOUT, NOOP));
            assertEquals(issue, rejected.issue());
            assertEquals(5, rejected.receipt().outputTokens());
            assertNull(rejected.receipt().message());
        }
        verify(usage, times(2)).record("trace-7", "AGENT", "model-pinned", 10, 5);
    }

    @Test
    void blockedGatewayCannotHoldTheTurnPastItsDeadline() {
        var release = new CountDownLatch(1);
        when(gateway.chat(any())).thenAnswer(call -> {
            release.await(5, TimeUnit.SECONDS);
            return response(new ModelUsage(10, 5, 15));
        });
        try {
            var error = assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                    assertThrows(IllegalStateException.class,
                            () -> session().decide("test", Duration.ofMillis(100), NOOP)));
            assertEquals("PLATFORM_MODEL_TIMEOUT", error.getMessage());
        } finally {
            release.countDown();
        }
    }

    @Test
    void cancelledTurnsReleaseTheCallerButBlockedTransportsStillCountAgainstTheLimit() throws Exception {
        var entered = new CountDownLatch(4);
        var release = new CountDownLatch(1);
        when(gateway.chat(any())).thenAnswer(call -> {
            entered.countDown();
            while (release.getCount() != 0) {
                try { release.await(); } catch (InterruptedException ignored) { /* transport ignores cancellation */ }
            }
            return response(new ModelUsage(10, 5, 15));
        });
        var callers = Executors.newFixedThreadPool(4);
        var cancelled = new RuntimeAgentExecutionCancellation();
        var turns = new ArrayList<Future<?>>();
        try {
            for (int i = 0; i < 4; i++) {
                turns.add(callers.submit(() -> assertThrows(RuntimeAgentExecutionCancellation.CancellationSignal.class,
                        () -> session().decide("test", TIMEOUT, cancelled))));
            }
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            cancelled.cancel();
            for (var turn : turns) turn.get(2, TimeUnit.SECONDS);
            var failure = assertThrows(IllegalStateException.class, () -> session().decide("test", TIMEOUT, NOOP));
            assertEquals("PLATFORM_MODEL_BUSY", failure.getMessage());
            verify(gateway, times(4)).chat(any());
        } finally {
            release.countDown();
            callers.shutdownNow();
        }
        verify(usage, timeout(2000).times(4)).record("trace-7", "AGENT", "model-pinned", 10, 5);
    }
}

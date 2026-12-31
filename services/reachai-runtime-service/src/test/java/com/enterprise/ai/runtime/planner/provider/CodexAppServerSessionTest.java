package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.ReadPlanner;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class CodexAppServerSessionTest {
    private static final String INIT = """
            {"id":1,"result":{}}
            {"method":"remoteControl/status/changed","params":{}}
            {"id":2,"result":{"thread":{"id":"th","ephemeral":true,"turns":[]},"model":"test-model","modelProvider":"openai","isolatedDynamicTools":true,"instructionSources":[],"runtimeWorkspaceRoots":[],"approvalPolicy":"never","sandbox":{"type":"readOnly","networkAccess":false}}}
            {"method":"thread/started","params":{"thread":{"id":"th"}}}
            """;
    private static final String MESSAGE = """
            {"method":"item/completed","params":{"threadId":"th","turnId":"tn","item":{"type":"agentMessage","phase":"final_answer","text":"{\\"action\\":\\"choose\\",\\"arguments\\":\\"{}\\",\\"answer\\":\\"已准备\\"}"}}}
            """;
    private static final String STEP = """
            {"id":3,"result":{"turn":{"id":"tn"}}}
            {"method":"turn/started","params":{"threadId":"th","turn":{"id":"tn"}}}
            {"method":"item/started","params":{"threadId":"th","turnId":"tn","item":{"type":"userMessage"}}}
            {"method":"item/completed","params":{"threadId":"th","turnId":"tn","item":{"type":"reasoning","text":"internal"}}}
            {"method":"item/completed","params":{"threadId":"th","turnId":"tn","item":{"type":"agentMessage","phase":"commentary","text":"partial"}}}
            """ + MESSAGE + """
            {"method":"thread/tokenUsage/updated","params":{"threadId":"th","turnId":"tn","tokenUsage":{"total":{"inputTokens":4000},"last":{"inputTokens":51,"outputTokens":12,"cachedInputTokens":40}}}}
            {"method":"turn/completed","params":{"threadId":"th","turn":{"id":"tn","status":"completed","error":null}}}
            """;
    private static final Duration BUDGET = Duration.ofSeconds(5);
    private static final RuntimeAgentExecutionCancellation NONE = RuntimeAgentExecutionCancellation.NOOP;
    private final ObjectMapper mapper = new ObjectMapper();
    @TempDir Path home;
    private ProcessBuilder launch;
    private Child child;

    private CodexAppServerSession open(String replies) {
        child = new Child(replies);
        return new CodexAppServerSession(mapper, home.resolve("fake-cli"), home, "test-model", true, command -> {
            launch = command;
            return child;
        });
    }

    @Test void oneProcessOneThreadMultipleStrictDecisionsAndPerTurnUsage() throws Exception {
        String second = STEP.replace("\"id\":3", "\"id\":4").replace("\"tn\"", "\"tn2\"")
                .replace("51", "96").replace(":40}", ":86}");
        try (var session = open(INIT + STEP + second)) {
            assertTrue(session.incremental());
            assertEquals(0, session.processStarts());
            assertEquals(new ReadPlanner.Reply("{\"action\":\"choose\",\"arguments\":\"{}\",\"answer\":\"已准备\"}", 51, 12, 40),
                    session.decide("需求", BUDGET, NONE));
            var reply = session.decide("下一步", BUDGET, NONE);
            assertEquals(96, reply.inputTokens());
            assertEquals(86, reply.cachedInputTokens());
            assertEquals(1, session.processStarts());
            assertFalse(child.destroyed);
            assertEquals(List.of("app-server", "--stdio", "--strict-config"), launch.command().subList(1, 4));
            assertEquals(home.toString(), launch.environment().get("CODEX_HOME"));
            assertEquals(launch.directory().toString(), launch.environment().get("USERPROFILE"));
            assertNull(launch.environment().get("PATH"));
            for (String feature : List.of("shell_tool","unified_exec","multi_agent","multi_agent_v2","memories","hooks","apps","plugins"))
                assertEquals("--disable", launch.command().get(launch.command().indexOf(feature) - 1));
            assertTrue(launch.command().containsAll(List.of("web_search=\"disabled\"", "mcp_servers={}")));
            var lines = child.sent().lines().toList();
            assertEquals(5, lines.size());
            assertTrue(mapper.readTree(lines.get(0)).at("/params/capabilities/experimentalApi").booleanValue());
            JsonNode setup = mapper.readTree(lines.get(2)).path("params");
            assertTrue(setup.path("isolatedDynamicTools").booleanValue());
            assertTrue(setup.path("ephemeral").booleanValue());
            assertTrue(setup.path("dynamicTools").isEmpty());
            assertTrue(setup.path("environments").isEmpty());
            for (int i : List.of(3, 4)) {
                var turn = mapper.readTree(lines.get(i));
                assertEquals("turn/start", turn.path("method").textValue());
                assertEquals("th", turn.at("/params/threadId").textValue());
                assertEquals("never", turn.at("/params/approvalPolicy").textValue());
                assertEquals(i == 3 ? "需求" : "下一步", turn.at("/params/input/0/text").textValue());
                assertEquals(mapper.readTree(CodexCliProcess.SCHEMA), turn.at("/params/outputSchema"));
            }
        }
        assertTrue(child.destroyed);
        assertFalse(launch.directory().exists());
        assertTrue(Files.isDirectory(home));
    }

    @Test void identicalUsageCanRepeatButConflictingSnapshotsCannotBeBilledAsOneDecision() {
        String event = STEP.lines().filter(line -> line.contains("tokenUsage")).findFirst().orElseThrow();
        try (var session = open(INIT + STEP.replace(event, event + "\n" + event))) {
            assertEquals(51L, session.decide("ok", BUDGET, NONE).inputTokens());
        }
        rejects(INIT + STEP.replace(event, event + "\n" + event.replace("4000", "4051")));
    }

    @Test void requiresExplicitServerAttestationBeforeSendingAnyUserData() {
        for (String unsafe : List.of(INIT.replace("isolatedDynamicTools", "ignored"),
                INIT.replace("true", "false"), INIT.replace("never", "on-request"),
                INIT.replace("readOnly", "externalSandbox"), INIT.replace("false", "true"),
                INIT.replace("openai", "local"), INIT.replace("test-model", "other"),
                INIT.replace("instructionSources\":[]", "instructionSources\":[\"unsafe\"]"),
                INIT.replace("runtimeWorkspaceRoots\":[]", "runtimeWorkspaceRoots\":[\"unsafe\"]"))) {
            rejects(unsafe + STEP);
            assertFalse(child.sent().contains("sensitive"));
            assertFalse(child.sent().contains("turn/start"));
        }
    }

    @Test void refusesServerRequestsToolsUnrelatedEventsAndAmbiguousOutput() {
        for (String bad : List.of(STEP.replace(MESSAGE, MESSAGE + MESSAGE),
                STEP.replace(MESSAGE, ""), STEP.replace("\"turnId\":\"tn\"", "\"turnId\":\"different\""),
                STEP.replace("\"threadId\":\"th\"", "\"threadId\":\"other\""),
                STEP.replace("cachedInputTokens\":40", "cachedInputTokens\":98"),
                STEP.replace("last", "absent"), STEP.replace("status\":\"completed", "status\":\"failed"),
                STEP.replace("reasoning", "mcpToolCall"), STEP.replace("reasoning", "commandExecution"),
                STEP.replace("reasoning", "dynamicToolCall"), STEP.replace("reasoning", "fileChange"),
                STEP.replace("reasoning", "webSearch"), STEP.replace("answer", "notANumber"),
                STEP.replace(MESSAGE, "{\"id\":88,\"method\":\"tool/call\"}\n" + MESSAGE),
                STEP.replace(MESSAGE, "{\"method\":\"hook/started\"}\n" + MESSAGE),
                "x".repeat(524290), "bad json\n")) {
            rejects(INIT + bad);
        }
    }

    @Test void reportsOnlyVerifiedUsageAndCategorizesIncompleteTurns() {
        var receipt = STEP.lines().filter(s -> s.contains("tokenUsage")).findFirst().orElseThrow();
        var withReasoning = STEP.replace("\"cachedInputTokens\":40", "\"reasoningOutputTokens\":6");
        try (var session = open(INIT + withReasoning)) {
            var reply = session.decide("ok", BUDGET, NONE);
            assertEquals(6L, reply.reasoningTokens());
            assertFalse(reply.cacheReported());
        }
        classify(STEP.replace(receipt + "\n", ""), ReadPlanner.Issue.USAGE_MISSING);
        classify(STEP.replace("cachedInputTokens\":40", "cachedInputTokens\":400"), ReadPlanner.Issue.USAGE_CONFLICT);
        classify(STEP.replace("reasoning", "commandExecution"), ReadPlanner.Issue.FORBIDDEN_EVENT);
        classify(STEP.replace(MESSAGE, ""), ReadPlanner.Issue.DECISION);
        classify("{\"id\":3", ReadPlanner.Issue.FRAME);
    }

    @Test void onlyMatchedTransientNotificationBeforeFinalDataAllowsRecovery() {
        String error = """
                {"method":"error","params":{"threadId":"th","turnId":"tn","willRetry":false,"error":{"message":"private","codexErrorInfo":{"responseStreamDisconnected":{"httpStatusCode":503}}}}}
                """;
        var step = STEP.replace(MESSAGE, error + MESSAGE);
        try (var session = open(INIT + step)) {
            assertThrows(ReadPlanner.InterruptedTransport.class, () -> session.decide("ok", BUDGET, NONE));
            assertTrue(child.destroyed);
        }
        try (var session = open(INIT + step.replace("Retry\":false","Retry\":true"))) {
            assertEquals(12, session.decide("ok", BUDGET, NONE).outputTokens());
            assertEquals(1, session.processStarts());
        }
        classify(step.replace("503","403"), ReadPlanner.Issue.PROVIDER);
        classify(step.replace("responseStreamDisconnected","other"), ReadPlanner.Issue.PROVIDER);
        classify(step.replace(error, error.replace("\"tn\"","\"wrong\"")), ReadPlanner.Issue.TURN_MISMATCH);
        classify(STEP.replace(MESSAGE, MESSAGE + error), ReadPlanner.Issue.PROVIDER);
        String retry = error.replace("Retry\":false", "Retry\":true");
        try (var session = open(INIT + STEP.replace(MESSAGE, retry.repeat(4) + MESSAGE))) {
            assertEquals(12, session.decide("ok", BUDGET, NONE).outputTokens());
            assertEquals(1, session.processStarts());
            assertEquals(1, child.sent().lines().filter(line -> line.contains("turn/start")).count());
        }
        classify(STEP.replace(MESSAGE, retry.repeat(5) + MESSAGE), ReadPlanner.Issue.PROVIDER);
        classify(STEP.replace(MESSAGE, retry + error + MESSAGE), ReadPlanner.Issue.PROVIDER);
        classify(STEP.replace(MESSAGE, retry + retry.replace("503", "403") + MESSAGE), ReadPlanner.Issue.PROVIDER);
        classify(STEP.replace(MESSAGE, retry + retry.replace("\"tn\"", "\"other\"") + MESSAGE), ReadPlanner.Issue.TURN_MISMATCH);
        classify(STEP.substring(0, STEP.indexOf(MESSAGE)) + retry, ReadPlanner.Issue.FRAME);
        String usage = STEP.lines().filter(line -> line.contains("tokenUsage")).findFirst().orElseThrow();
        classify(STEP.replace(MESSAGE, usage + "\n" + retry + MESSAGE), ReadPlanner.Issue.PROVIDER);
    }

    @Test void acceptsEarlyTurnStartOnlyAfterMatchingRpcReplyAndThread() {
        var lines = STEP.lines().toList();
        String ack = lines.get(0) + "\n";
        String started = lines.get(1) + "\n";
        String early = STEP.replace(ack + started, started + ack);
        try (var session = open(INIT + early)) {
            assertEquals(51, session.decide("ok", BUDGET, NONE).inputTokens());
            assertEquals(4, child.sent().lines().count());
        }
        classify(early.replace(ack, ack.replace("tn", "wrong")), ReadPlanner.Issue.TURN_MISMATCH);
        classify(early.replace(started, started.replace("\"th\"", "\"wrong\"")), ReadPlanner.Issue.THREAD_MISMATCH);
        classify(early.replace(ack, MESSAGE + ack), ReadPlanner.Issue.TURN_ORDER);
        classify(early.replace(ack, started + ack), ReadPlanner.Issue.TURN_ORDER);
        classify("bad json\n", ReadPlanner.Issue.FRAME_JSON);
    }

    @Test void onlyAcceptsOrderedUserInputMetadataBoundToAnAnnouncedAndAcknowledgedTurn() {
        var lines = STEP.lines().toList();
        String ack = lines.get(0) + "\n";
        String start = lines.get(1) + "\n";
        String input = lines.get(2) + "\n";
        String begin = input.replace("\"userMessage\"", "\"userMessage\",\"id\":\"in\"");
        String end = begin.replace("item/started", "item/completed");
        String early = STEP.replace(ack + start + input, start + begin + end + ack);
        for (String ordered : List.of(early, early.replace(end + ack, ack + end))) {
            try (var session = open(INIT + ordered)) {
                assertEquals(51, session.decide("ok", BUDGET, NONE).inputTokens());
                assertEquals(4, child.sent().lines().count());
            }
        }
        classify(early.replace(start + begin, begin + start), ReadPlanner.Issue.TURN_ORDER);
        classify(early.replace(begin, begin + begin), ReadPlanner.Issue.TURN_ORDER);
        classify(early.replace(end, end.replace("\"in\"", "\"other\"")), ReadPlanner.Issue.TURN_ORDER);
        classify(early.replace(begin, begin.replace("\"th\"", "\"other\"")), ReadPlanner.Issue.THREAD_MISMATCH);
        classify(early.replace(end, end.replace("\"tn\"", "\"other\"")), ReadPlanner.Issue.TURN_MISMATCH);
        classify(early.replace(ack, ack.replace("\"tn\"", "\"other\"")), ReadPlanner.Issue.TURN_MISMATCH);
        classify(early.replace("userMessage", "commandExecution"), ReadPlanner.Issue.FORBIDDEN_EVENT);
        classify(early.replace(ack, ack.replace("\"tn\"", "\"tn\",\"items\":[{\"type\":\"mcpToolCall\"}]")), ReadPlanner.Issue.FORBIDDEN_EVENT);
    }

    private void classify(String step, ReadPlanner.Issue expected) {
        try (var session = open(INIT + step)) {
            var failure = assertThrows(ReadPlanner.RejectedResponse.class, () -> session.decide("ok", BUDGET, NONE));
            assertEquals(expected, failure.issue());
            assertEquals("CODEX_CLI_FAILED", failure.getMessage());
            assertNull(failure.getCause());
            assertTrue(child.destroyed);
        }
    }

    private void rejects(String replies) {
        try (var session = open(replies)) {
            var error = assertThrows(IllegalStateException.class, () -> session.decide("sensitive", BUDGET, NONE));
            assertEquals("CODEX_CLI_FAILED", error.getMessage());
            assertNull(error.getCause());
            assertTrue(child.destroyed);
            assertThrows(IllegalStateException.class, () -> session.decide("retry", BUDGET, NONE));
            assertEquals(1, session.processStarts());
        }
    }

    @Test void cancellationAndFailureEndTheWholePhase() {
        try (var session = open(INIT + STEP)) {
            session.decide("first", BUDGET, NONE);
            var cancellation = new RuntimeAgentExecutionCancellation();
            cancellation.cancel();
            assertThrows(RuntimeAgentExecutionCancellation.CancellationSignal.class,
                    () -> session.decide("second", BUDGET, cancellation));
            assertFalse(child.sent().contains("second"));
            assertTrue(child.destroyed);
        }
        try (var session = open(INIT + STEP)) {
            session.decide("first", BUDGET, NONE);
            assertThrows(IllegalStateException.class, () -> session.decide("second", Duration.ZERO, NONE));
            assertTrue(child.destroyed);
        }
    }

    private static final class Child extends Process {
        final ByteArrayOutputStream stdin = new ByteArrayOutputStream();
        final InputStream stdout;
        boolean destroyed;
        Child(String replies) { stdout = new ByteArrayInputStream(replies.getBytes(StandardCharsets.UTF_8)); }
        String sent() { return stdin.toString(StandardCharsets.UTF_8); }
        @Override public OutputStream getOutputStream() { return stdin; }
        @Override public InputStream getInputStream() { return stdout; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return 0; }
        @Override public int exitValue() { return 0; }
        @Override public void destroy() { destroyed = true; }
        @Override public boolean isAlive() { return !destroyed; }
        @Override public Stream<ProcessHandle> descendants() { return Stream.empty(); }
    }
}

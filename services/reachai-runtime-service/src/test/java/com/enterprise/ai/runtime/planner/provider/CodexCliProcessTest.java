package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.ReadPlanner;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class CodexCliProcessTest {
    private static final String START = """
            {"type":"thread.started","thread_id":"ignored"}
            {"type":"turn.started"}
            """;
    private static final String MESSAGE = """
            {"type":"item.completed","item":{"type":"agent_message","text":"{\\"action\\":\\"final\\",\\"arguments\\":\\"{}\\",\\"answer\\":\\"已完成\\"}"}}
            """;
    private static final String END = """
            {"type":"turn.completed","usage":{"input_tokens":302,"cached_input_tokens":10,"output_tokens":32}}
            """;
    private static final String RECONNECT = """
            {"type":"error","message":"Reconnecting... 2/5 (stream disconnected before completion: reset (os error 10054))"}
            """;
    private static final String FALLBACK = """
            {"type":"item.completed","item":{"id":"item_0","type":"error","message":"Falling back from WebSockets to HTTPS transport. stream disconnected before completion: reset (os error 10054)","severity":"warning"}}
            """;

    @TempDir Path directory;
    private Path binary;
    private CodexCliProcess planner;

    @BeforeEach void setup() throws IOException {
        // Only the header is used for validation. No OS process or credentials are used by these tests.
        boolean windows = File.separatorChar == '\\';
        binary = Files.write(directory.resolve(windows ? "codex.exe" : "codex"),
                windows ? new byte[]{'M', 'Z'} : new byte[]{0x7f, 'E', 'L', 'F'});
        if (!windows) assertTrue(binary.toFile().setExecutable(true));
        planner = new CodexCliProcess(new ObjectMapper(), binary, directory, "test-model");
    }

    @Test void usesNativeExecutableAndMinimalEnvironment() {
        Path work = directory.resolve("temporary case");
        var builder = planner.command(work);
        var args = builder.command();
        assertEquals(binary.toString(), args.get(0));
        assertEquals("-", args.get(args.size() - 1));
        assertEquals(work.toFile(), builder.directory());
        assertTrue(args.containsAll(List.of("--json", "--ephemeral", "--ignore-user-config", "--no-subagents",
                "web_search=\"disabled\"", "--ignore-rules", "--output-schema", "decision.json", "approval_policy=\"never\"")));
        assertEquals("read-only", args.get(args.indexOf("--sandbox") + 1));
        for (var feature : List.of("apps", "plugins", "hooks", "shell_tool", "unified_exec", "multi_agent", "memories")) {
            assertEquals("--disable", args.get(args.indexOf(feature) - 1));
        }
        assertEquals(ProcessBuilder.Redirect.DISCARD, builder.redirectError());
        assertEquals(directory.toString(), builder.environment().get("CODEX_HOME"));
        assertEquals(work.toString(), builder.environment().get("HOME"));
        assertTrue(Set.of("SystemRoot", "TEMP", "TMP", "TMPDIR", "HOME", "USERPROFILE", "CODEX_HOME")
                .containsAll(builder.environment().keySet()));
    }

    @Test void rejectsScriptRelativePathOrOptionInjection() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> new CodexCliProcess(new ObjectMapper(), binary,
                directory, "--dangerously-bypass-approvals-and-sandbox"));
        assertThrows(IllegalArgumentException.class, () -> new CodexCliProcess(new ObjectMapper(), binary, Path.of("."), ""));
        Files.writeString(binary, "#!/bin/sh");
        assertThrows(IllegalArgumentException.class, () -> new CodexCliProcess(new ObjectMapper(), binary, directory, null));
    }

    @Test void readsExactlyOneCompletedMessageAndUsageAndWritesOnlyToStdin() throws Exception {
        var child = new Child(START + """
                {"type":"item.completed","item":{"type":"reasoning","text":"internal"}}
                """ + MESSAGE + END.stripTrailing(), 0);
        String prompt = "按月份显示数量";
        var result = planner.await(child, prompt.getBytes(StandardCharsets.UTF_8),
                System.nanoTime() + TimeUnit.SECONDS.toNanos(5), RuntimeAgentExecutionCancellation.NOOP);
        assertEquals(prompt, child.stdin.toString(StandardCharsets.UTF_8));
        assertEquals(new ReadPlanner.Reply("""
                {"action":"final","arguments":"{}","answer":"已完成"}""", 302, 32, 10), result);
    }

    @Test void cliCanRecoverWithinOneTurnWithoutReplayingTheDecision() throws IOException {
        var clean = planner.readEvents(stream(START + MESSAGE + END));
        var retries = RECONNECT + RECONNECT.replace("2/5", "3/5")
                + RECONNECT.replace("2/5", "4/5") + RECONNECT.replace("2/5", "5/5");
        assertEquals(clean, planner.readEvents(stream(START + retries + FALLBACK + MESSAGE + END)));
        assertEquals(clean, planner.readEvents(stream(START + RECONNECT + MESSAGE + END)));
    }

    @Test void transportNoticesNeverReplaceACompleteDecisionOrHideOtherErrors() {
        for (String bad : List.of(
                RECONNECT + START + MESSAGE + END, START + RECONNECT + FALLBACK + END,
                START + MESSAGE + RECONNECT + END, START + MESSAGE + FALLBACK + END,
                START + RECONNECT + RECONNECT + MESSAGE + END,
                START + RECONNECT.replace("2/5", "6/5") + MESSAGE + END,
                START + RECONNECT.replace("stream disconnected before completion", "quota exceeded") + MESSAGE + END,
                START + FALLBACK.replace("warning", "error") + MESSAGE + END,
                START + FALLBACK.replace("HTTPS", "HTTP") + MESSAGE + END,
                START + FALLBACK + FALLBACK + MESSAGE + END,
                START + RECONNECT + "{\"type\":\"turn.failed\"}\n" + MESSAGE + END)) {
            assertThrows(IOException.class, () -> planner.readEvents(stream(bad)));
        }
    }

    @Test void rejectsToolEventsAmbiguousMessagesAndOversizedOrInvalidRecordsWithoutEchoingThem() {
        for (String bad : List.of(
                START + "{\"type\":\"item.started\",\"item\":{\"type\":\"command_execution\"}}\n" + MESSAGE + END,
                START + "{\"type\":\"item.completed\",\"item\":{\"type\":\"mcp_tool_call\"}}\n" + MESSAGE + END,
                START + "{\"type\":\"error\",\"message\":\"sensitive\"}\n" + MESSAGE + END,
                START + MESSAGE + MESSAGE + END, START + END, START + MESSAGE, START + MESSAGE + END + END,
                START + MESSAGE + END.replace("302", "-1"), START + MESSAGE + END.replace("302", "\"302\""),
                START + MESSAGE.replace("\"type\":", "\"type\":\"unexpected\",\"type\":") + END,
                START + MESSAGE.replace("}\n", "} {}\n") + END, "sensitive", " ".repeat(262145))) {
            var error = assertThrows(IOException.class, () -> planner.readEvents(stream(bad)));
            assertEquals("CODEX_CLI_INVALID_REPLY", error.getMessage());
        }
    }

    @Test void rejectsNonZeroExitEvenAfterCompleteTurn() {
        var failed = new Child(START + MESSAGE + END, 1);
        assertThrows(ExecutionException.class, () -> planner.await(failed, new byte[0],
                System.nanoTime() + TimeUnit.SECONDS.toNanos(5), RuntimeAgentExecutionCancellation.NOOP));
    }

    @Test void stopsChildOnCancellationAndDeadlineAndRejectsLargePromptsBeforeStarting() {
        var cancellation = new RuntimeAgentExecutionCancellation();
        cancellation.cancel();
        assertThrows(RuntimeAgentExecutionCancellation.CancellationSignal.class,
                () -> planner.decide("cancel", Duration.ofSeconds(1), cancellation));
        assertThrows(IllegalArgumentException.class, () -> planner.decide("界".repeat(100000),
                Duration.ofSeconds(1), RuntimeAgentExecutionCancellation.NOOP));
        var child = new Child("", 0);
        assertThrows(RuntimeAgentExecutionCancellation.CancellationSignal.class, () -> planner.await(child, new byte[0],
                System.nanoTime() + TimeUnit.SECONDS.toNanos(5), cancellation));
        assertTrue(child.destroyed);
        var timedOut = new Child("", 0);
        assertThrows(IllegalStateException.class, () -> planner.await(timedOut, new byte[0], System.nanoTime(),
                RuntimeAgentExecutionCancellation.NOOP));
        assertTrue(timedOut.destroyed);
    }

    private static InputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static final class Child extends Process {
        private final ByteArrayOutputStream stdin = new ByteArrayOutputStream();
        private final InputStream stdout;
        private final int exit;
        private boolean destroyed;

        Child(String events, int exit) { this.stdout = stream(events); this.exit = exit; }
        @Override public OutputStream getOutputStream() { return stdin; }
        @Override public InputStream getInputStream() { return stdout; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return exit; }
        @Override public int exitValue() { return exit; }
        @Override public void destroy() { destroyed = true; }
        @Override public boolean isAlive() { return !destroyed; }
        @Override public Stream<ProcessHandle> descendants() { return Stream.empty(); }
    }
}

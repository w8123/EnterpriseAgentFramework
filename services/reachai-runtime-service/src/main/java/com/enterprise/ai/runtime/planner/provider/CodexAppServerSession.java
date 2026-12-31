package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.ReadPlanner;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Scope: one active planning phase. Never pool processes or thread ids across requests. */
final class CodexAppServerSession implements ReadPlanner.Session {
    @FunctionalInterface
    interface Launcher { Process start(ProcessBuilder command) throws IOException; }

    private final ObjectMapper mapper;
    private final Path executable;
    private final Path home;
    private final String model;
    private final Launcher launcher;
    private final boolean strictConfig;
    private final String instructions;
    private Path work;
    private Process child;
    private CodexAppServerProtocol protocol;
    private int starts;
    private boolean closed;

    CodexAppServerSession(ObjectMapper mapper, Path executable, Path home, String model, boolean strictConfig,
                          String instructions) {
        this(mapper, executable, home, model, strictConfig, ProcessBuilder::start, instructions);
        if (!CodexCliProcess.nativeCli(executable)) throw new IllegalArgumentException("CODEX_CLI_CONFIGURATION_INVALID");
    }

    CodexAppServerSession(ObjectMapper mapper, Path executable, Path home, String model, boolean strictConfig, Launcher launcher) {
        this(mapper, executable, home, model, strictConfig, launcher, "You are a read-only query planner.");
    }

    CodexAppServerSession(ObjectMapper mapper, Path executable, Path home, String model, boolean strictConfig,
                          Launcher launcher, String instructions) {
        this.instructions = instructions;
        this.strictConfig = strictConfig;
        if (executable == null || !executable.isAbsolute() || home == null || !home.isAbsolute() || !Files.isDirectory(home)
                || model != null && !model.isBlank() && !model.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}")) {
            throw new IllegalArgumentException("CODEX_CLI_CONFIGURATION_INVALID");
        }
        this.mapper = mapper;
        this.executable = executable;
        this.home = home;
        this.model = model;
        this.launcher = launcher;
    }

    @Override public boolean incremental() { return true; }
    @Override public synchronized int processStarts() { return starts; }

    @Override public synchronized ReadPlanner.Reply decide(String prompt, Duration timeout,
                                                            RuntimeAgentExecutionCancellation cancellation) {
        if (closed) throw new IllegalStateException("CODEX_CLI_SESSION_CLOSED");
        boolean success = false;
        FutureTask<ReadPlanner.Reply> task = null;
        try {
            cancellation.throwIfCancelled();
            if (prompt == null || prompt.isBlank() || prompt.getBytes(StandardCharsets.UTF_8).length > 256 * 1024)
                throw new IllegalArgumentException("CODEX_CLI_INPUT_INVALID");
            if (timeout.isZero() || timeout.isNegative()) throw new ReadPlanner.Timeout("CODEX_CLI_TIMEOUT");
            long deadline = System.nanoTime() + timeout.toNanos();
            boolean initialize = child == null;
            if (initialize) {
                work = Files.createTempDirectory("reachai-codex-");
                child = launcher.start(command());
                starts++;
                protocol = new CodexAppServerProtocol(mapper, child.getInputStream(), child.getOutputStream());
            }
            task = new FutureTask<>(() -> {
                if (initialize) protocol.start(work, model, instructions);
                cancellation.throwIfCancelled();
                return protocol.decide(prompt);
            });
            var io = new Thread(task, "reachai-codex-rpc");
            io.setDaemon(true);
            io.start();
            while (true) {
                cancellation.throwIfCancelled();
                long left = deadline - System.nanoTime();
                if (left <= 0) throw new ReadPlanner.Timeout("CODEX_CLI_TIMEOUT");
                try {
                    var reply = task.get(Math.min(left, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
                    cancellation.throwIfCancelled();
                    success = true;
                    return reply;
                } catch (TimeoutException ignored) {
                    // Poll the same turn cancellation while the CLI is blocked on model or pipe I/O.
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeAgentExecutionCancellation.CancellationSignal();
        } catch (IOException | ExecutionException e) {
            cancellation.throwIfCancelled();
            if (e.getCause() instanceof ReadPlanner.RejectedResponse rejected) throw rejected;
            if (e.getCause() instanceof ReadPlanner.InterruptedTransport interrupted) throw interrupted;
            if (e.getCause() instanceof java.io.EOFException)
                throw new ReadPlanner.InterruptedTransport("CODEX_CLI_FAILED");
            var issue = ReadPlanner.Issue.PROVIDER;
            if (e instanceof ExecutionException) {
                issue = e.getCause() instanceof IOException ? ReadPlanner.Issue.FRAME_IO : ReadPlanner.Issue.FRAME;
            }
            throw new ReadPlanner.RejectedResponse("CODEX_CLI_FAILED", null, issue);
        } finally {
            if (!success) {
                if (task != null) task.cancel(true);
                close();
            }
        }
    }

    private ProcessBuilder command() {
        var args = new ArrayList<>(List.of(executable.toString(), "app-server", "--stdio",
                "--log-dir", work.toString(), "-c", "web_search=\"disabled\"", "-c", "model_reasoning_effort=\"low\"",
                "-c", "approval_policy=\"never\"", "-c", "project_doc_max_bytes=0", "-c", "mcp_servers={}"));
        if (strictConfig) args.add(3, "--strict-config");
        for (var feature : List.of("shell_tool", "unified_exec", "apps", "plugins", "hooks",
                "multi_agent", "multi_agent_v2", "memories")) {
            args.add("--disable");
            args.add(feature);
        }
        var command = IsolatedCliProcess.isolatedCommand(args, work);
        command.environment().put("CODEX_HOME", home.toString());
        return command;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (child != null) {
            try { child.descendants().forEach(ProcessHandle::destroyForcibly); }
            catch (RuntimeException ignored) { /* Still stop the parent process. */ }
            try {
                child.destroyForcibly();
                child.waitFor(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException ignored) { /* Do not replace the original interruption or failure. */ }
        }
        if (work != null) {
            try (var paths = Files.walk(work)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            } catch (IOException | RuntimeException ignored) { /* Best effort for locked local CLI logs. */ }
        }
    }
}

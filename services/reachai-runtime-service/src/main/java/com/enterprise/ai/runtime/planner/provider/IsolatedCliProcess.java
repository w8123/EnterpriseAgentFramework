package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.enterprise.ai.runtime.planner.ReadPlanner.Reply;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One native process in an empty working directory. No shell, inherited credentials or prompt in argv. */
abstract class IsolatedCliProcess implements ReadPlanner.Session {
    static final int MAX_BYTES = 256 * 1024;
    private final String engine;
    private int starts;

    IsolatedCliProcess(String engine) { this.engine = engine; }
    @Override public final int processStarts() { return starts; }
    abstract ProcessBuilder command(Path work);
    abstract Reply readEvents(InputStream input) throws IOException;
    void prepare(Path work) throws IOException {}

    static boolean nativeCli(Path path, String name) {
        boolean windows = File.separatorChar == '\\';
        if (path == null || !path.isAbsolute() || !Files.isRegularFile(path) || !Files.isExecutable(path)
                || !path.getFileName().toString().equalsIgnoreCase(windows ? name + ".exe" : name)) return false;
        try (var in = new java.io.DataInputStream(Files.newInputStream(path))) {
            if (windows) return in.readUnsignedShort() == 0x4D5A;
            return switch (in.readInt()) {
                case 0x7F454C46, 0xFEEDFACF, 0xCFFAEDFE, 0xCAFEBABE, 0xCAFEBABF -> true; // ELF, Mach-O
                default -> false;
            };
        } catch (IOException e) {
            return false;
        }
    }

    static ProcessBuilder isolatedCommand(List<String> args, Path work) {
        var command = new ProcessBuilder(args).directory(work.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env = command.environment();
        String systemRoot = env.get("SystemRoot");
        env.clear();
        if (systemRoot != null) env.put("SystemRoot", systemRoot);
        for (String key : List.of("TEMP", "TMP", "TMPDIR", "HOME", "USERPROFILE")) env.put(key, work.toString());
        return command;
    }

    @Override public Reply decide(String prompt, Duration timeout, RuntimeAgentExecutionCancellation cancellation) {
        cancellation.throwIfCancelled();
        var input = Objects.requireNonNull(prompt).getBytes(StandardCharsets.UTF_8);
        if (input.length > MAX_BYTES || input.length == 0) throw new IllegalArgumentException(engine + "_INPUT_INVALID");
        if (timeout.isNegative() || timeout.isZero()) throw new ReadPlanner.Timeout(engine + "_TIMEOUT");
        long deadline = System.nanoTime() + timeout.toNanos();
        Path work = null;
        try {
            work = Files.createTempDirectory("reachai-planner-");
            prepare(work);
            cancellation.throwIfCancelled();
            var process = command(work).start();
            starts++;
            return await(process, input, deadline, cancellation);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeAgentExecutionCancellation.CancellationSignal();
        } catch (IOException | ExecutionException e) {
            cancellation.throwIfCancelled();
            if (e.getCause() instanceof ReadPlanner.RejectedResponse rejected) throw rejected;
            throw new ReadPlanner.RejectedResponse(engine + "_FAILED", null,
                    e instanceof ExecutionException ? ReadPlanner.Issue.FRAME : ReadPlanner.Issue.PROVIDER);
        } finally {
            if (work != null) {
                try (var paths = Files.walk(work)) {
                    for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                } catch (IOException | RuntimeException ignored) {
                    // Some CLIs may still be releasing files on Windows.
                }
            }
        }
    }

    Reply await(Process process, byte[] input, long deadline, RuntimeAgentExecutionCancellation cancellation)
            throws ExecutionException, InterruptedException {
        // Include blocked stdin/stdout in the same deadline as process exit.
        var task = new FutureTask<>(() -> {
            try (var out = process.getOutputStream()) { out.write(input); }
            try (var in = process.getInputStream()) {
                Reply reply = readEvents(in);
                if (process.waitFor() != 0) throw new IOException(engine + "_EXIT");
                return reply;
            }
        });
        try {
            var io = new Thread(task, "reachai-decision-io");
            io.setDaemon(true);
            io.start();
            while (true) {
                cancellation.throwIfCancelled();
                long left = deadline - System.nanoTime();
                if (left <= 0) throw new ReadPlanner.Timeout(engine + "_TIMEOUT");
                try {
                    Reply reply = task.get(Math.min(left, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
                    cancellation.throwIfCancelled();
                    return reply;
                } catch (TimeoutException retry) {
                    // Poll cancellation without retaining the child in a turn-scoped callback.
                }
            }
        } finally {
            if (process.isAlive()) {
                try { process.descendants().forEach(ProcessHandle::destroyForcibly); }
                finally { process.destroyForcibly(); }
            }
            task.cancel(true);
        }
    }
}

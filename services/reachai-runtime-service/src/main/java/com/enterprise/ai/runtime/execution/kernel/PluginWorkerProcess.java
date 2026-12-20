package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.execution.kernel.RuntimeCodeSandbox.CodeFailure;
import org.mozilla.javascript.Context;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.JarURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.Deflater;

/** A bounded, short-lived process for a single pure plugin invocation. Never falls back to in-process JS. */
final class PluginWorkerProcess {
    private static final Semaphore SLOTS = new Semaphore(2);
    private static byte[] workerJar;

    record Reply(long pid, String envelope) {}

    private PluginWorkerProcess() {}

    static String run(String code, String json, long timeoutMs) {
        long budget = timeoutMs <= 0 ? 1000 : Math.min(timeoutMs, 1000);
        return execute(code, json, budget, budget + 5000).envelope();
    }

    static Reply execute(String code, String json, long budget, long wallMs) {
        if (code == null || code.isBlank() || code.length() > 12000 || json == null
                || json.getBytes(StandardCharsets.UTF_8).length > 8192) {
            throw new CodeFailure("RUNTIME_GRAPH_CODE_INPUT_INVALID", "插件代码为空或输入超过大小限制");
        }
        if (!SLOTS.tryAcquire()) throw new CodeFailure("PLUGIN_WORKER_BUSY", "插件运行进程繁忙，请稍后重试");
        Path directory = null;
        Process process = null;
        try {
            directory = Files.createTempDirectory("reachai-plugin-").toAbsolutePath();
            Path jar = directory.resolve("worker.jar");
            Files.write(jar, library());
            var builder = command(directory, jar);
            final Process child = builder.start();
            process = child;
            // Reading and writing the pipes must also be covered by the hard timeout.
            var exchange = new FutureTask<>(() -> exchange(child, code, json, budget));
            Thread io = new Thread(exchange, "plugin-worker-stdio");
            io.setDaemon(true);
            io.start();
            if (!child.waitFor(wallMs, TimeUnit.MILLISECONDS)) throw timeout();
            if (child.exitValue() != 0) throw unavailable();
            return exchange.get(1, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CodeFailure("RUNTIME_GRAPH_CODE_INTERRUPTED", "插件运行被中断");
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof CodeFailure failure) throw failure;
            throw unavailable();
        } catch (IOException | TimeoutException | SecurityException ex) {
            throw unavailable();
        } finally {
            try {
                if (process != null && process.isAlive()) {
                    process.destroyForcibly();
                    try { process.waitFor(1, TimeUnit.SECONDS); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                }
                if (directory != null) {
                    Files.deleteIfExists(directory.resolve("worker.jar"));
                    Files.deleteIfExists(directory);
                }
            } catch (IOException ignored) {
                // The directory contains only the worker binary. No scripts, inputs or output files.
            } finally {
                SLOTS.release();
            }
        }
    }

    static ProcessBuilder command(Path directory, Path jar) {
        boolean windows = java.io.File.separatorChar == '\\';
        var java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        var builder = new ProcessBuilder(java.toString(), "-Xms8m", "-Xmx48m", "-Xss512k",
                "-XX:MaxMetaspaceSize=48m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1",
                "-XX:-UsePerfData", "-XX:+DisableAttachMechanism", "-Djava.io.tmpdir=" + directory,
                "-Duser.home=" + directory, "-cp", jar.toString(), PluginWorkerMain.class.getName());
        builder.directory(directory.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env = builder.environment();
        String systemRoot = env.get("SystemRoot");
        env.clear();
        if (windows && systemRoot != null) env.put("SystemRoot", systemRoot);
        return builder;
    }

    private static Reply exchange(Process child, String code, String json, long budget) throws IOException {
        try (var out = new DataOutputStream(child.getOutputStream())) {
            out.writeUTF(code);
            out.writeUTF(json);
            out.writeLong(budget);
        }
        try (var in = new DataInputStream(child.getInputStream())) {
            long pid = in.readLong();
            if (pid != child.pid() || pid == ProcessHandle.current().pid()) throw unavailable();
            String status = in.readUTF();
            if (!"OK".equals(status)) {
                throw switch (status) {
                    case "RUNTIME_GRAPH_CODE_TIMEOUT" -> timeout();
                    case "RUNTIME_GRAPH_CODE_SYNTAX" -> new CodeFailure(status, "JavaScript 语法错误，请检查代码");
                    case "RUNTIME_GRAPH_CODE_MAIN_MISSING" -> new CodeFailure(status, "请定义 function main(inputs)");
                    case "RUNTIME_GRAPH_CODE_OUTPUT_TOO_LARGE" -> new CodeFailure(status, "插件输出过大");
                    default -> new CodeFailure("RUNTIME_GRAPH_CODE_FAILED", "插件运行失败，请核对 main(inputs) 和参数");
                };
            }
            int size = in.readInt();
            if (size < 1 || size > PluginWorkerMain.MAX_RESPONSE) throw unavailable();
            byte[] bytes = in.readNBytes(size);
            if (bytes.length != size || in.read() != -1) throw unavailable();
            return new Reply(pid, new String(bytes, StandardCharsets.UTF_8));
        }
    }

    // Read the actual dependency from the application class loader, including Spring Boot nested jars.
    private static synchronized byte[] library() throws IOException {
        if (workerJar != null) return workerJar;
        var location = Context.class.getResource("Context.class");
        if (location == null || !(location.openConnection() instanceof JarURLConnection resource)) {
            throw unavailable();
        }
        var bytes = new ByteArrayOutputStream();
        try (var output = new JarOutputStream(bytes)) {
            output.setLevel(Deflater.NO_COMPRESSION);
            writeClass(output, PluginWorkerMain.class);
            writeClass(output, RuntimeCodeSandbox.class);
            var rhino = resource.getJarFile();
            var entries = rhino.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().startsWith("org/mozilla/")) continue;
                output.putNextEntry(new JarEntry(entry.getName()));
                try (var data = rhino.getInputStream(entry)) { data.transferTo(output); }
                output.closeEntry();
            }
        }
        workerJar = bytes.toByteArray();
        return workerJar;
    }

    private static void writeClass(JarOutputStream output, Class<?> type) throws IOException {
        String path = type.getName().replace('.', '/') + ".class";
        output.putNextEntry(new JarEntry(path));
        try (var in = type.getResourceAsStream("/" + path)) {
            if (in == null) throw unavailable();
            in.transferTo(output);
        }
        output.closeEntry();
        for (var nested : type.getDeclaredClasses()) writeClass(output, nested);
    }

    private static CodeFailure unavailable() {
        return new CodeFailure("PLUGIN_WORKER_UNAVAILABLE", "插件进程不可用或异常退出，请检查运行环境");
    }

    private static CodeFailure timeout() {
        return new CodeFailure("RUNTIME_GRAPH_CODE_TIMEOUT", "插件超时或超出计算步数限制");
    }
}

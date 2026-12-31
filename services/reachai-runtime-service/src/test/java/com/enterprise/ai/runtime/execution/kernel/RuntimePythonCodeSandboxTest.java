package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimePythonCodeSandboxTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void executesReachAiAndDifyStylePythonFunctionsAndCapturesLogs() throws Exception {
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, null, null, null, null, null, null);

        String graphJson = objectMapper.writeValueAsString(Map.of(
                "entryNodeId", "py_1",
                "exitNodeIds", List.of("py_1"),
                "nodes", List.of(Map.of(
                        "id", "py_1",
                        "type", "CODE",
                        "config", Map.of(
                                "language", "python",
                                "inputs", Map.of("nums", "params.nums", "factor", "params.factor"),
                                "outputs", Map.of("total", "number", "scaled", "number"),
                                "code", """
                                        import math
                                        def main(inputs):
                                            nums = inputs.get('nums') or []
                                            factor = int(inputs.get('factor') or 1)
                                            total = sum(nums)
                                            print('computed total:', total)
                                            return {'total': total, 'scaled': int(math.floor(total * factor))}
                                        """)))));

        RuntimeGraphSpecExecutionResult result = executor.execute(graphJson, Map.of(
                "params", Map.of("nums", List.of(10, 20, 30), "factor", 2)));

        assertTrue(result.success(), "Expected Python CODE success, got: " + result.code() + " - " + result.answer());
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) result.metadata().get("structuredOutput");
        assertEquals(60, ((Number) out.get("total")).intValue());
        assertEquals(120, ((Number) out.get("scaled")).intValue());
        @SuppressWarnings("unchecked")
        List<String> logs = (List<String>) result.metadata().get("logs");
        assertTrue(logs.stream().anyMatch(l -> l.contains("computed total: 60")));

        // Dify-style multi-parameter signature def main(a, b):
        String difyGraphJson = objectMapper.writeValueAsString(Map.of(
                "entryNodeId", "py_dify",
                "exitNodeIds", List.of("py_dify"),
                "nodes", List.of(Map.of(
                        "id", "py_dify",
                        "type", "CODE",
                        "config", Map.of(
                                "language", "python",
                                "inputs", Map.of("prefix", "params.prefix", "name", "params.name"),
                                "outputs", Map.of("greeting", "string"),
                                "code", "def main(prefix, name):\n    return {'greeting': f'{prefix}-{name}'}")))));
        RuntimeGraphSpecExecutionResult difyResult = executor.execute(difyGraphJson, Map.of(
                "params", Map.of("prefix", "Hi", "name", "ReachAI")));
        assertTrue(difyResult.success(), "Expected Dify-style Python success, got: " + difyResult.answer());
        @SuppressWarnings("unchecked")
        Map<String, Object> difyOut = (Map<String, Object>) difyResult.metadata().get("structuredOutput");
        assertEquals("Hi-ReachAI", difyOut.get("greeting"));
    }

    @Test
    void blocksUnsafeImportsBuiltinsDunderEscapesAndInfiniteLoops() {
        // 1. Disallowed import (os)
        RuntimeCodeSandbox.CodeFailure osDenied = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                RuntimePythonCodeSandbox.runEnvelope("import os\ndef main(inputs):\n    return {'x': os.getcwd()}", "{}", 2000));
        assertEquals("RUNTIME_GRAPH_CODE_SANDBOX_DENIED", osDenied.code());

        // 2. Disallowed file open
        RuntimeCodeSandbox.CodeFailure openDenied = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                RuntimePythonCodeSandbox.runEnvelope("def main(inputs):\n    return {'x': open('/etc/passwd').read()}", "{}", 2000));
        assertEquals("RUNTIME_GRAPH_CODE_SANDBOX_DENIED", openDenied.code());

        // 3. Disallowed dunder escape (__subclasses__)
        RuntimeCodeSandbox.CodeFailure dunderDenied = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                RuntimePythonCodeSandbox.runEnvelope("def main(inputs):\n    return {'x': ''.__class__.__mro__}", "{}", 2000));
        assertEquals("RUNTIME_GRAPH_CODE_SANDBOX_DENIED", dunderDenied.code());

        // 4. [C-01 PoC 1] operator.attrgetter escape bypass must be deterministically rejected
        RuntimeCodeSandbox.CodeFailure operatorDenied = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                RuntimePythonCodeSandbox.runEnvelope(
                        "import operator\ndef main(inputs):\n    return {'x': operator.attrgetter('__class__.__base__.__subclasses__')('')()}",
                        "{}", 2000));
        assertEquals("RUNTIME_GRAPH_CODE_SANDBOX_DENIED", operatorDenied.code());

        RuntimeCodeSandbox.CodeFailure fromOperatorDenied = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                RuntimePythonCodeSandbox.runEnvelope(
                        "from operator import attrgetter\ndef main(inputs):\n    return {'x': attrgetter('__class__')('')}",
                        "{}", 2000));
        assertEquals("RUNTIME_GRAPH_CODE_SANDBOX_DENIED", fromOperatorDenied.code());

        // 5. [C-01 PoC 2] generator frame introspection gi_frame.f_back.f_globals & leading underscore attrs must be rejected
        RuntimeCodeSandbox.CodeFailure giFrameDenied = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                RuntimePythonCodeSandbox.runEnvelope(
                        "def main(inputs):\n    def gen():\n        yield g.gi_frame.f_back.f_globals\n    g = gen()\n    return {'x': str(list(g)[0])}",
                        "{}", 2000));
        assertEquals("RUNTIME_GRAPH_CODE_SANDBOX_DENIED", giFrameDenied.code());

        RuntimeCodeSandbox.CodeFailure privateModuleAttrDenied = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                RuntimePythonCodeSandbox.runEnvelope(
                        "import uuid\ndef main(inputs):\n    return {'x': str(uuid._os)}",
                        "{}", 2000));
        assertEquals("RUNTIME_GRAPH_CODE_SANDBOX_DENIED", privateModuleAttrDenied.code());

        RuntimeCodeSandbox.CodeFailure codeObjAttrDenied = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                RuntimePythonCodeSandbox.runEnvelope(
                        "def main(inputs):\n    fn = lambda x: x\n    return {'x': str(fn.func_globals)}",
                        "{}", 2000));
        assertEquals("RUNTIME_GRAPH_CODE_SANDBOX_DENIED", codeObjAttrDenied.code());

        // 6. Wall-clock timeout on infinite loop
        RuntimeCodeSandbox.CodeFailure timeout = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                RuntimePythonCodeSandbox.runEnvelope("def main(inputs):\n    while True:\n        pass", "{}", 400));
        assertEquals("RUNTIME_GRAPH_CODE_TIMEOUT", timeout.code());
    }

    @Test
    void invalidModeOrMissingHttpUrlNeverStartsASubprocess() {
        var previous = RuntimePythonCodeSandbox.currentConfig();
        try {
            for (String mode : new String[] {"http", "unrecognized", "", null}) {
                RuntimePythonCodeSandbox.configure(new RuntimePythonCodeSandbox.Config(mode, "", " ", 1, ""));
                var failure = assertThrows(RuntimeCodeSandbox.CodeFailure.class,
                        () -> RuntimePythonCodeSandbox.runEnvelope("pass", "{}", 100));
                assertEquals("RUNTIME_GRAPH_CODE_PYTHON_CONFIG_INVALID", failure.code());
            }
        } finally {
            RuntimePythonCodeSandbox.configure(previous);
        }
    }

    @Test
    void reusesSharedHttpClientForHttpSidecarAndEnforcesSubprocessConcurrencySemaphore() throws Exception {
        assertNotNull(RuntimePythonCodeSandbox.sharedHttpClient());
        assertSame(RuntimePythonCodeSandbox.sharedHttpClient(), RuntimePythonCodeSandbox.sharedHttpClient());

        RuntimePythonCodeSandbox.Config previous = RuntimePythonCodeSandbox.currentConfig();
        HttpServer sidecar = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        sidecar.createContext("/exec", exchange -> {
            byte[] resp = "{\"ok\":true,\"result\":{\"echo\":\"sidecar-ok\"},\"logs\":[\"from-sidecar\"]}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        sidecar.start();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            String url = "http://127.0.0.1:" + sidecar.getAddress().getPort() + "/exec";
            RuntimePythonCodeSandbox.configure(new RuntimePythonCodeSandbox.Config("http", "", url, 2, "test-sidecar-signing-key"));
            String out1 = RuntimePythonCodeSandbox.runEnvelope("def main(inputs): return {'a': 1}", "{}", 2000);
            String out2 = RuntimePythonCodeSandbox.runEnvelope("def main(inputs): return {'a': 2}", "{}", 2000);
            assertTrue(out1.contains("sidecar-ok"));
            assertTrue(out2.contains("sidecar-ok"));

            // Switch to subprocess mode with maxConcurrency = 1; while holder occupies the 1 permit,
            // a concurrent caller waiting 200ms must fail fast with RUNTIME_GRAPH_CODE_BUSY.
            RuntimePythonCodeSandbox.configure(new RuntimePythonCodeSandbox.Config("subprocess", "", "", 1, ""));
            assertEquals(1, RuntimePythonCodeSandbox.currentConfig().maxConcurrency());
            var semaphoreRef = (AtomicReference<?>) org.springframework.test.util.ReflectionTestUtils
                    .getField(RuntimePythonCodeSandbox.class, "SUBPROCESS_SEMAPHORE");
            var permits = (Semaphore) semaphoreRef.get();
            String slowLoop = """
                    def main(inputs):
                        total = 0
                        for i in range(25000000):
                            total += i
                        return {'total': total}
                    """;
            Future<?> holder = pool.submit(() -> {
                try {
                    RuntimePythonCodeSandbox.runEnvelope(slowLoop, "{}", 2500);
                } catch (RuntimeCodeSandbox.CodeFailure ignored) {
                    // Timeout or completion is fine; it holds the single permit long enough.
                }
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!holder.isDone() && permits.availablePermits() > 0 && System.nanoTime() < deadline) {
                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
            assertEquals(0, permits.availablePermits(), "holder must own the subprocess permit");

            RuntimeCodeSandbox.CodeFailure busy = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                    RuntimePythonCodeSandbox.runEnvelope("def main(inputs):\n    return {'ok': True}", "{}", 150));
            assertEquals("RUNTIME_GRAPH_CODE_BUSY", busy.code());
            holder.get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            sidecar.stop(0);
            RuntimePythonCodeSandbox.configure(previous);
        }
    }
}

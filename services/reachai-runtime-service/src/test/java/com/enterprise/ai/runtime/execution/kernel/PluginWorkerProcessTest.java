package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.sandbox.SandboxAdminException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PluginWorkerProcessTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void runsInAnotherVmAndDoesNotInheritHostSettings(@TempDir Path temp) throws Exception {
        var command = PluginWorkerProcess.command(temp, temp.resolve("worker.jar"));
        assertTrue(command.environment().keySet().stream().allMatch("SystemRoot"::equalsIgnoreCase));
        assertTrue(command.command().contains("-Xmx48m"));
        String code = "function main(x) { console.log('复核'); return {result: x.a * 12 + 3} }";
        var first = PluginWorkerProcess.execute(code, "{\"a\":4}", 1000, 6000);
        assertNotEquals(ProcessHandle.current().pid(), first.pid());
        assertTrue(ProcessHandle.of(first.pid()).isEmpty());
        assertEquals(51, json.readTree(first.envelope()).at("/result/result").intValue());
        var service = new RuntimePluginToolRunner();
        var payload = json.valueToTree(Map.of("code", code, "inputs", Map.of("a", 4), "output", "number"));
        var debug = service.debug(payload);
        assertEquals("PROCESS", debug.get("runtime").asText());
        assertEquals("复核", debug.get("logs").path(0).asText());
        assertEquals(Map.of("result", json.valueToTree(51)), service.run(payload));
    }

    @Test void terminatesOnHardDeadlineAndNeverReturnsExceptionContents() {
        var timeout = assertThrows(RuntimeCodeSandbox.CodeFailure.class, () ->
                PluginWorkerProcess.execute("function main() {while(true){}}", "{}", 1000, 1));
        assertEquals("RUNTIME_GRAPH_CODE_TIMEOUT", timeout.code());
        var service = new RuntimePluginToolRunner();
        String code = "function main(){throw Error('untrusted-message')}";
        var error = assertThrows(SandboxAdminException.class, () -> service.debug(
                json.valueToTree(Map.of("code", code, "inputs", Map.of(), "output", "string"))));
        assertFalse(error.getMessage().contains("untrusted-message"));
        assertThrows(RuntimeCodeSandbox.CodeFailure.class, () -> PluginWorkerProcess.run(code, "a".repeat(8193), 1000));
    }
}

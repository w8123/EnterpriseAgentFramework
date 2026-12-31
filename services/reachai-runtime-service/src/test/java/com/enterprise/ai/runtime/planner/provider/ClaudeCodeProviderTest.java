package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ClaudeCodeProviderTest {
    private static final String RESULT = """
            {"type":"result","subtype":"success","is_error":false,"num_turns":1,"stop_reason":"end_turn",
             "permission_denials":[],"result":"{\\"action\\":\\"FOLLOW\\",\\"arguments\\":{},\\"answer\\":\\"\\"}",
             "usage":{"input_tokens":12,"cache_creation_input_tokens":7,"cache_read_input_tokens":30,
                      "output_tokens":9,"server_tool_use":{"web_search_requests":0,"web_fetch_requests":0}}}
            """;
    @TempDir Path work;
    private final ClaudeCodeProvider provider = new ClaudeCodeProvider(new ObjectMapper(), () -> "test-only-key");
    private Path executable;
    private ClaudeCodeProcess process;

    @BeforeEach void setup() throws IOException {
        boolean windows = File.separatorChar == '\\';
        executable = Files.write(work.resolve(windows ? "claude.exe" : "claude"),
                windows ? new byte[]{'M','Z'} : new byte[]{0x7f,'E','L','F'});
        if (!windows) assertTrue(executable.toFile().setExecutable(true));
        process = (ClaudeCodeProcess) provider.createDecision(Map.of("executable", executable.toString(),
                "model", "test-model")).open(null);
    }

    @Test void startsWithNoToolsNoInheritedHomeAndOnlyAnExplicitModelKey() {
        var builder = process.command(work);
        var args = builder.command();
        assertEquals(executable.toString(), args.get(0));
        assertTrue(args.containsAll(List.of("--print", "--bare", "--no-session-persistence", "--strict-mcp-config")));
        assertEquals("", args.get(args.indexOf("--tools") + 1));
        assertEquals("*", args.get(args.indexOf("--disallowedTools") + 1));
        assertEquals("dontAsk", args.get(args.indexOf("--permission-mode") + 1));
        assertEquals("1", args.get(args.indexOf("--max-turns") + 1));
        assertFalse(args.toString().contains("test-only-key"));
        assertEquals("test-only-key", builder.environment().get("ANTHROPIC_API_KEY"));
        assertEquals(work.toString(), builder.environment().get("CLAUDE_CONFIG_DIR"));
        assertTrue(Set.of("SystemRoot", "TEMP", "TMP", "TMPDIR", "HOME", "USERPROFILE", "CLAUDE_CONFIG_DIR",
                "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC", "ANTHROPIC_API_KEY").containsAll(builder.environment().keySet()));
        assertEquals(ProcessBuilder.Redirect.DISCARD, builder.redirectError());
        assertFalse(ReadPlanner.Provider.class.isInstance(provider));
    }

    @Test void rejectsUnknownOptionsScriptLaunchersAndAbsentModelCredential() throws IOException {
        Map<String,String> valid = Map.of("executable", executable.toString());
        assertThrows(IllegalArgumentException.class, () -> new ClaudeCodeProvider(new ObjectMapper(), () -> "")
                .createDecision(valid));
        assertThrows(IllegalArgumentException.class, () -> provider.createDecision(Map.of("executable",
                executable.toString(), "model", "--dangerously-skip-permissions")));
        for (String key : List.of("args", "command", "home", "apiKey", "env", "tools", "auth-token-env"))
            assertThrows(IllegalArgumentException.class, () -> provider.createDecision(Map.of("executable",
                    executable.toString(), key, "untrusted")));
        Files.writeString(executable, "#!/bin/sh");
        assertThrows(IllegalArgumentException.class, () -> provider.createDecision(valid));
    }

    private ReadPlanner.Reply read(String text) throws IOException {
        return process.readEvents(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test void combinesOnlyDistinctInputCountersAndRejectsAmbiguousResults() throws IOException {
        var reply = read(RESULT);
        assertEquals(49, reply.inputTokens());
        assertEquals(30, reply.cachedInputTokens());
        assertEquals(9, reply.outputTokens());
        assertTrue(reply.message().contains("FOLLOW"));
        for (String invalid : List.of(RESULT + "{}", RESULT.replace("\"type\":", "\"type\":\"result\",\"type\":"),
                RESULT.replace("end_turn","tool_use"), RESULT.replace("end_turn","max_tokens"),
                RESULT.replace("\"web_search_requests\":0","\"web_search_requests\":1"),
                RESULT.replace("[]", "[{\"tool_name\":\"Bash\"}]"), RESULT.replace("\"num_turns\":1","\"num_turns\":2"),
                RESULT.replace("\"input_tokens\":12","\"input_tokens\":-1"),
                RESULT.replace("\"input_tokens\":12","\"input_tokens\":9223372036854775807"),
                RESULT.replace("\"output_tokens\":9", "\"output_tokens\":0"), "private", " ".repeat(262145))) {
            var error = assertThrows(ReadPlanner.RejectedResponse.class, () -> read(invalid));
            assertEquals("CLAUDE_CODE_FAILED", error.getMessage());
            assertNull(error.getCause());
        }
        var denied = assertThrows(ReadPlanner.RejectedResponse.class, () -> read(RESULT.replace("[]", "[{}]")));
        assertEquals(ReadPlanner.Issue.FORBIDDEN_EVENT, denied.issue());
        assertEquals(49, denied.receipt().inputTokens());
        assertNull(denied.receipt().message());
    }
}

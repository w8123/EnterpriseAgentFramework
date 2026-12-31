package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.DecisionProvider;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.enterprise.ai.runtime.planner.ReadPlanner.Issue;
import com.enterprise.ai.runtime.planner.ReadPlanner.Reply;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Print mode, one model turn, no CLI tools. Require a completed text decision with an independent usage receipt. */
final class ClaudeCodeProcess extends IsolatedCliProcess {
    private final ObjectReader json;
    private final Path executable;
    private final String model;
    private final String apiKey;

    ClaudeCodeProcess(ObjectMapper mapper, Path executable, String model, String apiKey) {
        super("CLAUDE_CODE");
        this.json = mapper.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.executable = executable;
        this.model = model;
        this.apiKey = apiKey;
    }

    @Override ProcessBuilder command(Path work) {
        // --bare suppresses local customization but still enables native tools unless explicitly removed.
        var args = new ArrayList<>(List.of(executable.toString(), "--print", "--bare", "--no-session-persistence",
                "--output-format", "json", "--max-turns", "1", "--tools", "", "--disallowedTools", "*",
                "--strict-mcp-config", "--permission-mode", "dontAsk", "--system-prompt", DecisionProvider.INSTRUCTIONS));
        if (!model.isEmpty()) args.addAll(List.of("--model", model));
        var command = isolatedCommand(args, work);
        var env = command.environment();
        env.put("CLAUDE_CONFIG_DIR", work.toString());
        env.put("CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC", "1");
        env.put("ANTHROPIC_API_KEY", apiKey);
        return command;
    }

    @Override Reply readEvents(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) throw rejected(Issue.FRAME_SIZE, null);
        JsonNode event;
        try {
            event = json.readTree(bytes);
        } catch (IOException invalid) {
            throw rejected(Issue.FRAME_JSON, null);
        }
        if (event == null || !event.isObject() || !"result".equals(event.path("type").textValue()))
            throw rejected(Issue.FRAME, null);
        var usage = event.path("usage");
        var receipt = receipt(usage);
        if (!"success".equals(event.path("subtype").textValue()) || !event.path("is_error").isBoolean()
                || event.path("is_error").booleanValue() || event.hasNonNull("api_error_status"))
            throw rejected(Issue.PROVIDER, receipt);
        if (!event.path("num_turns").isIntegralNumber() || !event.path("num_turns").canConvertToLong()
                || event.path("num_turns").longValue() != 1 || !"end_turn".equals(event.path("stop_reason").textValue())
                || !event.path("permission_denials").isArray() || !event.path("permission_denials").isEmpty()
                || event.hasNonNull("deferred_tool_use") || event.hasNonNull("local_command")
                || event.hasNonNull("tool_calls") || event.hasNonNull("tool_use") || event.hasNonNull("structured_output"))
            throw rejected(Issue.FORBIDDEN_EVENT, receipt);
        if (usage.hasNonNull("server_tool_use")) {
            var calls = usage.path("server_tool_use");
            if (!calls.isObject()) throw rejected(Issue.FORBIDDEN_EVENT, receipt);
            for (var count : calls) {
                if (!count.isIntegralNumber() || !count.canConvertToLong() || count.longValue() != 0)
                    throw rejected(Issue.FORBIDDEN_EVENT, receipt);
            }
        }
        String text = event.path("result").textValue();
        if (text == null || text.isBlank() || text.length() > 24_000) throw rejected(Issue.DECISION, receipt);
        return new Reply(text, receipt.inputTokens(), receipt.outputTokens(), receipt.cachedInputTokens(),
                null, receipt.cacheReported());
    }

    private static Reply receipt(JsonNode usage) {
        // Anthropic reports uncached input, cache writes and cache reads separately.
        long plain = tokens(usage.path("input_tokens"));
        long out = tokens(usage.path("output_tokens"));
        boolean hasCache = usage.hasNonNull("cache_read_input_tokens");
        long cached = hasCache ? tokens(usage.path("cache_read_input_tokens")) : 0;
        long written = usage.hasNonNull("cache_creation_input_tokens") ? tokens(usage.path("cache_creation_input_tokens")) : 0;
        long total;
        try {
            total = Math.addExact(Math.addExact(plain, written), cached);
        } catch (ArithmeticException overflow) {
            throw rejected(Issue.USAGE_CONFLICT, null);
        }
        if (total == 0 || out == 0) throw rejected(Issue.USAGE_MISSING, null);
        return new Reply(null, total, out, cached, null, hasCache);
    }

    private static long tokens(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < 0)
            throw rejected(Issue.USAGE_MISSING, null);
        return node.longValue();
    }

    private static ReadPlanner.RejectedResponse rejected(Issue issue, Reply receipt) {
        return new ReadPlanner.RejectedResponse("CLAUDE_CODE_FAILED", receipt, issue);
    }
}

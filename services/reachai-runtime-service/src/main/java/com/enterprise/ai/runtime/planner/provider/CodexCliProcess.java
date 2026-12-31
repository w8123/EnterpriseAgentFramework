package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.ReadPlanner.Reply;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** One isolated, non-interactive CLI decision per call. Only Runtime executes business tools. */
final class CodexCliProcess extends IsolatedCliProcess {
    // exec --json reports its own connection recovery on stdout before the final message.
    private static final Pattern RECONNECT = Pattern.compile(
            "Reconnecting\\.\\.\\. ([1-9])/([1-9]) \\(stream disconnected before completion: .+\\)");
    private static final String HTTPS_FALLBACK = "Falling back from WebSockets to HTTPS transport."
            + " stream disconnected before completion: ";
    private final String instructions;
    static final String SCHEMA = """
            {"type":"object","additionalProperties":false,"required":["action","arguments","answer"],
             "properties":{"action":{"type":"string"},"arguments":{"type":"string"},"answer":{"type":"string"}}}
            """;
    private final ObjectReader json;
    private final Path executable;
    private final Path home;
    private final String model;

    CodexCliProcess(ObjectMapper mapper, Path executable, Path home, String model) {
        this(mapper, executable, home, model, "Read-only planner. Return one JSON decision. Never call tools.");
    }

    CodexCliProcess(ObjectMapper mapper, Path executable, Path home, String model, String instructions) {
        super("CODEX_CLI");
        this.instructions = instructions;
        if (!nativeCli(executable) || home == null || !home.isAbsolute() || !Files.isDirectory(home)
                || model != null && !model.isBlank() && !model.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}")) {
            throw new IllegalArgumentException("CODEX_CLI_CONFIGURATION_INVALID");
        }
        this.json = mapper.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.executable = executable;
        this.home = home;
        this.model = model;
    }

    static boolean nativeCli(Path path) { return nativeCli(path, "codex"); }

    @Override void prepare(Path work) throws IOException {
        Files.writeString(work.resolve("decision.json"), SCHEMA);
        Files.writeString(work.resolve("planner.md"), instructions);
    }

    @Override ProcessBuilder command(Path work) {
        var args = new ArrayList<>(List.of(executable.toString(), "exec", "--json", "--ephemeral",
                "--ignore-user-config", "--ignore-rules", "--skip-git-repo-check", "--sandbox", "read-only",
                "--no-subagents", "-c", "web_search=\"disabled\"", "-c", "model_reasoning_effort=\"low\"",
                "-c", "approval_policy=\"never\"", "-c", "project_doc_max_bytes=0",
                "-c", "mcp_servers={}", "-c", "model_instructions_file=\"" +
                work.resolve("planner.md").toString().replace('\\', '/') + "\"", "--output-schema", "decision.json"));
        for (var feature : List.of("shell_tool", "unified_exec", "apps", "plugins", "hooks",
                "multi_agent", "multi_agent_v2", "memories")) {
            args.add("--disable");
            args.add(feature);
        }
        if (model != null && !model.isBlank()) args.addAll(List.of("--model", model));
        args.add("-");
        var command = isolatedCommand(args, work);
        command.environment().put("CODEX_HOME", home.toString());
        return command;
    }

    @Override Reply readEvents(InputStream input) throws IOException {
        var in = new java.io.BufferedInputStream(input);
        var bytes = new ByteArrayOutputStream();
        String message = null;
        boolean started = false;
        int retry = 0;
        int retryLimit = 0;
        boolean switchedTransport = false;
        Reply result = null;
        int total = 0;
        while (true) {
            int b = in.read();
            if (b >= 0 && ++total > MAX_BYTES) throw invalid();
            if (b != -1 && b != '\n') {
                bytes.write(b);
                continue;
            }
            if (bytes.size() > 0) {
                if (result != null) throw invalid();
                JsonNode event;
                try { event = json.readTree(bytes.toByteArray()); }
                catch (IOException malformed) { throw invalid(); }
                if (event == null || !event.isObject()) throw invalid();
                bytes.reset();
                switch (event.path("type").asText()) {
                    case "thread.started" -> { if (started) throw invalid(); }
                    case "turn.started" -> {
                        if (started) throw invalid();
                        started = true;
                    }
                    case "error" -> {
                        if (!started || message != null || switchedTransport || event.size() != 2) throw invalid();
                        var notice = RECONNECT.matcher(event.path("message").asText(""));
                        if (!notice.matches()) throw invalid();
                        int attempt = Integer.parseInt(notice.group(1));
                        int limit = Integer.parseInt(notice.group(2));
                        if (attempt > limit || retry != 0 && (attempt != retry + 1 || limit != retryLimit)) throw invalid();
                        retry = attempt;
                        retryLimit = limit;
                    }
                    case "item.started", "item.completed" -> {
                        if (!started) throw invalid();
                        var item = event.path("item");
                        var type = item.path("type").asText();
                        if (type.equals("error") && message == null && !switchedTransport
                                && event.path("type").asText().equals("item.completed")
                                && "warning".equals(item.path("severity").textValue())
                                && item.path("message").asText("").startsWith(HTTPS_FALLBACK)) {
                            switchedTransport = true;
                            continue;
                        }
                        if (!type.equals("reasoning") && !type.equals("agent_message")) throw invalid();
                        if (type.equals("agent_message") && event.path("type").asText().equals("item.completed")) {
                            if (message != null || !item.path("text").isTextual()) throw invalid();
                            message = item.path("text").textValue();
                        }
                    }
                    case "turn.completed" -> {
                        if (!started || message == null || message.isBlank()) throw invalid();
                        var usage = event.path("usage");
                        boolean hasCache = usage.hasNonNull("cached_input_tokens");
                        long inputCount = tokens(usage.path("input_tokens"));
                        long outputCount = tokens(usage.path("output_tokens"));
                        long cached = hasCache ? tokens(usage.path("cached_input_tokens")) : 0;
                        Long reasoning = usage.hasNonNull("reasoning_output_tokens")
                                ? tokens(usage.path("reasoning_output_tokens")) : null;
                        if (cached > inputCount || reasoning != null && reasoning > outputCount) throw invalid();
                        result = new Reply(message, inputCount, outputCount, cached, reasoning, hasCache);
                    }
                    default -> throw invalid();
                }
            }
            if (b < 0) break;
        }
        if (result == null) throw invalid();
        return result;
    }

    private static long tokens(JsonNode n) throws IOException {
        if (!n.isIntegralNumber() || !n.canConvertToLong() || n.longValue() < 0) throw invalid();
        return n.longValue();
    }

    private static IOException invalid() { return new IOException("CODEX_CLI_INVALID_REPLY"); }
}

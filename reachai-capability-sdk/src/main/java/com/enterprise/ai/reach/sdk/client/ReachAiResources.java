package com.enterprise.ai.reach.sdk.client;

import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** A thread-safe Java 8 client for resource aliases granted to the calling project. */
public final class ReachAiResources {
    private final Supplier<ReachAiClientConfig> configuration;
    private final Transport transport;
    private final ObjectMapper json = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public ReachAiResources(ReachAiClientConfig config) {
        this(() -> config, ReachAiResources::post);
    }

    /** Supports rotated credentials and the host application's HTTP transport. */
    public ReachAiResources(Supplier<ReachAiClientConfig> configuration, Transport transport) {
        this.configuration = Objects.requireNonNull(configuration, "configuration");
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public String generate(String modelAlias, String prompt) {
        JsonNode output = invoke("model/generate", generation(modelAlias, prompt, "text"));
        if (!output.isTextual()) throw new IllegalStateException("Expected a text response");
        return output.textValue();
    }

    /** Describe the expected fields in the prompt. The caller can validate the resulting DTO's business rules. */
    public <T> T generateJson(String modelAlias, String prompt, Class<T> type) {
        Objects.requireNonNull(type, "type");
        JsonNode output = invoke("model/generate", generation(modelAlias, prompt, "json"));
        if (!output.isObject()) throw new IllegalStateException("Expected a JSON object");
        try {
            return json.treeToValue(output, type);
        } catch (IOException invalid) {
            throw new IllegalStateException("Model output does not match the requested type", invalid);
        }
    }

    public List<Evidence> search(String knowledgeAlias, String query, int topK) {
        Map<String, Object> input = new LinkedHashMap<String, Object>();
        input.put("alias", knowledgeAlias);
        input.put("query", query);
        input.put("topK", topK);
        JsonNode output = invoke("knowledge/search", input);
        if (!output.isArray()) throw new IllegalStateException("Expected a knowledge evidence list");
        return json.convertValue(output, json.getTypeFactory().constructCollectionType(List.class, Evidence.class));
    }

    private static Map<String, Object> generation(String alias, String prompt, String format) {
        Map<String, Object> input = new LinkedHashMap<String, Object>();
        input.put("alias", alias);
        input.put("prompt", prompt);
        input.put("format", format);
        return input;
    }

    private JsonNode invoke(String operation, Map<String, Object> input) {
        ReachAiClientConfig config = Objects.requireNonNull(configuration.get(), "ReachAI configuration");
        if (!config.getProjectCode().matches("[a-z0-9][a-z0-9_-]{0,95}")) {
            throw new IllegalArgumentException("Invalid ReachAI project code");
        }
        String path = "/api/project-resources/" + config.getProjectCode() + "/" + operation;
        try {
            byte[] body = json.writeValueAsBytes(input);
            Map<String, String> headers = ReachAiProjectRequestSigner.sign(config.getAppKey(), config.getAppSecret(),
                    config.getProjectCode(), "POST", path, body).toHttpHeaders();
            JsonNode result = json.readTree(transport.post(config.getEndpoint() + path, headers, body));
            if (result == null || !result.path("code").isInt() || result.path("code").intValue() != 200
                    || !result.hasNonNull("data")) {
                throw new IllegalStateException("Unsuccessful or missing ReachAI resource result");
            }
            return result.get("data");
        } catch (IOException failed) {
            throw new IllegalStateException("ReachAI resource request failed", failed);
        }
    }

    @FunctionalInterface
    public interface Transport {
        String post(String url, Map<String, String> headers, byte[] body) throws IOException;
    }

    private static String post(String url, Map<String, String> headers, byte[] body) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(120000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "application/json");
            headers.forEach(connection::setRequestProperty);
            try (OutputStream stream = connection.getOutputStream()) {
                stream.write(body);
            }
            int status = connection.getResponseCode();
            if (status != 200) {
                String errorDetail = readBoundedError(connection.getErrorStream());
                String suffix = errorDetail.isEmpty() ? "" : ": " + errorDetail;
                throw new IOException("ReachAI resource request returned HTTP " + status + suffix);
            }
            try (InputStream stream = connection.getInputStream()) {
                ByteArrayOutputStream result = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int count;
                while ((count = stream.read(buffer)) != -1) {
                    if (result.size() + count > 256 * 1024) throw new IOException("Resource response too large");
                    result.write(buffer, 0, count);
                }
                return new String(result.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String readBoundedError(InputStream errorStream) {
        if (errorStream == null) return "";
        try (InputStream stream = errorStream) {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = stream.read(buffer)) != -1 && result.size() < 4096) {
                int toWrite = Math.min(count, 4096 - result.size());
                result.write(buffer, 0, toWrite);
            }
            String text = new String(result.toByteArray(), StandardCharsets.UTF_8)
                    .replace('\r', ' ').replace('\n', ' ').trim();
            return text.length() > 512 ? text.substring(0, 512) + "..." : text;
        } catch (IOException ignored) {
            return "";
        }
    }

    public static final class Evidence {
        private final String chunkId;
        private final String fileId;
        private final String title;
        private final Float score;
        private final String content;

        @JsonCreator
        public Evidence(@JsonProperty("chunkId") String chunkId, @JsonProperty("fileId") String fileId,
                        @JsonProperty("title") String title, @JsonProperty("score") Float score,
                        @JsonProperty("content") String content) {
            this.chunkId = chunkId;
            this.fileId = fileId;
            this.title = title;
            this.score = score;
            this.content = content;
        }

        public String getChunkId() { return chunkId; }
        public String getFileId() { return fileId; }
        public String getTitle() { return title; }
        public Float getScore() { return score; }
        public String getContent() { return content; }
    }
}

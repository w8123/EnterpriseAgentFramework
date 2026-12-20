package com.enterprise.ai.reach.sdk.client;

import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import com.enterprise.ai.reach.sdk.workflow.WorkflowSchemas;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Thread-safe Java 8 client for resource aliases granted to the calling project.
 *
 * <p>Supports one-shot generation, multi-turn chat, SSE token/reasoning/tool-call streaming,
 * JSON Schema-validated structured output with automatic self-repair retries, function-calling tools,
 * vision image inputs, embeddings, reranking, and authorized local knowledge retrieval.</p>
 */
public final class ReachAiResources {

    private static final int MAX_JSON_RESPONSE_BYTES = 1024 * 1024;

    private final Supplier<ReachAiClientConfig> configuration;
    private final Transport transport;
    private final StreamTransport streamTransport;
    private final ObjectMapper json = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final ObjectMapper lenientJson = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public ReachAiResources(ReachAiClientConfig config) {
        this(() -> config, ReachAiResources::post, ReachAiResources::defaultStream);
    }

    /** Supports rotated credentials and the host application's HTTP transport. */
    public ReachAiResources(Supplier<ReachAiClientConfig> configuration, Transport transport) {
        this(configuration, transport, ReachAiResources::defaultStream);
    }

    public ReachAiResources(Supplier<ReachAiClientConfig> configuration,
                            Transport transport,
                            StreamTransport streamTransport) {
        this.configuration = Objects.requireNonNull(configuration, "configuration");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.streamTransport = streamTransport == null ? ReachAiResources::defaultStream : streamTransport;
    }

    public JsonNode listAvailableModels() {
        return invoke("model/capabilities", java.util.Collections.<String, Object>emptyMap());
    }

    public JsonNode getModelCapabilities(String alias) {
        return invoke("model/capabilities", java.util.Collections.<String, Object>singletonMap("alias", requireAlias(alias)));
    }

    public String uploadModelFile(String alias, byte[] bytes, String mimeType) {
        if (bytes == null || bytes.length == 0 || bytes.length > 8 * 1024 * 1024) throw new IllegalArgumentException("Expected file up to 8 MiB");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("alias", requireAlias(alias));
        body.put("mimeType", mimeType);
        body.put("data", java.util.Base64.getEncoder().encodeToString(bytes));
        String ref = invoke("model/files", body).path("fileRef").asText("");
        if (!ref.startsWith("reachai-media://")) throw new IllegalStateException("Invalid file reference");
        return ref;
    }

    public JsonNode media(String alias, String operation, Map<String, Object> options) {
        Map<String, Object> input = new LinkedHashMap<>(options);
        input.put("alias", requireAlias(alias));
        input.put("operation", operation);
        return invoke("model/media", input);
    }

    public JsonNode ocr(String alias, String fileRef) {
        return media(alias, "OCR", java.util.Collections.<String, Object>singletonMap("fileRef", fileRef));
    }

    public JsonNode transcribe(String alias, String fileRef) {
        return media(alias, "ASR", java.util.Collections.<String, Object>singletonMap("fileRef", fileRef));
    }

    public byte[] synthesizeSpeech(String alias, String text, String voice) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", text);
        if (voice!=null) body.put("voice", voice);
        String data = media(alias, "TTS", body).path("data").asText("");
        if (data.isEmpty()) throw new IllegalStateException("Missing audio data");
        return java.util.Base64.getDecoder().decode(data);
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

    /** Multi-turn chat completion with default options. */
    public ChatCompletion chat(String modelAlias, List<ChatMessage> messages) {
        return chat(modelAlias, messages, ChatOptions.defaults());
    }

    /** Multi-turn chat completion supporting tools, vision, temperature/tokens, and JSON Schema validation. */
    public ChatCompletion chat(String modelAlias, List<ChatMessage> messages, ChatOptions options) {
        Map<String, Object> body = buildChatPayload(modelAlias, messages, options);
        JsonNode data = invoke("model/chat", body);
        return parseChatCompletion(data);
    }

    /**
     * Derives a strict JSON Schema from {@code outputType}, runs chat completion with server-side
     * schema validation + automatic self-repair retry, and binds the result to {@code outputType}.
     */
    public <T> T chatStructured(String modelAlias, List<ChatMessage> messages, Class<T> outputType) {
        return chatStructured(modelAlias, messages, outputType, ChatOptions.defaults());
    }

    public <T> T chatStructured(String modelAlias,
                                List<ChatMessage> messages,
                                Class<T> outputType,
                                ChatOptions baseOptions) {
        Objects.requireNonNull(outputType, "outputType");
        Map<String, Object> schema = WorkflowSchemas.describe(outputType, true);
        ChatOptions effective = (baseOptions == null ? ChatOptions.defaults() : baseOptions.copy())
                .responseFormat("json_schema")
                .jsonSchema(schema);
        if (effective.getSchemaRepairRetries() == null) {
            effective.schemaRepairRetries(Integer.valueOf(1));
        }
        ChatCompletion completion = chat(modelAlias, messages, effective);
        return completion.structuredAs(outputType);
    }

    /** Streams incremental content, reasoning, tool_call, and usage SSE frames in real time. */
    public void streamChat(String modelAlias,
                           List<ChatMessage> messages,
                           ChatOptions options,
                           ChatStreamListener listener) {
        Objects.requireNonNull(listener, "listener");
        ReachAiClientConfig config = requireConfig();
        String path = "/api/project-resources/" + config.getProjectCode() + "/model/chat/stream";
        Map<String, Object> payload = buildChatPayload(modelAlias, messages, options);
        try {
            byte[] body = json.writeValueAsBytes(payload);
            Map<String, String> headers = ReachAiProjectRequestSigner.sign(
                    config.getAppKey(), config.getAppSecret(), config.getProjectCode(), "POST", path, body)
                    .toHttpHeaders();
            streamTransport.stream(config.getEndpoint() + path, headers, body,
                    (eventName, data) -> dispatchChatStreamEvent(eventName, data, listener));
        } catch (IOException failed) {
            throw new IllegalStateException("ReachAI chat stream failed", failed);
        }
    }

    /** Computes dense vector embeddings using an authorized EMBEDDING model alias. */
    public EmbeddingResult embed(String modelAlias, List<String> texts) {
        return embed(modelAlias, texts, null);
    }

    /** Computes dense vector embeddings with ordered fallback aliases on transient failures. */
    public EmbeddingResult embed(String modelAlias, List<String> texts, List<String> fallbackAliases) {
        if (texts == null || texts.isEmpty()) {
            throw new IllegalArgumentException("texts must not be empty");
        }
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("alias", requireAlias(modelAlias));
        if (fallbackAliases != null && !fallbackAliases.isEmpty()) {
            body.put("fallbackAliases", normalizeAliases(fallbackAliases));
        }
        body.put("texts", new ArrayList<String>(texts));
        JsonNode data = invoke("model/embed", body);
        try {
            return lenientJson.treeToValue(data, EmbeddingResult.class);
        } catch (IOException ex) {
            throw new IllegalStateException("Invalid embedding response", ex);
        }
    }

    /** Convenience single-text embedding helper. */
    public List<Float> embedOne(String modelAlias, String text) {
        EmbeddingResult res = embed(modelAlias, Collections.singletonList(text));
        if (res == null || res.getEmbeddings() == null || res.getEmbeddings().isEmpty()) {
            throw new IllegalStateException("Embedding response contained no vectors");
        }
        return res.getEmbeddings().get(0);
    }

    /** Reranks candidate documents against a query using an authorized RERANKER model alias. */
    public List<RerankItem> rerank(String modelAlias, String query, List<String> documents, Integer topN) {
        return rerank(modelAlias, query, documents, topN, null);
    }

    /** Reranks candidate documents with ordered fallback aliases on transient failures. */
    public List<RerankItem> rerank(String modelAlias,
                                   String query,
                                   List<String> documents,
                                   Integer topN,
                                   List<String> fallbackAliases) {
        if (query == null || query.trim().isEmpty()) {
            throw new IllegalArgumentException("query is required");
        }
        if (documents == null || documents.isEmpty()) {
            throw new IllegalArgumentException("documents must not be empty");
        }
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("alias", requireAlias(modelAlias));
        if (fallbackAliases != null && !fallbackAliases.isEmpty()) {
            body.put("fallbackAliases", normalizeAliases(fallbackAliases));
        }
        body.put("query", query);
        body.put("documents", new ArrayList<String>(documents));
        if (topN != null) {
            body.put("topN", topN);
        }
        JsonNode data = invoke("model/rerank", body);
        JsonNode resultsNode = data != null && data.isObject() ? data.get("results") : null;
        if (resultsNode == null || !resultsNode.isArray()) {
            throw new IllegalStateException("Expected rerank results array");
        }
        return lenientJson.convertValue(resultsNode,
                lenientJson.getTypeFactory().constructCollectionType(List.class, RerankItem.class));
    }

    /** Loads a versioned prompt template by explicit version number or environment label (e.g. {@code production}). */
    public PromptTemplateView getPrompt(String promptKey, Integer version, String label) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("promptKey", requirePromptKey(promptKey));
        if (version != null) body.put("version", version);
        if (label != null && !label.trim().isEmpty()) body.put("label", label.trim());
        JsonNode data = invoke("prompts/get", body);
        try {
            return lenientJson.treeToValue(data, PromptTemplateView.class);
        } catch (IOException ex) {
            throw new IllegalStateException("Invalid prompt template JSON", ex);
        }
    }

    /** Renders a versioned prompt template against typed variables using Control's Prompt Registry. */
    public RenderedPrompt renderPrompt(String promptKey,
                                       Map<String, Object> variables,
                                       Integer version,
                                       String label) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("promptKey", requirePromptKey(promptKey));
        if (version != null) body.put("version", version);
        if (label != null && !label.trim().isEmpty()) body.put("label", label.trim());
        if (variables != null) body.put("variables", variables);
        JsonNode data = invoke("prompts/render", body);
        try {
            return lenientJson.treeToValue(data, RenderedPrompt.class);
        } catch (IOException ex) {
            throw new IllegalStateException("Invalid rendered prompt JSON", ex);
        }
    }

    public List<Evidence> search(String knowledgeAlias, String query, int topK) {
        return search(knowledgeAlias, query, topK, null, null);
    }

    public List<Evidence> search(String knowledgeAlias,
                                 String query,
                                 int topK,
                                 List<String> queries,
                                 Integer contextWindowChunks) {
        Map<String, Object> input = new LinkedHashMap<String, Object>();
        input.put("alias", knowledgeAlias);
        input.put("query", query);
        input.put("topK", topK);
        if (queries != null && !queries.isEmpty()) {
            input.put("queries", new ArrayList<String>(queries));
        }
        if (contextWindowChunks != null) {
            input.put("contextWindowChunks", contextWindowChunks);
        }
        JsonNode output = invoke("knowledge/search", input);
        if (!output.isArray()) throw new IllegalStateException("Expected a knowledge evidence list");
        return lenientJson.convertValue(output, lenientJson.getTypeFactory().constructCollectionType(List.class, Evidence.class));
    }

    /** Writes or updates a structured entity item in the project-isolated {@code ReachStore}. */
    public StoreItem storePut(List<String> namespace, String key, Map<String, Object> value) {
        return storePut(namespace, key, value, null);
    }

    /** Writes or updates a structured entity item in {@code ReachStore} with indexing/embedding/TTL options. */
    public StoreItem storePut(List<String> namespace,
                              String key,
                              Map<String, Object> value,
                              StorePutOptions options) {
        List<String> ns = requireNamespace(namespace, false);
        String itemKey = requireStoreKey(key);
        if (value == null) {
            throw new IllegalArgumentException("Store value must not be null");
        }
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("namespace", ns);
        body.put("key", itemKey);
        body.put("value", new LinkedHashMap<String, Object>(value));
        if (options != null) {
            if (options.getIndexText() != null) body.put("indexText", options.getIndexText());
            if (options.getEmbeddingAlias() != null) body.put("embeddingAlias", requireAlias(options.getEmbeddingAlias()));
            if (options.getTtlSeconds() != null) body.put("ttlSeconds", options.getTtlSeconds());
        }
        JsonNode data = invoke("store/put", body);
        try {
            return lenientJson.treeToValue(data, StoreItem.class);
        } catch (IOException ex) {
            throw new IllegalStateException("Invalid store item JSON", ex);
        }
    }

    /** Reads a structured entity item from {@code ReachStore}, returning {@code null} when absent or expired. */
    public StoreItem storeGet(List<String> namespace, String key) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("namespace", requireNamespace(namespace, false));
        body.put("key", requireStoreKey(key));
        JsonNode data = invoke("store/get", body);
        if (!data.path("found").asBoolean(false) || !data.hasNonNull("item")) {
            return null;
        }
        try {
            return lenientJson.treeToValue(data.get("item"), StoreItem.class);
        } catch (IOException ex) {
            throw new IllegalStateException("Invalid store item JSON", ex);
        }
    }

    /** Deletes an item from {@code ReachStore}, returning {@code true} if an active or stored entry was removed. */
    public boolean storeDelete(List<String> namespace, String key) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("namespace", requireNamespace(namespace, false));
        body.put("key", requireStoreKey(key));
        JsonNode data = invoke("store/delete", body);
        return data.path("deleted").asBoolean(false);
    }

    /** Searches {@code ReachStore} by namespace prefix, metadata filter, lexical query, or semantic vector alias. */
    public List<StoreSearchHit> storeSearch(StoreSearchOptions options) {
        StoreSearchOptions opts = options == null ? StoreSearchOptions.defaults() : options;
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        if (opts.getNamespacePrefix() != null && !opts.getNamespacePrefix().isEmpty()) {
            body.put("namespacePrefix", requireNamespace(opts.getNamespacePrefix(), true));
        }
        if (opts.getQuery() != null && !opts.getQuery().trim().isEmpty()) {
            body.put("query", opts.getQuery().trim());
        }
        if (opts.getFilter() != null && !opts.getFilter().isEmpty()) {
            body.put("filter", new LinkedHashMap<String, Object>(opts.getFilter()));
        }
        if (opts.getEmbeddingAlias() != null) {
            body.put("embeddingAlias", requireAlias(opts.getEmbeddingAlias()));
        }
        if (opts.getLimit() != null) {
            body.put("limit", opts.getLimit());
        }
        JsonNode data = invoke("store/search", body);
        if (!data.isArray()) {
            throw new IllegalStateException("Expected a store search hit list");
        }
        return lenientJson.convertValue(data,
                lenientJson.getTypeFactory().constructCollectionType(List.class, StoreSearchHit.class));
    }

    /** Lists active namespaces and item counts in {@code ReachStore}. */
    public List<StoreNamespaceSummary> storeNamespaces(List<String> prefix, Integer maxDepth, Integer limit) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        if (prefix != null && !prefix.isEmpty()) {
            body.put("prefix", requireNamespace(prefix, true));
        }
        if (maxDepth != null) {
            body.put("maxDepth", maxDepth);
        }
        if (limit != null) {
            body.put("limit", limit);
        }
        JsonNode data = invoke("store/namespaces", body);
        if (!data.isArray()) {
            throw new IllegalStateException("Expected a store namespace summary list");
        }
        return lenientJson.convertValue(data,
                lenientJson.getTypeFactory().constructCollectionType(List.class, StoreNamespaceSummary.class));
    }

    private Map<String, Object> buildChatPayload(String modelAlias, List<ChatMessage> messages, ChatOptions options) {
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("messages must not be empty");
        }
        ChatOptions opts = options == null ? ChatOptions.defaults() : options;
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("alias", requireAlias(modelAlias));
        List<Map<String, Object>> wireMessages = new ArrayList<Map<String, Object>>(messages.size());
        for (ChatMessage msg : messages) {
            Objects.requireNonNull(msg, "message");
            wireMessages.add(msg.toWireMap());
        }
        body.put("messages", wireMessages);
        if (opts.getTemperature() != null) body.put("temperature", opts.getTemperature());
        if (opts.getTopP() != null) body.put("topP", opts.getTopP());
        if (opts.getMaxTokens() != null) body.put("maxTokens", opts.getMaxTokens());
        if (opts.getSeed() != null) body.put("seed", opts.getSeed());
        if (opts.getStop() != null && !opts.getStop().isEmpty()) body.put("stop", opts.getStop());
        if (opts.getTools() != null && !opts.getTools().isEmpty()) {
            List<Map<String, Object>> wireTools = new ArrayList<Map<String, Object>>(opts.getTools().size());
            for (ToolDefinition tool : opts.getTools()) {
                wireTools.add(tool.toOpenAiToolMap());
            }
            body.put("tools", wireTools);
        }
        if (opts.getToolChoice() != null) body.put("toolChoice", opts.getToolChoice());
        if (opts.getResponseFormat() != null) body.put("responseFormat", opts.getResponseFormat());
        if (opts.getJsonSchema() != null) body.put("jsonSchema", opts.getJsonSchema());
        if (opts.getStrictJsonSchema() != null) body.put("strictJsonSchema", opts.getStrictJsonSchema());
        if (opts.getSchemaRepairRetries() != null) body.put("schemaRepairRetries", opts.getSchemaRepairRetries());
        if (opts.getFallbackAliases() != null && !opts.getFallbackAliases().isEmpty()) {
            body.put("fallbackAliases", opts.getFallbackAliases());
        }
        return body;
    }

    private ChatCompletion parseChatCompletion(JsonNode data) {
        if (data == null || !data.isObject()) {
            throw new IllegalStateException("Expected chat completion JSON object");
        }
        String content = data.hasNonNull("content") ? data.get("content").asText() : "";
        JsonNode structured = data.has("structuredOutput") && !data.get("structuredOutput").isNull()
                ? data.get("structuredOutput") : null;
        String reasoning = data.hasNonNull("reasoningContent") ? data.get("reasoningContent").asText() : null;
        String finishReason = data.hasNonNull("finishReason") ? data.get("finishReason").asText() : null;
        String model = data.hasNonNull("model") ? data.get("model").asText() : null;
        String provider = data.hasNonNull("provider") ? data.get("provider").asText() : null;
        int repairAttempts = data.path("schemaRepairAttempts").asInt(0);
        TokenUsage usage = null;
        if (data.has("usage") && data.get("usage").isObject()) {
            JsonNode u = data.get("usage");
            Integer reasoningToks = u.hasNonNull("reasoningTokens") ? Integer.valueOf(u.get("reasoningTokens").asInt()) : null;
            usage = new TokenUsage(
                    u.path("promptTokens").asInt(0),
                    u.path("completionTokens").asInt(0),
                    u.path("totalTokens").asInt(0),
                    reasoningToks);
        }
        List<ToolCall> toolCalls = new ArrayList<ToolCall>();
        if (data.has("toolCalls") && data.get("toolCalls").isArray()) {
            for (JsonNode tc : data.get("toolCalls")) {
                String id = tc.hasNonNull("id") ? tc.get("id").asText() : null;
                String type = tc.hasNonNull("type") ? tc.get("type").asText() : "function";
                JsonNode fn = tc.path("function");
                String name = fn.hasNonNull("name") ? fn.get("name").asText() : "";
                String args = fn.hasNonNull("arguments") ? fn.get("arguments").asText() : "{}";
                toolCalls.add(new ToolCall(id, type, name, args));
            }
        }
        return new ChatCompletion(content, structured, reasoning, finishReason, model, provider,
                usage, toolCalls, repairAttempts, lenientJson);
    }

    private void dispatchChatStreamEvent(String eventName, String rawData, ChatStreamListener listener) {
        if (rawData == null || rawData.trim().isEmpty()) {
            return;
        }
        try {
            JsonNode node = lenientJson.readTree(rawData);
            String type = node.hasNonNull("type") ? node.get("type").asText() : eventName;
            if ("content.delta".equals(type)) {
                listener.onContentDelta(node.path("text").asText(""));
            } else if ("reasoning.delta".equals(type)) {
                listener.onReasoningDelta(node.path("text").asText(""));
            } else if ("tool_call.delta".equals(type)) {
                JsonNode tc = node.path("toolCall");
                listener.onToolCallDelta(
                        tc.path("index").asInt(0),
                        tc.hasNonNull("id") ? tc.get("id").asText() : null,
                        tc.hasNonNull("name") ? tc.get("name").asText() : null,
                        tc.hasNonNull("arguments") ? tc.get("arguments").asText() : null);
            } else if ("usage".equals(type) && node.has("usage") && node.get("usage").isObject()) {
                JsonNode u = node.get("usage");
                Integer reasoningToks = u.hasNonNull("reasoningTokens")
                        ? Integer.valueOf(u.get("reasoningTokens").asInt()) : null;
                listener.onUsage(new TokenUsage(
                        u.path("promptTokens").asInt(0),
                        u.path("completionTokens").asInt(0),
                        u.path("totalTokens").asInt(0),
                        reasoningToks));
            } else if ("completed".equals(type)) {
                listener.onCompleted(node.hasNonNull("finishReason") ? node.get("finishReason").asText() : null);
            } else if ("error".equals(type)) {
                listener.onError(
                        node.hasNonNull("code") ? node.get("code").asText() : "MODEL_STREAM_ERROR",
                        node.path("message").asText("Model stream failed"));
            }
        } catch (IOException parseFailure) {
            listener.onError("STREAM_PARSE_ERROR", parseFailure.getMessage());
        }
    }

    private static String requireAlias(String alias) {
        if (alias == null || !alias.trim().matches("[a-z][a-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("Invalid ReachAI resource alias: " + alias);
        }
        return alias.trim();
    }

    private static List<String> normalizeAliases(List<String> aliases) {
        List<String> out = new ArrayList<String>(aliases.size());
        for (String a : aliases) {
            if (a != null && !a.trim().isEmpty()) {
                out.add(requireAlias(a));
            }
        }
        return out;
    }

    private static String requirePromptKey(String promptKey) {
        if (promptKey == null || !promptKey.trim().matches("[a-z0-9][a-z0-9._-]{0,95}")) {
            throw new IllegalArgumentException("Invalid ReachAI promptKey: " + promptKey);
        }
        return promptKey.trim();
    }

    private static List<String> requireNamespace(List<String> namespace, boolean allowEmpty) {
        if (namespace == null || namespace.isEmpty()) {
            if (allowEmpty) {
                return Collections.emptyList();
            }
            throw new IllegalArgumentException("Store namespace must not be empty");
        }
        if (namespace.size() > 6) {
            throw new IllegalArgumentException("Store namespace depth cannot exceed 6");
        }
        List<String> normalized = new ArrayList<String>(namespace.size());
        for (String seg : namespace) {
            if (seg == null || !seg.trim().matches("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}") || seg.contains("..")) {
                throw new IllegalArgumentException("Invalid store namespace segment: " + seg);
            }
            normalized.add(seg.trim());
        }
        return normalized;
    }

    private static String requireStoreKey(String key) {
        if (key == null || !key.trim().matches("[A-Za-z0-9_][A-Za-z0-9_.:@-]{0,127}")) {
            throw new IllegalArgumentException("Invalid store key: " + key);
        }
        return key.trim();
    }

    private ReachAiClientConfig requireConfig() {
        ReachAiClientConfig config = Objects.requireNonNull(configuration.get(), "ReachAI configuration");
        if (!config.getProjectCode().matches("[a-z0-9][a-z0-9_-]{0,95}")) {
            throw new IllegalArgumentException("Invalid ReachAI project code");
        }
        return config;
    }

    private static Map<String, Object> generation(String alias, String prompt, String format) {
        Map<String, Object> input = new LinkedHashMap<String, Object>();
        input.put("alias", alias);
        input.put("prompt", prompt);
        input.put("format", format);
        return input;
    }

    private JsonNode invoke(String operation, Map<String, Object> input) {
        ReachAiClientConfig config = requireConfig();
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

    @FunctionalInterface
    public interface SseEventConsumer {
        void onEvent(String eventName, String data);
    }

    @FunctionalInterface
    public interface StreamTransport {
        void stream(String url, Map<String, String> headers, byte[] body, SseEventConsumer consumer) throws IOException;
    }

    public interface ChatStreamListener {
        default void onContentDelta(String text) { }
        default void onReasoningDelta(String text) { }
        default void onToolCallDelta(int index, String id, String nameDelta, String argumentsDelta) { }
        default void onUsage(TokenUsage usage) { }
        default void onCompleted(String finishReason) { }
        default void onError(String code, String message) { }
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
                    if (result.size() + count > (url.endsWith("/model/media") ? 16 * MAX_JSON_RESPONSE_BYTES : MAX_JSON_RESPONSE_BYTES)) throw new IOException("Resource response too large");
                    result.write(buffer, 0, count);
                }
                return new String(result.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static void defaultStream(String url, Map<String, String> headers, byte[] body, SseEventConsumer consumer)
            throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(300000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "text/event-stream");
            headers.forEach(connection::setRequestProperty);
            try (OutputStream stream = connection.getOutputStream()) {
                stream.write(body);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                String errorDetail = readBoundedError(connection.getErrorStream());
                String suffix = errorDetail.isEmpty() ? "" : ": " + errorDetail;
                throw new IOException("ReachAI chat stream returned HTTP " + status + suffix);
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                String eventName = "message";
                StringBuilder data = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (data.length() > 0) {
                            consumer.onEvent(eventName, data.toString());
                            data.setLength(0);
                        }
                        eventName = "message";
                        continue;
                    }
                    if (line.startsWith(":")) {
                        continue;
                    }
                    if (line.startsWith("event:")) {
                        eventName = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        if (data.length() > 0) data.append('\n');
                        String piece = line.substring(5);
                        data.append(piece.startsWith(" ") ? piece.substring(1) : piece);
                    }
                }
                if (data.length() > 0) {
                    consumer.onEvent(eventName, data.toString());
                }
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

    // ---------------- Developer Model & RAG DTOs ----------------

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static final class ChatMessage {
        private final String role;
        private final String content;
        private final String reasoningContent;
        private final List<ToolCall> toolCalls;
        private final String toolCallId;
        private final String name;
        private final List<String> imageUrls;

        private ChatMessage(String role,
                            String content,
                            String reasoningContent,
                            List<ToolCall> toolCalls,
                            String toolCallId,
                            String name,
                            List<String> imageUrls) {
            this.role = Objects.requireNonNull(role, "role");
            this.content = content;
            this.reasoningContent = reasoningContent;
            this.toolCalls = toolCalls == null ? null : Collections.unmodifiableList(new ArrayList<ToolCall>(toolCalls));
            this.toolCallId = toolCallId;
            this.name = name;
            this.imageUrls = imageUrls == null ? null : Collections.unmodifiableList(new ArrayList<String>(imageUrls));
        }

        public static ChatMessage of(String role, String content) {
            String normalizedRole = (role == null || role.trim().isEmpty()) ? "user" : role.trim();
            return new ChatMessage(normalizedRole, content == null ? "" : content, null, null, null, null, null);
        }

        public static ChatMessage system(String content) {
            return new ChatMessage("system", Objects.requireNonNull(content, "content"), null, null, null, null, null);
        }

        public static ChatMessage user(String content) {
            return new ChatMessage("user", Objects.requireNonNull(content, "content"), null, null, null, null, null);
        }

        public static ChatMessage userWithImages(String content, List<String> imageUrls) {
            return new ChatMessage("user", content, null, null, null, null, imageUrls);
        }

        public static ChatMessage assistant(String content) {
            return new ChatMessage("assistant", content, null, null, null, null, null);
        }

        public static ChatMessage assistantToolCalls(String content, List<ToolCall> toolCalls, String reasoningContent) {
            return new ChatMessage("assistant", content, reasoningContent, toolCalls, null, null, null);
        }

        public static ChatMessage toolResult(String toolCallId, String name, String content) {
            return new ChatMessage("tool", Objects.requireNonNull(content, "content"), null, null,
                    Objects.requireNonNull(toolCallId, "toolCallId"), name, null);
        }

        public String getRole() { return role; }
        public String getContent() { return content; }
        public String getReasoningContent() { return reasoningContent; }
        public List<ToolCall> getToolCalls() { return toolCalls; }
        public String getToolCallId() { return toolCallId; }
        public String getName() { return name; }
        public List<String> getImageUrls() { return imageUrls; }

        Map<String, Object> toWireMap() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("role", role);
            if (content != null) map.put("content", content);
            if (reasoningContent != null) map.put("reasoningContent", reasoningContent);
            if (toolCalls != null && !toolCalls.isEmpty()) {
                List<Map<String, Object>> wireCalls = new ArrayList<Map<String, Object>>(toolCalls.size());
                for (ToolCall tc : toolCalls) {
                    wireCalls.add(tc.toOpenAiMap());
                }
                map.put("toolCalls", wireCalls);
            }
            if (toolCallId != null) map.put("toolCallId", toolCallId);
            if (name != null) map.put("name", name);
            if (imageUrls != null && !imageUrls.isEmpty()) map.put("imageUrls", imageUrls);
            return map;
        }
    }

    public static final class ToolDefinition {
        private final String name;
        private final String description;
        private final Map<String, Object> parameters;

        public ToolDefinition(String name, String description, Map<String, Object> parameters) {
            if (name == null || name.trim().isEmpty()) {
                throw new IllegalArgumentException("Tool name is required");
            }
            this.name = name.trim();
            this.description = description == null ? "" : description.trim();
            this.parameters = parameters == null
                    ? Collections.<String, Object>singletonMap("type", "object")
                    : new LinkedHashMap<String, Object>(parameters);
        }

        public static ToolDefinition function(String name, String description, Map<String, Object> parameters) {
            return new ToolDefinition(name, description, parameters);
        }

        public static ToolDefinition fromInputType(String name, String description, Class<?> inputType) {
            return new ToolDefinition(name, description, WorkflowSchemas.describe(Objects.requireNonNull(inputType), true));
        }

        public String getName() { return name; }
        public String getDescription() { return description; }
        public Map<String, Object> getParameters() { return Collections.unmodifiableMap(parameters); }

        Map<String, Object> toOpenAiToolMap() {
            Map<String, Object> fn = new LinkedHashMap<String, Object>();
            fn.put("name", name);
            if (!description.isEmpty()) fn.put("description", description);
            fn.put("parameters", parameters);
            Map<String, Object> wrapper = new LinkedHashMap<String, Object>();
            wrapper.put("type", "function");
            wrapper.put("function", fn);
            return wrapper;
        }
    }

    public static final class ToolCall {
        private final String id;
        private final String type;
        private final String name;
        private final String arguments;

        public ToolCall(String id, String type, String name, String arguments) {
            this.id = id;
            this.type = type == null ? "function" : type;
            this.name = name == null ? "" : name;
            this.arguments = arguments == null ? "{}" : arguments;
        }

        public String getId() { return id; }
        public String getType() { return type; }
        public String getName() { return name; }
        public String getArguments() { return arguments; }

        @SuppressWarnings("unchecked")
        public Map<String, Object> parseArguments() {
            try {
                Map<String, Object> parsed = new ObjectMapper().readValue(arguments, Map.class);
                return parsed == null ? Collections.<String, Object>emptyMap() : parsed;
            } catch (IOException ex) {
                throw new IllegalStateException("Invalid toolCall JSON arguments: " + arguments, ex);
            }
        }

        Map<String, Object> toOpenAiMap() {
            Map<String, Object> fn = new LinkedHashMap<String, Object>();
            fn.put("name", name);
            fn.put("arguments", arguments);
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            if (id != null) map.put("id", id);
            map.put("type", type);
            map.put("function", fn);
            return map;
        }
    }

    public static final class TokenUsage {
        private final int promptTokens;
        private final int completionTokens;
        private final int totalTokens;
        private final Integer reasoningTokens;

        public TokenUsage(int promptTokens, int completionTokens, int totalTokens, Integer reasoningTokens) {
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
            this.totalTokens = totalTokens;
            this.reasoningTokens = reasoningTokens;
        }

        public int getPromptTokens() { return promptTokens; }
        public int getCompletionTokens() { return completionTokens; }
        public int getTotalTokens() { return totalTokens; }
        public Integer getReasoningTokens() { return reasoningTokens; }
    }

    public static final class ChatOptions {
        private Double temperature;
        private Double topP;
        private Integer maxTokens;
        private Long seed;
        private List<String> stop;
        private List<ToolDefinition> tools;
        private Object toolChoice;
        private String responseFormat;
        private Map<String, Object> jsonSchema;
        private Boolean strictJsonSchema;
        private Integer schemaRepairRetries;
        private List<String> fallbackAliases;

        public static ChatOptions defaults() {
            return new ChatOptions();
        }

        public ChatOptions copy() {
            ChatOptions c = new ChatOptions();
            c.temperature = this.temperature;
            c.topP = this.topP;
            c.maxTokens = this.maxTokens;
            c.seed = this.seed;
            c.stop = this.stop == null ? null : new ArrayList<String>(this.stop);
            c.tools = this.tools == null ? null : new ArrayList<ToolDefinition>(this.tools);
            c.toolChoice = this.toolChoice;
            c.responseFormat = this.responseFormat;
            c.jsonSchema = this.jsonSchema == null ? null : new LinkedHashMap<String, Object>(this.jsonSchema);
            c.strictJsonSchema = this.strictJsonSchema;
            c.schemaRepairRetries = this.schemaRepairRetries;
            c.fallbackAliases = this.fallbackAliases == null ? null : new ArrayList<String>(this.fallbackAliases);
            return c;
        }

        public ChatOptions temperature(double temperature) {
            this.temperature = Double.valueOf(temperature);
            return this;
        }

        public ChatOptions topP(double topP) {
            this.topP = Double.valueOf(topP);
            return this;
        }

        public ChatOptions maxTokens(int maxTokens) {
            this.maxTokens = Integer.valueOf(maxTokens);
            return this;
        }

        public ChatOptions seed(long seed) {
            this.seed = Long.valueOf(seed);
            return this;
        }

        public ChatOptions stop(String... stopSequences) {
            this.stop = stopSequences == null ? null : new ArrayList<String>(Arrays.asList(stopSequences));
            return this;
        }

        public ChatOptions tools(List<ToolDefinition> tools) {
            this.tools = tools == null ? null : new ArrayList<ToolDefinition>(tools);
            return this;
        }

        public ChatOptions bindTools(ToolDefinition... tools) {
            this.tools = tools == null ? null : new ArrayList<ToolDefinition>(Arrays.asList(tools));
            return this;
        }

        public ChatOptions toolChoice(Object toolChoice) {
            this.toolChoice = toolChoice;
            return this;
        }

        public ChatOptions responseFormat(String responseFormat) {
            this.responseFormat = responseFormat;
            return this;
        }

        public ChatOptions jsonSchema(Map<String, Object> jsonSchema) {
            this.jsonSchema = jsonSchema == null ? null : new LinkedHashMap<String, Object>(jsonSchema);
            if (this.jsonSchema != null && this.responseFormat == null) {
                this.responseFormat = "json_schema";
            }
            return this;
        }

        public ChatOptions strictJsonSchema(boolean strict) {
            this.strictJsonSchema = Boolean.valueOf(strict);
            return this;
        }

        public ChatOptions schemaRepairRetries(int retries) {
            this.schemaRepairRetries = Integer.valueOf(retries);
            return this;
        }

        /** Ordered fallback model aliases tried automatically on 408/429/5xx/connectivity errors. */
        public ChatOptions fallbackAliases(String... aliases) {
            if (aliases == null || aliases.length == 0) {
                this.fallbackAliases = null;
            } else {
                this.fallbackAliases = normalizeAliases(Arrays.asList(aliases));
            }
            return this;
        }

        public Double getTemperature() { return temperature; }
        public Double getTopP() { return topP; }
        public Integer getMaxTokens() { return maxTokens; }
        public Long getSeed() { return seed; }
        public List<String> getStop() { return stop; }
        public List<ToolDefinition> getTools() { return tools; }
        public Object getToolChoice() { return toolChoice; }
        public String getResponseFormat() { return responseFormat; }
        public Map<String, Object> getJsonSchema() { return jsonSchema; }
        public Boolean getStrictJsonSchema() { return strictJsonSchema; }
        public Integer getSchemaRepairRetries() { return schemaRepairRetries; }
        public List<String> getFallbackAliases() { return fallbackAliases; }
    }

    public static final class ChatCompletion {
        private final String content;
        private final JsonNode structuredOutput;
        private final String reasoningContent;
        private final String finishReason;
        private final String model;
        private final String provider;
        private final TokenUsage usage;
        private final List<ToolCall> toolCalls;
        private final int schemaRepairAttempts;
        private final ObjectMapper mapper;

        ChatCompletion(String content,
                       JsonNode structuredOutput,
                       String reasoningContent,
                       String finishReason,
                       String model,
                       String provider,
                       TokenUsage usage,
                       List<ToolCall> toolCalls,
                       int schemaRepairAttempts,
                       ObjectMapper mapper) {
            this.content = content == null ? "" : content;
            this.structuredOutput = structuredOutput;
            this.reasoningContent = reasoningContent;
            this.finishReason = finishReason;
            this.model = model;
            this.provider = provider;
            this.usage = usage;
            this.toolCalls = toolCalls == null
                    ? Collections.<ToolCall>emptyList()
                    : Collections.unmodifiableList(new ArrayList<ToolCall>(toolCalls));
            this.schemaRepairAttempts = schemaRepairAttempts;
            this.mapper = mapper;
        }

        public String getContent() { return content; }
        public JsonNode getStructuredOutput() { return structuredOutput; }
        public String getReasoningContent() { return reasoningContent; }
        public String getFinishReason() { return finishReason; }
        public String getModel() { return model; }
        public String getProvider() { return provider; }
        public TokenUsage getUsage() { return usage; }
        public List<ToolCall> getToolCalls() { return toolCalls; }
        public int getSchemaRepairAttempts() { return schemaRepairAttempts; }
        public boolean hasToolCalls() { return !toolCalls.isEmpty(); }

        public <T> T structuredAs(Class<T> type) {
            Objects.requireNonNull(type, "type");
            try {
                if (structuredOutput != null && !structuredOutput.isNull()) {
                    return mapper.treeToValue(structuredOutput, type);
                }
                return mapper.readValue(content, type);
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to deserialize structured chat output into " + type.getName(), ex);
            }
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class EmbeddingResult {
        private final String model;
        private final String provider;
        private final int dimension;
        private final List<List<Float>> embeddings;

        @JsonCreator
        public EmbeddingResult(@JsonProperty("model") String model,
                               @JsonProperty("provider") String provider,
                               @JsonProperty("dimension") int dimension,
                               @JsonProperty("embeddings") List<List<Float>> embeddings) {
            this.model = model;
            this.provider = provider;
            this.dimension = dimension;
            this.embeddings = embeddings == null
                    ? Collections.<List<Float>>emptyList()
                    : Collections.unmodifiableList(embeddings);
        }

        public String getModel() { return model; }
        public String getProvider() { return provider; }
        public int getDimension() { return dimension; }
        public List<List<Float>> getEmbeddings() { return embeddings; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class RerankItem {
        private final int index;
        private final float score;
        private final String document;

        @JsonCreator
        public RerankItem(@JsonProperty("index") int index,
                          @JsonProperty("score") float score,
                          @JsonProperty("document") String document) {
            this.index = index;
            this.score = score;
            this.document = document;
        }

        public int getIndex() { return index; }
        public float getScore() { return score; }
        public String getDocument() { return document; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Evidence {
        private final String chunkId;
        private final String fileId;
        private final String title;
        private final Float score;
        private final String content;
        private final String sectionPath;
        private final String parentContext;

        @JsonCreator
        public Evidence(@JsonProperty("chunkId") String chunkId,
                        @JsonProperty("fileId") String fileId,
                        @JsonProperty("title") String title,
                        @JsonProperty("score") Float score,
                        @JsonProperty("content") String content,
                        @JsonProperty("sectionPath") String sectionPath,
                        @JsonProperty("parentContext") String parentContext) {
            this.chunkId = chunkId;
            this.fileId = fileId;
            this.title = title;
            this.score = score;
            this.content = content;
            this.sectionPath = sectionPath;
            this.parentContext = parentContext;
        }

        public Evidence(String chunkId, String fileId, String title, Float score, String content) {
            this(chunkId, fileId, title, score, content, null, null);
        }

        public String getChunkId() { return chunkId; }
        public String getFileId() { return fileId; }
        public String getTitle() { return title; }
        public Float getScore() { return score; }
        public String getContent() { return content; }
        public String getSectionPath() { return sectionPath; }
        public String getParentContext() { return parentContext; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class PromptMessage {
        private String role;
        private String content;

        public PromptMessage() { }

        public PromptMessage(String role, String content) {
            this.role = role;
            this.content = content;
        }

        public String getRole() { return role; }
        public String getContent() { return content; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class PromptTemplateView {
        private String id;
        private String projectCode;
        private String promptKey;
        private String name;
        private String description;
        @JsonProperty("version")
        @JsonAlias({"versionNo"})
        private Integer version;
        @JsonProperty("resolvedLabel")
        @JsonAlias({"label"})
        private String resolvedLabel;
        private Map<String, Integer> labels;
        private String modelAlias;
        private Map<String, Object> modelOptions;
        @JsonProperty("systemTemplate")
        @JsonAlias({"systemPrompt"})
        private String systemTemplate;
        @JsonProperty("userTemplate")
        @JsonAlias({"userPrompt"})
        private String userTemplate;
        private List<PromptMessage> messagesTemplate;
        private Map<String, Object> variablesSchema;
        private Map<String, Object> outputSchema;
        private String commitMessage;
        @JsonProperty("contentDigest")
        @JsonAlias({"digest"})
        private String contentDigest;
        private String createdBy;
        private String createdAt;

        public String getId() { return id; }
        public String getProjectCode() { return projectCode; }
        public String getPromptKey() { return promptKey; }
        public String getName() { return name; }
        public String getDescription() { return description; }
        public Integer getVersion() { return version; }
        public Integer getVersionNo() { return version; }
        public String getResolvedLabel() { return resolvedLabel; }
        public String getLabel() { return resolvedLabel; }
        public Map<String, Integer> getLabels() { return labels; }
        public String getModelAlias() { return modelAlias; }
        public Map<String, Object> getModelOptions() { return modelOptions; }
        public String getSystemTemplate() { return systemTemplate; }
        public String getSystemPrompt() { return systemTemplate; }
        public String getUserTemplate() { return userTemplate; }
        public String getUserPrompt() { return userTemplate; }
        public List<PromptMessage> getMessagesTemplate() { return messagesTemplate; }
        public Map<String, Object> getVariablesSchema() { return variablesSchema; }
        public Map<String, Object> getOutputSchema() { return outputSchema; }
        public String getCommitMessage() { return commitMessage; }
        public String getContentDigest() { return contentDigest; }
        public String getDigest() { return contentDigest; }
        public String getCreatedBy() { return createdBy; }
        public String getCreatedAt() { return createdAt; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class RenderedPrompt {
        private String projectCode;
        private String promptKey;
        @JsonProperty("version")
        @JsonAlias({"versionNo"})
        private Integer version;
        @JsonProperty("resolvedLabel")
        @JsonAlias({"label"})
        private String resolvedLabel;
        private String modelAlias;
        private Map<String, Object> modelOptions;
        private String systemPrompt;
        private String userPrompt;
        private List<PromptMessage> messages;
        private Map<String, Object> resolvedVariables;
        private Map<String, Object> outputSchema;
        @JsonProperty("contentDigest")
        @JsonAlias({"digest"})
        private String contentDigest;

        public String getProjectCode() { return projectCode; }
        public String getPromptKey() { return promptKey; }
        public Integer getVersion() { return version; }
        public Integer getVersionNo() { return version; }
        public String getResolvedLabel() { return resolvedLabel; }
        public String getLabel() { return resolvedLabel; }
        public String getModelAlias() { return modelAlias; }
        public Map<String, Object> getModelOptions() { return modelOptions; }
        public String getSystemPrompt() { return systemPrompt; }
        public String getUserPrompt() { return userPrompt; }
        public List<PromptMessage> getMessages() { return messages; }
        public Map<String, Object> getResolvedVariables() { return resolvedVariables; }
        public Map<String, Object> getOutputSchema() { return outputSchema; }
        public String getContentDigest() { return contentDigest; }
        public String getDigest() { return contentDigest; }

        /** Converts this rendered prompt into {@link ChatMessage} items ready for {@link ReachAiResources#chat}. */
        public List<ChatMessage> toChatMessages() {
            if (messages != null && !messages.isEmpty()) {
                List<ChatMessage> multiTurn = new ArrayList<ChatMessage>(messages.size());
                for (PromptMessage item : messages) {
                    if (item != null && item.getRole() != null && !item.getRole().trim().isEmpty()) {
                        multiTurn.add(ChatMessage.of(item.getRole(), item.getContent()));
                    }
                }
                if (!multiTurn.isEmpty()) {
                    return multiTurn;
                }
            }
            List<ChatMessage> list = new ArrayList<ChatMessage>(2);
            if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
                list.add(ChatMessage.system(systemPrompt));
            }
            if (userPrompt != null && !userPrompt.trim().isEmpty()) {
                list.add(ChatMessage.user(userPrompt));
            }
            return list;
        }
    }

    public static final class StorePutOptions {
        private String indexText;
        private String embeddingAlias;
        private Integer ttlSeconds;

        public static StorePutOptions defaults() {
            return new StorePutOptions();
        }

        public StorePutOptions indexText(String indexText) {
            this.indexText = indexText;
            return this;
        }

        public StorePutOptions embeddingAlias(String embeddingAlias) {
            this.embeddingAlias = embeddingAlias;
            return this;
        }

        public StorePutOptions ttlSeconds(Integer ttlSeconds) {
            this.ttlSeconds = ttlSeconds;
            return this;
        }

        public String getIndexText() { return indexText; }
        public String getEmbeddingAlias() { return embeddingAlias; }
        public Integer getTtlSeconds() { return ttlSeconds; }
    }

    public static final class StoreSearchOptions {
        private List<String> namespacePrefix;
        private String query;
        private Map<String, Object> filter;
        private String embeddingAlias;
        private Integer limit;

        public static StoreSearchOptions defaults() {
            return new StoreSearchOptions();
        }

        public StoreSearchOptions namespacePrefix(List<String> namespacePrefix) {
            this.namespacePrefix = namespacePrefix == null ? null : new ArrayList<String>(namespacePrefix);
            return this;
        }

        public StoreSearchOptions namespacePrefix(String... segments) {
            this.namespacePrefix = segments == null ? null : new ArrayList<String>(Arrays.asList(segments));
            return this;
        }

        public StoreSearchOptions query(String query) {
            this.query = query;
            return this;
        }

        public StoreSearchOptions filter(Map<String, Object> filter) {
            this.filter = filter == null ? null : new LinkedHashMap<String, Object>(filter);
            return this;
        }

        public StoreSearchOptions embeddingAlias(String embeddingAlias) {
            this.embeddingAlias = embeddingAlias;
            return this;
        }

        public StoreSearchOptions limit(Integer limit) {
            this.limit = limit;
            return this;
        }

        public List<String> getNamespacePrefix() { return namespacePrefix; }
        public String getQuery() { return query; }
        public Map<String, Object> getFilter() { return filter; }
        public String getEmbeddingAlias() { return embeddingAlias; }
        public Integer getLimit() { return limit; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class StoreItem {
        private String projectCode;
        private List<String> namespace;
        private String namespacePath;
        private String key;
        private Map<String, Object> value;
        private String contentDigest;
        private String embeddingModel;
        private String expiresAt;
        private String createdAt;
        private String updatedAt;

        public String getProjectCode() { return projectCode; }
        public List<String> getNamespace() { return namespace; }
        public String getNamespacePath() { return namespacePath; }
        public String getKey() { return key; }
        public Map<String, Object> getValue() { return value; }
        public String getContentDigest() { return contentDigest; }
        public String getEmbeddingModel() { return embeddingModel; }
        public String getExpiresAt() { return expiresAt; }
        public String getCreatedAt() { return createdAt; }
        public String getUpdatedAt() { return updatedAt; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class StoreSearchHit {
        private List<String> namespace;
        private String namespacePath;
        private String key;
        private Map<String, Object> value;
        private double score;
        private String matchType;
        private String contentDigest;
        private String expiresAt;
        private String createdAt;
        private String updatedAt;

        public List<String> getNamespace() { return namespace; }
        public String getNamespacePath() { return namespacePath; }
        public String getKey() { return key; }
        public Map<String, Object> getValue() { return value; }
        public double getScore() { return score; }
        public String getMatchType() { return matchType; }
        public String getContentDigest() { return contentDigest; }
        public String getExpiresAt() { return expiresAt; }
        public String getCreatedAt() { return createdAt; }
        public String getUpdatedAt() { return updatedAt; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class StoreNamespaceSummary {
        private List<String> namespace;
        private String namespacePath;
        private long itemCount;
        private String latestUpdatedAt;

        public List<String> getNamespace() { return namespace; }
        public String getNamespacePath() { return namespacePath; }
        public long getItemCount() { return itemCount; }
        public String getLatestUpdatedAt() { return latestUpdatedAt; }
    }
}

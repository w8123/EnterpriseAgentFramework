package com.enterprise.ai.reach.sdk.client;

import com.enterprise.ai.reach.sdk.bizindex.ReachBusinessIndex;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowCall;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowResult;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Unified, thread-safe Java 8 client facade for consuming ReachAI platform capabilities from business code.
 *
 * <p>Converges project-signed resource generation/retrieval ({@link ReachAiResources}), project-signed
 * published Workflow execution ({@link ReachWorkflowClient}), identity-scoped MCP tool/workflow calls
 * ({@link ReachAiPublishedTools}), and published A2A Agent calls ({@link ReachAiPublishedAgent}) behind
 * one auto-configured entry point while preserving full compatibility with each underlying client.</p>
 */
public final class ReachAiClient {

    private final Supplier<ReachAiClientConfig> configuration;
    private final ReachAiResources resources;
    private final ReachWorkflowClient workflows;

    public ReachAiClient(ReachAiClientConfig config) {
        this(() -> Objects.requireNonNull(config, "config"),
                new ReachAiResources(config),
                new ReachWorkflowClient(config));
    }

    public ReachAiClient(Supplier<ReachAiClientConfig> configuration,
                         ReachAiResources resources,
                         ReachWorkflowClient workflows) {
        this.configuration = Objects.requireNonNull(configuration, "configuration");
        this.resources = Objects.requireNonNull(resources, "resources");
        this.workflows = Objects.requireNonNull(workflows, "workflows");
    }

    public static ReachAiClient fromConfig(ReachAiClientConfig config) {
        return new ReachAiClient(config);
    }

    public ReachBusinessIndex businessIndex(String code) {
        return resources.businessIndex(code);
    }

    /** Project-signed access to administrator-granted LLM and local knowledge aliases. */
    public ReachAiResources resources() {
        return resources;
    }

    /** Project-signed execution, streaming, async polling, batching, and signal/resume for published Workflows. */
    public ReachWorkflowClient workflows() {
        return workflows;
    }

    public com.fasterxml.jackson.databind.JsonNode listAvailableModels() {
        return resources.listAvailableModels();
    }

    public com.fasterxml.jackson.databind.JsonNode getModelCapabilities(String alias) {
        return resources.getModelCapabilities(alias);
    }

    public String uploadModelFile(String alias, byte[] bytes, String mimeType) {
        return resources.uploadModelFile(alias, bytes, mimeType);
    }

    public com.fasterxml.jackson.databind.JsonNode ocr(String alias, String fileRef) {
        return resources.ocr(alias, fileRef);
    }

    public com.fasterxml.jackson.databind.JsonNode transcribe(String alias, String fileRef) {
        return resources.transcribe(alias, fileRef);
    }

    public byte[] synthesizeSpeech(String alias, String text, String voice) {
        return resources.synthesizeSpeech(alias, text, voice);
    }

    /** Shorthand for {@link ReachAiResources#generate(String, String)}. */
    public String generate(String modelAlias, String prompt) {
        return resources.generate(modelAlias, prompt);
    }

    /** Shorthand for {@link ReachAiResources#generateJson(String, String, Class)}. */
    public <T> T generateJson(String modelAlias, String prompt, Class<T> type) {
        return resources.generateJson(modelAlias, prompt, type);
    }

    /** Multi-turn chat completion against an authorized project model alias. */
    public ReachAiResources.ChatCompletion chat(String modelAlias, List<ReachAiResources.ChatMessage> messages) {
        return resources.chat(modelAlias, messages);
    }

    /** Multi-turn chat completion with explicit options (tools, temperature, maxTokens, JSON Schema). */
    public ReachAiResources.ChatCompletion chat(String modelAlias,
                                                List<ReachAiResources.ChatMessage> messages,
                                                ReachAiResources.ChatOptions options) {
        return resources.chat(modelAlias, messages, options);
    }

    /** Typed structured chat completion with automatic JSON Schema derivation and self-repair retry. */
    public <T> T chatStructured(String modelAlias,
                                List<ReachAiResources.ChatMessage> messages,
                                Class<T> outputType) {
        return resources.chatStructured(modelAlias, messages, outputType);
    }

    /** Typed structured chat completion with custom options. */
    public <T> T chatStructured(String modelAlias,
                                List<ReachAiResources.ChatMessage> messages,
                                Class<T> outputType,
                                ReachAiResources.ChatOptions options) {
        return resources.chatStructured(modelAlias, messages, outputType, options);
    }

    /** Real-time SSE token, reasoning, and tool-call streaming against an authorized project model alias. */
    public void streamChat(String modelAlias,
                           List<ReachAiResources.ChatMessage> messages,
                           ReachAiResources.ChatOptions options,
                           ReachAiResources.ChatStreamListener listener) {
        resources.streamChat(modelAlias, messages, options, listener);
    }

    /** Computes dense vector embeddings using an authorized EMBEDDING model alias. */
    public ReachAiResources.EmbeddingResult embed(String modelAlias, List<String> texts) {
        return resources.embed(modelAlias, texts);
    }

    /** Computes dense vector embeddings with ordered fallback aliases on transient failures. */
    public ReachAiResources.EmbeddingResult embed(String modelAlias, List<String> texts, List<String> fallbackAliases) {
        return resources.embed(modelAlias, texts, fallbackAliases);
    }

    /** Computes a single dense vector embedding using an authorized EMBEDDING model alias. */
    public List<Float> embedOne(String modelAlias, String text) {
        return resources.embedOne(modelAlias, text);
    }

    /** Reranks candidate documents using an authorized RERANKER model alias. */
    public List<ReachAiResources.RerankItem> rerank(String modelAlias,
                                                    String query,
                                                    List<String> documents,
                                                    Integer topN) {
        return resources.rerank(modelAlias, query, documents, topN);
    }

    /** Reranks candidate documents with ordered fallback aliases on transient failures. */
    public List<ReachAiResources.RerankItem> rerank(String modelAlias,
                                                    String query,
                                                    List<String> documents,
                                                    Integer topN,
                                                    List<String> fallbackAliases) {
        return resources.rerank(modelAlias, query, documents, topN, fallbackAliases);
    }

    /** Loads a versioned prompt template from Control's Prompt Registry. */
    public ReachAiResources.PromptTemplateView getPrompt(String promptKey, Integer version, String label) {
        return resources.getPrompt(promptKey, version, label);
    }

    /** Renders a versioned prompt template against variables from Control's Prompt Registry. */
    public ReachAiResources.RenderedPrompt renderPrompt(String promptKey,
                                                        Map<String, Object> variables,
                                                        Integer version,
                                                        String label) {
        return resources.renderPrompt(promptKey, variables, version, label);
    }

    /** Shorthand for {@link ReachAiResources#search(String, String, int)}. */
    public List<ReachAiResources.Evidence> searchKnowledge(String knowledgeAlias, String query, int topK) {
        return resources.search(knowledgeAlias, query, topK);
    }

    /** Multi-query RRF and Parent-Document context window knowledge search. */
    public List<ReachAiResources.Evidence> searchKnowledge(String knowledgeAlias,
                                                           String query,
                                                           int topK,
                                                           List<String> queries,
                                                           Integer contextWindowChunks) {
        return resources.search(knowledgeAlias, query, topK, queries, contextWindowChunks);
    }

    /** Writes or updates a structured item in the project-isolated {@code ReachStore}. */
    public ReachAiResources.StoreItem storePut(List<String> namespace, String key, Map<String, Object> value) {
        return resources.storePut(namespace, key, value);
    }

    /** Writes or updates a structured item in {@code ReachStore} with options (indexText, embeddingAlias, ttlSeconds). */
    public ReachAiResources.StoreItem storePut(List<String> namespace,
                                               String key,
                                               Map<String, Object> value,
                                               ReachAiResources.StorePutOptions options) {
        return resources.storePut(namespace, key, value, options);
    }

    /** Reads a structured item from {@code ReachStore}, or {@code null} if missing/expired. */
    public ReachAiResources.StoreItem storeGet(List<String> namespace, String key) {
        return resources.storeGet(namespace, key);
    }

    /** Deletes an item from {@code ReachStore}. */
    public boolean storeDelete(List<String> namespace, String key) {
        return resources.storeDelete(namespace, key);
    }

    /** Searches {@code ReachStore} across namespaces using filters, lexical queries, or vector aliases. */
    public List<ReachAiResources.StoreSearchHit> storeSearch(ReachAiResources.StoreSearchOptions options) {
        return resources.storeSearch(options);
    }

    /** Lists active namespaces and item counts in {@code ReachStore}. */
    public List<ReachAiResources.StoreNamespaceSummary> storeNamespaces(List<String> prefix, Integer maxDepth, Integer limit) {
        return resources.storeNamespaces(prefix, maxDepth, limit);
    }

    /** Shorthand for running a published Workflow owned by this project. */
    public ReachWorkflowClient.WorkflowExecutionResult runWorkflow(String workflowCode, Map<String, Object> inputs) {
        return workflows.run(workflowCode, inputs);
    }

    /** Shorthand for running a published Workflow owned by this project with explicit execution options. */
    public ReachWorkflowClient.WorkflowExecutionResult runWorkflow(String workflowCode,
                                                                   Map<String, Object> inputs,
                                                                   ReachWorkflowClient.RunOptions options) {
        return workflows.run(workflowCode, inputs, options);
    }

    /** Shorthand for typed execution of a code-declared {@link ReachWorkflow} owned by this project. */
    public <I, O> ReachWorkflowResult<O> runWorkflow(ReachWorkflow<I, O> workflow, I input) {
        return workflows.runTyped(workflow, input);
    }

    /** Shorthand for typed execution of a code-declared {@link ReachWorkflow} with explicit execution options. */
    public <I, O> ReachWorkflowResult<O> runWorkflow(ReachWorkflow<I, O> workflow,
                                                     I input,
                                                     ReachWorkflowClient.RunOptions options) {
        return workflows.runTyped(workflow, input, options);
    }

    /** Binds a code-declared {@link ReachWorkflow} to a reusable typed callable against this project's published snapshot. */
    public <I, O> ReachWorkflowCall<I, O> bindWorkflow(ReachWorkflow<I, O> workflow) {
        return workflows.bind(workflow);
    }

    /** Binds a code-declared {@link ReachWorkflow} with default options (e.g., timeout, callback, versionId). */
    public <I, O> ReachWorkflowCall<I, O> bindWorkflow(ReachWorkflow<I, O> workflow,
                                                       ReachWorkflowClient.RunOptions baseOptions) {
        return workflows.bind(workflow, baseOptions);
    }

    /** Creates an MCP published-tools client scoped to an employee's personal ReachAI connection token. */
    public ReachAiPublishedTools publishedToolsAsEmployee(Supplier<String> employeeBearer) {
        return ReachAiPublishedTools.employee(controlEndpointUri(), employeeBearer);
    }

    /** Creates an MCP published-tools client scoped to an application publication bearer token. */
    public ReachAiPublishedTools publishedToolsAsApp(Supplier<String> publicationBearer) {
        return ReachAiPublishedTools.application(controlEndpointUri(), publicationBearer);
    }

    /** Creates an A2A published-Agent client targeting the configured Control endpoint. */
    public ReachAiPublishedAgent publishedAgent(Supplier<String> a2aApiKey) {
        return new ReachAiPublishedAgent(controlEndpointUri(), a2aApiKey);
    }

    /** Creates an A2A published-Agent client targeting an explicit publication host URI. */
    public ReachAiPublishedAgent publishedAgent(URI publicationBaseUrl, Supplier<String> a2aApiKey) {
        return new ReachAiPublishedAgent(publicationBaseUrl, a2aApiKey);
    }

    private URI controlEndpointUri() {
        ReachAiClientConfig config = Objects.requireNonNull(configuration.get(), "ReachAI configuration");
        return URI.create(config.getEndpoint());
    }
}

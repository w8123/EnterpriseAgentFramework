package com.enterprise.ai.reach.sdk.client;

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

    /** Project-signed access to administrator-granted LLM and local knowledge aliases. */
    public ReachAiResources resources() {
        return resources;
    }

    /** Project-signed execution, streaming, async polling, batching, and signal/resume for published Workflows. */
    public ReachWorkflowClient workflows() {
        return workflows;
    }

    /** Shorthand for {@link ReachAiResources#generate(String, String)}. */
    public String generate(String modelAlias, String prompt) {
        return resources.generate(modelAlias, prompt);
    }

    /** Shorthand for {@link ReachAiResources#generateJson(String, String, Class)}. */
    public <T> T generateJson(String modelAlias, String prompt, Class<T> type) {
        return resources.generateJson(modelAlias, prompt, type);
    }

    /** Shorthand for {@link ReachAiResources#search(String, String, int)}. */
    public List<ReachAiResources.Evidence> searchKnowledge(String knowledgeAlias, String query, int topK) {
        return resources.search(knowledgeAlias, query, topK);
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

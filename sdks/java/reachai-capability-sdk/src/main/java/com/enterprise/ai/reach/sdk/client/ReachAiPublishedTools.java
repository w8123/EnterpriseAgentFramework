package com.enterprise.ai.reach.sdk.client;

import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowCall;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowResult;
import com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Calls Workflow and business-method publications using their MCP tool name. */
public final class ReachAiPublishedTools {
    static final String WORKFLOW_CALL = "reachai/workflows/call";
    private static final ObjectMapper TYPED_JSON = JsonMapper.builder()
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS).build();

    private final PublicationHttp http;
    private final String path;

    private final String projectCode;

    private ReachAiPublishedTools(URI controlUrl, Supplier<String> bearer, String path) {
        this(new PublicationHttp(controlUrl, "Authorization", bearer), path, null);
    }

    private ReachAiPublishedTools(PublicationHttp http, String path, String projectCode) {
        this.http = http;
        this.path = path;
        this.projectCode = projectCode;
    }

    /** Narrow typed calls to a specific project, for example on a multi-system employee connection. */
    public ReachAiPublishedTools forProject(String projectCode) {
        if (projectCode == null || projectCode.trim().isEmpty())
            throw new IllegalArgumentException("projectCode is required");
        return new ReachAiPublishedTools(http, path, projectCode.trim());
    }

    public static ReachAiPublishedTools application(URI controlUrl, Supplier<String> publicationBearer) {
        return new ReachAiPublishedTools(controlUrl, publicationBearer, "mcp");
    }

    public static ReachAiPublishedTools employee(URI controlUrl, Supplier<String> employeeBearer) {
        return new ReachAiPublishedTools(controlUrl, employeeBearer, "mcp/employee");
    }

    /** Resolve a typed definition against the caller's granted publication on each invocation. */
    public <I, O> ReachWorkflowCall<I, O> bind(ReachWorkflow<I, O> workflow) {
        return bindDefinition(workflow, null);
    }

    /** Bind an explicit SDK definition to the tool name granted to this publication identity. */
    public <I, O> ReachWorkflowCall<I, O> bind(ReachWorkflow<I, O> workflow, String publishedToolName) {
        if (publishedToolName == null || publishedToolName.trim().isEmpty())
            throw new IllegalArgumentException("publishedToolName is required");
        return bindDefinition(workflow, publishedToolName.trim());
    }

    private <I, O> ReachWorkflowCall<I, O> bindDefinition(ReachWorkflow<I, O> workflow, String name) {
        Objects.requireNonNull(workflow, "workflow");
        if (!workflow.getOutputSchema().containsKey("type"))
            throw new IllegalArgumentException("A typed Workflow output is required");
        final String inputName = workflow.getInputName();
        final String inputContract = schemaContract(workflow.getGraphSpec().getInputSchema());
        final String outputContract = schemaContract(workflow.getOutputSchema());
        return input -> {
            JsonNode value = PublicationHttp.JSON.valueToTree(input);
            if (inputName == null && !value.isObject())
                throw new IllegalArgumentException("Workflow input must serialize to a JSON object");
            ObjectNode params = PublicationHttp.JSON.createObjectNode().put("workflowCode", workflow.getCode())
                    .put("inputContract", inputContract).put("outputContract", outputContract);
            if (name != null) params.put("name", name);
            if (projectCode != null) params.put("projectCode", projectCode);
            params.set("arguments", inputName == null ? value : PublicationHttp.JSON.createObjectNode().set(inputName, value));
            CallResult result;
            try {
                result = callResult(WORKFLOW_CALL, params);
            } catch (UnsupportedWorkflowBinding unsupported) {
                return ReachWorkflowResult.failure("MCP_WORKFLOW_BINDING_UNSUPPORTED", null, null, unsupported);
            } catch (IOException failure) {
                return ReachWorkflowResult.failure("MCP_TRANSPORT_ERROR", null, null, failure);
            }
            String runId = result.getRunId();
            String traceId = result.getTraceId();
            String publicMessage = result.getPublicMessage();
            if (publicMessage != null) return ReachWorkflowResult.refused(new ReachBusinessRefusal(publicMessage), runId, traceId);
            if (result.isError()) return ReachWorkflowResult.failure(result.getErrorCode() == null
                    ? "MCP_WORKFLOW_EXECUTION_FAILED" : result.getErrorCode(), runId, traceId, null);
            JsonNode response = result.getOutput();
            if ("PENDING".equals(response.path("approvalStatus").asText()) && response.hasNonNull("approvalId"))
                return ReachWorkflowResult.pending(response.get("approvalId").asText(), runId, traceId);
            if (!workflow.getCode().equals(response.path("workflowCode").asText()) || !response.has("data")
                    || !outputContract.equals(response.path("outputContract").asText())) {
                return ReachWorkflowResult.failure("MCP_WORKFLOW_OUTPUT_CONTRACT_MISMATCH", runId, traceId, null);
            }
            try {
                return ReachWorkflowResult.success(TYPED_JSON.treeToValue(response.get("data"), workflow.getOutputType()), runId, traceId);
            } catch (IOException | IllegalArgumentException mismatch) {
                return ReachWorkflowResult.failure("MCP_WORKFLOW_OUTPUT_CONTRACT_MISMATCH", runId, traceId, mismatch);
            }
        };
    }

    private static String schemaContract(Map<String, Object> schema) {
        try {
            byte[] canonical = PublicationHttp.JSON.writer(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsBytes(schema);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (NoSuchAlgorithmException | IOException invalid) {
            throw new IllegalStateException("Unable to fingerprint Workflow schema", invalid);
        }
    }

    public JsonNode list() throws IOException {
        JsonNode tools = rpc("tools/list", PublicationHttp.JSON.createObjectNode()).path("tools");
        if (!tools.isArray()) throw new IOException("Missing ReachAI tool list");
        return tools;
    }

    /** The tool may return a refusal or require approval even after successful HTTP delivery. */
    public CallResult call(String publishedName, Object arguments) throws IOException {
        if (publishedName == null || publishedName.trim().isEmpty()) throw new IllegalArgumentException("publishedName is required");
        ObjectNode params = PublicationHttp.JSON.createObjectNode().put("name", publishedName);
        JsonNode input = arguments == null ? PublicationHttp.JSON.createObjectNode() : PublicationHttp.JSON.valueToTree(arguments);
        if (!input.isObject()) throw new IllegalArgumentException("Tool arguments must serialize to a JSON object");
        params.set("arguments", input);
        return callResult("tools/call", params);
    }

    private CallResult callResult(String method, ObjectNode params) throws IOException {
        JsonNode result = rpc(method, params);
        if (!result.path("isError").isBoolean() || !result.has("structuredContent")) {
            throw new IOException("Missing ReachAI tool result");
        }
        return new CallResult(result);
    }

    private JsonNode rpc(String method, ObjectNode params) throws IOException {
        String id = UUID.randomUUID().toString();
        ObjectNode body = PublicationHttp.JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", method);
        body.set("params", params);
        JsonNode response = http.request(path, "MCP-Protocol-Version", "2025-11-25", "application/json, text/event-stream", body);
        if (!"2.0".equals(response.path("jsonrpc").asText()) || !id.equals(response.path("id").asText())) {
            throw new IOException("Mismatched ReachAI JSON-RPC response");
        }
        if (response.hasNonNull("error")) {
            int code = response.path("error").path("code").asInt();
            if (code == -32601 && WORKFLOW_CALL.equals(method)) throw new UnsupportedWorkflowBinding();
            throw new IOException("ReachAI JSON-RPC error " + code);
        }
        if (!response.path("result").isObject()) throw new IOException("Missing ReachAI JSON-RPC result");
        return response.get("result");
    }

    private static final class UnsupportedWorkflowBinding extends IOException {
        UnsupportedWorkflowBinding() { super("This Control service does not support typed Workflow bindings"); }
    }

    public static final class CallResult {
        private final JsonNode response;
        private CallResult(JsonNode response) { this.response = response; }
        public boolean isError() { return response.path("isError").booleanValue(); }
        public JsonNode getOutput() { return response.get("structuredContent"); }
        public String getErrorCode() { return getOutput().path("errorCode").asText(null); }
        public String getPublicMessage() {
            if (!isError() || !ReachBusinessRefusal.CODE.equals(getErrorCode())) return null;
            String message = getOutput().path("publicMessage").textValue();
            return ReachBusinessRefusal.isPublicMessage(message) ? message : null;
        }
        public String getRunId() { return response.path("_meta").path("reachai/runId").asText(null); }
        public String getTraceId() { return response.path("_meta").path("reachai/traceId").asText(null); }
    }
}

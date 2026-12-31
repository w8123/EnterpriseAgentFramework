package com.enterprise.ai.runtime.runops;

import com.enterprise.ai.common.agent.BusinessWriteContract;
import com.enterprise.ai.common.agent.BusinessWriteContract.Command;
import com.enterprise.ai.common.agent.BusinessWriteContract.Reply;
import com.enterprise.ai.common.capability.*;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionRequest;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.runops.consolehttpapi.RuntimeHttpApiConnectionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.*;
import java.util.function.BooleanSupplier;

/** One approved dispatch. Neither preflight nor outcome reconciliation invokes a business operation. */
@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class RuntimeBusinessWriteService {
    private final RuntimeCapabilityCatalogClient capability;
    private final RuntimeHttpApiConnectionService connections;
    private final WorkflowHttpClient http;
    private final RuntimeRunLifecycleService runs;
    private final ObjectMapper json;

    // Never log arguments, employee credentials, or dependency messages (which can contain request bodies).
    private static void failure(String phase, Command input, String trace, RuntimeException cause) {
        log.warn("Business write phase={} projectId={} traceId={} failure={}", phase,
                input == null ? null : input.projectId(), trace, cause == null ? "UNCONFIRMED" : cause.getClass().getSimpleName());
    }

    private record Plan(String version, BooleanSupplier submit) {}

    public Reply preflight(Command input, WorkflowExecutionIdentity employee) {
        try {
            if (input.executionId() != null || input.runtimeVersion() != null) return refused();
            return new Reply("READY", "OK", plan(input, employee).version(), null, null);
        } catch (RuntimeException unavailable) {
            failure("preflight", input, null, unavailable);
            return refused();
        }
    }

    public Reply execute(Command input, WorkflowExecutionIdentity employee) {
        Plan checked;
        try {
            if (input.executionId() == null || !input.executionId().matches("[a-zA-Z0-9._:-]{1,128}")) return refused();
            checked = plan(input, employee);
            if (!checked.version().equals(input.runtimeVersion())) return refused();
        } catch (RuntimeException unavailable) {
            failure("recheck", input, null, unavailable);
            return refused();
        }
        String trace = BusinessWriteContract.traceId(input.executionId());
        Long run;
        try {
            run = runs.claimBusinessWrite(trace, input.executionId(), input.agentId(), Long.parseLong(input.agentVersion()),
                    input.sourceKind(), input.sourceRef(), employee);
            if (run == null || run <= 0) {
                failure("claim", input, trace, null);
                return unknown(null, trace);
            }
        } catch (RuntimeException duplicateOrUnavailable) {
            failure("claim", input, trace, duplicateOrUnavailable);
            // Another worker might already have dispatched this execution. No automatic replay.
            return unknown(null, trace);
        }
        boolean success;
        try {
            success = checked.submit().getAsBoolean();
            if (!success) failure("dispatch", input, trace, null);
        } catch (RuntimeException uncertain) {
            failure("dispatch", input, trace, uncertain);
            success = false;
        }
        try {
            runs.finishBusinessWrite(trace, run, success);
        } catch (RuntimeException unavailable) {
            failure("finish", input, trace, unavailable);
            // A confirmed business result is still authoritative. Control retains its own durable receipt.
        }
        return success ? new Reply("SUCCEEDED", "OK", null, run.toString(), trace) : unknown(run.toString(), trace);
    }

    private Plan plan(Command input, WorkflowExecutionIdentity employee) {
        if (employee.source() != WorkflowExecutionIdentity.Source.MCP_EMPLOYEE || !employee.canResolveUserAcl()
                || input.projectId() <= 0 || !StringUtils.hasText(input.projectCode())
                || !employee.authorizeProjectCredential(input.projectId(), input.projectCode())
                || !StringUtils.hasText(input.agentId()) || Long.parseLong(input.agentVersion()) <= 0
                || !StringUtils.hasText(input.sourceRef()) || input.arguments() == null
                || !input.contractHash().matches("[a-f0-9]{64}")) throw changed();
        return switch (input.sourceKind()) {
            case "CAPABILITY" -> method(input, employee);
            case "HTTP_API" -> api(input, employee);
            default -> throw changed();
        };
    }

    private Plan method(Command input, WorkflowExecutionIdentity employee) {
        var source = capability.getToolDefinition(input.sourceRef());
        if (source == null || !(source.get("projectId") instanceof Number owner) || owner.longValue() != input.projectId()
                || !input.projectCode().equals(source.get("projectCode")) || !input.sourceRef().equals(source.get("qualifiedName"))
                || !"BUSINESS_METHOD".equals(source.get("assetType")) || !Boolean.TRUE.equals(source.get("enabled"))
                || !"READY".equals(source.get("sourceAvailability")) || !input.contractHash().equals(source.get("contractHash"))
                || !Set.of("WRITE", "IDEMPOTENT_WRITE").contains(source.get("sideEffect"))
                || !(source.get("executionRevision") instanceof String revision) || !revision.matches("[a-f0-9]{64}")) throw changed();
        var constraints = Map.<String,Object>of("expectedAssetId", source.get("assetId"),
                "expectedAcceptedRevisionId", source.get("acceptedRevisionId"),
                "expectedBusinessContractHash", source.get("businessContractHash"),
                "expectedBindingHash", source.get("bindingHash"), "expectedExecutionRevision", revision,
                "expectedContractHash", input.contractHash(), "expectedProjectCode", input.projectCode(),
                "expectedQualifiedName", input.sourceRef(), "requireUserIdentity", true, "requireSignedInvocation", true);
        return new Plan(digest(constraints), () -> invoke(input, employee, constraints));
    }

    private boolean invoke(Command input, WorkflowExecutionIdentity employee, Map<String,Object> constraints) {
        var result = capability.invokeTool(input.sourceRef(), Map.of(
                "invocationId", input.executionId(), "idempotencyKey", input.executionId(),
                "input", input.arguments(), "constraints", constraints,
                RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE, employee));
        return result != null && result.success() && result.status() == CapabilityInvocationStatus.SUCCEEDED
                && input.executionId().equals(result.invocationId()) && input.sourceRef().equals(result.qualifiedName());
    }

    private Plan api(Command input, WorkflowExecutionIdentity employee) {
        if (!input.sourceRef().startsWith("http-api:" + input.projectCode() + ":")
                || input.sourceRef().contains(":market:")) throw changed();
        var context = capability.getHttpApiMcpExecutionContext(input.sourceRef(), input.projectCode());
        var owner = context.owner();
        if (owner == null || !input.sourceRef().equals(owner.qualifiedName()) || !input.projectCode().equals(owner.projectCode())
                || !Objects.equals(input.projectId(), owner.projectId()) || !owner.sourceConfirmed()
                || !"ACCEPTED".equals(owner.sourceStatus()) || !input.contractHash().equals(owner.acceptedContractHash())
                || !input.contractHash().equals(owner.candidateContractHash()) || owner.acceptedContract() == null
                || !Set.of("POST", "PUT", "PATCH", "DELETE").contains(owner.httpMethod())
                || !owner.httpMethod().equals(owner.acceptedContract().path("identity").path("method").asText())
                || !"WRITE".equals(HttpApiMcpToolContract.riskLevel(owner.acceptedContract()))
                || HttpApiRequestPolicy.unsupportedReason(owner.acceptedContract()) != null) throw changed();
        var bound = HttpApiMcpToolContract.bindArguments(owner.acceptedContract(), input.arguments(), false, json).request();
        var view = connections.view(owner);
        if (view == null || !"CONFIGURED".equals(view.status())) throw changed();
        var connection = connections.snapshot(owner);
        if (connection == null || !Objects.equals(view.revision(), connection.revision())
                || !Objects.equals(connection.projectId(), owner.projectId()) || !Objects.equals(connection.projectCode(), owner.projectCode())
                || !Objects.equals(connection.environment(), owner.environment()) || !StringUtils.hasText(connection.credentialRef()))
            throw changed();
        var credential = connections.selectedCredential(connection.authMode(), connection.credentialRef(), owner);
        if (credential == null || !StringUtils.hasText(credential.revision())) throw changed();
        var headers = new LinkedHashMap<String,String>();
        headers.put("Accept", "application/json");
        String body = null;
        String type = "NONE";
        if (bound.jsonBody() != null) {
            boolean text = "text/plain".equals(bound.bodyContentType());
            headers.put("Content-Type", text ? "text/plain;charset=UTF-8" : "application/json");
            type = text ? "TEXT" : "JSON";
            try {
                body = text ? String.valueOf(bound.jsonBody()) : json.writeValueAsString(bound.jsonBody());
            } catch (java.io.IOException invalid) {
                throw changed();
            }
        }
        var request = new HttpExecutionRequest(bound.method(), connection.origin() + bound.encodedRoute(), bound.queryParams(),
                headers, type, body, WorkflowHttpClient.DEFAULT_TIMEOUT_MS, connection.credentialRef(),
                employee, credential.revision(), false, true);
        http.preflightEmployeeWrite(request);
        String version = digest(List.of(connection, credential.revision(), owner.apiId(), owner.sourceSetRevision(), input.contractHash()));
        return new Plan(version, () -> confirms(owner.acceptedContract(), http.execute(request)));
    }

    /** Only a synchronous, unambiguous response for this exact status can acknowledge a write. */
    private boolean confirms(JsonNode contract, WorkflowHttpClient.HttpExecutionResult response) {
        int status = response.statusCode();
        if (!response.success() || (status != 200 && status != 201)
                || !(response.parsedBody() instanceof Map<?,?> result)) return false;
        String media = mediaType(response.contentType());
        if (!media.equals("application/json") && !(media.startsWith("application/") && media.endsWith("+json")))
            return false;

        JsonNode schema = null;
        for (JsonNode declaration : contract.path("responses")) {
            if (!Integer.toString(status).equals(declaration.path("status").asText())) continue;
            for (JsonNode type : declaration.path("contentTypes")) {
                if (!media.equals(mediaType(type.asText()))) continue;
                if (schema != null) return false;
                schema = declaration.path("schema");
                break;
            }
        }
        if (schema == null || !"object".equals(schema.path("type").asText())) return false;
        JsonNode shape = schema.deepCopy();
        prepareResponseSchema(shape);
        // Unsupported or mismatched schema throws after dispatch, so execute records UNKNOWN.
        HttpApiJsonBinding.bind(shape, result, json);
        return confirmsOutcome(result, status);
    }

    private static String mediaType(String raw) {
        return raw == null ? "" : raw.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    /** Adapt the bounded JSON validator's request defaults without mutating the accepted contract. */
    private static void prepareResponseSchema(JsonNode schema) {
        if (!(schema instanceof ObjectNode node)) return;
        if (node.path("readOnly").isBoolean()) node.remove("readOnly");
        if ("object".equals(node.path("type").asText()) && !node.has("additionalProperties"))
            node.put("additionalProperties", true);
        node.path("properties").forEach(RuntimeBusinessWriteService::prepareResponseSchema);
        prepareResponseSchema(node.path("additionalProperties"));
        prepareResponseSchema(node.path("items"));
    }

    private static boolean confirmsOutcome(Map<?,?> result, int status) {
        boolean confirmed = false;
        for (String key : List.of("success", "ok")) {
            if (!result.containsKey(key)) continue;
            if (!Boolean.TRUE.equals(result.get(key))) return false;
            confirmed = true;
        }
        for (String key : List.of("code", "status", "state", "statusCode", "resultCode")) {
            if (!result.containsKey(key)) continue;
            String marker = String.valueOf(result.get(key));
            // A numeric status may echo transport without reporting an application outcome.
            if (("status".equals(key) || "statusCode".equals(key)) && Integer.toString(status).equals(marker)) continue;
            if (Set.of("OK", "SUCCESS", "SUCCEEDED").contains(marker)) confirmed = true;
            else if (Set.of("code", "resultCode").contains(key) && Set.of("0", "200").contains(marker)) confirmed = true;
            else return false;
        }
        // Absence of an error is not itself proof that a write completed.
        for (String key : List.of("errorCode", "errcode")) {
            if (result.containsKey(key) && !"0".equals(String.valueOf(result.get(key)))) return false;
        }
        for (String flag : List.of("pending", "queued", "async", "processing", "partial", "failed")) {
            if (result.containsKey(flag) && !Boolean.FALSE.equals(result.get(flag))) return false;
        }
        return confirmed && !Boolean.FALSE.equals(result.get("data")) && result.get("error") == null
                && result.get("errors") == null
                && (!result.containsKey("completed") || Boolean.TRUE.equals(result.get("completed")));
    }

    private String digest(Object value) {
        try {
            return InternalServiceHmac.bodySha256Hex(json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsBytes(value));
        } catch (java.io.IOException invalid) {
            throw changed();
        }
    }

    private static IllegalStateException changed() { return new IllegalStateException("操作契约或员工连接不可用"); }
    private static Reply refused() { return new Reply("FAILED", "NOT_DISPATCHED", null, null, null); }
    private static Reply unknown(String run, String trace) {
        return new Reply("UNKNOWN", "BUSINESS_RESULT_UNCONFIRMED", null, run, trace);
    }
}

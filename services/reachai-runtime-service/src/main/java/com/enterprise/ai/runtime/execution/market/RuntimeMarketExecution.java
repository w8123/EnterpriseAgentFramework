package com.enterprise.ai.runtime.execution.market;

import com.enterprise.ai.common.capability.HttpApiRequestPolicy;
import com.enterprise.ai.common.capability.HttpApiResponseProtection;
import com.enterprise.ai.common.capability.HttpApiRequestPolicy;
import com.enterprise.ai.common.response.BusinessResponseEnvelope;
import com.enterprise.ai.runtime.client.capability.RuntimeMarketCatalogClient.Operation;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketConnections.App;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

@Service
@RequiredArgsConstructor
public class RuntimeMarketExecution {
    private final RuntimeMarketConnections connections;
    private final WorkflowHttpClient http;
    @org.springframework.beans.factory.annotation.Value("${eaf.agent.composition.pause-market:false}")
    private boolean pauseMarket;
    private final ObjectMapper json;

    public record Receipt(int statusCode, Object body, long durationMs, long operationId, long connectionId) {}

    public boolean paused() { return pauseMarket; }

    public Operation require(App app, MarketBinding pin) {
        return workflowAccess(app, pin).operation();
    }

    public RuntimeMarketConnections.Access requireAgent(String agentId, MarketBinding pin, boolean controlled) {
        return connections.authorize(new App("AGENT", agentId), pin, controlled);
    }

    public void requireWorkflow(String workflowId, Map<String, Object> config) {
        MarketBinding pin = MarketBinding.workflow(json, config);
        var operation = require(new App("WORKFLOW", workflowId), pin);
        Map<?, ?> nested = (Map<?, ?>) config.get("httpConfig");
        var path = params(nested.get("pathParams"));
        var query = params(nested.get("queryParams"));
        var declaredPath = new java.util.HashSet<String>();
        var declaredQuery = new java.util.HashSet<String>();
        for (var parameter : operation.acceptedContract().path("parameters")) {
            String name = parameter.path("name").asText();
            boolean isPath = "PATH".equals(parameter.path("location").asText());
            (isPath ? declaredPath : declaredQuery).add(name);
            if (isPath || parameter.path("required").asBoolean()) {
                Object mapped = (isPath ? path : query).get(name);
                if (mapped == null || mapped instanceof String s && s.isBlank()) {
                    throw new IllegalArgumentException("请映射市场操作的必填参数");
                }
            }
        }
        if (!declaredPath.containsAll(path.keySet()) || !declaredQuery.containsAll(query.keySet())) {
            throw new IllegalArgumentException("市场操作不接受未声明的参数");
        }
    }

    /** Model-produced input cannot supply the operation, host, method, headers, principal or requested grant. */
    public Receipt invoke(App app, MarketBinding pin, Map<String, Object> input, BooleanSupplier cancelled) {
        return dispatch(workflowAccess(app, pin), pin, input, cancelled, ignored -> {});
    }

    private RuntimeMarketConnections.Access workflowAccess(App app, MarketBinding pin) {
        if (!"WORKFLOW".equals(app.appKind())) {
            throw new IllegalArgumentException("此入口仅允许工作流执行市场操作");
        }
        return connections.authorize(app, pin, false);
    }

    /** Read the current grant and rebuild controlled requests from the admin's pinned preset only. */
    public Receipt invokeAgent(String agentId, MarketBinding pin, boolean controlled, Map<String,Object> input,
                               BooleanSupplier cancelled, Consumer<List<String>> auditFields) {
        return dispatch(requireAgent(agentId, pin, controlled), pin, input, cancelled, auditFields);
    }

    static HttpApiRequestPolicy.BoundRequest bind(JsonNode contract, Map<String,Object> input, ObjectMapper json) {
        if (input == null || !Set.of("pathParams", "queryParams").containsAll(input.keySet())
                || input.values().stream().anyMatch(v -> !(v instanceof Map<?,?>)))
            throw new IllegalArgumentException("市场操作只允许路径和查询参数");
        Map<String, Object> path = params(input.get("pathParams"));
        Map<String, Object> query = params(input.get("queryParams"));
        var bound = HttpApiRequestPolicy.bind(contract, path, query, null, json);
        // Encoded slashes, dot segments and double encoding may select a different provider operation.
        String route = bound.encodedRoute();
        String normalized = route.toLowerCase(Locale.ROOT);
        if (normalized.contains("%2f") || normalized.contains("%5c") || normalized.contains("%25")
                || normalized.contains("%3b") || route.contains("//")
                || java.util.Arrays.stream(route.split("/")).anyMatch(s -> ".".equals(s) || "..".equals(s))) {
            throw new IllegalArgumentException("市场操作路径参数无效");
        }
        return bound;
    }

    private Receipt dispatch(RuntimeMarketConnections.Access access, MarketBinding pin, Map<String,Object> input,
                             BooleanSupplier cancelled, Consumer<List<String>> auditFields) {
        if (pauseMarket) throw new IllegalStateException("市场出站已暂停，请稍后再试");
        if (access.fixedAgentParams() != null) {
            if (input == null || !input.isEmpty())
                throw new IllegalArgumentException("市场预设请求不接受任何额外参数");
            input = access.fixedAgentParams();
        }
        Operation current = access.operation();
        JsonNode contract = current.acceptedContract();
        var bound = bind(contract, input, json);
        var path = params(input.get("pathParams"));
        var query = params(input.get("queryParams"));
        var protection = HttpApiResponseProtection.prepare(contract, path, query, null, null);
        if (cancelled.getAsBoolean()) throw new IllegalStateException("市场操作已取消");
        auditFields.accept(java.util.stream.Stream.concat(path.keySet().stream().map(k -> "path." + k),
                bound.queryParams().keySet().stream().map(k -> "query." + k)).sorted().toList());
        var result = http.execute(new WorkflowHttpClient.HttpExecutionRequest("GET", current.origin() + bound.encodedRoute(),
                bound.queryParams(), Map.of("Accept", "application/json"), "NONE", null, 30000,
                null, WorkflowExecutionIdentity.untrustedDebug(), null, false));
        if (result == null || !result.success() || result.statusCode() < 200 || result.statusCode() >= 300
                || result.redirectCount() != 0 || result.contentType() == null
                || !declaredResponse(contract, result.statusCode(), result.contentType())
                || !HttpApiRequestPolicy.confirmsResponse(contract, result.parsedBody())
                || BusinessResponseEnvelope.failure(result.parsedBody()).isPresent()) {
            throw new IllegalStateException("市场操作未取得可信 JSON 结果");
        }
        Object body = protection.protect(result.parsedBody());
        try {
            if (json.writeValueAsBytes(body).length > 65536) throw new IllegalStateException("市场操作响应过长");
        } catch (JsonProcessingException invalid) { throw new IllegalStateException("市场操作响应无效"); }
        return new Receipt(result.statusCode(), body, result.durationMs(), pin.operationId(), pin.connectionId());
    }

    private static boolean declaredResponse(JsonNode contract, int statusCode, String type) {
        String media = type.split(";", 2)[0].trim();
        for (JsonNode response : contract.path("responses")) {
            if (!String.valueOf(statusCode).equals(response.path("status").asText())) continue;
            for (JsonNode declared : response.path("contentTypes")) {
                if (media.equalsIgnoreCase(declared.asText())) return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> params(Object raw) {
        if (raw == null) return Map.of();
        if (raw instanceof Map<?, ?> params && params.size() <= 64
                && params.keySet().stream().allMatch(String.class::isInstance)) return (Map<String, Object>) params;
        throw new IllegalArgumentException("市场操作参数格式无效");
    }
}

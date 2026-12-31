package com.enterprise.ai.runtime.execution.market;

import com.enterprise.ai.common.capability.HttpApiResponseProtection;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;

/** Private numeric input to an approved write condition. No caller-supplied provider request or response text. */
@Service
@RequiredArgsConstructor
public class RuntimeMarketConditions {
    public interface AgentBindings {
        MarketBinding binding(String agentId, long version, long connectionId, boolean review);
    }
    public record Observation(BigDecimal value, String version) {}
    private record Checked(MarketBinding pin, String version, Map<Integer, String> types) {}

    private final AgentBindings bindings;
    private final RuntimeMarketExecution market;
    private final ObjectMapper json;

    /** Check the exact draft or active declaration and current grant without contacting the external service. */
    public String pin(String agentId, String agentVersion, long connectionId, String resultPath) {
        try {
            return check(agentId, agentVersion, connectionId, resultPath, true).version();
        } catch (Exception denied) {
            throw unavailable();
        }
    }

    /** Called only after the signed business-write endpoint checks the trusted actor and entry. */
    public Observation read(String agentId, String agentVersion, long connectionId, String resultPath,
                            String expectedVersion) {
        try {
            if (expectedVersion == null || !expectedVersion.matches("[a-f0-9]{64}")) throw unavailable();
            var checked = check(agentId, agentVersion, connectionId, resultPath, false);
            if (!expectedVersion.equals(checked.version())) throw unavailable();
            var receipt = market.invokeAgent(agentId, checked.pin(), true, Map.of(), market::paused, ignored -> {});
            var type = checked.types().get(receipt.statusCode());
            if (type == null || receipt.connectionId() != connectionId || receipt.operationId() != checked.pin().operationId())
                throw unavailable();
            Object value = receipt.body();
            for (var key : resultPath.split("\\.")) {
                if (!(value instanceof Map<?, ?> fields)) throw unavailable();
                value = fields.get(key);
            }
            if (!(value instanceof Number number)) throw unavailable();
            var decimal = new BigDecimal(number.toString());
            if (decimal.signum() < 0 || decimal.precision() > 38 || decimal.scale() < -18 || decimal.scale() > 18
                    || "integer".equals(type) && decimal.stripTrailingZeros().scale() > 0) throw unavailable();
            // A revocation, pause or Agent release while the provider was answering invalidates this observation.
            if (!expectedVersion.equals(check(agentId, agentVersion, connectionId, resultPath, false).version()))
                throw unavailable();
            return new Observation(decimal, expectedVersion);
        } catch (Exception denied) {
            throw unavailable();
        }
    }

    private Checked check(String agent, String version, long connection, String path, boolean review)
            throws com.fasterxml.jackson.core.JsonProcessingException {
        if (market.paused() || agent == null || agent.isBlank() || !agent.equals(agent.trim()) || connection < 1
                || version == null || !version.matches("[1-9][0-9]{0,18}") || path == null || path.length() > 160
                || !path.matches("[A-Za-z][A-Za-z0-9_]{0,63}(\\.[A-Za-z][A-Za-z0-9_]{0,63}){0,4}")) throw unavailable();
        String[] keys = path.split("\\.");
        for (String key : keys) {
            var normalized = key.toLowerCase(Locale.ROOT).replace("_", "");
            if (HttpApiResponseProtection.sensitive(key) || normalized.matches(".*(password|token|secret|apikey|credential).*")
                    || Set.of("constructor", "prototype", "headers", "header", "cookie", "url", "host", "uri", "method",
                    "authorization", "tenantid", "projectid", "projectcode", "platformuserid", "externaluserid",
                    "employeeroles", "usertrusted", "identity", "roles", "credentialref", "identitysource",
                    "executionid", "approverid").contains(normalized)) throw unavailable();
        }
        var binding = bindings.binding(agent, Long.parseLong(version), connection, review);
        if (binding.connectionId() != connection) throw unavailable();
        var access = market.requireAgent(agent, binding, true);
        var op = access.operation();
        if (access.fixedAgentParams() == null || access.grantRevision() == null || access.grantRevision() <= 0
                || op.operationId() != binding.operationId()
                || !binding.sourceRevision().equals(op.sourceRevision())) throw unavailable();
        RuntimeMarketExecution.bind(op.acceptedContract(), access.fixedAgentParams(), json);
        Map<Integer, String> types = new HashMap<>();
        for (JsonNode response : op.acceptedContract().path("responses")) {
            String status = response.path("status").asText();
            if (!status.matches("2[0-9]{2}")) continue;
            boolean jsonMedia = false;
            for (var media : response.path("contentTypes")) {
                var mime = media.asText().split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
                if (!"application/json".equals(mime) && !mime.endsWith("+json")) throw unavailable();
                jsonMedia = true;
            }
            if (!jsonMedia) continue;
            JsonNode schema = response.path("schema");
            for (String key : keys) {
                if (!"object".equals(schema.path("type").asText())) throw unavailable();
                schema = schema.path("properties").path(key);
                if (schema.path("writeOnly").asBoolean() || "password".equals(schema.path("format").asText()))
                    throw unavailable();
            }
            var type = schema.path("type").asText();
            if (!Set.of("integer", "number").contains(type) || types.put(Integer.valueOf(status), type) != null)
                throw unavailable();
        }
        if (types.isEmpty()) throw unavailable();
        // Revoking and regranting access must not revive a decision based on an older permission revision.
        var material = List.of(agent, version, binding, path, op.entryId(), op.versionId(), op.origin(),
                access.grantRevision(), access.fixedAgentParams());
        String digest = InternalServiceHmac.bodySha256Hex(json.writer(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .writeValueAsBytes(material));
        return new Checked(binding, digest, types);
    }

    private static IllegalArgumentException unavailable() {
        return new IllegalArgumentException("市场条件不可用，请核对已发布绑定、参数、授权和数值字段");
    }
}

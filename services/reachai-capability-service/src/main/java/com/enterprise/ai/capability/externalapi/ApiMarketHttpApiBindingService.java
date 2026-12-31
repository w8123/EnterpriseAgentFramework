package com.enterprise.ai.capability.externalapi;

import com.enterprise.ai.capability.catalog.httpapi.*;
import com.enterprise.ai.common.capability.HttpApiFirstCallPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Build the contract and revision for one published market operation, without a project HTTP asset. */
@Service
@RequiredArgsConstructor
public class ApiMarketHttpApiBindingService {
    private final HttpApiContractCanonicalizer canonicalizer;
    private final ObjectMapper json;

    private HttpApiOperationContract contract(ExternalApiEntryEntity entry, ExternalApiVersionEntity version,
                                              ExternalApiOperationEntity operation, String contextPath) {
        if (entry == null || version == null || operation == null
                || !Objects.equals(entry.getId(), version.getEntryId())
                || !Objects.equals(version.getId(), operation.getVersionId())
                || !"PUBLISHED".equals(entry.getPublicationStatus()) || !"PUBLISHED".equals(version.getPublicationStatus())
                || !"ACTIVE".equals(operation.getStatus())) throw unsupported("API_MARKET_SELECTION_UNAVAILABLE", "所选目录版本或 Operation 已不可用，请显式重新选择");
        if (version.getSpecHash() == null || !version.getSpecHash().matches("[0-9a-f]{64}")
                || version.getVersionKey() == null || version.getVersionKey().isBlank()
                || operation.getOperationKey() == null || operation.getOperationKey().isBlank()) {
            throw unsupported("API_MARKET_SOURCE_FACTS_REQUIRED", "目录版本必须有明确的版本键、Operation 键和规范摘要，不能构造来源证明");
        }
        if (!"NONE".equals(entry.getAuthType()) || !Boolean.FALSE.equals(operation.getAuthRequired())) {
            throw unsupported("API_MARKET_AUTH_CONTRACT_UNSUPPORTED", "来源尚未提供受支持的结构化认证契约，不能降为无认证；当前仅接入明确无认证的只读 GET");
        }
        if (!"GET".equals(operation.getHttpMethod()) || !Set.of("READ_ONLY", "NONE").contains(operation.getSideEffect())) {
            throw unsupported("API_MARKET_READ_ONLY_GET_REQUIRED", "当前市场受控绑定仅支持明确只读的 GET Operation");
        }
        JsonNode request = schema(operation.getRequestSchemaJson());
        JsonNode response = schema(operation.getResponseSchemaJson());
        if (operation.getResponseContentType() == null || !operation.getResponseContentType().matches("application/(?:[a-zA-Z0-9.+_-]+\\+)?json")) {
            throw unsupported("API_MARKET_RESPONSE_MEDIA_REQUIRED", "来源未明确声明受支持的 JSON 响应媒体类型，不能猜测可执行契约");
        }
        if (operation.getResponseStatus() == null || operation.getResponseStatus() < 200 || operation.getResponseStatus() >= 300) {
            throw unsupported("API_MARKET_RESPONSE_STATUS_REQUIRED", "来源未明确声明成功响应状态，不能猜测为 200");
        }
        if (!"object".equals(request.path("type").asText()) || !request.path("properties").isObject()
                || request.path("properties").size() > 64 || !"object".equals(response.path("type").asText())) {
            throw unsupported("API_MARKET_SCHEMA_UNSUPPORTED", "当前仅支持明确对象 schema、标量 path/query 参数和 JSON 对象返回");
        }
        List<HttpApiOperationContract.Parameter> parameters = new ArrayList<>();
        request.path("properties").fields().forEachRemaining(field -> {
            JsonNode raw = field.getValue();
            String location = raw.path("location").asText().toUpperCase(Locale.ROOT);
            if (!Set.of("PATH", "QUERY").contains(location) || !raw.isObject()) {
                throw unsupported("API_MARKET_PARAMETER_LOCATION_REQUIRED", "来源参数必须明确声明 path/query 位置，不从名称或示例猜测");
            }
            ObjectNode value = ((ObjectNode)raw).deepCopy(); value.remove("location");
            boolean required = "PATH".equals(location) || raw.path("required").asBoolean(false);
            for (JsonNode name : request.path("required")) if (field.getKey().equals(name.asText())) required = true;
            parameters.add(new HttpApiOperationContract.Parameter(field.getKey(), HttpApiParameterLocation.valueOf(location), required, value, List.of()));
        });
        return new HttpApiOperationContract("GET", contextPath, operation.getPath(),
                new HttpApiOperationContract.MappingConditions(List.of(), List.of(operation.getResponseContentType()), List.of()),
                parameters, null, List.of(new HttpApiOperationContract.Response(String.valueOf(operation.getResponseStatus()), response, List.of(operation.getResponseContentType()))),
                new HttpApiOperationContract.AuthenticationRequirement(false, "NONE", List.of(), List.of()), operation.getSideEffect());
    }

    public record ExecutionContext(long operationId, long versionId, long entryId, String title, String origin,
                                   String sourceRevision, JsonNode acceptedContract) {}

    ExecutionContext applicationOperation(ExternalApiEntryEntity entry, ExternalApiVersionEntity version,
                                          ExternalApiOperationEntity operation) {
        java.net.URI base;
        try {
            base = java.net.URI.create(version.getBaseUrl());
        } catch (RuntimeException invalid) {
            throw unsupported("API_MARKET_INVALID_BASE", "缺少可信的 HTTPS 来源");
        }
        if (!"https".equalsIgnoreCase(base.getScheme()) || base.getHost() == null || base.getRawUserInfo() != null
                || base.getPort() == 0 || base.getPort() > 65535 || base.getRawQuery() != null || base.getRawFragment() != null
                || !base.normalize().equals(base) || !base.getRawPath().matches("[a-zA-Z0-9._~/-]*")) {
            throw unsupported("API_MARKET_INVALID_BASE", "市场操作要求明确的 HTTPS 来源和路径前缀");
        }
        String origin = "https://" + base.getRawAuthority();
        String prefix = base.getPath().replaceAll("/+$", "");
        JsonNode normalized = canonicalizer.marketContract(contract(entry, version, operation, prefix));
        String reason = HttpApiFirstCallPolicy.unsupportedReason(normalized);
        if (reason != null) throw unsupported("API_MARKET_SCHEMA_UNSUPPORTED", reason);
        String revision = digest(json.valueToTree(List.of(entry.getId(),entry.getEntryKey(), version.getId(),
                version.getVersionKey(),version.getSpecHash(),operation.getId(), operation.getOperationKey(),
                origin,normalized)).toString());
        return new ExecutionContext(operation.getId(), version.getId(), entry.getId(), operation.getTitle(),
                origin, revision, normalized);
    }

    private JsonNode schema(String value) {
        try {
            JsonNode node = value == null ? null : json.readTree(value);
            if (node == null || !node.isObject() || unsupportedSchema(node, 0)) throw new IllegalArgumentException();
            return node;
        } catch (Exception invalid) { throw unsupported("API_MARKET_SCHEMA_UNSUPPORTED", "目录 schema 缺失、不可读取或含未支持的引用/组合约束"); }
    }

    private boolean unsupportedSchema(JsonNode node, int depth) {
        if (depth > 12) return true;
        if (node.isObject()) {
            for (String key : List.of("$ref", "oneOf", "anyOf", "allOf", "not", "patternProperties")) if (node.has(key)) return true;
        }
        if (node.isContainerNode()) for (JsonNode child : node) if (unsupportedSchema(child, depth + 1)) return true;
        return false;
    }
    private String digest(String value) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }
    private ExternalApiCatalogException unsupported(String code, String reason) { return new ExternalApiCatalogException(HttpStatus.BAD_REQUEST, code, reason); }
}

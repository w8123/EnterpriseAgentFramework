package com.enterprise.ai.capability.registry;

import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/** Missing service codes identify the original, unpartitioned SDK inventory. */
public final class ServicePartitionSupport {
    private static final Pattern SERVICE_CODE_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,63}$");
    private static final ObjectMapper JSON = new ObjectMapper();

    private ServicePartitionSupport() {
    }

    public static String normalizeServiceCode(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        String code = raw.trim().toLowerCase(Locale.ROOT);
        if (!SERVICE_CODE_PATTERN.matcher(code).matches()) {
            throw new IllegalArgumentException("serviceCode 格式无效，仅允许字母、数字、点、下划线和连字符（1-64 位）");
        }
        return code;
    }

    public static String fromMetadataMap(Map<String, Object> metadata) {
        Object raw = metadata == null ? null : metadata.get("serviceCode");
        if (raw == null) return null;
        if (!(raw instanceof String code)) throw new IllegalArgumentException("serviceCode 必须是字符串");
        return normalizeServiceCode(code);
    }

    /** Registration, heartbeat and signed inventories all hold the same project row lock. */
    static void bindProjectMode(ScanProjectMapper projects, ScanProjectEntity project, String serviceCode) {
        boolean partitioned = serviceCode != null;
        if (project.getSdkPartitioned() == null) {
            if (projects.setInitialSdkMode(project.getId(), partitioned) != 1) {
                throw new IllegalStateException("项目服务模式发生变化，请重试");
            }
            project.setSdkPartitioned(partitioned);
        } else if (project.getSdkPartitioned() != partitioned) {
            throw new IllegalArgumentException(partitioned
                    ? "项目已按单服务接入，不能使用 serviceCode"
                    : "项目已按微服务接入，请为每个服务提供 serviceCode");
        }
    }

    /** A corrupt service code must never be mistaken for an unpartitioned instance. */
    public static String instanceServiceCode(String jsonText) {
        if (!StringUtils.hasText(jsonText)) return null;
        try {
            JsonNode metadata = JSON.readTree(jsonText);
            if (metadata == null || !metadata.isObject()) throw new IllegalArgumentException("实例元数据格式无效");
            JsonNode code = metadata.get("serviceCode");
            if (code == null || code.isNull()) return null;
            if (!code.isTextual()) throw new IllegalArgumentException("serviceCode 必须是字符串");
            return normalizeServiceCode(code.textValue());
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("实例元数据格式无效", invalid);
        }
    }

    public static boolean matchesProjectMode(ScanProjectEntity project, String metadataJson) {
        try {
            return Boolean.TRUE.equals(project.getSdkPartitioned()) == (instanceServiceCode(metadataJson) != null);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static Optional<String> tryExtractContextPath(String metadataJson) {
        return tryExtractContextPath(JSON, metadataJson);
    }

    public static Optional<String> tryExtractContextPath(ObjectMapper mapper, String metadataJson) {
        return textField(mapper, metadataJson, "contextPath");
    }

    private static Optional<String> textField(ObjectMapper mapper, String json, String field) {
        if (!StringUtils.hasText(json)) return Optional.empty();
        try {
            JsonNode root = mapper.readTree(json);
            JsonNode value = root == null ? null : root.get(field);
            return value != null && value.isTextual() ? Optional.of(value.asText()) : Optional.empty();
        } catch (JsonProcessingException malformed) {
            return Optional.empty();
        }
    }

    public static String httpSourceKeyPrefix(String serviceCode) {
        return "mvc@" + Objects.requireNonNull(serviceCode, "serviceCode") + ":";
    }

    public static String partitionHttpSourceKey(String serviceCode, String sourceKey) {
        if (serviceCode == null || !StringUtils.hasText(sourceKey)) return sourceKey;
        String prefix = httpSourceKeyPrefix(serviceCode);
        if (sourceKey.startsWith(prefix)) return sourceKey;
        return prefix + (sourceKey.startsWith("mvc:") ? sourceKey.substring(4) : sourceKey);
    }
}

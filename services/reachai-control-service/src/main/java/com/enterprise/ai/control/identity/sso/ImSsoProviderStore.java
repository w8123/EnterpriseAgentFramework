package com.enterprise.ai.control.identity.sso;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.ai.control.identity.PlatformAuthProviderEntity;
import com.enterprise.ai.control.identity.PlatformAuthProviderMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads and writes WeCom / Feishu mobile OAuth configurations in {@code control_platform_auth_provider}.
 */
@Component
@RequiredArgsConstructor
public class ImSsoProviderStore {

    private static final String ACTIVE = "ACTIVE";
    private static final String INACTIVE = "INACTIVE";

    private final PlatformAuthProviderMapper mapper;
    private final ObjectMapper objectMapper;

    public List<ImSsoProvider> listAll() {
        return List.of(findOrEmpty(ImSsoProvider.WECOM), findOrEmpty(ImSsoProvider.FEISHU));
    }

    public ImSsoProvider findOrEmpty(String rawCode) {
        String code = ImSsoProvider.normalizeCode(rawCode);
        return find(code).orElseGet(() -> ImSsoProvider.empty(code));
    }

    public Optional<ImSsoProvider> find(String rawCode) {
        if (!StringUtils.hasText(rawCode)) return Optional.empty();
        String code;
        try {
            code = ImSsoProvider.normalizeCode(rawCode);
        } catch (IllegalArgumentException unsupported) {
            return Optional.empty();
        }
        PlatformAuthProviderEntity entity = entity(code);
        return entity == null ? Optional.empty() : Optional.of(toProvider(entity));
    }

    public ImSsoProvider save(ImSsoProvider provider) {
        PlatformAuthProviderEntity entity = entity(provider.code());
        LocalDateTime now = LocalDateTime.now();
        if (entity == null) {
            entity = new PlatformAuthProviderEntity();
            entity.setProviderCode(provider.code());
            entity.setCreatedAt(now);
        } else if (!ImSsoProvider.TYPE.equals(entity.getProviderType())) {
            throw new IllegalArgumentException("认证源编码已被占用：" + provider.code());
        }
        entity.setProviderType(ImSsoProvider.TYPE);
        entity.setProviderName(provider.label());
        entity.setStatus(provider.active() ? ACTIVE : INACTIVE);
        entity.setConfigJson(toJson(provider));
        entity.setUpdatedAt(now);
        if (entity.getId() == null) {
            mapper.insert(entity);
        } else {
            mapper.updateById(entity);
        }
        return toProvider(entity);
    }

    public Optional<String> resolveWecomVerifyContent(String fileName) {
        if (!StringUtils.hasText(fileName)) return Optional.empty();
        return find(ImSsoProvider.WECOM)
                .filter(p -> StringUtils.hasText(p.verifyFileName())
                        && fileName.trim().equals(p.verifyFileName())
                        && StringUtils.hasText(p.verifyFileContent()))
                .map(ImSsoProvider::verifyFileContent);
    }

    private PlatformAuthProviderEntity entity(String code) {
        PlatformAuthProviderEntity entity = mapper.selectOne(new LambdaQueryWrapper<PlatformAuthProviderEntity>()
                .eq(PlatformAuthProviderEntity::getProviderCode, code)
                .last("limit 1"));
        return entity != null && code.equals(entity.getProviderCode()) ? entity : null;
    }

    private ImSsoProvider toProvider(PlatformAuthProviderEntity entity) {
        Map<String, Object> config = parse(entity.getConfigJson());
        return new ImSsoProvider(
                entity.getProviderCode(),
                entity.getProviderName(),
                ImSsoProvider.TYPE.equals(entity.getProviderType()) && ACTIVE.equalsIgnoreCase(entity.getStatus()),
                text(config, "corpId"),
                text(config, "agentId"),
                text(config, "appId"),
                text(config, "secret"),
                text(config, "authorizeUrl"),
                text(config, "apiBaseUrl"),
                text(config, "verifyFileName"),
                text(config, "verifyFileContent"));
    }

    private String toJson(ImSsoProvider provider) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("corpId", provider.corpId());
        config.put("agentId", provider.agentId());
        config.put("appId", provider.appId());
        config.put("secret", provider.secretCipher());
        config.put("authorizeUrl", provider.authorizeUrl());
        config.put("apiBaseUrl", provider.apiBaseUrl());
        config.put("verifyFileName", provider.verifyFileName());
        config.put("verifyFileContent", provider.verifyFileContent());
        try {
            return objectMapper.writeValueAsString(config);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private Map<String, Object> parse(String json) {
        if (!StringUtils.hasText(json)) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException corrupt) {
            return Map.of();
        }
    }

    private static String text(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? null : String.valueOf(value);
    }
}

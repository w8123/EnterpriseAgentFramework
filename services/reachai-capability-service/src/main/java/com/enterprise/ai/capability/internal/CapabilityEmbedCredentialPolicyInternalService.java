package com.enterprise.ai.capability.internal;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistryCredentialMapper;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CapabilityEmbedCredentialPolicyInternalService {

    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };

    private final RegistryCredentialMapper credentialMapper;
    private final ObjectMapper objectMapper;
    private final RegistrySecurityService registrySecurityService;
    private ScanProjectMapper scanProjectMapper;

    @Autowired(required = false)
    void setScanProjectMapper(ScanProjectMapper scanProjectMapper) {
        this.scanProjectMapper = scanProjectMapper;
    }

    public List<EmbedCredentialPolicyView> listPolicies(String projectCode, String status, int limit) {
        LambdaQueryWrapper<RegistryCredentialEntity> wrapper = new LambdaQueryWrapper<RegistryCredentialEntity>()
                .eq(StringUtils.hasText(projectCode), RegistryCredentialEntity::getProjectCode, trim(projectCode))
                .eq(StringUtils.hasText(status), RegistryCredentialEntity::getStatus, trim(status))
                .orderByDesc(RegistryCredentialEntity::getUpdatedAt)
                .orderByDesc(RegistryCredentialEntity::getId)
                .last("limit " + safeLimit(limit, 200));
        return credentialMapper.selectList(wrapper).stream()
                .map(this::toView)
                .toList();
    }

    @org.springframework.transaction.annotation.Transactional
    public EmbedCredentialPolicyView updatePolicy(Long id, EmbedCredentialPolicyUpdate request) {
        if (id == null || request == null) throw new IllegalArgumentException("Missing credential policy");
        if (request.expected() == null) throw new PolicyConflict();
        var row = credentialMapper.selectOne(new LambdaQueryWrapper<RegistryCredentialEntity>()
                .eq(RegistryCredentialEntity::getId, id).last("FOR UPDATE"));
        if (row == null) throw new IllegalArgumentException("Credential not found");
        if (!toView(row).equals(request.expected())) throw new PolicyConflict();
        var change = request.agentChange();
        if (change != null) {
            requireText(change.agentId(), "agentId");
            var ids = new java.util.LinkedHashSet<>(readStringList(row.getAllowedAgentIdsJson()));
            // Only the project editor can change between an explicit list and unrestricted embedding.
            if (ids.isEmpty() || change.allow() == null || request.allowedOrigins() != null
                    || request.allowedAgentIds() != null || request.tokenTtlSeconds() != null || request.status() != null)
                throw new PolicyConflict();
            if (change.allow()) {
                ids.add(change.agentId());
            } else {
                ids.remove(change.agentId());
                if (StringUtils.hasText(change.keySlug())) ids.remove(change.keySlug());
                if (ids.isEmpty()) throw new PolicyConflict();
            }
            return toView(registrySecurityService.updateAgentAllowlist(id, List.copyOf(ids)));
        }
        if (request.allowedOrigins() == null || request.allowedAgentIds() == null || request.tokenTtlSeconds() == null)
            throw new IllegalArgumentException("Incomplete credential policy");
        return toView(registrySecurityService.updateAdministrativePolicy(id,
                request.allowedOrigins(), request.allowedAgentIds(), safeTtl(request.tokenTtlSeconds()), request.status()));
    }

    public record AgentChange(String agentId, String keySlug, Boolean allow) {}

    static final class PolicyConflict extends RuntimeException {}

    public EmbedTokenExchangeVerificationView verifyTokenExchange(String appKey,
                                                                  String timestamp,
                                                                  String nonce,
                                                                  String signature,
                                                                  EmbedTokenExchangeVerificationRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("embed token exchange request is required");
        }
        requireText(request.projectCode(), "projectCode");
        requireText(request.agentId(), "agentId");
        requireText(request.origin(), "origin");
        RegistryCredentialEntity credential = registrySecurityService.verifyRequired(
                request.projectCode(),
                new RegistrySecurityService.RegistrySignatureHeaders(appKey, timestamp, nonce, signature));
        ensureOriginAllowed(credential, request.origin());
        ensureAgentAllowed(credential, request.agentId());
        return new EmbedTokenExchangeVerificationView(
                credential.getProjectCode(),
                credential.getAppKey(),
                safeTtl(credential.getTokenTtlSeconds()));
    }

    private int safeLimit(int requested, int fallback) {
        int value = requested <= 0 ? fallback : requested;
        return Math.min(Math.max(value, 1), 1000);
    }

    private int safeTtl(Integer value) {
        if (value == null || value <= 0) {
            return 600;
        }
        return Math.min(value, 86_400);
    }

    private String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : value;
    }

    private void ensureOriginAllowed(RegistryCredentialEntity credential, String origin) {
        List<String> allowed = readStringList(effectiveAllowedOriginsJson(credential));
        if (allowed.isEmpty()) {
            if (localDevelopmentOrigin(origin)) {
                return;
            }
            throw new IllegalArgumentException("embed origin policy is empty for project: " + credential.getProjectCode()
                    + "; only localhost origins are allowed by default");
        }
        if (allowed.stream().noneMatch(pattern -> originAllowed(pattern, origin))) {
            throw new IllegalArgumentException("embed origin is not allowed: " + origin);
        }
    }

    private void ensureAgentAllowed(RegistryCredentialEntity credential, String agentId) {
        List<String> allowed = readStringList(credential.getAllowedAgentIdsJson());
        if (!allowed.isEmpty() && allowed.stream().noneMatch(agentId::equals)) {
            throw new IllegalArgumentException("agent is not allowed by embed policy: " + agentId);
        }
    }

    private boolean localDevelopmentOrigin(String origin) {
        if (!StringUtils.hasText(origin)) {
            return false;
        }
        try {
            URI uri = URI.create(origin.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && ("localhost".equalsIgnoreCase(host)
                    || "127.0.0.1".equals(host)
                    || "::1".equals(host));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private boolean originAllowed(String pattern, String origin) {
        if (!StringUtils.hasText(pattern) || !StringUtils.hasText(origin) || "*".equals(pattern.trim())) {
            return false;
        }
        String normalizedPattern = pattern.trim();
        if (!normalizedPattern.contains("*")) {
            return normalizedPattern.equals(origin);
        }
        if (!normalizedPattern.startsWith("https://*.") && !normalizedPattern.startsWith("http://*.")) {
            return false;
        }
        String suffix = normalizedPattern.substring(normalizedPattern.indexOf("*.") + 1);
        int schemeEnd = normalizedPattern.indexOf("://");
        String scheme = normalizedPattern.substring(0, schemeEnd + 3);
        if (!origin.startsWith(scheme) || !origin.endsWith(suffix)) {
            return false;
        }
        String subdomain = origin.substring(scheme.length(), origin.length() - suffix.length());
        return StringUtils.hasText(subdomain) && !subdomain.contains("/") && !subdomain.contains(":");
    }

    private List<String> readStringList(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, STRING_LIST_TYPE);
        } catch (Exception ex) {
            throw new IllegalArgumentException("embed policy json is invalid");
        }
    }

    private void requireText(String value, String name) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(name + " is required");
        }
    }

    private EmbedCredentialPolicyView toView(RegistryCredentialEntity entity) {
        return new EmbedCredentialPolicyView(
                entity.getId(),
                entity.getProjectId(),
                entity.getProjectCode(),
                entity.getAppKey(),
                effectiveAllowedOriginsJson(entity),
                entity.getAllowedAgentIdsJson(),
                entity.getTokenTtlSeconds(),
                entity.getStatus());
    }

    private String effectiveAllowedOriginsJson(RegistryCredentialEntity entity) {
        String raw = entity.getAllowedOriginsJson();
        if (StringUtils.hasText(raw) && !"[]".equals(raw.trim())) {
            return raw;
        }
        String derivedOrigin = resolveProjectBusinessOrigin(entity);
        if (derivedOrigin == null) {
            return raw;
        }
        try {
            return objectMapper.writeValueAsString(List.of(derivedOrigin));
        } catch (Exception ex) {
            return raw;
        }
    }

    private String resolveProjectBusinessOrigin(RegistryCredentialEntity entity) {
        if (scanProjectMapper == null || entity == null) {
            return null;
        }
        ScanProjectEntity project = null;
        if (entity.getProjectId() != null) {
            project = scanProjectMapper.selectById(entity.getProjectId());
        }
        if (project == null && StringUtils.hasText(entity.getProjectCode())) {
            project = scanProjectMapper.selectOne(new LambdaQueryWrapper<ScanProjectEntity>()
                    .eq(ScanProjectEntity::getProjectCode, entity.getProjectCode().trim())
                    .last("limit 1"));
        }
        return project == null ? null : RegistrySecurityService.extractHttpOrigin(project.getBusinessPageUrl());
    }

    public record EmbedCredentialPolicyView(
            Long id,
            Long projectId,
            String projectCode,
            String appKey,
            String allowedOriginsJson,
            String allowedAgentIdsJson,
            Integer tokenTtlSeconds,
            String status
    ) {
    }

    public record EmbedCredentialPolicyUpdate(
            List<String> allowedOrigins,
            List<String> allowedAgentIds,
            Integer tokenTtlSeconds,
            String status,
            EmbedCredentialPolicyView expected,
            AgentChange agentChange
    ) {
    }

    public record EmbedTokenExchangeVerificationRequest(
            String projectCode,
            String agentId,
            String origin
    ) {
    }

    public record EmbedTokenExchangeVerificationView(
            String projectCode,
            String appKey,
            Integer tokenTtlSeconds
    ) {
    }
}

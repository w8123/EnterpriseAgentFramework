package com.enterprise.ai.runtime.credential;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RuntimeWorkflowCredentialService {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final RuntimeWorkflowCredentialMapper mapper;
    private final RuntimeWorkflowCredentialCipher cipher;
    private final ObjectMapper objectMapper;

    public List<RuntimeWorkflowCredentialView> list(Long projectId, String projectCode) {
        boolean hasProject = projectId != null || StringUtils.hasText(projectCode);
        return mapper.selectList(Wrappers.<RuntimeWorkflowCredentialEntity>lambdaQuery()
                        .eq(RuntimeWorkflowCredentialEntity::getStatus, "ACTIVE")
                        .and(q -> {
                            q.eq(RuntimeWorkflowCredentialEntity::getScope, "GLOBAL");
                            if (hasProject) {
                                if (projectId != null) {
                                    q.or(w -> w.eq(RuntimeWorkflowCredentialEntity::getScope, "PROJECT")
                                            .eq(RuntimeWorkflowCredentialEntity::getProjectId, projectId));
                                }
                                if (StringUtils.hasText(projectCode)) {
                                    q.or(w -> w.eq(RuntimeWorkflowCredentialEntity::getScope, "PROJECT")
                                            .eq(RuntimeWorkflowCredentialEntity::getProjectCode, projectCode.trim()));
                                }
                            }
                        })
                        .orderByAsc(RuntimeWorkflowCredentialEntity::getName))
                .stream()
                .map(this::toView)
                .toList();
    }

    public Optional<RuntimeWorkflowCredentialView> findView(Long id) {
        if (id == null) {
            return Optional.empty();
        }
        RuntimeWorkflowCredentialEntity entity = mapper.selectById(id);
        return entity == null ? Optional.empty() : Optional.of(toView(entity));
    }

    @Transactional
    public RuntimeWorkflowCredentialView create(RuntimeWorkflowCredentialRequest request) {
        RuntimeWorkflowCredentialEntity entity = new RuntimeWorkflowCredentialEntity();
        fill(entity, request, false);
        if (!StringUtils.hasText(entity.getCredentialRef())) {
            entity.setCredentialRef("cred_" + UUID.randomUUID().toString().replace("-", ""));
        }
        LocalDateTime now = LocalDateTime.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        mapper.insert(entity);
        return toView(entity);
    }

    @Transactional
    public RuntimeWorkflowCredentialView update(Long id, RuntimeWorkflowCredentialRequest request) {
        RuntimeWorkflowCredentialEntity entity = mapper.selectById(id);
        if (entity == null) {
            throw new IllegalArgumentException("Credential not found: " + id);
        }
        fill(entity, request, true);
        entity.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(entity);
        return toView(entity);
    }

    @Transactional
    public void delete(Long id) {
        RuntimeWorkflowCredentialEntity entity = mapper.selectById(id);
        if (entity == null) {
            return;
        }
        entity.setStatus("DISABLED");
        entity.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(entity);
    }

    /**
     * Fail-closed resolve: load by credentialRef + ACTIVE, then authorize by trusted identity.
     * PROJECT credentials require a trusted project identity; conflicting id/code pairs are denied.
     */
    public Optional<RuntimeWorkflowCredentialRuntime> resolve(String credentialRef, WorkflowExecutionIdentity identity) {
        if (!StringUtils.hasText(credentialRef)) {
            return Optional.empty();
        }
        RuntimeWorkflowCredentialEntity entity = mapper.selectOne(Wrappers.<RuntimeWorkflowCredentialEntity>lambdaQuery()
                .eq(RuntimeWorkflowCredentialEntity::getCredentialRef, credentialRef.trim())
                .eq(RuntimeWorkflowCredentialEntity::getStatus, "ACTIVE")
                .last("LIMIT 1"));
        if (entity == null || !isAuthorized(entity, identity)) {
            return Optional.empty();
        }
        String canonicalType = WorkflowCredentialTypes.normalizeType(entity.getType());
        Map<String, Object> secret = WorkflowCredentialTypes.validateAndNormalizeSecret(
                canonicalType, readSecret(entity));
        return Optional.of(new RuntimeWorkflowCredentialRuntime(
                entity.getCredentialRef(),
                entity.getName(),
                canonicalType,
                secret,
                revision(entity)));
    }

    private boolean isAuthorized(RuntimeWorkflowCredentialEntity entity, WorkflowExecutionIdentity identity) {
        String scope = entity.getScope() == null ? "PROJECT" : entity.getScope().trim().toUpperCase(Locale.ROOT);
        if ("GLOBAL".equals(scope)) {
            return true;
        }
        if (!"PROJECT".equals(scope)) {
            return false;
        }
        WorkflowExecutionIdentity trusted = identity == null
                ? WorkflowExecutionIdentity.untrustedDebug()
                : identity;
        return trusted.authorizeProjectCredential(entity.getProjectId(), entity.getProjectCode());
    }

    private void fill(RuntimeWorkflowCredentialEntity entity,
                      RuntimeWorkflowCredentialRequest request,
                      boolean preserveEmptySecret) {
        if (request == null) {
            throw new IllegalArgumentException("Credential request is required");
        }
        String canonicalType = WorkflowCredentialTypes.normalizeType(request.type());
        if (preserveEmptySecret && request.secret() == null) {
            if (!canonicalType.equals(WorkflowCredentialTypes.normalizeType(entity.getType()))) {
                throw new IllegalArgumentException("Changing credential type requires a new secret");
            }
            WorkflowCredentialTypes.validateAndNormalizeSecret(canonicalType, readSecret(entity));
        }
        if (StringUtils.hasText(request.credentialRef())) {
            entity.setCredentialRef(request.credentialRef().trim());
        }
        entity.setName(required(request.name(), "name"));
        entity.setType(canonicalType);
        entity.setProjectId(request.projectId());
        entity.setProjectCode(trimToNull(request.projectCode()));
        String scope = StringUtils.hasText(request.scope()) ? request.scope().trim().toUpperCase(Locale.ROOT) : "PROJECT";
        if (!"GLOBAL".equals(scope) && !"PROJECT".equals(scope)) {
            throw new IllegalArgumentException("Credential scope must be GLOBAL or PROJECT");
        }
        if ("PROJECT".equals(scope) && request.projectId() == null && !StringUtils.hasText(request.projectCode())) {
            throw new IllegalArgumentException("PROJECT credential requires projectId or projectCode");
        }
        entity.setScope(scope);
        entity.setStatus(StringUtils.hasText(request.status()) ? request.status().trim().toUpperCase(Locale.ROOT) : "ACTIVE");
        if (!preserveEmptySecret || request.secret() != null) {
            Map<String, Object> normalized = WorkflowCredentialTypes.validateAndNormalizeSecret(
                    canonicalType, request.secret());
            entity.setSecretJson(cipher.encrypt(toJson(normalized)));
        }
    }

    private RuntimeWorkflowCredentialView toView(RuntimeWorkflowCredentialEntity entity) {
        // A damaged row must remain manageable without displaying unverifiable secret fields.
        String type = entity.getType();
        Map<String, Object> preview;
        try {
            type = WorkflowCredentialTypes.normalizeType(type);
            preview = mask(WorkflowCredentialTypes.validateAndNormalizeSecret(type, readSecret(entity)));
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            preview = Map.of();
        }
        return new RuntimeWorkflowCredentialView(
                entity.getId(),
                entity.getCredentialRef(),
                entity.getName(),
                type,
                entity.getProjectId(),
                entity.getProjectCode(),
                entity.getScope(),
                entity.getStatus(),
                preview,
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    private Map<String, Object> readSecret(RuntimeWorkflowCredentialEntity entity) {
        try {
            String json = cipher.decrypt(entity.getSecretJson());
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid encrypted workflow credential content", invalid);
        }
    }

    private Map<String, Object> mask(Map<String, Object> secret) {
        Map<String, Object> masked = new LinkedHashMap<>();
        secret.forEach((key, value) -> masked.put(key, maskValue(value)));
        // How to sign in is settings an admin must be able to read back; body secrets and URL query params stay hidden.
        if (secret.get(WorkflowCredentialTypes.LOGIN) instanceof Map<?, ?> login) {
            Map<String, Object> shown = new LinkedHashMap<>();
            login.forEach((key, value) -> {
                String field = String.valueOf(key);
                if ("body".equals(field)) {
                    shown.put(field, maskLoginBody(value));
                } else if ("url".equals(field)) {
                    shown.put(field, maskUrlQuery(value));
                } else {
                    shown.put(field, value);
                }
            });
            masked.put(WorkflowCredentialTypes.LOGIN, shown);
            masked.remove("token");
            masked.remove("apiKey");
        }
        return masked;
    }

    private Object maskLoginBody(Object value) {
        if (value == null) return "";
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> masked = new LinkedHashMap<>();
            map.forEach((k, v) -> masked.put(String.valueOf(k), "******"));
            return masked;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? "" : "******";
    }

    private Object maskUrlQuery(Object value) {
        if (value == null) return "";
        String raw = String.valueOf(value).trim();
        int queryIdx = raw.indexOf('?');
        return queryIdx >= 0 ? raw.substring(0, queryIdx) + "?***" : raw;
    }

    private Object maskValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> masked = new LinkedHashMap<>();
            map.forEach((key, child) -> masked.put(String.valueOf(key), maskValue(child)));
            return masked;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(this::maskValue).toList();
        }
        String text = value == null ? "" : String.valueOf(value);
        if (text.isBlank()) {
            return "";
        }
        return text.length() <= 4 ? "****" : text.substring(0, 2) + "****" + text.substring(text.length() - 2);
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid credential secret", ex);
        }
    }

    /** API Console accepts only an ACTIVE PROJECT credential owned by its attested project. */
    public Optional<RuntimeWorkflowCredentialRuntime> resolveProjectCredential(
            String credentialRef, Long projectId, String projectCode) {
        if (!StringUtils.hasText(credentialRef) || projectId == null || !StringUtils.hasText(projectCode)) {
            return Optional.empty();
        }
        RuntimeWorkflowCredentialEntity entity = mapper.selectOne(Wrappers.<RuntimeWorkflowCredentialEntity>lambdaQuery()
                .eq(RuntimeWorkflowCredentialEntity::getCredentialRef, credentialRef.trim())
                .eq(RuntimeWorkflowCredentialEntity::getStatus, "ACTIVE")
                .eq(RuntimeWorkflowCredentialEntity::getScope, "PROJECT").last("LIMIT 1"));
        WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromAgent(projectId, projectCode);
        if (entity == null || !isAuthorized(entity, identity)) return Optional.empty();
        String type = WorkflowCredentialTypes.normalizeType(entity.getType());
        return Optional.of(new RuntimeWorkflowCredentialRuntime(entity.getCredentialRef(), entity.getName(), type,
                WorkflowCredentialTypes.validateAndNormalizeSecret(type, readSecret(entity)), revision(entity)));
    }

    private String revision(RuntimeWorkflowCredentialEntity entity) {
        try {
            String material = entity.getId() + ":" + entity.getScope() + ":" + entity.getProjectId()
                    + ":" + entity.getProjectCode() + ":" + entity.getStatus() + ":" + entity.getSecretJson();
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("Credential revision unavailable", failure);
        }
    }

    private String required(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException("Credential " + field + " is required");
        }
        return value.trim();
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}

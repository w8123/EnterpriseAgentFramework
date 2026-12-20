package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Manages per-workflow external API enablement, legacy rotating SHA-256 secret credentials,
 * and named multi-API-Keys with optional expiry and per-key rate limits.
 *
 * <p>Plaintext secrets are never persisted and are returned at most once when first generated
 * or explicitly rotated. External requests must supply both a valid {@code workflowId} and the
 * matching secret via HTTP headers.</p>
 */
@Service
public class WorkflowExternalApiAccessService {

    public static final String SECRET_PREFIX = "rwk_";
    public static final String KEY_ID_PREFIX = "wfk_";
    private static final int SECRET_RANDOM_BYTES = 32;
    private static final int KEY_ID_RANDOM_BYTES = 12;
    private static final int SECRET_TOTAL_LENGTH = SECRET_PREFIX.length() + SECRET_RANDOM_BYTES * 2;
    private static final int MAX_ACTIVE_KEYS_PER_WORKFLOW = 20;
    private static final int MAX_KEY_NAME_LENGTH = 64;
    private static final int MAX_KEY_RATE_LIMIT = 10_000;
    private static final String WORKFLOW_ID_PATTERN = "[A-Za-z0-9._:-]{1,96}";
    private static final String KEY_ID_PATTERN = "wfk_[0-9a-f]{24}";

    private final ControlWorkflowApiAccessMapper mapper;
    private final PlatformAuthAuditService auditService;
    private final SecureRandom secureRandom = new SecureRandom();
    private ControlWorkflowApiKeyMapper keyMapper;

    @Autowired
    public WorkflowExternalApiAccessService(ControlWorkflowApiAccessMapper mapper,
                                            PlatformAuthAuditService auditService) {
        this.mapper = mapper;
        this.auditService = auditService;
    }

    @Autowired(required = false)
    public void setKeyMapper(ControlWorkflowApiKeyMapper keyMapper) {
        this.keyMapper = keyMapper;
    }

    public record WorkflowMeta(
            String workflowId,
            Long projectId,
            String projectCode,
            String workflowName,
            String keySlug,
            boolean hasPublishedVersion,
            Long activeVersionId,
            Integer activeVersionNo) {
    }

    public record AccessView(
            String workflowId,
            Long projectId,
            String projectCode,
            String workflowName,
            String keySlug,
            boolean enabled,
            boolean hasSecret,
            String secretHint,
            int secretVersion,
            LocalDateTime secretRotatedAt,
            LocalDateTime lastUsedAt,
            boolean hasPublishedVersion,
            Long activeVersionId,
            Integer activeVersionNo,
            String endpointBasePath) {
    }

    public record AccessMutationResult(
            AccessView access,
            String secret) {
    }

    public record VerifiedAccess(
            String workflowId,
            Long projectId,
            String projectCode,
            int secretVersion,
            String keyId,
            Integer rateLimitPerMinute) {
        public VerifiedAccess(String workflowId, Long projectId, String projectCode, int secretVersion) {
            this(workflowId, projectId, projectCode, secretVersion, null, null);
        }
    }

    public record KeyView(
            String keyId,
            String workflowId,
            String name,
            String secretHint,
            Integer rateLimitPerMinute,
            LocalDateTime expiresAt,
            LocalDateTime revokedAt,
            LocalDateTime lastUsedAt,
            LocalDateTime createdAt,
            boolean active) {
    }

    public record KeyCreationResult(
            KeyView key,
            String secret) {
    }

    public record EnabledWorkflowAccess(
            String workflowId,
            Long projectId,
            String projectCode) {
    }

    public List<EnabledWorkflowAccess> listEnabledByProjectCodes(List<String> projectCodes) {
        if (projectCodes == null || projectCodes.isEmpty()) {
            return List.of();
        }
        List<ControlWorkflowApiAccessEntity> rows = mapper.listEnabledByProjectCodes(projectCodes);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream()
                .filter(row -> row != null
                        && StringUtils.hasText(row.getWorkflowId())
                        && Boolean.TRUE.equals(row.getEnabled()))
                .map(row -> new EnabledWorkflowAccess(
                        row.getWorkflowId().trim(),
                        row.getProjectId(),
                        trimOrNull(row.getProjectCode())))
                .toList();
    }

    public java.util.Optional<EnabledWorkflowAccess> findEnabledWorkflow(String workflowId) {
        if (!StringUtils.hasText(workflowId)) {
            return java.util.Optional.empty();
        }
        ControlWorkflowApiAccessEntity entity = mapper.selectById(workflowId.trim());
        if (entity == null
                || !StringUtils.hasText(entity.getWorkflowId())
                || !Boolean.TRUE.equals(entity.getEnabled())) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new EnabledWorkflowAccess(
                entity.getWorkflowId().trim(),
                entity.getProjectId(),
                trimOrNull(entity.getProjectCode())));
    }

    public AccessView getAccess(WorkflowMeta workflow) {
        String workflowId = requireWorkflowId(workflow == null ? null : workflow.workflowId());
        ControlWorkflowApiAccessEntity entity = mapper.selectById(workflowId);
        return toView(workflow, entity);
    }

    @Transactional
    public AccessMutationResult updateEnabled(PlatformAuthenticatedSession actor,
                                              WorkflowMeta workflow,
                                              boolean enabled) {
        Long actorUserId = requireActorUserId(actor);
        String workflowId = requireWorkflowId(workflow == null ? null : workflow.workflowId());
        LocalDateTime now = LocalDateTime.now();
        ControlWorkflowApiAccessEntity existing = mapper.selectById(workflowId);
        String issuedSecret = null;

        if (existing == null) {
            if (!enabled) {
                return new AccessMutationResult(toView(workflow, null), null);
            }
            issuedSecret = generateRawSecret();
            ControlWorkflowApiAccessEntity created = new ControlWorkflowApiAccessEntity();
            created.setWorkflowId(workflowId);
            created.setProjectId(workflow.projectId());
            created.setProjectCode(trimOrNull(workflow.projectCode()));
            created.setEnabled(true);
            created.setSecretHash(digest(issuedSecret));
            created.setSecretHint(secretHint(issuedSecret));
            created.setSecretVersion(1);
            created.setCreatedByUserId(actorUserId);
            created.setUpdatedByUserId(actorUserId);
            created.setSecretRotatedAt(now);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            mapper.insert(created);
            existing = created;
        } else {
            existing.setProjectId(workflow.projectId());
            existing.setProjectCode(trimOrNull(workflow.projectCode()));
            existing.setEnabled(enabled);
            existing.setUpdatedByUserId(actorUserId);
            existing.setUpdatedAt(now);
            if (enabled && !StringUtils.hasText(existing.getSecretHash())) {
                issuedSecret = generateRawSecret();
                int nextVersion = Math.max(1, (existing.getSecretVersion() == null ? 0 : existing.getSecretVersion()) + 1);
                existing.setSecretHash(digest(issuedSecret));
                existing.setSecretHint(secretHint(issuedSecret));
                existing.setSecretVersion(nextVersion);
                existing.setSecretRotatedAt(now);
            }
            mapper.updateById(existing);
        }

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("enabled", enabled);
        auditPayload.put("secretVersion", existing.getSecretVersion() == null ? 0 : existing.getSecretVersion());
        auditPayload.put("generatedSecret", issuedSecret != null);
        if (StringUtils.hasText(workflow.projectCode())) {
            auditPayload.put("projectCode", workflow.projectCode().trim());
        }
        auditService.record(actor,
                enabled ? "WORKFLOW_EXTERNAL_API_ENABLED" : "WORKFLOW_EXTERNAL_API_DISABLED",
                "WORKFLOW_EXTERNAL_API",
                workflowId,
                auditPayload);
        return new AccessMutationResult(toView(workflow, existing), issuedSecret);
    }

    @Transactional
    public AccessMutationResult rotateSecret(PlatformAuthenticatedSession actor,
                                             WorkflowMeta workflow) {
        Long actorUserId = requireActorUserId(actor);
        String workflowId = requireWorkflowId(workflow == null ? null : workflow.workflowId());
        LocalDateTime now = LocalDateTime.now();
        String newSecret = generateRawSecret();
        ControlWorkflowApiAccessEntity existing = mapper.selectById(workflowId);
        if (existing == null) {
            ControlWorkflowApiAccessEntity created = new ControlWorkflowApiAccessEntity();
            created.setWorkflowId(workflowId);
            created.setProjectId(workflow.projectId());
            created.setProjectCode(trimOrNull(workflow.projectCode()));
            created.setEnabled(false);
            created.setSecretHash(digest(newSecret));
            created.setSecretHint(secretHint(newSecret));
            created.setSecretVersion(1);
            created.setCreatedByUserId(actorUserId);
            created.setUpdatedByUserId(actorUserId);
            created.setSecretRotatedAt(now);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            mapper.insert(created);
            existing = created;
        } else {
            int nextVersion = Math.max(1, (existing.getSecretVersion() == null ? 0 : existing.getSecretVersion()) + 1);
            existing.setProjectId(workflow.projectId());
            existing.setProjectCode(trimOrNull(workflow.projectCode()));
            existing.setSecretHash(digest(newSecret));
            existing.setSecretHint(secretHint(newSecret));
            existing.setSecretVersion(nextVersion);
            existing.setUpdatedByUserId(actorUserId);
            existing.setSecretRotatedAt(now);
            existing.setUpdatedAt(now);
            mapper.updateById(existing);
        }

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("enabled", Boolean.TRUE.equals(existing.getEnabled()));
        auditPayload.put("secretVersion", existing.getSecretVersion());
        if (StringUtils.hasText(workflow.projectCode())) {
            auditPayload.put("projectCode", workflow.projectCode().trim());
        }
        auditService.record(actor,
                "WORKFLOW_EXTERNAL_API_SECRET_ROTATED",
                "WORKFLOW_EXTERNAL_API",
                workflowId,
                auditPayload);
        return new AccessMutationResult(toView(workflow, existing), newSecret);
    }

    public List<KeyView> listKeys(WorkflowMeta workflow) {
        String workflowId = requireWorkflowId(workflow == null ? null : workflow.workflowId());
        if (keyMapper == null) {
            return List.of();
        }
        LocalDateTime now = LocalDateTime.now();
        List<ControlWorkflowApiKeyEntity> rows = keyMapper.listByWorkflow(workflowId);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream().map(row -> toKeyView(row, now)).toList();
    }

    @Transactional
    public KeyCreationResult createKey(PlatformAuthenticatedSession actor,
                                       WorkflowMeta workflow,
                                       String rawName,
                                       LocalDateTime expiresAt,
                                       Integer rateLimitPerMinute) {
        Long actorUserId = requireActorUserId(actor);
        String workflowId = requireWorkflowId(workflow == null ? null : workflow.workflowId());
        if (keyMapper == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "多 API Key 存储暂不可用");
        }
        String name = trimOrNull(rawName);
        if (name == null || name.length() > MAX_KEY_NAME_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Key 名称不能为空且长度不能超过 " + MAX_KEY_NAME_LENGTH + " 个字符");
        }
        LocalDateTime now = LocalDateTime.now();
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "过期时间必须晚于当前时间");
        }
        if (rateLimitPerMinute != null && (rateLimitPerMinute < 1 || rateLimitPerMinute > MAX_KEY_RATE_LIMIT)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单 Key 每分钟限流需在 1~" + MAX_KEY_RATE_LIMIT + " 之间");
        }
        List<ControlWorkflowApiKeyEntity> existingKeys = keyMapper.listByWorkflow(workflowId);
        long activeCount = existingKeys == null ? 0 : existingKeys.stream()
                .filter(k -> isKeyActive(k, now))
                .count();
        if (activeCount >= MAX_ACTIVE_KEYS_PER_WORKFLOW) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单个工作流最多保留 " + MAX_ACTIVE_KEYS_PER_WORKFLOW + " 个有效 API Key");
        }

        // Ensure parent workflow external-api row exists so project scope & master toggle are tracked.
        ControlWorkflowApiAccessEntity parent = mapper.selectById(workflowId);
        if (parent == null) {
            ControlWorkflowApiAccessEntity createdParent = new ControlWorkflowApiAccessEntity();
            createdParent.setWorkflowId(workflowId);
            createdParent.setProjectId(workflow.projectId());
            createdParent.setProjectCode(trimOrNull(workflow.projectCode()));
            createdParent.setEnabled(false);
            createdParent.setSecretVersion(0);
            createdParent.setCreatedByUserId(actorUserId);
            createdParent.setUpdatedByUserId(actorUserId);
            createdParent.setCreatedAt(now);
            createdParent.setUpdatedAt(now);
            mapper.insert(createdParent);
        }

        String keyId = generateKeyId();
        String rawSecret = generateRawSecret();
        ControlWorkflowApiKeyEntity entity = new ControlWorkflowApiKeyEntity();
        entity.setKeyId(keyId);
        entity.setWorkflowId(workflowId);
        entity.setName(name);
        entity.setSecretHash(digest(rawSecret));
        entity.setSecretHint(secretHint(rawSecret));
        entity.setRateLimitPerMinute(rateLimitPerMinute);
        entity.setExpiresAt(expiresAt);
        entity.setCreatedByUserId(actorUserId);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        keyMapper.insert(entity);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("keyId", keyId);
        auditPayload.put("name", name);
        if (rateLimitPerMinute != null) {
            auditPayload.put("rateLimitPerMinute", rateLimitPerMinute);
        }
        if (expiresAt != null) {
            auditPayload.put("expiresAt", expiresAt.toString());
        }
        if (StringUtils.hasText(workflow.projectCode())) {
            auditPayload.put("projectCode", workflow.projectCode().trim());
        }
        auditService.record(actor, "WORKFLOW_EXTERNAL_API_KEY_CREATED", "WORKFLOW_EXTERNAL_API", workflowId, auditPayload);
        return new KeyCreationResult(toKeyView(entity, now), rawSecret);
    }

    @Transactional
    public KeyView revokeKey(PlatformAuthenticatedSession actor,
                             WorkflowMeta workflow,
                             String rawKeyId) {
        Long actorUserId = requireActorUserId(actor);
        String workflowId = requireWorkflowId(workflow == null ? null : workflow.workflowId());
        if (keyMapper == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "多 API Key 存储暂不可用");
        }
        String keyId = trimOrNull(rawKeyId);
        if (keyId == null || !keyId.matches(KEY_ID_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "keyId is invalid");
        }
        ControlWorkflowApiKeyEntity existing = keyMapper.findByWorkflowAndKeyId(workflowId, keyId);
        if (existing == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "API Key 不存在");
        }
        LocalDateTime now = LocalDateTime.now();
        if (existing.getRevokedAt() == null) {
            keyMapper.revoke(workflowId, keyId, actorUserId, now);
            existing.setRevokedAt(now);
            existing.setRevokedByUserId(actorUserId);
            existing.setUpdatedAt(now);
            Map<String, Object> auditPayload = new LinkedHashMap<>();
            auditPayload.put("keyId", keyId);
            auditPayload.put("name", existing.getName());
            if (StringUtils.hasText(workflow.projectCode())) {
                auditPayload.put("projectCode", workflow.projectCode().trim());
            }
            auditService.record(actor, "WORKFLOW_EXTERNAL_API_KEY_REVOKED", "WORKFLOW_EXTERNAL_API", workflowId, auditPayload);
        }
        return toKeyView(existing, now);
    }

    /**
     * Authenticates an external workflow API request. Always validates the secret in constant time
     * before distinguishing a disabled workflow so unauthorized callers cannot enumerate workflow IDs.
     * Supports named keys in {@code control_workflow_api_key} as well as the legacy single secret.
     */
    public VerifiedAccess authenticate(String workflowId, String rawSecret) {
        if (!isValidWorkflowId(workflowId) || !isValidSecretSyntax(rawSecret)) {
            throw unauthorized();
        }
        String wfId = workflowId.trim();
        ControlWorkflowApiAccessEntity entity = mapper.selectById(wfId);
        String actualHash = digest(rawSecret.trim());

        if (keyMapper != null) {
            ControlWorkflowApiKeyEntity matchedKey = keyMapper.findByWorkflowAndHash(wfId, actualHash);
            if (matchedKey != null) {
                String keyHash = matchedKey.getSecretHash();
                if (keyHash == null
                        || keyHash.length() != 64
                        || !MessageDigest.isEqual(
                                actualHash.getBytes(StandardCharsets.UTF_8),
                                keyHash.getBytes(StandardCharsets.UTF_8))) {
                    throw unauthorized();
                }
                LocalDateTime now = LocalDateTime.now();
                if (!isKeyActive(matchedKey, now)) {
                    throw unauthorized();
                }
                if (entity == null || !Boolean.TRUE.equals(entity.getEnabled())) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该工作流未开启对外 API 访问");
                }
                int touched = keyMapper.touchLastUsed(matchedKey.getKeyId(), keyHash, now);
                if (touched != 1) {
                    throw unauthorized();
                }
                int version = entity.getSecretVersion() == null ? 0 : entity.getSecretVersion();
                return new VerifiedAccess(
                        wfId,
                        entity.getProjectId(),
                        trimOrNull(entity.getProjectCode()),
                        version,
                        matchedKey.getKeyId(),
                        matchedKey.getRateLimitPerMinute());
            }
        }

        String expectedHash = entity == null ? null : entity.getSecretHash();
        if (expectedHash == null
                || expectedHash.length() != 64
                || !MessageDigest.isEqual(
                        actualHash.getBytes(StandardCharsets.UTF_8),
                        expectedHash.getBytes(StandardCharsets.UTF_8))) {
            throw unauthorized();
        }
        if (!Boolean.TRUE.equals(entity.getEnabled())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该工作流未开启对外 API 访问");
        }
        LocalDateTime now = LocalDateTime.now();
        int touched = mapper.touchLastUsed(wfId, expectedHash, now);
        if (touched != 1) {
            throw unauthorized();
        }
        int version = entity.getSecretVersion() == null ? 0 : entity.getSecretVersion();
        return new VerifiedAccess(wfId, entity.getProjectId(), trimOrNull(entity.getProjectCode()), version);
    }

    public void deleteForWorkflow(String workflowId) {
        if (!isValidWorkflowId(workflowId)) {
            return;
        }
        String wfId = workflowId.trim();
        if (keyMapper != null) {
            keyMapper.deleteByWorkflow(wfId);
        }
        mapper.deleteById(wfId);
    }

    private static boolean isKeyActive(ControlWorkflowApiKeyEntity key, LocalDateTime now) {
        if (key == null || key.getRevokedAt() != null) {
            return false;
        }
        return key.getExpiresAt() == null || key.getExpiresAt().isAfter(now);
    }

    private static KeyView toKeyView(ControlWorkflowApiKeyEntity entity, LocalDateTime now) {
        return new KeyView(
                entity.getKeyId(),
                entity.getWorkflowId(),
                entity.getName(),
                entity.getSecretHint(),
                entity.getRateLimitPerMinute(),
                entity.getExpiresAt(),
                entity.getRevokedAt(),
                entity.getLastUsedAt(),
                entity.getCreatedAt(),
                isKeyActive(entity, now));
    }

    private String generateKeyId() {
        byte[] bytes = new byte[KEY_ID_RANDOM_BYTES];
        secureRandom.nextBytes(bytes);
        return KEY_ID_PREFIX + HexFormat.of().formatHex(bytes);
    }

    private AccessView toView(WorkflowMeta workflow, ControlWorkflowApiAccessEntity entity) {
        boolean enabled = entity != null && Boolean.TRUE.equals(entity.getEnabled());
        boolean hasSecret = entity != null && StringUtils.hasText(entity.getSecretHash());
        int secretVersion = entity == null || entity.getSecretVersion() == null ? 0 : entity.getSecretVersion();
        return new AccessView(
                workflow.workflowId(),
                workflow.projectId(),
                trimOrNull(workflow.projectCode()),
                workflow.workflowName(),
                workflow.keySlug(),
                enabled,
                hasSecret,
                hasSecret ? entity.getSecretHint() : null,
                secretVersion,
                entity == null ? null : entity.getSecretRotatedAt(),
                entity == null ? null : entity.getLastUsedAt(),
                workflow.hasPublishedVersion(),
                workflow.activeVersionId(),
                workflow.activeVersionNo(),
                "/api/v1/workflows/" + workflow.workflowId());
    }

    private String generateRawSecret() {
        byte[] bytes = new byte[SECRET_RANDOM_BYTES];
        secureRandom.nextBytes(bytes);
        return SECRET_PREFIX + HexFormat.of().formatHex(bytes);
    }

    static String secretHint(String rawSecret) {
        if (rawSecret == null || rawSecret.length() < 16) {
            return SECRET_PREFIX + "***";
        }
        return rawSecret.substring(0, 12) + "..." + rawSecret.substring(rawSecret.length() - 4);
    }

    static String digest(String rawSecret) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(rawSecret.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    static boolean isValidWorkflowId(String workflowId) {
        return StringUtils.hasText(workflowId) && workflowId.trim().matches(WORKFLOW_ID_PATTERN);
    }

    static boolean isValidSecretSyntax(String rawSecret) {
        if (!StringUtils.hasText(rawSecret)) {
            return false;
        }
        String trimmed = rawSecret.trim();
        if (trimmed.length() != SECRET_TOTAL_LENGTH || !trimmed.startsWith(SECRET_PREFIX)) {
            return false;
        }
        for (int i = SECRET_PREFIX.length(); i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static String requireWorkflowId(String workflowId) {
        if (!isValidWorkflowId(workflowId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "workflowId is invalid");
        }
        return workflowId.trim();
    }

    private static Long requireActorUserId(PlatformAuthenticatedSession actor) {
        if (actor == null || actor.user() == null || actor.user().getId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session is required");
        }
        return actor.user().getId();
    }

    private static String trimOrNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "工作流 ID 或访问秘钥无效");
    }
}

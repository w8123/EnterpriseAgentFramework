package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.workflow.WorkflowDeletionReceipts;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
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
import java.util.function.Supplier;

/** The workflow switch gates employee access and all independently revocable API keys. */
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
    private static final String KEY_ID_PATTERN = "wfk_[0-9a-f]{24}";

    private final ControlWorkflowApiAccessMapper mapper;
    private final PlatformAuthAuditService auditService;
    private final SecureRandom secureRandom = new SecureRandom();
    private final ControlWorkflowApiKeyMapper keyMapper;
    private final WorkflowExternalApiAuthorization authorization;

    public WorkflowExternalApiAccessService(ControlWorkflowApiAccessMapper mapper,
                                            PlatformAuthAuditService auditService,
                                            ControlWorkflowApiKeyMapper keyMapper,
                                            WorkflowExternalApiAuthorization authorization) {
        this.mapper = mapper;
        this.auditService = auditService;
        this.keyMapper = keyMapper;
        this.authorization = authorization;
    }

    public record WorkflowMeta(
            String workflowId,
            Long projectId,
            String projectCode,
            String workflowName,
            String keySlug,
            boolean hasPublishedVersion,
            Long activeVersionId,
            String activeVersion) {
    }

    public record AccessView(
            String workflowId,
            Long projectId,
            String projectCode,
            String workflowName,
            String keySlug,
            boolean enabled,
            boolean hasPublishedVersion,
            Long activeVersionId,
            String activeVersion,
            String endpointBasePath) {
    }

    public record VerifiedAccess(
            String workflowId,
            Long projectId,
            String projectCode,
            String keyId,
            Integer rateLimitPerMinute) {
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

    WorkflowMeta requireReadable(PlatformAuthenticatedSession actor, String id) {
        return authorization.require(actor, requireWorkflowId(id), PlatformPermissions.WORKFLOW_READ);
    }

    private record LockedAccess(ControlWorkflowApiAccessEntity row, boolean created) {}

    // READ_COMMITTED does not lock an absent row. Reserve the workflow ID before consulting
    // Runtime. Only an uncommitted reservation has no creator. It must be completed or removed.
    private LockedAccess lockAccess(String workflowId, Long actorUserId) {
        var row = mapper.lockById(workflowId);
        if (row != null) return new LockedAccess(row, false);
        try {
            mapper.reserve(workflowId);
        } catch (DuplicateKeyException concurrentInsert) {
            // A competing first writer committed on a database using plain INSERT.
            var winner = mapper.lockById(workflowId);
            if (winner == null) throw concurrentInsert;
            return new LockedAccess(winner, false);
        }
        row = mapper.lockById(workflowId);
        if (row == null) throw new IllegalStateException("Workflow access reservation missing");
        if (row.getCreatedByUserId() != null) return new LockedAccess(row, false);
        row.setCreatedByUserId(actorUserId);
        row.setUpdatedByUserId(actorUserId);
        return new LockedAccess(row, true);
    }

    private WorkflowMeta authorizeWrite(PlatformAuthenticatedSession actor, String workflowId, LockedAccess lock) {
        WorkflowMeta workflow = authorization.require(actor, workflowId, PlatformPermissions.WORKFLOW_PUBLISH);
        lock.row().setProjectId(workflow.projectId());
        lock.row().setProjectCode(trimOrNull(workflow.projectCode()));
        return workflow;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccessView updateEnabled(PlatformAuthenticatedSession actor, String id, boolean enabled) {
        Long actorUserId = requireActorUserId(actor);
        String workflowId = requireWorkflowId(id);
        LockedAccess lock = lockAccess(workflowId, actorUserId);
        WorkflowMeta workflow = authorizeWrite(actor, workflowId, lock);
        if (lock.created() && !enabled) {
            mapper.deleteById(workflowId);
            return toView(workflow, null);
        }
        var existing = lock.row();
        existing.setEnabled(enabled);
        existing.setUpdatedByUserId(actorUserId);
        existing.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(existing);

        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("enabled", enabled);
        if (StringUtils.hasText(workflow.projectCode())) {
            auditPayload.put("projectCode", workflow.projectCode().trim());
        }
        auditService.record(actor,
                enabled ? "WORKFLOW_EXTERNAL_API_ENABLED" : "WORKFLOW_EXTERNAL_API_DISABLED",
                "WORKFLOW_EXTERNAL_API",
                workflowId,
                auditPayload);
        return toView(workflow, existing);
    }

    public List<KeyView> listKeys(WorkflowMeta workflow) {
        String workflowId = requireWorkflowId(workflow == null ? null : workflow.workflowId());
        LocalDateTime now = LocalDateTime.now();
        List<ControlWorkflowApiKeyEntity> rows = keyMapper.listByWorkflow(workflowId);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream().map(row -> toKeyView(row, now)).toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public KeyCreationResult createKey(PlatformAuthenticatedSession actor,
                                       String id,
                                       String rawName,
                                       LocalDateTime expiresAt,
                                       Integer rateLimitPerMinute) {
        Long actorUserId = requireActorUserId(actor);
        String workflowId = requireWorkflowId(id);
        String name = trimOrNull(rawName);
        if (name == null || name.length() > MAX_KEY_NAME_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Key 名称不能为空且长度不能超过 " + MAX_KEY_NAME_LENGTH + " 个字符");
        }
        LockedAccess lock = lockAccess(workflowId, actorUserId);
        WorkflowMeta workflow = authorizeWrite(actor, workflowId, lock);
        if (lock.created()) mapper.updateById(lock.row());
        LocalDateTime now = LocalDateTime.now();
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "过期时间必须晚于当前时间");
        }
        if (rateLimitPerMinute != null && (rateLimitPerMinute < 1 || rateLimitPerMinute > MAX_KEY_RATE_LIMIT)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单 Key 每分钟限流需在 1~" + MAX_KEY_RATE_LIMIT + " 之间");
        }
        if (keyMapper.countActive(workflowId, now) >= MAX_ACTIVE_KEYS_PER_WORKFLOW) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单个工作流最多保留 " + MAX_ACTIVE_KEYS_PER_WORKFLOW + " 个有效 API Key");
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

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public KeyView revokeKey(PlatformAuthenticatedSession actor,
                             String id,
                             String rawKeyId) {
        Long actorUserId = requireActorUserId(actor);
        String workflowId = requireWorkflowId(id);
        String keyId = trimOrNull(rawKeyId);
        if (keyId == null || !keyId.matches(KEY_ID_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "keyId is invalid");
        }
        LockedAccess lock = lockAccess(workflowId, actorUserId);
        WorkflowMeta workflow = authorizeWrite(actor, workflowId, lock);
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
     */
    public VerifiedAccess authenticate(String workflowId, String rawSecret) {
        if (!isValidWorkflowId(workflowId) || !isValidSecretSyntax(rawSecret)) {
            throw unauthorized();
        }
        String wfId = workflowId.trim();
        ControlWorkflowApiAccessEntity entity = mapper.selectById(wfId);
        String actualHash = digest(rawSecret.trim());

        ControlWorkflowApiKeyEntity key = keyMapper.findByWorkflowAndHash(wfId, actualHash);
        LocalDateTime now = LocalDateTime.now();
        if (key == null || !isKeyActive(key, now) || key.getSecretHash() == null
                || !MessageDigest.isEqual(actualHash.getBytes(StandardCharsets.UTF_8),
                        key.getSecretHash().getBytes(StandardCharsets.UTF_8))) {
            throw unauthorized();
        }
        if (entity == null || !Boolean.TRUE.equals(entity.getEnabled())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该工作流未开启对外 API 访问");
        }
        if (keyMapper.touchLastUsed(key.getKeyId(), actualHash, now) != 1) throw unauthorized();
        return new VerifiedAccess(wfId, entity.getProjectId(), trimOrNull(entity.getProjectCode()),
                key.getKeyId(), key.getRateLimitPerMinute());
    }

    /** Serialize Runtime deletion with the same lock used by all API mutations, across Control replicas. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ResponseEntity<Object> deleteWorkflow(String id, Supplier<ResponseEntity<Object>> deleteAtRuntime) {
        String workflowId = requireWorkflowId(id);
        LockedAccess lock = lockAccess(workflowId, null);
        ResponseEntity<Object> result = deleteAtRuntime.get();
        // Runtime returns exactly 204 on deletion. An HTTP 200 error envelope is not a deletion receipt.
        if (result == null || (result.getStatusCode().is2xxSuccessful()
                && !HttpStatus.NO_CONTENT.equals(result.getStatusCode()))) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Workflow deletion was not confirmed");
        }
        if (HttpStatus.NO_CONTENT.equals(result.getStatusCode())) {
            removeAccess(workflowId);
        } else if (lock.created()) {
            mapper.deleteById(workflowId);
        }
        return result;
    }

    /** Only committed Runtime deletion receipts enter this path, including after a lost response. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void applyDeletionReceipt(String id) {
        String workflowId = requireWorkflowId(id);
        lockAccess(workflowId, null);
        removeAccess(workflowId);
    }

    private void removeAccess(String workflowId) {
        keyMapper.deleteByWorkflow(workflowId);
        mapper.deleteById(workflowId);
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
        return new AccessView(
                workflow.workflowId(),
                workflow.projectId(),
                trimOrNull(workflow.projectCode()),
                workflow.workflowName(),
                workflow.keySlug(),
                enabled,
                workflow.hasPublishedVersion(),
                workflow.activeVersionId(),
                workflow.activeVersion(),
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
        return StringUtils.hasText(workflowId) && WorkflowDeletionReceipts.validWorkflowId(workflowId.trim());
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

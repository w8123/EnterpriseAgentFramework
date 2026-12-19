package com.enterprise.ai.agent.registry;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ProjectBackground;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.common.registry.RegistryProjectCode;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;

/**
 * Issues and consumes enrollment proofs for zero-touch SDK registration.
 * A token is bound to one normalized project code, expires within 72 hours,
 * and is atomically consumed before a persistent registry credential is issued.
 */
@Service
@RequiredArgsConstructor
public class RegistryEnrollmentService {

    public static final int MAX_TTL_HOURS = 72;
    public static final String PENDING = "PENDING";
    public static final String REGISTERED = "REGISTERED";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> SDK_LANGUAGES = Set.of("java", "csharp", "python", "node", "go", "php");

    private final RegistryEnrollmentTokenMapper enrollmentTokenMapper;
    private final ScanProjectMapper scanProjectMapper;

    @Transactional
    public IssuedEnrollment create(EnrollmentProject request, Long createdByUserId) {
        String projectCode = normalizeProjectCode(request == null ? null : request.projectCode());
        Long projectId = request.projectId();
        if (projectId == null) {
            ScanProjectEntity existing = scanProjectMapper.selectOne(Wrappers.<ScanProjectEntity>lambdaQuery()
                    .eq(ScanProjectEntity::getProjectCode, projectCode));
            projectId = existing == null ? null : existing.getId();
        }
        ScanProjectEntity project;
        if (projectId == null) {
            project = createPendingProject(projectCode, request);
        } else {
            project = requirePendingProject(projectId, projectCode);
            if (Boolean.TRUE.equals(request.createOnly())) {
                throw new EnrollmentConflictException("此编码已有待接入项目，请从项目列表继续接入");
            }
        }
        revokeActiveTokens(projectCode);
        String rawToken = "ren_" + randomUrlToken(32);
        RegistryEnrollmentTokenEntity entity = new RegistryEnrollmentTokenEntity();
        entity.setProjectId(project.getId());
        entity.setProjectCode(projectCode);
        entity.setTokenDigest(sha256(rawToken));
        entity.setCreatedByUserId(createdByUserId);
        entity.setCreatedAt(LocalDateTime.now());
        entity.setExpiresAt(entity.getCreatedAt().plusHours(MAX_TTL_HOURS));
        enrollmentTokenMapper.insert(entity);
        return new IssuedEnrollment(rawToken, projectCode, entity.getExpiresAt());
    }

    private ScanProjectEntity requirePendingProject(Long projectId, String projectCode) {
        ScanProjectEntity project = scanProjectMapper.selectByIdForUpdate(projectId);
        if (project == null || !projectCode.equals(project.getProjectCode())) {
            throw new EnrollmentConflictException("项目已变更，请刷新后重试");
        }
        if (!isPending(project)) {
            throw new EnrollmentConflictException("项目编码已存在，只有待接入项目可以重新生成接入令牌");
        }
        return project;
    }

    private ScanProjectEntity createPendingProject(String projectCode, EnrollmentProject request) {
        ScanProjectEntity project = new ScanProjectEntity();
        project.setProjectCode(projectCode);
        project.setName(textOrDefault(request.name(), projectCode, 128, "项目名称"));
        project.setProjectKind(REGISTERED);
        project.setSdkRegistrationStatus(PENDING);
        String language = textOrDefault(request.sdkLanguage(), null, 16, "SDK 技术栈");
        if (language != null && !SDK_LANGUAGES.contains(language)) {
            throw new IllegalArgumentException("不支持的 SDK 技术栈");
        }
        project.setSdkLanguage(language);
        project.setEnvironment(textOrDefault(request.environment(), "default", 32, "环境"));
        project.setOwner(textOrDefault(request.owner(), null, 128, "负责人"));
        project.setProjectBackground(ProjectBackground.normalize(request.projectBackground()));
        String visibility = textOrDefault(request.visibility(), "PRIVATE", 24, "可见性").toUpperCase(Locale.ROOT);
        if (!Set.of("PRIVATE", "PROJECT", "SHARED", "PUBLIC").contains(visibility)) {
            throw new IllegalArgumentException("项目可见性无效");
        }
        project.setVisibility(visibility);
        project.setBaseUrl(textOrDefault(request.baseUrl(), "", 256, "业务系统后端地址"));
        project.setContextPath(textOrDefault(request.contextPath(), "", 128, "公共路径前缀"));
        project.setStatus("created");
        project.setToolCount(0);
        try {
            scanProjectMapper.insert(project);
        } catch (DuplicateKeyException conflict) {
            throw new EnrollmentConflictException("项目名称或编码已存在，请刷新项目列表后重试");
        }
        return project;
    }

    public static boolean isPending(ScanProjectEntity project) {
        return PENDING.equals(project.getSdkRegistrationStatus());
    }

    private String textOrDefault(String value, String fallback, int maxLength, String field) {
        if (!StringUtils.hasText(value)) {
            return fallback;
        }
        String trimmed = value.trim();
        if (trimmed.codePointCount(0, trimmed.length()) > maxLength) {
            throw new IllegalArgumentException(field + "不能超过 " + maxLength + " 个字符");
        }
        return trimmed;
    }

    public void revokeActiveTokens(String projectCode) {
        LocalDateTime now = LocalDateTime.now();
        enrollmentTokenMapper.update(null, Wrappers.<RegistryEnrollmentTokenEntity>lambdaUpdate()
                .eq(RegistryEnrollmentTokenEntity::getProjectCode, projectCode)
                .isNull(RegistryEnrollmentTokenEntity::getConsumedAt)
                .isNull(RegistryEnrollmentTokenEntity::getRevokedAt)
                .gt(RegistryEnrollmentTokenEntity::getExpiresAt, now)
                .set(RegistryEnrollmentTokenEntity::getRevokedAt, now));
    }

    /**
     * Rejects invalid or bound tokens before inserting a project for a legacy token.
     * The caller reserves the project row first, then locks and checks the token again.
     */
    public void checkLegacyToken(String rawToken, String projectCode) {
        RegistryEnrollmentTokenEntity entity = enrollmentTokenMapper.selectOne(
                Wrappers.<RegistryEnrollmentTokenEntity>lambdaQuery()
                        .eq(RegistryEnrollmentTokenEntity::getTokenDigest, sha256(rawToken.trim())));
        validateToken(entity, projectCode, null);
    }

    /**
     * Validates then consumes a token in the caller transaction. The database
     * row lock prevents concurrent use from issuing two credentials.
     */
    @Transactional
    public void consume(String rawToken, String requestedProjectCode, Long projectId) {
        if (!StringUtils.hasText(rawToken)) {
            throw new IllegalArgumentException("one-time registry enrollment token is required for first registration");
        }
        String projectCode = normalizeProjectCode(requestedProjectCode);
        RegistryEnrollmentTokenEntity entity = enrollmentTokenMapper.selectByDigestForUpdate(sha256(rawToken.trim()));
        validateToken(entity, projectCode, projectId);
        entity.setConsumedAt(LocalDateTime.now());
        enrollmentTokenMapper.updateById(entity);
    }

    private void validateToken(RegistryEnrollmentTokenEntity entity, String projectCode, Long projectId) {
        if (entity == null) {
            throw new IllegalArgumentException("registry enrollment token is invalid");
        }
        if (entity.getConsumedAt() != null) {
            throw new IllegalArgumentException("registry enrollment token has already been used");
        }
        if (entity.getRevokedAt() != null) {
            throw new IllegalArgumentException("registry enrollment token has been revoked");
        }
        if (entity.getExpiresAt() == null || !entity.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw new IllegalArgumentException("registry enrollment token has expired");
        }
        if (!projectCode.equals(entity.getProjectCode())
                || (entity.getProjectId() != null && !entity.getProjectId().equals(projectId))) {
            throw new IllegalArgumentException("registry enrollment token is not valid for this projectCode");
        }
    }

    public RegistryCredential issueCredential(Long projectId, String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            throw new IllegalArgumentException("projectCode is required before issuing a registry credential");
        }
        return new RegistryCredential(
                "rak_" + randomUrlToken(18),
                "ras_" + randomUrlToken(36));
    }

    public static String normalizeProjectCode(String raw) {
        return RegistryProjectCode.normalize(raw);
    }

    private static String randomUrlToken(int bytes) {
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                out.append(String.format("%02x", item & 0xff));
            }
            return out.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("registry enrollment token digest failed", ex);
        }
    }

    public record IssuedEnrollment(String enrollmentToken, String projectCode, LocalDateTime expiresAt) {
    }

    public record EnrollmentProject(String projectCode, String name, String environment, String owner,
                                    String visibility, String baseUrl, String contextPath, String sdkLanguage,
                                    Boolean createOnly, Long projectId, String projectBackground) {
        public EnrollmentProject(String projectCode, String name, String environment, String owner, String visibility,
                                 String baseUrl, String contextPath, String sdkLanguage, Boolean createOnly, Long projectId) {
            this(projectCode, name, environment, owner, visibility, baseUrl, contextPath, sdkLanguage,
                    createOnly, projectId, null);
        }
    }

    public static final class EnrollmentConflictException extends IllegalArgumentException {
        public EnrollmentConflictException(String message) {
            super(message);
        }
    }

    public record RegistryCredential(String appKey, String appSecret) {
    }
}

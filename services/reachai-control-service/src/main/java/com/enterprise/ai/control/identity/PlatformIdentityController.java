package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class PlatformIdentityController {

    public static final String AUTH_READINESS_HEADER = "X-ReachAI-Auth-Readiness";

    private final PlatformUserMapper userMapper;
    private final PlatformLoginSessionMapper sessionMapper;
    private final PlatformAuthProviderMapper authProviderMapper;
    private final PlatformAuthProperties authProperties;
    private final PlatformConsoleAuthAvailability consoleAuthAvailability;
    private final PlatformAuthorizationService authorizationService;
    private final PlatformRequestAuthorization requestAuthorization;
    private final PlatformAuthAuditService authAuditService;
    private final PlatformSessionTokenCodec sessionTokenCodec;
    private final PlatformSessionCookieService sessionCookieService;
    private final PasswordEncoder platformPasswordEncoder;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ImIdentityBindingService imIdentityBindingService;

    void setImIdentityBindingService(ImIdentityBindingService imIdentityBindingService) {
        this.imIdentityBindingService = imIdentityBindingService;
    }

    @PostMapping("/api/platform/auth/login")
    public ResponseEntity<PlatformLoginResult> login(
            HttpServletRequest httpRequest,
            @RequestBody PlatformLoginRequest request) {
        String username = requireText(request == null ? null : request.username(), "username");
        String password = requireText(request == null ? null : request.password(), "password");
        PlatformConsoleAuthAvailability.Availability availability = consoleAuthAvailability.current();
        if (!availability.available()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(AUTH_READINESS_HEADER, availability.code())
                    .build();
        }
        PlatformUserEntity user = userMapper.selectOne(new LambdaQueryWrapper<PlatformUserEntity>()
                .eq(PlatformUserEntity::getUsername, username)
                .last("limit 1"));
        if (user == null
                || !"LOCAL".equalsIgnoreCase(user.getSourceProvider())
                || !"ACTIVE".equalsIgnoreCase(user.getStatus())
                || !passwordMatches(user, password)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        user.setLastLoginAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(user);
        IssuedPlatformSession issuedSession = createSession(user);
        sessionMapper.insert(issuedSession.session());
        PlatformAuthenticatedSession authenticatedSession = authorizationService.authenticatedSession(
                user,
                issuedSession.session());
        authAuditService.record(authenticatedSession, "PLATFORM_LOGIN_SUCCEEDED", "PLATFORM_USER",
                String.valueOf(user.getId()), Map.of("provider", "LOCAL"));
        List<String> cookies = new ArrayList<>();
        cookies.add(sessionCookieService.issueCookie(httpRequest, issuedSession.accessToken()));
        if (imIdentityBindingService != null) {
            imIdentityBindingService.consumeAndTryBindPlatformUser(httpRequest, user.getId())
                    .ifPresent(cookies::add);
        }
        return ResponseEntity.ok()
                .header("Set-Cookie", cookies.toArray(new String[0]))
                .header("Cache-Control", "no-store")
                .body(new PlatformLoginResult(
                        authProperties.getSessionTtl().toSeconds(),
                        instantText(issuedSession.session().getExpiresAt()),
                        issuedSession.session().getSessionId(),
                        toProfile(authenticatedSession)));
    }

    @GetMapping("/api/platform/auth/me")
    public ResponseEntity<PlatformSessionView> me(HttpServletRequest request) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(toSessionView(requireAuthenticatedSession(request)));
    }

    @PostMapping("/api/platform/auth/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        PlatformAuthenticatedSession session = requireAuthenticatedSession(request);
        sessionMapper.update(null, new LambdaUpdateWrapper<PlatformLoginSessionEntity>()
                .eq(PlatformLoginSessionEntity::getSessionId, session.sessionId())
                .isNull(PlatformLoginSessionEntity::getRevokedAt)
                .set(PlatformLoginSessionEntity::getRevokedAt, LocalDateTime.now()));
        return ResponseEntity.ok()
                .header("Set-Cookie", sessionCookieService.expireCookie(request))
                .header("Cache-Control", "no-store")
                .build();
    }

    @GetMapping("/api/platform/auth-providers")
    public ResponseEntity<List<PlatformAuthProviderView>> listAuthProviders(HttpServletRequest request) {
        requirePlatformAdmin(request);
        // Business-system and mobile IM login entries have their own dedicated management panels.
        return ResponseEntity.ok(authProviderMapper.selectList(new LambdaQueryWrapper<PlatformAuthProviderEntity>()
                        .notIn(PlatformAuthProviderEntity::getProviderType, List.of("BUSINESS_OAUTH", "IM_OAUTH"))
                        .orderByAsc(PlatformAuthProviderEntity::getId))
                .stream()
                .map(this::toAuthProviderView)
                .toList());
    }

    @PostMapping("/api/platform/auth-providers")
    @Transactional
    public ResponseEntity<PlatformAuthProviderView> saveAuthProvider(
            HttpServletRequest httpRequest,
            @RequestBody PlatformAuthProviderCommand request) {
        PlatformAuthenticatedSession actor = requirePlatformAdmin(httpRequest);
        String providerCode = requireProviderCode(request == null ? null : request.providerCode(), "providerCode");
        String providerType = requireProviderCode(request == null ? null : request.providerType(), "providerType");
        if (!providerCode.equals(providerType)) {
            throw badRequest("providerCode must match providerType");
        }
        PlatformAuthProviderEntity entity = authProviderMapper.selectOne(new LambdaQueryWrapper<PlatformAuthProviderEntity>()
                .eq(PlatformAuthProviderEntity::getProviderCode, providerCode)
                .last("limit 1"));
        if (entity == null) {
            entity = new PlatformAuthProviderEntity();
            entity.setProviderCode(providerCode);
            entity.setCreatedAt(LocalDateTime.now());
        }
        entity.setProviderName(requireText(request.providerName(), "providerName"));
        entity.setProviderType(providerType);
        entity.setStatus(normalizeProviderStatus(providerType, request.status()));
        entity.setConfigJson(normalizeProviderConfig(providerType, request.configJson()));
        entity.setUpdatedAt(LocalDateTime.now());
        if (entity.getId() == null) {
            authProviderMapper.insert(entity);
        } else {
            authProviderMapper.updateById(entity);
        }
        authAuditService.record(
                actor,
                "PLATFORM_AUTH_PROVIDER_SAVED",
                "AUTH_PROVIDER",
                String.valueOf(entity.getId()),
                Map.of(
                        "providerCode", entity.getProviderCode(),
                        "providerType", entity.getProviderType(),
                        "status", entity.getStatus(),
                        "configurationPresent", hasNonEmptyProviderConfig(entity)));
        return ResponseEntity.ok(toAuthProviderView(entity));
    }

    private IssuedPlatformSession createSession(PlatformUserEntity user) {
        String accessToken = sessionTokenCodec.issueRawToken();
        PlatformLoginSessionEntity entity = new PlatformLoginSessionEntity();
        entity.setSessionId("pls_" + UUID.randomUUID());
        entity.setUserId(user.getId());
        entity.setProvider(user.getSourceProvider());
        entity.setAccessTokenId(sessionTokenCodec.digest(accessToken));
        entity.setExpiresAt(LocalDateTime.now().plus(authProperties.getSessionTtl()));
        entity.setCreatedAt(LocalDateTime.now());
        return new IssuedPlatformSession(entity, accessToken);
    }

    private boolean passwordMatches(PlatformUserEntity user, String password) {
        if (!StringUtils.hasText(user.getPasswordHash())) {
            return false;
        }
        try {
            return platformPasswordEncoder.matches(password, user.getPasswordHash());
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private PlatformUserProfile toProfile(PlatformAuthenticatedSession session) {
        PlatformPrincipal user = session.user();
        return new PlatformUserProfile(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                session.roles(),
                session.permissions(),
                session.permissionGrants());
    }

    private PlatformSessionView toSessionView(PlatformAuthenticatedSession session) {
        return new PlatformSessionView(
                session.sessionId(),
                instantText(session.expiresAt()),
                toProfile(session));
    }

    private PlatformAuthenticatedSession requirePlatformAdmin(HttpServletRequest request) {
        return requestAuthorization.requireGlobalPermission(request, PlatformPermissions.PLATFORM_ADMIN);
    }

    private PlatformAuthenticatedSession requireAuthenticatedSession(HttpServletRequest request) {
        return requestAuthorization.requireAuthenticated(request);
    }

    private String requireProviderCode(String value, String field) {
        String providerCode = requireText(value, field).toUpperCase(java.util.Locale.ROOT);
        if (!Set.of("LOCAL", "HEADER", "OIDC", "SAML").contains(providerCode)) {
            throw badRequest("unsupported provider: " + providerCode);
        }
        return providerCode;
    }

    private String normalizeProviderStatus(String providerType, String requestedStatus) {
        String status = StringUtils.hasText(requestedStatus)
                ? requestedStatus.trim().toUpperCase(java.util.Locale.ROOT)
                : "INACTIVE";
        if (!Set.of("ACTIVE", "INACTIVE").contains(status)) {
            throw badRequest("unsupported provider status: " + status);
        }
        if ("LOCAL".equals(providerType) && !"ACTIVE".equals(status)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "LOCAL is the only implemented provider and cannot be disabled by this release");
        }
        if (!"LOCAL".equals(providerType) && "ACTIVE".equals(status)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "provider is not implemented and cannot be ACTIVE: " + providerType);
        }
        return status;
    }

    private String normalizeProviderConfig(String providerType, String configJson) {
        String normalized = StringUtils.hasText(configJson) ? configJson.trim() : "{}";
        if (!"{}".equals(normalized)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "provider configuration with secrets is unavailable until encrypted provider support is implemented: "
                            + providerType);
        }
        return "{}";
    }

    private String requireText(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }

    private PlatformAuthProviderView toAuthProviderView(PlatformAuthProviderEntity entity) {
        return new PlatformAuthProviderView(
                entity.getId(),
                entity.getProviderCode(),
                entity.getProviderName(),
                entity.getProviderType(),
                entity.getStatus(),
                hasNonEmptyProviderConfig(entity),
                instantText(entity.getCreatedAt()),
                instantText(entity.getUpdatedAt()));
    }

    private ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private boolean hasNonEmptyProviderConfig(PlatformAuthProviderEntity entity) {
        return StringUtils.hasText(entity.getConfigJson()) && !"{}".equals(entity.getConfigJson().trim());
    }

    private String instantText(LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant().toString();
    }

    public record PlatformLoginRequest(String username, String password) {
    }

    private record IssuedPlatformSession(PlatformLoginSessionEntity session, String accessToken) {
    }

    public record PlatformLoginResult(
            long expiresIn,
            String expiresAt,
            String sessionId,
            PlatformUserProfile principal
    ) {
    }

    public record PlatformSessionView(
            String sessionId,
            String expiresAt,
            PlatformUserProfile principal
    ) {
    }

    public record PlatformUserProfile(
            Long userId,
            String username,
            String displayName,
            List<String> roles,
            List<String> permissions,
            List<PlatformPermissionGrant> permissionGrants
    ) {
    }

    public record PlatformAuthProviderView(
            Long id,
            String providerCode,
            String providerName,
            String providerType,
            String status,
            boolean configurationPresent,
            String createdAt,
            String updatedAt
    ) {
    }

    public record PlatformAuthProviderCommand(
            String providerCode,
            String providerName,
            String providerType,
            String status,
            String configJson
    ) {
    }

    public record PlatformUserRoleGrantView(
            Long id,
            Long roleId,
            String roleCode,
            String roleName,
            String scopeType,
            String scopeValue
    ) {
    }
}

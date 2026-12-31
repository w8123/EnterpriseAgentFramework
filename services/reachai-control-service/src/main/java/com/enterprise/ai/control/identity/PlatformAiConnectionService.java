package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Owner-controlled AI credentials, deliberately separate from console and employee sessions. */
@Service
@RequiredArgsConstructor
public class PlatformAiConnectionService {
    static final String TOKEN_PREFIX = "rpi_";
    private static final int MAX_TTL_DAYS = 180;
    private static final Set<String> TOOL_KINDS = Set.of("WORKBUDDY", "CODEX", "CLAUDE_CODE", "OTHER");
    private static final TypeReference<List<String>> ROLES = new TypeReference<>() { };
    private static final TypeReference<List<PlatformPermissionGrant>> GRANTS = new TypeReference<>() { };
    private final PlatformAiConnectionMapper connectionMapper;
    private final PlatformUserMapper userMapper;
    private final PlatformAuthorizationService authorizationService;
    private final PlatformSessionTokenCodec tokenCodec;
    private final PlatformAuthAuditService auditService;
    private final ObjectMapper objectMapper;
    private final SecureRandom random = new SecureRandom();

    @Transactional
    public CreatedConnection create(PlatformAuthenticatedSession actor, CreateConnection command) {
        Long owner = requireOwner(actor);
        if (command == null) throw badRequest("connection is required");
        String label = command.label() == null ? "" : command.label().trim();
        if (label.isEmpty() || label.length() > 128) throw badRequest("label must contain 1-128 characters");
        String kind = command.toolKind() == null ? "OTHER"
                : command.toolKind().trim().toUpperCase(Locale.ROOT).replace('-', '_');
        if (!TOOL_KINDS.contains(kind)) throw badRequest("unsupported AI tool kind");
        int days = command.ttlDays() == null ? MAX_TTL_DAYS : command.ttlDays();
        if (days < 1 || days > MAX_TTL_DAYS) throw badRequest("ttlDays must be between 1 and " + MAX_TTL_DAYS);

        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = TOKEN_PREFIX + HexFormat.of().formatHex(secret);
        LocalDateTime now = LocalDateTime.now();
        PlatformAiConnectionEntity entity = new PlatformAiConnectionEntity();
        entity.setUserId(owner);
        entity.setLabel(label);
        entity.setToolKind(kind);
        entity.setTokenHash(tokenCodec.digest(token));
        entity.setTokenHint(token.substring(0, 12));
        entity.setRolesJson(writeJson(actor.roles()));
        entity.setGrantsJson(writeJson(actor.permissionGrants()));
        entity.setStatus("ACTIVE");
        entity.setExpiresAt(now.plusDays(days));
        entity.setCreatedAt(now);
        connectionMapper.insert(entity);
        auditService.record(actor, "PLATFORM_AI_CONNECTION_CREATED", "PLATFORM_AI_CONNECTION",
                String.valueOf(entity.getId()), Map.of("toolKind", kind, "expiresAt", entity.getExpiresAt().toString()));
        return new CreatedConnection(view(entity, now, actor), token);
    }

    public List<ConnectionView> list(PlatformAuthenticatedSession actor) {
        Long owner = requireOwner(actor);
        LocalDateTime now = LocalDateTime.now();
        return connectionMapper.selectList(new LambdaQueryWrapper<PlatformAiConnectionEntity>()
                        .eq(PlatformAiConnectionEntity::getUserId, owner)
                        .ne(PlatformAiConnectionEntity::getStatus, "DELETED")
                        .orderByDesc(PlatformAiConnectionEntity::getId))
                .stream().map(entity -> view(entity, now, actor)).toList();
    }

    @Transactional
    public ConnectionView revoke(PlatformAuthenticatedSession actor, long id) {
        Long owner = requireOwner(actor);
        PlatformAiConnectionEntity entity = requireOwnedLive(owner, id);
        LocalDateTime now = LocalDateTime.now();
        int changed = connectionMapper.update(null, new LambdaUpdateWrapper<PlatformAiConnectionEntity>()
                .eq(PlatformAiConnectionEntity::getId, id)
                .eq(PlatformAiConnectionEntity::getUserId, owner)
                .eq(PlatformAiConnectionEntity::getStatus, "ACTIVE")
                .set(PlatformAiConnectionEntity::getStatus, "REVOKED")
                .set(PlatformAiConnectionEntity::getRevokedAt, now));
        if (changed > 0) {
            connectionMapper.deleteReviewSession(owner, id);
            entity.setStatus("REVOKED");
            entity.setRevokedAt(now);
            auditService.record(actor, "PLATFORM_AI_CONNECTION_REVOKED", "PLATFORM_AI_CONNECTION",
                    String.valueOf(id), Map.of());
        } else {
            PlatformAiConnectionEntity current = connectionMapper.selectById(id);
            if (current != null) {
                if ("DELETED".equals(current.getStatus())) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI connection not found");
                }
                entity = current;
            }
        }
        return view(entity, now);
    }

    @Transactional
    public ConnectionView enable(PlatformAuthenticatedSession actor, long id) {
        Long owner = requireOwner(actor);
        PlatformAiConnectionEntity entity = requireOwnedLive(owner, id);
        LocalDateTime now = LocalDateTime.now();
        int changed = connectionMapper.update(null, new LambdaUpdateWrapper<PlatformAiConnectionEntity>()
                .eq(PlatformAiConnectionEntity::getId, id)
                .eq(PlatformAiConnectionEntity::getUserId, owner)
                .eq(PlatformAiConnectionEntity::getStatus, "REVOKED")
                .set(PlatformAiConnectionEntity::getStatus, "ACTIVE")
                .set(PlatformAiConnectionEntity::getRevokedAt, null));
        if (changed > 0) {
            entity.setStatus("ACTIVE");
            entity.setRevokedAt(null);
            auditService.record(actor, "PLATFORM_AI_CONNECTION_ENABLED", "PLATFORM_AI_CONNECTION",
                    String.valueOf(id), Map.of());
        } else {
            PlatformAiConnectionEntity current = connectionMapper.selectById(id);
            if (current != null) {
                if ("DELETED".equals(current.getStatus())) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI connection not found");
                }
                entity = current;
            }
        }
        return view(entity, now, actor);
    }

    @Transactional
    public ConnectionView update(PlatformAuthenticatedSession actor, long id, UpdateConnection command) {
        Long owner = requireOwner(actor);
        if (command == null) throw badRequest("connection update is required");
        String label = command.label() == null ? "" : command.label().trim();
        if (label.isEmpty() || label.length() > 128) throw badRequest("label must contain 1-128 characters");
        int days = command.ttlDays() == null ? MAX_TTL_DAYS : command.ttlDays();
        if (days < 1 || days > MAX_TTL_DAYS) throw badRequest("ttlDays must be between 1 and " + MAX_TTL_DAYS);

        PlatformAiConnectionEntity entity = requireOwnedLive(owner, id);
        if ("REVOKED".equals(entity.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "revoked AI connection cannot be edited; enable it first");
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime newExpiresAt = now.plusDays(days);
        int changed = connectionMapper.update(null, new LambdaUpdateWrapper<PlatformAiConnectionEntity>()
                .eq(PlatformAiConnectionEntity::getId, id)
                .eq(PlatformAiConnectionEntity::getUserId, owner)
                .eq(PlatformAiConnectionEntity::getStatus, "ACTIVE")
                .isNull(PlatformAiConnectionEntity::getRevokedAt)
                .set(PlatformAiConnectionEntity::getLabel, label)
                .set(PlatformAiConnectionEntity::getExpiresAt, newExpiresAt));
        if (changed == 0) {
            PlatformAiConnectionEntity current = connectionMapper.selectById(id);
            if (current == null || !Objects.equals(owner, current.getUserId()) || "DELETED".equals(current.getStatus())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI connection not found");
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "revoked AI connection cannot be edited; enable it first");
        }
        entity.setLabel(label);
        entity.setExpiresAt(newExpiresAt);
        auditService.record(actor, "PLATFORM_AI_CONNECTION_UPDATED", "PLATFORM_AI_CONNECTION",
                String.valueOf(id), Map.of("expiresAt", newExpiresAt.toString()));
        return view(entity, now, actor);
    }

    /**
     * Refreshes an active connection's permission snapshot to the signed-in owner's current roles and
     * grants while keeping the existing bearer token digest unchanged. Never callable from MCP.
     */
    @Transactional
    public ConnectionView syncPermissions(PlatformAuthenticatedSession actor, long id) {
        Long owner = requireOwner(actor);
        PlatformAiConnectionEntity entity = requireOwnedLive(owner, id);
        LocalDateTime now = LocalDateTime.now();
        if (!usable(entity, now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "only an active, non-expired AI connection can sync permissions");
        }
        String rolesJson = writeJson(actor.roles());
        String grantsJson = writeJson(actor.permissionGrants());
        int changed = connectionMapper.update(null, new LambdaUpdateWrapper<PlatformAiConnectionEntity>()
                .eq(PlatformAiConnectionEntity::getId, id)
                .eq(PlatformAiConnectionEntity::getUserId, owner)
                .eq(PlatformAiConnectionEntity::getStatus, "ACTIVE")
                .isNull(PlatformAiConnectionEntity::getRevokedAt)
                .gt(PlatformAiConnectionEntity::getExpiresAt, now)
                .set(PlatformAiConnectionEntity::getRolesJson, rolesJson)
                .set(PlatformAiConnectionEntity::getGrantsJson, grantsJson));
        if (changed == 0) {
            PlatformAiConnectionEntity current = connectionMapper.selectById(id);
            if (current == null || !Objects.equals(owner, current.getUserId()) || "DELETED".equals(current.getStatus())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI connection not found");
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "only an active, non-expired AI connection can sync permissions");
        }
        entity.setRolesJson(rolesJson);
        entity.setGrantsJson(grantsJson);
        auditService.record(actor, "PLATFORM_AI_CONNECTION_PERMISSIONS_SYNCED", "PLATFORM_AI_CONNECTION",
                String.valueOf(id), Map.of(
                        "roleCount", actor.roles() == null ? 0 : actor.roles().size(),
                        "grantCount", actor.permissionGrants() == null ? 0 : actor.permissionGrants().size()));
        return view(entity, now, actor);
    }

    @Transactional
    public void delete(PlatformAuthenticatedSession actor, long id) {
        Long owner = requireOwner(actor);
        PlatformAiConnectionEntity entity = requireOwnedLive(owner, id);
        LocalDateTime now = LocalDateTime.now();
        if ("ACTIVE".equals(entity.getStatus()) && entity.getExpiresAt() != null && now.isBefore(entity.getExpiresAt())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "active AI connection must be revoked before deletion");
        }
        int changed = connectionMapper.update(null, new LambdaUpdateWrapper<PlatformAiConnectionEntity>()
                .eq(PlatformAiConnectionEntity::getId, id)
                .eq(PlatformAiConnectionEntity::getUserId, owner)
                .ne(PlatformAiConnectionEntity::getStatus, "DELETED")
                .and(wrapper -> wrapper
                        .eq(PlatformAiConnectionEntity::getStatus, "REVOKED")
                        .or(expired -> expired
                                .eq(PlatformAiConnectionEntity::getStatus, "ACTIVE")
                                .le(PlatformAiConnectionEntity::getExpiresAt, now)))
                .set(PlatformAiConnectionEntity::getStatus, "DELETED")
                .set(entity.getRevokedAt() == null, PlatformAiConnectionEntity::getRevokedAt, now));
        if (changed == 0) {
            PlatformAiConnectionEntity current = connectionMapper.selectById(id);
            if (current == null || !Objects.equals(owner, current.getUserId()) || "DELETED".equals(current.getStatus())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI connection not found");
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "active AI connection must be revoked before deletion");
        }
        connectionMapper.deleteReviewSession(owner, id);
        auditService.record(actor, "PLATFORM_AI_CONNECTION_DELETED", "PLATFORM_AI_CONNECTION",
                String.valueOf(id), Map.of());
    }

    /** Rechecked on each protocol request; malformed snapshots fail closed. */
    public Optional<ConnectionIdentity> authenticate(String token) {
        if (!StringUtils.hasText(token) || !token.startsWith(TOKEN_PREFIX) || token.length() != 68) {
            return Optional.empty();
        }
        PlatformAiConnectionEntity entity = connectionMapper.selectOne(new LambdaQueryWrapper<PlatformAiConnectionEntity>()
                .eq(PlatformAiConnectionEntity::getTokenHash, tokenCodec.digest(token))
                .last("limit 1"));
        LocalDateTime now = LocalDateTime.now();
        return identity(entity, now, true);
    }

    /** Revalidate a pending change with the intersection of current and delegated grants. */
    public boolean permitsMemoryChange(long id, Long owner, String project) {
        if (owner == null) return false;
        var entity = connectionMapper.selectById(id);
        if (entity == null || !owner.equals(entity.getUserId())) return false;
        return identity(entity, LocalDateTime.now(), false).filter(active -> project == null
                || active.session().hasResourcePermission(PlatformPermissions.PLATFORM_READ, "PROJECT", null, project)
                || active.session().hasResourcePermission(PlatformPermissions.AGENT_READ, "PROJECT", null, project)).isPresent();
    }

    /** A paired review credential carries no console grants. Check both current and delegated project writes. */
    boolean permitsManagedReview(long id, Long owner, String project) {
        if (owner == null || !StringUtils.hasText(project)) return false;
        var entity = connectionMapper.selectById(id);
        if (entity == null || !owner.equals(entity.getUserId())) return false;
        return identity(entity, LocalDateTime.now(), false).filter(active ->
                active.session().hasResourcePermission(PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, project)
                || active.session().hasResourcePermission(PlatformPermissions.WORKFLOW_WRITE, "PROJECT", null, project)).isPresent();
    }

    private Optional<ConnectionIdentity> identity(PlatformAiConnectionEntity entity, LocalDateTime now, boolean touch) {
        if (!usable(entity, now)) return Optional.empty();
        PlatformUserEntity user = userMapper.selectById(entity.getUserId());
        if (user == null || !"ACTIVE".equalsIgnoreCase(user.getStatus())) return Optional.empty();
        List<String> originalRoles;
        List<PlatformPermissionGrant> originalGrants;
        try {
            originalRoles = objectMapper.readValue(entity.getRolesJson(), ROLES);
            originalGrants = objectMapper.readValue(entity.getGrantsJson(), GRANTS);
            if (originalRoles == null || originalGrants == null) return Optional.empty();
        } catch (IllegalArgumentException | JsonProcessingException invalid) {
            return Optional.empty();
        }
        PlatformLoginSessionEntity identityContext = new PlatformLoginSessionEntity();
        identityContext.setSessionId("pai_" + entity.getId());
        identityContext.setUserId(entity.getUserId());
        identityContext.setExpiresAt(entity.getExpiresAt());
        PlatformAuthenticatedSession current = authorizationService.authenticatedSession(user, identityContext);
        List<PlatformPermissionGrant> grants = PlatformAiDelegationGrants.intersect(
                originalGrants, current.permissionGrants());
        List<String> roles = PlatformAiDelegationGrants.roles(originalRoles, current.roles(), grants);
        PlatformAuthenticatedSession delegated = new PlatformAuthenticatedSession(
                current.user(), identityContext.getSessionId(), entity.getExpiresAt(), roles,
                grants.stream().map(PlatformPermissionGrant::permissionCode).distinct().toList(), grants);
        boolean permissionsOutdated = PlatformAiDelegationGrants.hasUncoveredPermissions(
                originalRoles, originalGrants, current.roles(), current.permissionGrants());
        if (!touch) return Optional.of(new ConnectionIdentity(entity.getId(), entity.getToolKind(), delegated, permissionsOutdated));
        int touched = connectionMapper.update(null, new LambdaUpdateWrapper<PlatformAiConnectionEntity>()
                .eq(PlatformAiConnectionEntity::getId, entity.getId())
                .eq(PlatformAiConnectionEntity::getStatus, "ACTIVE")
                .isNull(PlatformAiConnectionEntity::getRevokedAt)
                .gt(PlatformAiConnectionEntity::getExpiresAt, now)
                .set(PlatformAiConnectionEntity::getLastUsedAt, now));
        return touched == 1
                ? Optional.of(new ConnectionIdentity(entity.getId(), entity.getToolKind(), delegated, permissionsOutdated))
                : Optional.empty();
    }

    /** Used together with platform-session revocation for an account. */
    @Transactional
    public int revokeForUser(Long userId) {
        if (userId == null) return 0;
        int changed = connectionMapper.update(null, new LambdaUpdateWrapper<PlatformAiConnectionEntity>()
                .eq(PlatformAiConnectionEntity::getUserId, userId)
                .eq(PlatformAiConnectionEntity::getStatus, "ACTIVE")
                .set(PlatformAiConnectionEntity::getStatus, "REVOKED")
                .set(PlatformAiConnectionEntity::getRevokedAt, LocalDateTime.now()));
        connectionMapper.deleteUserReviewSessions(userId);
        return changed;
    }

    private boolean usable(PlatformAiConnectionEntity entity, LocalDateTime now) {
        return entity != null && entity.getId() != null && entity.getUserId() != null
                && "ACTIVE".equals(entity.getStatus()) && entity.getRevokedAt() == null
                && entity.getExpiresAt() != null && now.isBefore(entity.getExpiresAt());
    }

    private ConnectionView view(PlatformAiConnectionEntity entity, LocalDateTime now) {
        return view(entity, now, null);
    }

    private ConnectionView view(PlatformAiConnectionEntity entity, LocalDateTime now,
                                PlatformAuthenticatedSession actor) {
        String state = "ACTIVE".equals(entity.getStatus()) && entity.getExpiresAt() != null
                && !now.isBefore(entity.getExpiresAt()) ? "EXPIRED" : entity.getStatus();
        boolean outdated = "ACTIVE".equals(state) && actor != null && isSnapshotOutdated(entity, actor);
        return new ConnectionView(entity.getId(), entity.getLabel(), entity.getToolKind(), entity.getTokenHint(),
                state, entity.getCreatedAt(), entity.getExpiresAt(), entity.getLastUsedAt(), entity.getRevokedAt(),
                outdated);
    }

    private boolean isSnapshotOutdated(PlatformAiConnectionEntity entity, PlatformAuthenticatedSession actor) {
        List<String> originalRoles = null;
        List<PlatformPermissionGrant> originalGrants = null;
        try {
            if (entity.getRolesJson() != null) originalRoles = objectMapper.readValue(entity.getRolesJson(), ROLES);
            if (entity.getGrantsJson() != null) originalGrants = objectMapper.readValue(entity.getGrantsJson(), GRANTS);
        } catch (IllegalArgumentException | JsonProcessingException malformed) {
            return true;
        }
        if (originalRoles == null || originalGrants == null) return true;
        return PlatformAiDelegationGrants.hasUncoveredPermissions(
                originalRoles, originalGrants, actor.roles(), actor.permissionGrants());
    }

    private PlatformAiConnectionEntity requireOwnedLive(Long owner, long id) {
        PlatformAiConnectionEntity entity = connectionMapper.selectById(id);
        if (entity == null || !Objects.equals(owner, entity.getUserId()) || "DELETED".equals(entity.getStatus())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI connection not found");
        }
        return entity;
    }

    private Long requireOwner(PlatformAuthenticatedSession actor) {
        if (actor == null || actor.user() == null || actor.user().getId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session is required");
        }
        return actor.user().getId();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("could not serialize platform delegation", failure);
        }
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    public record CreateConnection(String label, String toolKind, Integer ttlDays) { }
    public record UpdateConnection(String label, Integer ttlDays) { }
    public record ConnectionView(Long id, String label, String toolKind, String tokenHint, String status,
                                 LocalDateTime createdAt, LocalDateTime expiresAt, LocalDateTime lastUsedAt,
                                 LocalDateTime revokedAt, boolean permissionsOutdated) {
    }
    public record CreatedConnection(ConnectionView connection, String token) { }
    public record ConnectionIdentity(Long connectionId, String toolKind, PlatformAuthenticatedSession session,
                                     boolean permissionsOutdated) {
        public ConnectionIdentity(Long connectionId, String toolKind, PlatformAuthenticatedSession session) {
            this(connectionId, toolKind, session, false);
        }
    }
}

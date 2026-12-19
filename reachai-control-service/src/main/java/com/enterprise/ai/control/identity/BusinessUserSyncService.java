package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Keeps the ReachAI business-user directory in step with what a business system
 * has already verified about its logged-in user. A user seen for the first time
 * is created; a disabled user is refused instead of being re-activated.
 *
 * <p>Callers must pass identity that a business system attested (for example a
 * verified Embed Token), never fields taken from a request body.
 */
@Service
@RequiredArgsConstructor
public class BusinessUserSyncService {

    static final String SOURCE = "BUSINESS_SYSTEM_SYNC";
    static final String STATUS_ACTIVE = "ACTIVE";

    private final BusinessUserMapper businessUserMapper;
    private final ExternalUserBindingMapper externalUserBindingMapper;
    private final ExternalUserRoleBindingMapper externalUserRoleBindingMapper;
    private final PersonnelDirectory directory;

    @Transactional
    public SyncedBusinessUser sync(AttestedBusinessUser attested) {
        return sync(attested, true);
    }

    /**
     * For sign-ins that prove who the user is but carry no roles (business-system single sign-on):
     * the roles last synced from the business system, or granted by an administrator, stay as they are.
     */
    @Transactional
    public SyncedBusinessUser syncKeepingRoles(AttestedBusinessUser attested) {
        return sync(attested, false);
    }

    private SyncedBusinessUser sync(AttestedBusinessUser attested, boolean replaceRoles) {
        String tenantId = tenant(attested.tenantId());
        if (!"default".equals(tenantId)) throw new IllegalArgumentException("unsupported business identity partition");
        String appId = requireText(attested.appId(), "appId");
        String externalUserId = requireText(attested.externalUserId(), "externalUserId");
        String userName = StringUtils.hasText(attested.userName()) ? attested.userName().trim() : externalUserId;
        LocalDateTime now = LocalDateTime.now();

        ExternalUserBindingEntity binding = externalUserBindingMapper.selectOne(
                new LambdaQueryWrapper<ExternalUserBindingEntity>()
                        .eq(ExternalUserBindingEntity::getTenantId, tenantId)
                        .eq(ExternalUserBindingEntity::getAppId, appId)
                        .eq(ExternalUserBindingEntity::getExternalUserId, externalUserId)
                        .last("limit 1"));
        // A case-insensitive database collation must not turn a different opaque account
        // identifier into proof of this account's identity.
        if (binding != null && (!tenantId.equals(binding.getTenantId())
                || !appId.equals(binding.getAppId()) || !externalUserId.equals(binding.getExternalUserId()))) {
            throw new IllegalStateException("business user binding identity does not match exactly");
        }
        boolean newlyCreated = (binding == null);
        // A business system can attest its own local identity, not by itself link that identity
        // to a person in another system. Only an explicit administrator-managed binding may do so.
        BusinessUserEntity user = newlyCreated
                ? createScopedUser(tenantId, userName, now)
                : businessUserMapper.selectById(binding.getBusinessUserId());
        if (user == null || !StringUtils.hasText(user.getTenantId())
                || !tenantId.equals(tenant(user.getTenantId()))) {
            throw new IllegalStateException("business user binding has an invalid tenant or owner");
        }
        if (!STATUS_ACTIVE.equalsIgnoreCase(user.getStatus())) {
            throw new BusinessUserDisabledException(user.getId());
        }
        directory.bindBusiness(user);
        user.setLastSeenAt(now);
        user.setUpdatedAt(now);
        businessUserMapper.updateById(user);

        if (binding == null) {
            binding = new ExternalUserBindingEntity();
            binding.setTenantId(tenantId);
            binding.setAppId(appId);
            binding.setExternalUserId(externalUserId);
            binding.setStatus(STATUS_ACTIVE);
            binding.setCreatedAt(now);
        }
        if (!STATUS_ACTIVE.equalsIgnoreCase(binding.getStatus())) {
            throw new BusinessUserDisabledException(user.getId());
        }
        binding.setBusinessUserId(user.getId());
        binding.setExternalUserName(userName);
        binding.setLastSeenAt(now);
        binding.setUpdatedAt(now);
        if (binding.getId() == null) {
            externalUserBindingMapper.insert(binding);
        } else {
            externalUserBindingMapper.updateById(binding);
        }
        List<String> roles = replaceRoles
                ? replaceSyncedRoles(user.getId(), binding, attested.roles(), now)
                : activeAccount(tenantId, user.getId(), appId)
                        .filter(account -> externalUserId.equals(account.externalUserId()))
                        .map(BusinessSystemAccount::roles).orElse(List.of());
        return new SyncedBusinessUser(user.getId(), tenantId, user.getGlobalUserId(),
                user.getDisplayName(), appId, externalUserId, userName, roles, newlyCreated);
    }

    /** Business systems (app ids) where this user has an active account binding. */
    public Set<String> activeAppIds(String tenantId, Long businessUserId) {
        if (businessUserId == null || !"default".equals(tenant(tenantId)) || !directory.activeBusinessOwner(businessUserId)) return Set.of();
        String tenant = tenant(tenantId);
        BusinessUserEntity user = businessUserMapper.selectById(businessUserId);
        if (user == null || !StringUtils.hasText(user.getTenantId())
                || !tenant.equals(tenant(user.getTenantId())) || !STATUS_ACTIVE.equalsIgnoreCase(user.getStatus())) {
            return Set.of();
        }
        Set<String> appIds = new LinkedHashSet<>();
        externalUserBindingMapper.selectList(new LambdaQueryWrapper<ExternalUserBindingEntity>()
                        .eq(ExternalUserBindingEntity::getTenantId, tenant)
                        .eq(ExternalUserBindingEntity::getBusinessUserId, businessUserId)
                        .eq(ExternalUserBindingEntity::getStatus, STATUS_ACTIVE))
                .stream().filter(binding -> tenant.equals(binding.getTenantId())
                        && businessUserId.equals(binding.getBusinessUserId())
                        && STATUS_ACTIVE.equalsIgnoreCase(binding.getStatus())
                        && StringUtils.hasText(binding.getAppId()) && StringUtils.hasText(binding.getExternalUserId()))
                .forEach(binding -> appIds.add(binding.getAppId()));
        return appIds;
    }

    /** Exact origin binding of a personal connection; a different account in the same app is insufficient. */
    public boolean hasActiveOrigin(String tenantId, Long businessUserId, String appId, String externalUserId) {
        if (businessUserId == null || !StringUtils.hasText(appId) || !StringUtils.hasText(externalUserId)
                || !"default".equals(tenant(tenantId)) || !directory.activeBusinessOwner(businessUserId)) return false;
        String tenant = tenant(tenantId);
        BusinessUserEntity user = businessUserMapper.selectById(businessUserId);
        if (user == null || !StringUtils.hasText(user.getTenantId()) || !tenant.equals(tenant(user.getTenantId()))
                || !STATUS_ACTIVE.equalsIgnoreCase(user.getStatus())) return false;
        var binding = externalUserBindingMapper.selectOne(new LambdaQueryWrapper<ExternalUserBindingEntity>()
                .eq(ExternalUserBindingEntity::getTenantId, tenant)
                .eq(ExternalUserBindingEntity::getBusinessUserId, businessUserId)
                .eq(ExternalUserBindingEntity::getAppId, appId.trim())
                .eq(ExternalUserBindingEntity::getExternalUserId, externalUserId.trim())
                .eq(ExternalUserBindingEntity::getStatus, STATUS_ACTIVE).last("limit 1"));
        // Default MySQL collations can be case-insensitive; verify the returned opaque identity exactly.
        return binding != null && tenant.equals(binding.getTenantId()) && businessUserId.equals(binding.getBusinessUserId())
                && appId.trim().equals(binding.getAppId()) && externalUserId.trim().equals(binding.getExternalUserId())
                && STATUS_ACTIVE.equalsIgnoreCase(binding.getStatus());
    }

    /**
     * The employee's active account in one business system, with the roles last synced or
     * granted there. Empty when the employee or that account is no longer active.
     */
    public Optional<BusinessSystemAccount> activeAccount(String tenantId, Long businessUserId, String appId) {
        if (!StringUtils.hasText(appId) || businessUserId == null
                || !"default".equals(tenant(tenantId)) || !directory.activeBusinessOwner(businessUserId)) return Optional.empty();
        BusinessUserEntity user = businessUserMapper.selectById(businessUserId);
        String tenant = tenant(tenantId);
        String system = appId.trim();
        if (user == null || !StringUtils.hasText(user.getTenantId())
                || !tenant.equals(tenant(user.getTenantId()))
                || !STATUS_ACTIVE.equalsIgnoreCase(user.getStatus())) {
            return Optional.empty();
        }
        ExternalUserBindingEntity binding = externalUserBindingMapper.selectOne(
                new LambdaQueryWrapper<ExternalUserBindingEntity>()
                        .eq(ExternalUserBindingEntity::getTenantId, tenant)
                        .eq(ExternalUserBindingEntity::getBusinessUserId, businessUserId)
                        .eq(ExternalUserBindingEntity::getAppId, system)
                        .eq(ExternalUserBindingEntity::getStatus, STATUS_ACTIVE)
                        .orderByDesc(ExternalUserBindingEntity::getLastSeenAt)
                        .last("limit 1"));
        if (binding == null || !tenant.equals(binding.getTenantId())
                || !businessUserId.equals(binding.getBusinessUserId()) || !system.equals(binding.getAppId())
                || !StringUtils.hasText(binding.getExternalUserId())
                || !STATUS_ACTIVE.equalsIgnoreCase(binding.getStatus())) {
            return Optional.empty();
        }
        Set<String> roles = new LinkedHashSet<>();
        externalUserRoleBindingMapper.selectList(new LambdaQueryWrapper<ExternalUserRoleBindingEntity>()
                        .eq(ExternalUserRoleBindingEntity::getTenantId, tenant)
                        .eq(ExternalUserRoleBindingEntity::getAppId, system)
                        .eq(ExternalUserRoleBindingEntity::getExternalUserId, binding.getExternalUserId())
                        .eq(ExternalUserRoleBindingEntity::getStatus, STATUS_ACTIVE))
                .stream().filter(role -> tenant.equals(role.getTenantId())
                        && businessUserId.equals(role.getBusinessUserId()) && system.equals(role.getAppId())
                        && binding.getExternalUserId().equals(role.getExternalUserId())
                        && STATUS_ACTIVE.equalsIgnoreCase(role.getStatus()) && StringUtils.hasText(role.getRoleCode()))
                .forEach(role -> roles.add(role.getRoleCode()));
        return Optional.of(new BusinessSystemAccount(system, binding.getExternalUserId(),
                binding.getExternalUserName(), List.copyOf(roles)));
    }

    /**
     * The business account a mapped platform user acts as: the binding must still be ACTIVE and its
     * business user enabled, otherwise nobody is returned and callers fall back to less privilege.
     */
    public Optional<BusinessSystemAccount> activeAccountByExternalUser(String tenantId, String appId,
                                                                       String externalUserId) {
        if (!"default".equals(tenant(tenantId)) || !StringUtils.hasText(appId) || !StringUtils.hasText(externalUserId)) return Optional.empty();
        String tenant = tenant(tenantId);
        List<ExternalUserBindingEntity> bindings = externalUserBindingMapper.selectList(
                new LambdaQueryWrapper<ExternalUserBindingEntity>()
                        .eq(ExternalUserBindingEntity::getTenantId, tenant)
                        .eq(ExternalUserBindingEntity::getAppId, appId.trim())
                        .eq(ExternalUserBindingEntity::getExternalUserId, externalUserId.trim())
                        .eq(ExternalUserBindingEntity::getStatus, STATUS_ACTIVE));
        Set<Long> users = new LinkedHashSet<>();
        for (ExternalUserBindingEntity binding : bindings) {
            if (binding.getBusinessUserId() != null) users.add(binding.getBusinessUserId());
        }
        // One business account must belong to exactly one person; anything else is ambiguous.
        if (users.size() != 1) return Optional.empty();
        return activeAccount(tenant, users.iterator().next(), appId.trim())
                .filter(account -> externalUserId.trim().equals(account.externalUserId()));
    }

    /**
     * The business user behind an account the business system already synced. Read-only: it never
     * creates a user, links an account or changes roles, so an unknown account stays unknown.
     */
    public Optional<Long> activeBusinessUserId(String tenantId, String appId, String externalUserId) {
        if (!"default".equals(tenant(tenantId)) || !StringUtils.hasText(appId) || !StringUtils.hasText(externalUserId)) return Optional.empty();
        String tenant = tenant(tenantId);
        String system = appId.trim();
        String account = externalUserId.trim();
        ExternalUserBindingEntity binding = externalUserBindingMapper.selectOne(
                new LambdaQueryWrapper<ExternalUserBindingEntity>()
                        .eq(ExternalUserBindingEntity::getTenantId, tenant)
                        .eq(ExternalUserBindingEntity::getAppId, system)
                        .eq(ExternalUserBindingEntity::getExternalUserId, account)
                        .eq(ExternalUserBindingEntity::getStatus, STATUS_ACTIVE)
                        .last("limit 1"));
        // Default MySQL collations can be case-insensitive; verify the returned opaque identity exactly.
        if (binding == null || binding.getBusinessUserId() == null || !tenant.equals(binding.getTenantId())
                || !system.equals(binding.getAppId()) || !account.equals(binding.getExternalUserId())
                || !STATUS_ACTIVE.equalsIgnoreCase(binding.getStatus())) {
            return Optional.empty();
        }
        return hasActiveOrigin(tenant, binding.getBusinessUserId(), system, account)
                ? Optional.of(binding.getBusinessUserId()) : Optional.empty();
    }

    private BusinessUserEntity createScopedUser(String tenantId, String displayName, LocalDateTime now) {
        BusinessUserEntity created = new BusinessUserEntity();
        created.setTenantId(tenantId);
        // The UUID is an opaque directory identifier, not proof of a cross-system identity.
        created.setGlobalUserId("local:" + java.util.UUID.randomUUID());
        created.setDisplayName(displayName);
        created.setStatus(STATUS_ACTIVE);
        created.setSource(SOURCE);
        created.setCreatedAt(now);
        created.setUpdatedAt(now);
        businessUserMapper.insert(created);
        return created;
    }

    /** Synced roles mirror the business system; manually granted roles are left alone. */
    private List<String> replaceSyncedRoles(Long businessUserId, ExternalUserBindingEntity binding,
                                            List<String> roleCodes, LocalDateTime now) {
        Set<String> normalized = new LinkedHashSet<>();
        for (String roleCode : roleCodes == null ? List.<String>of() : roleCodes) {
            if (StringUtils.hasText(roleCode)) {
                normalized.add(roleCode.trim());
            }
        }
        // Read once and retain unchanged roles. Recreating every synced role on each token
        // exchange adds database round trips even when the business identity is unchanged.
        Set<String> existing = new LinkedHashSet<>();
        externalUserRoleBindingMapper.selectList(new LambdaQueryWrapper<ExternalUserRoleBindingEntity>()
                        .eq(ExternalUserRoleBindingEntity::getTenantId, binding.getTenantId())
                        .eq(ExternalUserRoleBindingEntity::getBusinessUserId, businessUserId)
                        .eq(ExternalUserRoleBindingEntity::getAppId, binding.getAppId())
                        .eq(ExternalUserRoleBindingEntity::getExternalUserId, binding.getExternalUserId())
                        .last("FOR UPDATE"))
                .stream().filter(role -> binding.getTenantId().equals(role.getTenantId())
                        && businessUserId.equals(role.getBusinessUserId())
                        && binding.getAppId().equals(role.getAppId())
                        && binding.getExternalUserId().equals(role.getExternalUserId()))
                .forEach(role -> {
                    if (SOURCE.equals(role.getSource()) && (!normalized.contains(role.getRoleCode())
                            || !STATUS_ACTIVE.equalsIgnoreCase(role.getStatus())
                            || !role.getRoleCode().equals(role.getRoleName()))) {
                        externalUserRoleBindingMapper.deleteById(role.getId());
                    } else {
                        existing.add(role.getRoleCode());
                    }
                });
        for (String roleCode : normalized) {
            if (existing.contains(roleCode)) {
                continue;
            }
            ExternalUserRoleBindingEntity role = new ExternalUserRoleBindingEntity();
            role.setTenantId(binding.getTenantId());
            role.setBusinessUserId(businessUserId);
            role.setAppId(binding.getAppId());
            role.setExternalUserId(binding.getExternalUserId());
            role.setRoleCode(roleCode);
            role.setRoleName(roleCode);
            role.setSource(SOURCE);
            role.setStatus(STATUS_ACTIVE);
            role.setCreatedAt(now);
            role.setUpdatedAt(now);
            externalUserRoleBindingMapper.insert(role);
        }
        return List.copyOf(normalized);
    }

    private static String tenant(String tenantId) {
        return StringUtils.hasText(tenantId) ? tenantId.trim().toLowerCase(Locale.ROOT) : "default";
    }

    private static String requireText(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }

    /** Identity a business system has already verified for its logged-in user. */
    public record AttestedBusinessUser(String tenantId, String appId, String externalUserId,
                                       String globalUserId, String userName, List<String> roles) {
    }

    public record SyncedBusinessUser(Long businessUserId, String tenantId, String globalUserId,
                                     String displayName, String appId, String externalUserId,
                                     String externalUserName, List<String> roles, boolean newlyCreated) {
        public SyncedBusinessUser(Long businessUserId, String tenantId, String globalUserId,
                                  String displayName, String appId, String externalUserId,
                                  String externalUserName, List<String> roles) {
            this(businessUserId, tenantId, globalUserId, displayName, appId, externalUserId,
                    externalUserName, roles, true);
        }
    }

    public record BusinessSystemAccount(String appId, String externalUserId, String userName, List<String> roles) {
    }

    public static class BusinessUserDisabledException extends RuntimeException {
        public BusinessUserDisabledException(Long businessUserId) {
            super("business user " + businessUserId + " is disabled");
        }
    }
}

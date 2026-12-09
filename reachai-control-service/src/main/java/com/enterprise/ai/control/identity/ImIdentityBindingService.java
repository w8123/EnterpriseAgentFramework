package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.enterprise.ai.control.identity.sso.ImSsoProvider;
import com.enterprise.ai.control.identity.sso.PendingImBindTicketStore;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Resolves verified WeCom / Feishu identities against platform accounts and business users,
 * enforces uniqueness for console user management, and executes safe first-login auto-binding.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImIdentityBindingService {

    private final PlatformUserMapper platformUserMapper;
    private final PlatformLoginSessionMapper sessionMapper;
    private final PlatformSessionTokenCodec tokenCodec;
    private final PlatformSessionCookieService cookieService;
    private final PlatformAuthorizationService authorizationService;
    private final PlatformAuthProperties authProperties;
    private final BusinessUserMapper businessUserMapper;
    private final ExternalUserBindingMapper externalBindingMapper;
    private final ExternalUserRoleBindingMapper externalRoleBindingMapper;
    private final PlatformAuthAuditService auditService;
    private final PendingImBindTicketStore pendingTickets;

    public sealed interface ImLoginResolution {
        record PlatformSession(Long userId, List<String> cookies) implements ImLoginResolution {
        }

        record BusinessEmployee(
                String tenantId,
                Long businessUserId,
                String appId,
                String externalUserId,
                String externalUserName,
                List<String> roles) implements ImLoginResolution {
        }

        record Disabled(String reason) implements ImLoginResolution {
        }

        record Unbound(String reason) implements ImLoginResolution {
        }
    }

    public static String normalizeImUserId(String raw, String fieldLabel) {
        if (!StringUtils.hasText(raw)) return null;
        String trimmed = raw.trim();
        if (trimmed.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldLabel + "长度不能超过 128 位");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch <= 0x20 || ch == 0x7f) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldLabel + "不能包含空格或控制字符");
            }
        }
        return trimmed;
    }

    public void assertPlatformImIdsUnique(Long excludeUserId, String wecomUserId, String feishuUserId) {
        if (StringUtils.hasText(wecomUserId) && existsPlatformUserWithImId(ImSsoProvider.WECOM, wecomUserId, excludeUserId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该企业微信 ID 已绑定其他平台账号");
        }
        if (StringUtils.hasText(feishuUserId) && existsPlatformUserWithImId(ImSsoProvider.FEISHU, feishuUserId, excludeUserId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该飞书 ID 已绑定其他平台账号");
        }
    }

    public void assertBusinessImIdsUnique(Long excludeBusinessUserId, String wecomUserId, String feishuUserId) {
        if (StringUtils.hasText(wecomUserId) && existsBusinessUserWithImId(ImSsoProvider.WECOM, wecomUserId, excludeBusinessUserId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该企业微信 ID 已绑定其他业务用户");
        }
        if (StringUtils.hasText(feishuUserId) && existsBusinessUserWithImId(ImSsoProvider.FEISHU, feishuUserId, excludeBusinessUserId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该飞书 ID 已绑定其他业务用户");
        }
    }

    public ImLoginResolution resolveImLogin(
            String rawProvider,
            List<String> candidateImIds,
            HttpServletRequest request,
            Map<String, ?> auditDetails) {
        String provider = ImSsoProvider.normalizeCode(rawProvider);
        List<String> candidates = candidateImIds == null ? List.of()
                : candidateImIds.stream().filter(StringUtils::hasText).map(String::trim).distinct().toList();
        if (candidates.isEmpty()) {
            return new ImLoginResolution.Unbound("未获取到有效的企业成员身份");
        }

        for (String candidate : candidates) {
            PlatformUserEntity platformUser = findPlatformUserByImId(provider, candidate);
            if (platformUser != null) {
                if (!"ACTIVE".equalsIgnoreCase(platformUser.getStatus())) {
                    return new ImLoginResolution.Disabled("你的管理端账号已被停用，请联系管理员");
                }
                return signInPlatformUser(provider, platformUser, request, auditDetails);
            }
        }

        for (String candidate : candidates) {
            BusinessUserEntity bizUser = findBusinessUserByImId(provider, candidate);
            if (bizUser != null) {
                if (!"ACTIVE".equalsIgnoreCase(bizUser.getStatus())) {
                    return new ImLoginResolution.Disabled("你的账号在 ReachAI 已被停用，请联系管理员");
                }
                return resolveBusinessEmployee(provider, bizUser, auditDetails);
            }
        }

        return new ImLoginResolution.Unbound(null);
    }

    /**
     * If the current login request carries a verified pending IM bind cookie, binds the IM identity
     * to this platform user when both sides are still unoccupied, and returns the Set-Cookie header
     * that clears the single-use pending bind cookie.
     */
    public Optional<String> consumeAndTryBindPlatformUser(HttpServletRequest request, Long platformUserId) {
        if (request == null) return Optional.empty();
        boolean hadCookie = pendingTickets.hasCookie(request);
        Optional<PendingImBindTicketStore.PendingBind> consumed = pendingTickets.consume(request);
        if (consumed.isEmpty()) {
            return hadCookie ? Optional.of(pendingTickets.clearCookie(request)) : Optional.empty();
        }
        PendingImBindTicketStore.PendingBind pending = consumed.get();
        if (platformUserId != null) {
            tryBindToPlatformUser(platformUserId, pending);
        }
        return Optional.of(pendingTickets.clearCookie(request));
    }

    /**
     * Same as {@link #consumeAndTryBindPlatformUser} for an ordinary business employee who logged in
     * via a business-system login entry without a platform console account.
     */
    public Optional<String> consumeAndTryBindBusinessUser(HttpServletRequest request, Long businessUserId) {
        if (request == null) return Optional.empty();
        boolean hadCookie = pendingTickets.hasCookie(request);
        Optional<PendingImBindTicketStore.PendingBind> consumed = pendingTickets.consume(request);
        if (consumed.isEmpty()) {
            return hadCookie ? Optional.of(pendingTickets.clearCookie(request)) : Optional.empty();
        }
        PendingImBindTicketStore.PendingBind pending = consumed.get();
        if (businessUserId != null) {
            tryBindToBusinessUser(businessUserId, pending);
        }
        return Optional.of(pendingTickets.clearCookie(request));
    }

    private void tryBindToPlatformUser(Long userId, PendingImBindTicketStore.PendingBind pending) {
        PlatformUserEntity user = platformUserMapper.selectById(userId);
        if (user == null || !"ACTIVE".equalsIgnoreCase(user.getStatus())) return;
        boolean wecom = ImSsoProvider.WECOM.equals(pending.provider());
        String currentVal = wecom ? user.getWecomUserId() : user.getFeishuUserId();
        if (StringUtils.hasText(currentVal)) return;
        if (existsPlatformUserWithImId(pending.provider(), pending.imUserId(), null)
                || existsBusinessUserWithImId(pending.provider(), pending.imUserId(), null)) {
            return;
        }
        try {
            LambdaUpdateWrapper<PlatformUserEntity> update = new LambdaUpdateWrapper<PlatformUserEntity>()
                    .eq(PlatformUserEntity::getId, userId)
                    .set(PlatformUserEntity::getUpdatedAt, LocalDateTime.now());
            if (wecom) {
                update.isNull(PlatformUserEntity::getWecomUserId).set(PlatformUserEntity::getWecomUserId, pending.imUserId());
            } else {
                update.isNull(PlatformUserEntity::getFeishuUserId).set(PlatformUserEntity::getFeishuUserId, pending.imUserId());
            }
            int affected = platformUserMapper.update(null, update);
            if (affected > 0) {
                auditService.record(null, "PLATFORM_USER_IM_AUTO_BOUND", "PLATFORM_USER", String.valueOf(userId),
                        Map.of("provider", pending.provider(), "imUserId", pending.imUserId()));
            }
        } catch (DuplicateKeyException ignored) {
            log.debug("[ImSso] skipped auto-bind for platform user {} due to concurrent duplicate", userId);
        }
    }

    private void tryBindToBusinessUser(Long businessUserId, PendingImBindTicketStore.PendingBind pending) {
        BusinessUserEntity user = businessUserMapper.selectById(businessUserId);
        if (user == null || !"ACTIVE".equalsIgnoreCase(user.getStatus())) return;
        boolean wecom = ImSsoProvider.WECOM.equals(pending.provider());
        String currentVal = wecom ? user.getWecomUserId() : user.getFeishuUserId();
        if (StringUtils.hasText(currentVal)) return;
        if (existsPlatformUserWithImId(pending.provider(), pending.imUserId(), null)
                || existsBusinessUserWithImId(pending.provider(), pending.imUserId(), null)) {
            return;
        }
        try {
            LambdaUpdateWrapper<BusinessUserEntity> update = new LambdaUpdateWrapper<BusinessUserEntity>()
                    .eq(BusinessUserEntity::getId, businessUserId)
                    .set(BusinessUserEntity::getUpdatedAt, LocalDateTime.now());
            if (wecom) {
                update.isNull(BusinessUserEntity::getWecomUserId).set(BusinessUserEntity::getWecomUserId, pending.imUserId());
            } else {
                update.isNull(BusinessUserEntity::getFeishuUserId).set(BusinessUserEntity::getFeishuUserId, pending.imUserId());
            }
            int affected = businessUserMapper.update(null, update);
            if (affected > 0) {
                auditService.record(null, "BUSINESS_USER_IM_AUTO_BOUND", "BUSINESS_USER", String.valueOf(businessUserId),
                        Map.of("provider", pending.provider(), "imUserId", pending.imUserId()));
            }
        } catch (DuplicateKeyException ignored) {
            log.debug("[ImSso] skipped auto-bind for business user {} due to concurrent duplicate", businessUserId);
        }
    }

    private ImLoginResolution.PlatformSession signInPlatformUser(
            String provider,
            PlatformUserEntity user,
            HttpServletRequest request,
            Map<String, ?> auditDetails) {
        LocalDateTime now = LocalDateTime.now();
        user.setLastLoginAt(now);
        user.setUpdatedAt(now);
        platformUserMapper.updateById(user);
        String rawToken = tokenCodec.issueRawToken();
        PlatformLoginSessionEntity session = new PlatformLoginSessionEntity();
        session.setSessionId("pls_" + UUID.randomUUID());
        session.setUserId(user.getId());
        session.setProvider("IM_" + provider.toUpperCase(Locale.ROOT));
        session.setAccessTokenId(tokenCodec.digest(rawToken));
        session.setExpiresAt(now.plus(authProperties.getSessionTtl()));
        session.setCreatedAt(now);
        sessionMapper.insert(session);
        PlatformAuthenticatedSession authenticated = authorizationService.authenticatedSession(user, session);
        auditService.record(authenticated, "PLATFORM_IM_SSO_LOGIN_SUCCEEDED", "PLATFORM_USER",
                String.valueOf(user.getId()), auditDetails == null ? Map.of("provider", provider) : auditDetails);
        return new ImLoginResolution.PlatformSession(
                user.getId(),
                List.of(cookieService.issueCookie(request, rawToken), cookieService.expireLegacyCookie(request)));
    }

    private ImLoginResolution resolveBusinessEmployee(
            String provider,
            BusinessUserEntity bizUser,
            Map<String, ?> auditDetails) {
        List<ExternalUserBindingEntity> bindings = externalBindingMapper.selectList(
                        new LambdaQueryWrapper<ExternalUserBindingEntity>()
                                .eq(ExternalUserBindingEntity::getBusinessUserId, bizUser.getId()))
                .stream()
                .filter(b -> "ACTIVE".equalsIgnoreCase(b.getStatus())
                        && StringUtils.hasText(b.getAppId())
                        && StringUtils.hasText(b.getExternalUserId()))
                .sorted(Comparator
                        .comparing(ExternalUserBindingEntity::getLastSeenAt, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(ExternalUserBindingEntity::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(ExternalUserBindingEntity::getId, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        if (bindings.isEmpty()) {
            return new ImLoginResolution.Unbound("该业务用户尚未关联具体业务系统账号，请先用业务系统账号登录一次");
        }
        ExternalUserBindingEntity primary = bindings.get(0);
        String tenantId = StringUtils.hasText(primary.getTenantId()) ? primary.getTenantId()
                : (StringUtils.hasText(bizUser.getTenantId()) ? bizUser.getTenantId() : "default");
        List<String> roles = externalRoleBindingMapper.selectList(
                        new LambdaQueryWrapper<ExternalUserRoleBindingEntity>()
                                .eq(ExternalUserRoleBindingEntity::getTenantId, tenantId)
                                .eq(ExternalUserRoleBindingEntity::getBusinessUserId, bizUser.getId())
                                .eq(ExternalUserRoleBindingEntity::getAppId, primary.getAppId())
                                .eq(ExternalUserRoleBindingEntity::getExternalUserId, primary.getExternalUserId()))
                .stream()
                .filter(r -> "ACTIVE".equalsIgnoreCase(r.getStatus())
                        && Objects.equals(tenantId, r.getTenantId())
                        && Objects.equals(bizUser.getId(), r.getBusinessUserId())
                        && Objects.equals(primary.getAppId(), r.getAppId())
                        && Objects.equals(primary.getExternalUserId(), r.getExternalUserId())
                        && StringUtils.hasText(r.getRoleCode()))
                .map(ExternalUserRoleBindingEntity::getRoleCode)
                .distinct()
                .toList();
        LocalDateTime now = LocalDateTime.now();
        bizUser.setLastSeenAt(now);
        bizUser.setUpdatedAt(now);
        businessUserMapper.updateById(bizUser);
        String displayName = StringUtils.hasText(primary.getExternalUserName())
                ? primary.getExternalUserName()
                : (StringUtils.hasText(bizUser.getDisplayName()) ? bizUser.getDisplayName() : primary.getExternalUserId());
        Map<String, Object> details = new LinkedHashMap<>();
        if (auditDetails != null) details.putAll(auditDetails);
        details.put("appId", primary.getAppId());
        details.put("externalUserId", primary.getExternalUserId());
        auditService.record(null, "EMPLOYEE_IM_SSO_LOGIN_SUCCEEDED", "BUSINESS_USER",
                String.valueOf(bizUser.getId()), details);
        return new ImLoginResolution.BusinessEmployee(
                tenantId,
                bizUser.getId(),
                primary.getAppId(),
                primary.getExternalUserId(),
                displayName,
                roles);
    }

    private PlatformUserEntity findPlatformUserByImId(String provider, String imUserId) {
        boolean wecom = ImSsoProvider.WECOM.equals(provider);
        LambdaQueryWrapper<PlatformUserEntity> query = new LambdaQueryWrapper<>();
        if (wecom) query.eq(PlatformUserEntity::getWecomUserId, imUserId);
        else query.eq(PlatformUserEntity::getFeishuUserId, imUserId);
        PlatformUserEntity user = platformUserMapper.selectOne(query.last("limit 1"));
        if (user == null) return null;
        String stored = wecom ? user.getWecomUserId() : user.getFeishuUserId();
        return Objects.equals(imUserId, stored) ? user : null;
    }

    private BusinessUserEntity findBusinessUserByImId(String provider, String imUserId) {
        boolean wecom = ImSsoProvider.WECOM.equals(provider);
        LambdaQueryWrapper<BusinessUserEntity> query = new LambdaQueryWrapper<>();
        if (wecom) query.eq(BusinessUserEntity::getWecomUserId, imUserId);
        else query.eq(BusinessUserEntity::getFeishuUserId, imUserId);
        BusinessUserEntity user = businessUserMapper.selectOne(query.last("limit 1"));
        if (user == null) return null;
        String stored = wecom ? user.getWecomUserId() : user.getFeishuUserId();
        return Objects.equals(imUserId, stored) ? user : null;
    }

    private boolean existsPlatformUserWithImId(String provider, String imUserId, Long excludeUserId) {
        PlatformUserEntity match = findPlatformUserByImId(provider, imUserId);
        return match != null && !Objects.equals(match.getId(), excludeUserId);
    }

    private boolean existsBusinessUserWithImId(String provider, String imUserId, Long excludeBusinessUserId) {
        BusinessUserEntity match = findBusinessUserByImId(provider, imUserId);
        return match != null && !Objects.equals(match.getId(), excludeBusinessUserId);
    }
}

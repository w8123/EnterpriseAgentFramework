package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class BusinessUserDirectoryController {

    private final BusinessUserMapper businessUserMapper;
    private final ExternalUserBindingMapper externalUserBindingMapper;
    private final ExternalUserRoleBindingMapper externalUserRoleBindingMapper;
    private final PlatformRequestAuthorization requestAuthorization;
    private final PlatformAuthAuditService authAuditService;
    private final PlatformUserMapper platformUserMapper;

    @GetMapping("/api/platform/business-users")
    public ResponseEntity<PageResult<BusinessUserView>> listBusinessUsers(
            HttpServletRequest httpRequest,
            @RequestParam(defaultValue = "1") int current,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "default") String tenantId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status) {
        requestAuthorization.requireGlobalPermission(httpRequest, PlatformPermissions.BUSINESS_USER_READ);
        if (StringUtils.hasText(tenantId) && !"default".equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅支持当前企业目录");
        }
        int page = Math.max(current, 1);
        int pageSize = Math.min(Math.max(size, 1), 200);
        LambdaQueryWrapper<BusinessUserEntity> base = new LambdaQueryWrapper<BusinessUserEntity>()
                .eq(BusinessUserEntity::getTenantId, "default")
                .eq(StringUtils.hasText(status), BusinessUserEntity::getStatus, trim(status))
                .and(StringUtils.hasText(keyword), wrapper -> wrapper
                        .like(BusinessUserEntity::getGlobalUserId, trim(keyword))
                        .or()
                        .like(BusinessUserEntity::getDisplayName, trim(keyword))
                        .or()
                        .like(BusinessUserEntity::getEmail, trim(keyword))
                        .or()
                        .like(BusinessUserEntity::getMobile, trim(keyword))
                        .or()
                        .like(BusinessUserEntity::getWecomUserId, trim(keyword))
                        .or()
                        .like(BusinessUserEntity::getFeishuUserId, trim(keyword)));
        Long total = businessUserMapper.selectCount(base);
        List<BusinessUserView> records = businessUserMapper.selectList(base
                        .orderByDesc(BusinessUserEntity::getUpdatedAt)
                        .orderByDesc(BusinessUserEntity::getId)
                        .last("limit " + ((page - 1) * pageSize) + ", " + pageSize))
                .stream()
                .map(this::toBusinessUserView)
                .toList();
        return ResponseEntity.ok(new PageResult<>(records, total == null ? 0 : total, pageSize, page));
    }

    @PutMapping("/api/platform/business-users/{id}")
    @Transactional
    public ResponseEntity<BusinessUserView> updateBusinessUser(HttpServletRequest httpRequest,
                                                               @PathVariable Long id,
                                                               @RequestBody BusinessUserUpdateCommand request) {
        PlatformAuthenticatedSession actor = requestAuthorization.requireGlobalPermission(
                httpRequest, PlatformPermissions.BUSINESS_USER_MANAGE);
        BusinessUserEntity entity = businessUserMapper.selectById(id);
        if (entity == null || !"default".equals(entity.getTenantId())) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        if (StringUtils.hasText(request.globalUserId())) {
            entity.setGlobalUserId(request.globalUserId().trim());
        }
        if (StringUtils.hasText(request.displayName())) {
            entity.setDisplayName(request.displayName().trim());
        }
        if (request.email() != null) {
            entity.setEmail(trim(request.email()));
        }
        if (request.mobile() != null) {
            entity.setMobile(trim(request.mobile()));
        }
        if (StringUtils.hasText(request.status())) {
            entity.setStatus(request.status().trim());
        }
        String nextWecom = request.wecomUserId() != null
                ? ImIdentityBindingService.normalizeImUserId(request.wecomUserId(), "企业微信 ID")
                : entity.getWecomUserId();
        String nextFeishu = request.feishuUserId() != null
                ? ImIdentityBindingService.normalizeImUserId(request.feishuUserId(), "飞书 ID")
                : entity.getFeishuUserId();
        assertBusinessImUnique(entity.getId(), nextWecom, nextFeishu);
        LocalDateTime now = LocalDateTime.now();
        entity.setWecomUserId(nextWecom);
        entity.setFeishuUserId(nextFeishu);
        entity.setUpdatedAt(now);
        try {
            businessUserMapper.updateById(entity);
            if (request.wecomUserId() != null || request.feishuUserId() != null) {
                businessUserMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BusinessUserEntity>()
                        .eq(BusinessUserEntity::getId, entity.getId())
                        .set(BusinessUserEntity::getWecomUserId, nextWecom)
                        .set(BusinessUserEntity::getFeishuUserId, nextFeishu)
                        .set(BusinessUserEntity::getUpdatedAt, now));
            }
        } catch (DuplicateKeyException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "企微或飞书 ID 已被其他业务用户绑定");
        }
        authAuditService.record(
                actor,
                "BUSINESS_USER_PROFILE_UPDATED",
                "BUSINESS_USER",
                String.valueOf(id),
                Map.of("status", StringUtils.hasText(entity.getStatus()) ? entity.getStatus() : ""));
        return ResponseEntity.ok(toBusinessUserView(entity));
    }

    @GetMapping("/api/platform/business-users/{id}/identities")
    public ResponseEntity<List<ExternalIdentityView>> listBusinessUserIdentities(
            HttpServletRequest httpRequest,
            @PathVariable Long id) {
        requestAuthorization.requireGlobalPermission(httpRequest, PlatformPermissions.BUSINESS_USER_READ);
        BusinessUserEntity user = businessUserMapper.selectById(id);
        if (user == null || !"default".equals(user.getTenantId())) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(externalUserBindingMapper.selectList(new LambdaQueryWrapper<ExternalUserBindingEntity>()
                .eq(ExternalUserBindingEntity::getTenantId, user.getTenantId())
                        .eq(ExternalUserBindingEntity::getBusinessUserId, id)
                        .orderByDesc(ExternalUserBindingEntity::getId))
                .stream()
                .filter(binding -> id.equals(binding.getBusinessUserId()) && user.getTenantId().equals(binding.getTenantId()))
                .map(this::toExternalIdentityView)
                .toList());
    }

    @PostMapping("/api/platform/business-users/{id}/identities")
    @Transactional
    public ResponseEntity<ExternalIdentityView> saveBusinessUserIdentity(HttpServletRequest httpRequest,
                                                                         @PathVariable Long id,
                                                                         @RequestBody ExternalIdentityCommand request) {
        PlatformAuthenticatedSession actor = requestAuthorization.requireGlobalPermission(
                httpRequest, PlatformPermissions.BUSINESS_USER_MANAGE);
        BusinessUserEntity businessUser = businessUserMapper.selectById(id);
        if (businessUser == null || !"default".equals(businessUser.getTenantId())) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        if (request == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "identity is required");
        String requestedApp = requireText(request.appId(), "appId");
        String requestedUser = requireText(request.externalUserId(), "externalUserId");
        ExternalUserBindingEntity entity = resolveIdentity(id, request.id(), requestedApp, requestedUser);
        String tenant = requireText(businessUser.getTenantId(), "tenantId");
        if (entity.getId() != null && (!id.equals(entity.getBusinessUserId()) || !tenant.equals(entity.getTenantId()))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "identity not found for this business user");
        }
        String oldApp = entity.getAppId();
        String oldUser = entity.getExternalUserId();
        boolean keyChanged = entity.getId() != null
                && (!requestedApp.equals(oldApp) || !requestedUser.equals(oldUser));
        if (keyChanged && request.roles() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "changing identity requires explicit roles");
        }
        if (request.roles() != null && request.roles().stream().anyMatch(code -> !StringUtils.hasText(code))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "role codes must not be blank");
        }
        entity.setTenantId(tenant);
        entity.setBusinessUserId(id);
        entity.setAppId(requestedApp);
        entity.setExternalUserId(requestedUser);
        entity.setExternalUserName(StringUtils.hasText(request.externalUserName())
                ? request.externalUserName().trim()
                : request.externalUserId().trim());
        entity.setDeptId(trim(request.deptId()));
        entity.setDeptName(trim(request.deptName()));
        if (StringUtils.hasText(request.status())) {
            entity.setStatus(request.status().trim());
        } else if (entity.getId() == null) {
            entity.setStatus("ACTIVE");
        }
        entity.setUpdatedAt(LocalDateTime.now());
        try {
            if (entity.getId() == null) {
                entity.setCreatedAt(LocalDateTime.now());
                externalUserBindingMapper.insert(entity);
            } else {
                externalUserBindingMapper.updateById(entity);
            }
        } catch (DuplicateKeyException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "identity already belongs to a business user");
        }
        if (keyChanged) {
            reconcileRoleBindings(tenant, id, oldApp, oldUser, List.of());
        }
        // Missing roles is a metadata edit. Only an explicit list replaces the assigned codes.
        if (request.roles() != null) {
            reconcileRoleBindings(tenant, id, requestedApp, requestedUser, request.roles());
        }
        ExternalIdentityView saved = toExternalIdentityView(entity);
        authAuditService.record(
                actor,
                "BUSINESS_USER_IDENTITY_SAVED",
                "EXTERNAL_USER_BINDING",
                String.valueOf(entity.getId()),
                Map.of(
                        "businessUserId", id,
                        "appId", entity.getAppId(),
                        "roleCount", saved.roles().size(),
                        "status", entity.getStatus()));
        return ResponseEntity.ok(saved);
    }

    private ExternalUserBindingEntity resolveIdentity(Long businessUserId, Long bindingId, String appId, String externalUserId) {
        if (bindingId != null) {
            ExternalUserBindingEntity byId = externalUserBindingMapper.selectByIdForUpdate(bindingId);
            if (byId == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "identity not found");
            return byId;
        }
        ExternalUserBindingEntity existing = externalUserBindingMapper.selectOne(new LambdaQueryWrapper<ExternalUserBindingEntity>()
                .eq(ExternalUserBindingEntity::getBusinessUserId, businessUserId)
                .eq(ExternalUserBindingEntity::getAppId, appId)
                .eq(ExternalUserBindingEntity::getExternalUserId, externalUserId)
                .last("limit 1 for update"));
        if (existing != null && (!businessUserId.equals(existing.getBusinessUserId())
                || !appId.equals(existing.getAppId()) || !externalUserId.equals(existing.getExternalUserId()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "identity does not match an existing account exactly");
        }
        return existing == null ? new ExternalUserBindingEntity() : existing;
    }

    private void reconcileRoleBindings(String tenantId, Long businessUserId, String appId, String externalUserId,
                                       List<String> roleCodes) {
        var additions = new LinkedHashSet<String>();
        roleCodes.forEach(code -> additions.add(code.trim()));
        // Do not let a case-insensitive collation expand this deletion to another identity.
        externalUserRoleBindingMapper.selectList(new LambdaQueryWrapper<ExternalUserRoleBindingEntity>()
                .eq(ExternalUserRoleBindingEntity::getTenantId, tenantId)
                .eq(ExternalUserRoleBindingEntity::getBusinessUserId, businessUserId)
                .eq(ExternalUserRoleBindingEntity::getAppId, appId)
                .eq(ExternalUserRoleBindingEntity::getExternalUserId, externalUserId)
                .last("FOR UPDATE")).stream()
                .filter(role -> tenantId.equals(role.getTenantId())
                        && businessUserId.equals(role.getBusinessUserId())
                        && appId.equals(role.getAppId())
                        && externalUserId.equals(role.getExternalUserId()))
                .forEach(role -> {
                    // Keep the original source, display name and status of every retained binding.
                    if (!additions.remove(role.getRoleCode())) externalUserRoleBindingMapper.deleteById(role.getId());
                });
        for (String roleCode : additions) {
            ExternalUserRoleBindingEntity role = new ExternalUserRoleBindingEntity();
            role.setTenantId(tenantId);
            role.setBusinessUserId(businessUserId);
            role.setAppId(appId);
            role.setExternalUserId(externalUserId);
            role.setRoleCode(roleCode);
            role.setRoleName(roleCode);
            role.setSource("MANUAL");
            role.setStatus("ACTIVE");
            role.setCreatedAt(LocalDateTime.now());
            role.setUpdatedAt(LocalDateTime.now());
            externalUserRoleBindingMapper.insert(role);
        }
    }

    private BusinessUserView toBusinessUserView(BusinessUserEntity entity) {
        List<ExternalUserBindingEntity> bindings = externalUserBindingMapper.selectList(
                new LambdaQueryWrapper<ExternalUserBindingEntity>()
                        .eq(ExternalUserBindingEntity::getTenantId, entity.getTenantId())
                        .eq(ExternalUserBindingEntity::getBusinessUserId, entity.getId())).stream()
                .filter(row -> entity.getId().equals(row.getBusinessUserId()) && entity.getTenantId().equals(row.getTenantId()))
                .toList();
        List<ExternalUserRoleBindingEntity> roles = externalUserRoleBindingMapper.selectList(
                new LambdaQueryWrapper<ExternalUserRoleBindingEntity>()
                        .eq(ExternalUserRoleBindingEntity::getTenantId, entity.getTenantId())
                        .eq(ExternalUserRoleBindingEntity::getBusinessUserId, entity.getId())).stream()
                .filter(row -> entity.getId().equals(row.getBusinessUserId()) && entity.getTenantId().equals(row.getTenantId()))
                .toList();
        return new BusinessUserView(
                entity.getId(),
                entity.getTenantId(),
                entity.getGlobalUserId(),
                entity.getDisplayName(),
                entity.getEmail(),
                entity.getMobile(),
                entity.getStatus(),
                entity.getSource(),
                instantText(entity.getLastSeenAt()),
                instantText(entity.getCreatedAt()),
                instantText(entity.getUpdatedAt()),
                bindings.size(),
                bindings.stream()
                        .map(binding -> binding.getAppId() + ":" + binding.getExternalUserId())
                        .distinct()
                        .toList(),
                roles.stream()
                        .map(ExternalUserRoleBindingEntity::getRoleCode)
                        .filter(StringUtils::hasText)
                        .distinct()
                        .toList(),
                entity.getWecomUserId(),
                entity.getFeishuUserId());
    }

    private void assertBusinessImUnique(Long excludeId, String wecomUserId, String feishuUserId) {
        if (StringUtils.hasText(wecomUserId)) {
            BusinessUserEntity existing = businessUserMapper.selectOne(new LambdaQueryWrapper<BusinessUserEntity>()
                    .eq(BusinessUserEntity::getWecomUserId, wecomUserId)
                    .last("limit 1"));
            if (existing != null && java.util.Objects.equals(wecomUserId, existing.getWecomUserId())
                    && !java.util.Objects.equals(existing.getId(), excludeId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该企业微信 ID 已绑定其他业务用户");
            }
            PlatformUserEntity platExisting = platformUserMapper.selectOne(new LambdaQueryWrapper<PlatformUserEntity>()
                    .eq(PlatformUserEntity::getWecomUserId, wecomUserId)
                    .last("limit 1"));
            if (platExisting != null && java.util.Objects.equals(wecomUserId, platExisting.getWecomUserId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该企业微信 ID 已在「组织与人员」中绑定平台账号");
            }
        }
        if (StringUtils.hasText(feishuUserId)) {
            BusinessUserEntity existing = businessUserMapper.selectOne(new LambdaQueryWrapper<BusinessUserEntity>()
                    .eq(BusinessUserEntity::getFeishuUserId, feishuUserId)
                    .last("limit 1"));
            if (existing != null && java.util.Objects.equals(feishuUserId, existing.getFeishuUserId())
                    && !java.util.Objects.equals(existing.getId(), excludeId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该飞书 ID 已绑定其他业务用户");
            }
            PlatformUserEntity platExisting = platformUserMapper.selectOne(new LambdaQueryWrapper<PlatformUserEntity>()
                    .eq(PlatformUserEntity::getFeishuUserId, feishuUserId)
                    .last("limit 1"));
            if (platExisting != null && java.util.Objects.equals(feishuUserId, platExisting.getFeishuUserId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该飞书 ID 已在「组织与人员」中绑定平台账号");
            }
        }
    }

    private ExternalIdentityView toExternalIdentityView(ExternalUserBindingEntity entity) {
        List<ExternalRoleView> roles = externalUserRoleBindingMapper.selectList(
                        new LambdaQueryWrapper<ExternalUserRoleBindingEntity>()
                                .eq(ExternalUserRoleBindingEntity::getTenantId, entity.getTenantId())
                                .eq(ExternalUserRoleBindingEntity::getBusinessUserId, entity.getBusinessUserId())
                                .eq(ExternalUserRoleBindingEntity::getAppId, entity.getAppId())
                                .eq(ExternalUserRoleBindingEntity::getExternalUserId, entity.getExternalUserId()))
                .stream()
                .filter(role -> java.util.Objects.equals(entity.getTenantId(), role.getTenantId())
                        && java.util.Objects.equals(entity.getBusinessUserId(), role.getBusinessUserId())
                        && java.util.Objects.equals(entity.getAppId(), role.getAppId())
                        && java.util.Objects.equals(entity.getExternalUserId(), role.getExternalUserId()))
                .map(role -> new ExternalRoleView(
                        role.getId(),
                        role.getRoleCode(),
                        role.getRoleName(),
                        role.getSource(),
                        role.getStatus()))
                .toList();
        return new ExternalIdentityView(
                entity.getId(),
                entity.getTenantId(),
                entity.getBusinessUserId(),
                entity.getAppId(),
                entity.getExternalUserId(),
                entity.getExternalUserName(),
                entity.getDeptId(),
                entity.getDeptName(),
                entity.getStatus(),
                instantText(entity.getLastSeenAt()),
                roles);
    }

    private String requireText(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }

    private String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : value;
    }

    private String instantText(LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant().toString();
    }

    public record PageResult<T>(List<T> records, long total, int size, int current) {
    }

    public record BusinessUserView(
            Long id,
            String tenantId,
            String globalUserId,
            String displayName,
            String email,
            String mobile,
            String status,
            String source,
            String lastSeenAt,
            String createdAt,
            String updatedAt,
            int bindingCount,
            List<String> externalIdentities,
            List<String> roleCodes,
            String wecomUserId,
            String feishuUserId
    ) {
    }

    public record BusinessUserUpdateCommand(
            String globalUserId,
            String displayName,
            String email,
            String mobile,
            String status,
            String wecomUserId,
            String feishuUserId
    ) {
    }

    public record ExternalIdentityView(
            Long id,
            String tenantId,
            Long businessUserId,
            String appId,
            String externalUserId,
            String externalUserName,
            String deptId,
            String deptName,
            String status,
            String lastSeenAt,
            List<ExternalRoleView> roles
    ) {
    }

    public record ExternalRoleView(
            Long id,
            String roleCode,
            String roleName,
            String source,
            String status
    ) {
    }

    public record ExternalIdentityCommand(
            Long id,
            String appId,
            String externalUserId,
            String externalUserName,
            String deptId,
            String deptName,
            String status,
            List<String> roles
    ) {
    }
}

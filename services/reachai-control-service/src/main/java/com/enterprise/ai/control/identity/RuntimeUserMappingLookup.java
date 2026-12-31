package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Objects;

/**
 * Read side of platform-user to business/runtime identity resolution for Control modules.
 * Personnel bindings are the only source of business account authority. Historical mapping
 * rows preserve existing personal-space owner IDs only.
 */
@Component
public class RuntimeUserMappingLookup {

    private final RuntimeUserMappingMapper mappingMapper;
    private JdbcTemplate jdbcTemplate;

    public RuntimeUserMappingLookup(RuntimeUserMappingMapper mappingMapper) {
        this.mappingMapper = mappingMapper;
    }

    @Autowired
    public void setJdbcTemplate(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Distinct ACTIVE Runtime user ids mapped to this platform user in the tenant, newest first. */
    public List<String> activeRuntimeUserIds(String tenantId, Long platformUserId) {
        if (!StringUtils.hasText(tenantId) || platformUserId == null || platformUserId <= 0) return List.of();
        return mappingMapper.selectList(
                        Wrappers.<RuntimeUserMappingEntity>lambdaQuery()
                                .eq(RuntimeUserMappingEntity::getTenantId, tenantId)
                                .eq(RuntimeUserMappingEntity::getPlatformUserId, platformUserId)
                                .eq(RuntimeUserMappingEntity::getStatus, "ACTIVE")
                                .eq(RuntimeUserMappingEntity::getActiveMarker, 1)
                                .orderByDesc(RuntimeUserMappingEntity::getUpdatedAt))
                .stream()
                .map(RuntimeUserMappingEntity::getRuntimeUserId)
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
    }

    /** Never revive a detached business identity from a legacy personal-space owner. */
    public List<String> activeExternalUserIds(String tenantId, Long platformUserId, String projectCode) {
        if (platformUserId == null || !StringUtils.hasText(tenantId) || !StringUtils.hasText(projectCode)) {
            return List.of();
        }
        String tenant = tenantId.trim();
        String code = projectCode.trim();
        // Do not suppress directory failures. An unavailable check must never resolve as an employee.
        return jdbcTemplate.query("""
                SELECT e.external_user_id, e.app_id, e.tenant_id, b.tenant_id
                FROM control_personnel_identity i
                JOIN control_platform_user u ON u.id = i.user_id
                JOIN control_business_user b ON b.id = i.business_user_id
                JOIN control_external_user_binding e ON e.business_user_id = b.id
                WHERE i.user_id = ? AND u.status = 'ACTIVE'
                  AND b.tenant_id = ? AND b.status = 'ACTIVE'
                  AND e.tenant_id = ? AND e.app_id = ? AND e.status = 'ACTIVE'
                ORDER BY e.id
                """, (rs, row) -> code.equals(rs.getString(2)) && tenant.equals(rs.getString(3))
                        && tenant.equals(rs.getString(4)) ? rs.getString(1) : null,
                platformUserId, tenant, tenant, code).stream()
                .filter(StringUtils::hasText).distinct().toList();
    }

    /** Qualified business identities must have a single active directory owner. */
    public Long activePlatformUserId(String tenantId, String runtimeUserId) {
        if (!StringUtils.hasText(tenantId) || !StringUtils.hasText(runtimeUserId)) return null;
        String normalizedTenant = tenantId.trim();
        String normalizedRuntimeUser = runtimeUserId.trim();
        int colon = normalizedRuntimeUser.indexOf(':');
        if (colon > 0 && colon < normalizedRuntimeUser.length() - 1) {
            String appId = normalizedRuntimeUser.substring(0, colon);
            String extId = normalizedRuntimeUser.substring(colon + 1);
            List<Long> boundUsers = jdbcTemplate.query("""
                    SELECT i.user_id, e.app_id, e.external_user_id, e.tenant_id, b.tenant_id
                    FROM control_personnel_identity i
                    JOIN control_platform_user u ON u.id = i.user_id
                    JOIN control_business_user b ON b.id = i.business_user_id
                    JOIN control_external_user_binding e ON e.business_user_id = b.id
                    WHERE u.status = 'ACTIVE'
                      AND b.tenant_id = ? AND b.status = 'ACTIVE'
                      AND e.tenant_id = ? AND e.app_id = ? AND e.external_user_id = ? AND e.status = 'ACTIVE'
                    """, (rs, row) -> appId.equals(rs.getString(2)) && extId.equals(rs.getString(3))
                            && normalizedTenant.equals(rs.getString(4)) && normalizedTenant.equals(rs.getString(5))
                            ? rs.getLong(1) : null,
                    normalizedTenant, normalizedTenant, appId, extId);
            return boundUsers.size() == 1 && boundUsers.get(0) != null && boundUsers.get(0) > 0
                    ? boundUsers.get(0) : null;
        }
        List<Long> ids = mappingMapper.selectList(
                        Wrappers.<RuntimeUserMappingEntity>lambdaQuery()
                                .eq(RuntimeUserMappingEntity::getTenantId, normalizedTenant)
                                .eq(RuntimeUserMappingEntity::getRuntimeUserId, normalizedRuntimeUser)
                                .eq(RuntimeUserMappingEntity::getStatus, "ACTIVE")
                                .eq(RuntimeUserMappingEntity::getActiveMarker, 1))
                .stream()
                .map(RuntimeUserMappingEntity::getPlatformUserId)
                .filter(Objects::nonNull)
                .filter(id -> id > 0)
                .distinct()
                .toList();
        return ids.size() == 1 ? ids.get(0) : null;
    }
}

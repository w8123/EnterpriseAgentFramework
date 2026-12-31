package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface PlatformUserRoleMapper extends BaseMapper<PlatformUserRoleEntity> {

    /** Locks active global administrators while the bootstrap invariant is evaluated. */
    @Select("""
            SELECT ur.id, ur.user_id, ur.role_id, ur.scope_type, ur.scope_value, ur.created_at
            FROM control_platform_user_role ur
            JOIN control_platform_role r ON r.id = ur.role_id
            JOIN control_platform_user u ON u.id = ur.user_id
            WHERE r.role_code = 'PLATFORM_ADMIN'
              AND UPPER(r.status) = 'ACTIVE'
              AND UPPER(u.status) = 'ACTIVE'
              AND UPPER(ur.scope_type) = 'GLOBAL'
              AND ur.scope_value = '*'
            FOR UPDATE
            """)
    List<PlatformUserRoleEntity> selectActiveGlobalPlatformAdministratorGrantsForUpdate();
}

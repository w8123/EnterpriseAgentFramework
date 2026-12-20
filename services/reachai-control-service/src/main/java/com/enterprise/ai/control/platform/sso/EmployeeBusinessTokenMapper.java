package com.enterprise.ai.control.platform.sso;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

@Mapper
public interface EmployeeBusinessTokenMapper extends BaseMapper<EmployeeBusinessTokenEntity> {

    @Delete("DELETE FROM control_employee_business_token WHERE tenant_id = #{tenantId} AND external_user_id = #{externalUserId}")
    int deleteByTenantAndUser(@Param("tenantId") String tenantId, @Param("externalUserId") String externalUserId);

    @Delete("DELETE FROM control_employee_business_token WHERE expires_at < #{before} LIMIT #{limit}")
    int deleteExpiredBefore(@Param("before") LocalDateTime before, @Param("limit") int limit);
}

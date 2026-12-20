package com.enterprise.ai.control.platform;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface EmployeePortalSessionMapper extends BaseMapper<EmployeePortalSessionEntity> {

    @Select("SELECT token_digest, entry_kind, tenant_id, project_code, external_user_id, business_user_id, " +
            "session_json, expires_at, revoked_at, created_at, last_accessed_at " +
            "FROM control_employee_portal_session " +
            "WHERE token_digest = #{tokenDigest} AND entry_kind = #{entryKind} LIMIT 1")
    EmployeePortalSessionEntity findByDigestAndKind(@Param("tokenDigest") String tokenDigest,
                                                    @Param("entryKind") String entryKind);

    @Update("UPDATE control_employee_portal_session " +
            "SET revoked_at = #{now}, last_accessed_at = #{now} " +
            "WHERE token_digest = #{tokenDigest} AND entry_kind = 'TICKET' AND revoked_at IS NULL AND expires_at > #{now}")
    int consumeActiveTicket(@Param("tokenDigest") String tokenDigest, @Param("now") LocalDateTime now);

    @Update("UPDATE control_employee_portal_session " +
            "SET revoked_at = #{now}, last_accessed_at = #{now} " +
            "WHERE token_digest = #{tokenDigest} AND entry_kind = 'SESSION' AND revoked_at IS NULL")
    int revokeSession(@Param("tokenDigest") String tokenDigest, @Param("now") LocalDateTime now);

    @Update("UPDATE control_employee_portal_session " +
            "SET last_accessed_at = #{now} " +
            "WHERE token_digest = #{tokenDigest} AND entry_kind = 'SESSION' AND revoked_at IS NULL")
    int touchSession(@Param("tokenDigest") String tokenDigest, @Param("now") LocalDateTime now);

    @Delete("DELETE FROM control_employee_portal_session " +
            "WHERE expires_at <= #{expiredBefore} OR (revoked_at IS NOT NULL AND revoked_at <= #{revokedBefore}) " +
            "LIMIT #{limit}")
    int deleteExpiredOrOldRevoked(@Param("expiredBefore") LocalDateTime expiredBefore,
                                  @Param("revokedBefore") LocalDateTime revokedBefore,
                                  @Param("limit") int limit);
}

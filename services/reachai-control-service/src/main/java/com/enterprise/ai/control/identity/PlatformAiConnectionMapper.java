package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface PlatformAiConnectionMapper extends BaseMapper<PlatformAiConnectionEntity> {
    @Delete("DELETE FROM control_platform_ai_review_session WHERE owner_user_id = #{owner} AND connection_id = #{id}")
    int deleteReviewSession(@Param("owner") long owner, @Param("id") long id);

    @Delete("DELETE FROM control_platform_ai_review_session WHERE owner_user_id = #{owner}")
    int deleteUserReviewSessions(@Param("owner") long owner);
}

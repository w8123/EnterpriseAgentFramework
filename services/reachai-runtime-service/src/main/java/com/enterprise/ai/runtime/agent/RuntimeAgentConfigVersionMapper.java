package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface RuntimeAgentConfigVersionMapper extends BaseMapper<RuntimeAgentConfigVersionEntity> {
    record ModuleScope(Long projectId, String projectCode, String configJson) {}

    /** A draft may be reviewed without making any outbound request. A live read requires the active pointer. */
    @Select("""
            SELECT v.config_json
            FROM runtime_agent a JOIN runtime_agent_config_version v ON v.agent_id = a.id
            WHERE a.id = #{agent} AND v.id = #{version}
              AND ((v.status = 'ACTIVE' AND a.active_config_version_id = v.id AND a.enabled = 1)
                   OR (#{review} = 1 AND v.status = 'DRAFT'))
            """)
    @org.apache.ibatis.annotations.Options(useCache = false,
            flushCache = org.apache.ibatis.annotations.Options.FlushCachePolicy.TRUE)
    String marketConditionConfig(@Param("agent") String agent, @Param("version") long version,
                                 @Param("review") int review);

    @Select("""
            SELECT a.project_id, a.project_code, v.config_json
            FROM runtime_agent a JOIN runtime_agent_config_version v ON v.agent_id=a.id
            WHERE (a.project_id=#{id} OR a.project_code=#{code}
                OR v.config_json LIKE '%"systems"%')
              AND (v.status IN ('DRAFT','ACTIVE') OR v.id=a.active_config_version_id)
            ORDER BY a.id, v.id FOR UPDATE
            """)
    java.util.List<ModuleScope> lockModuleScopes(@Param("id") long id, @Param("code") String code);

    /** Full external-pin coverage without hydrating unrelated configuration JSON or Agent rows. */
    @Select("""
            <script>
            SELECT COUNT(c.id) existing_count,
                   COALESCE(SUM(CASE WHEN a.id IS NULL THEN 1 ELSE 0 END), 0) missing_owner_count
            FROM runtime_agent_config_version c LEFT JOIN runtime_agent a ON a.id=c.agent_id
            WHERE c.id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    PinCoverage inspectPinnedCoverage(@Param("ids") java.util.Collection<Long> ids);

    @lombok.Data
    class PinCoverage {
        private long existingCount;
        private long missingOwnerCount;
    }
}

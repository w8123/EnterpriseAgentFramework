package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface RuntimeAgentMapper extends BaseMapper<RuntimeAgentEntity> {
    @Select("SELECT id, project_id, project_code FROM runtime_agent WHERE id = #{id}")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    RuntimeAgentEntity marketOwner(@Param("id") String id);

    /** One bounded lookup; an alias belonging to another row must never shadow a stable Agent ID. */
    @Select("""
            SELECT id, project_id, project_code, key_slug, name, description, visibility,
                   definition_authority, source_code, source_revision, source_digest,
                   allowed_roles_json, enabled, active_config_version_id, created_at, updated_at
            FROM runtime_agent
            WHERE id = #{lookup} OR key_slug = #{lookup}
            ORDER BY CASE WHEN id = #{lookup} THEN 0 ELSE 1 END
            LIMIT 1
            """)
    RuntimeAgentEntity selectByIdOrKeySlug(@Param("lookup") String lookup);

    /** A concurrent first registration locks the winning identity; a colliding Studio identity stays untouched. */
    @org.apache.ibatis.annotations.Insert(databaseId = "dm", value = """
            INSERT /*+ IGNORE_ROW_ON_DUPKEY_INDEX(runtime_agent) */ INTO runtime_agent(id, project_id, project_code, key_slug, name, visibility, enabled,
                                      definition_authority, source_code, created_at, updated_at)
            VALUES(#{id}, #{projectId}, #{projectCode}, #{keySlug}, #{name}, 'PROJECT', 1,
                   'SDK', #{sourceCode}, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
            """)
    @org.apache.ibatis.annotations.Insert("""
            INSERT INTO runtime_agent(id, project_id, project_code, key_slug, name, visibility, enabled,
                                      definition_authority, source_code, created_at, updated_at)
            VALUES(#{id}, #{projectId}, #{projectCode}, #{keySlug}, #{name}, 'PROJECT', 1,
                   'SDK', #{sourceCode}, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
            ON DUPLICATE KEY UPDATE id = runtime_agent.id
            """)
    void reserveSdkIdentity(RuntimeAgentEntity agent);

    @Select("SELECT * FROM runtime_agent WHERE key_slug = #{slug} FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    RuntimeAgentEntity lockByKeySlug(@Param("slug") String slug);

    /** Serialize draft creation and publication on the owning Agent, before reading its configs. */
    @Select("SELECT id FROM runtime_agent WHERE id = #{agentId} FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String lockById(@Param("agentId") String agentId);
}

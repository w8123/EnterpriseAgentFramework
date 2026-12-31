package com.enterprise.ai.control.platform;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.util.List;

@Mapper
public interface PlatformPageActionEventMapper extends BaseMapper<PlatformPageActionEventEntity> {
    // Only terminal browser receipts. Never expose arguments, results, session or employee identifiers.
    @Select("""
            SELECT target_page_key, action_key, action_contract_hash, effect_approval_id,
                   effect_approval_revision, status, completed_at
              FROM (
                SELECT e.target_page_key, e.action_key, e.action_contract_hash, e.effect_approval_id,
                       e.effect_approval_revision, e.status, e.completed_at,
                       ROW_NUMBER() OVER (PARTITION BY e.target_page_key, e.action_key
                                          ORDER BY e.completed_at DESC, e.id DESC) AS rn
                FROM control_embed_session s JOIN control_page_action_event e
                  ON e.session_id = s.session_id AND e.tenant_id = s.tenant_id AND e.app_id = s.app_id
                 AND e.agent_id = s.agent_id
                WHERE s.project_code = #{projectCode} AND e.command_type = 'PAGE_ACTION'
                  AND e.status IN ('SUCCESS','FAILED') AND e.completed_at IS NOT NULL
                  AND e.target_page_key IS NOT NULL AND e.action_contract_hash IS NOT NULL
              ) latest WHERE rn = 1
            """)
    List<PlatformPageActionEventEntity> latestReceipts(@Param("projectCode") String projectCode);

}

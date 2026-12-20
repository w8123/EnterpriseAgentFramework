package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

@Mapper
public interface RuntimeWorkflowConversationMapper extends BaseMapper<RuntimeWorkflowConversationEntity> {

    default RuntimeWorkflowConversationEntity findByKey(String scopeKey, String workflowId, String conversationId) {
        return selectOne(Wrappers.<RuntimeWorkflowConversationEntity>lambdaQuery()
                .eq(RuntimeWorkflowConversationEntity::getScopeKey, scopeKey)
                .eq(RuntimeWorkflowConversationEntity::getWorkflowId, workflowId)
                .eq(RuntimeWorkflowConversationEntity::getConversationId, conversationId)
                .last("LIMIT 1"));
    }

    @Delete("DELETE FROM runtime_workflow_conversation WHERE expires_at <= #{now}")
    int deleteExpired(@Param("now") LocalDateTime now);
}

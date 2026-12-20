package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("runtime_workflow_conversation")
public class RuntimeWorkflowConversationEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String scopeKey;

    private String workflowId;

    private String conversationId;

    private String variablesJson;

    private String messagesJson;

    private Integer turnCount;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    private LocalDateTime expiresAt;
}

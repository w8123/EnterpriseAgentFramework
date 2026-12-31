package com.enterprise.ai.control.runtime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("control_workflow_api_access")
public class ControlWorkflowApiAccessEntity {

    @TableId(type = IdType.INPUT)
    private String workflowId;

    private Long projectId;

    private String projectCode;

    private Boolean enabled;

    private Long createdByUserId;

    private Long updatedByUserId;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}

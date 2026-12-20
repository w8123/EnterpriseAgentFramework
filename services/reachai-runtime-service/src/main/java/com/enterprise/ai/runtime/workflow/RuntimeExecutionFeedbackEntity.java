package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("runtime_execution_feedback")
public class RuntimeExecutionFeedbackEntity {

    @TableId(value = "feedback_id", type = IdType.INPUT)
    private String feedbackId;

    @TableField("execution_id")
    private String executionId;

    @TableField("trace_id")
    private String traceId;

    @TableField("project_code")
    private String projectCode;

    @TableField("workflow_id")
    private String workflowId;

    @TableField("feedback_key")
    private String feedbackKey;

    @TableField("score")
    private Double score;

    @TableField("value_text")
    private String valueText;

    @TableField("comment")
    private String comment;

    @TableField("correction_json")
    private String correctionJson;

    @TableField("source")
    private String source;

    @TableField("actor_id")
    private String actorId;

    @TableField("created_at")
    private LocalDateTime createdAt;
}

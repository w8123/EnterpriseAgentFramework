package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("runtime_project_workflow_execution")
public class RuntimeProjectWorkflowExecutionEntity {

    @TableId(value = "execution_id", type = IdType.INPUT)
    private String executionId;

    @TableField("trace_id")
    private String traceId;

    @TableField("project_id")
    private Long projectId;

    @TableField("project_code")
    private String projectCode;

    @TableField("workflow_id")
    private String workflowId;

    @TableField("workflow_code")
    private String workflowCode;

    @TableField("version_id")
    private Long versionId;

    @TableField("status")
    private String status;

    @TableField("success")
    private Boolean success;

    @TableField("waiting")
    private Boolean waiting;

    @TableField("code")
    private String code;

    @TableField("answer")
    private String answer;

    @TableField("structured_output_json")
    private String structuredOutputJson;

    @TableField("node_id")
    private String nodeId;

    @TableField("node_type")
    private String nodeType;

    @TableField("interaction_id")
    private String interactionId;

    @TableField("ui_request_json")
    private String uiRequestJson;

    @TableField("error_message")
    private String errorMessage;

    @TableField("idempotency_key")
    private String idempotencyKey;

    @TableField("request_fingerprint")
    private String requestFingerprint;

    @TableField("business_key")
    private String businessKey;

    @TableField("otel_trace_json")
    private String otelTraceJson;

    @TableField("started_at")
    private LocalDateTime startedAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}

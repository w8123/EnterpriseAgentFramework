package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("runtime_workflow_checkpoint")
public class RuntimeWorkflowCheckpointEntity {

    @TableId(value = "checkpoint_id", type = IdType.INPUT)
    private String checkpointId;

    @TableField("execution_id")
    private String executionId;

    @TableField("parent_checkpoint_id")
    private String parentCheckpointId;

    @TableField("project_code")
    private String projectCode;

    @TableField("workflow_id")
    private String workflowId;

    @TableField("version_id")
    private Long versionId;

    @TableField("step_index")
    private Integer stepIndex;

    @TableField("phase")
    private String phase;

    @TableField("node_id")
    private String nodeId;

    @TableField("node_type")
    private String nodeType;

    @TableField("next_node_id")
    private String nextNodeId;

    @TableField("status")
    private String status;

    @TableField("checkpoint_schema_version")
    private Integer checkpointSchemaVersion;

    @TableField("execution_engine_version")
    private String executionEngineVersion;

    @TableField("checkpoint_digest")
    private String checkpointDigest;

    @TableField("checkpoint_size_bytes")
    private Integer checkpointSizeBytes;

    @TableField("state_json")
    private String stateJson;

    @TableField("node_output_json")
    private String nodeOutputJson;

    @TableField("side_effect_committed")
    private Boolean sideEffectCommitted;

    @TableField("created_at")
    private LocalDateTime createdAt;
}

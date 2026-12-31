package com.enterprise.ai.control.prompt;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("control_prompt_template")
public class ControlPromptTemplateEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("resource_mode")
    private String resourceMode;

    @TableField("project_id")
    private Long projectId;

    @TableField("project_code")
    private String projectCode;

    @TableField("prompt_key")
    private String promptKey;

    @TableField("name")
    private String name;

    @TableField("description")
    private String description;

    @TableField("latest_version")
    private Integer latestVersion;

    @TableField("labels_json")
    private String labelsJson;

    @TableField("status")
    private String status;

    @TableField("created_by")
    private String createdBy;

    @TableField("updated_by")
    private String updatedBy;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}

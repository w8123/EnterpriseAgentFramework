package com.enterprise.ai.control.prompt;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("control_prompt_version")
public class ControlPromptVersionEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("template_id")
    private Long templateId;

    @TableField("project_code")
    private String projectCode;

    @TableField("prompt_key")
    private String promptKey;

    @TableField("version_number")
    private Integer versionNumber;

    @TableField("system_template")
    private String systemTemplate;

    @TableField("user_template")
    private String userTemplate;

    @TableField("messages_template_json")
    private String messagesTemplateJson;

    @TableField("variables_schema_json")
    private String variablesSchemaJson;

    @TableField("model_alias")
    private String modelAlias;

    @TableField("model_options_json")
    private String modelOptionsJson;

    @TableField("output_schema_json")
    private String outputSchemaJson;

    @TableField("commit_message")
    private String commitMessage;

    @TableField("content_digest")
    private String contentDigest;

    @TableField("created_by")
    private String createdBy;

    @TableField("created_at")
    private LocalDateTime createdAt;
}

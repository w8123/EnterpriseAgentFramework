package com.enterprise.ai.control.resources;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("control_project_resource_grant")
public class ControlProjectResourceGrantEntity {

    @TableId(type = IdType.INPUT)
    private Long projectId;

    private String projectCode;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workspaceId;

    private String modelsJson;

    private String executorsJson;

    private String knowledgeJson;

    private String updatedBy;

    private LocalDateTime updatedAt;
}

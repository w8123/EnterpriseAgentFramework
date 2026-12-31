package com.enterprise.ai.control.store;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("control_project_entity_store")
class ControlProjectEntityStoreEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("project_id")
    private Long projectId;

    @TableField("project_code")
    private String projectCode;

    @TableField("namespace_path")
    private String namespacePath;

    @TableField("item_key")
    private String itemKey;

    @TableField("value_json")
    private String valueJson;

    @TableField("index_text")
    private String indexText;

    @TableField(value = "embedding_json", updateStrategy = FieldStrategy.ALWAYS)
    private String embeddingJson;

    @TableField(value = "embedding_model", updateStrategy = FieldStrategy.ALWAYS)
    private String embeddingModel;

    @TableField("content_digest")
    private String contentDigest;

    @TableField(value = "expires_at", updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime expiresAt;

    @TableField("updated_by")
    private String updatedBy;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}

package com.enterprise.ai.control.memory;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** An owner-defined group inside the personal layer or one project layer. */
@Data
@TableName("control_personal_memory_group")
public class PersonalMemoryGroupEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String revisionKey;
    private String tenantId;
    private String ownerId;
    private String ownerDomain;
    private String scopeKey;
    private String projectCode;
    /** Display snapshot of the project name; the code is the identity. */
    private String projectName;
    private String name;
    /** Initial suggestion for new entries only. Moving or renaming a group never changes stored usage. */
    private String kind;
    /** Stored separately from the editable name and suggested usage. */
    private String groupOrigin;
    private Integer sortOrder;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("runtime_agent")
public class RuntimeAgentEntity {

    @TableId(type = IdType.INPUT)
    private String id;

    private Long projectId;

    private String projectCode;

    private String keySlug;

    private String definitionAuthority;
    private String sourceCode;
    private Long sourceRevision;
    private String sourceDigest;

    void requireStudioWrite() {
        if ("SDK".equals(definitionAuthority)) {
            throw new RuntimeAgentConfigConflictException("该 Agent 由项目代码定义，请在源代码中修改");
        }
    }

    private String name;

    private String description;

    private String visibility;

    private Long activeConfigVersionId;

    private String allowedRolesJson;

    private Boolean enabled;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}

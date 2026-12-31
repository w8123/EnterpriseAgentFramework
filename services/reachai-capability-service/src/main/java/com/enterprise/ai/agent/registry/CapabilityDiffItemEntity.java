package com.enterprise.ai.agent.registry;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("capability_diff_item")
public class CapabilityDiffItemEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long snapshotId;

    private String syncId;

    private Long projectId;

    private String projectCode;

    private String qualifiedName;

    private String name;

    private String storageName;

    /** ADDED / CHANGED / UNCHANGED / DELETED。 */
    private String changeType;

    private Long existingToolId;

    /** 字段级差异 JSON，便于前端评审展示。 */
    private String fieldDiffJson;

    /** 被 Agent / Tool / ACL / MCP / A2A 等引用的影响分析 JSON。 */
    private String impactJson;

    private String candidateHash;

    private String intakeMode;

    /**
     * 评审前的扫描目录、调用投影和方法源资产状态，供漂移检查和回滚使用。
     */
    private String beforeStateJson;

    /** 评审状态，包括自动接纳、诊断、取代、未变化和回滚。 */
    private String reviewStatus;

    private String reviewNote;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}

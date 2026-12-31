package com.enterprise.ai.agent.registry;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("capability_snapshot")
public class CapabilitySnapshotEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long projectId;

    private String projectCode;

    private String syncId;

    private String source;

    /** Null is the single-service partition. */
    private String serviceCode;

    private String intakeMode;

    private String contentHash;

    private Integer reportCount;

    private LocalDateTime lastSeenAt;

    /** PENDING / PARTIAL / APPLIED / IGNORED / RESOLVED / DIAGNOSTIC。 */
    private String status;

    /** 规范化并剔除样例的 SDK 清单。 */
    private String payloadJson;

    private Integer received;

    private Integer added;

    private Integer changed;

    private Integer unchanged;

    private Integer deleted;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}

package com.enterprise.ai.control.aicoding.onboarding;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Control-owned lightweight onboarding checkpoint per business project.
 *
 * <p>Persists the stage progression (service connection -> module selection -> automated module
 * retrofit -> confirmation & open), active AI tool heartbeat timestamp for disconnection detection,
 * and a compact structured JSON snapshot (discovered modules, dual-end selection, work queue,
 * bounded history logs, and sensitive interface decisions) without storing secrets or raw source code.</p>
 */
@Data
@TableName("control_project_onboarding_checkpoint")
public class ProjectOnboardingCheckpointEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long projectId;
    private String projectCode;
    private String stage;
    private String toolKind;
    private String toolLabel;
    private Long connectionId;
    private LocalDateTime lastHeartbeatAt;
    private String checkpointJson;
    private Integer revision;
    private String openedBy;
    private LocalDateTime openedAt;
    private String createdBy;
    private String updatedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

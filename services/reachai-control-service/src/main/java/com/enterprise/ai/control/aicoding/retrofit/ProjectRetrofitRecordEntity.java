package com.enterprise.ai.control.aicoding.retrofit;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Durable project AI transformation ledger entry reported by a developer's connected AI tool.
 *
 * <p>Records the reported goal, architectural plan, explicitly excluded boundaries, code/test
 * evidence, and declared capabilities. Live platform acceptance and MCP publication states are
 * never trusted from this row; they are verified dynamically against owning services.</p>
 */
@Data
@TableName("control_project_retrofit_record")
public class ProjectRetrofitRecordEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String recordCode;
    private Long projectId;
    private String projectCode;
    private String title;
    private String objective;
    private String stage;
    private String mode;
    private String planSummary;
    private String detailJson;
    private String toolKind;
    private String toolLabel;
    private Long connectionId;
    private String clientRecordKey;
    private String clientKeyHash;
    private Integer revision;
    private String reviewerNote;
    private String reviewerUpdatedBy;
    private LocalDateTime reviewerUpdatedAt;
    private Boolean archived;
    private String archivedBy;
    private LocalDateTime archivedAt;
    private String createdBy;
    private String updatedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

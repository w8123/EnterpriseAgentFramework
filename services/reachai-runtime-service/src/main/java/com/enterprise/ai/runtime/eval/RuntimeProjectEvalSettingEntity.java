package com.enterprise.ai.runtime.eval;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** Per-project policy for automatic read-only review drafts. */
@Data
@TableName("runtime_project_eval_setting")
public class RuntimeProjectEvalSettingEntity {
    @TableId(type = IdType.INPUT)
    private String projectCode;
    /** Opt in to review drafts for repeated single-step reads. */
    private Boolean autoDraftReadonlyFlows;
    private String updatedBy;
    private LocalDateTime updatedAt;
}

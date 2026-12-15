-- ============================================================================
-- Upgrade: P1 Developer Platform (Step Checkpoints, Execution Feedback, Prompt Registry)
-- Target: Existing ReachAI MySQL 8.0+ databases (idempotent CREATE TABLE IF NOT EXISTS)
-- Owning services:
--   - reachai-runtime-service: runtime_workflow_checkpoint, runtime_execution_feedback
--   - reachai-control-service: control_prompt_template, control_prompt_version
-- Impact: Pure additive tables; does not alter existing tables or business data.
-- Execution order: Apply before upgrading reachai-runtime-service and reachai-control-service.
-- ============================================================================

CREATE TABLE IF NOT EXISTS `runtime_workflow_checkpoint` (
  `checkpoint_id` VARCHAR(96) NOT NULL COMMENT '步级检查点唯一标识',
  `execution_id` VARCHAR(96) NOT NULL COMMENT '所属工作流执行 ID',
  `parent_checkpoint_id` VARCHAR(96) DEFAULT NULL COMMENT '父检查点 ID（用于 Time-Travel 分叉血缘）',
  `project_code` VARCHAR(96) NOT NULL COMMENT '所属项目编码',
  `workflow_id` VARCHAR(128) NOT NULL COMMENT '所属工作流 ID',
  `version_id` BIGINT DEFAULT NULL COMMENT '工作流发布版本 ID',
  `step_index` INT NOT NULL DEFAULT 0 COMMENT '超级步序号',
  `phase` VARCHAR(32) NOT NULL COMMENT '检查点阶段：BEFORE / AFTER / PATCH / BREAKPOINT',
  `node_id` VARCHAR(128) DEFAULT NULL COMMENT '当前节点 ID',
  `node_type` VARCHAR(64) DEFAULT NULL COMMENT '当前节点类型',
  `next_node_id` VARCHAR(128) DEFAULT NULL COMMENT '下一待执行节点 ID',
  `status` VARCHAR(32) NOT NULL DEFAULT 'RECORDED' COMMENT '检查点状态',
  `checkpoint_schema_version` INT NOT NULL DEFAULT 1 COMMENT '检查点载荷结构版本',
  `execution_engine_version` VARCHAR(64) DEFAULT NULL COMMENT '执行内核版本标识',
  `checkpoint_digest` VARCHAR(64) DEFAULT NULL COMMENT '状态快照 SHA-256 摘要',
  `checkpoint_size_bytes` INT DEFAULT NULL COMMENT '状态快照字节数',
  `state_json` LONGTEXT DEFAULT NULL COMMENT '执行上下文状态快照 JSON',
  `node_output_json` LONGTEXT DEFAULT NULL COMMENT '当前节点输出快照 JSON',
  `side_effect_committed` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '该步是否已提交外部副作用（防止默认重放）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`checkpoint_id`),
  KEY `idx_rwc_exec_step` (`execution_id`, `step_index`),
  KEY `idx_rwc_proj_exec` (`project_code`, `execution_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Runtime 工作流步级检查点（断点、崩溃续跑与时间旅行）';

CREATE TABLE IF NOT EXISTS `runtime_execution_feedback` (
  `feedback_id` VARCHAR(96) NOT NULL COMMENT '运行反馈唯一标识',
  `execution_id` VARCHAR(96) NOT NULL COMMENT '关联工作流执行 ID',
  `trace_id` VARCHAR(128) DEFAULT NULL COMMENT '关联 Trace ID',
  `project_code` VARCHAR(96) NOT NULL COMMENT '所属项目编码',
  `workflow_id` VARCHAR(128) DEFAULT NULL COMMENT '关联工作流 ID',
  `feedback_key` VARCHAR(64) NOT NULL COMMENT '反馈指标键（如 user_rating / ci_eval）',
  `score` DOUBLE DEFAULT NULL COMMENT '数值评分',
  `value_text` VARCHAR(256) DEFAULT NULL COMMENT '离散结论值（如 PASS / FAIL / thumbs_up）',
  `comment` VARCHAR(2000) DEFAULT NULL COMMENT '备注说明',
  `correction_json` MEDIUMTEXT DEFAULT NULL COMMENT '可选期望纠偏载荷 JSON',
  `source` VARCHAR(32) NOT NULL DEFAULT 'SDK' COMMENT '来源：SDK / CI_EVAL / USER / CONSOLE',
  `actor_id` VARCHAR(128) DEFAULT NULL COMMENT '提交人标识',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`feedback_id`),
  KEY `idx_ref_exec_created` (`execution_id`, `created_at`),
  KEY `idx_ref_proj_key` (`project_code`, `feedback_key`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Runtime 执行级反馈与 CI 评测打分记录表';

CREATE TABLE IF NOT EXISTS `control_prompt_template` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `project_id` BIGINT NOT NULL COMMENT '所属项目 ID',
  `project_code` VARCHAR(96) NOT NULL COMMENT '所属项目编码',
  `prompt_key` VARCHAR(96) NOT NULL COMMENT '项目内唯一提示词标识',
  `name` VARCHAR(128) NOT NULL COMMENT '提示词展示名称',
  `description` VARCHAR(512) DEFAULT NULL COMMENT '用途说明',
  `latest_version` INT NOT NULL DEFAULT 0 COMMENT '最新不可变版本号',
  `labels_json` TEXT DEFAULT NULL COMMENT '环境标签指针 JSON（如 production / staging / canary）',
  `status` VARCHAR(32) NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE / ARCHIVED',
  `created_by` VARCHAR(128) DEFAULT NULL,
  `updated_by` VARCHAR(128) DEFAULT NULL,
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cpt_proj_key` (`project_code`, `prompt_key`),
  KEY `idx_cpt_proj_status` (`project_id`, `status`, `updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Control 独立版本化提示词模板目录表';

CREATE TABLE IF NOT EXISTS `control_prompt_version` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `template_id` BIGINT NOT NULL COMMENT '关联提示词模板 ID',
  `project_code` VARCHAR(96) NOT NULL COMMENT '所属项目编码',
  `prompt_key` VARCHAR(96) NOT NULL COMMENT '提示词标识',
  `version_number` INT NOT NULL COMMENT '不可变递增版本号',
  `system_template` MEDIUMTEXT DEFAULT NULL COMMENT 'System 提示词模板',
  `user_template` MEDIUMTEXT DEFAULT NULL COMMENT 'User 提示词模板',
  `messages_template_json` MEDIUMTEXT DEFAULT NULL COMMENT '多轮消息模板 JSON',
  `variables_schema_json` TEXT DEFAULT NULL COMMENT '变量 JSON Schema 校验契约',
  `model_alias` VARCHAR(64) DEFAULT NULL COMMENT '建议绑定的项目模型别名',
  `model_options_json` TEXT DEFAULT NULL COMMENT '推荐模型推理参数 JSON',
  `output_schema_json` TEXT DEFAULT NULL COMMENT '推荐结构化输出 JSON Schema',
  `commit_message` VARCHAR(256) DEFAULT NULL COMMENT '版本变更说明',
  `content_digest` CHAR(64) NOT NULL COMMENT '模板内容 SHA-256 摘要',
  `created_by` VARCHAR(128) DEFAULT NULL,
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cpv_tpl_ver` (`template_id`, `version_number`),
  UNIQUE KEY `uk_cpv_proj_key_ver` (`project_code`, `prompt_key`, `version_number`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Control 不可变提示词版本快照表';

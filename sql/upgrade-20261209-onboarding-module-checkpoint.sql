-- 2026-12-09 项目接入全闭环轻量检查点与页面提交确认策略升级脚本（已有库适用，幂等，MySQL 8.0+）。
-- 1. Control 新建 control_project_onboarding_checkpoint：按项目保存从连接服务、选择模块、自动接入到确认开放的
--    进度检查点、活跃连接心跳时间与少量结构化上下文（不含明文密钥、业务源码全文或完整闲聊记录），支持双端选择同步与断连续接。
-- 2. Control 表 control_page_action 幂等新增可空列 submit_policy（PAGE_CONFIRM / AUTO / DRAFT_APPROVAL），记录页面提交类操作的确认策略。
-- 执行顺序：先执行本脚本，再升级 reachai-control-service。

CREATE TABLE IF NOT EXISTS `control_project_onboarding_checkpoint` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `project_id` BIGINT NOT NULL COMMENT '所属项目 ID',
  `project_code` VARCHAR(128) NOT NULL COMMENT '所属项目编码快照',
  `stage` VARCHAR(48) NOT NULL DEFAULT 'NOT_STARTED' COMMENT 'NOT_STARTED / CONNECTING / SELECTING_MODULES / RETROFITTING / AWAITING_RISK_CONFIRM / READY_TO_OPEN / OPENED',
  `tool_kind` VARCHAR(64) DEFAULT NULL COMMENT '服务端提取的 AI 工具类型 (WORKBUDDY/CODEX/CLAUDE_CODE/...)',
  `tool_label` VARCHAR(128) DEFAULT NULL COMMENT '服务端提取的平台 AI 连接名称',
  `connection_id` BIGINT DEFAULT NULL COMMENT '最近活跃的平台 AI 连接 ID',
  `last_heartbeat_at` DATETIME DEFAULT NULL COMMENT 'AI 工具最近一次汇报或心跳时间（用于断连检测）',
  `checkpoint_json` MEDIUMTEXT NOT NULL COMMENT '轻量结构化检查点与进度队列 JSON (reachai.onboarding-checkpoint.v1)',
  `revision` INT NOT NULL DEFAULT 1 COMMENT '乐观并发修订号',
  `opened_by` VARCHAR(128) DEFAULT NULL COMMENT '确认开放操作人',
  `opened_at` DATETIME DEFAULT NULL COMMENT '确认开放时间',
  `created_by` VARCHAR(128) NOT NULL,
  `updated_by` VARCHAR(128) NOT NULL,
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cpoc_project_id` (`project_id`),
  UNIQUE KEY `uk_cpoc_project_code` (`project_code`),
  KEY `idx_cpoc_stage_updated` (`stage`, `updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目接入全闭环轻量检查点与双端进度同步表';

SET @page_action_tbl := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_page_action'
);

SET @page_action_policy_col := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_page_action' AND COLUMN_NAME = 'submit_policy'
);

SET @sql := IF(@page_action_tbl > 0 AND @page_action_policy_col = 0,
  "ALTER TABLE `control_page_action` ADD COLUMN `submit_policy` VARCHAR(32) DEFAULT NULL COMMENT '页面提交类动作确认方式: PAGE_CONFIRM / AUTO / DRAFT_APPROVAL' AFTER `confirm_required`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

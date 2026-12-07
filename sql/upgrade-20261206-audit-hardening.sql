-- 2026-12-06 系统性安全与性能加固升级脚本（已有库适用，幂等，MySQL 8.0+）。
-- 1. Control 表 control_activity_insight 新增 tenant_id 列并将唯一索引/状态索引扩展至租户维度，防止多租户业务系统跨租户串流快捷操作。
-- 2. Runtime 表 runtime_trace_span 新增复合索引 idx_runtime_trace_span_agent_cap，加速已学流程发现扫描。
-- 3. Runtime 表 runtime_http_egress_host 新增 port 与 project_code 列并将唯一索引扩展至 (host, port, project_code)，支持内网白名单按端口与项目隔离。
-- 4. Control 新增 control_employee_business_token 加密员工业务令牌表，支持多实例 Control 共享与重启保留。
-- 执行顺序：先执行本脚本，再升级 reachai-control-service、reachai-runtime-service 与 reachai-capability-service。
-- 历史 control_activity_insight.tenant_id 默认回填 ''；历史 runtime_http_egress_host 默认 port=0, project_code=''（兼容原有全局主机规则）。

SET @insight_tbl_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_activity_insight'
);

SET @col_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_activity_insight' AND COLUMN_NAME = 'tenant_id'
);
SET @sql := IF(@insight_tbl_exists > 0 AND @col_exists = 0,
  "ALTER TABLE `control_activity_insight` ADD COLUMN `tenant_id` VARCHAR(96) NOT NULL DEFAULT '' COMMENT '租户隔离（空字符串表示默认/单租户）' AFTER `project_code`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @uk_has_tenant := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_activity_insight'
    AND INDEX_NAME = 'uk_activity_insight_fingerprint' AND COLUMN_NAME = 'tenant_id'
);
SET @uk_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_activity_insight'
    AND INDEX_NAME = 'uk_activity_insight_fingerprint'
);
SET @sql := IF(@insight_tbl_exists > 0 AND @uk_exists > 0 AND @uk_has_tenant = 0,
  'ALTER TABLE `control_activity_insight` DROP INDEX `uk_activity_insight_fingerprint`, ADD UNIQUE KEY `uk_activity_insight_fingerprint` (`project_code`, `tenant_id`, `kind`, `fingerprint`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @idx_has_tenant := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_activity_insight'
    AND INDEX_NAME = 'idx_activity_insight_status' AND COLUMN_NAME = 'tenant_id'
);
SET @idx_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_activity_insight'
    AND INDEX_NAME = 'idx_activity_insight_status'
);
SET @sql := IF(@insight_tbl_exists > 0 AND @idx_exists > 0 AND @idx_has_tenant = 0,
  'ALTER TABLE `control_activity_insight` DROP INDEX `idx_activity_insight_status`, ADD KEY `idx_activity_insight_status` (`project_code`, `tenant_id`, `status`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @trace_tbl_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_trace_span'
);
SET @trace_idx_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_trace_span'
    AND INDEX_NAME = 'idx_runtime_trace_span_agent_cap'
);
SET @sql := IF(@trace_tbl_exists > 0 AND @trace_idx_exists = 0,
  'ALTER TABLE `runtime_trace_span` ADD KEY `idx_runtime_trace_span_agent_cap` (`agent_id`, `span_type`, `status`, `started_at`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @egress_tbl_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_http_egress_host'
);

SET @egress_port_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_http_egress_host' AND COLUMN_NAME = 'port'
);
SET @sql := IF(@egress_tbl_exists > 0 AND @egress_port_exists = 0,
  "ALTER TABLE `runtime_http_egress_host` ADD COLUMN `port` INT NOT NULL DEFAULT 0 COMMENT '0 表示不限端口；1-65535 限定端口' AFTER `host`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @egress_proj_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_http_egress_host' AND COLUMN_NAME = 'project_code'
);
SET @sql := IF(@egress_tbl_exists > 0 AND @egress_proj_exists = 0,
  "ALTER TABLE `runtime_http_egress_host` ADD COLUMN `project_code` VARCHAR(64) NOT NULL DEFAULT '' COMMENT '空表示全局；非空仅限该业务系统' AFTER `port`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @egress_uk_has_scope := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_http_egress_host'
    AND INDEX_NAME = 'uk_http_egress_host' AND COLUMN_NAME = 'project_code'
);
SET @egress_uk_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_http_egress_host'
    AND INDEX_NAME = 'uk_http_egress_host'
);
SET @sql := IF(@egress_tbl_exists > 0 AND @egress_uk_exists > 0 AND @egress_uk_has_scope = 0,
  'ALTER TABLE `runtime_http_egress_host` DROP INDEX `uk_http_egress_host`, ADD UNIQUE KEY `uk_http_egress_host` (`host`, `port`, `project_code`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS `control_employee_business_token` (
    `token_key`        VARCHAR(64)  NOT NULL COMMENT 'SHA-256(tenant|project|externalUserId)',
    `tenant_id`        VARCHAR(96)  NOT NULL DEFAULT 'default',
    `project_code`     VARCHAR(64)  NOT NULL,
    `external_user_id` VARCHAR(128) NOT NULL,
    `provider_code`    VARCHAR(64)  NOT NULL,
    `token_ciphertext` TEXT         NOT NULL COMMENT 'AES-GCM 加密的员工业务令牌（AAD 绑定租户/项目/用户/认证源）',
    `expires_at`       DATETIME     NOT NULL,
    `updated_at`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`token_key`),
    KEY `idx_employee_biz_token_user` (`tenant_id`, `external_user_id`),
    KEY `idx_employee_biz_token_expires` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='员工登录业务系统后托管的加密业务令牌（支持多实例 Control 共享与重启保留）';

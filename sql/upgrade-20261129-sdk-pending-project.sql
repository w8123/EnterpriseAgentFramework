-- 先备份目标库。Capability 服务升级前，给项目和一次性接入令牌补充首次注册状态字段。
-- 有项目凭据的历史 SDK 项目标记为已注册。已有接入令牌保留原有效期与消费状态。
-- MySQL DDL 可能隐式提交。脚本可重复执行，执行后回读列结构和状态。

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'capability_scan_project' AND column_name = 'sdk_registration_status'), 'SELECT 1', 'ALTER TABLE `capability_scan_project` ADD COLUMN `sdk_registration_status` VARCHAR(16) DEFAULT NULL COMMENT ''PENDING / REGISTERED，非 SDK 或未确认的历史项目为空'' AFTER `project_kind`');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'capability_scan_project' AND column_name = 'sdk_language'), 'SELECT 1', 'ALTER TABLE `capability_scan_project` ADD COLUMN `sdk_language` VARCHAR(16) DEFAULT NULL COMMENT ''待接入时选择的 SDK 技术栈'' AFTER `sdk_registration_status`');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'capability_registry_enrollment_token' AND column_name = 'project_id'), 'SELECT 1', 'ALTER TABLE `capability_registry_enrollment_token` ADD COLUMN `project_id` BIGINT DEFAULT NULL COMMENT ''绑定的待接入项目 ID，历史令牌为空'' AFTER `id`');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'capability_registry_enrollment_token' AND column_name = 'revoked_at'), 'SELECT 1', 'ALTER TABLE `capability_registry_enrollment_token` ADD COLUMN `revoked_at` DATETIME DEFAULT NULL AFTER `consumed_at`');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

UPDATE `capability_scan_project` project
SET project.`sdk_registration_status` = 'REGISTERED'
WHERE project.`sdk_registration_status` IS NULL
  AND project.`project_kind` IN ('REGISTERED', 'HYBRID')
  AND EXISTS (SELECT 1 FROM `capability_registry_project_credential` credential WHERE credential.`project_id` = project.`id`);

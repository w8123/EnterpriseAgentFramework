-- Stop automation workers and back up the database before upgrading. MySQL 8.

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation' AND column_name = 'draft_version_id'),
    'SELECT 1', 'ALTER TABLE `runtime_automation` ADD COLUMN `draft_version_id` BIGINT DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation' AND column_name = 'draft_name'),
    'SELECT 1', 'ALTER TABLE `runtime_automation` ADD COLUMN `draft_name` VARCHAR(128) DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation' AND column_name = 'draft_description'),
    'SELECT 1', 'ALTER TABLE `runtime_automation` ADD COLUMN `draft_description` VARCHAR(1000) DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation_version' AND column_name = 'run_as_user_id'),
    'SELECT 1', 'ALTER TABLE `runtime_automation_version` ADD COLUMN `run_as_user_id` VARCHAR(128) DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation_version' AND column_name = 'require_employee'),
    'SELECT 1', 'ALTER TABLE `runtime_automation_version` ADD COLUMN `require_employee` TINYINT(1) DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation_occurrence' AND column_name = 'replay_safe'),
    'SELECT 1', 'ALTER TABLE `runtime_automation_occurrence` ADD COLUMN `replay_safe` TINYINT(1) DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation_occurrence' AND column_name = 'reviewed_by'),
    'SELECT 1', 'ALTER TABLE `runtime_automation_occurrence` ADD COLUMN `reviewed_by` VARCHAR(128) DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation_occurrence' AND column_name = 'review_note'),
    'SELECT 1', 'ALTER TABLE `runtime_automation_occurrence` ADD COLUMN `review_note` VARCHAR(500) DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation_attempt' AND column_name = 'identity_mode'),
    'SELECT 1', 'ALTER TABLE `runtime_automation_attempt` ADD COLUMN `identity_mode` VARCHAR(32) DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation_attempt' AND column_name = 'identity_reason'),
    'SELECT 1', 'ALTER TABLE `runtime_automation_attempt` ADD COLUMN `identity_reason` VARCHAR(96) DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation_occurrence' AND index_name = 'idx_automation_latest'),
    'SELECT 1', 'ALTER TABLE runtime_automation_occurrence ADD INDEX idx_automation_latest (automation_id, id)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS (SELECT 1 FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'runtime_automation_occurrence' AND index_name = 'idx_automation_backlog'),
    'SELECT 1', 'ALTER TABLE runtime_automation_occurrence ADD INDEX idx_automation_backlog (automation_id, status)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- Legacy retries have no dispatch proof. Keep their original errors and attempts for investigation.
UPDATE runtime_automation_occurrence
SET status='REVIEW', completed_at=UTC_TIMESTAMP(6), updated_at=UTC_TIMESTAMP(6)
WHERE status='RETRY' AND replay_safe IS NULL;

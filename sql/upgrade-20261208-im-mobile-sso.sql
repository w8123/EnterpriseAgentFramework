-- 2026-12-08 企业微信 / 飞书移动端网页免登与用户绑定升级脚本（已有库适用，幂等，MySQL 8.0+）。
-- 1. Control 表 control_platform_user 新增可空列 wecom_user_id、feishu_user_id（utf8mb4_bin 区分大小写）及唯一索引。
-- 2. Control 表 control_business_user 新增可空列 wecom_user_id、feishu_user_id（utf8mb4_bin 区分大小写）及唯一索引。
-- 3. 企微与飞书自建应用配置复用既有 control_platform_auth_provider 表（provider_type = 'IM_OAUTH'），无需新建配置表。
-- 执行顺序：先执行本脚本，再升级 reachai-control-service。存量用户默认为空（未绑定），不影响既有密码与业务系统登录。

SET @plat_user_tbl := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_platform_user'
);

SET @plat_wecom_col := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_platform_user' AND COLUMN_NAME = 'wecom_user_id'
);
SET @sql := IF(@plat_user_tbl > 0 AND @plat_wecom_col = 0,
  "ALTER TABLE `control_platform_user` ADD COLUMN `wecom_user_id` VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '绑定的企业微信成员 UserID（可空）' AFTER `mobile`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @plat_feishu_col := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_platform_user' AND COLUMN_NAME = 'feishu_user_id'
);
SET @sql := IF(@plat_user_tbl > 0 AND @plat_feishu_col = 0,
  "ALTER TABLE `control_platform_user` ADD COLUMN `feishu_user_id` VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '绑定的飞书用户 ID / OpenID（可空）' AFTER `wecom_user_id`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @plat_wecom_uk := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_platform_user' AND INDEX_NAME = 'uk_platform_user_wecom'
);
SET @sql := IF(@plat_user_tbl > 0 AND @plat_wecom_uk = 0,
  'ALTER TABLE `control_platform_user` ADD UNIQUE KEY `uk_platform_user_wecom` (`wecom_user_id`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @plat_feishu_uk := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_platform_user' AND INDEX_NAME = 'uk_platform_user_feishu'
);
SET @sql := IF(@plat_user_tbl > 0 AND @plat_feishu_uk = 0,
  'ALTER TABLE `control_platform_user` ADD UNIQUE KEY `uk_platform_user_feishu` (`feishu_user_id`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @biz_user_tbl := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_business_user'
);

SET @biz_wecom_col := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_business_user' AND COLUMN_NAME = 'wecom_user_id'
);
SET @sql := IF(@biz_user_tbl > 0 AND @biz_wecom_col = 0,
  "ALTER TABLE `control_business_user` ADD COLUMN `wecom_user_id` VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '绑定的企业微信成员 UserID（可空）' AFTER `mobile`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @biz_feishu_col := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_business_user' AND COLUMN_NAME = 'feishu_user_id'
);
SET @sql := IF(@biz_user_tbl > 0 AND @biz_feishu_col = 0,
  "ALTER TABLE `control_business_user` ADD COLUMN `feishu_user_id` VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '绑定的飞书用户 ID / OpenID（可空）' AFTER `wecom_user_id`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @biz_wecom_uk := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_business_user' AND INDEX_NAME = 'uk_business_user_wecom'
);
SET @sql := IF(@biz_user_tbl > 0 AND @biz_wecom_uk = 0,
  'ALTER TABLE `control_business_user` ADD UNIQUE KEY `uk_business_user_wecom` (`wecom_user_id`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @biz_feishu_uk := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'control_business_user' AND INDEX_NAME = 'uk_business_user_feishu'
);
SET @sql := IF(@biz_user_tbl > 0 AND @biz_feishu_uk = 0,
  'ALTER TABLE `control_business_user` ADD UNIQUE KEY `uk_business_user_feishu` (`feishu_user_id`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

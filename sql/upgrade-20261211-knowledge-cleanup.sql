-- 知识库与业务索引历史包袱退场：移除回答模型绑定、文件级授权表及业务索引附件表和冗余列（MySQL 5.7 / 8.0，可重复执行）。
-- 前置条件：先部署本次移除回答模型、FILE_GRANTS 与业务索引附件逻辑的 Knowledge、Control、Runtime 与前端；
-- 执行前确认当前连接为目标库 reach_ai，并先完成备份。
-- 数据影响：
--   1. 永久删除 knowledge_user_file_permission 与 knowledge_business_index_attachment 两张已退场表。
--   2. 删除 knowledge_base 上的 llm_model_instance_id、access_mode、project_id、environment、tenant_id 列及旧索引，
--      将 project_code 统一为 VARCHAR(96)，rerank_enabled 默认值收敛为 0。
--   3. 删除 knowledge_file_info.raw_text 与冗余单列索引 idx_kb_id，删除 knowledge_document_import_job.extra_params_json 并统一 project_code 为 VARCHAR(96)，删除 knowledge_chunk 冗余单列索引 idx_kb_id。
--   4. 删除 knowledge_business_index 上的 project_id、environment、chunk_size、chunk_overlap、split_type、status 列，
--      删除 knowledge_business_index_record 上的 has_attachment、status 列。
--   5. 已有知识库、文件、分段、向量集合及业务索引主记录保留。
-- DDL 隐式提交，不能通过事务回滚。

SET NAMES utf8mb4;

DROP TABLE IF EXISTS `knowledge_user_file_permission`;
DROP TABLE IF EXISTS `knowledge_business_index_attachment`;

DELIMITER $$
DROP PROCEDURE IF EXISTS `reachai_drop_idx_if_present`$$
CREATE PROCEDURE `reachai_drop_idx_if_present`(IN p_table VARCHAR(64), IN p_index VARCHAR(64))
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND INDEX_NAME = p_index
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_table, '` DROP INDEX `', p_index, '`');
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$

DROP PROCEDURE IF EXISTS `reachai_drop_col_if_present`$$
CREATE PROCEDURE `reachai_drop_col_if_present`(IN p_table VARCHAR(64), IN p_column VARCHAR(64))
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND COLUMN_NAME = p_column
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_table, '` DROP COLUMN `', p_column, '`');
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$
DELIMITER ;

CALL `reachai_drop_idx_if_present`('knowledge_base', 'idx_kb_llm_instance');
CALL `reachai_drop_idx_if_present`('knowledge_base', 'idx_kb_project');
CALL `reachai_drop_col_if_present`('knowledge_base', 'llm_model_instance_id');
CALL `reachai_drop_col_if_present`('knowledge_base', 'access_mode');
CALL `reachai_drop_col_if_present`('knowledge_base', 'project_id');
CALL `reachai_drop_col_if_present`('knowledge_base', 'environment');
CALL `reachai_drop_col_if_present`('knowledge_base', 'tenant_id');

ALTER TABLE `knowledge_base`
    MODIFY COLUMN `project_code` VARCHAR(96) DEFAULT NULL COMMENT '所属项目编码',
    MODIFY COLUMN `rerank_enabled` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否开启重排';

CALL `reachai_drop_idx_if_present`('knowledge_file_info', 'idx_kb_id');
CALL `reachai_drop_col_if_present`('knowledge_file_info', 'raw_text');

CALL `reachai_drop_col_if_present`('knowledge_document_import_job', 'extra_params_json');
ALTER TABLE `knowledge_document_import_job`
    MODIFY COLUMN `project_code` VARCHAR(96) DEFAULT NULL COMMENT '知识库 project 授权快照';

CALL `reachai_drop_idx_if_present`('knowledge_chunk', 'idx_kb_id');

CALL `reachai_drop_idx_if_present`('knowledge_business_index', 'idx_biz_index_project');
CALL `reachai_drop_idx_if_present`('knowledge_business_index', 'idx_biz_agent_reference');
CALL `reachai_drop_col_if_present`('knowledge_business_index', 'project_id');
CALL `reachai_drop_col_if_present`('knowledge_business_index', 'environment');
CALL `reachai_drop_col_if_present`('knowledge_business_index', 'chunk_size');
CALL `reachai_drop_col_if_present`('knowledge_business_index', 'chunk_overlap');
CALL `reachai_drop_col_if_present`('knowledge_business_index', 'split_type');
CALL `reachai_drop_col_if_present`('knowledge_business_index', 'status');

ALTER TABLE `knowledge_business_index`
    ADD KEY `idx_biz_agent_reference` (`tenant_id`, `project_code`, `agent_reference_enabled`);

CALL `reachai_drop_col_if_present`('knowledge_business_index_record', 'has_attachment');
CALL `reachai_drop_col_if_present`('knowledge_business_index_record', 'status');

DROP PROCEDURE IF EXISTS `reachai_drop_idx_if_present`;
DROP PROCEDURE IF EXISTS `reachai_drop_col_if_present`;

-- 回读验证：两项均应为 0。
SELECT
    (SELECT COUNT(*)
     FROM information_schema.TABLES
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME IN ('knowledge_user_file_permission', 'knowledge_business_index_attachment')) AS remaining_retired_knowledge_tables,
    (SELECT COUNT(*)
     FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND (
           (TABLE_NAME = 'knowledge_base' AND COLUMN_NAME IN ('llm_model_instance_id', 'access_mode', 'project_id', 'environment', 'tenant_id'))
           OR (TABLE_NAME = 'knowledge_file_info' AND COLUMN_NAME = 'raw_text')
           OR (TABLE_NAME = 'knowledge_document_import_job' AND COLUMN_NAME = 'extra_params_json')
           OR (TABLE_NAME = 'knowledge_business_index' AND COLUMN_NAME IN ('project_id', 'environment', 'chunk_size', 'chunk_overlap', 'split_type', 'status'))
           OR (TABLE_NAME = 'knowledge_business_index_record' AND COLUMN_NAME IN ('has_attachment', 'status'))
       )) AS remaining_retired_knowledge_columns;

-- 业务能力历史包袱退场：移除接口关系图、独立 AI 语义文档表与敏感数据扫描字段（MySQL 5.7 / 8，可重复执行）。
-- 前置条件：先部署本次移除 /api/api-graph/**、语义文档生成与敏感数据扫描接口的 Capability、Control 与前端；
-- 执行前确认当前连接为目标库 reach_ai，并先完成备份。
-- 数据影响：
--   1. 永久删除 capability_api_graph_layout、capability_api_graph_edge、capability_api_graph_node 与 capability_semantic_doc 四张附属表。
--   2. 删除 capability_scan_project_tool.sensitive_data_json 列。
--   3. 正式业务方法资产、HTTP API 资产、业务分类（capability_scan_module / capability_catalog_group_member / capability_catalog_classification_state）及 Workflow 发布版本不受影响。
-- DDL 隐式提交，不能通过事务回滚。

SET NAMES utf8mb4;

DROP TABLE IF EXISTS `capability_api_graph_layout`;
DROP TABLE IF EXISTS `capability_api_graph_edge`;
DROP TABLE IF EXISTS `capability_api_graph_node`;
DROP TABLE IF EXISTS `capability_semantic_doc`;

SET @reachai_sensitive_col = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'capability_scan_project_tool'
      AND COLUMN_NAME = 'sensitive_data_json'
);
SET @reachai_drop_sensitive_sql = IF(
    @reachai_sensitive_col = 1,
    'ALTER TABLE `capability_scan_project_tool` DROP COLUMN `sensitive_data_json`',
    'SELECT ''sensitive_data_json already removed'''
);
PREPARE reachai_drop_sensitive_stmt FROM @reachai_drop_sensitive_sql;
EXECUTE reachai_drop_sensitive_stmt;
DEALLOCATE PREPARE reachai_drop_sensitive_stmt;

-- 回读：两项均应为 0。
SELECT
    (SELECT COUNT(*)
     FROM information_schema.TABLES
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME IN (
           'capability_api_graph_layout',
           'capability_api_graph_edge',
           'capability_api_graph_node',
           'capability_semantic_doc'
       )) AS remaining_legacy_capability_tables,
    (SELECT COUNT(*)
     FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME = 'capability_scan_project_tool'
       AND COLUMN_NAME = 'sensitive_data_json') AS remaining_sensitive_data_columns;

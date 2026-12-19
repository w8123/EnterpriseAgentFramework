-- 备份并停止 Agent 写入后，在目标 ReachAI 库单独执行。遇错停止，不要使用 --force。
-- 保留所有版本、发布记录、绑定与追踪。缺失沙箱授权的配置不自动获得执行权限。
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS upgrade_20261217_agent_cleanup;
DELIMITER $$
CREATE PROCEDURE upgrade_20261217_agent_cleanup()
BEGIN
    DECLARE has_engine INT DEFAULT 0;
    SELECT COUNT(*) INTO has_engine FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = 'runtime_agent_config_version'
       AND column_name = 'runtime_type';

    IF has_engine = 1 THEN
        IF EXISTS (SELECT 1 FROM runtime_agent_config_version
                    WHERE runtime_type IS NULL OR UPPER(TRIM(runtime_type)) <> 'AGENTSCOPE') THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Unexpected Agent runtime_type. Inspect before migration.';
        END IF;
    END IF;

    IF EXISTS (SELECT 1 FROM runtime_agent_config_version
                WHERE policy_profile NOT IN ('STANDARD','STRICT','DEV_ALLOW_ALL')
                   OR personal_memory_write NOT IN ('OFF','EXPLICIT','EXPLICIT_AND_CANDIDATE')) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Unknown Agent policy or memory mode. Inspect before migration.';
    END IF;

    IF EXISTS (SELECT 1 FROM runtime_agent a
               LEFT JOIN runtime_agent_config_version v ON v.id = a.active_config_version_id
               WHERE a.active_config_version_id IS NOT NULL
                 AND (v.id IS NULL OR v.agent_id <> a.id OR v.status <> 'ACTIVE'))
       OR EXISTS (SELECT 1 FROM runtime_agent_config_version v
                  LEFT JOIN runtime_agent a ON a.id = v.agent_id
                  WHERE v.status = 'ACTIVE' AND (a.id IS NULL OR a.active_config_version_id IS NULL
                                                OR a.active_config_version_id <> v.id)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Agent active version mismatch. Verify publication history first.';
    END IF;

    IF EXISTS (SELECT 1 FROM runtime_agent_config_version
                WHERE NULLIF(TRIM(config_json), '') IS NOT NULL AND NOT JSON_VALID(config_json)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid Agent config_json. Repair before migration.';
    END IF;

    IF EXISTS (SELECT 1 FROM runtime_agent_config_version
                WHERE JSON_TYPE(NULLIF(TRIM(config_json), '')) <> 'OBJECT') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Expected Agent config_json to be an object.';
    END IF;

    -- Conflicting policies must be reviewed before applying the migration.
    IF EXISTS (SELECT 1 FROM runtime_agent_config_version
                WHERE JSON_CONTAINS_PATH(NULLIF(TRIM(config_json), ''), 'one', '$.policy')
                  AND (JSON_TYPE(JSON_EXTRACT(NULLIF(TRIM(config_json), ''), '$.policy')) <> 'OBJECT'
                    OR JSON_CONTAINS_PATH(NULLIF(TRIM(config_json), ''), 'one', '$.allowedTenantIds', '$.permissionRoles',
                                          '$.confirmPageActions', '$.irreversibleMode')
                    OR JSON_LENGTH(JSON_REMOVE(JSON_EXTRACT(NULLIF(TRIM(config_json), ''), '$.policy'),
                        '$.allowedTenantIds', '$.permissionRoles', '$.confirmPageActions', '$.irreversibleMode')) > 0)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Conflicting or unsupported Agent policy. Review before migration.';
    END IF;

    UPDATE runtime_agent_config_version
       SET config_json = JSON_SET(
                JSON_REMOVE(config_json, '$.allowedTenantIds', '$.permissionRoles', '$.confirmPageActions', '$.irreversibleMode'),
                '$.policy', JSON_MERGE_PATCH(JSON_OBJECT(), JSON_OBJECT(
                    'allowedTenantIds', JSON_EXTRACT(config_json, '$.allowedTenantIds'),
                    'permissionRoles', JSON_EXTRACT(config_json, '$.permissionRoles'),
                    'confirmPageActions', JSON_EXTRACT(config_json, '$.confirmPageActions'),
                    'irreversibleMode', JSON_EXTRACT(config_json, '$.irreversibleMode')))),
           updated_at = updated_at
     WHERE JSON_CONTAINS_PATH(NULLIF(TRIM(config_json), ''), 'one', '$.allowedTenantIds', '$.permissionRoles',
                              '$.confirmPageActions', '$.irreversibleMode');

    UPDATE runtime_agent_config_version
       SET policy_profile = IF(policy_profile = 'STRICT', 'STANDARD', policy_profile),
           personal_memory_write = IF(personal_memory_write = 'EXPLICIT_AND_CANDIDATE', 'EXPLICIT', personal_memory_write),
           updated_at = updated_at
     WHERE policy_profile = 'STRICT' OR personal_memory_write = 'EXPLICIT_AND_CANDIDATE';
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_schema = DATABASE() AND table_name = 'runtime_agent_config_version'
                  AND column_name = 'personal_memory_write'
                  AND INSTR(column_comment, 'EXPLICIT_AND_CANDIDATE') > 0) THEN
        ALTER TABLE runtime_agent_config_version
            MODIFY COLUMN personal_memory_write VARCHAR(32) NOT NULL DEFAULT 'OFF'
                COMMENT '个人长期记忆写入：OFF / EXPLICIT';
    END IF;
    IF has_engine = 1 THEN
        ALTER TABLE runtime_agent_config_version DROP COLUMN runtime_type;
    END IF;
END$$
DELIMITER ;
CALL upgrade_20261217_agent_cleanup();
DROP PROCEDURE upgrade_20261217_agent_cleanup;
SELECT policy_profile, personal_memory_write, COUNT(*) AS version_count
  FROM runtime_agent_config_version GROUP BY policy_profile, personal_memory_write;
SELECT COUNT(*) AS retired_column_count
  FROM information_schema.columns
 WHERE table_schema = DATABASE() AND table_name = 'runtime_agent_config_version'
   AND column_name = 'runtime_type';

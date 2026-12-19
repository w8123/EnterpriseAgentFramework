-- MySQL 8，先备份并停写。出现冲突立即停止，不能使用 --force。
-- 遇到历史非默认分区、预留编码冲突时拒绝自动归并或赋权。
CREATE TEMPORARY TABLE personnel_precheck (ok INT PRIMARY KEY);
INSERT INTO personnel_precheck VALUES (1);
INSERT INTO personnel_precheck SELECT 1 WHERE EXISTS (
 SELECT 1 FROM control_business_user WHERE BINARY tenant_id <> 'default'
 UNION ALL SELECT 1 FROM control_external_user_binding WHERE BINARY tenant_id <> 'default'
 UNION ALL SELECT 1 FROM control_platform_role WHERE role_code IN ('PROJECT_ADMIN','PROJECT_EDITOR','PROJECT_VIEWER') AND role_kind <> 'SYSTEM'
);
DROP TEMPORARY TABLE personnel_precheck;

-- 统一人员沿用 control_platform_user.id。目录来源不持有密码，业务凭据仍归对应系统。
CREATE TABLE IF NOT EXISTS control_personnel_version (
    id INT PRIMARY KEY, revision BIGINT NOT NULL
) ENGINE=InnoDB;
INSERT IGNORE INTO control_personnel_version (id,revision) VALUES (1,0);

CREATE TABLE IF NOT EXISTS control_personnel_profile (
    user_id BIGINT PRIMARY KEY,
    employee_no VARCHAR(64) COLLATE utf8mb4_bin NOT NULL UNIQUE,
    origin VARCHAR(24) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS control_personnel_identity (
    business_user_id BIGINT PRIMARY KEY, user_id BIGINT NOT NULL,
    KEY idx_personnel_identity_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS control_personnel_unit (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    kind VARCHAR(16) NOT NULL, parent_id BIGINT NOT NULL DEFAULT 0,
    name VARCHAR(96) NOT NULL,
    UNIQUE KEY uk_personnel_unit (kind,parent_id,name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS control_personnel_appointment (
    user_id BIGINT NOT NULL, org_id BIGINT NOT NULL, position_id BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id,org_id,position_id), KEY idx_personnel_org (org_id,position_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS control_personnel_team (
    user_id BIGINT NOT NULL, team_id BIGINT NOT NULL,
    PRIMARY KEY (user_id,team_id), KEY idx_personnel_team (team_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS control_project_access_rule (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_code VARCHAR(96) COLLATE utf8mb4_bin NOT NULL,
    name VARCHAR(96) NOT NULL, role_id BIGINT NOT NULL,
    org_id BIGINT, position_id BIGINT, team_id BIGINT,
    include_children BOOLEAN NOT NULL DEFAULT FALSE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE, expires_at DATETIME,
    KEY idx_project_rule (project_code,enabled), KEY idx_rule_live (enabled,expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS control_project_suspension (
    project_code VARCHAR(96) COLLATE utf8mb4_bin NOT NULL, user_id BIGINT NOT NULL,
    PRIMARY KEY (user_id,project_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS control_project_grant_expiry (
    grant_id BIGINT PRIMARY KEY, expires_at DATETIME NOT NULL
) ENGINE=InnoDB;

INSERT IGNORE INTO control_platform_role (role_code,role_name,description,role_kind,status) VALUES
('PROJECT_ADMIN','项目管理员','仅在受委派的业务系统内维护成员、团队授权规则与项目配置','SYSTEM','ACTIVE'),
('PROJECT_EDITOR','项目编辑者','在指定项目中编辑和调试 Agent 与 Workflow，不含发布与凭据管理','SYSTEM','ACTIVE'),
('PROJECT_VIEWER','项目观察者','查看指定项目中的业务能力、Agent 与 Workflow','SYSTEM','ACTIVE');

INSERT IGNORE INTO control_platform_permission (permission_code,permission_name,resource_type,action)
VALUES ('project:member:manage','管理项目成员与自动授权','PROJECT','MANAGE_MEMBERS'),
       ('agent:delete','删除 Agent','AGENT','DELETE'),
       ('workflow:delete','删除 Workflow','WORKFLOW','DELETE'),
       ('workflow:rollback','回滚 Workflow 版本','WORKFLOW','ROLLBACK');

UPDATE control_platform_permission SET permission_name='发布 Workflow 版本' WHERE permission_code='workflow:publish';

INSERT IGNORE INTO control_platform_role_permission (role_id,permission_id)
SELECT r.id,p.id FROM control_platform_role r JOIN control_platform_permission p
WHERE r.role_kind='SYSTEM' AND (
    (r.role_code IN ('PLATFORM_ADMIN','DEVELOPER','MANAGER','PROJECT_ADMIN')
        AND p.permission_code IN ('agent:delete','workflow:delete','workflow:rollback'))
 OR (r.role_code IN ('PROJECT_ADMIN','PROJECT_EDITOR','PROJECT_VIEWER')
        AND p.permission_code IN ('platform:read','agent:read','workflow:read'))
 OR (r.role_code IN ('PROJECT_ADMIN','PROJECT_EDITOR')
        AND p.permission_code IN ('agent:write','agent:debug','workflow:write','workflow:debug'))
 OR (r.role_code='PROJECT_ADMIN'
        AND p.permission_code IN ('platform:write','agent:publish','workflow:publish','agent:evaluate','runops:read'))
 OR (r.role_code IN ('PROJECT_ADMIN','PLATFORM_ADMIN') AND p.permission_code='project:member:manage')
);

-- 既有业务主体各自建档，保留原主键及凭据。仅通过明确关联才能共用同一个人员。
START TRANSACTION;
INSERT INTO control_platform_user (username,display_name,status,source_provider,external_subject)
SELECT CONCAT('sdk_',REPLACE(UUID(),'-','')),b.display_name,b.status,'SDK',CONCAT('business:',b.id)
FROM control_business_user b
LEFT JOIN control_personnel_identity i ON i.business_user_id=b.id
WHERE i.user_id IS NULL;
INSERT INTO control_personnel_identity (business_user_id,user_id)
SELECT b.id,u.id FROM control_business_user b
JOIN control_platform_user u ON u.source_provider='SDK' AND u.external_subject=CONCAT('business:',b.id)
LEFT JOIN control_personnel_identity i ON i.business_user_id=b.id
WHERE i.user_id IS NULL;
COMMIT;

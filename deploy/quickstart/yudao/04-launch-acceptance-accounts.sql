-- 一键体验专用账号，沿用初始管理员的演示密码；请勿用于真实业务环境。
START TRANSACTION;
INSERT INTO system_role (name, code, sort, status, type, tenant_id)
VALUES ('ReachAI 验收员工', 'reachai_demo_writer', 90, 0, 2, 1);
SET @reachai_writer_role = LAST_INSERT_ID();
INSERT INTO system_role (name, code, sort, status, type, tenant_id)
VALUES ('ReachAI 验收未授权员工', 'reachai_demo_denied', 91, 0, 2, 1);
SET @reachai_denied_role = LAST_INSERT_ID();

INSERT INTO system_role_menu (role_id, menu_id, tenant_id)
SELECT @reachai_writer_role, id, 1 FROM system_menu
WHERE deleted = b'0' AND permission IN ('erp:stock:query', 'erp:customer:create');

INSERT INTO system_users (username, password, nickname, status, tenant_id)
SELECT 'reachaiwriter', password, 'ReachAI 验收员工', 0, 1
FROM system_users WHERE username = 'admin' AND tenant_id = 1 AND deleted = b'0';
SET @reachai_writer_user = LAST_INSERT_ID();
INSERT INTO system_users (username, password, nickname, status, tenant_id)
SELECT 'reachaidenied', password, 'ReachAI 验收未授权员工', 0, 1
FROM system_users WHERE username = 'admin' AND tenant_id = 1 AND deleted = b'0';
SET @reachai_denied_user = LAST_INSERT_ID();

INSERT INTO system_user_role (user_id, role_id, tenant_id)
VALUES (@reachai_writer_user, @reachai_writer_role, 1), (@reachai_denied_user, @reachai_denied_role, 1);
COMMIT;

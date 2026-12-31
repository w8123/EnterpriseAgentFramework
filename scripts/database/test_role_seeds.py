"""Validate role and Tool ACL seed data without connecting to a business database."""
from pathlib import Path
import re
import sqlite3
import unittest

SQL = Path(__file__).resolve().parents[2] / "sql"
TABLES = "control_platform_role_permission|control_platform_role|control_platform_permission|control_tool_acl"
FIXTURE = """
CREATE TABLE control_platform_role (
    id INTEGER PRIMARY KEY, role_code TEXT UNIQUE, role_name, description, role_kind, status, created_at, updated_at);
CREATE TABLE control_platform_permission (
    id INTEGER PRIMARY KEY, permission_code TEXT UNIQUE, permission_name, resource_type, action, description);
CREATE TABLE control_platform_role_permission (
    id INTEGER PRIMARY KEY, role_id, permission_id, UNIQUE(role_id,permission_id));
CREATE TABLE control_tool_acl (
    id INTEGER PRIMARY KEY, role_code, project_id, project_code, target_kind, target_name, permission, note,
    enabled DEFAULT 1, created_at, updated_at, {scope_columns});
CREATE UNIQUE INDEX uk_role_kind_target_scope ON control_tool_acl ({scope_key});
CREATE TABLE dual(dummy);
INSERT INTO dual VALUES (1);
"""


def load_seeds(path):
    text = (SQL / path).read_text(encoding="utf-8")
    # Exercise the actual generated expressions and unique key using only an in-memory fixture.
    acl = re.search(r'(?is)CREATE TABLE (?:IF NOT EXISTS )?[`"]control_tool_acl[`"] \((.*?)\n\)', text)[1]
    expressions = re.findall(
        r'(?im)^\s*[`"](project_scope_(?:id|code))[`"]\s+(?:\w+(?:\(\d+\))?\s+)?AS (\(COALESCE\(.*?\)\))', acl)
    key = re.search(r'(?im)^\s*(?:CREATE UNIQUE INDEX|UNIQUE KEY) [`"]uk_role_kind_target_scope[`"]'
                    r'(?: ON "control_tool_acl")? \((.+)\)[,;]', text)
    if len(expressions) != 2 or not key:
        raise ValueError(f"Missing ACL scope definitions in {path}")
    db = sqlite3.connect(":memory:")
    db.executescript(FIXTURE.format(scope_columns=", ".join(f"{name} AS {expr}" for name, expr in expressions),
                                   scope_key=key[1]))
    for statement in re.findall(
        rf'^INSERT INTO [`"]?(?:{TABLES})[`"]?\s*\(.*?;[ \t]*$',
        text, re.I | re.M | re.S,
    ):
        db.execute(statement)
    return db


def grants(db):
    return set(db.execute("""
        SELECT r.role_code, p.permission_code FROM control_platform_role_permission rp
        JOIN control_platform_role r ON r.id=rp.role_id
        JOIN control_platform_permission p ON p.id=rp.permission_id
    """))


class RoleSeedTest(unittest.TestCase):
    def test_acl_distinguishes_projects_but_rejects_duplicate_scopes(self):
        insert = """INSERT INTO control_tool_acl
                    (role_code, target_kind, target_name, project_id, project_code, permission)
                    VALUES ('reader','TOOL','orders',?,?,?)"""
        for path in ("initV2.sql", "dm/init.sql"):
            with self.subTest(path=path):
                db = load_seeds(path)
                self.addCleanup(db.close)
                for scope in ((None, None), (1, None), (2, None), (None, "A"), (None, "B"),
                              (1, "A"), (1, "B"), (2, "A")):
                    db.execute(insert, (*scope, "ALLOW"))
                    with self.assertRaises(sqlite3.IntegrityError):
                        db.execute(insert, (*scope, "DENY"))

    def test_mysql_and_dm_bootstrap_match(self):
        mysql = load_seeds("initV2.sql")
        dm = load_seeds("dm/init.sql")
        self.addCleanup(mysql.close)
        self.addCleanup(dm.close)
        expected = grants(mysql)
        self.assertEqual(len(expected), 179)
        self.assertFalse({code for _, code in expected} &
                         {"context:runtime-user:mapping:manage", "a2a-hub:conformance:run"})
        self.assertEqual(grants(dm), expected)
        for db in (mysql, dm):
            permissions = {code for code, in db.execute("SELECT permission_code FROM control_platform_permission")}
            self.assertEqual({code for role, code in grants(db) if role == "PLATFORM_ADMIN"}, permissions)
            allowed = db.execute("""
                SELECT role_code, target_kind FROM control_tool_acl
                WHERE target_name='*' AND permission='ALLOW'
                  AND enabled=1 AND project_id IS NULL AND project_code IS NULL
            """)
            self.assertEqual(allowed.fetchall(), [("PLATFORM_ADMIN", "ALL")])
            self.assertEqual(db.execute("""
                SELECT COUNT(*) FROM control_tool_acl
                WHERE role_code='public' AND target_kind='TOOL' AND target_name='*' AND permission='DENY'
                  AND enabled=1 AND project_id IS NULL AND project_code IS NULL
            """).fetchone(), (1,))
            self.assertEqual(db.execute("""
                SELECT COUNT(*) FROM control_tool_acl
                WHERE role_code='admin' AND permission='ALLOW' AND enabled=1
            """).fetchone(), (0,))

        for role in ("PROJECT_VIEWER", "PROJECT_EDITOR", "PROJECT_ADMIN"):
            self.assertTrue({(role, code) for code in ("embed:read", "knowledge:read", "skill:read")} <= expected)
        for role in ("PROJECT_EDITOR", "PROJECT_ADMIN"):
            self.assertTrue({(role, code) for code in ("capability:invoke", "knowledge:write", "skill:import", "skill:bind")} <= expected)
        self.assertTrue({("PROJECT_ADMIN", "embed:manage"), ("DEVELOPER", "embed:manage"),
                         ("DEVELOPER", "embed:read")} <= expected)


if __name__ == "__main__":
    unittest.main()

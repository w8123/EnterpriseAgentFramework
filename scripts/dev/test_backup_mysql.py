"""Development migration guardrails. No database or client executable required."""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import re
import unittest
from unittest.mock import patch

if __package__:
    from . import backup_mysql
else:
    import backup_mysql

dump_command = backup_mysql.dump_command
mysql_target = backup_mysql.mysql_target
verify_dump = backup_mysql.verify_dump
BASELINE = "20261230.01"
PREVIOUS = "20261228.02"
LEDGER = "control_schema_history"


def receipt(version=BASELINE, kind="BASELINE", digest=None):
    if digest is None:
        baseline = (Path(__file__).resolve().parents[2] / "sql/initV2.sql").read_text(encoding="utf-8")
        digest = re.search(rf"'{re.escape(BASELINE)}',\s*'([0-9a-f]{{64}})',\s*'BASELINE'", baseline)[1]
    return f"('{version}','{digest}','{kind}','2026-12-30 00:00:00')".encode()


def dump(*rows):
    return (b"CREATE TABLE `control_schema_history` (\n"
            b"INSERT INTO `control_schema_history` VALUES " + b",".join(rows) + b";\n"
            b"-- Dump completed on 2026-12-30\n")


class BackupTest(unittest.TestCase):
    def test_target_must_match_effective_jdbc_connection(self):
        env = {"AI_MYSQL_URL": "jdbc:mysql://dev-db:3307/my_lab?serverTimezone=Asia/Shanghai"}
        with self.assertRaises(ValueError):
            mysql_target(env)
        env["REACHAI_DEV_AUTO_UPGRADE_TARGET"] = "dev-db:3307/my_lab"
        self.assertEqual(mysql_target(env), ("dev-db", "3307", "my_lab"))
        env["SPRING_DATASOURCE_URL"] = "jdbc:mysql://dev-db:3307/other"
        with self.assertRaises(ValueError):
            mysql_target(env)
        env["SPRING_DATASOURCE_URL"] = "jdbc:mysql://dev-db:3307/my_lab?user=other"
        with self.assertRaises(ValueError):
            mysql_target(env)
        with self.assertRaises(ValueError):
            dump_command({**env, "SPRING_DATASOURCE_URL": ""}, compose=True)

    def test_external_config_precedence_and_password(self):
        env = {"AI_MYSQL_URL": "jdbc:mysql://other:3307/other", "REACHAI_DB_HOST": "127.0.0.1",
               "REACHAI_DB_SCHEMA": "my_lab", "REACHAI_DB_USER": "developer",
               "REACHAI_DB_PASSWORD": "test-only", "REACHAI_DEV_MYSQLDUMP": str(Path(__file__).resolve())}
        args, child = dump_command(env, compose=False)
        self.assertEqual(args[-1], "my_lab")
        self.assertIn("--host=127.0.0.1", args)
        self.assertIn("--user=developer", args)
        self.assertNotIn("test-only", str(args))
        self.assertEqual(child["MYSQL_PWD"], "test-only")

    def test_full_backup_requires_all_tables_even_when_ledger_probe_passes(self):
        tables = backup_mysql.schema_tables(BASELINE)
        self.assertTrue({LEDGER, "control_tool_acl", "control_project_module_epoch", "runtime_workflow"} <= tables)
        with self.assertRaises(ValueError):
            backup_mysql.schema_tables(PREVIOUS)
        probe = dump(receipt())
        verify_dump(BytesIO(probe), BASELINE, {LEDGER})
        with self.assertRaises(ValueError):
            verify_dump(BytesIO(probe), BASELINE, tables)
        ddl = b"".join(f"CREATE TABLE `{table}` (\n".encode() for table in sorted(tables - {LEDGER}))
        verify_dump(BytesIO(ddl + probe), BASELINE, tables)
        for missing in ("control_tool_acl", "control_project_module_epoch"):
            with self.subTest(missing=missing), self.assertRaises(ValueError):
                verify_dump(BytesIO(ddl.replace(missing.encode(), b"other") + probe), BASELINE, tables)

    def test_truncated_or_wrong_backup_is_not_accepted(self):
        valid = receipt()
        complete = dump(valid)
        for data in (b"", complete.split(b"-- Dump")[0], dump(receipt(PREVIOUS)), dump(valid, valid),
                     dump(receipt(PREVIOUS), valid), dump(receipt(kind="STARTED")), dump(receipt(kind="UPGRADE")),
                     re.sub(rb"[0-9a-f]{64}", b"0" * 64, complete), dump(valid[:-1])):
            with self.subTest(data=data), self.assertRaises(ValueError):
                verify_dump(BytesIO(data), BASELINE, {LEDGER})
        with self.assertRaises(ValueError):
            verify_dump(BytesIO(complete), PREVIOUS, {LEDGER})

    def test_future_upgrade_requires_the_whole_chain_across_insert_statements(self):
        future = "20261231.01"
        sql = "-- simulated next release\n"
        steps = backup_mysql.sections(backup_mysql.DATABASE / "upgrade.sql")
        second = receipt(future, "UPGRADE", sha256(sql.encode()).hexdigest())
        prefix = b"INSERT INTO `control_schema_history` VALUES "
        first = dump(receipt()).split(b"-- Dump")[0]
        with patch.object(backup_mysql, "sections", return_value={BASELINE: steps[BASELINE], future: sql}):
            verify_dump(BytesIO(first + prefix + second + b";\n-- Dump completed on test\n"), future, {LEDGER})
            verify_dump(BytesIO(dump(receipt(), second)), future, {LEDGER})
            for data in (dump(second), dump(receipt()), dump(second, receipt())):
                with self.subTest(data=data), self.assertRaises(ValueError):
                    verify_dump(BytesIO(data), future, {LEDGER})

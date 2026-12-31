"""Check both engines' upgrade receipts and reconstructed layouts without a live database."""
from collections import defaultdict
from hashlib import sha256
import re
import runpy
import sys
import unittest
from unittest.mock import Mock, patch

if __package__:
    from .migrations import DATABASE, SCHEMA, apply_delta, sections, update_schema
else:
    from migrations import DATABASE, SCHEMA, apply_delta, sections, update_schema

SQL = DATABASE.parent
FIRST_RELEASE = "20261230.01"


def seed_tables(script):
    return set(re.findall(r'(?m)^insert into [`"]?(\w+)', script.lower()))


def dm_generator():
    # Substitute the generator's script-local import during package-mode test discovery.
    with patch.dict(sys.modules, migrations=sys.modules[sections.__module__]):
        return runpy.run_path(str(SQL.parent / "scripts/database/generate-dm-schema.py"))


class MigrationReceipts(unittest.TestCase):
    def test_baselines_are_in_sync_with_each_engine(self):
        history = sections(SCHEMA)
        canonical = (SQL / "initV2.sql").read_text(encoding="utf-8")
        dm = (SQL / "dm/init.sql").read_text(encoding="utf-8")
        checksum = sha256(canonical.encode()).hexdigest()
        self.assertTrue(dm.splitlines()[0].endswith(checksum))
        self.assertEqual(list(history.values())[-1].splitlines()[0], "# sql/initV2.sql " + checksum)
        for baseline in (canonical, dm):
            self.assertNotRegex(baseline, r"(?i)\b(?:INSERT\s+IGNORE|ON\s+DUPLICATE\s+KEY\s+UPDATE)\b")
        self.assertEqual(seed_tables(canonical), seed_tables(dm))
        self.assertIn("FROM information_schema.tables", canonical.partition("CREATE TABLE ")[0])
        self.assertIn("FROM all_tab_columns", dm.partition("CREATE TABLE ")[0])
        self.assertIn("'a' = 'A' OR '' IS NULL", dm.partition("CREATE TABLE ")[0])
        for path, baseline in (("upgrade.sql", canonical), ("dm/upgrade.sql", dm)):
            with self.subTest(path=path):
                steps = sections(DATABASE / path)
                self.assertEqual(list(steps), list(history))
                receipts = re.findall(r"'(\d{8}\.\d{2})'\s*,\s*'([a-f0-9]{64})'\s*,\s*'BASELINE'", baseline)
                self.assertEqual([v for v, _ in receipts], list(steps))
                for version, recorded in receipts:
                    self.assertEqual(recorded, sha256(steps[version].encode()).hexdigest(), f"{path} {version}")
                self.assertEqual(next(iter(steps)), FIRST_RELEASE)
                self.assertEqual(steps[FIRST_RELEASE], re.search(r"(?s)CREATE TABLE .*?;\n", baseline)[0])
                self.assertLess(baseline.index("requires_empty_schema"), baseline.index("CREATE TABLE "))
                self.assertGreater(baseline.rindex("'BASELINE'"), baseline.rindex("INSERT INTO "))
                self.assertNotRegex(baseline, r"(?im)^\s*(CALL |DROP |UPDATE |PREPARE |CREATE PROCEDURE )")
                self.assertNotRegex(baseline,
                                    r"(?i)\b(agent_reference_enabled|resolver_capability_key|auto_enable_readonly_flows)\b")
                self.assertNotIn("'LEGACY'", baseline)
                for alter in re.findall(r"(?im)^ALTER TABLE .*", baseline):
                    self.assertIs(baseline, dm)
                    self.assertIn(" FOREIGN KEY ", alter)

    def test_table_manifest_and_scope_keys(self):
        history = sections(SCHEMA)
        tables = {}
        for delta in history.values():
            apply_delta(tables, delta)
        mysql = (SQL / "initV2.sql").read_text(encoding="utf-8")
        dm = (SQL / "dm/init.sql").read_text(encoding="utf-8")
        self.assertCountEqual(tables.keys(), re.findall(r"(?im)^CREATE TABLE (?:IF NOT EXISTS )?`?(\w+)", mysql))
        self.assertIn("control_project_module_epoch", tables)
        self.assertIn("auto_draft_readonly_flows", tables["runtime_project_eval_setting"].split("|")[1].split(","))
        self.assertEqual(tables["control_tool_acl"].split("|")[2:], [
            "id;role_code,target_kind,target_name,project_scope_id,project_scope_code", "uk_role_kind_target_scope"])
        unique = defaultdict(list)
        for index, table in re.findall(r'CREATE UNIQUE INDEX "(\w+)" ON "(\w+)"', dm):
            unique[table].append(index.lower())
        declarations = re.findall(r'CREATE TABLE "(\w+)" \(\n(.*?)\n\);', dm, re.S)
        self.assertCountEqual(tables.keys(), [name.lower() for name, _ in declarations])
        for table, ddl in declarations:
            columns = re.findall(r'^    "(\w+)" ', ddl, re.M)
            self.assertEqual(tables[table.lower()].split("|")[1], ",".join(columns).lower(), table)
            self.assertEqual(tables[table.lower()].split("|")[3], ",".join(unique[table]), table)

    def test_generated_schema_round_trip(self):
        history = sections(SCHEMA)
        tables = {}
        for delta in history.values():
            apply_delta(tables, delta)
        header = delta.splitlines()[0]
        contract = "\n".join([header, *(tables[t] for t in sorted(tables))]) + "\n"
        self.assertEqual(update_schema(list(history), contract), SCHEMA.read_text(encoding="utf-8"))
        # A new version with no structure changes still needs its own section.
        next_version = "99991231.01"
        self.assertEqual(update_schema([*history, next_version], contract),
                         SCHEMA.read_text(encoding="utf-8") + f"-- @version {next_version}\n{header}\n")
        expanded = contract + "future_table|id|id|\n"
        self.assertEqual(update_schema([*history, next_version], expanded),
                         SCHEMA.read_text(encoding="utf-8") + f"-- @version {next_version}\n{header}\nfuture_table|id|id|\n")
        with self.assertRaises(ValueError):
            update_schema([*list(history)[:-2], next_version], contract)

    def test_dm_generator_reads_only_writable_acl_seed_columns(self):
        cursor = Mock()
        acl, ledger = "control_tool_acl", "control_schema_history"
        keys = ["role_code", "target_kind", "target_name", "project_scope_id", "project_scope_code"]
        cols = [(acl, name, "varchar", 96, "varchar(96)", "YES" if "scope" in name else "NO",
                 None, "", None, "generated" if "scope" in name else "", "") for name in keys]
        cols += [(acl, "project_id", "bigint", None, "bigint", "YES", None, "", None, "", ""),
                 (acl, "project_code", "varchar", 96, "varchar(96)", "YES", None, "", None, "", ""),
                 (ledger, "version_id", "varchar", 32, "varchar(32)", "NO", None, "", None, "", "")]
        cursor.fetchall.side_effect = [
            cols, [(acl, "uk_role_kind_target_scope", 0, key, None, "A") for key in keys],
            [("reader", "TOOL", "*", None, None)], [(FIRST_RELEASE,)]]
        script, _ = dm_generator()["compile_schema"](cursor, "INSERT INTO control_tool_acl", {})
        projection = cursor.execute.call_args_list[2].args[0].lower()
        self.assertIn("select `role_code`, `target_kind`, `target_name`, `project_id`, `project_code` from", projection)
        dm = (SQL / "dm/init.sql").read_text(encoding="utf-8")
        self.assertEqual(script.partition("CREATE TABLE ")[0].splitlines()[1:],
                         dm.partition("CREATE TABLE ")[0].splitlines()[1:])
        for line in script.splitlines():
            if "PROJECT_SCOPE_" in line:
                self.assertIn(line, dm)

    def test_dm_semantic_comments_match_the_canonical_ddl(self):
        mysql = (SQL / "initV2.sql").read_text(encoding="utf-8")
        dm = (SQL / "dm/init.sql").read_text(encoding="utf-8")
        for table, columns in dm_generator()["COMMENT_COLUMNS"].items():
            ddl = re.search(r"(?s)CREATE TABLE (?:IF NOT EXISTS )?`?" + table + r"`?\s*\((.*?)\n\)", mysql)[1]
            for name in columns:
                comment = re.search(r"(?m)^\s*`?" + name + r"`?\s+.*? COMMENT ('[^']+')", ddl)[1]
                self.assertIn(f'COMMENT ON COLUMN "{table.upper()}"."{name.upper()}" IS {comment};', dm)


if __name__ == "__main__":
    unittest.main()

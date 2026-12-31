"""Regression tests for the service scenario report. No Java runtime required."""

from pathlib import Path
import tempfile
import unittest

from business_eval import ROOT, catalog, reconcile, summarize


class BusinessChecks(unittest.TestCase):
    def test_catalog_targets_existing_methods(self):
        cases = catalog()
        sources = {}
        for parent in ("services", "shared"):
            for file in (ROOT / parent).glob("*/src/test/java/**/*Test.java"):
                sources.setdefault(file.stem, []).append(file)
        for key in cases:
            cls, method = key.split("#")
            with self.subTest(key=key):
                self.assertEqual(len(sources.get(cls, [])), 1, cls)
                self.assertIn("void " + method.split("(")[0] + "(", sources[cls][0].read_text(encoding="utf-8"))

    def test_only_unique_current_results_count(self):
        with tempfile.TemporaryDirectory() as directory:
            out = Path(directory)
            path = out / "services/runtime/target/surefire-reports"
            path.mkdir(parents=True)
            selected = {"StockTest#" + name: {"area": "库存", "title": name}
                        for name in ("exact", "swapped", "skipped", "error", "old", "duplicate")}
            (path / "TEST-StockTest-old.xml").write_text(
                '<testsuite><testcase classname="StockTest(old)" name="old"/></testsuite>', encoding="utf-8")
            (path / "TEST-StockTest-now.xml").write_text("""<testsuite>
                <testcase classname="demo.StockTest(now)" name="exact"/>
                <testcase classname="demo.StockTest(now)" name="swapped"><failure/></testcase>
                <testcase classname="demo.StockTest(now)" name="skipped"><skipped/></testcase>
                <testcase classname="demo.StockTest(now)" name="error"><error/></testcase>
                <testcase classname="demo.StockTest(now)" name="duplicate"/>
                <testcase classname="demo.StockTest(now)" name="duplicate"/>
            </testsuite>""", encoding="utf-8")
            rows = reconcile(out, "now", selected)
            self.assertEqual([row["status"] for row in rows],
                             ["passed", "failure", "skipped", "error", "missing", "ambiguous"])
            self.assertFalse(summarize(out, "now", 0, rows))
            self.assertFalse(summarize(out, "now", 0, []))
            self.assertFalse(summarize(out, "now", 1, rows[:1]))
            self.assertTrue(summarize(out, "now", 0, rows[:1]))

    def test_empty_or_duplicate_catalog_is_a_configuration_error(self):
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory) / "catalog.json"
            for invalid in ["{}", '{"XTest":{}, "XTest":{}}']:
                file.write_text(invalid, encoding="utf-8")
                with self.assertRaises(ValueError):
                    catalog(file)


if __name__ == "__main__":
    unittest.main()

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import zipfile

from lxml import etree

import long_fixtures
from roundtrip import alignment, preflight

W_NS = {"w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main"}


class TestLongFixtures(unittest.TestCase):
    def test_generate_long_docx_fixtures(self) -> None:
        for pages in (50, 100, 300):
            with self.subTest(pages=pages), TemporaryDirectory() as tmp:
                out_path = Path(tmp) / f"fixture_{pages}.docx"
                long_fixtures.generate(out_path, pages)
                self.assertTrue(out_path.is_file())

                self.assertIn("宋体", preflight(out_path))
                with zipfile.ZipFile(out_path) as zf:
                    root = etree.fromstring(zf.read("word/document.xml"))

                page_breaks = root.xpath(".//w:br[@w:type='page']", namespaces=W_NS)
                self.assertEqual(len(page_breaks), pages - 1)

                headings = [
                    "".join(p.xpath(".//w:t/text()", namespaces=W_NS)).strip()
                    for p in root.xpath(
                        ".//w:p[starts-with(w:r/w:t, 'RC-P')]",
                        namespaces=W_NS,
                    )
                ]
                self.assertEqual(len(headings), pages)
                for index, text in enumerate(headings, start=1):
                    expected_prefix = f"RC-P{index:04d}"
                    self.assertTrue(
                        text.startswith(expected_prefix),
                        f"Heading {index} expected to start with {expected_prefix!r}, got {text!r}",
                    )

                tables = root.xpath(".//w:tbl", namespaces=W_NS)
                self.assertEqual(len(tables), pages // 5)
                for index, table in enumerate(tables, start=1):
                    self.assertTrue(
                        table.xpath(".//w:gridSpan", namespaces=W_NS),
                        f"Table {index} missing w:gridSpan",
                    )
                    self.assertTrue(
                        table.xpath(".//w:vMerge", namespaces=W_NS),
                        f"Table {index} missing w:vMerge",
                    )

                full_text = "\n".join(
                    "".join(p.xpath(".//w:t/text()", namespaces=W_NS))
                    for p in root.xpath(".//w:p", namespaces=W_NS)
                )
                self.assertEqual(full_text.count("7321"), 1)

    def test_equal_totals_can_hide_shifts_and_ambiguous_text(self):
        dup = "甲" * 12
        first = "乙" * 12
        second = "丙" * 12
        result = alignment([dup, first, second, dup], [dup, second, first, dup])
        self.assertEqual(result["matched"], 2)
        self.assertEqual(result["same"], 0)
        self.assertEqual(result["shiftedFrom"], [2, 3])

    def test_reject_external_relationship(self):
        with TemporaryDirectory() as tmp:
            out = Path(tmp) / "test.docx"
            with zipfile.ZipFile(out, "w") as zf:
                zf.writestr(
                    "word/_rels/document.xml.rels",
                    '<Relationships><Relationship TargetMode="External" /></Relationships>',
                )
            with self.assertRaisesRegex(ValueError, "External"):
                preflight(out)


if __name__ == "__main__":
    unittest.main()

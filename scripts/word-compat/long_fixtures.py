"""Fixed page boundaries isolate large-document editing from natural reflow tests."""

from pathlib import Path

from docx import Document
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Mm, Pt


def generate(path: Path, pages: int) -> None:
    doc = Document()
    section = doc.sections[0]
    section.page_width, section.page_height = Mm(210), Mm(297)
    section.left_margin, section.right_margin = Mm(25), Mm(25)
    style = doc.styles["Normal"]
    style.font.name = "Times New Roman"
    style.font.size = Pt(11)
    style.element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
    style.paragraph_format.line_spacing = Pt(20)
    style.paragraph_format.space_after = Pt(0)
    section.header.paragraphs[0].text = "工程采购合同 · 合成测试"
    footer = section.footer.paragraphs[0]
    footer.text = "附件清单   "
    field = OxmlElement("w:fldSimple")
    field.set(qn("w:instr"), "PAGE")
    footer._p.append(field)
    clauses = (
        "供货方按图纸核对设备规格，随货交付合格证明及检测报告。",
        "本批物资须在 2027 年 4 月 15 日前送达，双方确认包装完好。",
        "到货后由双方清点数量并签署交接单，交接单由双方分别留存。",
        "设备调试连续运行 48 小时后，现场负责人组织质量验收。",
        "验收未通过时，供货方应提交整改方案并安排再次验收。",
        "本批设备含税总价为 45,000.00 元，结算以签署的清单为准。",
        "工程变更须由双方书面确认范围、计价依据和交付时间。",
        "双方就质量争议共同封存样品，并委托检测机构复核。",
    )
    for page in range(1, pages + 1):
        if page > 1:
            doc.add_page_break()
        doc.add_paragraph().add_run(f"RC-P{page:04}   第 {page} 批设备清单").bold = True
        if page == 1:
            doc.add_paragraph("验收登记编号 7321")
        for index, clause in enumerate(clauses, 1):
            doc.add_paragraph(f"{page}.{index}  {clause}")
        if page % 5 == 0:
            table = doc.add_table(3, 3, style="Table Grid")
            table.cell(0, 0).text = "序号"
            table.cell(0, 1).merge(table.cell(0, 2)).text = "现场验收"
            table.cell(1, 0).merge(table.cell(2, 0)).text = str(page)
            for row, item in enumerate(("外观", "试运转"), 1):
                table.cell(row, 1).text = item
                table.cell(row, 2).text = "待核对"
    doc.save(path)


if __name__ == "__main__":
    import argparse
    import json

    parser = argparse.ArgumentParser()
    parser.add_argument("directory", type=Path)
    root = parser.parse_args().directory
    folder = root / "input"
    folder.mkdir(parents=True, exist_ok=False)
    manifest = {}
    for count in (50, 100, 300):
        name = f"long-{count}"
        generate(folder / f"{name}.docx", count)
        manifest[name] = {"fonts": {"宋体": 1}, "pages": count}
    (root / "manifest.json").write_text(json.dumps(manifest), encoding="utf8")

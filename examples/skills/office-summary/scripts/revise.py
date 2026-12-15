from decimal import Decimal
import json
import os
from pathlib import Path
from zipfile import ZipFile
from typing import Any

from docx import Document
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Pt, RGBColor

FONT_FAMILY = "Microsoft YaHei"
HEX_HEADER_FILL = "1B365D"
HEX_ROW_ALT_FILL = "F5F8FC"
HEX_BORDER = "CDD9E5"
COLOR_PRIMARY = RGBColor(0x1B, 0x36, 0x5D)
COLOR_TEXT_DARK = RGBColor(0x1F, 0x29, 0x37)
COLOR_TEXT_MUTED = RGBColor(0x52, 0x60, 0x6D)
COLOR_WHITE = RGBColor(0xFF, 0xFF, 0xFF)

def style_docx_run(
    run_obj: Any,
    font_size: int,
    text_color: RGBColor,
    is_bold: bool = False,
) -> None:
    run_obj.font.name = FONT_FAMILY
    run_obj.font.size = Pt(font_size)
    run_obj.font.bold = is_bold
    run_obj.font.color.rgb = text_color
    rpr = run_obj._element.rPr
    if rpr is not None and rpr.rFonts is not None:
        rpr.rFonts.set(qn("w:eastAsia"), FONT_FAMILY)


def set_cell_shading(cell: Any, fill_hex: str) -> None:
    shading = OxmlElement("w:shd")
    shading.set(qn("w:val"), "clear")
    shading.set(qn("w:color"), "auto")
    shading.set(qn("w:fill"), fill_hex)
    cell._tc.get_or_add_tcPr().append(shading)


def ensure_table_borders(doc_table: Any) -> None:
    tbl_pr = doc_table._tbl.tblPr
    if tbl_pr is None:
        return
    borders = OxmlElement("w:tblBorders")
    for edge_name in ("top", "left", "bottom", "right", "insideH", "insideV"):
        edge = OxmlElement(f"w:{edge_name}")
        edge.set(qn("w:val"), "single")
        edge.set(qn("w:sz"), "4")
        edge.set(qn("w:space"), "0")
        edge.set(qn("w:color"), HEX_BORDER)
        borders.append(edge)
    tbl_pr.append(borders)


summary = json.loads((Path(os.environ["REACHAI_WORK_DIR"]) / "summary.json").read_text(encoding="utf-8"))
total = sum(Decimal(value) for value in summary.values())
output = Path(os.environ["REACHAI_OUTPUTS_DIR"])
sources = [item for item in Path(os.environ["REACHAI_INPUTS_DIR"]).iterdir() if item.suffix.lower() == ".docx"]
if len(sources) != 1:
    raise ValueError("请选择一份 Word 原稿或模板")
source = sources[0]
with ZipFile(source) as archive:
    if sum(item.file_size for item in archive.infolist()) > 32 * 1024 * 1024:
        raise ValueError("文档解压后超过 32 MiB")
document = Document(source)
is_template = source.name.lower() == "template.docx"
if not is_template:
    document.add_page_break()
number = 1 + sum(paragraph.text.startswith("部门汇总附录") for paragraph in document.paragraphs)
heading = document.add_paragraph()
style_docx_run(heading.add_run(f"部门汇总附录 {number}"), 18, COLOR_PRIMARY, True)
document.add_paragraph(f"本次合计 {total:,.2f} 元")
table = document.add_table(rows=0, cols=2)
ensure_table_borders(table)
for index, (name, value) in enumerate([("部门", "金额（元）"), *summary.items()]):
    cells = table.add_row().cells
    for cell, text in zip(cells, (name, value)):
        if index % 2 == 0:
            set_cell_shading(cell, HEX_HEADER_FILL if not index else HEX_ROW_ALT_FILL)
        style_docx_run(cell.paragraphs[0].add_run(text), 11, COLOR_TEXT_DARK if index else COLOR_WHITE, not index)
document.save(output / ("部门报告.docx" if is_template else source.name))

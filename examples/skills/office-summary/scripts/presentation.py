from decimal import Decimal
import json
import os
from pathlib import Path
from typing import Any

from pptx import Presentation
from pptx.dml.color import RGBColor
from pptx.enum.shapes import MSO_SHAPE
from pptx.enum.text import MSO_ANCHOR, PP_ALIGN
from pptx.util import Inches, Pt

FONT_FAMILY = "Microsoft YaHei"
COLOR_PRIMARY = RGBColor(0x1B, 0x36, 0x5D)
COLOR_CARD_BORDER = RGBColor(0xCD, 0xD9, 0xE5)
COLOR_TEXT_DARK = RGBColor(0x1F, 0x29, 0x37)
COLOR_TEXT_MUTED = RGBColor(0x52, 0x60, 0x6D)
COLOR_WHITE = RGBColor(0xFF, 0xFF, 0xFF)
COLOR_ROW_ALT = RGBColor(0xF5, 0xF8, 0xFC)
MAX_ROWS_PER_SLIDE = 8
MAX_TABLE_SLIDES = 25


def style_run(
    run_obj: Any,
    text_content: str,
    font_size: int,
    text_color: RGBColor,
    is_bold: bool = False,
) -> None:
    run_obj.text = text_content
    run_obj.font.name = FONT_FAMILY
    run_obj.font.size = Pt(font_size)
    run_obj.font.bold = is_bold
    run_obj.font.color.rgb = text_color


def add_footer(slide: Any, page_number: int) -> None:
    footer_box = slide.shapes.add_textbox(Inches(11.2), Inches(6.98), Inches(1.43), Inches(0.32))
    text_frame = footer_box.text_frame
    text_frame.word_wrap = True
    paragraph = text_frame.paragraphs[0]
    paragraph.alignment = PP_ALIGN.RIGHT
    style_run(paragraph.add_run(), f"第 {page_number} 页", 10, COLOR_TEXT_MUTED)


def get_title_only_layout(presentation: Presentation) -> Any:
    if len(presentation.slide_layouts) > 5:
        return presentation.slide_layouts[5]
    return presentation.slide_layouts[0]


def configure_slide_title(
    slide: Any,
    heading_text: str,
    left_in: float,
    top_in: float,
    width_in: float,
    height_in: float,
    font_size: int,
) -> None:
    title_shape = slide.shapes.title
    if title_shape is None:
        title_shape = slide.shapes.add_textbox(
            Inches(left_in), Inches(top_in), Inches(width_in), Inches(height_in)
        )
    else:
        title_shape.left = Inches(left_in)
        title_shape.top = Inches(top_in)
        title_shape.width = Inches(width_in)
        title_shape.height = Inches(height_in)
    text_frame = title_shape.text_frame
    text_frame.clear()
    text_frame.word_wrap = True
    paragraph = text_frame.paragraphs[0]
    paragraph.alignment = PP_ALIGN.LEFT
    style_run(paragraph.add_run(), heading_text, font_size, COLOR_PRIMARY, is_bold=True)


def create_header_slide(presentation: Presentation, heading_text: str, page_number: int) -> Any:
    slide = presentation.slides.add_slide(get_title_only_layout(presentation))
    top_bar = slide.shapes.add_shape(
        MSO_SHAPE.RECTANGLE, Inches(0), Inches(0), Inches(13.333), Inches(0.12)
    )
    top_bar.fill.solid()
    top_bar.fill.fore_color.rgb = COLOR_PRIMARY
    top_bar.line.color.rgb = COLOR_PRIMARY

    configure_slide_title(slide, heading_text, 0.7, 0.28, 11.93, 0.74, 24)

    divider = slide.shapes.add_shape(
        MSO_SHAPE.RECTANGLE, Inches(0.7), Inches(1.12), Inches(11.93), Inches(0.03)
    )
    divider.fill.solid()
    divider.fill.fore_color.rgb = COLOR_CARD_BORDER
    divider.line.color.rgb = COLOR_CARD_BORDER

    add_footer(slide, page_number)
    return slide

def add_table_slides(
    presentation: Presentation,
    tables: list[dict[str, Any]],
    start_page: int,
) -> int:
    current_page = start_page
    added_table_slides = 0

    for table_spec in tables:
        if added_table_slides >= MAX_TABLE_SLIDES:
            break
        headers: list[str] = table_spec["headers"]
        all_rows: list[list[str]] = table_spec["rows"]
        col_count = len(headers)
        if col_count == 0 or not all_rows:
            continue

        total_chunks = (len(all_rows) + MAX_ROWS_PER_SLIDE - 1) // MAX_ROWS_PER_SLIDE
        for chunk_idx in range(total_chunks):
            if added_table_slides >= MAX_TABLE_SLIDES:
                break
            row_slice = all_rows[
                chunk_idx * MAX_ROWS_PER_SLIDE : (chunk_idx + 1) * MAX_ROWS_PER_SLIDE
            ]
            slide_heading = (
                f"{table_spec['title']}（第{chunk_idx + 1}页）"
                if total_chunks > 1
                else table_spec["title"]
            )
            slide = create_header_slide(presentation, slide_heading, current_page)
            current_page += 1
            added_table_slides += 1

            grid_rows = len(row_slice) + 1
            table_shape = slide.shapes.add_table(
                grid_rows,
                col_count,
                Inches(0.70),
                Inches(1.40),
                Inches(11.93),
                Inches(0.52 * grid_rows),
            )
            ppt_table = table_shape.table

            weights: list[int] = []
            for col_idx in range(col_count):
                max_chars = len(headers[col_idx])
                for data_row in row_slice:
                    if col_idx < len(data_row):
                        max_chars = max(max_chars, len(data_row[col_idx]))
                weights.append(max(4, min(26, max_chars)))
            weight_sum = sum(weights)
            total_emu = int(Inches(11.93))
            allocated_emu = 0
            for col_idx, weight_val in enumerate(weights):
                if col_idx == col_count - 1:
                    ppt_table.columns[col_idx].width = total_emu - allocated_emu
                else:
                    col_emu = int(total_emu * weight_val / weight_sum)
                    ppt_table.columns[col_idx].width = col_emu
                    allocated_emu += col_emu

            for col_idx, header_label in enumerate(headers):
                header_cell = ppt_table.cell(0, col_idx)
                header_cell.text = ""
                header_cell.vertical_anchor = MSO_ANCHOR.MIDDLE
                header_cell.fill.solid()
                header_cell.fill.fore_color.rgb = COLOR_PRIMARY
                header_frame = header_cell.text_frame
                header_frame.word_wrap = True
                header_para = header_frame.paragraphs[0]
                header_para.alignment = PP_ALIGN.CENTER
                style_run(header_para.add_run(), header_label, 13, COLOR_WHITE, is_bold=True)

            for data_idx, data_row in enumerate(row_slice):
                row_bg = COLOR_WHITE if data_idx % 2 == 0 else COLOR_ROW_ALT
                for col_idx in range(col_count):
                    cell_text = data_row[col_idx] if col_idx < len(data_row) else "-"
                    body_cell = ppt_table.cell(data_idx + 1, col_idx)
                    body_cell.text = ""
                    body_cell.vertical_anchor = MSO_ANCHOR.MIDDLE
                    body_cell.fill.solid()
                    body_cell.fill.fore_color.rgb = row_bg
                    body_frame = body_cell.text_frame
                    body_frame.word_wrap = True
                    body_para = body_frame.paragraphs[0]
                    body_para.alignment = PP_ALIGN.CENTER if col_idx == 0 else PP_ALIGN.LEFT
                    style_run(body_para.add_run(), cell_text, 12, COLOR_TEXT_DARK)

    return current_page


summary = json.loads((Path(os.environ["REACHAI_WORK_DIR"]) / "summary.json").read_text(encoding="utf-8"))
total = sum(Decimal(value) for value in summary.values())
output = Path(os.environ["REACHAI_OUTPUTS_DIR"])
presentation = Presentation()
presentation.slide_width = Inches(13.333)
presentation.slide_height = Inches(7.5)
table = {
    "title": f"部门汇总    合计 {total:,.2f} 元",
    "headers": ["部门", "金额（元）"],
    "rows": [[name, f"{Decimal(value):,.2f}"] for name, value in summary.items()],
}
add_table_slides(presentation, [table], 1)
presentation.save(output / "部门汇总.pptx")

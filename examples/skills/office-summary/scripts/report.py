import json
import os
import sys
from decimal import Decimal
from pathlib import Path

from docx import Document
from openpyxl import Workbook
from openpyxl.chart import BarChart, Reference
from openpyxl.styles import Font, PatternFill


def spreadsheet():
    book = Workbook()
    sheet = book.active
    sheet.title = "部门汇总"
    sheet.append(["部门", "金额（元）"])
    for name, amount in summary.items():
        sheet.append([name, Decimal(amount)])
    sheet.append(["合计", total])
    sheet.freeze_panes = "A2"
    sheet.column_dimensions["A"].width = 35
    sheet.column_dimensions["B"].width = 24
    for cell in sheet["B"][1:]:
        cell.number_format = '#,##0.00'
    for row in [sheet[1], sheet[sheet.max_row]]:
        for cell in row:
            cell.font = Font(color="FFFFFF", bold=True)
            cell.fill = PatternFill("solid", fgColor="155E75")
    chart = BarChart()
    chart.title = "部门金额（前十名，元）"
    last = min(11, len(summary) + 1)
    chart.add_data(Reference(sheet, min_col=2, min_row=1, max_row=last), titles_from_data=True)
    chart.set_categories(Reference(sheet, min_col=1, min_row=2, max_row=last))
    chart.legend = None
    sheet.add_chart(chart, "D2")
    book.save(output / "部门汇总.xlsx")


def report():
    document = Document()
    document.add_heading("部门金额汇总", 0)
    document.add_paragraph(f"本次共统计 {len(summary)} 个部门，合计 {total:,.2f} 元。")
    table = document.add_table(rows=1, cols=2)
    table.style = "Table Grid"
    table.rows[0].cells[0].text = "部门"
    table.rows[0].cells[1].text = "金额（元）"
    for name, amount in summary.items():
        cells = table.add_row().cells
        cells[0].text = name
        cells[1].text = f"{Decimal(amount):,.2f}"
    document.save(output / "部门报告.docx")


summary = json.loads((Path(os.environ["REACHAI_WORK_DIR"]) / "summary.json").read_text(encoding="utf-8"))
total = sum(Decimal(value) for value in summary.values())
output = Path(os.environ["REACHAI_OUTPUTS_DIR"])
formats = set(sys.argv[1:] or ["xlsx", "docx"])
if not formats.issubset({"xlsx", "docx"}):
    raise ValueError("仅支持 xlsx 或 docx")
if "xlsx" in formats:
    spreadsheet()
if "docx" in formats:
    report()

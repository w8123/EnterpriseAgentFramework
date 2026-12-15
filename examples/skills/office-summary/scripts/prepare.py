import json
import os
from decimal import Decimal, InvalidOperation
from pathlib import Path
from zipfile import ZipFile

from openpyxl import load_workbook


def collect():
    sources = [item for item in Path(os.environ["REACHAI_INPUTS_DIR"]).iterdir() if item.suffix.lower() == ".xlsx"]
    if len(sources) != 1:
        raise ValueError("请只选择一份 Excel 原始表格")
    with ZipFile(sources[0]) as archive:
        if sum(item.file_size for item in archive.infolist()) > 32 * 1024 * 1024:
            raise ValueError("表格解压后超过 32 MiB")
    book = load_workbook(sources[0], read_only=True, data_only=False, keep_links=False)
    try:
        sheet = book.worksheets[0]
        if (sheet.max_row or 0) > 50001 or (sheet.max_column or 0) > 256:
            raise ValueError("请将原表控制在 5 万行、256 列以内")
        rows = sheet.iter_rows(values_only=True, max_col=256)
        headers = [str(value).strip() for value in next(rows, ())]
        if headers.count("部门") != 1 or headers.count("金额") != 1:
            raise ValueError("表头必须各有一列部门和金额")
        totals = {}
        for number, row in enumerate(rows, 2):
            if number > 50001:
                raise ValueError("原始数据超过 5 万行")
            if all(value is None for value in row):
                continue
            department = str(row[headers.index("部门")] or "").strip()
            if not department or len(department) > 60 or department.startswith("="):
                raise ValueError(f"第{number}行部门无效")
            try:
                amount = Decimal(str(row[headers.index("金额")]))
                if not amount.is_finite() or abs(amount) >= 10**12 or amount != amount.quantize(Decimal("0.01")):
                    raise InvalidOperation
            except InvalidOperation:
                raise ValueError(f"第{number}行金额应为至多两位小数的数值") from None
            totals[department] = totals.get(department, Decimal(0)) + amount
        if not totals or len(totals) > 200:
            raise ValueError("表格需包含 1 至 200 个部门")
        if sum(abs(value) for value in totals.values()) >= 10**13:
            raise ValueError("汇总数值超出表格精度范围")
        return {name: f"{amount:.2f}" for name, amount in sorted(totals.items(), key=lambda item: -item[1])}
    finally:
        book.close()


summary = collect()
target = Path(os.environ["REACHAI_WORK_DIR"]) / "summary.json"
target.write_text(json.dumps(summary, ensure_ascii=False), encoding="utf-8")
print(f"已汇总 {len(summary)} 个部门")

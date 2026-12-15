"""One approved CSV in, a structured summary and a downloadable report out."""
import csv
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
import json
import os
from pathlib import Path
import sys


def amount(text):
    value = Decimal(text.strip())
    if not value.is_finite() or value < 0 or value > 10**14 or value.as_tuple().exponent < -2:
        raise ValueError("金额须为非负数，最多保留两位小数")
    return value


def report():
    files = list(Path(os.environ["REACHAI_INPUTS_DIR"]).glob("*.csv"))
    if len(files) != 1:
        raise ValueError("请选择一份销售明细 CSV")
    departments = set()
    rows = []
    current = previous = Decimal(0)
    with files[0].open(encoding="utf-8-sig", newline="") as source:
        reader = csv.reader(source, strict=True)
        if next(reader, []) != ["部门", "本月", "去年同期"]:
            raise ValueError("表头应为 部门,本月,去年同期")
        for line, row in enumerate(reader, 2):
            if len(row) != 3 or line > 201:
                raise ValueError("请提供 1 至 200 行数据，每行三列")
            department = row[0].strip()
            if not department or len(department) > 64 or department in departments or not department[0].isalnum():
                raise ValueError(f"第 {line} 行部门名称无效或重复")
            departments.add(department)
            now, last = amount(row[1]), amount(row[2])
            if not last:
                raise ValueError(f"第 {line} 行去年同期须大于零")
            growth = ((now - last) * 100 / last).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
            rows.append((department, now, last, growth))
            current += now
            previous += last
    if not rows:
        raise ValueError("请提供至少一个部门的销售数据")
    output = Path(os.environ["REACHAI_OUTPUTS_DIR"]) / "经营月报.csv"
    with output.open("w", encoding="utf-8-sig", newline="") as target:
        writer = csv.writer(target)
        writer.writerow(["部门", "本月", "去年同期", "同比增长"])
        writer.writerows((name, now, last, f"{growth}%") for name, now, last, growth in rows)
    print(json.dumps({"summary": {"total": float(current), "previous": float(previous),
          "departments": [{"name": name, "growth": float(growth)} for name, _, _, growth in rows]}}))


if __name__ == "__main__":
    try:
        report()
    except (KeyError, InvalidOperation, csv.Error, ValueError) as error:
        sys.exit(str(error) if isinstance(error, ValueError) and not isinstance(error, UnicodeError)
                 else "请检查文件工作区、CSV 编码和金额格式")

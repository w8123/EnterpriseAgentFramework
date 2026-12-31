"""Run selected ReachAI service tests and reconcile this run's Surefire XML with the business catalog."""

import argparse
from collections import Counter
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import uuid
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
CATALOG = Path(__file__).with_name("business-scenarios.json")


def unique(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate catalog key: {key}")
        result[key] = value
    return result


def catalog(path=CATALOG):
    groups = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique)
    result = {}
    for cls, spec in groups.items():
        if not re.fullmatch(r"\w+Test", cls) or not spec["cases"] or not spec["area"].strip():
            raise ValueError(f"invalid test group: {cls}")
        for method, title in spec["cases"].items():
            if not re.fullmatch(r"\w+(?:\(boolean\)\[\d+\])?", method) or not title.strip():
                raise ValueError(f"invalid scenario: {cls}#{method}")
            result[f"{cls}#{method}"] = {"area": spec["area"], "title": title}
    if not result:
        raise ValueError("empty catalog")
    return result


def reconcile(root, run, selected):
    """A different run, a skipped test or an ambiguous binding must never count as success."""
    seen = {}
    for file in (file for parent in ("services", "shared")
                 for file in (root / parent).glob(f"*/target/surefire-reports/TEST-*-{run}.xml")):
        for test in ET.parse(file).iter("testcase"):
            cls = test.attrib["classname"].removesuffix(f"({run})").rsplit(".", 1)[-1]
            key = f"{cls}#{test.attrib['name']}"
            if key not in selected:
                continue
            status = next((tag for tag in ("failure", "error", "skipped") if test.find(tag) is not None), "passed")
            seen[key] = {"status": "ambiguous" if key in seen else status,
                         "xml": file.relative_to(root).as_posix(), "seconds": float(test.get("time", 0))}
    return [{"id": key, **spec, **seen.get(key, {"status": "missing"})} for key, spec in selected.items()]


def summarize(out, run, code, rows):
    counts = dict(Counter(row["status"] for row in rows))
    ok = bool(rows) and code == 0 and counts.get("passed", 0) == len(rows)
    report = {"run": run, "mavenExit": code, "passed": ok, "total": len(rows), "counts": counts, "results": rows}
    (out / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    lines = ["# ReachAI 业务回归", "", "隔离数据与服务测试。每个场景绑定一个测试方法，未覆盖真实企业环境。", "",
             f"运行 {run} · Maven 退出码 {code} · 通过 {counts.get('passed', 0)}/{len(rows)}",
             "", "| 业务 | 验收条件 | 结果 | 测试 |", "| --- | --- | --- | --- |"]
    for row in rows:
        lines.append(f"| {row['area']} | {row['title']} | {row['status']} | `{row['id']}` |")
    (out / "report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    return ok


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--only", help="select by substring of area, title, test class or method")
    parser.add_argument("--out", type=Path, help="new output directory")
    parser.add_argument("--offline", action="store_true", help="require Maven dependencies in the local cache")
    parser.add_argument("--list", action="store_true", help="print matches without running Maven")
    args = parser.parse_args()
    selected = {key: item for key, item in catalog().items()
                if not args.only or args.only.casefold() in " ".join([key, *item.values()]).casefold()}
    if not selected:
        parser.error("no scenarios matched")
    if args.list:
        for key, item in selected.items():
            print(item["area"], item["title"], key)
        return 0
    mvn = shutil.which("mvn")
    if not mvn:
        parser.error("Maven not found")
    run = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + "-" + uuid.uuid4().hex[:10]
    out = (args.out or ROOT / "output" / "business-eval" / run).resolve()
    out.mkdir(parents=True, exist_ok=False)
    classes = sorted({key.split("#")[0] for key in selected})
    cmd = [mvn, *(["-o"] if args.offline else []), "-fae", "-pl", ":reachai-runtime-service", "-am",
           "-Dtest=" + ",".join(classes), "-Dsurefire.failIfNoSpecifiedTests=false",
           "-Dsurefire.reportNameSuffix=" + run, "test"]
    with (out / "maven.log").open("wb") as log:
        code = subprocess.run(cmd, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, check=False).returncode
    rows = reconcile(ROOT, run, selected)
    ok = summarize(out, run, code, rows)
    print(out, dict(Counter(row["status"] for row in rows)), "Maven", code)
    return int(not ok)


if __name__ == "__main__":
    raise SystemExit(main())

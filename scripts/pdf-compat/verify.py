"""Offline, read-only corpus test. Supply a directory of the published files in fixtures.json."""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
WORKER = HERE.parents[1] / "services/reachai-document-service/src/main/resources/pdf/worker.py"


def call(data, request):
    with tempfile.TemporaryDirectory(prefix="reachai-pdf-test-") as temp:
        base = Path(temp)
        (base / "source.pdf").write_bytes(data)
        (base / "request.json").write_text(json.dumps(request), "utf8")
        subprocess.run([sys.executable, "-I", "-B", str(WORKER)], cwd=base, check=True, timeout=28)
        result = json.loads((base / "result.json").read_text("utf8"))
        if request["op"] == "edit" and "error" not in result:
            assert result["proof"] and result["before"] != result["after"]
            assert result["offset"] <= 0.5 and 0 < (base / "edited.pdf").stat().st_size <= 8 * 1024 * 1024
        return result


def run(folder, long_docs=False):
    fixtures = json.loads((HERE / "fixtures.json").read_text("utf8"))
    if long_docs:
        fixtures["sources"].update(fixtures["longSources"])
        fixtures["cases"].extend(fixtures["longCases"])
    documents = {}
    for name, src in fixtures["sources"].items():
        data = (folder / (name + ".pdf")).read_bytes()
        if hashlib.sha256(data).hexdigest() != src["sha256"]:
            raise ValueError("Wrong fixture: " + name)
        inspected = call(data, dict(op="inspect"))
        if "error" in inspected:
            raise ValueError(name + " " + inspected["error"])
        documents[name] = (data, inspected["blocks"])
    failed = []
    accepted = []
    for i, (name, page, old, new, nth, expectation) in enumerate(fixtures["cases"], 1):
        data, blocks = documents[name]
        block = blocks[page - 1]
        text = block["text"]
        offset = list(re.finditer(re.escape(old), text))[nth].start()
        start = len(text[:offset].encode("utf-16-le")) // 2
        anchor = dict(blockId=block["id"], start=start, end=start + len(old.encode("utf-16-le"))//2, quote=old)
        result = call(data, dict(op="edit", page=page, anchor=anchor, replacement=new))
        error = result.get("error", "")
        # Poppler can differ in antialiasing between builds. Never permit a collision.
        if expectation == "框外":
            ok = not error or "选区外" in error
        elif expectation == "拦截框外变化":
            ok = "选区外" in error
        elif expectation == "越界":
            ok = any(reason in error for reason in ("表格边线", "相邻内容重叠", "保存后回读"))
        elif expectation == "重叠":
            ok = "重叠" in error
        else:
            ok = not error
        if not error:
            ok = ok and result["text"] == text[:offset] + new + text[offset+len(old):]
            ok = ok and abs(result["resultSize"] - result["size"]) <= 0.2
            accepted.append(result)
        info = error or (f"通过  {result['font']} {result['size']} pt → "
                         f"{result['resultFont']} {result['resultSize']} pt  偏移 {result['offset']} pt"
                         + ("  补字" if result["embedded"] else ""))
        print(f"{i:02} {name} P{page} {old} → {new}  {info}", flush=True)
        if not ok:
            failed.append(i)
    print(f"合计 {len(fixtures['cases'])} 组，允许 {len(accepted)} 组，"
          f"其中补字 {sum(bool(r['embedded']) for r in accepted)} 组，"
          f"最大起点偏移 {max((r['offset'] for r in accepted), default=0)} pt，"
          f"拦截 {len(fixtures['cases']) - len(accepted)} 组。")
    if failed:
        raise SystemExit("Unexpected results: " + str(failed))


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf8")
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--long", action="store_true", help="Also verify image tables and the 231/276-page reports.")
    args = parser.parse_args()
    run(args.folder.resolve(strict=True), args.long)

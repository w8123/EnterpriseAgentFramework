"""Compare the same input under two builds and fail closed on incomplete evidence."""

import hashlib
import json
import re
import subprocess
from pathlib import Path
from zipfile import ZipFile

from lxml import etree as ET

WORK = Path(__file__).resolve().parent / ".work"
W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
TAGS = (
    "sectPr",
    "headerReference",
    "footerReference",
    "tbl",
    "gridSpan",
    "vMerge",
    "sdt",
    "bookmarkStart",
    "fldSimple",
    "ins",
    "del",
    "commentRangeStart",
    "tblHeader",
)


def require(ok, msg):
    if not ok:
        raise ValueError(msg)


def digest(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def rows(name):
    data = (WORK / (name + ".jsonl")).read_text(encoding="utf8").splitlines()
    result = {x["name"]: x for x in map(json.loads, data)}
    require(len(result) == len(data), f"Duplicate rows in {name}")
    return result


def text(root):
    return "".join(elem.text or "" for elem in root.iter(W + "t"))


def document(path, part="document"):
    with ZipFile(path) as z:
        return ET.fromstring(
            z.read("word/" + part + ".xml"),
            ET.XMLParser(resolve_entities=False, no_network=True),
        )


def signature(root):
    return {tag: len(list(root.iter(W + tag))) for tag in TAGS}


def clean(s):
    # Compare pagination independently of whitespace inserted by PDF extraction.
    return re.sub(r"[\s\u200b\u00ad\ufeff]+", "", s)


def reference(path):
    raw = subprocess.check_output(
        ["pdftotext", "-raw", "-enc", "UTF-8", str(path), "-"]
    ).decode("utf8")
    return [clean(page) for page in raw.rstrip("\f").split("\f")]


def same_pages(name, variant, pages):
    lines = json.loads((WORK / variant / (name + ".json")).read_text(encoding="utf8"))
    actual = [clean("".join(page)) for page in lines]
    # Strict comparison. WPS also prints header/footer, generated numbers and review balloons.
    return sum(x == y for x, y in zip(actual, pages))


def check_decorations(name, reference_pages):
    layers = json.loads(
        (WORK / "patched" / (name + "-layers.json")).read_text(encoding="utf8")
    )
    require(len(layers) == len(reference_pages), name + " incomplete markers")
    for i, (layer, actual) in enumerate(zip(layers, reference_pages)):
        rendered = clean("".join(layer["furniture"] + layer["labelled"]))
        require(
            rendered and actual.startswith(rendered), name + " list/header/footer text"
        )
        remainder = actual[len(rendered) :]
        # WPS prints a deletion balloon outside the visible final text of the first page.
        if name == "mix" and i == 0:
            src = document(WORK / "input/mix.docx")
            deletion = src.find(".//" + W + "del")
            require(
                deletion is not None
                and deletion.find(W + "r/" + W + "delText").text in remainder
                and deletion.get(W + "author") in remainder,
                "Unverified WPS revision",
            )
        else:
            require(not remainder, name + " extra text")
    return len(layers)


def check_edits():
    edits = rows("wps-edit")
    baseline = rows("pixels-input")
    rendered = rows("pixels-edit")
    changes = {}
    for key in edits:
        if not key.endswith("-edit"):
            continue
        orig = "one" if key == "one-fixed-edit" else key[:-5]
        before = baseline[orig]["hashes"]
        after = rendered[key]["hashes"]
        require(
            edits[key]["pdfHash"]
            == rendered[key]["pdfHash"]
            == digest(WORK / "pdf-edit" / (key + ".pdf")),
            key + " stale PDF",
        )
        require(len(before) == len(after) == edits[key]["pages"], key + " page count")
        changes[key] = [i + 1 for i, (x, y) in enumerate(zip(before, after)) if x != y]
        if key != "one-edit":
            target = 1 if key == "one-fixed-edit" else len(before)
            require(changes[key] == [target], key + " unrelated pages changed")
    print("edited page numbers", changes)
    (WORK / "edit-pages.json").write_text(
        json.dumps(changes, indent=2), encoding="utf8"
    )

    def verify(name):
        path = WORK / "edit" / (name + ".docx")
        require(
            digest(path) == edits[name]["sha256"] and not edits[name].get("error"), name
        )
        return document(path)

    for name, mark in {
        "many": "2100款",
        "wide": "1900款",
        "long1800": "1800款",
        "rows100": "验收记录099",
        "blockcc": "XT-7777",
        "one": "0001款",
    }.items():
        original = document(WORK / "input" / (name + ".docx"))
        changed = verify(name + "-edit")
        require(
            text(original).count(mark) == 1
            and text(original).replace(mark, "LOCAL-QA") == text(changed),
            name,
        )
        require(signature(changed) == signature(original), name + "-structure")

    require(
        text(verify("one-fixed-edit"))
        == text(document(WORK / "input/one.docx")).replace("0001款", "0002款"),
        "equal-width edit",
    )
    original = document(WORK / "input/mix.docx")
    for name, percent, n in [
        ("review", "30%", 4),
        ("accept", "30%", 2),
        ("reject", "40%", 2),
    ]:
        root = verify(name)
        require(text(original).replace("40%", percent) == text(root), name + "-body")
        require(
            edits[name]["revisions"] == n
            and edits[name]["comments"] == 2
            and edits[name]["header"]
            and edits[name]["sections"] == 2
            and edits[name]["fields"] == 1,
            name + "-WPS",
        )
        require(
            any(x.get(W + "author") == "审阅人" for x in root.iter(W + "ins")),
            name + "-history",
        )
        require(
            root.find(".//" + W + "tbl//" + W + "tbl//" + W + "commentRangeStart")
            is not None,
            name + "-anchor",
        )
        comments = document(WORK / "edit" / (name + ".docx"), "comments")
        require(
            "请复核嵌套明细。" in text(comments)
            and "请确认签收部门。" in text(comments),
            name + "-comments",
        )
        run = next(r for r in root.iter(W + "r") if text(r) == percent)
        require(
            all(
                run.find(W + "rPr/" + W + key) is not None
                for key in ["u", "b", "color"]
            ),
            name + "-style",
        )
    return edits


def audit():
    names = json.loads((WORK / "manifest.json").read_text(encoding="utf8"))
    require(len(names) == 48, "Incomplete manifest")
    files = {
        k: rows(k)
        for k in (
            "upstream",
            "patched",
            "wps-input",
            "wps-patched",
            "pixels-input",
            "pixels-patched",
        )
    }
    for k, r in files.items():
        require(r.keys() == names.keys(), k + " incomplete")
    results = []
    build = json.loads((WORK / "build.json").read_text(encoding="utf8"))
    require(
        build["patch"] == digest(WORK.parent / "windows-cjk.patch"),
        "Source patch changed after build",
    )
    require(
        build.get("textboxPatch") == digest(WORK.parent / "textbox-selection.patch"),
        "Text box patch changed after build",
    )
    if build.get("profile") == "wps":
        require(
            build["opticalPatch"] == digest(WORK.parent / "wps-cjk-optical.patch"),
            "WPS optical patch changed after build",
        )
    for name, face in names.items():
        u, p, w, e, before, after = [d[name] for d in files.values()]
        file = name + ".docx"
        orig = WORK / "input" / file
        out = WORK / "patched" / file
        require(
            digest(orig) == w["sha256"] == u["sha256"] == p["sha256"],
            name + " stale input",
        )
        require(
            e["sha256"] == p["outHash"] == digest(out)
            and u["outHash"] == digest(WORK / "upstream" / file),
            name + " stale output",
        )
        require(
            u["fonts"] == p["fonts"] and p["chrome"] == u["chrome"],
            name + " inconsistent browser or fonts",
        )
        for row in (u, p, w, e):
            require(
                not row.get("error")
                and not row.get("errors")
                and not row.get("missing"),
                name + " layout error",
            )
        pdf = WORK / "pdf-input" / (name + ".pdf")
        require(
            digest(pdf) == before["pdfHash"] == w["pdfHash"]
            and digest(WORK / "pdf-patched" / pdf.name)
            == after["pdfHash"]
            == e["pdfHash"],
            name + " stale PDFs",
        )
        pages = reference(pdf)
        require(
            len(pages) == w["pages"] == len(before["hashes"])
            and len(after["hashes"]) == e["pages"],
            name + " incomplete PDF",
        )
        original = document(orig)
        final = document(out)
        decorations = (
            check_decorations(name, pages) if name in ("mix", "case-numbering") else 0
        )
        results.append(
            dict(
                supplement=decorations,
                name=name,
                face=face,
                desktop=w["pages"],
                base=u["pages"],
                patched=p["pages"],
                reopen=e["pages"],
                baseText=same_pages(name, "upstream", pages),
                patchedText=same_pages(name, "patched", pages),
                raster=sum(a == b for a, b in zip(before["hashes"], after["hashes"])),
                firstHeight=[u["firstHeightPt"], p["firstHeightPt"]],
                sameBytes=p["outHash"] == u["outHash"],
                text=text(original) == text(final),
                structure=signature(original) == signature(final),
                desktopStructure=all(
                    w[k] == e[k]
                    for k in (
                        "comments",
                        "revisions",
                        "fields",
                        "sections",
                        "tables",
                        "header",
                    )
                ),
            )
        )
    return results


if __name__ == "__main__":
    res = audit()
    edits = check_edits()
    for name in ("base", "patched", "reopen", "baseText", "patchedText", "raster"):
        print(
            name,
            sum(x[name] for x in res),
            sum(x[name] == x["desktop"] for x in res),
            "of",
            len(res),
        )
    for name in ("text", "structure", "desktopStructure", "sameBytes"):
        print(name, [x["name"] for x in res if not x[name]])
    print(
        "strict page text differences",
        [x["name"] for x in res if x["patchedText"] != x["desktop"]],
    )
    print("edits", len(edits))
    (WORK / "results.json").write_text(
        json.dumps(res, ensure_ascii=False, indent=2), encoding="utf8"
    )
    for x in res:
        require(
            x["patched"] == x["desktop"] == x["reopen"] == x["raster"],
            x["name"] + " layout changed",
        )
        require(
            x["text"] and x["structure"] and x["desktopStructure"] and x["sameBytes"],
            x["name"] + " content changed",
        )
        if x["name"] not in ("mix", "case-numbering"):
            require(
                x["patchedText"] == x["desktop"], x["name"] + " text on different page"
            )

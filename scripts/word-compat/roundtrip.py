"""Local-only corpus runner. Outputs include private copies: always use a fresh, private directory."""

import argparse
from collections import Counter
from itertools import zip_longest
import json
from pathlib import Path
import re
import shutil
import unicodedata
from zipfile import ZipFile

from check import W, digest, document, reference, require, signature, text
from raster import raster


def preflight(path):
    """Fail closed on active packages before opening trusted local copies in desktop software."""
    from lxml import etree as et

    fonts = {}
    with ZipFile(path) as archive:
        entries = archive.infolist()
        require(
            len(entries) <= 1000 and sum(e.file_size for e in entries) <= 64 << 20,
            "Package limit",
        )
        names = {e.filename.lower() for e in entries}
        require(len(entries) == len(names), "Ambiguous archive")
        for info in entries:
            name = info.filename.lower()
            require(
                not re.search(
                    r"(?:vba|activex|embeddings|_xmlsignatures|afchunk)", name
                ),
                "Active package",
            )
            if not name.endswith((".xml", ".rels")):
                continue
            data = archive.read(info)
            root = et.fromstring(
                data, et.XMLParser(resolve_entities=False, no_network=True)
            )
            require(not root.getroottree().docinfo.doctype, "Unexpected doctype")
            if name.endswith(".rels"):
                require(
                    not any(
                        e.get("TargetMode", "").lower() == "external" for e in root
                    ),
                    "External target",
                )
            if name == "[content_types].xml":
                require(b"macroenabled" not in data.lower(), "Macro package")
            if not name.startswith("word/"):
                continue
            codes = "".join(e.text or "" for e in root.iter(W + "instrText"))
            codes += " ".join(
                e.get(W + "instr", "") for e in root.iter(W + "fldSimple")
            )
            require(
                not re.search(
                    r"DDE|INCLUDETEXT|INCLUDEPICTURE|\bLINK\b|DATABASE", codes, re.I
                ),
                "External field",
            )
            if name in ("word/document.xml", "word/styles.xml"):
                for e in root.iter(W + "rFonts"):
                    for key in ("ascii", "eastAsia", "hAnsi", "cs"):
                        if value := e.get(W + key):
                            fonts[value] = True
    return fonts


def prepare(source, root):
    source = source.resolve(strict=True)
    require(
        source.is_dir() and not root.resolve().is_relative_to(source),
        "Use a separate output directory",
    )
    cases = sorted(
        (
            p
            for p in source.rglob("*")
            if p.suffix.lower() == ".docx"
            and not p.name.startswith("~$")
            and not p.is_symlink()
            and p.is_file()
            and p.resolve().is_relative_to(source)
        ),
        key=lambda p: (p.stat().st_size, p.name),
    )
    require(cases, "No DOCX inputs")
    folder = root / "input"
    folder.mkdir(parents=True, exist_ok=False)
    manifest = {}
    for number, original in enumerate(cases, 1):
        name = f"c{number:02}"
        path = folder / (name + ".docx")
        sha = digest(original)
        shutil.copyfile(original, path)
        require(sha == digest(path) == digest(original), f"{name}: copy failed")
        manifest[name] = dict(sha256=sha, fonts=preflight(path))
    (root / "manifest.json").write_text(json.dumps(manifest), encoding="utf8")


def normalize(page):
    return re.sub(r"[\s\u200b\u00ad\ufeff]+", "", unicodedata.normalize("NFKC", page))


def positions(pages, length=12):
    # Count only unique substrings. Never assign a repeated clause to the first match.
    index = {}
    for page_number, page in enumerate(pages, 1):
        value = normalize(page)
        for i in range(len(value) - length + 1):
            key = value[i : i + length]
            index[key] = page_number if key not in index else None
    return {s: p for s, p in index.items() if p is not None}


def alignment(desktop, browser):
    a, b = positions(desktop), positions(browser)
    keys = a.keys() & b.keys()
    shifts = Counter(b[k] - a[k] for k in keys)
    return dict(
        matched=len(keys),
        same=shifts[0],
        uniqueDesktop=len(a),
        uniqueBrowser=len(b),
        coveredPages=len({a[k] for k in keys}),
        shiftedFrom=sorted({a[k] for k in keys if b[k] != a[k]}),
    )


def historical(root):
    return Counter(
        (el.tag, el.get(W + "author"), el.get(W + "date"), "".join(el.itertext()))
        for el in root.iter()
        if el.tag in REVISION_TAGS
    )


REVISION_TAGS = {
    W + k
    for k in (
        "ins",
        "del",
        "moveFrom",
        "moveTo",
        "pPrChange",
        "rPrChange",
        "tblPrChange",
    )
}


def media(path):
    with ZipFile(path) as z:
        return {
            key: z.read(key) for key in z.namelist() if key.startswith("word/media/")
        }


def compare_case(root, name, case, baseline, edited):
    src, dst = [root / variant / (name + ".docx") for variant in ("input", "edit")]
    stats = json.loads((root / "edit" / (name + ".stats.json")).read_text("utf8"))
    require(
        stats["id"] == name and stats["step"] == "done" and stats["untouched"],
        "SDK failed",
    )
    require(
        digest(src)
        == stats["sha256"]
        == baseline["sha256"]
        == case.get("sha256", stats["sha256"]),
        "Stale input",
    )
    require(digest(dst) == stats["outHash"] == edited["sha256"], "Stale export")
    pages = root / "edit" / (name + ".pages.json")
    require(digest(pages) == stats["pageHash"], "Stale layout")
    screen = json.loads(pages.read_text("utf8"))
    a, b = document(src), document(dst)
    x, y = text(a), text(b)
    replacements = [right for left, right in zip(x, y) if left != right]
    expected = "8" if name.startswith("long-") else "测"
    # A change in an AlternateContent choice can be mirrored in its VML fallback.
    require(
        len(x) == len(y) and replacements in ([expected], [expected, expected]),
        "Unexpected text delta",
    )
    if len(replacements) == 2:

        def primary(node):
            return "".join(
                t.text or ""
                for t in node.iter(W + "t")
                if not any(p.tag.endswith("}Fallback") for p in t.iterancestors())
            )

        u, v = primary(a), primary(b)
        require(
            len(u) == len(v) and sum(c != d for c, d in zip(u, v)) == 1,
            "Multiple main text changes",
        )
    require(
        signature(a) == signature(b)
        and historical(a) == historical(b)
        and media(src) == media(dst),
        "Structure, history or media changed",
    )
    for key in ("sections", "tables", "comments", "fields", "revisions"):
        require(baseline[key] == edited[key], f"{key} changed")
    pdf = root / "pdf-input" / (name + ".pdf")
    after = root / "pdf-edit" / (name + ".pdf")
    original = raster(pdf, baseline["pdfHash"])
    saved = raster(after, edited["pdfHash"])
    total = len(original)
    require(
        total
        == len(saved)
        == baseline["pages"]
        == edited["pages"]
        == len(screen)
        == stats["pages"]
        == stats["reopenedPages"]
        == case.get("pages", total),
        "Page count mismatch",
    )
    changed = [i for i, (p, q) in enumerate(zip(original, saved), 1) if p != q]
    old_pages, new_pages = reference(pdf), reference(after)
    changed_text = [
        i for i, (p, q) in enumerate(zip_longest(old_pages, new_pages), 1) if p != q
    ]
    require(
        len(changed) == 1 and changed == changed_text, "Unexpected desktop page changes"
    )
    metrics = alignment(old_pages, screen)
    require(metrics["matched"] > 0, "No unique matching text")
    if name.startswith("long-"):
        for i, (p, q) in enumerate(zip(old_pages, screen, strict=True), 1):
            tag = f"RC-P{i:04}"
            require(tag in normalize(p) and tag in normalize(q), "Wrong page marker")
    return {
        **{
            k: stats[k]
            for k in ("pages", "blocks", "openMs", "editMs", "saveMs", "reopenMs")
        },
        "changedPages": changed,
        "alignment": metrics,
    }


def verify(root, manifest):
    bundle = (
        Path(__file__).resolve().parents[2]
        / "ai-admin-front"
        / "dist-sdk"
        / "documents"
        / "reachai-documents.umd.js"
    )
    expected_sdk = digest(bundle)

    def read(variant):
        rows = (root / f"wps-{variant}.jsonl").read_text("utf8").splitlines()
        items = {row["name"]: row for row in map(json.loads, rows)}
        require(
            len(items) == len(rows) and items.keys() == manifest.keys(),
            "Incomplete desktop evidence",
        )
        return items

    before, after = read("input"), read("edit")
    output = {}
    for name, case in manifest.items():
        try:
            stats = json.loads(
                (root / "edit" / (name + ".stats.json")).read_text("utf8")
            )
            require(stats["sdk"] == expected_sdk, "Rebuild or rerun the SDK probe")
            output[name] = compare_case(root, name, case, before[name], after[name])
        except (KeyError, ValueError, OSError) as err:
            output[name] = {
                "error": str(err) if isinstance(err, ValueError) else type(err).__name__
            }
        print(name, output[name])
    (root / "report.json").write_text(json.dumps(output, indent=2), encoding="utf8")
    if any("error" in v for v in output.values()):
        raise SystemExit(1)
    if any(v["alignment"]["shiftedFrom"] for v in output.values()):
        raise SystemExit(2)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("root", type=Path)
    action = parser.add_mutually_exclusive_group()
    action.add_argument("--prepare", type=Path, metavar="TRUSTED_DOCX_DIR")
    action.add_argument("--preflight", choices=("input", "edit"))
    args = parser.parse_args()
    if args.prepare:
        prepare(args.prepare, args.root)
    else:
        cases = json.loads((args.root / "manifest.json").read_text("utf8"))
        require(
            cases and all(re.fullmatch("[a-z0-9-]+", n) for n in cases),
            "Invalid manifest",
        )
        if args.preflight:
            for n in cases:
                preflight(args.root / args.preflight / (n + ".docx"))
        else:
            verify(args.root, cases)

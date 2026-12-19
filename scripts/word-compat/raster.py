"""Hash WPS PDF rasters at 72 dpi. Strict equality, one digest per page."""

import hashlib
import json
from pathlib import Path

import pypdfium2 as pdf

WORK = Path(__file__).resolve().parent / ".work"


def raster(filename, expected):
    if hashlib.sha256(filename.read_bytes()).hexdigest() != expected:
        raise ValueError(f"Unexpected PDF content for {filename.name}")
    hashes = []
    with pdf.PdfDocument(filename) as doc:
        for page in doc:
            bitmap = page.render(scale=1)
            h = hashlib.sha256(f"{bitmap.width},{bitmap.height}:".encode())
            h.update(bytes(bitmap.buffer))
            hashes.append(h.hexdigest())
            bitmap.close()
            page.close()
    return hashes


if __name__ == "__main__":
    for variant in ("input", "patched", "edit"):
        records = (WORK / f"wps-{variant}.jsonl").read_text(encoding="utf8")
        with (WORK / f"pixels-{variant}.jsonl").open("w", encoding="utf8") as log:
            for record in records.splitlines():
                r = json.loads(record)
                name = r["name"]
                hashes = raster(WORK / f"pdf-{variant}" / (name + ".pdf"), r["pdfHash"])
                print(
                    json.dumps(dict(name=name, hashes=hashes, pdfHash=r["pdfHash"])),
                    file=log,
                    flush=True,
                )
                print(variant, name, len(hashes), flush=True)

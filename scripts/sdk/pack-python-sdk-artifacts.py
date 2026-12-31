"""Build and verify the exact Python SDK wheel distributed by Control."""
import hashlib
import base64
import csv
import io
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "sdks/python"
OUTPUT = ROOT / "services/reachai-control-service/src/main/resources/ai-assist/artifacts/python-sdk"
VERSION = re.search(r'^version = "(\d+\.\d+\.\d+)"$', (SOURCE / 'pyproject.toml').read_text(encoding='utf-8'), re.M)[1]
NAME = f"reachai_fastapi-{VERSION}-py3-none-any.whl"
DIST = f"reachai_fastapi-{VERSION}.dist-info"
METADATA = SOURCE / "wheel-metadata"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def inputs():
    return [SOURCE / "pyproject.toml", SOURCE / "LICENSE", *sorted((SOURCE / "src").rglob("*.py"))]


def source_digest():
    h = hashlib.sha256()
    for path in inputs():
        data = path.read_bytes()
        if b"\r\n" in data:
            raise ValueError(f"Python SDK source must use LF line endings: {path}")
        h.update(f"{path.relative_to(SOURCE).as_posix()}\0{digest(data)}\0{len(data)}\n".encode())
    data = Path(__file__).read_bytes().replace(b"\r\n", b"\n")
    h.update(f"@pack-script\0{digest(data)}\0{len(data)}\n".encode())
    return h.hexdigest()


def assemble(records):
    """Use the same ZIP writer for both the setuptools build and an offline Maven checkout."""
    records = dict(records)
    # WHEEL is a list of headers. Keep one newline in the text file and
    # terminate the header block with an empty line in the archive.
    records[f"{DIST}/WHEEL"] += b"\n"
    record_name = f"{DIST}/RECORD"
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as dst:
        record = io.StringIO(newline="")
        writer = csv.writer(record, lineterminator="\n")
        for name, data in sorted(records.items()):
            encoded = base64.urlsafe_b64encode(hashlib.sha256(data).digest()).rstrip(b"=").decode()
            writer.writerow((name, "sha256=" + encoded, len(data)))
        writer.writerow((record_name, "", ""))
        records[record_name] = record.getvalue().encode("utf-8")
        for name, data in sorted(records.items()):
            entry = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            entry.compress_type = zipfile.ZIP_STORED
            dst.writestr(entry, data)
    return buf.getvalue()


def from_checkout():
    records = {p.relative_to(SOURCE / "src").as_posix(): p.read_bytes()
               for p in inputs() if p.suffix == ".py"}
    for name in ("METADATA", "WHEEL", "top_level.txt"):
        records[f"{DIST}/{name}"] = (METADATA / name).read_bytes()
    records[f"{DIST}/licenses/LICENSE"] = (SOURCE / "LICENSE").read_bytes()
    return assemble(records)


def verify(data):
    if digest(data) != (OUTPUT / f"{NAME}.sha256").read_text().strip():
        raise ValueError("Python SDK wheel digest mismatch; rebuild with scripts/sdk/pack-python-sdk-artifacts.py")
    if source_digest() != (OUTPUT / f"{NAME}.source.sha256").read_text().strip():
        raise ValueError("Python SDK packaged source is stale; rebuild the wheel")
    print(f"Python SDK wheel {digest(data)} source {source_digest()}")


def build():
    before = source_digest()
    with tempfile.TemporaryDirectory(prefix="reachai-python-pack-") as tmp:
        tmp = Path(tmp)
        for source in inputs():
            target = tmp / "source" / source.relative_to(SOURCE)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, target)
        env = dict(os.environ, SOURCE_DATE_EPOCH="1767225600")
        subprocess.run([sys.executable, "-m", "pip", "wheel", "--no-deps", "--no-build-isolation", "--ignore-requires-python",
                        "--wheel-dir", str(tmp / "out"), str(tmp / "source")], check=True, env=env)
        original = tmp / "out" / NAME
        OUTPUT.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(original) as src:
            records = {n: src.read(n) for n in src.namelist() if n != f"{DIST}/RECORD"}
        for key in ("METADATA", "WHEEL", "top_level.txt"):
            name = f"{DIST}/{key}"
            records[name] = records[name].replace(b"\r\n", b"\n")
        records[f"{DIST}/WHEEL"] = records[f"{DIST}/WHEEL"].rstrip(b"\n") + b"\n"
        data = assemble(records)
        if source_digest() != before:
            raise ValueError("Python SDK changed during packaging; rebuild the wheel")
        METADATA.mkdir(exist_ok=True)
        for key in ("METADATA", "WHEEL", "top_level.txt"):
            (METADATA / key).write_bytes(records[f"{DIST}/{key}"])
        if data != from_checkout():
            raise ValueError("Source tree does not reproduce the setuptools wheel")
        (OUTPUT / NAME).write_bytes(data)
        (OUTPUT / f"{NAME}.sha256").write_bytes((digest(data) + "\n").encode())
        (OUTPUT / f"{NAME}.source.sha256").write_bytes((before + "\n").encode())
        verify(data)


if sys.argv[1:] == ["--check"]:
    data = from_checkout()
    verify(data)
    if (OUTPUT / NAME).exists() and (OUTPUT / NAME).read_bytes() != data:
        raise ValueError("Local Python SDK wheel is stale")
elif len(sys.argv) == 3 and sys.argv[1] == "--assemble":
    data = from_checkout()
    verify(data)
    target = Path(sys.argv[2])
    target.mkdir(parents=True, exist_ok=True)
    (target / NAME).write_bytes(data)
elif len(sys.argv) == 1:
    build()
else:
    raise SystemExit("Usage: python scripts/sdk/pack-python-sdk-artifacts.py [--check | --assemble DIR]")

"""Content fingerprints for dev.ps1, including files outside Git's index."""
import hashlib
import json
import os
from pathlib import Path
import xml.etree.ElementTree as ET


def tree(directory):
    if not directory.is_dir():
        return

    def fail(error):
        raise error

    for folder, dirs, files in os.walk(directory, onerror=fail):
        dirs[:] = [d for d in dirs if d not in {"__pycache__", "node_modules", ".git"}]
        for name in files:
            if not name.endswith((".log", ".pyc", ".tsbuildinfo")):
                yield Path(folder) / name


def backend_inputs(root):
    pom = root / "pom.xml"
    yield pom
    yield from tree(root / ".mvn")
    for entry in ET.parse(pom).findall("{*}modules/{*}module"):
        module = root / entry.text.strip()
        yield module / "pom.xml"
        yield from tree(module / "src/main")

    # Extra resources in reachai-database and Control's offline wheel assembly.
    yield root / "sql/initV2.sql"
    yield from tree(root / "sql/database")
    yield from tree(root / "sql/dm")
    yield root / "scripts/sdk/pack-python-sdk-artifacts.py"
    sdk = root / "sdks/python"
    yield sdk / "pyproject.toml"
    yield from tree(sdk / "wheel-metadata")
    yield from (p for p in tree(sdk / "src") if p.suffix == ".py")


def frontend_inputs(root, dependencies):
    front = root / "ai-admin-front"
    yield from dependencies
    for directory in ("src", "public", "scripts"):
        yield from tree(front / directory)
    for pattern in ("index.html", "env.d.ts", "tsconfig*.json", "vite*.config.ts",
                    ".env", ".env.local", ".env.development*", ".env.production*"):
        yield from front.glob(pattern)
    # write-embed-chat-package.mjs copies this file into the browser SDK.
    yield from root.glob("services/reachai-control-service/src/main/resources/ai-assist/"
                         "skills/reachai-onboarding/references/embed-chat-quick-reference.md")


def digest(root, paths):
    result = hashlib.sha256()
    for path in sorted(paths, key=Path.as_posix):
        result.update(path.relative_to(root).as_posix().encode("utf-8") + b"\0")
        result.update(hashlib.sha256(path.read_bytes()).digest())
    return result.hexdigest()


def fingerprints(root):
    front = root / "ai-admin-front"
    dependencies = [p for pattern in ("package*.json", "npm-shrinkwrap.json", ".npmrc")
                    for p in front.glob(pattern)]
    return {
        "backend": digest(root, backend_inputs(root)),
        "front": digest(root, frontend_inputs(root, dependencies)),
        "dependencies": digest(root, dependencies),
    }


if __name__ == "__main__":
    print(json.dumps(fingerprints(Path(__file__).resolve().parents[2])))

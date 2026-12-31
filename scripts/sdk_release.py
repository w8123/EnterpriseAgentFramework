"""Check, record, and archive independent business SDK releases. No network publishing."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import sys
from xml.etree import ElementTree as XML
from zipfile import BadZipFile, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
INDEX = Path("services/reachai-control-service/src/main/resources/ai-assist/sdk-releases.json")
LEGACY_INDEX = Path("sdks/releases-1.x.json")
# Public 7c31c979 included snapshots that cannot be represented as 2.x releases.
LEGACY_SHA256 = "d108b5e0e81eab97b5d04944715aa5032c557bd27bd2ab5d80ecdd274f6ac655"
INITIAL_V2_SHA256 = "5fef1423b31ff4e37109a33b168fcec14742797e4ad2a86718b117446c8ece23"
JAVA = ("reachai-capability-sdk", "reachai-spring-boot2-starter", "reachai-workflow-jvm")
PACKAGES = {
    "java": [name + "-{}." + ext for name in JAVA for ext in ("jar", "pom")],
    "csharp": ["ReachAI.AspNetCore.{}.nupkg"],
    "node": ["reachai-node-sdk-{}.tgz"],
    "python": ["reachai_fastapi-{}-py3-none-any.whl"],
    "go": ["reachai-go-sdk-{}.zip"],
    "php": ["reachai-php-sdk-{}.zip"],
}
FIELDS = ("runtime", "dependencies", "notes", "upgrade")
# The final internal development catalog predates the first 2.0.0 distribution.
# Pin its exact bytes so no published catalog can opt out of history checks.
UNPUBLISHED_CATALOG_SHA256 = "ff1bf339826e41b4c79a986664a309c412dfa93069e726a8739144923c8b2663"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def encoded(value):
    return (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode()


def folder(language):
    prefix = "dotnet" if language == "csharp" else language
    return ROOT / INDEX.parent / "artifacts" / (prefix + "-sdk")


def files(language, version):
    return [pattern.format(version) for pattern in PACKAGES[language]]


def number(version):
    require(isinstance(version, str) and re.fullmatch(r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}", version),
            f"Expected a release version X.Y.Z, got {version!r}")
    return tuple(map(int, version.split(".")))


def validate(index, previous=None):
    require(index.keys() == PACKAGES.keys(), "Missing or unknown SDK product")
    for lang, releases in index.items():
        require(isinstance(releases, list), f"Invalid release history: {lang}")
        if previous is not None:
            old = previous[lang]
            require(releases[-len(old):] == old, f"Published {lang} record changed. Append a new version.")
        require(releases, f"Empty release history: {lang}")
        newer = None
        for item in releases:
            version = item["version"]
            current = number(version)
            require(newer is None or newer > current, f"{lang} versions must be unique and newest first")
            newer = current
            require(item["protocol"] == 1, f"Unsupported registry protocol for {lang} {version}")
            require(all(isinstance(item[k], str) and item[k].strip() for k in FIELDS),
                    f"Missing compatibility or upgrade notes: {lang} {version}")
            requirements_map = item["requirements"]
            require(requirements_map and all(isinstance(v, str) and v.strip() for v in requirements_map.values()),
                    f"Missing native requirements: {lang} {version}")
            hashes = item["sha256"]
            require(set(hashes) == set(files(lang, version)), f"Unexpected package names: {lang} {version}")
            require(all(re.fullmatch("[0-9a-f]{64}", h) for h in hashes.values()),
                    f"Invalid SHA-256: {lang} {version}")


def requirements(language, version):
    """Snapshot native consumer constraints separately from the human upgrade notes."""
    if language == "java":
        result = {}
        for module in JAVA:
            project = XML.parse(ROOT / "sdks/java" / module / "pom.xml")
            minimum = project.findtext(".//{*}maven.compiler.release")
            if module == "reachai-workflow-jvm":
                minimum = minimum or XML.parse(ROOT / "pom.xml").findtext(".//{*}java.version")
                result["Workflow JVM"] = "Java " + minimum + "+"
            else:
                require(minimum == "8", f"{module} must continue to target Java 8")
                result["SDK / Starter"] = "Java " + minimum + "+"
            pom = XML.parse(folder(language) / f"{module}-{version}.pom")
            for dep in pom.findall(".//{*}dependency"):
                if dep.findtext("{*}groupId") != "com.enterprise.ai":
                    key = dep.findtext("{*}artifactId")
                    value = dep.findtext("{*}version")
                    require(value and result.get(key, value) == value, f"Conflicting consumer versions of {key}")
                    result[key] = value
        return result
    if language == "csharp":
        project = XML.parse(ROOT / "sdks/dotnet/ReachAI.AspNetCore/ReachAI.AspNetCore.csproj")
        return {"TargetFramework": project.findtext(".//TargetFramework"),
                **{r.get("Include"): r.get("Version", "shared") for r in project.findall(".//FrameworkReference")},
                **{r.get("Include"): r.get("Version") for r in project.findall(".//PackageReference")}}
    if language == "node":
        package = load(ROOT / "sdks/node/package.json")
        return {**package["engines"], **package["peerDependencies"], **package["dependencies"]}
    if language == "php":
        return load(ROOT / "sdks/php/composer.json")["require"]
    if language == "go":
        module = (ROOT / "sdks/go/go.mod").read_text(encoding="utf-8")
        return {"Go": ">=" + re.search(r"^go (\S+)$", module, re.MULTILINE)[1]}
    metadata = (ROOT / "sdks/python/wheel-metadata/METADATA").read_text(encoding="utf-8")
    result = {"Python": re.search(r"^Requires-Python: (.+)$", metadata, re.MULTILINE)[1]}
    for match in re.finditer(r"^Requires-Dist: ([\w.-]+)([^;\n]*)$", metadata, re.MULTILINE):
        result[match[1]] = match[2] or "*"
    return result


def native_version(language):
    def capture(path, pattern):
        text = (ROOT / path).read_text(encoding="utf-8")
        match = re.search(pattern, text, re.MULTILINE)
        require(match, f"Missing version in {path}")
        return match[1]

    if language == "java":
        version = XML.parse(ROOT / "pom.xml").findtext(".//{*}reachai.sdk.version")
        for module in JAVA:
            pom = XML.parse(ROOT / "sdks/java" / module / "pom.xml")
            require(pom.findtext("{*}version") == version, f"{module} must use the Java SDK version")
        for service in ("control", "capability", "runtime"):
            pom = XML.parse(ROOT / f"services/reachai-{service}-service/pom.xml")
            for dep in pom.findall("{*}dependencies/{*}dependency"):
                if dep.findtext("{*}artifactId") in JAVA:
                    require(dep.findtext("{*}version") == "${reachai.sdk.version}", f"{service} uses the platform version for an SDK")
        return version
    if language == "csharp":
        version = XML.parse(ROOT / "sdks/dotnet/ReachAI.AspNetCore/ReachAI.AspNetCore.csproj").findtext(".//Version")
        reported = capture("sdks/dotnet/ReachAI.AspNetCore/RegistryClient.cs", r'sdkVersion\s*=\s*"([^"]+)"')
    elif language == "node":
        version = load(ROOT / "sdks/node/package.json")["version"]
        lock = load(ROOT / "sdks/node/package-lock.json")
        require(lock["version"] == lock["packages"][""]["version"] == version, "Node lockfile version mismatch")
        reported = capture("sdks/node/src/core.ts", r"""sdkVersion:\s*['"]([^'"]+)""")
    elif language == "python":
        version = capture("sdks/python/pyproject.toml", r'^version\s*=\s*"([^"]+)"')
        require(capture("sdks/python/wheel-metadata/METADATA", r"^Version: (.+)$") == version, "Wheel version mismatch")
        reported = capture("sdks/python/src/reachai_fastapi/client.py", r'"sdkVersion":\s*"([^"]+)"')
    elif language == "php":
        version = load(ROOT / "sdks/php/composer.json")["version"]
        reported = capture("sdks/php/src/RegistryClient.php", r"SDK_VERSION\s*=\s*'([^']+)'")
    else:
        return capture("sdks/go/client.go", r'"sdkVersion":\s*"([^"]+)"')
    require(version == reported, f"{language} heartbeat {reported} differs from package {version}")
    return version


def check_java(name, data, version):
    if name.endswith(".pom"):
        pom = XML.fromstring(data)
        require(pom.findtext("{*}version") == version and
                pom.findtext("{*}artifactId") + "-" + version + ".pom" == name and
                pom.findtext("{*}groupId") == "com.enterprise.ai", f"Invalid Maven coordinates: {name}")
        for dep in pom.findall(".//{*}dependency"):
            group = dep.findtext("{*}groupId")
            if group == "com.enterprise.ai":
                require(dep.findtext("{*}version") == version, f"Mixed Java SDK versions: {name}")
            require(group not in {"org.springframework.boot", "org.springframework", "org.yaml", "ch.qos.logback"},
                    f"The host application provides {group}, remove it from {name}")
    elif name.startswith("reachai-spring-boot2-starter-"):
        with ZipFile(io.BytesIO(data)) as jar:
            manifest = jar.read("META-INF/MANIFEST.MF").decode().splitlines()
            require(f"Implementation-Version: {version}" in manifest, f"Incorrect heartbeat version: {name}")


def payloads(language, version, *, required):
    number(version)
    result = {}
    for name in files(language, version):
        path = folder(language) / name
        expected = path.with_name(name + ".sha256").read_text(encoding="ascii").strip()
        # Git checkouts reconstruct these payloads during packaging.
        optional = name.endswith((".jar", ".whl"))
        data = path.read_bytes() if required or not optional or path.exists() else None
        if data is not None:
            require(digest(data) == expected, f"File differs from its checksum: {name}")
            if language == "java":
                check_java(name, data, version)
        result[name] = (expected, data)
    return result


def check_inventory(language, releases):
    """A withdrawn or unrecorded package must not ship in Control's resource tree."""
    suffixes = ("", ".sha256") if language == "java" else ("", ".sha256", ".source.sha256")
    allowed = {name + suffix for item in releases for name in item["sha256"] for suffix in suffixes}
    unexpected = sorted(p.name for p in folder(language).iterdir() if p.name not in allowed or not p.is_file())
    require(not unexpected, f"Unrecorded {language} SDK files: {unexpected}")


def check_current(language, release, *, required=False):
    version = native_version(language)
    require(release["version"] == version, f"{language}: record {version} before distributing it")
    require(requirements(language, version) == release["requirements"],
            f"{language} dependency or runtime constraints changed. Review compatibility and record a new release.")
    values = payloads(language, version, required=required)
    require({name: pair[0] for name, pair in values.items()} == release["sha256"],
            f"{language} {version} bytes changed. Bump the version instead of replacing an existing release.")


def archive(language, release, destination):
    version = release["version"]
    values = payloads(language, version, required=True)
    # Never repack an old coordinate with current bytes.
    members = {"release.json": encoded({"language": language, **release})}
    for name, (expected, data) in values.items():
        require(expected == release["sha256"][name], f"Different release bytes: {name}")
        members[name] = data
        members[name + ".sha256"] = (expected + "\n").encode("ascii")
    buffer = io.BytesIO()
    with ZipFile(buffer, "w") as z:
        for name, data in sorted(members.items()):
            info = ZipInfo(name)
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            z.writestr(info, data)
    path = destination / f"reachai-{language}-{version}.zip"
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        require(path.read_bytes() == buffer.getvalue(), f"Refusing to overwrite {path}")
    else:
        with path.open("xb") as stream:
            stream.write(buffer.getvalue())
    return path


def verify(path, index):
    # Never extract an untrusted archive. Check the embedded record against the trusted index.
    with ZipFile(path) as z:
        require(z.getinfo("release.json").file_size < 1024 * 1024, "Oversize release record")
        item = json.loads(z.read("release.json"))
        language = item.pop("language")
        require(item in index[language], "Unknown or modified SDK release record")
        hashes = item["sha256"]
        names = ["release.json", *hashes, *(n + ".sha256" for n in hashes)]
        require(sorted(z.namelist()) == sorted(names), "Unexpected, missing, or duplicate archive member")
        for name, expected in hashes.items():
            info = z.getinfo(name)
            require(info.file_size <= 256 * 1024 * 1024 and z.getinfo(name + ".sha256").file_size <= 128,
                    f"Oversize package entry: {name}")
            require(digest(z.read(name)) == expected and z.read(name + ".sha256") == (expected + "\n").encode(),
                    f"Corrupt SDK archive: {name}")
    print(f"Verified {path}  sha256={digest(path.read_bytes())}")


def check_history(index):
    """Protect both sides of the 1.x to 2.x transition, even in shallow clones."""
    archive = ROOT / LEGACY_INDEX
    require(archive.is_file() and digest(archive.read_bytes()) == LEGACY_SHA256,
            "The public 1.x SDK catalog must be preserved byte for byte")
    initial = {lang: releases[-1:] for lang, releases in index.items()}
    require(digest(encoded(initial)) == INITIAL_V2_SHA256, "The initial 2.0.0 SDK catalog changed")
    return initial


def baseline(ref):
    if not ref or re.fullmatch("0{40}", ref):
        return None
    require(ref == "HEAD" or re.fullmatch("[a-fA-F0-9]{40}", ref), "Expected HEAD or an exact base commit")
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=ROOT)
    if not git("ls-tree", "--name-only", ref, "--", INDEX.as_posix()).strip():
        return None  # First introduction of the index.
    contents = git("show", f"{ref}:{INDEX.as_posix()}")
    if digest(contents) == UNPUBLISHED_CATALOG_SHA256:
        return None
    if digest(contents) == LEGACY_SHA256:
        return check_history(load(ROOT / INDEX))
    return json.loads(contents)


def record(index, args):
    language = args.language
    version = native_version(language)
    require(number(version) > number(index[language][0]["version"]), "A release needs a new, higher version")
    key = "dotnet" if language == "csharp" else language
    node = key in ("node", "dotnet", "java")
    script = f"scripts/sdk/pack-{key}-sdk-artifacts." + ("mjs" if node else "py")
    subprocess.run(["node" if node else sys.executable, script, "--check"], check=True, cwd=ROOT)
    values = payloads(language, version, required=True)
    item = {"version": version, "protocol": 1, **{k: getattr(args, k) for k in FIELDS},
            "requirements": requirements(language, version),
            "sha256": {name: pair[0] for name, pair in values.items()}}
    updated = {**index, language: [item, *index[language]]}
    validate(updated, index)
    return updated


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    check = commands.add_parser("check", help="Compare native versions, heartbeat, downloads and published history")
    check.add_argument("--base", help="Exact prior Git commit (or HEAD for a local preflight)")
    check.add_argument("--require-files", action="store_true")
    commands.add_parser("list", help="Show versions, compatibility and change notes")
    update = commands.add_parser("record", help="Append a locally built version without publishing it")
    update.add_argument("language", choices=PACKAGES)
    for field in FIELDS:
        update.add_argument("--" + field, required=True)
    bundle = commands.add_parser("bundle", help="Create a deterministic offline release from verified downloads")
    bundle.add_argument("language", choices=[*PACKAGES, "all"])
    bundle.add_argument("--version", help="An older version whose exact files are still available")
    bundle.add_argument("--out", type=Path, default=ROOT / "output/sdk-releases")
    commands.add_parser("verify", help="Verify a saved bundle against this checkout").add_argument("archive", type=Path)
    args = parser.parse_args()
    index = load(ROOT / INDEX)
    validate(index, baseline(getattr(args, "base", None)))
    if args.action == "list":
        for lang, releases in index.items():
            for item in releases:
                print(lang, item["version"], item["runtime"], item["notes"], sep="\t")
    elif args.action == "verify":
        verify(args.archive, index)
    elif args.action == "record":
        updated = record(index, args)
        path = ROOT / INDEX
        require(index == load(path), "Release index changed while packing")
        path.write_bytes(encoded(updated))
        print("Recorded", args.language, updated[args.language][0]["version"])
    elif args.action == "check":
        check_history(index)
        for lang, releases in index.items():
            check_inventory(lang, releases)
            check_current(lang, releases[0], required=args.require_files)
            print(f"OK {lang} {releases[0]['version']}")
    else:
        require(args.language != "all" or not args.version, "--version requires one language")
        for lang in PACKAGES if args.language == "all" else [args.language]:
            releases = index[lang]
            version = args.version or releases[0]["version"]
            release = next((r for r in releases if r["version"] == version), None)
            require(release, f"No recorded {lang} version {version}")
            if release == releases[0]:
                check_current(lang, release, required=True)
            verify(archive(lang, release, args.out), index)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError, BadZipFile, XML.ParseError, subprocess.CalledProcessError) as exc:
        raise SystemExit(f"[sdk-release] {exc}") from exc

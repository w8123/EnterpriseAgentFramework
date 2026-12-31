"""Exercise release checks without changing the checkout or installing dependencies."""
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import shutil
import subprocess
import sys
import tarfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import sdk_release as sdk


class JavaExampleTests(unittest.TestCase):
    def test_examples_use_the_java_sdk_version(self):
        version = sdk.native_version("java")
        example = sdk.ROOT / "docs/guides/yudao/yudao-reachai-integration.patch"
        additions = "\n".join(line[1:].strip() for line in example.read_text(encoding="utf-8").splitlines()
                              if line.startswith("+") and not line.startswith("+++"))
        for module in sdk.JAVA:
            with self.subTest(module=module):
                dependency = f"<artifactId>{module}</artifactId>\n<version>{version}</version>"
                if module in ("reachai-capability-sdk", "reachai-spring-boot2-starter"):
                    self.assertTrue(dependency in additions, f"Update {module} in {example.name} to {version}")
                readme = sdk.ROOT / "sdks/java" / module / "README.md"
                snippet = "\n".join(line.strip() for line in readme.read_text(encoding="utf-8").splitlines())
                self.assertIn(dependency, snippet)


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.index = sdk.load(sdk.ROOT / sdk.INDEX)
        self.entry = self.index["node"][0]
        self.name = next(iter(self.entry["sha256"]))
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)

    def test_missing_catalog_means_first_introduction(self):
        with patch.object(subprocess, "check_output", return_value=b"") as git:
            self.assertIsNone(sdk.baseline("HEAD"))
        git.assert_called_once_with(
            ["git", "ls-tree", "--name-only", "HEAD", "--", sdk.INDEX.as_posix()], cwd=sdk.ROOT
        )

    def test_history_uses_the_current_catalog(self):
        path = sdk.INDEX.as_posix()
        with patch.object(subprocess, "check_output", side_effect=[path.encode(), sdk.encoded(self.index)]) as git:
            self.assertEqual(self.index, sdk.baseline("HEAD"))
        self.assertEqual(git.call_args.args[0], ["git", "show", f"HEAD:{path}"])

    def test_all_six_release_histories_start_with_the_same_baseline(self):
        self.assertEqual(set(sdk.PACKAGES), set(self.index))
        for language, releases in self.index.items():
            with self.subTest(language=language):
                self.assertEqual("2.0.0", releases[-1]["version"])

    def test_only_the_exact_unpublished_catalog_is_excluded(self):
        current = sdk.encoded(self.index)
        with patch.object(sdk, "UNPUBLISHED_CATALOG_SHA256", sdk.digest(current)), \
                patch.object(subprocess, "check_output", side_effect=[b"index", current, b"index", current + b" "]):
            self.assertIsNone(sdk.baseline("HEAD"))
            self.assertEqual(self.index, sdk.baseline("HEAD"))

    def test_public_catalog_migration_preserves_both_histories(self):
        legacy = (sdk.ROOT / sdk.LEGACY_INDEX).read_bytes()
        with patch.object(subprocess, "check_output", side_effect=[b"index", legacy]):
            initial = sdk.baseline("HEAD")
        sdk.validate(self.index, initial)
        self.assertEqual({lang: releases[-1:] for lang, releases in self.index.items()}, initial)
        changed = deepcopy(self.index)
        changed["java"][-1]["notes"] = "rewritten"
        with self.assertRaisesRegex(ValueError, "initial 2.0.0"):
            sdk.check_history(changed)
        with patch.object(sdk, "ROOT", self.folder):
            archive = self.folder / sdk.LEGACY_INDEX
            archive.parent.mkdir()
            for content in (None, legacy + b" "):
                if content:
                    archive.write_bytes(content)
                with self.assertRaisesRegex(ValueError, "public 1.x"):
                    sdk.check_history(self.index)

    def test_current_packages_include_mit_license(self):
        license_text = (sdk.ROOT / "sdks/node/LICENSE").read_text(encoding="utf-8")
        artifacts = sdk.ROOT / sdk.INDEX.parent / "artifacts"
        packages = list((artifacts / "embed-chat").glob("*.tgz"))
        self.assertTrue(packages)
        for lang, releases in self.index.items():
            packages.extend(sdk.folder(lang) / name for name in releases[0]["sha256"])
        for path in packages:
            with self.subTest(package=path.name):
                # JARs and wheels are generated only in builds, not stored in Git.
                if path.suffix == ".pom" or (path.suffix in (".jar", ".whl") and not path.exists()):
                    continue
                if path.suffix == ".tgz":
                    with tarfile.open(path) as package:
                        content = package.extractfile("package/LICENSE").read()
                else:
                    with ZipFile(path) as package:
                        names = [n for n in package.namelist() if n.split("/")[-1] == "LICENSE"]
                        self.assertEqual(len(names), 1)
                        content = package.read(names[0])
                self.assertEqual(content.decode().splitlines(), license_text.splitlines())

    def test_reject_snapshot_and_unrecorded_downloads(self):
        with self.assertRaisesRegex(ValueError, "Expected a release version"):
            sdk.payloads("java", "1.0.0-SNAPSHOT", required=True)
        with patch.object(sdk, "folder", return_value=self.folder):
            for suffix in ("", ".sha256", ".source.sha256"):
                (self.folder / (self.name + suffix)).touch()
            sdk.check_inventory("node", self.index["node"])
            (self.folder / "reachai-node-sdk-0.1.0.tgz").touch()
            with self.assertRaisesRegex(ValueError, "Unrecorded node SDK files"):
                sdk.check_inventory("node", self.index["node"])

    def test_immutable_history(self):
        for field in ("notes", "version", "sha256"):
            with self.subTest(field=field):
                changed = deepcopy(self.index)
                changed["node"][0][field] = "changed"
                with self.assertRaisesRegex(ValueError, "Published node"):
                    sdk.validate(changed, self.index)
        removed = deepcopy(self.index)
        removed["java"].pop()
        with self.assertRaisesRegex(ValueError, "Published java"):
            sdk.validate(removed, self.index)

    def test_reject_unordered_versions_wrong_protocol_and_paths(self):
        for change in ({"version": "0.0.1"}, {"version": self.entry["version"]},
                       {"protocol": 2}, {"upgrade": " "}, {"sha256": {"../file": "a" * 64}}):
            with self.subTest(change=change):
                changed = deepcopy(self.index)
                changed["node"].insert(0, {**self.entry, **change})
                with self.assertRaises(ValueError):
                    sdk.validate(changed, self.index)

    def test_reject_same_version_with_new_digest_and_sidecar(self):
        data = b"different payload"
        (self.folder / self.name).write_bytes(data)
        (self.folder / (self.name + ".sha256")).write_text(sdk.digest(data))
        with patch.object(sdk, "folder", return_value=self.folder):
            with self.assertRaisesRegex(ValueError, "bytes changed"):
                sdk.check_current("node", self.entry, required=True)

    def test_independent_patch_release(self):
        major, minor, patch_no = sdk.number(self.entry["version"])
        version = f"{major}.{minor}.{patch_no + 1}"
        name = sdk.files("node", version)[0]
        data = b"verified by packer"
        (self.folder / name).write_bytes(data)
        (self.folder / (name + ".sha256")).write_text(sdk.digest(data))
        args = SimpleNamespace(language="node", **{k: self.entry[k] for k in sdk.FIELDS})
        with patch.object(sdk, "native_version", return_value=version), \
                patch.object(sdk, "folder", return_value=self.folder), \
                patch.object(sdk.subprocess, "run") as run:
            updated = sdk.record(self.index, args)
            run.assert_called_once()
            sdk.check_current("node", updated["node"][0], required=True)
            self.assertEqual(updated["node"][1:], self.index["node"])
            self.assertEqual(updated["java"], self.index["java"])
            with self.assertRaisesRegex(ValueError, "higher version"):
                sdk.record(updated, args)

    def test_one_product_release_and_offline_rollback(self):
        """Rehearse a real increment in a scratch checkout, without changing other SDKs."""
        def run(*args):
            return subprocess.run([sys.executable, *args], cwd=self.folder, check=True,
                                  stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)

        for name in ("scripts/sdk_release.py", "scripts/sdk/pack-go-sdk-artifacts.py", sdk.INDEX, sdk.LEGACY_INDEX):
            dest = self.folder / name
            dest.parent.mkdir(exist_ok=True, parents=True)
            shutil.copyfile(sdk.ROOT / name, dest)
        source = self.folder / "sdks/go"
        shutil.copytree(sdk.ROOT / "sdks/go", source, ignore=shutil.ignore_patterns(".git", "vendor", "bin"))
        old = self.index["go"][0]
        prior = sdk.archive("go", old, self.folder)
        major, minor, revision = sdk.number(old["version"])
        version = f"{major}.{minor}.{revision + 1}"
        client = source / "client.go"
        snippet = '"sdkVersion": "' + old["version"] + '"'
        client.write_bytes(client.read_text(encoding="utf-8").replace(
            snippet, '"sdkVersion": "' + version + '"').encode())
        run("scripts/sdk/pack-go-sdk-artifacts.py")
        run("scripts/sdk_release.py", "record", "go", "--runtime", old["runtime"],
            "--dependencies", old["dependencies"], "--notes", "Example patch", "--upgrade", "Test upgrade")
        updated = sdk.load(self.folder / sdk.INDEX)
        sdk.validate(updated, self.index)
        self.assertEqual(updated["go"][0]["version"], version)
        for lang in self.index.keys() - {"go"}:
            self.assertEqual(updated[lang], self.index[lang])
        run("scripts/sdk_release.py", "bundle", "go")
        sdk.verify(self.folder / "output/sdk-releases" / f"reachai-go-{version}.zip", updated)
        run("scripts/sdk_release.py", "verify", prior)

    def test_reproducible_bundle_and_rollback_from_a_saved_copy(self):
        path = sdk.archive("node", self.entry, self.folder)
        copy = sdk.archive("node", self.entry, self.folder / "copy")
        self.assertEqual(path.read_bytes(), copy.read_bytes())
        sdk.archive("node", self.entry, self.folder)
        with patch.object(sdk, "folder", side_effect=AssertionError("must not use the latest download")):
            sdk.verify(path, self.index)
        path.write_bytes(b"never overwrite")
        with self.assertRaisesRegex(ValueError, "overwrite"):
            sdk.archive("node", self.entry, self.folder)
        self.assertEqual(path.read_bytes(), b"never overwrite")

    def test_reject_replaced_payload_extra_file_and_modified_record(self):
        original = sdk.archive("node", self.entry, self.folder)
        altered = self.folder / "altered.zip"
        for target in (self.name, "release.json", "../extra"):
            with self.subTest(target=target), ZipFile(original) as source:
                with ZipFile(altered, "w") as dest:
                    for file in source.namelist():
                        dest.writestr(file, source.read(file) if file != target else b"{}")
                    if target not in source.namelist():
                        dest.writestr(target, b"")
                with self.assertRaises((KeyError, ValueError)):
                    sdk.verify(altered, self.index)

    def test_mixed_java_versions_are_rejected(self):
        pom = b"""<project><groupId>com.enterprise.ai</groupId><artifactId>example</artifactId>
            <version>1.0.0</version><dependencies><dependency><groupId>com.enterprise.ai</groupId>
            <version>0.9.0</version></dependency></dependencies></project>"""
        with self.assertRaisesRegex(ValueError, "Mixed Java"):
            sdk.check_java("example-1.0.0.pom", pom, "1.0.0")

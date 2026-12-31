import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

if __package__:
    from .build_fingerprint import fingerprints
else:
    from build_fingerprint import fingerprints


class BuildFingerprintTest(unittest.TestCase):
    def write(self, name, value="one"):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(value, encoding="utf-8")
        return path

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        modules = ("services/reachai-control-service", "shared/db", "sdks/java/sdk")
        self.write("pom.xml", '<project xmlns="http://maven.apache.org/POM/4.0.0"><modules>'
                   + "".join(f"<module>{m}</module>" for m in modules) + "</modules></project>")
        for module in modules:
            self.write(module + "/pom.xml")
        self.write("sql/initV2.sql")
        self.write("scripts/sdk/pack-python-sdk-artifacts.py")
        self.write("sdks/python/pyproject.toml")

    def test_inputs_by_build(self):
        for keys, paths in [
            ({"backend"}, ("pom.xml", "shared/db/pom.xml", "shared/db/src/main/Db.java",
                           "services/reachai-control-service/src/main/resources/application.yml",
                           "sdks/java/sdk/src/main/Foo.java", "sql/initV2.sql", "sql/dm/init.sql",
                           "sql/database/upgrade.schema", "sql/database/upgrade.sql", "sql/database/dm/upgrade.sql",
                           "sdks/python/src/main.py", "sdks/python/wheel-metadata/WHEEL",
                           "scripts/sdk/pack-python-sdk-artifacts.py")),
            ({"front"}, ("ai-admin-front/src/页面.vue", "ai-admin-front/public/image.png",
                         "ai-admin-front/vite.sdk.config.ts", "ai-admin-front/scripts/word-kernel.mjs",
                         "ai-admin-front/.env.development", "ai-admin-front/index.html")),
            ({"front", "dependencies"}, ("ai-admin-front/package.json", "ai-admin-front/package-lock.json")),
            ({"backend", "front"}, ("services/reachai-control-service/src/main/resources/ai-assist/"
                                    "skills/reachai-onboarding/references/embed-chat-quick-reference.md",)),
        ]:
            for name in paths:
                with self.subTest(path=name):
                    before = fingerprints(self.root)
                    path = self.root / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    with path.open("ab") as f:
                        f.write(b" ")
                    after = fingerprints(self.root)
                    self.assertEqual(keys, {k for k in before if before[k] != after[k]})

    def test_untracked_same_time_rename_and_delete(self):
        initial = fingerprints(self.root)
        file = self.write("shared/db/src/main/A.java")
        stamp = file.stat().st_mtime_ns
        first = fingerprints(self.root)
        self.write("shared/db/src/main/A.java", "two")
        os.utime(file, ns=(stamp, stamp))
        second = fingerprints(self.root)
        moved = file.rename(file.with_name("B.java"))
        third = fingerprints(self.root)
        self.assertEqual(4, len({s["backend"] for s in (initial, first, second, third)}))
        moved.unlink()
        self.assertEqual(initial, fingerprints(self.root))

    def test_cli_ignores_generated_files_and_cwd(self):
        before = fingerprints(self.root)
        for name in ("shared/db/target/classes/Foo.class", "shared/db/src/test/Test.java",
                     "sdks/python/src/__pycache__/foo.pyc", "ai-admin-front/node_modules/vite/index.js",
                     "ai-admin-front/dist/index.html", "ai-admin-front/dist-sdk/documents/index.mjs",
                     "ai-admin-front/output/build.log", ".reachai/run/control.jar", "sql/README.md"):
            self.write(name)
        script = self.root / "scripts/dev/build_fingerprint.py"
        script.parent.mkdir()
        shutil.copyfile(Path(__file__).with_name(script.name), script)
        output = subprocess.check_output([sys.executable, str(script)], cwd=self.root / "shared", text=True)
        self.assertEqual(1, len(output.splitlines()))
        self.assertEqual(before, json.loads(output))
        self.assertEqual({"backend", "front", "dependencies"}, set(before))
        for value in before.values():
            self.assertRegex(value, r"^[0-9a-f]{64}$")


if __name__ == "__main__":
    unittest.main()

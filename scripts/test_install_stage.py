"""Offline tests of DESTDIR using Bash, without starting a Docker daemon."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


DEPLOY = Path(__file__).resolve().parents[1] / "deploy"


class StagedInstall(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="reachai-stage-")
        self.addCleanup(temp.cleanup)
        self.work = Path(temp.name)
        self.stage = self.work / "package root"
        self.target = self.stage / "opt" / "Reach AI"

    def install(self, *args, success=False, staging=True):
        # Even a regression to live installation must not operate on this host.
        block = """
        blocked() { echo "$@" >> "$PWD/unexpected"; return 99; }
        docker() { blocked docker; }
        systemctl() { blocked systemctl; }
        curl() { blocked curl; }
        ln() { blocked ln; }
        unset DESTDIR
        if [ "$1" = stage ]; then export DESTDIR="$PWD/package root"; fi
        installer="$2"
        shift 2
        source "$installer"
        """
        proc = subprocess.run(
            [shutil.which("bash") or "bash", "-c", block, "stage-test",
             "stage" if staging else "live", (DEPLOY / "install.sh").as_posix(), *args],
            cwd=self.work, stdin=subprocess.DEVNULL, capture_output=True, timeout=15,
            env={**os.environ, "HOME": self.work.as_posix()},
        )
        calls = self.work / "unexpected"
        if staging:
            self.assertFalse(calls.exists(), proc.stderr)
        else:
            self.assertEqual(calls.read_text().splitlines()[0], "docker")
        self.assertEqual(proc.returncode == 0, success, proc.stderr)

    def test_unset_destdir_still_checks_docker(self):
        self.install("--dir", "live", staging=False)
        self.assertFalse(self.stage.exists())

    def test_package_has_only_templates_and_tools(self):
        self.install("--dir", "/opt/Reach AI", success=True)
        files = {"docker-compose.yml", "milvus-embedEtcd.yaml", "reachai", "reachai.env.example"}
        self.assertEqual({p.name for p in self.target.iterdir()}, files)
        for name in files:
            source = DEPLOY / ("reachai-ctl.sh" if name == "reachai" else name)
            self.assertEqual((self.target / name).read_bytes(), source.read_bytes())
        if os.name == "posix":
            self.assertTrue(os.access(self.target / "reachai", os.X_OK))
        self.assertFalse((self.work / ".local").exists())

    def test_rejects_unsafe_paths_and_live_operations(self):
        for path in ("/", "../elsewhere", "/../elsewhere", "/opt/../../elsewhere", "relative"):
            with self.subTest(path=path):
                self.install("--dir", path)
        self.install("--dir", "/opt/Reach AI", "--build")
        self.install("--dir", "/opt/Reach AI", "--uninstall")
        self.assertFalse((self.work / "elsewhere").exists())
        self.assertFalse(self.target.exists())

    def test_preserves_existing_installation(self):
        self.target.mkdir(parents=True)
        marker = self.target / "reachai"
        marker.write_bytes(b"keep")
        self.install("--dir", "/opt/Reach AI")
        self.assertEqual(marker.read_bytes(), b"keep")
        self.assertEqual(list(self.target.iterdir()), [marker])

    @unittest.skipUnless(os.name == "posix", "Requires native POSIX symlinks")
    def test_rejects_symlink_in_staging_tree(self):
        self.stage.mkdir()
        (self.stage / "opt").symlink_to(self.work, target_is_directory=True)
        self.install("--dir", "/opt/Reach AI")
        self.assertFalse((self.work / "Reach AI").exists())

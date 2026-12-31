"""Run the real management scripts with Docker, curl and HTTP replaced by local fixtures."""
from base64 import b64encode
from pathlib import Path
import io
import os
import shutil
import subprocess
import tarfile
import tempfile
import unittest
import zipfile


DEPLOY = Path(__file__).resolve().parents[1] / "deploy"
GIT_BASH = Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "Git/bin/bash.exe"
BASH = str(GIT_BASH) if GIT_BASH.is_file() else shutil.which("bash")
POWERSHELL = shutil.which("pwsh") or shutil.which("powershell")

BASH_STUB = r'''
export REACHAI_DIR="$PWD"
curl() { return 0; }
# Health checks after a simulated upgrade must not depend on runner capacity.
df() { printf 'Filesystem 1M-blocks Used Available Use%% Mounted on\nfixture 8192 2048 6144 25%% /\n'; }
awk() {
  if [ "${2:-}" = /proc/meminfo ]; then printf '4096'; else command awk "$@"; fi
}
docker() {
  echo "$*" >> "$REACHAI_DIR/calls"
  case "$*" in
    *mysqldump*) case "$FAULT" in dump) return 7 ;; empty) return 0 ;; *) echo "SELECT '演示';";; esac ;;
    *"exec mysql -uroot"*) cat > "$REACHAI_DIR/imported" ;;
    *"ps -q reachai-"*) echo fixture ;;
    *"ps -a --format"*) echo "running healthy" ;;
    "inspect "*) echo "$IMAGE_ID" ;;
    "image inspect "*) if [ "$FAULT" = image ]; then echo wrong; else echo "$IMAGE_ID"; fi ;;
    *"pull --quiet"*)
        grep ^REACHAI_VERSION= "$3" >> "$REACHAI_DIR/calls"
        if [ "$FAULT" = pull ]; then return 3; fi ;;
  esac
}
source "$MANAGER"
'''

PS_STUB = r'''
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
function Invoke-WebRequest { return }
function docker {
    $global:LASTEXITCODE = 0
    $line = $args -join ' '
    [IO.File]::AppendAllText("$pwd/calls", $line + [Environment]::NewLine)
    if ($line -like '*mysqldump*' -and $env:FAULT -eq 'dump') { $global:LASTEXITCODE = 7 }
    if ($args[3] -eq 'cp') {
        if ($args[4] -like 'mysql:*') {
            if ($env:FAULT -eq 'copy') { $global:LASTEXITCODE = 7; return }
            $sql = if ($env:FAULT -eq 'empty') { '' } else { "SELECT '演示';" }
            [IO.File]::WriteAllText($args[5], $sql)
        } else { [IO.File]::Copy($args[4], "$pwd/imported") }
    }
    if ($line -like '*ps -q reachai-*') { return 'fixture' }
    if ($line -like 'inspect *') { return $env:IMAGE_ID }
    if ($line -like 'image inspect *') {
        if ($env:FAULT -eq 'image') { return 'wrong' }
        return $env:IMAGE_ID
    }
    if ($line -like '*pull --quiet') {
        Add-Content -Path "$pwd/calls" -Value (Get-Content -LiteralPath $args[2] | Where-Object { $_ -like 'REACHAI_VERSION=*' })
        if ($env:FAULT -eq 'pull') { $global:LASTEXITCODE = 3 }
    }
}
& $env:MANAGER $env:ACTION $env:DETAIL -Dir $pwd.Path -Yes
'''


class Operations:
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="reachai ops ")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.config = self.root / "reachai.env"
        self.data = self.root / "new drive"
        (self.data / "plugins").mkdir(parents=True)
        (self.data / "plugins" / "bundle").write_text("artifact")
        (self.data / "secrets.properties").write_text("right")
        (self.root / "data").mkdir()
        (self.root / "data/secrets.properties").write_text("wrong")
        self.configure()

    def configure(self, tag="old", data="new drive", profile="mysql"):
        self.config.write_text(f'REACHAI_VERSION={tag}\nCOMPOSE_PROFILES={profile}\n'
                               f'REACHAI_DATA_DIR="{data}"\n', encoding="utf-8")

    def invoke(self, action, detail="", fault="", success=True):
        log = self.root / "calls"
        log.write_text("")
        env = {k: v for k, v in os.environ.items() if not k.startswith(("REACHAI_", "AI_MYSQL_", "COMPOSE_"))}
        env.update(MANAGER=(DEPLOY / self.name).as_posix(), FAULT=fault, IMAGE_ID="sha256:" + "a" * 64,
                   ACTION=action, DETAIL=detail, DOCKER_HOST="tcp://127.0.0.1:1")
        if self.name.endswith("sh"):
            command = [BASH, "-c", BASH_STUB, "fixture", action, detail, "--yes"]
        else:
            encoded = b64encode(PS_STUB.encode("utf-16le")).decode()
            command = [POWERSHELL, "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded]
        result = subprocess.run(command, cwd=self.root, env=env, timeout=40, stdin=subprocess.DEVNULL,
                                capture_output=True, encoding="utf-8", errors="replace")
        self.assertEqual(result.returncode == 0, success, result.stdout + result.stderr)
        self.assertNotIn("unbound variable", result.stderr)
        return log.read_text(encoding="utf-8", errors="replace")

    def files(self):
        archives = list((self.root / "backups").iterdir())
        self.assertEqual(len(archives), 1)
        self.archive = archives[0]
        if self.name.endswith("sh"):
            with tarfile.open(self.archive) as reader:
                return {f.name.removeprefix("./"): reader.extractfile(f).read() for f in reader if f.isfile()}
        with zipfile.ZipFile(self.archive) as reader:
            return {k.replace("\\", "/"): reader.read(k) for k in reader.namelist() if not k.endswith("/")}

    def rewrite(self, files):
        if self.name.endswith("sh"):
            with tarfile.open(self.archive, "w:gz") as writer:
                for name, data in files.items():
                    entry = tarfile.TarInfo(name)
                    entry.size = len(data)
                    writer.addfile(entry, io.BytesIO(data))
        else:
            with zipfile.ZipFile(self.archive, "w") as writer:
                for name, data in files.items():
                    writer.writestr(name, data)

    def test_backup_restore_relocated_data(self):
        self.invoke("backup")
        files = self.files()
        self.assertEqual(files["secrets.properties"], b"right")
        self.assertIn(b"sha256:", files.get("manifest.json") or files["backup.meta"])
        destination = self.root / "replacement disk"
        self.configure(data=destination.as_posix())
        calls = self.invoke("restore", self.archive.relative_to(self.root).as_posix())
        self.assertIn("stop reachai-model", calls)
        self.assertEqual((self.root / "imported").read_text(encoding="utf-8").strip(), "SELECT '演示';")
        self.assertEqual((destination / "secrets.properties").read_text(), "right")
        self.assertEqual((destination / "plugins/bundle").read_text(), "artifact")
        self.assertEqual((self.root / "data/secrets.properties").read_text(), "wrong")

    def test_invalid_backup_never_stops_services(self):
        self.invoke("backup")
        files = self.files()
        archive = self.archive.relative_to(self.root).as_posix()

        def refuse(fault=""):
            self.assertNotIn(" stop ", self.invoke("restore", archive, fault=fault, success=False))
            self.assertFalse((self.root / "imported").exists())

        refuse("image")
        self.configure(tag="new")
        refuse()
        self.configure(profile="")
        refuse()
        self.configure()
        self.rewrite({**files, "data/plugins/bundle": b"corrupt"})
        refuse()
        self.rewrite({k: v for k, v in files.items() if k != "reach_ai.sql"})
        refuse()
        self.archive.write_bytes(b"bad archive")
        refuse()

    def test_empty_failed_or_incomplete_backup_stops_upgrade(self):
        for fault in ("empty", "dump", "missing-key"):
            with self.subTest(fault=fault):
                if fault == "missing-key":
                    (self.data / "secrets.properties").unlink()
                calls = self.invoke("upgrade", "new", fault=fault, success=False)
                self.assertNotIn("pull", calls)
                self.assertIn("REACHAI_VERSION=old", self.config.read_text())
                self.assertEqual(list((self.root / "backups").glob("*")), [])

    def test_external_database_backup_has_no_local_sql(self):
        self.configure(profile="document")
        self.assertNotIn("mysqldump", self.invoke("backup"))
        self.assertNotIn("reach_ai.sql", self.files())

    def test_profile_comment_does_not_silently_drop_mysql_dump(self):
        self.config.write_text('REACHAI_VERSION=old\nCOMPOSE_PROFILES=mysql # embedded\n'
                               'REACHAI_DATA_DIR="./new drive" # actual directory\n', encoding="utf-8")
        self.assertIn("mysqldump", self.invoke("backup"))
        self.assertIn("reach_ai.sql", self.files())

    def test_pull_failure_preserves_active_version(self):
        original = self.config.read_bytes()
        calls = self.invoke("upgrade", "new", fault="pull", success=False)
        self.assertIn("REACHAI_VERSION=new", calls)
        self.assertNotIn(" up ", calls)
        self.assertEqual(self.config.read_bytes(), original)
        self.assertEqual(self.files()["reachai.env"], original)

    def test_successful_upgrade_archives_old_config(self):
        original = self.config.read_bytes()
        calls = self.invoke("upgrade", "new")
        self.assertLess(calls.index("pull"), calls.index(" up "))
        self.assertIn("REACHAI_VERSION=new", self.config.read_text())
        self.assertEqual(self.files()["reachai.env"], original)


@unittest.skipUnless(POWERSHELL, "Requires PowerShell")
class PowerShellOperations(Operations, unittest.TestCase):
    name = "install.ps1"

    def test_failed_copy_runs_cleanup_and_cancels_upgrade(self):
        calls = self.invoke("upgrade", "new", fault="copy", success=False)
        self.assertIn("cp mysql:", calls)
        self.assertIn("rm -f /tmp/", calls)
        self.assertNotIn("pull", calls)
        self.assertEqual(list((self.root / "backups").iterdir()), [])


@unittest.skipUnless(BASH, "Requires Bash")
class BashOperations(Operations, unittest.TestCase):
    name = "reachai-ctl.sh"


if __name__ == "__main__":
    unittest.main()

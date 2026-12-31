"""Exercise dev.ps1 up in a disposable workspace without services or a database."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
SHELL = shutil.which("pwsh") or shutil.which("powershell")

# Keep the real command dispatcher, fingerprinting, build decisions and JAR staging.
# Let only the Python interpreter run outside PowerShell.
FIXTURES = r'''
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
function Record($event) { [IO.File]::AppendAllText("$Root/events", "$event`n") }
function node { throw 'unexpected node invocation' }
function Stop-Process { throw 'unexpected real process operation' }
function Invoke-WebRequest { throw 'unexpected HTTP request' }
function Ensure-Mysql {}
function Assert-ManagedProcesses($names) {
    $script:Managed = @{}
    foreach ($s in $names) { $script:Managed[$s] = @{ CreationDate = [DateTime]::Now } }
}
function Port-Open { return $false }
function Port-OwnedBy { return $true }
function Wait-Healthy {}
function Running($service) { Test-Path -LiteralPath (Pid-File $service) }
function Stop-ManagedService($service) {
    if (Running $service) {
        Record "stop $service"
        Remove-Item -LiteralPath (Pid-File $service)
    }
}
function Start-Process($FilePath, $ArgumentList) {
    if ($FilePath -eq 'node') { Record 'start front' }
    elseif (($ArgumentList -join ' ') -match '[/\\]([a-z]+)\.jar') { Record "start $($Matches[1])" }
    else { throw 'unexpected process' }
    return [pscustomobject]@{ Id = 2147483647 }
}
function mvn.cmd {
    Record 'mvn'
    if ($env:FAULT -eq 'build') { $global:LASTEXITCODE = 1; return }
    if (Test-Path "$Root/edit-during-build") {
        [IO.File]::AppendAllText("$Root/sql/initV2.sql", " changed")
        Remove-Item -LiteralPath "$Root/edit-during-build"
    }
    foreach ($name in $Services) {
        $jar = Jar-Of $name
        [IO.Directory]::CreateDirectory((Split-Path $jar)) | Out-Null
        [IO.File]::WriteAllText($jar, "$name-$([guid]::NewGuid())")
    }
    $global:LASTEXITCODE = 0
}
function npm.cmd {
    Record "npm $($args[0])"
    foreach ($file in 'node_modules/vite/bin/vite.js', 'dist/index.html',
            'dist-sdk/embed-chat/reachai-chat-embed.umd.js', 'dist-sdk/documents/reachai-documents.umd.js') {
        New-Item -ItemType File -Force -Path "$Root/ai-admin-front/$file" | Out-Null
    }
    $global:LASTEXITCODE = 0
}
function Invoke-DevBackup($plan, [switch]$Check) {
    if ($plan.current -ne '20261230.01') { throw 'unexpected backup source version' }
    if ($Check) {
        Record 'preflight'
        if ($env:FAULT -eq 'preflight') { throw 'backup unavailable' }
        return
    }
    Record 'backup'
    [IO.File]::WriteAllText("$Root/backup.json", '{}')
    return $Root
}
function java {
    if ((Test-Path Env:SPRING_DATASOURCE_URL) -or $env:AI_MYSQL_HOST -ne 'fixture.invalid') {
        throw 'file data source was overridden'
    }
    $global:LASTEXITCODE = 0
    $digest = 'a' * 64
    if ($args -contains 'apply') {
        if ($args[-2] -ne $digest -or $args[-1] -ne '--backup-confirmed') { throw 'invalid apply' }
        Record 'upgrade'
        if ($env:FAULT -eq 'upgrade') { $global:LASTEXITCODE = 1; return }
        $env:SCHEMA = 'READY'
        $script:Upgraded = $true
    } elseif ($args -contains 'plan' -or $args -contains 'export') {
        Record "plan $env:SCHEMA"
        if ($env:SCHEMA -eq 'PENDING') {
            # Simulate an incremental release after the single fresh-install baseline.
            'MYSQL 8.0  PENDING  20261230.01 -> 20261231.01  pending=[20261231.01]'
            if ($env:FAULT -eq 'digest' -and $args -contains 'export') { $digest = 'b' * 64 }
            "plan-sha256 $digest"
        } elseif ($env:SCHEMA -eq 'EMPTY') {
            'MYSQL 8.0  EMPTY  null -> 20261230.01  pending=[20261230.01]'
            $env:SCHEMA = 'READY'
        } elseif ($env:SCHEMA -in 'CONFLICT', 'INCOMPLETE') {
            "MYSQL 8.0  $env:SCHEMA  null -> 20261230.01  pending=[]"
            $global:LASTEXITCODE = 2
        } elseif ($env:FAULT -eq 'drift') {
            'MYSQL 8.0  DRIFT  20261230.01 -> 20261230.01  pending=[]'
            $global:LASTEXITCODE = 2
        } elseif ($script:Upgraded) {
            'MYSQL 8.0  READY  20261231.01 -> 20261231.01  pending=[]'
        } else { 'MYSQL 8.0  READY  20261230.01 -> 20261230.01  pending=[]' }
    } else { throw 'unexpected java invocation' }
}
'''


@unittest.skipUnless(os.name == "nt" and SHELL, "requires Windows PowerShell or pwsh on Windows")
class DevStartupTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="ReachAI 启动 ")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        source = (ROOT / "dev.ps1").read_text(encoding="utf-8-sig")
        before, marker, after = source.rpartition("switch ($Command) {")
        self.assertTrue(marker)
        (self.root / "dev.ps1").write_text(before + FIXTURES + marker + after, encoding="utf-8-sig")
        self.write("reachai.env", "export AI_MYSQL_HOST=fixture.invalid # local\nAI_MYSQL_PASSWORD=fixture\n"
                   "REACHAI_DEV_USE_FILE_DATA_SOURCES=true\n")
        self.write("pom.xml", "<project><modules><module>shared/core</module></modules></project>")
        self.write("shared/core/pom.xml", "<project/>")
        self.source = self.write("shared/core/src/main/java/Core.java", "class Core {}")
        for path in ("sql/initV2.sql", "scripts/sdk/pack-python-sdk-artifacts.py", "sdks/python/pyproject.toml",
                     "ai-admin-front/package.json", "ai-admin-front/package-lock.json", "ai-admin-front/src/main.ts"):
            self.write(path, "{}")
        (self.root / "scripts/dev").mkdir()
        shutil.copy(ROOT / "scripts/dev/build_fingerprint.py", self.root / "scripts/dev")

    def write(self, path, body):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(body, encoding="utf-8")
        return file

    def up(self, *args, schema="READY", fault=""):
        events = self.write("events", "")
        env = {k: v for k, v in os.environ.items() if not k.startswith(("REACHAI_", "AI_MYSQL_", "SPRING_"))}
        env.pop("PSMODULEPATH", None)  # Resolve built-in modules for the selected PowerShell version.
        env.update(PATH=str(Path(sys.executable).parent), SCHEMA=schema, FAULT=fault,
                   SPRING_DATASOURCE_URL="jdbc:mysql://unused.invalid/base", AI_MYSQL_HOST="unused.invalid")
        result = subprocess.run([SHELL, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                                 "-File", "dev.ps1", "up", *args], cwd=self.root, env=env, timeout=30,
                                capture_output=True, encoding="utf-8", errors="replace")
        self.assertEqual(result.returncode == 0, not fault, result.stdout + result.stderr)
        return events.read_text(encoding="utf-8").splitlines()

    def test_retired_skill_backends_rejected_before_build(self):
        for backend in ("http", "sidecar-http", "unknown"):
            self.write("reachai.env", "AI_MYSQL_PASSWORD=fixture\nREACHAI_SKILL_SANDBOX_BACKEND=" + backend + "\n")
            self.assertEqual(self.up("-NoFront", fault="backend"), [])

    def test_down_checks_workspace_and_current_pid_before_stopping_anything(self):
        source = (ROOT / "dev.ps1").read_text(encoding="utf-8-sig")
        before = source.rpartition("switch ($Command) {")[0]
        self.write(".reachai/run/model.pid", "105")
        self.write(".reachai/run/sandbox.pid", "106")
        mocks = r'''
function Get-NetTCPConnection {
    [pscustomobject]@{ LocalPort = 18601; OwningProcess = 105 }
    [pscustomobject]@{ LocalPort = 18608; OwningProcess = 106 }
}
function Get-CimInstance {
    $cli = if ($env:FAULT -eq 'other') { 'other\cli.mjs' } else { Join-Path $Root 'workers\sandbox-worker\src\cli.mjs' }
    [pscustomobject]@{ Name='node.exe'; CommandLine="node `"$cli`""; ProcessId=106; CreationDate=$created }
    [pscustomobject]@{ Name='java.exe'; CommandLine="java -jar `"$Pids\model.jar`""; ProcessId=105; CreationDate=$created }
}
function Get-Process($Id) {
    $p = [pscustomobject]@{ StartTime=$created; Id=$Id }
    if ($env:FAULT -eq 'reused') { $p.StartTime = $created.AddMinutes(1) }
    Add-Member -InputObject $p -MemberType ScriptMethod -Name Kill -Value { Add-Content -Path events -Value $this.Id -Encoding Ascii }
    Add-Member -InputObject $p -MemberType ScriptMethod -Name WaitForExit -Value { return $true }
    return $p
}
function Stop-Process { throw 'unverified process operation' }
$created = (Get-Item (Pid-File 'sandbox')).LastWriteTime
Down
'''
        (self.root / "dev.ps1").write_text(before + mocks, encoding="utf-8-sig")
        for fault in ("other", "reused", ""):
            events = self.write("events", "")
            result = subprocess.run([SHELL, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                                     "-File", "dev.ps1", "down"], cwd=self.root, env=dict(os.environ, FAULT=fault),
                                    capture_output=True, timeout=20)
            self.assertEqual(result.returncode == 0, not fault, result.stdout + result.stderr)
            self.assertEqual(events.read_text().splitlines(), [] if fault else ["106", "105"])

    def test_unchanged_then_deleted_shared_source(self):
        self.assertIn("mvn", self.up())
        self.assertEqual(self.up(), ["plan READY"])
        self.source.unlink()
        self.write("ai-admin-front/src/main.ts", "// changed")
        calls = self.up("-NoFront")
        self.assertLess(calls.index("mvn"), calls.index("stop runtime"))
        self.assertLess(calls.index("stop runtime"), calls.index("start runtime"))
        self.assertFalse(any("front" in event or event.startswith("npm") for event in calls))
        self.assertEqual(self.up(), ["npm run", "plan READY", "stop front", "start front"])

    def test_stale_running_copy_replaced_without_rebuild(self):
        self.up("-NoFront")
        staged = self.write(".reachai/run/control.jar", "outdated")
        calls = self.up("-NoFront")
        self.assertNotIn("mvn", calls)
        self.assertLess(calls.index("stop control"), calls.index("start control"))
        target = next(self.root.glob("services/reachai-control-service/target/*.jar"))
        self.assertEqual(staged.read_bytes(), target.read_bytes())

    def test_build_failure_preserves_services_and_retries(self):
        self.up("-NoFront")
        self.source.write_text("class Changed {}", encoding="utf-8")
        self.assertEqual(self.up("-NoFront", fault="build"), ["mvn"])
        self.assertIn("mvn", self.up("-NoFront"))

    def test_change_during_build_retries_only_changed_inputs(self):
        self.write("edit-during-build", "")
        calls = self.up()
        self.assertEqual(calls.count("mvn"), 2)
        self.assertEqual(calls.count("npm run"), 1)
        self.assertEqual(self.up(), ["plan READY"])
        self.assertIn("stop model", self.up("-Build", "-NoFront"))

    def test_empty_bootstraps_drift_and_changed_plan_block_apply(self):
        calls = self.up("-NoFront", schema="EMPTY")
        self.assertLess(calls.index("start model"), calls.index("plan READY"))
        self.assertNotIn("upgrade", calls)
        self.assertEqual(self.up("-NoFront", schema="DRIFT", fault="drift"), ["plan DRIFT"])
        calls = self.up("-NoFront", schema="PENDING", fault="digest")
        self.assertIn("backup", calls)
        self.assertNotIn("upgrade", calls)

    def test_old_or_incomplete_ledger_blocks_before_backup_and_restart(self):
        self.up("-NoFront")
        for state in ("CONFLICT", "INCOMPLETE"):
            with self.subTest(state=state):
                self.assertEqual(self.up("-NoFront", schema=state, fault="ledger"), ["plan " + state])

    def test_pending_stops_before_upgrade_and_restarts_only_on_success(self):
        self.up("-NoFront")
        self.assertEqual(self.up("-NoFront", schema="PENDING", fault="preflight"), ["plan PENDING", "preflight"])
        calls = self.up("-NoFront", schema="PENDING", fault="upgrade")
        for service in ("control", "runtime", "capability", "knowledge", "model"):
            self.assertLess(calls.index("preflight"), calls.index("stop " + service))
            self.assertLess(calls.index("stop " + service), calls.index("backup"))
        self.assertLess(calls.index("backup"), calls.index("upgrade"))
        self.assertFalse(any(event.startswith("start ") for event in calls))
        retry = self.up("-NoFront", schema="PENDING")
        self.assertLess(retry.index("upgrade"), retry.index("plan READY"))
        self.assertLess(retry.index("plan READY"), retry.index("start control"))


class DevShellOwnershipTest(unittest.TestCase):
    def test_unix_down_rejects_foreign_processes_and_invalid_pids(self):
        bash = shutil.which("bash") if os.name != "nt" else shutil.which("bash", path=r"C:\Program Files\Git\bin")
        if not bash:
            self.skipTest("Bash unavailable")
        before, marker, _ = (ROOT / "dev.sh").read_text(encoding="utf-8").partition('command="${1:-up}"')
        self.assertTrue(marker)
        mocks = """
kill() { if [ "$1" != -0 ]; then echo "$1" >>events; fi; }
ps() {
  case "$3" in
    105) echo "java -jar $(jar_of model)" ;;
    106) echo "node $ROOT/workers/sandbox-worker/src/cli.mjs" ;;
    *) echo "java -jar /somewhere/else.jar" ;;
  esac
}
uses_local_sidecar_sandbox || true
down
"""
        with tempfile.TemporaryDirectory(prefix="dev shell ") as folder:
            root = Path(folder)
            (root / "fixture.sh").write_text(before + mocks, encoding="utf-8", newline="\n")
            run = root / ".reachai/run"
            run.mkdir(parents=True)
            for pid, backend, success in (("-1", "disabled", False), ("107", "sidecar", False),
                                          ("105", "http", False), ("105", "sidecar-http", False),
                                          ("105", "sidecar", True)):
                (root / "events").write_text("")
                (run / "model.pid").write_text(pid)
                (run / "sandbox.pid").write_text("106")
                env = dict(os.environ, REACHAI_SKILL_SANDBOX_BACKEND=backend, ALL="0")
                result = subprocess.run([bash, "fixture.sh"], cwd=root, env=env, capture_output=True, timeout=10)
                self.assertEqual(result.returncode == 0, success, result.stdout + result.stderr)
                self.assertEqual((root / "events").read_text().splitlines(), ["106", "105"] if success else [])


if __name__ == "__main__":
    unittest.main()

"""Offline checks for the installed entry points. No containers or downloads."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

DEPLOY = Path(__file__).resolve().parents[2] / "deploy"
BASH = shutil.which("bash") if os.name != "nt" else shutil.which("bash", path=r"C:\Program Files\Git\bin")
PS = shutil.which("pwsh") or shutil.which("powershell")


class DeploymentContractsTest(unittest.TestCase):
    def test_pdf_and_office_images_exclude_unpatched_image_math(self):
        for dockerfile, installs, checks in (
                (DEPLOY / "docker/Dockerfile", 2, 3),
                (DEPLOY / "Dockerfile.reachai-document-service", 1, 1),
                (DEPLOY.parent / "workers/sandbox-worker/Dockerfile", 1, 2)):
            with self.subTest(dockerfile=dockerfile):
                content = dockerfile.read_text(encoding="utf-8")
                self.assertEqual(content.count("site-packages/PIL/_imagingmath*.so"), installs)
                self.assertEqual(content.count("find_spec('PIL._imagingmath') is None"), checks)

    def test_only_stable_tags_update_latest(self):
        workflow = (DEPLOY.parent / ".github/workflows/images.yml").read_text(encoding="utf-8")
        self.assertIn("flavor: latest=false", workflow)
        self.assertIn("type=raw,value=latest,enable=${{ steps.owner.outputs.stable == 'true' }}", workflow)
        self.assertIn("github.event_name == 'workflow_dispatch' && github.ref == 'refs/heads/main'", workflow)
        pattern = re.search(r'"\$GITHUB_REF" =~ (\S+) \]\]; then\s+echo "stable=true"', workflow).group(1)
        for ref in ("refs/tags/v1.0.0", "refs/tags/v0.1.23"):
            self.assertRegex(ref, pattern)
        for ref in ("refs/heads/main", "refs/tags/v1.2.3-rc.1", "refs/tags/v1.2.3+local",
                    "refs/tags/v01.0.0", "refs/tags/v1.2", "refs/tags/v1a2b3"):
            self.assertNotRegex(ref, pattern)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="deploy fixture ")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.env_file = self.root / "reachai.env"
        self.env_file.write_text("OTHER=keep\n", encoding="utf-8")

    def run_fixture(self, *command):
        env = {k: v for k, v in os.environ.items() if not k.startswith(("REACHAI_", "DESTDIR"))}
        result = subprocess.run(command, cwd=self.root, env=env, capture_output=True, timeout=20)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        return result.stdout

    def test_a2a_exposes_only_the_public_card_and_protocol_prefix(self):
        nginx = (DEPLOY / "docker/nginx.conf").read_text(encoding="utf-8")
        for match in ("= /.well-known/agent-card.json", "^~ /a2a/v1/"):
            self.assertIn("location " + match + " { proxy_pass http://${REACHAI_CONTROL_UPSTREAM}; }", nginx)
        for prefix in ("/.well-known/", "/a2a/", "/internal/"):
            self.assertNotIn("location " + prefix + " {", nginx)

    @unittest.skipUnless(BASH, "Bash unavailable")
    def test_unix_reinstall_updates_only_explicit_image_fields(self):
        install = (DEPLOY / "install.sh").read_text(encoding="utf-8")
        ctl = (DEPLOY / "reachai-ctl.sh").read_text(encoding="utf-8")
        fixture = install[:install.index("main() {")] + """
parse_args --dir . "$@"
configure_existing
""" + ctl[:ctl.index("data_paths() {")] + """
docker() { echo "${!#}"; }
cmd_version
"""
        (self.root / "fixture.sh").write_bytes(fixture.encode("utf-8"))
        self.assertIn(b"ghcr.io/w8123/reachai-server-public:dev", self.run_fixture(BASH, "fixture.sh"))
        self.run_fixture(BASH, "fixture.sh", "--version", "v2")
        self.run_fixture(BASH, "fixture.sh", "--registry", "mirror.invalid/project/")
        self.assertIn(b"mirror.invalid/project/reachai-server-public:v2", self.run_fixture(BASH, "fixture.sh"))
        self.assertIn("OTHER=keep", self.env_file.read_text(encoding="utf-8"))

    @unittest.skipUnless(PS and os.name == "nt", "requires Windows PowerShell or pwsh on Windows")
    def test_windows_reinstall_updates_only_explicit_image_fields(self):
        script = (DEPLOY / "install.ps1").read_text(encoding="utf-8-sig")
        fixture = script[:script.index("switch ($Command) {")] + """
function Check-Docker {}
function Fetch {}
function Compose {}
function docker { $global:LASTEXITCODE = 0; return $args[-1] }
Install-ReachAI
Version-ReachAI
"""
        (self.root / "fixture.ps1").write_text(fixture, encoding="utf-8-sig")
        cmd = [PS, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", "fixture.ps1", "-Dir", "."]
        self.assertIn(b"ghcr.io/w8123/reachai-server-public:dev", self.run_fixture(*cmd))
        self.run_fixture(*cmd, "-Version", "v2")
        self.run_fixture(*cmd, "-Registry", "mirror.invalid/project/")
        self.assertIn(b"mirror.invalid/project/reachai-server-public:v2", self.run_fixture(*cmd))
        self.assertIn("OTHER=keep", self.env_file.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()

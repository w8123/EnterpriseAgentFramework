import base64
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import release_source as release


class ReleaseSourceTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(folder.name)
        self.archive = Path("release-assets/reachai-v1.0.0-source.tar.gz")
        self.args = ("v1.0.0", "a" * 40, "b" * 40)
        self.data = release.predicate(*self.args, "123", "1")

    def test_only_committed_tag_tree_is_packaged(self):
        git = release.git
        git("init", "-q")
        git("config", "user.name", "Release fixture")
        git("config", "user.email", "test@example.invalid")
        git("config", "commit.gpgSign", "false")
        git("config", "tag.gpgSign", "false")
        Path("README.md").write_bytes(b"original")
        git("add", "README.md")
        git("commit", "-qm", "source")
        git("tag", "-a", "v1.0.0", "-m", "release")
        commit = git("rev-parse", "HEAD")
        Path("README.md").write_bytes(b"new")
        git("commit", "-am", "later")
        signer = git("rev-parse", "HEAD")
        Path("private").write_text("local only")
        release.check_source("v1.0.0", commit, signer)
        with self.assertRaises(ValueError):
            release.check_source("v1.0.0", signer, signer)
        git("tag", "v2.0.0")
        with self.assertRaises(subprocess.CalledProcessError):
            release.check_source("v2.0.0", signer, commit)
        release.build(self.archive, commit, release.predicate("v1.0.0", commit, signer, "1", "1"))
        with tarfile.open(self.archive) as src:
            self.assertEqual(src.pax_headers["comment"], commit)
            self.assertEqual([x.name for x in src if x.isfile()], ["reachai-v1.0.0-source/README.md"])
            self.assertEqual(src.extractfile("reachai-v1.0.0-source/README.md").read(), b"original")
        with self.assertRaises(FileExistsError):
            release.build(self.archive, commit, self.data)

    def test_ref_inputs_are_validated_before_running_git(self):
        with patch.object(release, "git") as git:
            for value in ("../x", "-h", "v1.0.0\n", "v1.0.0; echo", "refs/heads/main"):
                with self.assertRaises(ValueError):
                    release.check_source(value, *self.args[1:])
            for value in ("HEAD", "abcdef0", "z" * 40):
                with self.assertRaises(ValueError):
                    release.check_source("v1.0.0", value, self.args[2])
            git.assert_not_called()

    def fixture(self, data):
        # Structure fixture only. The real workflow performs both Cosign verifications.
        self.archive.parent.mkdir(exist_ok=True)
        self.archive.write_bytes(b"source")
        statement = {"_type": "https://in-toto.io/Statement/v1", "predicateType": release.PROVENANCE,
                     "predicate": data, "subject": [{"name": self.archive.name,
                     "digest": {"sha256": hashlib.sha256(b"source").hexdigest()}}]}
        dsse = {"payloadType": "application/vnd.in-toto+json", "signatures": [{"sig": "fixture"}],
                "payload": base64.b64encode(json.dumps(statement).encode()).decode()}
        Path(str(self.archive) + ".provenance.sigstore.json").write_text(json.dumps({"dsseEnvelope": dsse}))
        self.line = Path(str(self.archive) + ".intoto.jsonl")
        self.line.write_text(json.dumps(dsse) + "\n")

    def test_checks_the_subject_and_both_revisions(self):
        self.fixture(self.data)
        self.assertTrue(release.check_statement(self.archive, *self.args).endswith("/123/attempts/1"))
        for index, value in enumerate(("v2.0.0", "e" * 40, "d" * 40)):
            args = list(self.args)
            args[index] = value
            with self.assertRaises(ValueError):
                release.check_statement(self.archive, *args)
        self.archive.write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            release.check_statement(self.archive, *self.args)

    def test_rejects_substituted_builder_or_extra_statement(self):
        self.data["runDetails"]["builder"]["id"] = "untrusted"
        self.fixture(self.data)
        with self.assertRaisesRegex(ValueError, "builder"):
            release.check_statement(self.archive, *self.args)
        self.line.write_text(self.line.read_text() * 2)
        with self.assertRaisesRegex(ValueError, "DSSE"):
            release.check_statement(self.archive, *self.args)

    def test_invalid_attestation_stops_before_parsing_claims(self):
        with patch.object(release.subprocess, "run", side_effect=[
                None, subprocess.CalledProcessError(1, "cosign")]) as run:
            with self.assertRaises(subprocess.CalledProcessError):
                release.verify(self.archive, *self.args)
            self.assertEqual([x.args[0][1] for x in run.call_args_list],
                             ["verify-blob", "verify-blob-attestation"])
            for call in run.call_args_list:
                self.assertTrue(call.kwargs["check"])
                self.assertIn(release.IDENTITY, call.args[0])
                self.assertIn(self.args[2], call.args[0])


if __name__ == "__main__":
    unittest.main()

"""Tests of scripts/examples/sync_examples.py against a local Git repository (no network)."""

import datetime
import hashlib
import importlib.util
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent.parent / "sync_examples.py"
SPEC = importlib.util.spec_from_file_location("sync_examples", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
sync_examples = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(sync_examples)

TODAY = datetime.date(2026, 12, 7)


def run(*args: str, cwd: Path) -> str:
    return subprocess.run(
        ["git", *args], cwd=cwd, check=True, capture_output=True, text=True
    ).stdout.strip()


class SyncTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        base = Path(self.temporary.name)
        self.upstream = base / "upstream"
        self.root = base / "repo"
        self.upstream.mkdir()
        self.root.mkdir()
        run("init", "-q", "-b", "main", cwd=self.upstream)
        run("config", "user.email", "test@example.invalid", cwd=self.upstream)
        run("config", "user.name", "Test", cwd=self.upstream)
        run("config", "core.autocrlf", "false", cwd=self.upstream)

    def tearDown(self) -> None:
        self.temporary.cleanup()

    def commit(self, files: dict[str, bytes]) -> str:
        for path, data in files.items():
            target = self.upstream / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        run("add", "-A", cwd=self.upstream)
        run("commit", "-q", "-m", "examples", cwd=self.upstream)
        return run("rev-parse", "HEAD", cwd=self.upstream)

    def example_files(self, marker: bytes) -> dict[str, bytes]:
        files = {}
        for name in sync_examples.EXAMPLES:
            files[f"spec/0.3/examples/{name}/artifacts.json"] = b'{"artifacts": []}\n' + marker
            files[f"spec/0.3/examples/{name}/src/manifest.json"] = b"{}\r\n"
        files["spec/0.3/examples/clinical-trial-submission/profile.json"] = b"{}\n"
        files["spec/0.3/examples/README.md"] = b"readme\n"
        return files

    def test_vendors_exact_bytes_of_the_three_examples_and_writes_note_and_digests(self) -> None:
        commit = self.commit(self.example_files(b"one"))
        stale = self.root / "vendor/off-specification/examples/old/file.json"
        stale.parent.mkdir(parents=True)
        stale.write_bytes(b"old")

        full = sync_examples.sync(commit[:7], str(self.upstream), self.root, TODAY)

        self.assertEqual(commit, full)
        vendor = self.root / "vendor/off-specification"
        self.assertFalse(stale.exists())
        self.assertFalse((vendor / "examples/clinical-trial-submission").exists())
        self.assertFalse((vendor / "examples/README.md").exists())
        # CRLF kept exactly as stored
        self.assertEqual(b"{}\r\n", (vendor / "examples/appendix-a/src/manifest.json").read_bytes())
        sums = (vendor / "SHA256SUMS").read_text(encoding="utf-8").splitlines()
        self.assertEqual(6, len(sums))
        self.assertEqual(sorted(sums, key=lambda line: line.split("  ")[1]), sums)
        expected = hashlib.sha256(b'{"artifacts": []}\none').hexdigest()
        self.assertIn(f"{expected}  examples/appendix-a/artifacts.json", sums)
        note = (vendor / "SOURCE.md").read_text(encoding="utf-8")
        self.assertIn(f"`{commit}`", note)
        self.assertIn("| Synced | 2026-12-07 |", note)
        self.assertIn("Apache License 2.0", note)

    def test_a_second_sync_replaces_the_copy(self) -> None:
        first = self.commit(self.example_files(b"one"))
        sync_examples.sync(first, str(self.upstream), self.root, TODAY)
        second = self.commit(self.example_files(b"two"))

        sync_examples.sync(second, str(self.upstream), self.root, TODAY)

        vendor = self.root / "vendor/off-specification"
        self.assertEqual(
            b'{"artifacts": []}\ntwo', (vendor / "examples/inspire-road-network/artifacts.json").read_bytes()
        )
        self.assertIn(second, (vendor / "SOURCE.md").read_text(encoding="utf-8"))

    def test_a_missing_example_changes_nothing(self) -> None:
        files = self.example_files(b"one")
        commit = self.commit(
            {k: v for k, v in files.items() if "tree-vitality-orthoimagery" not in k}
        )
        with self.assertRaisesRegex(sync_examples.SyncError, "tree-vitality-orthoimagery does not exist"):
            sync_examples.sync(commit, str(self.upstream), self.root, TODAY)
        self.assertFalse((self.root / "vendor").exists())

    def test_a_committed_signed_report_is_refused(self) -> None:
        files = self.example_files(b"one")
        files["spec/0.3/examples/appendix-a/report.jwt"] = b"a.b.c"
        commit = self.commit(files)
        with self.assertRaisesRegex(sync_examples.SyncError, "signed report"):
            sync_examples.sync(commit, str(self.upstream), self.root, TODAY)

    def test_unknown_commit_fails_with_exit_code_1(self) -> None:
        self.commit(self.example_files(b"one"))
        code = sync_examples.main(
            ["0000000", "--repository", str(self.upstream), "--root", str(self.root)]
        )
        self.assertEqual(1, code)

    def test_main_reports_success(self) -> None:
        commit = self.commit(self.example_files(b"one"))
        code = sync_examples.main([commit, "--repository", str(self.upstream), "--root", str(self.root)])
        self.assertEqual(0, code)


if __name__ == "__main__":
    unittest.main()

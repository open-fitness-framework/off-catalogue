"""Tests of the release scripts (PROJ-14). Standard library only, no network.

    python3 -m unittest discover -s scripts/release/tests -t scripts/release/tests

Every test works on a small fake repository in a temporary folder (parent POM, two module POMs,
CHANGELOG.md and a copy of scripts/release), so the real working tree never changes. The GitHub
API and the registry are small HTTP servers on localhost.
"""

from __future__ import annotations

import hashlib
import http.server
import io
import json
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import threading
import unittest
import zipfile
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))

import registry_lib  # noqa: E402

PARENT_POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>org.open-fitness-framework</groupId>
  <artifactId>off-catalogue-parent</artifactId>
  <version>{version}</version>
  <packaging>pom</packaging>
  <modules>
    <module>off-catalogue-core</module>
    <module>off-catalogue-server</module>
  </modules>
  <properties>
    <project.build.outputTimestamp>2026-12-06T00:00:00Z</project.build.outputTimestamp>
    <off-core.version>{off_core}</off-core.version>
  </properties>
</project>
"""

MODULE_POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.open-fitness-framework</groupId>
    <artifactId>off-catalogue-parent</artifactId>
    <version>{version}</version>
  </parent>
  <artifactId>{artifact}</artifactId>
</project>
"""

MODULES = ("off-catalogue-core", "off-catalogue-server")

CHANGELOG = """# Changelog

All notable changes are documented here.

## [Unreleased]

### Added
- PROJ-2: CI and test environment.

## [0.1.0]

### Added
- PROJ-4: Artifact store.
"""

DIGEST_A = "sha256:" + "a" * 64
DIGEST_B = "sha256:" + "b" * 64


class FakeServer:
    """An HTTP server on localhost answering from a route table: path (with query) -> (status, body, headers)."""

    def __init__(self) -> None:
        self.routes: dict[str, tuple[int, bytes, dict[str, str]]] = {}
        self.requests: list[tuple[str, dict[str, str]]] = []
        outer = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self) -> None:  # noqa: N802
                outer.requests.append((self.path, dict(self.headers)))
                route = outer.routes.get(self.path) or outer.routes.get(self.path.split("?")[0])
                status, body, headers = route if route else (404, b'{"errors":[{"code":"NOT_FOUND"}]}', {})
                if callable(body):
                    status, body, headers = body(self)
                self.send_response(status)
                for key, value in headers.items():
                    self.send_header(key, value)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args) -> None:
                pass

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    @property
    def url(self) -> str:
        return f"http://127.0.0.1:{self.port}"

    def close(self) -> None:
        self.server.shutdown()
        self.server.server_close()


class FakeRegistry(FakeServer):
    """A registry that requires a bearer token and names its headers in lower case, like GHCR."""

    def __init__(self, repository: str = "org/off-catalogue") -> None:
        super().__init__()
        self.repository = repository
        self.manifests: dict[str, bytes] = {}
        self.tag_list: list[str] | None = None
        self.denied = False
        self.routes["/token"] = (200, json.dumps({"token": "t0ken"}).encode(), {"Content-Type": "application/json"})
        self.routes[f"/v2/{repository}/tags/list"] = (0, self._tags, {})
        self.routes_prefix = f"/v2/{repository}/manifests/"

    @property
    def image(self) -> str:
        return f"127.0.0.1:{self.port}/{self.repository}"

    def _challenge(self, handler) -> tuple[int, bytes, dict[str, str]] | None:
        if handler.headers.get("Authorization") != "Bearer t0ken":
            realm = f'Bearer realm="{self.url}/token",service="registry",scope="repository:{self.repository}:pull"'
            # GHCR sends www-authenticate in lower case; a lookup of "WWW-Authenticate" in a plain
            # dict never saw it, so no token was fetched and every read ended in a 401
            return 401, b"{}", {"www-authenticate": realm}
        if self.denied:
            return 403, b'{"errors":[{"code":"DENIED"}]}', {}
        return None

    def _tags(self, handler):
        challenge = self._challenge(handler)
        if challenge:
            return challenge
        if self.tag_list is None:
            return 404, b'{"errors":[{"code":"NAME_UNKNOWN"}]}', {}
        return 200, json.dumps({"name": self.repository, "tags": self.tag_list}).encode(), {}

    def manifest(self, tag: str, body: bytes) -> str:
        self.manifests[tag] = body

        def answer(handler):
            challenge = self._challenge(handler)
            if challenge:
                return challenge
            return 200, body, {"Content-Type": "application/vnd.oci.image.index.v1+json"}

        self.routes[self.routes_prefix + tag] = (0, answer, {})
        return "sha256:" + hashlib.sha256(body).hexdigest()

    def missing(self, tag: str) -> None:
        def answer(handler):
            challenge = self._challenge(handler)
            if challenge:
                return challenge
            return 404, b'{"errors":[{"code":"MANIFEST_UNKNOWN"}]}', {}

        self.routes[self.routes_prefix + tag] = (0, answer, {})


class FakeRepo(unittest.TestCase):
    """A temporary repository with POMs, CHANGELOG.md and a copy of scripts/release."""

    version = "0.1.0-SNAPSHOT"
    off_core = "0.1.0"

    def setUp(self) -> None:
        self.tmp = Path(tempfile.mkdtemp(prefix="ofc-release-test-"))
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        self.write_poms(self.version)
        (self.tmp / "CHANGELOG.md").write_text(CHANGELOG, encoding="utf-8")
        shutil.copytree(SCRIPTS, self.tmp / "scripts" / "release", ignore=shutil.ignore_patterns("tests", "__pycache__"))
        self.env = {key: value for key, value in os.environ.items() if not key.startswith("GITHUB_")}
        self.env.pop("RELEASE_ROOT", None)
        self.env.pop("GITHUB_OUTPUT", None)

    def write_poms(self, version: str) -> None:
        (self.tmp / "pom.xml").write_text(PARENT_POM.format(version=version, off_core=self.off_core), encoding="utf-8")
        for module in MODULES:
            (self.tmp / module).mkdir(exist_ok=True)
            (self.tmp / module / "pom.xml").write_text(
                MODULE_POM.format(version=version, artifact=module), encoding="utf-8"
            )

    def run_script(self, name: str, *args: str, env: dict[str, str] | None = None) -> subprocess.CompletedProcess:
        return subprocess.run(
            [sys.executable, str(self.tmp / "scripts" / "release" / name), *args],
            capture_output=True,
            text=True,
            env={**self.env, **(env or {})},
            cwd=self.tmp,
        )

    def snapshot(self) -> dict[str, str]:
        files = [self.tmp / "pom.xml", self.tmp / "CHANGELOG.md"] + [self.tmp / m / "pom.xml" for m in MODULES]
        return {str(f): f.read_text(encoding="utf-8") for f in files}

    def assert_ok(self, run: subprocess.CompletedProcess) -> None:
        self.assertEqual(run.returncode, 0, f"stdout: {run.stdout}\nstderr: {run.stderr}")

    def assert_fails(self, run: subprocess.CompletedProcess, text: str) -> None:
        self.assertNotEqual(run.returncode, 0, f"expected a failure, stdout: {run.stdout}")
        self.assertIn(text, run.stderr)


class SetVersionTest(FakeRepo):
    def test_sets_every_pom(self) -> None:
        self.assert_ok(self.run_script("set-version", "0.1.0"))
        for pom in [self.tmp / "pom.xml"] + [self.tmp / m / "pom.xml" for m in MODULES]:
            self.assertIn("<version>0.1.0</version>", pom.read_text())
            self.assertNotIn("SNAPSHOT", pom.read_text())

    def test_refuses_other_forms_without_change(self) -> None:
        before = self.snapshot()
        for bad in ("0.1", "v0.1.0", "0.1.0-rc.1", "01.1.0"):
            self.assert_fails(self.run_script("set-version", bad), "neither")
        self.assertEqual(before, self.snapshot())

    def test_changes_nothing_if_one_pom_cannot_be_changed(self) -> None:
        (self.tmp / MODULES[1] / "pom.xml").write_text(
            MODULE_POM.format(version="9.9.9", artifact=MODULES[1]), encoding="utf-8"
        )
        before = self.snapshot()
        self.assert_fails(self.run_script("set-version", "0.1.0"), "expected exactly one")
        self.assertEqual(before, self.snapshot())


class PrepareTest(FakeRepo):
    def test_prepares_a_release(self) -> None:
        self.assert_ok(self.run_script("prepare", "0.1.0", "--date", "2026-12-10"))
        self.assertIn("<version>0.1.0</version>", (self.tmp / "pom.xml").read_text())
        self.assertIn("2026-12-10T00:00:00Z", (self.tmp / "pom.xml").read_text())
        self.assertIn("## [0.1.0] - 2026-12-10", (self.tmp / "CHANGELOG.md").read_text())

    def test_fails_without_change_for_a_wrong_version(self) -> None:
        before = self.snapshot()
        for bad in ("1.2", "1.2.3-rc.1", "v1.2.3"):
            self.assert_fails(self.run_script("prepare", bad), "not a release version")
        self.assertEqual(before, self.snapshot())

    def test_fails_without_change_without_changelog_section(self) -> None:
        before = self.snapshot()
        self.assert_fails(self.run_script("prepare", "0.2.0"), "no section '## [0.2.0]'")
        self.assertEqual(before, self.snapshot())


class CheckVersionTest(FakeRepo):
    def test_passes_for_a_prepared_release(self) -> None:
        self.write_poms("0.1.0")
        self.assert_ok(self.run_script("check-version", "0.1.0"))

    def test_fails_on_a_snapshot_pom(self) -> None:
        self.assert_fails(self.run_script("check-version", "0.1.0"), "has version 0.1.0-SNAPSHOT")

    def test_fails_on_a_snapshot_dependency(self) -> None:
        self.off_core = "0.2.0-SNAPSHOT"
        self.write_poms("0.1.0")
        self.assert_fails(self.run_script("check-version", "0.1.0"), "mentions a SNAPSHOT")

    def test_fails_without_changelog_section(self) -> None:
        self.write_poms("0.3.0")
        self.assert_fails(self.run_script("check-version", "0.3.0"), "no section '## [0.3.0]'")

    def test_only_warns_without_section_in_warn_mode(self) -> None:
        self.write_poms("0.3.0")
        run = self.run_script("check-version", "0.3.0", "--changelog", "warn")
        self.assert_ok(run)
        self.assertIn("WARNING", run.stderr)


class NextSnapshotTest(FakeRepo):
    def test_next_patch_snapshot_and_unreleased(self) -> None:
        self.write_poms("0.1.0")
        changelog = CHANGELOG.replace("## [Unreleased]\n\n### Added\n- PROJ-2: CI and test environment.\n\n", "")
        (self.tmp / "CHANGELOG.md").write_text(changelog, encoding="utf-8")
        run = self.run_script("next-snapshot", "0.1.0")
        self.assert_ok(run)
        self.assertEqual(run.stdout.strip(), "0.1.1-SNAPSHOT")
        self.assertIn("<version>0.1.1-SNAPSHOT</version>", (self.tmp / MODULES[0] / "pom.xml").read_text())
        text = (self.tmp / "CHANGELOG.md").read_text()
        self.assertLess(text.index("## [Unreleased]"), text.index("## [0.1.0]"))


class ResolveModeTest(FakeRepo):
    def setUp(self) -> None:
        super().setUp()
        self.git("init", "-q", "-b", "main")
        self.git("add", ".")
        self.git("commit", "-q", "-m", "init")
        self.main = self.git("rev-parse", "HEAD").stdout.strip()
        self.git("update-ref", "refs/remotes/origin/main", self.main)
        self.api = FakeServer()
        self.addCleanup(self.api.close)
        self.registry = FakeRegistry()
        self.addCleanup(self.registry.close)
        self.output = self.tmp / "output"

    def git(self, *args: str) -> subprocess.CompletedProcess:
        env = {
            **self.env,
            "GIT_AUTHOR_NAME": "t",
            "GIT_AUTHOR_EMAIL": "t@example.invalid",
            "GIT_COMMITTER_NAME": "t",
            "GIT_COMMITTER_EMAIL": "t@example.invalid",
            "GIT_CONFIG_GLOBAL": os.devnull,
            "GIT_CONFIG_NOSYSTEM": "1",
        }
        return subprocess.run(["git", *args], cwd=self.tmp, capture_output=True, text=True, env=env, check=True)

    def resolve(self, **env: str) -> subprocess.CompletedProcess:
        base = {
            "GITHUB_OUTPUT": str(self.output),
            "GITHUB_REPOSITORY": "org/off-catalogue",
            "GITHUB_API_URL": self.api.url,
            "RELEASE_IMAGE": self.registry.image,
        }
        return self.run_script("resolve-mode", env={**base, **env})

    def outputs(self) -> dict[str, str]:
        return dict(line.split("=", 1) for line in self.output.read_text().splitlines())

    def tag_push(self, tag: str) -> dict[str, str]:
        return {"GITHUB_EVENT_NAME": "push", "GITHUB_REF_TYPE": "tag", "GITHUB_REF_NAME": tag}

    def test_pull_request_is_a_dry_run_of_the_pom_version(self) -> None:
        self.assert_ok(self.resolve(GITHUB_EVENT_NAME="pull_request"))
        self.assertEqual(
            self.outputs(), {"version": "0.1.0", "dry-run": "true", "changelog": "warn", "commit": self.main}
        )

    def test_manual_run_with_a_version(self) -> None:
        self.assert_ok(self.resolve(GITHUB_EVENT_NAME="workflow_dispatch", INPUT_DRY_RUN="true", INPUT_VERSION="0.2.0"))
        self.assertEqual(self.outputs()["version"], "0.2.0")
        self.assertEqual(self.outputs()["changelog"], "strict")

    def test_manual_run_cannot_release(self) -> None:
        self.assert_fails(self.resolve(GITHUB_EVENT_NAME="workflow_dispatch", INPUT_DRY_RUN="false"), "dry run only")

    def test_wrong_tag_forms_fail_before_anything_is_built(self) -> None:
        for tag in ("v1.2", "v1.2.3-rc.1", "1.2.3", "v01.2.3"):
            self.assert_fails(self.resolve(**self.tag_push(tag)), "is not v<major>.<minor>.<patch>")
        self.assertFalse(self.output.exists())

    def test_branch_push_fails(self) -> None:
        run = self.resolve(GITHUB_EVENT_NAME="push", GITHUB_REF_TYPE="branch", GITHUB_REF_NAME="main")
        self.assert_fails(run, "runs on tags only")

    def test_tag_not_on_main_fails(self) -> None:
        self.git("switch", "-q", "-c", "side")
        (self.tmp / "side.txt").write_text("x")
        self.git("add", "side.txt")
        self.git("commit", "-q", "-m", "side")
        self.assert_fails(self.resolve(**self.tag_push("v0.1.0")), "not on main")

    def test_tag_on_main_is_a_release(self) -> None:
        self.registry.missing("0.1.0")
        self.assert_ok(self.resolve(**self.tag_push("v0.1.0")))
        self.assertEqual(
            self.outputs(), {"version": "0.1.0", "dry-run": "false", "changelog": "strict", "commit": self.main}
        )

    def test_existing_github_release_fails(self) -> None:
        self.api.routes["/repos/org/off-catalogue/releases/tags/v0.1.0"] = (200, b'{"tag_name":"v0.1.0"}', {})
        self.assert_fails(self.resolve(**self.tag_push("v0.1.0")), "already released (GitHub Release")

    def test_existing_image_tag_fails(self) -> None:
        self.registry.manifest("0.1.0", b'{"schemaVersion":2}')
        self.assert_fails(self.resolve(**self.tag_push("v0.1.0")), "already released (image tag")

    def test_unreadable_package_is_checked_again_later(self) -> None:
        self.registry.missing("0.1.0")
        self.registry.denied = True
        run = self.resolve(**self.tag_push("v0.1.0"))
        self.assert_ok(run)
        self.assertIn("checked again before the push", run.stderr)

    def test_github_api_error_fails(self) -> None:
        self.api.routes["/repos/org/off-catalogue/releases/tags/v0.1.0"] = (500, b"{}", {})
        self.assert_fails(self.resolve(**self.tag_push("v0.1.0")), "could not check")


class RegistryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.registry = FakeRegistry()
        self.addCleanup(self.registry.close)

    def test_digest_of_an_existing_tag(self) -> None:
        body = b'{"schemaVersion":2,"manifests":[]}'
        expected = self.registry.manifest("0.1.0", body)
        self.assertEqual(registry_lib.Registry(self.registry.image).digest("0.1.0"), expected)

    def test_missing_tag(self) -> None:
        self.registry.missing("0.1.0")
        self.assertIsNone(registry_lib.Registry(self.registry.image).digest("0.1.0"))

    def test_denied(self) -> None:
        self.registry.missing("0.1.0")
        self.registry.denied = True
        with self.assertRaises(registry_lib.Denied):
            registry_lib.Registry(self.registry.image).digest("0.1.0")

    def test_tags(self) -> None:
        self.assertEqual(registry_lib.Registry(self.registry.image).tags(), [])
        self.registry.tag_list = ["0.1.0", "0.1"]
        self.assertEqual(registry_lib.Registry(self.registry.image).tags(), ["0.1.0", "0.1"])

    def test_tags_follow_the_lower_case_link_header(self) -> None:
        tags_path = f"/v2/{self.registry.repository}/tags/list"
        next_path = f"{tags_path}?last=0.1&n=1000"

        def page(tags: list[str], headers: dict[str, str]):
            def answer(handler):
                challenge = self.registry._challenge(handler)
                if challenge:
                    return challenge
                return 200, json.dumps({"tags": tags}).encode(), headers

            return (0, answer, {})

        self.registry.routes[f"{tags_path}?n=1000"] = page(["0.1.0", "0.1"], {"link": f'<{next_path}>; rel="next"'})
        self.registry.routes[next_path] = page(["0.1.1"], {})
        self.assertEqual(registry_lib.Registry(self.registry.image).tags(), ["0.1.0", "0.1", "0.1.1"])

    def test_minor_tag_moves_only_to_the_highest_patch(self) -> None:
        tags = ["0.1.3", "0.1", "0.2.0", "0.2", "sha-abc"]
        self.assertTrue(registry_lib.minor_tag_moves("0.1.4", tags))
        self.assertTrue(registry_lib.minor_tag_moves("0.2.1", tags))
        self.assertFalse(registry_lib.minor_tag_moves("0.1.2", tags))
        self.assertTrue(registry_lib.minor_tag_moves("0.3.0", []))

    def test_publish_action(self) -> None:
        self.assertEqual(registry_lib.publish_action(None, DIGEST_A), "push")
        self.assertEqual(registry_lib.publish_action(DIGEST_A, DIGEST_A), "skip")
        self.assertEqual(registry_lib.publish_action(DIGEST_B, DIGEST_A), "refuse")

    def run_cli(self, *args: str, actions: bool = False) -> subprocess.CompletedProcess:
        env = {k: v for k, v in os.environ.items() if not k.startswith("GITHUB_")}
        if actions:
            env["GITHUB_ACTIONS"] = "true"
        return subprocess.run(
            [sys.executable, str(SCRIPTS / "registry"), *args], capture_output=True, text=True, env=env
        )

    def test_cli_publish_action(self) -> None:
        self.registry.missing("0.1.0")
        run = self.run_cli("publish-action", self.registry.image, "0.1.0", DIGEST_A)
        self.assertEqual(run.stdout.strip(), "push", run.stderr)
        tested = self.registry.manifest("0.1.0", b'{"tested":true}')
        run = self.run_cli("publish-action", self.registry.image, "0.1.0", tested)
        self.assertEqual(run.stdout.strip(), "skip", run.stderr)
        run = self.run_cli("publish-action", self.registry.image, "0.1.0", DIGEST_A)
        self.assertNotEqual(run.returncode, 0)
        self.assertIn("never moved", run.stderr)

    def test_cli_minor_tag(self) -> None:
        self.registry.tag_list = ["0.1.5", "0.1"]
        self.assertEqual(self.run_cli("minor-tag", self.registry.image, "0.1.4").stdout.strip(), "keep")
        self.assertEqual(self.run_cli("minor-tag", self.registry.image, "0.1.6").stdout.strip(), "move")

    def test_cli_in_actions_prints_only_its_result_on_stdout(self) -> None:
        # The first release: GHCR answers "denied" for the package that does not exist yet. The
        # workflow captures stdout as the result (action=$(...), minor_tag=$(...)), so the
        # warning's annotation must go to stderr, or the result is no longer "push" or "move".
        self.registry.missing("0.1.0")
        self.registry.denied = True
        run = self.run_cli("publish-action", self.registry.image, "0.1.0", DIGEST_A, actions=True)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(run.stdout, "push\n")
        self.assertIn("::warning::", run.stderr)
        run = self.run_cli("minor-tag", self.registry.image, "0.1.0", actions=True)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(run.stdout, "move\n")
        self.assertIn("::warning::", run.stderr)
        # An error's annotation goes to stderr as well
        self.registry.denied = False
        self.registry.manifest("0.1.0", b'{"other":true}')
        run = self.run_cli("publish-action", self.registry.image, "0.1.0", DIGEST_A, actions=True)
        self.assertNotEqual(run.returncode, 0)
        self.assertEqual(run.stdout, "")
        self.assertIn("::error::", run.stderr)


class CheckEnvironmentTest(unittest.TestCase):
    def setUp(self) -> None:
        self.api = FakeServer()
        self.addCleanup(self.api.close)

    def check(self) -> subprocess.CompletedProcess:
        env = {k: v for k, v in os.environ.items() if not k.startswith("GITHUB_")}
        env.update({"GITHUB_REPOSITORY": "org/off-catalogue", "GITHUB_API_URL": self.api.url})
        return subprocess.run(
            [sys.executable, str(SCRIPTS / "check-environment")], capture_output=True, text=True, env=env
        )

    def environment(self, rules: list) -> None:
        body = json.dumps({"name": "release", "protection_rules": rules}).encode()
        self.api.routes["/repos/org/off-catalogue/environments/release"] = (200, body, {})

    def test_missing_environment_fails(self) -> None:
        run = self.check()
        self.assertNotEqual(run.returncode, 0)
        self.assertIn("does not exist", run.stderr)

    def test_environment_without_reviewer_fails(self) -> None:
        self.environment([{"type": "branch_policy"}])
        run = self.check()
        self.assertNotEqual(run.returncode, 0)
        self.assertIn("no required reviewer", run.stderr)
        self.environment([{"type": "required_reviewers", "reviewers": []}])
        self.assertNotEqual(self.check().returncode, 0)

    def test_environment_with_reviewer_passes(self) -> None:
        self.environment(
            [{"type": "required_reviewers", "reviewers": [{"type": "User", "reviewer": {"login": "maintainer"}}]}]
        )
        run = self.check()
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn("maintainer", run.stdout)


class ReleaseNotesTest(FakeRepo):
    def scan(self) -> Path:
        report = {
            "Results": [
                {
                    "Target": "off-catalogue (ubuntu 24.04)",
                    "Vulnerabilities": [
                        {"VulnerabilityID": "CVE-1", "PkgName": "libx", "InstalledVersion": "1", "Severity": "CRITICAL"},
                        {
                            "VulnerabilityID": "CVE-2",
                            "PkgName": "liby",
                            "InstalledVersion": "2",
                            "FixedVersion": "3",
                            "Severity": "CRITICAL",
                        },
                    ],
                }
            ]
        }
        path = self.tmp / "scan.json"
        path.write_text(json.dumps(report))
        return path

    def test_notes(self) -> None:
        run = self.run_script(
            "release-notes", "0.1.0", "--image", "ghcr.io/org/off-catalogue", "--digest", DIGEST_A, "--scan", str(self.scan())
        )
        self.assert_ok(run)
        self.assertIn("PROJ-4: Artifact store.", run.stdout)
        self.assertNotIn("PROJ-2", run.stdout)
        self.assertIn(f"ghcr.io/org/off-catalogue@{DIGEST_A}", run.stdout)
        self.assertIn("`0.1.0` and `0.1`", run.stdout)
        self.assertIn("CVE-1 in libx", run.stdout)
        self.assertNotIn("CVE-2", run.stdout)
        self.assertIn("gh attestation verify", run.stdout)

    def test_notes_when_the_minor_tag_stays(self) -> None:
        run = self.run_script("release-notes", "0.1.0", "--image", "i/x", "--digest", DIGEST_A, "--minor-tag", "keep")
        self.assert_ok(run)
        self.assertIn("`0.1` stays", run.stdout)

    def test_missing_section_fails_unless_dry_run(self) -> None:
        self.assert_fails(self.run_script("release-notes", "0.2.0", "--image", "i/x", "--digest", DIGEST_A), "no section")
        run = self.run_script("release-notes", "0.2.0", "--image", "i/x", "--digest", DIGEST_A, "--fallback-unreleased")
        self.assert_ok(run)
        self.assertIn("PROJ-2", run.stdout)


class ChangelogSectionTest(FakeRepo):
    def test_section(self) -> None:
        run = self.run_script("changelog-section", "0.1.0")
        self.assert_ok(run)
        self.assertIn("PROJ-4", run.stdout)


class ImageSbomTest(unittest.TestCase):
    def build_archive(self, with_sbom: bool = True) -> tuple[Path, str]:
        tmp = Path(tempfile.mkdtemp(prefix="ofc-oci-test-"))
        self.addCleanup(shutil.rmtree, tmp, ignore_errors=True)
        blobs: dict[str, bytes] = {}

        def blob(data: bytes) -> str:
            digest = "sha256:" + hashlib.sha256(data).hexdigest()
            blobs[digest] = data
            return digest

        statement = json.dumps(
            {"predicateType": "https://spdx.dev/Document", "predicate": {"spdxVersion": "SPDX-2.3", "packages": [{}]}}
        ).encode()
        layers = []
        if with_sbom:
            layers.append(
                {
                    "mediaType": "application/vnd.in-toto+json",
                    "digest": blob(statement),
                    "size": len(statement),
                    "annotations": {"in-toto.io/predicate-type": "https://spdx.dev/Document"},
                }
            )
        attestation = json.dumps({"schemaVersion": 2, "layers": layers}).encode()
        index = json.dumps(
            {
                "schemaVersion": 2,
                "mediaType": "application/vnd.oci.image.index.v1+json",
                "manifests": [
                    {"mediaType": "application/vnd.oci.image.manifest.v1+json", "digest": blob(b"{}"), "size": 2},
                    {
                        "mediaType": "application/vnd.oci.image.manifest.v1+json",
                        "digest": blob(attestation),
                        "size": len(attestation),
                        "annotations": {"vnd.docker.reference.type": "attestation-manifest"},
                    },
                ],
            }
        ).encode()
        index_digest = blob(index)
        layout = json.dumps(
            {"schemaVersion": 2, "manifests": [{"mediaType": "application/vnd.oci.image.index.v1+json", "digest": index_digest}]}
        ).encode()
        path = tmp / "image.tar"
        with tarfile.open(path, "w") as archive:
            for name, data in [("index.json", layout)] + [
                (f"blobs/sha256/{d.split(':')[1]}", b) for d, b in blobs.items()
            ]:
                info = tarfile.TarInfo(name)
                info.size = len(data)
                archive.addfile(info, io.BytesIO(data))
        return path, index_digest

    def run_sbom(self, *args: str) -> subprocess.CompletedProcess:
        return subprocess.run([sys.executable, str(SCRIPTS / "image-sbom"), *args], capture_output=True, text=True)

    def test_extracts_the_spdx_document(self) -> None:
        archive, digest = self.build_archive()
        out = archive.parent / "sbom.json"
        run = self.run_sbom(str(archive), str(out), "--digest", digest)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(json.loads(out.read_text())["spdxVersion"], "SPDX-2.3")

    def test_wrong_digest_fails(self) -> None:
        archive, _ = self.build_archive()
        run = self.run_sbom(str(archive), str(archive.parent / "sbom.json"), "--digest", DIGEST_A)
        self.assertNotEqual(run.returncode, 0)
        self.assertIn("not the tested image", run.stderr)

    def test_image_without_sbom_fails(self) -> None:
        archive, _ = self.build_archive(with_sbom=False)
        run = self.run_sbom(str(archive), str(archive.parent / "sbom.json"))
        self.assertNotEqual(run.returncode, 0)
        self.assertIn("no SPDX SBOM", run.stderr)


class CheckJarsTest(unittest.TestCase):
    def jar(self, version: str) -> Path:
        tmp = Path(tempfile.mkdtemp(prefix="ofc-jar-test-"))
        self.addCleanup(shutil.rmtree, tmp, ignore_errors=True)
        path = tmp / "off-catalogue-core.jar"
        with zipfile.ZipFile(path, "w") as jar:
            jar.writestr("META-INF/MANIFEST.MF", f"Manifest-Version: 1.0\nImplementation-Version: {version}\n")
        return path

    def run_check(self, *args: str) -> subprocess.CompletedProcess:
        return subprocess.run([sys.executable, str(SCRIPTS / "check-jars"), *args], capture_output=True, text=True)

    def test_matching_version(self) -> None:
        run = self.run_check("0.1.0", str(self.jar("0.1.0")))
        self.assertEqual(run.returncode, 0, run.stderr)

    def test_other_version_fails(self) -> None:
        run = self.run_check("0.1.0", str(self.jar("0.1.0-SNAPSHOT")))
        self.assertNotEqual(run.returncode, 0)
        self.assertIn("Implementation-Version is '0.1.0-SNAPSHOT'", run.stderr)


if __name__ == "__main__":
    unittest.main()

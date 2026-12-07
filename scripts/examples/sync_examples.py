#!/usr/bin/env python3
"""Replace the vendored OFF worked examples with those of an off-specification commit (PROJ-11).

Usage::

    scripts/examples/sync_examples.py <commit> [--repository <url or path>] [--root <dir>]

The script clones the specification repository (bare) into a temporary directory, takes every file
of the examples ``appendix-a``, ``inspire-road-network`` and ``tree-vitality-orthoimagery`` below
``spec/0.3/examples/`` at ``<commit>`` exactly as Git stores them (no checkout, so no line-ending
conversion), replaces ``vendor/off-specification/examples/`` with them and rewrites
``vendor/off-specification/SOURCE.md`` (repository, commit, path, dates, license) and
``vendor/off-specification/SHA256SUMS``.

It is run by a person. It is the only command of the repository that downloads the examples: no
test, build or environment does. Python standard library and git only.

After a sync, run ``./mvnw -B verify`` (the vendored files against their digests, the signed
reports against the digests the examples pin) and the example environment's E2E run; the scenario
checks read every expected value from the new files, so no test value needs editing.
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

REPOSITORY = "https://github.com/open-fitness-framework/off-specification.git"
EXAMPLES_PATH = "spec/0.3/examples"
EXAMPLES = ("appendix-a", "inspire-road-network", "tree-vitality-orthoimagery")
VENDOR = Path("vendor") / "off-specification"
TARGET = "examples"
SOURCE_NOTE = "SOURCE.md"
DIGESTS = "SHA256SUMS"


class SyncError(Exception):
    """The sync cannot be completed; nothing in the repository was changed."""


def git(*args: str, cwd: Path | None = None) -> bytes:
    """Runs git and returns its standard output; raises SyncError on failure."""
    try:
        completed = subprocess.run(  # noqa: S603 - fixed git command, no shell
            ["git", *args], cwd=cwd, capture_output=True, check=False
        )
    except OSError as error:
        raise SyncError(f"cannot run git: {error}") from None
    if completed.returncode != 0:
        message = completed.stderr.decode("utf-8", "replace").strip()
        raise SyncError(f"git {args[0]} failed: {message}")
    return completed.stdout


def example_files(clone: Path, commit: str) -> dict[str, bytes]:
    """Every file of the vendored examples at ``commit``: path below the examples folder → bytes."""
    files: dict[str, bytes] = {}
    for example in EXAMPLES:
        prefix = f"{EXAMPLES_PATH}/{example}"
        listing = git("ls-tree", "-r", "-z", "--full-tree", commit, "--", prefix, cwd=clone)
        found = False
        for record in listing.split(b"\0"):
            if not record:
                continue
            meta, _, raw_path = record.partition(b"\t")
            _mode, kind, blob = meta.decode("ascii").split(" ")
            path = raw_path.decode("utf-8")
            if kind != "blob":
                raise SyncError(f"{path} is a {kind}, not a file")
            if path.endswith(".jwt"):
                raise SyncError(f"{path} is a signed report; signed reports are never vendored")
            files[path[len(EXAMPLES_PATH) + 1 :]] = git("cat-file", "blob", blob, cwd=clone)
            found = True
        if not found:
            raise SyncError(f"{prefix} does not exist at commit {commit}")
    return files


def digest_list(files: dict[str, bytes]) -> str:
    """``SHA256SUMS`` text: one ``<sha256>  examples/<path>`` line per file, sorted by path."""
    return "".join(
        f"{hashlib.sha256(files[path]).hexdigest()}  {TARGET}/{path}\n" for path in sorted(files)
    )


def source_note(repository: str, commit: str, committed: str, synced: str) -> str:
    """The text of ``SOURCE.md``."""
    examples = ", ".join(f"`{name}`" for name in EXAMPLES)
    return f"""# Vendored OFF worked examples

`examples/` is an unchanged copy of the worked examples {examples} of the OFF specification
(Appendix A and the guides "Checking INSPIRE conformity of a road network" and "Selecting
orthoimagery for tree-vitality training data"). Do not edit it by hand: a defect is raised on the
specification repository, and the copy is updated only with `scripts/examples/sync_examples.py`.

| | |
|---|---|
| Repository | {repository} |
| Commit | `{commit}` |
| Path | `{EXAMPLES_PATH}/` ({examples}) |
| Commit date | {committed} |
| Synced | {synced} |

`SHA256SUMS` lists the SHA-256 of every file of `examples/`; the tests compare the copy with it and
with the digests in each example's `artifacts.json`.

## License

The specification repository licenses its code components under the Apache License 2.0:
"Examples, JSON Schemas, JSON-LD contexts, test vectors and conformance tests are licensed under the
Apache License 2.0" (README of the repository, section "License"). The vendored examples keep this
license; its text is in `LICENSE` next to this note. Copyright the authors of the OFF
specification.

## Test keys

`examples/*/src/keys/TEST-ONLY-*.private.jwk.json` are private keys the specification publishes
for testing only. They are not secret and carry no authority. They are the only private keys in
this repository. The signed reports are not committed (`.gitignore`): the example environment and
the tests sign the credentials when they load them (ES256, deterministic signatures as in RFC 6979),
which gives exactly the bytes whose digests the examples pin.
"""


def sync(commit: str, repository: str, root: Path, today: datetime.date) -> str:
    """Replaces the vendored examples with those of ``commit``; returns the full commit id."""
    vendor = root / VENDOR
    with tempfile.TemporaryDirectory(prefix="ofc-sync-examples-") as temporary:
        clone = Path(temporary) / "off-specification"
        git("clone", "--quiet", "--bare", repository, str(clone))
        full = git("rev-parse", "--verify", f"{commit}^{{commit}}", cwd=clone).decode().strip()
        committed = git("show", "-s", "--format=%cs", full, cwd=clone).decode().strip()
        files = example_files(clone, full)
    target = vendor / TARGET
    if target.exists():
        shutil.rmtree(target)
    for path, data in sorted(files.items()):
        destination = target.joinpath(*path.split("/"))
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(data)
    note = source_note(repository, full, committed, today.isoformat())
    (vendor / SOURCE_NOTE).write_bytes(note.encode("utf-8"))
    (vendor / DIGESTS).write_bytes(digest_list(files).encode("utf-8"))
    return full


def main(argv: list[str] | None = None) -> int:
    """Command line entry point; exit 0 on success, 1 if the sync failed."""
    parser = argparse.ArgumentParser(
        description="Replace the vendored OFF worked examples with those of a commit."
    )
    parser.add_argument("commit", help="commit of off-specification (full or abbreviated)")
    parser.add_argument("--repository", default=REPOSITORY, help="URL or path to clone")
    parser.add_argument("--root", type=Path, default=Path(), help="repository root")
    args = parser.parse_args(argv)
    try:
        full = sync(
            args.commit,
            args.repository,
            args.root,
            datetime.datetime.now(datetime.timezone.utc).date(),
        )
    except SyncError as error:
        print(f"sync failed: {error}", file=sys.stderr)
        return 1
    print(f"vendored {', '.join(EXAMPLES)} of {full} into {VENDOR / TARGET}")
    print("next: ./mvnw -B verify, then the example environment's E2E run")
    return 0


if __name__ == "__main__":
    sys.exit(main())

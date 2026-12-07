"""Shared helpers of the release scripts (PROJ-14, adapted from off-engine's release). Standard library only."""

from __future__ import annotations

import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import NoReturn

POM_NS = "http://maven.apache.org/POM/4.0.0"
NS = {"m": POM_NS}
RELEASE_VERSION = re.compile(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
SNAPSHOT_VERSION = re.compile(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)-SNAPSHOT")
TIMESTAMP = re.compile(
    r"(<project\.build\.outputTimestamp>)([^<]*)(</project\.build\.outputTimestamp>)"
)
IMAGE_NAME = "ghcr.io/open-fitness-framework/off-catalogue"
REPOSITORY = "open-fitness-framework/off-catalogue"


def fail(message: str) -> NoReturn:
    print(f"ERROR: {message}", file=sys.stderr)
    if _in_actions():
        # One annotation line: newlines would cut the message in the run summary
        _annotate("error", message)
    sys.exit(1)


def warn(message: str) -> None:
    print(f"WARNING: {message}", file=sys.stderr)
    if _in_actions():
        _annotate("warning", message)


def _annotate(level: str, message: str) -> None:
    # On stderr, never stdout: the workflow captures the stdout of some scripts as their result
    # (e.g. action=$(scripts/release/registry publish-action ...)), and an annotation there would
    # become part of that result. The runner reads workflow commands on stderr too.
    print(f"::{level}::" + message.replace("\n", "%0A"), file=sys.stderr)


def _in_actions() -> bool:
    return os.environ.get("GITHUB_ACTIONS") == "true"


def root() -> Path:
    """The repository root: the folder above scripts/release (also in a temporary copy).

    RELEASE_ROOT overrides it (script tests run against a temporary copy of the POMs).
    """
    override = os.environ.get("RELEASE_ROOT")
    if override:
        return Path(override)
    return Path(__file__).resolve().parents[2]


def require_release_version(version: str) -> None:
    if not RELEASE_VERSION.fullmatch(version):
        fail(
            f"'{version}' is not a release version <major>.<minor>.<patch> "
            "(digits only, no leading zeros, no suffix such as -SNAPSHOT or -rc.1)"
        )


def version_key(version: str) -> tuple[int, int, int]:
    match = RELEASE_VERSION.fullmatch(version)
    if match is None:
        raise ValueError(version)
    major, minor, patch = match.groups()
    return int(major), int(minor), int(patch)


def pom_files(base: Path) -> list[Path]:
    """The parent POM and the POM of every module it lists."""
    parent = base / "pom.xml"
    poms = [parent]
    tree = ET.parse(parent)
    for module in tree.getroot().findall("m:modules/m:module", NS):
        poms.append(base / (module.text or "").strip() / "pom.xml")
    return poms


def pom_version(pom: Path) -> tuple[str, str]:
    """(artifactId, version) of a POM; the version is the project's or else the parent's."""
    project = ET.parse(pom).getroot()
    artifact = project.findtext("m:artifactId", default="?", namespaces=NS)
    version = project.findtext("m:version", namespaces=NS)
    if version is None:
        version = project.findtext("m:parent/m:version", default="", namespaces=NS)
    return artifact, version.strip()


def project_version(base: Path) -> str:
    return pom_version(base / "pom.xml")[1]


def changelog_sections(text: str) -> dict[str, str]:
    """Level-2 sections of a Keep a Changelog file: heading key ("Unreleased", "0.1.0") -> body.

    Link reference definitions at the end of the file belong to no section.
    """
    sections: dict[str, str] = {}
    current: str | None = None
    lines: list[str] = []

    def close() -> None:
        if current is not None:
            sections[current] = "\n".join(lines).strip("\n")

    for line in text.splitlines():
        heading = re.match(r"^## \[([^\]]+)\]", line)
        if heading or re.match(r"^\[[^\]]+\]: \S+", line):
            close()
            current = heading.group(1) if heading else None
            lines = []
        elif current is not None:
            lines.append(line)
    close()
    return sections


def write_outputs(values: dict[str, str]) -> None:
    """Step outputs: appended to $GITHUB_OUTPUT, or printed outside GitHub Actions."""
    target = os.environ.get("GITHUB_OUTPUT")
    lines = "".join(f"{key}={value}\n" for key, value in values.items())
    if target:
        with open(target, "a", encoding="utf-8") as out:
            out.write(lines)
    else:
        sys.stdout.write(lines)

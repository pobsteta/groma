#!/usr/bin/env python3
"""Versions AAAA.M.N as in nemeton (mission 400). VERSION is the source of truth.

Between two releases it holds AAAA.M.N.9000 (N = last published). Publishing is
merging a PR that sets the stable number and adds its CHANGELOG.md entry.

  version.py check              versions of all parts and journal agree (CI)
  version.py set 2026.12.2      write the number in VERSION and every part
  version.py decide [--released]   GitHub outputs: publish=…, version=…
  version.py notes              journal entry of VERSION (release notes)
"""

from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path
from typing import NamedTuple

# Parts that carry a copy of VERSION; each pattern captures what surrounds it.
_PYPROJECT = r'(?m)^(version = ")[^"]*(")'
_DUNDER = r'(?m)^(__version__ = ")[^"]*(")'
COPIES = {
    "core/pyproject.toml": _PYPROJECT,
    "server/pyproject.toml": _PYPROJECT,
    "core/src/groma/__init__.py": _DUNDER,
    "server/src/groma_server/__init__.py": _DUNDER,
    "android/app/build.gradle.kts": r'(?m)^(val versionGroma = ")[^"]*(")',
}
_VERSION = re.compile(r"(\d{4})\.([1-9]|1[0-2])\.([1-9]\d*)(\.9000)?")
_ENTRY = re.compile(r"(?m)^## \[?v?(\d+(?:\.\d+)+)\]?.*$")


class Decision(NamedTuple):
    publish: bool
    reason: str
    warning: bool = False


def parse(version: str) -> tuple[int, int, int, bool]:
    match = _VERSION.fullmatch(version)
    if not match:
        raise ValueError(f"version « {version} » : attendu AAAA.M.N ou AAAA.M.N.9000")
    year, month, number = (int(g) for g in match.groups()[:3])
    return year, month, number, match[4] is not None


def notes(journal: str, version: str) -> str:
    """Body of the head entry of the journal, which must be `version`."""
    head = _ENTRY.search(journal)
    if not head or head[1] != version:
        found = head[1] if head else "aucune"
        raise ValueError(f"CHANGELOG.md : entrée de tête {found}, attendu {version}")
    following = _ENTRY.search(journal, head.end())
    return journal[head.end() : following.start() if following else None].strip()


def decide(
    version: str, journal: str, tags: list[str], tag_on_head: bool, released: bool
) -> Decision:
    year, month, number, development = parse(version)
    notes(journal, version.removesuffix(".9000"))
    if development:
        return Decision(False, f"{version} : entre deux versions, rien à publier")
    tag = f"v{version}"
    if tag in tags:
        if released:
            return Decision(False, f"{tag} déjà publiée")
        if tag_on_head:
            return Decision(True, f"{tag} posé sans release : on la crée")
        return Decision(False, f"{tag} désigne un autre commit et n'a pas de release", True)
    calendar = [
        tuple(map(int, m.groups())) for t in tags if (m := re.fullmatch(r"v(\d{4})\.(\d+)\.(\d+)", t))
    ]
    if calendar and (year, month, number) <= (top := max(calendar)):
        raise ValueError(f"version {version} : pas supérieure à v{'.'.join(map(str, top))}")
    pattern = re.compile(rf"v{year}\.{month}\.(\d+)")
    last = max((int(m[1]) for t in tags if (m := pattern.fullmatch(t))), default=0)
    if number != last + 1:
        raise ValueError(f"version {version} : le numéro attendu est {year}.{month}.{last + 1}")
    return Decision(True, f"publication de {tag}")


def read_versions(root: Path) -> dict[str, str]:
    found = {"VERSION": (root / "VERSION").read_text().strip()}
    for name, pattern in COPIES.items():
        match = re.search(pattern, (root / name).read_text())
        if not match:
            raise ValueError(f"{name} : ligne de version introuvable")
        found[name] = match[0][len(match[1]) : -len(match[2])]
    return found


def check(root: Path) -> str:
    versions = read_versions(root)
    version = versions["VERSION"]
    for name, other in versions.items():
        if other != version:
            raise ValueError(f"{name} porte {other}, VERSION porte {version}")
    parse(version)
    notes((root / "CHANGELOG.md").read_text(), version.removesuffix(".9000"))
    return version


def set_version(root: Path, version: str) -> None:
    parse(version)
    (root / "VERSION").write_text(version + "\n")
    for name, pattern in COPIES.items():
        path = root / name
        path.write_text(re.sub(pattern, rf"\g<1>{version}\g<2>", path.read_text()))


def _git(*args: str) -> str:
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout


def main(argv: list[str]) -> None:
    root = Path(__file__).resolve().parents[2]
    command = argv[0] if argv else "check"
    if command == "set":
        set_version(root, argv[1])
        return
    version = check(root)
    journal = (root / "CHANGELOG.md").read_text()
    if command == "notes":
        print(notes(journal, version))
    elif command == "decide":
        tags = _git("tag", "--list", "v*").split()
        on_head = f"v{version}" in _git("tag", "--points-at", "HEAD").split()
        decision = decide(version, journal, tags, on_head, "--released" in argv)
        if decision.warning:
            print(f"::warning::{decision.reason}", file=sys.stderr)
        print(decision.reason, file=sys.stderr)
        print(f"publish={str(decision.publish).lower()}\nversion={version}")
    else:
        print(version)


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except ValueError as error:
        sys.exit(f"::error::{error}")

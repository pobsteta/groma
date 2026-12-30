"""Release decision and version consistency (mission 400)."""

import shutil
from pathlib import Path

import pytest

import version as v

REPO = Path(__file__).resolve().parents[2]
JOURNAL = "# Changelog\n\n## [2026.12.2](url) (2026-12-30)\n\n* b\n\n## 2026.12.1\n\n* a\n"


def decide(version, journal=JOURNAL, tags=(), on_head=False, released=False):
    return v.decide(version, journal, list(tags), on_head, released)


def test_stable_is_published():
    assert decide("2026.12.2", tags=["v2026.12.1"]).publish


def test_development_version_publishes_nothing():
    assert not decide("2026.12.2.9000", tags=["v2026.12.2"]).publish


def test_existing_release_publishes_nothing():
    d = decide("2026.12.2", tags=["v2026.12.2"], released=True)
    assert not d.publish and not d.warning


def test_tag_on_same_commit_without_release_is_completed():
    assert decide("2026.12.2", tags=["v2026.12.2"], on_head=True).publish


def test_tag_on_other_commit_without_release_warns():
    d = decide("2026.12.2", tags=["v2026.12.2"])
    assert not d.publish and d.warning


@pytest.mark.parametrize("bad", ["2026.01.1", "2026.12.02", "2026.12.2.9001", "2026.12", "2026.13.1"])
def test_malformed_version_is_refused(bad):
    with pytest.raises(ValueError):
        decide(bad)


@pytest.mark.parametrize("version", ["2026.12.3", "2026.12.3.9000", "2026.12.1"])
def test_journal_not_matching_is_refused(version):
    with pytest.raises(ValueError):
        decide(version)


@pytest.mark.parametrize("tags", [[], ["v2026.12.1", "v2026.12.2"]])
def test_number_must_follow_last_tag_of_the_month(tags):
    journal = "## 2026.12.4\n"
    with pytest.raises(ValueError):
        decide("2026.12.4", journal, tags)


def test_month_restarts_at_one():
    assert decide("2027.1.1", "## 2027.1.1\n", ["v2026.12.7"]).publish


def test_notes_are_the_head_entry():
    assert v.notes(JOURNAL, "2026.12.2") == "* b"


def test_repository_is_consistent():
    v.check(REPO)


def test_set_version_updates_every_part(tmp_path):
    for name in ["VERSION", "CHANGELOG.md", *v.COPIES]:
        (tmp_path / name).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy(REPO / name, tmp_path / name)
    v.set_version(tmp_path, "2030.1.1.9000")
    assert set(v.read_versions(tmp_path).values()) == {"2030.1.1.9000"}


def test_diverging_copy_is_refused(tmp_path):
    for name in ["VERSION", "CHANGELOG.md", *v.COPIES]:
        (tmp_path / name).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy(REPO / name, tmp_path / name)
    v.set_version(tmp_path, "2030.1.1.9000")
    path = tmp_path / "server/pyproject.toml"
    path.write_text(path.read_text().replace("2030.1.1.9000", "2030.1.1"))
    with pytest.raises(ValueError, match="server/pyproject.toml"):
        v.check(tmp_path)


def test_stable_below_the_greatest_tag_is_refused():
    with pytest.raises(ValueError, match="v2027.1.1"):
        decide("2026.12.3", "## 2026.12.3\n", ["v2026.12.2", "v2027.1.1"])


def test_older_tag_on_same_commit_is_still_completed():
    tags = ["v2026.12.2", "v2027.1.1"]
    assert decide("2026.12.2", tags=tags, on_head=True).publish

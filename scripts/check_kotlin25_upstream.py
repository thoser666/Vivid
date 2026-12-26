#!/usr/bin/env python3
"""Upstream-Waechter fuer den Kotlin-2.5-Blocker (#504, Tracking #605).

Prueft taeglich (und per workflow_dispatch), ob beide Upstream-Blocker
gefallen sind:

  CodeQL: github/codeql#23167 geschlossen, PR github/codeql#23511 gemergt und
          die neueste CodeQL-CLI-Version >= 2.27.8 (Bundle-Lag-Lehre: ein
          geschlossenes Issue allein reicht nicht).
  Hilt:   neueste stabile com.google.dagger:hilt-android-Version auf Maven
          Central; ihr dagger-compiler-POM muss kotlin-metadata-jvm >= 2.5.0
          deklarieren.

Sind beide bereit, wird ein idempotenter Kommentar am Tracking-Issue #605
gepostet (Marker <!-- vivid-kotlin25-upstream-ready -->). Sonst bleibt der
Lauf still (Exit 0) und schreibt den Status in die Step-Summary.

Offline-Tests: scripts/test_kotlin25_upstream.sh (Fixture-Env-Variablen
KOTLIN25_FIXTURE_* und KOTLIN25_COMMENT_OUT statt Netz/Token).
"""

from __future__ import annotations

import json
import os
import re
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

DEFAULT_TRACKING_ISSUE = "605"
DEFAULT_REPO = "thoser666/Vivid"

CODEQL_ISSUE = 23167
CODEQL_PR = 23511
MIN_CODEQL_VERSION = "2.27.8"
MIN_METADATA_VERSION = "2.5.0"

CODEQL_API_BASE = "https://api.github.com"
CODEQL_ISSUE_URL = f"{CODEQL_API_BASE}/repos/github/codeql/issues/{CODEQL_ISSUE}"
CODEQL_PR_URL = f"{CODEQL_API_BASE}/repos/github/codeql/pulls/{CODEQL_PR}"
CODEQL_RELEASE_URL = f"{CODEQL_API_BASE}/repos/github/codeql-cli-binaries/releases/latest"
HILT_METADATA_URL = (
    "https://repo1.maven.org/maven2/com/google/dagger/hilt-android/maven-metadata.xml"
)
HILT_POM_BASE = "https://repo1.maven.org/maven2/com/google/dagger/dagger-compiler"

READY_MARKER = "<!-- vivid-kotlin25-upstream-ready -->"
SUMMARY_START = "## Kotlin 2.5 upstream watchdog"

FIXTURE_ENV = {
    "codeql_issue": "KOTLIN25_FIXTURE_CODEQL_ISSUE",
    "codeql_pr": "KOTLIN25_FIXTURE_CODEQL_PR",
    "codeql_release": "KOTLIN25_FIXTURE_CODEQL_RELEASE",
    "hilt_metadata": "KOTLIN25_FIXTURE_HILT_METADATA",
    "hilt_pom": "KOTLIN25_FIXTURE_HILT_POM",
    "issue_comments": "KOTLIN25_FIXTURE_ISSUE_COMMENTS",
}

STABLE_VERSION_RE = re.compile(r"^\d+(?:\.\d+)+$")
RELEASE_TAG_RE = re.compile(r"^v?(\d+(?:\.\d+)+)$")


class UpstreamError(RuntimeError):
    """Upstream-Abfrage oder Kommentar-Versand fehlgeschlagen."""


def version_key(version: str) -> tuple[int, ...]:
    parts = [int(part) for part in version.split(".")]
    return tuple(parts + [0] * (8 - len(parts)))


def valid_version(version: str) -> bool:
    return bool(STABLE_VERSION_RE.fullmatch(version))


def github_token() -> str:
    return os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN") or ""


def fetch_text(fixture_key: str, url: str) -> str:
    fixture = os.environ.get(FIXTURE_ENV[fixture_key])
    if fixture:
        try:
            return Path(fixture).read_text(encoding="utf-8")
        except OSError as exc:
            raise UpstreamError(f"fixture {FIXTURE_ENV[fixture_key]} not readable: {exc}") from exc

    headers = {"User-Agent": "vivid-kotlin25-upstream-watchdog"}
    if url.startswith(CODEQL_API_BASE):
        headers["Accept"] = "application/vnd.github+json"
        headers["X-GitHub-Api-Version"] = "2022-11-28"
        token = github_token()
        if token:
            headers["Authorization"] = f"Bearer {token}"

    request = urllib.request.Request(url, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return response.read().decode("utf-8")
    except urllib.error.HTTPError as exc:
        raise UpstreamError(f"GET {url} failed with HTTP {exc.code}") from exc
    except urllib.error.URLError as exc:
        raise UpstreamError(f"GET {url} failed: {exc.reason}") from exc
    except OSError as exc:
        raise UpstreamError(f"GET {url} failed: {exc}") from exc


def parse_json(fixture_key: str, url: str) -> object:
    text = fetch_text(fixture_key, url)
    try:
        return json.loads(text)
    except json.JSONDecodeError as exc:
        raise UpstreamError(f"invalid JSON from {url}: {exc}") from exc


def local_name(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def parse_hilt_versions(metadata_xml: str) -> list[str]:
    try:
        root = ET.fromstring(metadata_xml)
    except ET.ParseError as exc:
        raise UpstreamError(f"invalid Hilt maven-metadata.xml: {exc}") from exc
    versions = []
    for element in root.iter():
        if local_name(element.tag) != "version":
            continue
        value = (element.text or "").strip()
        if valid_version(value):
            versions.append(value)
    if not versions:
        raise UpstreamError("Hilt maven-metadata.xml contains no stable version")
    return versions


def parse_pom_metadata_version(pom_xml: str, hilt_version: str) -> str | None:
    try:
        root = ET.fromstring(pom_xml)
    except ET.ParseError as exc:
        raise UpstreamError(f"invalid POM for Hilt {hilt_version}: {exc}") from exc

    properties: dict[str, str] = {}
    for element in root.iter():
        if local_name(element.tag) != "properties":
            continue
        for prop in element:
            properties[local_name(prop.tag)] = (prop.text or "").strip()

    for element in root.iter():
        if local_name(element.tag) != "dependency":
            continue
        fields = {
            local_name(child.tag): (child.text or "").strip()
            for child in element
            if child.tag.rsplit("}", 1)[-1] in {"groupId", "artifactId", "version"}
        }
        if fields.get("groupId") != "org.jetbrains.kotlin":
            continue
        if fields.get("artifactId") != "kotlin-metadata-jvm":
            continue
        version = fields.get("version", "")
        if version.startswith("${") and version.endswith("}"):
            version = properties.get(version[2:-1], "")
        if valid_version(version):
            return version
        raise UpstreamError(
            f"dagger-compiler {hilt_version} declares unsupported kotlin-metadata-jvm version '{version}'"
        )
    return None


def check_codeql() -> tuple[bool, str, str]:
    issue = parse_json("codeql_issue", CODEQL_ISSUE_URL)
    if not isinstance(issue, dict):
        raise UpstreamError("CodeQL issue response is not a JSON object")
    issue_state = str(issue.get("state") or "unknown")

    pull = parse_json("codeql_pr", CODEQL_PR_URL)
    if not isinstance(pull, dict):
        raise UpstreamError("CodeQL PR response is not a JSON object")
    pr_state = str(pull.get("state") or "unknown")
    pr_merged = bool(pull.get("merged")) or bool(pull.get("merged_at"))

    release = parse_json("codeql_release", CODEQL_RELEASE_URL)
    if not isinstance(release, dict):
        raise UpstreamError("CodeQL release response is not a JSON object")
    tag = str(release.get("tag_name") or "")
    match = RELEASE_TAG_RE.fullmatch(tag)
    if not match:
        raise UpstreamError(f"unexpected CodeQL CLI release tag: '{tag}'")
    release_version = match.group(1)

    reasons = []
    if issue_state.lower() != "closed":
        reasons.append(f"github/codeql#{CODEQL_ISSUE} is {issue_state}")
    if not pr_merged:
        reasons.append(f"github/codeql#{CODEQL_PR} is not merged (state {pr_state})")
    if version_key(release_version) < version_key(MIN_CODEQL_VERSION):
        reasons.append(
            f"latest CodeQL CLI is {tag} (< {MIN_CODEQL_VERSION})"
        )

    if reasons:
        return False, "; ".join(reasons), release_version
    detail = (
        f"github/codeql#{CODEQL_ISSUE} closed, github/codeql#{CODEQL_PR} merged, "
        f"latest CodeQL CLI {tag} (>= {MIN_CODEQL_VERSION})"
    )
    return True, detail, release_version


def check_hilt() -> tuple[bool, str, str, str | None]:
    metadata_xml = fetch_text("hilt_metadata", HILT_METADATA_URL)
    versions = parse_hilt_versions(metadata_xml)
    latest = max(versions, key=version_key)
    pom_url = f"{HILT_POM_BASE}/{latest}/dagger-compiler-{latest}.pom"
    pom_xml = fetch_text("hilt_pom", pom_url)
    metadata_version = parse_pom_metadata_version(pom_xml, latest)

    if metadata_version is None:
        detail = (
            f"latest stable Hilt {latest}: dagger-compiler-{latest}.pom declares "
            "no kotlin-metadata-jvm version"
        )
        return False, detail, latest, None

    if version_key(metadata_version) < version_key(MIN_METADATA_VERSION):
        detail = (
            f"latest stable Hilt {latest} uses kotlin-metadata-jvm {metadata_version} "
            f"(< {MIN_METADATA_VERSION})"
        )
        return False, detail, latest, metadata_version

    detail = (
        f"latest stable Hilt {latest} uses kotlin-metadata-jvm {metadata_version} "
        f"(>= {MIN_METADATA_VERSION})"
    )
    return True, detail, latest, metadata_version


def build_comment(
    codeql_detail: str, hilt_detail: str, hilt_version: str, metadata_version: str | None
) -> str:
    lines = [
        READY_MARKER,
        "## Kotlin 2.5 upstream prerequisites are ready",
        "",
        "Both upstream blockers for #504 are cleared:",
        "",
        (
            f"- [x] **CodeQL supports Kotlin 2.5** - github/codeql#{CODEQL_ISSUE} is closed, "
            f"github/codeql#{CODEQL_PR} is merged, latest CodeQL CLI is >= {MIN_CODEQL_VERSION}."
        ),
        (
            f"- [x] **Hilt reads Kotlin Metadata 2.5** - latest stable Hilt {hilt_version} "
            f"declares kotlin-metadata-jvm {metadata_version} (>= {MIN_METADATA_VERSION})."
        ),
        "",
        f"Evidence: {codeql_detail}; {hilt_detail}.",
        "",
        "Next steps for #504:",
        "1. Refresh #504 on develop and run the full CI plus a CodeQL run on the branch.",
        "2. Bump Hilt to the release with Kotlin Metadata 2.5 support and verify the build.",
        (
            "3. Update scripts/check_codeql_blockade.sh (KNOWN_EXTRACTOR_KOTLIN / "
            "KNOWN_EXTRACTOR_BUNDLE) and the CodeQL notes in scripts/test_codeql_kotlin.sh / "
            "RELEASE.md in the same change."
        ),
        "4. Merge only after CodeQL is green; then close #504 and this tracking issue.",
    ]
    return "\n".join(lines) + "\n"


def fetch_issue_comments(repo: str, issue: str) -> list[dict]:
    fixture = os.environ.get(FIXTURE_ENV["issue_comments"])
    if fixture:
        try:
            data = json.loads(Path(fixture).read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise UpstreamError(f"issue comments fixture not readable/valid: {exc}") from exc
        if not isinstance(data, list):
            raise UpstreamError("issue comments fixture is not a JSON array")
        return data

    comments: list[dict] = []
    for page in range(1, 21):
        url = (
            f"{CODEQL_API_BASE}/repos/{repo}/issues/{issue}/comments"
            f"?per_page=100&page={page}"
        )
        data = parse_json("issue_comments", url)
        if not isinstance(data, list):
            raise UpstreamError("GitHub issue comments response is not a JSON array")
        comments.extend(data)
        if len(data) < 100:
            break
    return comments


def post_comment(repo: str, issue: str, body: str) -> None:
    out = os.environ.get("KOTLIN25_COMMENT_OUT")
    if out:
        try:
            with open(out, "a", encoding="utf-8", newline="\n") as handle:
                handle.write(body)
        except OSError as exc:
            raise UpstreamError(f"cannot write KOTLIN25_COMMENT_OUT: {exc}") from exc
        return

    token = github_token()
    if not token:
        raise UpstreamError("GITHUB_TOKEN/GH_TOKEN missing - cannot post the ready comment")
    url = f"{CODEQL_API_BASE}/repos/{repo}/issues/{issue}/comments"
    payload = json.dumps({"body": body}).encode("utf-8")
    request = urllib.request.Request(
        url,
        data=payload,
        method="POST",
        headers={
            "User-Agent": "vivid-kotlin25-upstream-watchdog",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json",
        },
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            response.read()
    except urllib.error.HTTPError as exc:
        raise UpstreamError(f"POST {url} failed with HTTP {exc.code}") from exc
    except urllib.error.URLError as exc:
        raise UpstreamError(f"POST {url} failed: {exc.reason}") from exc
    except OSError as exc:
        raise UpstreamError(f"POST {url} failed: {exc}") from exc


def write_summary(lines: list[str]) -> None:
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if not summary_path:
        return
    try:
        with open(summary_path, "a", encoding="utf-8", newline="\n") as handle:
            handle.write("\n".join(lines) + "\n")
    except OSError as exc:
        raise UpstreamError(f"cannot write GITHUB_STEP_SUMMARY: {exc}") from exc


def main() -> int:
    tracking_issue = os.environ.get("KOTLIN25_TRACKING_ISSUE") or DEFAULT_TRACKING_ISSUE
    if not re.fullmatch(r"\d+", tracking_issue):
        print(
            f"::error::[kotlin25-watchdog] invalid KOTLIN25_TRACKING_ISSUE '{tracking_issue}'",
            file=sys.stderr,
        )
        return 1
    repo = os.environ.get("GITHUB_REPOSITORY") or DEFAULT_REPO
    dry_run = os.environ.get("KOTLIN25_DRY_RUN", "").strip().lower() in {
        "1",
        "true",
        "yes",
    }

    try:
        codeql_ready, codeql_detail, _ = check_codeql()
        hilt_ready, hilt_detail, hilt_version, metadata_version = check_hilt()
        all_ready = codeql_ready and hilt_ready

        summary = [
            SUMMARY_START,
            "",
            f"- **CodeQL:** {'ready' if codeql_ready else 'not ready'} - {codeql_detail}",
            f"- **Hilt:** {'ready' if hilt_ready else 'not ready'} - {hilt_detail}",
            f"- **Tracking issue:** #{tracking_issue}",
            f"- **Overall:** {'READY' if all_ready else 'waiting'}",
        ]
        write_summary(summary)

        print(f"CodeQL: {'ready' if codeql_ready else 'not ready'} - {codeql_detail}")
        print(f"Hilt: {'ready' if hilt_ready else 'not ready'} - {hilt_detail}")
        print(f"KOTLIN25_READY={'true' if all_ready else 'false'}")

        if not all_ready:
            return 0

        body = build_comment(codeql_detail, hilt_detail, hilt_version, metadata_version)
        if dry_run:
            print("DRY_RUN_READY (no comment posted)")
            print(body, end="")
            return 0

        comments = fetch_issue_comments(repo, tracking_issue)
        if any(READY_MARKER in str(comment.get("body", "")) for comment in comments):
            print(f"ALREADY_COMMENTED on #{tracking_issue} (marker present)")
            return 0

        post_comment(repo, tracking_issue, body)
        print(f"COMMENT_POSTED on #{tracking_issue}")
        return 0
    except UpstreamError as exc:
        print(f"::error::[kotlin25-watchdog] {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())

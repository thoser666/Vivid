#!/usr/bin/env bash
# Repoint: PARITY.md-Zeilen nach einem Squash-Merge auf den Squash-Commit.
#
# Problem: Der Aktualisierungslog nennt den Branch-Commit (z. B. `13a30cc`).
# Ein Squash-Merge schreibt die Branch-Commits neu — ihre Hashes sind danach
# keine Vorfahren von `develop` mehr, `check_parity_log.sh --check-exists`
# meldet sie rot. Bisher wurde jede solche Zeile von Hand nachgezogen (siehe
# die „Squash-Hinweis“-Absätze in PARITY.md, zuletzt #535/#536).
#
# Dieses Skript macht denselben Schritt automatisch:
#   1. Alle Log-Zeilen lesen, deren Hash kein Vorfahre der Basis (`origin/develop`)
#      ist = Waisen.
#   2. Zu jeder Waise den Commit auf `develop` suchen, der sie eingebracht hat:
#      - stark: Betreff des Kandidaten ist `<Waise-Betreff> (#<PR>)` (Squash-Titel).
#      - schwach: der Waise-Betreff steht als Zeile im Commit-Text (Squash-Body
#        listet bei Mehrfach-Commits die Betreffzeilen; auch Merge-Commits).
#      - API-Fallback (gh): `commits/<hash>/pulls` → PR → `merge_commit_sha`,
#        sofern dieser Commit ein Vorfahre der Basis ist. Das ist der Regelfall
#        auf GitHub: mit dem Branch ist auch das Commit-Objekt weg (erster
#        Live-Lauf 13.12.2026: „Objekt fehlt lokal“).
#      Genau ein Treffer → umschreiben. Kein oder mehrere Treffer → nicht raten,
#      Zeile bleibt stehen und wird gemeldet.
#   3. Die Commit-Zelle in Log UND Zuordnungstabelle auf den Squash-Commit
#      setzen (7 Zeichen). Andere Zellen bleiben unberührt — die dort
#      genannten Branch-Hashes sind Belege.
#
# Grenzen: Der Waise-Commit muss lokal vorhanden sein (voller Klon,
# `fetch-depth: 0`). Ein Objekt, das nach Branch-Löschung und `gc` fehlt,
# kann nicht zugeordnet werden — die Zeile wird gemeldet, nicht geraten.
#
# Aufruf:  bash scripts/repoint_parity_log.sh [--dry-run] [--strict]
#                                            [--base=<ref>] [--report=<datei>]
#                                            [PARITY_DATEI]
#          --dry-run   nichts schreiben, nur zeigen
#          --strict    Exit 1, wenn eine Waise nicht zugeordnet werden kann
#          --base      Basis-Ref (Default: origin/develop, sonst develop)
#          --report    Mapping `alt -> neu` in eine Datei schreiben (PR-Text)
#          --repo      owner/name für die API (Default: GITHUB_REPOSITORY,
#                      sonst aus dem origin-Remote)
#          --offline   keine API-Abfrage (nur Git-Historie)
#
# Exit: 0 = keine Waisen mehr / alle umgeschrieben (offene Waisen nur mit
#          Warnung, sofern nicht --strict), 1 = --strict und offene Waisen,
#          2 = Aufruf-/Umgebungsfehler.
set -euo pipefail

cd "$(dirname "$0")/.."

DRY_RUN=0
STRICT=0
BASE=""
REPORT=""
REPO=""
OFFLINE=0
FILE="PARITY.md"
for arg in "$@"; do
  case "$arg" in
    --dry-run) DRY_RUN=1 ;;
    --strict) STRICT=1 ;;
    --offline) OFFLINE=1 ;;
    --base=*) BASE="${arg#--base=}" ;;
    --report=*) REPORT="${arg#--report=}" ;;
    --repo=*) REPO="${arg#--repo=}" ;;
    -h|--help)
      cat <<'USAGE'
Usage: bash scripts/repoint_parity_log.sh [--dry-run] [--strict] [--offline]
                                         [--base=<ref>] [--report=<datei>]
                                         [--repo=<owner/name>] [PARITY_DATEI]

  --dry-run   nichts schreiben, nur zeigen
  --strict    Exit 1, wenn eine Waise nicht zugeordnet werden kann
  --base      Basis-Ref (Default: origin/develop, sonst develop)
  --report    Mapping `alt -> neu` in eine Datei schreiben (PR-Text)
  --repo      owner/name für die API (Default: GITHUB_REPOSITORY, sonst origin-Remote)
  --offline   keine API-Abfrage (nur Git-Historie)
USAGE
      exit 0
      ;;
    --*)
      echo "❌ [parity-repoint] Unbekannte Option: $arg" >&2
      exit 2
      ;;
    *) FILE="$arg" ;;
  esac
done

if [[ ! -f "$FILE" ]]; then
  echo "❌ [parity-repoint] $FILE fehlt." >&2
  exit 2
fi

# Python wie im Guard finden: Windows-Store-Aliase melden sich als vorhanden
# und brechen erst beim Aufruf ab — deshalb jeden Kandidaten ausführen.
PY=""
for cand in python3 python "py -3"; do
  if $cand -c 'pass' >/dev/null 2>&1; then
    PY="$cand"
    break
  fi
done
if [[ -z "$PY" ]]; then
  echo "❌ [parity-repoint] Kein Python-Interpreter gefunden (python3/python/py -3)." >&2
  exit 2
fi

"$PY" - "$FILE" "$BASE" "$DRY_RUN" "$STRICT" "$REPORT" "$REPO" "$OFFLINE" <<'PYEOF'
import json
import os
import re
import shutil
import subprocess
import sys

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

path, base_arg, dry_run, strict, report_path, repo_arg, offline = (
    sys.argv[1],
    sys.argv[2],
    sys.argv[3] == "1",
    sys.argv[4] == "1",
    sys.argv[5],
    sys.argv[6],
    sys.argv[7] == "1",
)

LOG_HEADING = "Aktualisierungslog"
MAP_HEADING = "Zuordnung der Log-Commit-Hashes"
# Commit-Zelle einer Tabellenzeile: | DATUM | `HASH` | … — nur diese Zelle
# wird ersetzt; die 40-Zeichen-Hashes in der Beleg-Spalte bleiben stehen.
ROW = re.compile(
    r"^(?P<pre>\|\s*(?P<date>\d{4}-\d{2}-\d{2})\s*\|\s*)"
    r"(?P<tick>`?)(?P<h>[0-9a-f]{7,8})(?P=tick)(?P<post>\s*\|)"
)


def git(*args):
    # UTF-8 mit errors="replace": ohne feste Kodierung decodiert Python auf
    # Windows mit der Konsolen-Codepage (cp1252) — ein einziges Nicht-UTF-8-Byte
    # in einer alten Commit-Nachricht killt den Reader-Thread (stdout = None)
    # und der ganze Lauf stirbt (real beobachtet in der Vivid-Historie).
    return subprocess.run(
        ["git", *args], capture_output=True, text=True,
        encoding="utf-8", errors="replace",
    )


def git_out(*args):
    r = git(*args)
    if r.returncode != 0:
        return None
    return (r.stdout or "").strip()


def fail(msg):
    print(f"❌ [parity-repoint] {msg}", file=sys.stderr)
    sys.exit(2)


# ── Umgebung prüfen ────────────────────────────────────────────────────────
if git_out("rev-parse", "--is-shallow-repository") == "true":
    print("⚠️ [parity-repoint] Shallow-Clone — die Waisen-Prüfung braucht die "
          "volle Historie (fetch-depth: 0). Lauf übersprungen.")
    sys.exit(0)

base = base_arg
if not base:
    for cand in ("origin/develop", "develop"):
        if git_out("rev-parse", "--verify", f"{cand}^{{commit}}"):
            base = cand
            break
if not base:
    fail("Basis-Ref nicht gefunden (weder origin/develop noch develop).")
if not git_out("rev-parse", "--verify", f"{base}^{{commit}}"):
    fail(f"Basis-Ref '{base}' existiert nicht.")

data = open(path, "r", encoding="utf-8", newline="").read()
if "\r" in data:
    fail(f"{path} enthält CR — die Datei muss LF-only sein.")
lines = data.split("\n")


def is_ancestor(sha, ref=None):
    return git("merge-base", "--is-ancestor", sha, ref or base).returncode == 0


# ── Zeilen einsammeln ──────────────────────────────────────────────────────
# getrennt nach Abschnitt: Log (geprüft vom Guard) und Zuordnungstabelle.
section = None
rows = {"log": [], "map": []}
for idx, line in enumerate(lines):
    if line.startswith("## "):
        if LOG_HEADING in line:
            section = "log"
        elif MAP_HEADING in line:
            section = "map"
        else:
            section = None
        continue
    if section:
        m = ROW.match(line)
        if m:
            rows[section].append((idx, m.group("h")))

if not rows["log"]:
    print("⚠️ [parity-repoint] Keine Log-Zeilen gefunden — nichts zu tun.")
    sys.exit(0)

# ── Waisen bestimmen ───────────────────────────────────────────────────────
orphans = []
for _idx, h in rows["log"]:
    if h in [o for o in orphans]:
        continue
    if is_ancestor(h):
        continue
    orphans.append(h)

if not orphans:
    print(f"✅ [parity-repoint] Keine Waisen — alle {len(rows['log'])} Log-Zeilen "
          f"sind Vorfahren von {base}.")
    sys.exit(0)


def load_commits():
    raw = git_out("log", "--format=%H%x1f%s%x1f%b%x1e", base) or ""
    commits = []
    for rec in raw.split("\x1e"):
        rec = rec.strip("\n")
        if not rec:
            continue
        parts = rec.split("\x1f")
        while len(parts) < 3:
            parts.append("")
        commits.append((parts[0], parts[1], parts[2]))
    return commits


COMMITS = load_commits()
PR_SUFFIX = re.compile(r"^(?P<title>.*) \(#(?P<pr>\d+)\)$")


def match_orphan(subject):
    """Genau ein Kandidat auf der Basis → Hash, sonst (None, Grund)."""
    strong, weak = [], []
    for sha, subj, body in COMMITS:
        m = PR_SUFFIX.match(subj)
        if m and m.group("title") == subject:
            strong.append((sha, m.group("pr")))
        msg_lines = [ln.strip().lstrip("*").strip() for ln in (subj + "\n" + body).splitlines()]
        if subject in msg_lines:
            weak.append((sha, m.group("pr") if m else None))
    if len(strong) == 1:
        return strong[0], "Betreff + PR-Nummer"
    if len(strong) > 1:
        return None, f"{len(strong)} Kandidaten mit gleichem Betreff"
    if len(weak) == 1:
        return weak[0], "Betreff im Commit-Text"
    if len(weak) > 1:
        return None, f"{len(weak)} Kandidaten mit gleichem Betreff im Commit-Text"
    return None, "kein Kandidat auf der Basis"


def detect_repo():
    """owner/name für die API: Option, GITHUB_REPOSITORY, sonst origin-Remote."""
    if repo_arg:
        return repo_arg
    env = os.environ.get("GITHUB_REPOSITORY") or ""
    if env.strip():
        return env.strip()
    url = git_out("remote", "get-url", "origin") or ""
    m = re.search(r"github\.com[:/](?P<slug>[^/\s]+/[^/\s]+?)(?:\.git)?$", url.strip())
    return m.group("slug") if m else None


REPO = None if offline else detect_repo()
GH = shutil.which("gh") if REPO else None
# Testhaken ohne Netz: JSON-Datei { "<sha>": {"number": 77, "merge": "<sha>"} }.
# Der Selbsttest nutzt sie; ein echtes `gh`-Binary läuft im CI und im Live-Lauf.
FIXTURE = os.environ.get("PARITY_REPOINT_API_FIXTURE", "").strip()


def api_prs(sha):
    """PR-Objekte zu einem Commit — aus der Fixture oder per `gh api`."""
    if offline:
        return None, "keine API (--offline)"
    if FIXTURE:
        try:
            data = json.load(open(FIXTURE, encoding="utf-8"))
        except (OSError, ValueError):
            return None, "API-Fixture nicht lesbar"
        entry = data.get(sha) or {}
        return [{"number": entry.get("number"),
                 "merge_commit_sha": entry.get("merge", "")}], "Fixture"
    if not GH:
        return None, "keine API (gh fehlt, --offline oder kein Repo-Slug)"
    r = subprocess.run(
        [GH, "api", f"repos/{REPO}/commits/{sha}/pulls"],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    if r.returncode != 0:
        # Letzte stderr-Zeile mitnehmen: „gh: Not Found (HTTP 404)“ und
        # „set the GH_TOKEN environment variable“ sehen sonst gleich aus.
        detail = (r.stderr or "").strip().splitlines()
        return None, "API-Abfrage fehlgeschlagen" + (
            f" ({detail[-1][:120]})" if detail else "")
    try:
        return json.loads(r.stdout or "[]"), "gh api"
    except ValueError:
        return None, "API-Antwort nicht lesbar"


def api_merge_commit(sha):
    """API-Fallback: Commit → PR → merge_commit_sha, wenn Vorfahre der Basis."""
    prs, why = api_prs(sha)
    if prs is None:
        return None, why
    for pr in prs or []:
        merge_sha = pr.get("merge_commit_sha")
        if merge_sha and set(merge_sha) != {"0"} and is_ancestor(merge_sha):
            return merge_sha, f"PR #{pr.get('number')} über {why}"
    return None, "die API fand keinen Squash-Commit auf der Basis"


mapping = {}   # alt -> neu (7 Zeichen)
unmapped = []  # (alt, Grund)
report = []
for old in orphans:
    subject = git_out("log", "-1", "--format=%s", old)
    hit = None
    reason = ""
    if subject is not None:
        hit, reason = match_orphan(subject)
    if hit is None:
        # Regelfall auf GitHub: mit dem Branch ist das Objekt weg — die API
        # kennt PR und Squash-Commit trotzdem.
        api_sha, api_reason = api_merge_commit(old)
        if api_sha:
            hit, reason = (api_sha, None), api_reason
        elif subject is None:
            reason = f"Objekt fehlt lokal; {api_reason}"
        else:
            reason = f"{reason}; {api_reason}"
    if hit is None:
        unmapped.append((old, reason))
        continue
    sha, pr = hit
    new = git_out("rev-parse", "--short=7", sha)
    if not new:
        unmapped.append((old, f"Kurz-Hash von {sha} nicht lesbar"))
        continue
    mapping[old] = new
    subject_part = f" — {subject}" if subject else ""
    pr_part = f", PR #{pr}" if pr else ""
    report.append(f"`{old}` → `{new}`{subject_part}{pr_part} ({reason})")

# ── Zeilen umschreiben ─────────────────────────────────────────────────────
changed = 0
if mapping:
    for section_name in ("log", "map"):
        for idx, h in rows[section_name]:
            if h not in mapping:
                continue
            m = ROW.match(lines[idx])
            new = mapping[h]
            lines[idx] = lines[idx][: m.start("h")] + new + lines[idx][m.end("h"):]
            changed += 1

    if dry_run:
        print(f"ℹ️ [parity-repoint] --dry-run: {changed} Zeile(n) würden "
              f"umgeschrieben, Datei bleibt unverändert.")
    else:
        with open(path, "w", encoding="utf-8", newline="\n") as fh:
            fh.write("\n".join(lines))

for old, new in mapping.items():
    print(f"  ✅ {old} -> {new}")
for old, reason in unmapped:
    print(f"  ⚠️ {old} bleibt stehen: {reason}")

if report_path:
    with open(report_path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("\n".join(report) + ("\n" if report else ""))

if unmapped:
    print(f"::warning::[parity-repoint] {len(unmapped)} Waisen-Zeile(n) ohne "
          f"eindeutigen Squash-Commit — bitte von Hand nachziehen.")
    if strict:
        print(f"❌ [parity-repoint] {len(unmapped)} Waisen offen (--strict).")
        sys.exit(1)
    sys.exit(0)

if dry_run:
    sys.exit(0)
print(f"✅ [parity-repoint] {changed} Zeile(n) auf den Squash-Commit "
      f"umgeschrieben ({len(mapping)} Waise(n), Basis {base}).")
PYEOF

#!/usr/bin/env bash
# Guard: Snyk-Policy-Hygiene (.snyk) + Workflow-Verdrahtung.
#
# Hintergrund: SNYK-RUBY-RUBYZIP-19666145 (Directory Traversal, Snyk-Research
# ohne CVE/GHSA — OSV listet nur die Alt-CVEs 2017–2019) war in rubyzip 2.4.1
# nicht behebbar, solange fastlane 'rubyzip >= 2.0.0, < 3.0.0' pinnte; der Fix
# liegt in 3.4.0+. Ab fastlane 2.240.1 löst das Lock 3.7.0 auf, der Ignore ist
# am 2026-12-12 entfallen — er stand drei Monate über seinen Fix hinaus in der
# Policy, weil nur reason/expires geprüft wurden. Dieser Guard verhindert, dass
# ein Eintrag verrottet:
#   1. Jeder Ignore-Eintrag braucht einen reason (>= 40 Zeichen) und ein
#      zukünftiges expires-Datum.
#   2. Abgelaufene Einträge sind ein harter Fehler (Ignorieren gilt nie
#      unbegrenzt — bewusste Reassess-Pflicht).
#   3. security-snyk.yml muss die Policy an test UND monitor übergeben
#      (--policy-path), sonst ist der Ignore wirkungslos (bekanntes
#      --all-projects-Verhalten).
#   4. 'patch:'-Direktiven sind verboten (erzeugen nicht-committbare Artefakte).
#   5. Fix-Status: Löst ein Ruby-Gem aus der Advisory-ID (SNYK-RUBY-RUBYZIP…)
#      in Gemfile.lock bereits eine Version >= Fix auf, ist der Eintrag ein
#      harter Fehler — Reason und Frist können korrekt sein, der Ignore
#      schützt dann aber nichts mehr.
#
# Umgebungsvariablen für den Offline-Selbsttest:
#   SNYK_POLICY_FILE   — alternative .snyk-Datei (Fixture)
#   SNYK_WORKFLOW_FILE — alternativer Workflow (Fixture)
#   SNYK_GEMFILE_LOCK  — alternative Gemfile.lock (Fixture)
#   SNYK_GUARD_NOW     — festes 'heutiges' Datum (ISO 8601) statt date -u
set -euo pipefail

POLICY_FILE="${SNYK_POLICY_FILE:-.snyk}"
WORKFLOW_FILE="${SNYK_WORKFLOW_FILE:-.github/workflows/security-snyk.yml}"
TODAY="${SNYK_GUARD_NOW:-$(date -u +%F)}"
LOCK_FILE="${SNYK_GEMFILE_LOCK:-Gemfile.lock}"

fail() { echo "❌ [snyk-policy-guard] $1" >&2; exit 1; }

# Python-Interpreter robust bestimmen — `command -v` ALLEIN reicht nicht: die
# Windows-Store-Alias-Stubs (python3.exe) melden sich als vorhanden und
# scheitern erst beim Aufruf mit Exit 49. Deshalb wird jeder Kandidat
# AUSGEFUEHRT (Hausmuster: gh_mock_release.sh, lib_workflow_yaml.sh).
# Reihenfolge CI-first (ubuntu-latest hat python3), dann python (Windows-
# Installer), damit BEIDE Plattformen denselben Guard tragen.
PY=""
for cand in python3 python; do
  if command -v "$cand" >/dev/null 2>&1 && "$cand" -c 'import sys' >/dev/null 2>&1; then
    PY="$cand"
    break
  fi
done
[ -n "$PY" ] || fail "kein lauffaehiges Python gefunden (python3/python) — Precondition des Pre-Push-Gates"

[ -s "$POLICY_FILE" ] || fail "Snyk-Policy $POLICY_FILE fehlt oder ist leer"

# --- Direktiven-Whitelist ---------------------------------------------------
# 'patch: {}' (leer) ist Teil der kanonischen, von 'snyk ignore' generierten
# Form und erlaubt; nicht-leere patch-Einträge erzeugen nicht-committbare
# Artefakte und sind verboten.
if grep -Eq '^[[:space:]]*patch:' "$POLICY_FILE" && \
   ! grep -Eq '^[[:space:]]*patch:[[:space:]]*\{\}[[:space:]]*$' "$POLICY_FILE"; then
  fail "nicht-leere 'patch:'-Direktive ist nicht erlaubt (erzeugt Artefakte, nicht committbar)"
fi
grep -Eq '^version:' "$POLICY_FILE" || fail "Policy ohne version:-Schlüssel"
grep -Eq '^ignore:' "$POLICY_FILE" || fail "Policy ohne ignore:-Sektion"

# --- Ignore-Einträge: reason (>= 40 Zeichen) + zukünftiges expires -----------
policy_out="$("$PY" - "$POLICY_FILE" "$TODAY" "$LOCK_FILE" <<'PYEOF'
import re
import sys
from datetime import datetime, timezone

policy = open(sys.argv[1], encoding="utf-8").read()
today = sys.argv[2]
lock_path = sys.argv[3]

entries = re.findall(r"^  (SNYK-[A-Z0-9-]+):\n((?:[ \t]+.*\n?)*)", policy, re.M)
if not entries:
    # Leere Policy ist gueltig: seit 2026-12-24 sind alle frueheren Ignores
    # belegt per Dependency-Pin behoben (conscrypt 2.10.0, jaxb-core 4.0.10).
    # Die Workflow-Pruefung unten bleibt aktiv, damit --policy-path nicht
    # versehentlich entfernt wird.
    print("policy-empty")
    sys.exit(0)

# Fix-Versionen je Gem, belegt aus der jeweiligen Advisory. Ein Ruby-Ignore
# ohne Eintrag hier ist nicht prüfbar und meldet das laut — kein stilles Grün.
RUBY_FIX = {"rubyzip": (3, 4, 0)}


def vtuple(raw):
    m = re.match(r"(\d+(?:\.\d+)*)", raw)
    if not m:
        return None
    parts = [int(x) for x in m.group(1).split(".")]
    while len(parts) < 3:
        parts.append(0)
    return tuple(parts[:3])


try:
    lock = open(lock_path, encoding="utf-8").read()
except OSError:
    print(
        f"❌ [snyk-policy-guard] {lock_path} fehlt — Fix-Status der Ignore nicht prüfbar",
        file=sys.stderr,
    )
    sys.exit(1)

# Gemfile.lock führt die aufgelösten Versionen als '    name (version)'.
resolved = {}
for line in lock.splitlines():
    m = re.match(r"^    ([A-Za-z0-9_.-]+) \(([^)]+)\)$", line)
    if m:
        resolved[m.group(1)] = m.group(2)

def parse_date(raw):
    raw = raw.strip().strip("'\"")
    m = re.match(r"(\d{4}-\d{2}-\d{2})", raw)
    if not m:
        return None
    try:
        return datetime.strptime(m.group(1), "%Y-%m-%d").replace(tzinfo=timezone.utc)
    except ValueError:
        return None

for sid, body in entries:
    lines = body.splitlines()
    reason_parts = []
    collecting = False
    reason_indent = 0
    for line in lines:
        # Kanonische Policy-Form: 'reason:' unter einem '*:'-Pfadschlüssel;
        # kompakte Form: '- reason:'. Beide akzeptieren wir.
        m = re.match(r"^(\s*)-?\s*reason:\s*(\S.*)$", line)
        if m and not collecting:
            reason_parts.append(m.group(2))
            collecting = True
            reason_indent = len(m.group(1)) + 1  # Inhalt muss tiefer eingerückt sein als der Key
            continue
        if collecting:
            stripped = line.strip()
            if not stripped:
                continue
            if re.match(r"^\s*expires:", line):
                collecting = False
                continue
            if len(line) - len(line.lstrip()) > reason_indent:
                reason_parts.append(stripped)
            else:
                collecting = False
    reason = " ".join(reason_parts)
    if len(reason) < 40:
        print(f"❌ [snyk-policy-guard] Ignore {sid}: reason fehlt oder ist zu kurz (< 40 Zeichen) — Begründung ist Pflicht", file=sys.stderr)
        sys.exit(1)

    exp_m = re.search(r"expires:\s*'?\"?([0-9T:.Zz+-]+)", body)
    if not exp_m:
        print(f"❌ [snyk-policy-guard] Ignore {sid}: kein expires-Datum", file=sys.stderr)
        sys.exit(1)
    exp = parse_date(exp_m.group(1))
    now = parse_date(today)
    if exp is None or now is None:
        print(f"❌ [snyk-policy-guard] Ignore {sid}: expires nicht parsbar ({exp_m.group(1)})", file=sys.stderr)
        sys.exit(1)
    if exp <= now:
        print(f"❌ [snyk-policy-guard] Ignore {sid}: expires {exp.date()} ist abgelaufen (heute: {now.date()}) — Eintrag neu bewerten und erneuern oder entfernen", file=sys.stderr)
        sys.exit(1)

    if not sid.startswith("SNYK-RUBY-"):
        continue
    gem = re.sub(r"-\d+$", "", sid[len("SNYK-RUBY-"):]).lower()
    if gem not in RUBY_FIX:
        print(f"::warning::[snyk-policy] Ignore {sid}: für '{gem}' ist keine Fix-Version hinterlegt — Fix-Status ungeprüft", file=sys.stderr)
        continue
    if gem not in resolved:
        print(f"::warning::[snyk-policy] Ignore {sid}: '{gem}' steht nicht in {lock_path} — Fix-Status ungeprüft", file=sys.stderr)
        continue
    current = vtuple(resolved[gem])
    if current is None:
        print(f"::warning::[snyk-policy] Ignore {sid}: Version '{resolved[gem]}' ist nicht parsbar", file=sys.stderr)
        continue
    if current >= RUBY_FIX[gem]:
        fix = ".".join(str(x) for x in RUBY_FIX[gem])
        print(
            f"❌ [snyk-policy-guard] Ignore {sid}: {gem} löst in {lock_path} auf "
            f"{resolved[gem]} auf — der Fix ist ab {fix} installiert. Eintrag entfernen "
            f"statt die Frist zu verlängern",
            file=sys.stderr,
        )
        sys.exit(1)

print("policy-ok")
PYEOF
)" || exit 1

# --- Workflow-Verdrahtung: --policy-path an test UND monitor ----------------
[ -s "$WORKFLOW_FILE" ] || fail "Snyk-Workflow $WORKFLOW_FILE fehlt oder ist leer"
grep -Fq -- '--policy-path="$GITHUB_WORKSPACE/.snyk"' "$WORKFLOW_FILE" \
  || fail 'security-snyk.yml übergibt die Policy nicht (--policy-path="$GITHUB_WORKSPACE/.snyk") — der Ignore wäre wirkungslos'
policy_refs="$(grep -cF -- '--policy-path="$GITHUB_WORKSPACE/.snyk"' "$WORKFLOW_FILE")"
[ "$policy_refs" -ge 2 ] || fail "Policy wird nur ${policy_refs}× referenziert — test UND monitor brauchen --policy-path"

echo "✅ [snyk-policy-guard] Policy, Expiry und Workflow-Verdrahtung sind konsistent."

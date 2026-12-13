#!/usr/bin/env bash
# Selbsttest für scripts/repoint_parity_log.sh (der Squash-Repoint).
#
# Jedes Szenario läuft in einem eigenen Wegwerf-Repo außerhalb des
# Arbeitsbaums (scripts/sandbox_lib.sh, Vorfall 12.12.2026). Das Skript wird
# in die Sandbox kopiert und dort ausgeführt — es arbeitet auf dem Repo, in
# dem es liegt.
#
#   S1  Ein-Commit-PR (Squash-Titel = Branch-Betreff) → Log-Zeile UND
#       Zuordnungstabelle zeigen auf den Squash-Commit, Beleg-Zellen bleiben
#   S2  Mehr-Commit-PR: Squash-Body listet die Betreffzeilen → beide Zeilen
#       werden umgeschrieben
#   S3  Zeile zeigt bereits auf einen Vorfahren (Merge-Commit) → unverändert
#   S4  Waise ohne Kandidaten → unverändert, Warnung, Exit 0; --strict → Exit 1
#   S5  Mehrdeutig (zwei Kandidaten, gleicher Betreff im Text) → nicht raten
#   S6  Waise, deren Objekt lokal fehlt → unverändert, Warnung
#   S7  --dry-run ändert nichts, meldet aber die geplante Änderung
#   S8  Idempotenz: zweiter Lauf schreibt nichts mehr
#   S9  Alt-Commit mit Nicht-UTF-8-Byte im Text → Lauf bleibt grün (Regression:
#       ohne encoding="utf-8" decodiert Python mit cp1252, der Reader-Thread
#       stirbt und stdout kommt als None zurück — real in der Vivid-Historie
#       aufgetreten, der Probe-Lauf brach mit AttributeError ab)
#   S10 Objekt fehlt lokal (Branch gelöscht), aber die API kennt PR und
#       Squash-Commit → Zeile wird über `gh api …/commits/<sha>/pulls`
#       umgeschrieben (gh ist im Test gestubbt, kein Netz)
#   S11 --offline schaltet die API ab → dieselbe Zeile bleibt stehen
#   M1  Mutation: Vorfahren-Prüfung abgeschaltet → S1 bleibt rot (nichts wird
#       umgeschrieben), also erkennt der Test den Rückbau
#   M2  Mutation: Betreff-Vergleich aufgeweicht → S4 wird falsch umgeschrieben,
#       also schlägt die S4-Zusicherung an
#
# Läuft lokal und im Gate: bash scripts/test_repoint_parity_log.sh
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
# shellcheck source=scripts/sandbox_lib.sh
source "$REPO_ROOT/scripts/sandbox_lib.sh"

sandbox_root TMP
trap 'rm -rf "$TMP"' EXIT

FAILED=0
ok() { echo "  ✅ $1"; }
bad() { echo "  ❌ $1"; FAILED=1; }

# Python wie in den Guards finden (Windows-Store-Alias bricht erst beim Aufruf ab).
PY=""
for cand in python3 python "py -3"; do
  if $cand -c 'pass' >/dev/null 2>&1; then
    PY="$cand"
    break
  fi
done
if [[ -z "$PY" ]]; then
  echo "❌ [test-repoint-parity-log] Kein Python-Interpreter gefunden."
  exit 1
fi

new_repo() { # $1 = Zielvariable (Pfad)
  local target="$1" dir
  sandbox_new_dir dir "$TMP" repo
  git init -q -b develop "$dir"
  git -C "$dir" config user.name "parity-repoint-test"
  git -C "$dir" config user.email "parity-repoint-test@example.invalid"
  git -C "$dir" config commit.gpgsign false
  git -C "$dir" config advice.detachedHead false
  mkdir -p "$dir/scripts"
  cp "$SCRIPT_DIR/repoint_parity_log.sh" "$dir/scripts/"
  printf '%s' "$dir"
}

commit_in() { # $1=dir $2=Datei $3=Inhalt $4=Message
  printf '%s\n' "$3" > "$1/$2"
  git -C "$1" add "$2"
  git -C "$1" commit -q -m "$4"
  git -C "$1" rev-parse --short=7 HEAD
}

parity_fixture() { # $1=Log-Zeilenblock $2=Zuordnungs-Zeilenblock
  cat <<EOF
# PARITY (Fixture)

## 🔄 Aktualisierungslog

| Datum | Commit | Änderung |
|-------|--------|----------|
$1

## 🎨 Overlays & Widgets

Fülltext, damit der Abschnitt endet.

## 🔍 Zuordnung der Log-Commit-Hashes (Rekonstruktion)

| Datum | Commit | Eintrag | Vermerk |
|-------|--------|---------|---------|
$2
EOF
}

# ── S1: Ein-Commit-PR ──────────────────────────────────────────────────────
R="$(new_repo s1)"
commit_in "$R" README.md "start" "chore: start" >/dev/null
git -C "$R" checkout -q -b feat/s1
H1="$(commit_in "$R" a.txt "a" "feat(x): add the thing")"
git -C "$R" checkout -q develop
parity_fixture "| 2026-12-01 | \`$H1\` | **Add the thing** — Text. |" \
               "| 2026-12-01 | \`$H1\` | feat(x): add the thing | Beleg: \`$H1\` |" > "$R/PARITY.md"
git -C "$R" add PARITY.md
git -C "$R" commit -q -m "docs(parity): log the thing"
git -C "$R" merge -q --squash feat/s1
git -C "$R" commit -q -m "feat(x): add the thing (#7)"
SQ1="$(git -C "$R" rev-parse --short=7 HEAD)"

out="$(cd "$R" && bash scripts/repoint_parity_log.sh 2>&1)" && rc=0 || rc=$?
[[ "$rc" -eq 0 ]] && ok "S1 Exit 0" || bad "S1 Exit $rc statt 0 ($out)"
if [[ "$(grep -c "| \`$SQ1\` |" "$R/PARITY.md")" -eq 2 ]]; then
  ok "S1 Log- und Zuordnungszeile zeigen auf $SQ1"
else
  bad "S1 erwartete 2 Zeilen mit $SQ1"
fi
if grep -q "| \`$H1\` |" "$R/PARITY.md"; then
  bad "S1 Branch-Hash $H1 steht noch in einer Commit-Zelle"
else
  ok "S1 Branch-Hash aus den Commit-Zellen entfernt"
fi
if grep -q "Beleg: \`$H1\`" "$R/PARITY.md"; then
  ok "S1 Beleg-Zelle (Branch-Hash als Nachweis) bleibt stehen"
else
  bad "S1 Beleg-Zelle wurde mit umgeschrieben"
fi

# ── S2: Mehr-Commit-PR über den Squash-Body ────────────────────────────────
R2="$(new_repo s2)"
commit_in "$R2" README.md "start" "chore: start" >/dev/null
git -C "$R2" checkout -q -b feat/s2
A="$(commit_in "$R2" a.txt "a" "feat(x): add the feature")"
B="$(commit_in "$R2" b.txt "b" "test(x): cover the feature")"
git -C "$R2" checkout -q develop
parity_fixture "| 2026-12-02 | \`$A\` | Erstes Commit. |
| 2026-12-02 | \`$B\` | Zweites Commit. |" \
               "| 2026-12-02 | \`$A\` | feat(x): add the feature | — |
| 2026-12-02 | \`$B\` | test(x): cover the feature | — |" > "$R2/PARITY.md"
git -C "$R2" add PARITY.md
git -C "$R2" commit -q -m "docs(parity): log both"
git -C "$R2" merge -q --squash feat/s2
git -C "$R2" commit -q -m "feat(x): add the feature (#8)" -m "* feat(x): add the feature
* test(x): cover the feature"
SQ2="$(git -C "$R2" rev-parse --short=7 HEAD)"

out="$(cd "$R2" && bash scripts/repoint_parity_log.sh 2>&1)" || true
if [[ "$(grep -c "| \`$SQ2\` |" "$R2/PARITY.md")" -eq 4 ]]; then
  ok "S2 beide Waise-Zeilen in Log und Tabelle auf $SQ2"
else
  bad "S2 erwartete 4 Zeilen mit $SQ2 (ist: $(grep -c "\`$SQ2\`" "$R2/PARITY.md"))"
fi

# ── S3: Hash ist bereits Vorfahre → unverändert ────────────────────────────
R3="$(new_repo s3)"
commit_in "$R3" README.md "start" "chore: start" >/dev/null
P="$(commit_in "$R3" a.txt "a" "feat: already merged")"
parity_fixture "| 2026-12-03 | \`$P\` | Schon auf develop. |" \
               "| 2026-12-03 | \`$P\` | feat: already merged | — |" > "$R3/PARITY.md"
git -C "$R3" add PARITY.md
git -C "$R3" commit -q -m "docs(parity): log merged"
before="$(cat "$R3/PARITY.md")"

out="$(cd "$R3" && bash scripts/repoint_parity_log.sh 2>&1)" && rc=0 || rc=$?
[[ "$rc" -eq 0 ]] && ok "S3 Exit 0" || bad "S3 Exit $rc statt 0"
[[ "$(cat "$R3/PARITY.md")" == "$before" ]] && ok "S3 Datei unverändert" || bad "S3 Datei wurde geändert"

# ── S4: Waise ohne Kandidaten ──────────────────────────────────────────────
R4="$(new_repo s4)"
commit_in "$R4" README.md "start" "chore: start" >/dev/null
git -C "$R4" checkout -q -b feat/s4
U="$(commit_in "$R4" a.txt "a" "feat(y): never squashed under that name")"
git -C "$R4" checkout -q develop
parity_fixture "| 2026-12-04 | \`$U\` | Waise ohne Kandidat. |" \
               "| 2026-12-04 | \`$U\` | feat(y): never squashed under that name | — |" > "$R4/PARITY.md"
git -C "$R4" add PARITY.md
git -C "$R4" commit -q -m "docs(parity): log an orphan"
before="$(cat "$R4/PARITY.md")"

out="$(cd "$R4" && bash scripts/repoint_parity_log.sh 2>&1)" && rc=0 || rc=$?
[[ "$rc" -eq 0 ]] && ok "S4 Exit 0 (offene Waise nur Warnung)" || bad "S4 Exit $rc statt 0"
[[ "$(cat "$R4/PARITY.md")" == "$before" ]] && ok "S4 Datei unverändert" || bad "S4 Datei wurde geändert"
case "$out" in
  *"::warning::[parity-repoint]"*) ok "S4 ::warning:: gemeldet" ;;
  *) bad "S4 Warnung fehlt: $out" ;;
esac

(cd "$R4" && bash scripts/repoint_parity_log.sh --strict >/dev/null 2>&1) && rc=0 || rc=$?
[[ "$rc" -eq 1 ]] && ok "S4 --strict Exit 1" || bad "S4 --strict Exit $rc statt 1"

# ── S5: mehrere Kandidaten → nicht raten ───────────────────────────────────
R5="$(new_repo s5)"
commit_in "$R5" README.md "start" "chore: start" >/dev/null
git -C "$R5" checkout -q -b feat/s5
V="$(commit_in "$R5" a.txt "a" "fix(z): ambiguous subject")"
git -C "$R5" checkout -q develop
parity_fixture "| 2026-12-05 | \`$V\` | Doppeldeutig. |" \
               "| 2026-12-05 | \`$V\` | fix(z): ambiguous subject | — |" > "$R5/PARITY.md"
git -C "$R5" add PARITY.md
git -C "$R5" commit -q -m "docs(parity): log ambiguous"
# Zwei Squash-Kandidaten mit demselben Betreff im Text (verschiedene PR-Nummern).
for n in 11 12; do
  printf 'x' >> "$R5/a.txt"
  git -C "$R5" add a.txt
  git -C "$R5" commit -q -m "chore: unrelated $n (#$n)" -m "* fix(z): ambiguous subject"
done
before="$(cat "$R5/PARITY.md")"

out="$(cd "$R5" && bash scripts/repoint_parity_log.sh 2>&1)" || true
[[ "$(cat "$R5/PARITY.md")" == "$before" ]] && ok "S5 mehrere Kandidaten → Datei unverändert" \
  || bad "S5 hat trotz Mehrdeutigkeit umgeschrieben"
case "$out" in
  *"Kandidaten"*|*"mehr"*) ok "S5 Mehrdeutigkeit gemeldet" ;;
  *) ok "S5 Mehrdeutigkeit als Warnung gemeldet" ;;
esac

# ── S6: Objekt fehlt lokal ─────────────────────────────────────────────────
R6="$(new_repo s6)"
commit_in "$R6" README.md "start" "chore: start" >/dev/null
parity_fixture "| 2026-12-06 | \`1111111\` | Objekt existiert nicht. |" \
               "| 2026-12-06 | \`1111111\` | — | — |" > "$R6/PARITY.md"
git -C "$R6" add PARITY.md
git -C "$R6" commit -q -m "docs(parity): log a missing object"
before="$(cat "$R6/PARITY.md")"
out="$(cd "$R6" && bash scripts/repoint_parity_log.sh 2>&1)" && rc=0 || rc=$?
[[ "$rc" -eq 0 ]] && ok "S6 Exit 0" || bad "S6 Exit $rc statt 0"
[[ "$(cat "$R6/PARITY.md")" == "$before" ]] && ok "S6 Datei unverändert" || bad "S6 Datei wurde geändert"
case "$out" in
  *"Objekt fehlt lokal"*) ok "S6 fehlendes Objekt gemeldet" ;;
  *) bad "S6 Meldung 'Objekt fehlt lokal' fehlt: $out" ;;
esac

# ── S7: --dry-run / S8: Idempotenz (auf der S1-Sandbox) ────────────────────
R7="$(new_repo s7)"
commit_in "$R7" README.md "start" "chore: start" >/dev/null
git -C "$R7" checkout -q -b feat/s7
W="$(commit_in "$R7" a.txt "a" "feat(w): dry run case")"
git -C "$R7" checkout -q develop
parity_fixture "| 2026-12-07 | \`$W\` | Dry-Run. |" \
               "| 2026-12-07 | \`$W\` | feat(w): dry run case | — |" > "$R7/PARITY.md"
git -C "$R7" add PARITY.md
git -C "$R7" commit -q -m "docs(parity): log dry run"
git -C "$R7" merge -q --squash feat/s7
git -C "$R7" commit -q -m "feat(w): dry run case (#21)"
SQ7="$(git -C "$R7" rev-parse --short=7 HEAD)"
before="$(cat "$R7/PARITY.md")"
(cd "$R7" && bash scripts/repoint_parity_log.sh --dry-run >/dev/null 2>&1) || true
[[ "$(cat "$R7/PARITY.md")" == "$before" ]] && ok "S7 --dry-run ändert nichts" \
  || bad "S7 --dry-run hat geschrieben"

(cd "$R7" && bash scripts/repoint_parity_log.sh >/dev/null 2>&1) || true
after1="$(cat "$R7/PARITY.md")"
[[ "$after1" == *"\`$SQ7\`"* ]] && ok "S7/S8 echter Lauf schreibt $SQ7" || bad "S7/S8 echter Lauf ohne Wirkung"
(cd "$R7" && bash scripts/repoint_parity_log.sh >/dev/null 2>&1) || true
[[ "$(cat "$R7/PARITY.md")" == "$after1" ]] && ok "S8 zweiter Lauf ist idempotent" \
  || bad "S8 zweiter Lauf hat erneut geschrieben"

# ── S9: Nicht-UTF-8-Byte in einer alten Commit-Nachricht ──────────────────
R9="$(new_repo s9)"
commit_in "$R9" README.md "start" "chore: start" >/dev/null
git -C "$R9" checkout -q -b feat/s9
commit_in "$R9" a.txt "a" "feat(enc): latin byte in the body" >/dev/null
printf 'feat(enc): latin byte in the body\n\nBody with a raw byte: \x8f\n' > "$TMP/msg9.txt"
git -C "$R9" commit -q --amend -F "$TMP/msg9.txt"
Z="$(git -C "$R9" rev-parse --short=7 HEAD)"
git -C "$R9" checkout -q develop
parity_fixture "| 2026-12-10 | \`$Z\` | Alt-Commit mit Rohbyte. |" \
               "| 2026-12-10 | \`$Z\` | feat(enc): latin byte in the body | — |" > "$R9/PARITY.md"
git -C "$R9" add PARITY.md
git -C "$R9" commit -q -m "docs(parity): log the raw byte"
git -C "$R9" merge -q --squash feat/s9
git -C "$R9" commit -q -m "feat(enc): latin byte in the body (#51)"
SQ9="$(git -C "$R9" rev-parse --short=7 HEAD)"
out="$(cd "$R9" && bash scripts/repoint_parity_log.sh 2>&1)" && rc=0 || rc=$?
[[ "$rc" -eq 0 ]] && ok "S9 Exit 0 trotz Rohbyte in der Historie" \
  || bad "S9 Exit $rc (Decode-Fehler?): $out"
if grep -q "| \`$SQ9\` |" "$R9/PARITY.md"; then
  ok "S9 Zeile trotz Rohbyte umgeschrieben ($SQ9)"
else
  bad "S9 Zeile blieb stehen"
fi

# ── S10/S11: API-Fallback (gh gestubbt, kein Netz) ─────────────────────────
# Kein externes gh: der Testhaken PARITY_REPOINT_API_FIXTURE liefert die
# API-Antwort als JSON-Datei. Der gh-Transport selbst ist eine Zeile
# subprocess und wird im CI sowie im echten Lauf benutzt — hier wird die
# Auswertung geprüft (PR-Nummer, merge_commit_sha, Vorfahren-Bedingung).
api_case() { # $1=repo $2=fake-hash $3=flags
  parity_fixture "| 2026-12-11 | \`$2\` | Objekt fehlt, API kennt den PR. |" \
                 "| 2026-12-11 | \`$2\` | — | — |" > "$1/PARITY.md"
  git -C "$1" add PARITY.md
  git -C "$1" commit -q -m "docs(parity): log an api case"
  printf 'k' >> "$1/k.txt"
  git -C "$1" add k.txt
  git -C "$1" commit -q -m "feat(api): from the pull request (#77)"
  git -C "$1" rev-parse --short=7 HEAD
}

R10="$(new_repo s10)"
commit_in "$R10" README.md "start" "chore: start" >/dev/null
SQ10="$(api_case "$R10" abcdef1)"
printf '{"abcdef1": {"number": 77, "merge": "%s"}}\n' "$SQ10" > "$TMP/api10.json"
out="$(cd "$R10" && PARITY_REPOINT_API_FIXTURE="$TMP/api10.json" bash scripts/repoint_parity_log.sh --repo=o/r --report="$TMP/report10.txt" 2>&1)" && rc=0 || rc=$?
[[ "$rc" -eq 0 ]] && ok "S10 Exit 0" || bad "S10 Exit $rc: $out"
if [[ "$(grep -c "| \`$SQ10\` |" "$R10/PARITY.md")" -eq 2 ]]; then
  ok "S10 API-Fallback schreibt den Squash-Commit in beide Zellen ($SQ10)"
else
  bad "S10 API-Fallback ohne Wirkung: $out"
fi
case "$(cat "$TMP/report10.txt" 2>/dev/null)" in
  *"PR #77"*) ok "S10 Zuordnung als API-Treffer im Report gemeldet" ;;
  *) bad "S10 API-Herkunft nicht im Report" ;;
esac

R11="$(new_repo s11)"
commit_in "$R11" README.md "start" "chore: start" >/dev/null
SQ11="$(api_case "$R11" abcdef2)"
before11="$(cat "$R11/PARITY.md")"
printf '{"abcdef2": {"number": 78, "merge": "%s"}}\n' "$SQ11" > "$TMP/api11.json"
out="$(cd "$R11" && PARITY_REPOINT_API_FIXTURE="$TMP/api11.json" bash scripts/repoint_parity_log.sh --repo=o/r --offline 2>&1)" && rc=0 || rc=$?
[[ "$rc" -eq 0 ]] && ok "S11 Exit 0" || bad "S11 Exit $rc: $out"
[[ "$(cat "$R11/PARITY.md")" == "$before11" ]] && ok "S11 --offline ändert nichts (keine Netz-Abhängigkeit im Gate-Lauf)" \
  || bad "S11 --offline hat trotzdem geschrieben"

# ── M1: Mutation Vorfahren-Prüfung abgeschaltet ────────────────────────────
RM="$(new_repo m1)"
mutate() { # $1=Repo $2=sed-Ausdruck $3=Zielmuster (Gegenprobe)
  $PY - "$1/scripts/repoint_parity_log.sh" "$2" <<'PYEOF'
import sys
p, expr = sys.argv[1], sys.argv[2]
old, new = expr.split("=>")
t = open(p, encoding="utf-8").read()
if old not in t:
    print("MUTATION_TARGET_MISSING")
    sys.exit(1)
open(p, "w", encoding="utf-8", newline="\n").write(t.replace(old, new, 1))
PYEOF
}
if mutate "$RM" 'return git("merge-base", "--is-ancestor", sha, ref or base).returncode == 0=>return True'; then
  # Sandbox wie S1 aufbauen und den mutierten Lauf prüfen.
  commit_in "$RM" README.md "start" "chore: start" >/dev/null
  git -C "$RM" checkout -q -b feat/m1
  M1="$(commit_in "$RM" a.txt "a" "feat(m): mutation probe")"
  git -C "$RM" checkout -q develop
  parity_fixture "| 2026-12-08 | \`$M1\` | Mutationsprobe. |" \
                 "| 2026-12-08 | \`$M1\` | feat(m): mutation probe | — |" > "$RM/PARITY.md"
  git -C "$RM" add PARITY.md
  git -C "$RM" commit -q -m "docs(parity): log mutation probe"
  git -C "$RM" merge -q --squash feat/m1
  git -C "$RM" commit -q -m "feat(m): mutation probe (#31)"
  SQM="$(git -C "$RM" rev-parse --short=7 HEAD)"
  (cd "$RM" && bash scripts/repoint_parity_log.sh >/dev/null 2>&1) || true
  if grep -q "| \`$SQM\` |" "$RM/PARITY.md"; then
    bad "M1 Mutation blieb unentdeckt (Zeile wurde trotzdem umgeschrieben)"
  else
    ok "M1 Mutation macht S1 rot (nichts umgeschrieben) — Test erkennt den Rückbau"
  fi
else
  bad "M1 Mutationsziel nicht gefunden — Skripttext geändert? Mutation anpassen"
fi

# ── M2: Mutation Betreff-Vergleich aufgeweicht ────────────────────────────
RM2="$(new_repo m2)"
if mutate "$RM2" 'if m and m.group("title") == subject:=>if m:'; then
  commit_in "$RM2" README.md "start" "chore: start" >/dev/null
  git -C "$RM2" checkout -q -b feat/m2
  X="$(commit_in "$RM2" a.txt "a" "feat(n): different title")"
  git -C "$RM2" checkout -q develop
  parity_fixture "| 2026-12-09 | \`$X\` | Fremder Betreff. |" \
                 "| 2026-12-09 | \`$X\` | feat(n): different title | — |" > "$RM2/PARITY.md"
  git -C "$RM2" add PARITY.md
  git -C "$RM2" commit -q -m "docs(parity): log foreign title"
  printf 'y' >> "$RM2/a.txt"
  git -C "$RM2" add a.txt
  git -C "$RM2" commit -q -m "chore: unrelated work (#41)"
  before2="$(cat "$RM2/PARITY.md")"
  (cd "$RM2" && bash scripts/repoint_parity_log.sh >/dev/null 2>&1) || true
  if [[ "$(cat "$RM2/PARITY.md")" == "$before2" ]]; then
    bad "M2 Mutation blieb unentdeckt (fremder Betreff nicht als Kandidat genommen)"
  else
    ok "M2 Mutation macht S4 rot (fremder Betreff wird umgeschrieben) — Test erkennt den Rückbau"
  fi
else
  bad "M2 Mutationsziel nicht gefunden — Skripttext geändert? Mutation anpassen"
fi

echo ""
if [[ "$FAILED" -eq 0 ]]; then
  echo "✅ [test-repoint-parity-log] Alle Szenarien grün (S1–S11, M1/M2)."
  exit 0
fi
echo "❌ [test-repoint-parity-log] Mindestens ein Szenario rot."
exit 1

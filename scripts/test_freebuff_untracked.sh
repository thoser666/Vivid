#!/usr/bin/env bash
# Verhaltensprobe für scripts/check_freebuff_untracked.sh.
#
# Warum: der Staging-Guard (check_generated_dashboard_staged.sh) prüft nur den
# Index des laufenden Push-Vorgangs. Eine Datei, die in einem anderen Branch
# oder PR bereits committet ist, sieht er nie — genau so wanderte das Dashboard
# bei #473 als Konfliktdatei mit. Dieser Guard prüft den ganzen getrackten
# Baum; die Probe zeigt in echten Git-Sandboxen (offline, kein Netzwerk):
#   S1 getracktes Dashboard im Repo (der Vorfall)          -> rot
#   S2 andere getrackte .freebuff-Datei                   -> rot
#   S3 nur ignorierte, untracked Datei                     -> grün
#   S4 getrackte Datei außerhalb von .freebuff             -> grün
# Mutationen M1 (Index-Prüfung abgeschaltet) und M2 (Pfadfilter entfernt)
# müssen die jeweilige Erwartung kippen; der Mutant läuft als Kopie in $TMP,
# das Repo-Skript wird am Ende per Hash auf Unverändertheit geprüft.
#
# Aufruf: bash scripts/test_freebuff_untracked.sh
set -euo pipefail

cd "$(dirname "$0")/.."

GUARD=scripts/check_freebuff_untracked.sh

PASS=0
FAIL=0
ok()  { PASS=$((PASS + 1)); }
bad() { printf '❌ FAIL: %s\n' "$1" >&2; FAIL=$((FAIL + 1)); }

[[ -f "$GUARD" ]] || { echo "❌ [freebuff-guard-test] $GUARD fehlt." >&2; exit 1; }
command -v git >/dev/null 2>&1 || { echo "❌ [freebuff-guard-test] git fehlt." >&2; exit 1; }

GUARD_ABS="$(cd "$(dirname "$GUARD")" && pwd)/$(basename "$GUARD")"
SHA_BEFORE="$(git hash-object "$GUARD")"

# Sandbox fail-closed: ein leeres mktemp-Ergebnis darf nie zu `git -C ""` im
# aufrufenden Repo werden (Vorfall 12.12.2026: Testidentitaet + core.bare in
# .git/config, base-Commits im Worktree).
source scripts/sandbox_lib.sh
sandbox_root TMP
trap 'rm -rf "$TMP"' EXIT

# Sandbox: Repo mit /.freebuff/ in .gitignore und untracked Dashboard.
make_repo() { # $1=dir
  sandbox_require "$1" make_repo
  git init -q "$1"
  git -C "$1" config user.email guard@test.local
  git -C "$1" config user.name freebuff-guard-test
  # Sandbox-local: keine LF->CRLF-Warnungen/Umwandlung, sonst rauscht der Lauf.
  git -C "$1" config core.autocrlf false
  printf '/.freebuff/\n' > "$1/.gitignore"
  printf 'base\n' > "$1/README.md"
  mkdir -p "$1/.freebuff"
  printf '<html>generated</html>\n' > "$1/.freebuff/vivid-status.html"
  git -C "$1" add .gitignore README.md
  # Fail-closed: ein fehlgeschlagener Sandbox-Aufbau darf NIE als Szenario-
  # Ergebnis durchgehen (sonst sieht eine kaputte Probe wie die Erwartung aus).
  git -C "$1" commit -qm base \
    || { echo "❌ [freebuff-guard-test] Sandbox-Commit fehlgeschlagen: $1" >&2; exit 1; }
}

guard_rc() { # $1=dir $2=script
  sandbox_require_dir "$1" guard_rc
  ( cd "$1" && bash "$2" ) >"$1/guard.out" 2>&1
  echo $?
}

sc_tracked_dashboard() { # $1=script — der gemeldete Vorfall
  local d
  sandbox_new_dir d "$TMP" s1
  make_repo "$d"
  git -C "$d" add -f .freebuff/vivid-status.html
  git -C "$d" commit -qm tracked
  [[ "$(guard_rc "$d" "$1")" -eq 1 ]]
}

sc_tracked_other_freebuff() { # $1=script — ganze .freebuff/ geprüft
  local d
  sandbox_new_dir d "$TMP" s2
  make_repo "$d"
  printf 'project-id\n' > "$d/.freebuff/project-id"
  git -C "$d" add -f .freebuff/project-id
  git -C "$d" commit -qm tracked-other
  [[ "$(guard_rc "$d" "$1")" -eq 1 ]]
}

sc_ignored_only() { # $1=script — Negativkontrolle: untracked bleibt grün
  local d
  sandbox_new_dir d "$TMP" s3
  make_repo "$d"
  [[ "$(guard_rc "$d" "$1")" -eq 0 ]]
}

sc_unrelated_tracked() { # $1=script — Datei außerhalb .freebuff bleibt grün
  local d
  sandbox_new_dir d "$TMP" s4
  make_repo "$d"
  printf 'more\n' >> "$d/README.md"
  git -C "$d" add README.md
  git -C "$d" commit -qm readme
  [[ "$(guard_rc "$d" "$1")" -eq 0 ]]
}

expect() { # $1=name $2=szenario $3=script $4=pass|fail
  local res
  if "$2" "$3"; then res=pass; else res=fail; fi
  if [[ "$res" == "$4" ]]; then
    ok
  else
    bad "$1: erwartet '$4', erhalten '$res'"
  fi
}

expect "S1 getracktes Dashboard ist rot" sc_tracked_dashboard "$GUARD_ABS" pass
expect "S2 andere getrackte .freebuff-Datei ist rot" sc_tracked_other_freebuff "$GUARD_ABS" pass
expect "S3 ignorierte, untracked Datei bleibt grün" sc_ignored_only "$GUARD_ABS" pass
expect "S4 getrackte Datei außerhalb .freebuff bleibt grün" sc_unrelated_tracked "$GUARD_ABS" pass

# ── Mutationsproben ─────────────────────────────────────────────────────────
mutate() { # $1=Quelle $2=alt $3=neu
  case "$1" in
    *"$2"*) ;;
    *) echo "Mutation nicht anwendbar (Muster fehlt): $2" >&2; return 2 ;;
  esac
  printf '%s' "${1/"$2"/"$3"}"
}

SRC="$(cat "$GUARD")"
M1="$(mutate "$SRC" 'if (( ${#tracked[@]} > 0 )); then' 'if false; then')" \
  || { echo "❌ [freebuff-guard-test] Mutation M1 nicht anwendbar." >&2; exit 1; }
printf '%s' "$M1" > "$TMP/m1.sh"

M2="$(mutate "$SRC" 'git ls-files -- .freebuff' 'git ls-files')" \
  || { echo "❌ [freebuff-guard-test] Mutation M2 nicht anwendbar." >&2; exit 1; }
printf '%s' "$M2" > "$TMP/m2.sh"

expect "M1 ohne Index-Prüfung lässt das getrackte Dashboard durch" sc_tracked_dashboard "$TMP/m1.sh" fail
expect "M2 ohne Pfadfilter meldet eine getrackte Datei außerhalb" sc_unrelated_tracked "$TMP/m2.sh" fail

# ── Registrierung (Hausregel: Gate + CI) ────────────────────────────────────
grep -qF 'check_freebuff_untracked.sh' scripts/pre-push.sh \
  && ok || bad "scripts/pre-push.sh registriert den Guard nicht"
grep -qF 'test_freebuff_untracked.sh' scripts/pre-push.sh \
  && ok || bad "scripts/pre-push.sh registriert den Selbsttest nicht"
grep -qF 'test_freebuff_untracked.sh' .github/workflows/android-ci.yml \
  && ok || bad ".github/workflows/android-ci.yml registriert den Selbsttest nicht"
grep -qF 'test_freebuff_untracked.sh' scripts/test_pre_push.sh \
  && ok || bad "scripts/test_pre_push.sh prüft den Selbsttest nicht"

[[ "$(git hash-object "$GUARD")" == "$SHA_BEFORE" ]] \
  && ok || bad "Guard-Skript wurde von der Probe verändert"

echo ""
printf '✅ [freebuff-guard-test] %d Pass, %d Fail\n' "$PASS" "$FAIL"
[[ "$FAIL" -eq 0 ]]

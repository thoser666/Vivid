#!/usr/bin/env bash
# Verhaltensprobe für scripts/check_generated_dashboard_staged.sh.
#
# Warum: die generierte Dashboard-Datei bleibt untracked (.gitignore), damit
# kein Branch eine eigene Fassung mitschleppt (#473: Dashboard und PARITY.md
# waren zwei von vier Konfliktdateien). Ein `git add -f` umgeht .gitignore —
# der Guard muss genau das rot melden.
#
# Geprüft wird in echten Git-Sandboxen (offline, kein Netzwerk):
#   S1 `git add -f` im Repo, in dem die Datei nur ignoriert ist  -> rot
#   S2 getrackte Datei geändert und gestaged                     -> rot
#   S3 gestagte Löschung (die Umstellung selbst)                 -> grün
#   S4 fremde Datei gestaged, Dashboard unberührt                -> grün
#   S5 nichts gestaged                                           -> grün
# Mutationsproben M1 (Index-Prüfung entfernt) und M2 (Pfadfilter entfernt)
# müssen die jeweilige Erwartung kippen; der Mutant läuft als Kopie in $TMP,
# das Repo-Skript wird am Ende per Hash auf Unverändertheit geprüft.
#
# Aufruf: bash scripts/test_generated_dashboard_staged.sh
set -euo pipefail

cd "$(dirname "$0")/.."

GUARD=scripts/check_generated_dashboard_staged.sh
DASHBOARD=.freebuff/vivid-status.html

PASS=0
FAIL=0
ok()  { PASS=$((PASS + 1)); }
bad() { printf '❌ FAIL: %s\n' "$1" >&2; FAIL=$((FAIL + 1)); }

[[ -f "$GUARD" ]] || { echo "❌ [dashboard-guard-test] $GUARD fehlt." >&2; exit 1; }
command -v git >/dev/null 2>&1 || { echo "❌ [dashboard-guard-test] git fehlt." >&2; exit 1; }

GUARD_ABS="$(cd "$(dirname "$GUARD")" && pwd)/$(basename "$GUARD")"
SHA_BEFORE="$(git hash-object "$GUARD")"

# Sandbox fail-closed: ein leeres mktemp-Ergebnis darf nie zu `git -C ""` im
# aufrufenden Repo werden (Vorfall 12.12.2026: Testidentitaet + core.bare in
# .git/config, base-Commits im Worktree).
source scripts/sandbox_lib.sh
sandbox_root TMP
trap 'rm -rf "$TMP"' EXIT

# Sandbox: Repo mit `/.freebuff/` in .gitignore und optional getracktem
# Dashboard (getrackt = der heutige Zustand vor der Umstellung).
make_repo() { # $1=dir $2=tracked|clean
  sandbox_require "$1" make_repo
  git init -q "$1"
  git -C "$1" config user.email guard@test.local
  git -C "$1" config user.name dashboard-guard-test
  # Sandbox-local: keine LF->CRLF-Warnungen/Umwandlung, sonst rauscht der Lauf.
  git -C "$1" config core.autocrlf false
  printf '/.freebuff/\n' > "$1/.gitignore"
  printf 'base\n' > "$1/README.md"
  mkdir -p "$1/.freebuff"
  printf '<html>generated</html>\n' > "$1/$DASHBOARD"
  if [[ "${2:-tracked}" == tracked ]]; then
    git -C "$1" add -f "$DASHBOARD"
  fi
  git -C "$1" add .gitignore README.md
  # Fail-closed: ein fehlgeschlagener Sandbox-Aufbau darf NIE als Szenario-
  # Ergebnis durchgehen (sonst sieht eine kaputte Probe wie die erwartete
  # Mutation aus).
  git -C "$1" commit -qm base \
    || { echo "❌ [dashboard-guard-test] Sandbox-Commit fehlgeschlagen: $1" >&2; exit 1; }
}

# Exit-Code des Guards im Sandbox-Repo.
guard_rc() { # $1=dir $2=script
  sandbox_require_dir "$1" guard_rc
  ( cd "$1" && bash "$2" ) >"$1/guard.out" 2>&1
  echo $?
}

sc_force_add() { # $1=script — der gemeldete Vorfall: git add -f umgeht .gitignore
  local d
  sandbox_new_dir d "$TMP" s1
  make_repo "$d" clean
  git -C "$d" add -f "$DASHBOARD"
  [[ "$(guard_rc "$d" "$1")" -eq 1 ]]
}

sc_tracked_change() { # $1=script — getrackte Datei erneut gestaged
  local d
  sandbox_new_dir d "$TMP" s2
  make_repo "$d" tracked
  printf '<html>edited</html>\n' > "$d/$DASHBOARD"
  git -C "$d" add -f "$DASHBOARD"
  [[ "$(guard_rc "$d" "$1")" -eq 1 ]]
}

sc_staged_deletion() { # $1=script — Umstellung darf nicht blockiert werden
  local d
  sandbox_new_dir d "$TMP" s3
  make_repo "$d" tracked
  git -C "$d" rm -q --cached "$DASHBOARD"
  [[ "$(guard_rc "$d" "$1")" -eq 0 ]]
}

sc_unrelated_staged() { # $1=script — Negativkontrolle
  local d
  sandbox_new_dir d "$TMP" s4
  make_repo "$d" tracked
  printf 'more\n' >> "$d/README.md"
  git -C "$d" add README.md
  [[ "$(guard_rc "$d" "$1")" -eq 0 ]]
}

sc_clean() { # $1=script
  local d
  sandbox_new_dir d "$TMP" s5
  make_repo "$d" tracked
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

expect "S1 git add -f macht den Guard rot" sc_force_add "$GUARD_ABS" pass
expect "S2 erneut gestagte getrackte Datei ist rot" sc_tracked_change "$GUARD_ABS" pass
expect "S3 gestagte Löschung bleibt grün" sc_staged_deletion "$GUARD_ABS" pass
expect "S4 fremde gestagte Datei bleibt grün" sc_unrelated_staged "$GUARD_ABS" pass
expect "S5 sauberer Index bleibt grün" sc_clean "$GUARD_ABS" pass

# ── Mutationsproben ─────────────────────────────────────────────────────────
mutate() { # $1=Quelle $2=alt $3=neu
  case "$1" in
    *"$2"*) ;;
    *) echo "Mutation nicht anwendbar (Muster fehlt): $2" >&2; return 2 ;;
  esac
  printf '%s' "${1/"$2"/"$3"}"
}

SRC="$(cat "$GUARD")"
M1="$(mutate "$SRC" 'if [[ -n "$staged" ]]; then' 'if false; then')" \
  || { echo "❌ [dashboard-guard-test] Mutation M1 nicht anwendbar." >&2; exit 1; }
printf '%s' "$M1" > "$TMP/m1.sh"

M2="$(mutate "$SRC" '--diff-filter=ACMRTUXB -- "$DASHBOARD"' '--diff-filter=ACMRTUXB')" \
  || { echo "❌ [dashboard-guard-test] Mutation M2 nicht anwendbar." >&2; exit 1; }
printf '%s' "$M2" > "$TMP/m2.sh"

expect "M1 ohne Index-Prüfung lässt git add -f durch" sc_force_add "$TMP/m1.sh" fail
expect "M1 ohne Index-Prüfung lässt die getrackte Änderung durch" sc_tracked_change "$TMP/m1.sh" fail
expect "M2 ohne Pfadfilter meldet eine fremde gestagte Datei" sc_unrelated_staged "$TMP/m2.sh" fail

# ── Registrierung (Hausregel: Gate + CI) ────────────────────────────────────
grep -qF 'check_generated_dashboard_staged.sh' scripts/pre-push.sh \
  && ok || bad "scripts/pre-push.sh registriert den Guard nicht"
grep -qF 'test_generated_dashboard_staged.sh' .github/workflows/android-ci.yml \
  && ok || bad ".github/workflows/android-ci.yml registriert den Selbsttest nicht"
grep -qF 'test_generated_dashboard_staged.sh' scripts/test_pre_push.sh \
  && ok || bad "scripts/test_pre_push.sh prüft den Selbsttest nicht"

[[ "$(git hash-object "$GUARD")" == "$SHA_BEFORE" ]] \
  && ok || bad "Guard-Skript wurde von der Probe verändert"

echo ""
printf '✅ [dashboard-guard-test] %d Pass, %d Fail\n' "$PASS" "$FAIL"
[[ "$FAIL" -eq 0 ]]

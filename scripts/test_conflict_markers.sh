#!/usr/bin/env bash
# Verhaltensprobe für scripts/check_conflict_markers.sh.
#
# Warum: der Guard prüft Textmuster in einem Git-Index — ohne Probe ist nicht zu
# sehen, ob er die halb aufgelöste Datei (nur `>>>>>>>`) noch fängt und ob er
# die Markdown-Unterstreichung `=======` in Ruhe lässt. Beides wird hier in
# echten Git-Sandboxen (offline) gezeigt:
#   S1 sauberer Index                                -> grün
#   S2 gestageter Konflikt (<<<<<<< + >>>>>>>)       -> rot
#   S3 halb aufgelöst, nur `>>>>>>>`                 -> rot
#   S4 diff3-Basismarke `|||||||`                    -> rot
#   S5 `=======` als Markdown-Unterstreichung        -> grün (kein Fehlalarm)
#   S6 Marken nur in einer UNTRACKED Datei           -> grün (nur der Index zählt)
# Mutationen: M1 (>>>>>>>-Alternative trifft nie) muss S3 kippen, M2 (Muster
# trifft nie) muss S2 kippen. Das Repo-Skript bleibt unverändert (Hash-Probe).
#
# Aufruf: bash scripts/test_conflict_markers.sh
set -euo pipefail

cd "$(dirname "$0")/.."

GUARD=scripts/check_conflict_markers.sh

PASS=0
FAIL=0
ok()  { PASS=$((PASS + 1)); }
bad() { printf '❌ FAIL: %s\n' "$1" >&2; FAIL=$((FAIL + 1)); }
fail() { printf '❌ [conflict-guard-test] %s\n' "$1" >&2; exit 1; }

[[ -f "$GUARD" ]] || fail "$GUARD fehlt."
command -v git >/dev/null 2>&1 || fail "git fehlt."

GUARD_ABS="$(cd "$(dirname "$GUARD")" && pwd)/$(basename "$GUARD")"
SHA_BEFORE="$(git hash-object "$GUARD")"

# Sandbox fail-closed: ein leeres mktemp-Ergebnis darf nie zu `git -C ""` im
# aufrufenden Repo werden (Vorfall 12.12.2026: Testidentitaet + core.bare in
# .git/config, base-Commits im Worktree).
source scripts/sandbox_lib.sh
sandbox_root TMP
trap 'rm -rf "$TMP"' EXIT

make_repo() { # $1=dir
  sandbox_require "$1" make_repo
  git init -q "$1"
  git -C "$1" config user.email guard@test.local
  git -C "$1" config user.name conflict-guard-test
  # Sandbox-lokal: keine LF->CRLF-Warnungen, sonst rauscht der Lauf.
  git -C "$1" config core.autocrlf false
  printf 'base\n' > "$1/README.md"
  git -C "$1" add README.md
  # Fail-closed: ein kaputter Sandbox-Aufbau darf nie als Szenario-Ergebnis gelten.
  git -C "$1" commit -qm base || fail "Sandbox-Commit fehlgeschlagen: $1"
}

guard_rc() { # $1=dir $2=script
  sandbox_require_dir "$1" guard_rc
  ( cd "$1" && bash "$2" ) >"$1/guard.out" 2>&1
  echo $?
}

expect_rc() { # $1=erwartet $2=tatsächlich $3=Name
  if [[ "$1" == "$2" ]]; then ok; else bad "$3: erwartet Exit $1, war $2"; fi
}

# --- Szenarien (jedes mit erwartetem Exit, damit Mutanten kippen können) -----

sc_clean() { # $1=script $2=erwartet (Default 0)
  local d rc want="${2:-0}"
  sandbox_new_dir d "$TMP" s1
  make_repo "$d"
  rc="$(guard_rc "$d" "$1")"
  expect_rc "$want" "$rc" "S1 sauberer Index"
}

sc_staged_conflict() { # $1=script $2=erwartet (Default 1)
  local d rc want="${2:-1}"
  sandbox_new_dir d "$TMP" s2
  make_repo "$d"
  {
    printf 'fun a() = 1\n'
    printf '%s\n' '<<<<<<< HEAD'
    printf 'fun b() = 2\n'
    printf '%s\n' '======='
    printf 'fun b() = 3\n'
    printf '%s\n' '>>>>>>> feature'
  } >"$d/Engine.kt"
  git -C "$d" add Engine.kt
  rc="$(guard_rc "$d" "$1")"
  expect_rc "$want" "$rc" "S2 gestageter Konflikt"
}

sc_half_resolved() { # $1=script $2=erwartet (Default 1) — nur die theirs-Marke blieb
  local d rc want="${2:-1}"
  sandbox_new_dir d "$TMP" s3
  make_repo "$d"
  printf 'fun b() = 2\n' >"$d/Engine.kt"
  printf '%s\n' '>>>>>>> feature' >>"$d/Engine.kt"
  git -C "$d" add Engine.kt
  rc="$(guard_rc "$d" "$1")"
  expect_rc "$want" "$rc" "S3 halb aufgelöst (nur >>>>>>>)"
}

sc_diff3_base() { # $1=script $2=erwartet (Default 1) — diff3 hinterlässt eine Basismarke
  local d rc want="${2:-1}"
  sandbox_new_dir d "$TMP" s4
  make_repo "$d"
  printf 'fun b() = 2\n' >"$d/Engine.kt"
  printf '%s\n' '||||||| merged common ancestors' >>"$d/Engine.kt"
  git -C "$d" add Engine.kt
  rc="$(guard_rc "$d" "$1")"
  expect_rc "$want" "$rc" "S4 diff3-Basismarke"
}

sc_setext_heading() { # $1=script $2=erwartet (Default 0) — Negativkontrolle
  local d rc want="${2:-0}"
  sandbox_new_dir d "$TMP" s5
  make_repo "$d"
  {
    printf 'Titel\n'
    printf '%s\n' '======='
    printf 'Text\n'
  } >"$d/NOTES.md"
  git -C "$d" add NOTES.md
  rc="$(guard_rc "$d" "$1")"
  expect_rc "$want" "$rc" "S5 Markdown-Unterstreichung ======="
}

sc_untracked_only() { # $1=script $2=erwartet (Default 0) — nur der Index zählt
  local d rc want="${2:-0}"
  sandbox_new_dir d "$TMP" s6
  make_repo "$d"
  printf '%s\n' '<<<<<<< HEAD' >"$d/scratch.kt"
  rc="$(guard_rc "$d" "$1")"
  expect_rc "$want" "$rc" "S6 Marke nur untracked"
}

echo "▶ [conflict-guard-test] S1-S6 am Repo-Skript"
sc_clean "$GUARD_ABS"
sc_staged_conflict "$GUARD_ABS"
sc_half_resolved "$GUARD_ABS"
sc_diff3_base "$GUARD_ABS"
sc_setext_heading "$GUARD_ABS"
sc_untracked_only "$GUARD_ABS"

# --- Mutationen -------------------------------------------------------------

# M1: die theirs-Marke trifft nie -> S3 darf nicht mehr rot werden.
MUT1="$TMP/mutant-theirs.sh"
sed "s/^THEIRS=.*/THEIRS='X{7}( |\$)'/" "$GUARD" >"$MUT1"
if ! grep -q "^THEIRS='X" "$MUT1"; then
  bad "M1 konnte nicht gebaut werden (THEIRS-Zeile fehlt im Guard)"
else
  echo "▶ [conflict-guard-test] M1: theirs-Marke trifft nie — S3 muss grün werden"
  sc_half_resolved "$MUT1" 0
fi

# M2: Muster trifft nie -> S2 darf nicht mehr rot werden (Fail-open-Canary).
MUT2="$TMP/mutant-never.sh"
sed "s/^PATTERN=.*/PATTERN='^X{7}( |\$)'/" "$GUARD" >"$MUT2"
if ! grep -q "^PATTERN='\^X" "$MUT2"; then
  bad "M2 konnte nicht gebaut werden (PATTERN-Zeile fehlt im Guard)"
else
  echo "▶ [conflict-guard-test] M2: Muster trifft nie — S2 muss grün werden"
  sc_staged_conflict "$MUT2" 0
fi

SHA_AFTER="$(git hash-object "$GUARD")"
[[ "$SHA_BEFORE" == "$SHA_AFTER" ]] || bad "Guard-Skript wurde vom Test verändert"

echo
echo "conflict-guard-test: $PASS grün, $FAIL rot"
if (( FAIL > 0 )); then
  exit 1
fi
echo "✅ [conflict-guard-test] Index-Prüfung, alle Marken und die Negativkontrollen belegt."

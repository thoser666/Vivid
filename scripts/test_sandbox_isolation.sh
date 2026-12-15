#!/usr/bin/env bash
# Selbsttest: Sandbox-Isolation der Guard-Selbsttests (Vorfall 12.12.2026).
#
# Warum: Im Pre-Push-Gate schlug `mktemp -d "$TMP/sN.XXXXXX"` fehl. Die
# Szenario-Funktionen laufen aus `if …; then` heraus — dort ist `set -e` aus.
# Das leere Ergebnis lief weiter als `git -C "" …` / `git init` im AUFRUFENDEN
# Repo: Testidentität (`user.name=…-guard-test`) und `core.bare` landeten in
# `.git/config`, dazu `base`-Commits im Worktree.
#
# Geprüft wird (in einem Wegwerf-Repo, nie im echten Repo):
#   U1–U4  sandbox_lib lehnt leeren, relativen, im Repo liegenden Pfad ab
#          und liefert für gültige Pfade ein Verzeichnis außerhalb des Repos
#   S<n>   jeder betroffene Selbsttest bricht bei kaputtem mktemp ab (Exit != 0)
#          und lässt `.git/config`, die Commit-Zahl und den Worktree unberührt
#          M1 = jedes mktemp schlägt fehl
#          M2 = nur mktemp-Aufrufe mit Präfix schlagen fehl (der Vorfall)
#   R1–R3  Registrierung im Gate, in der CI und im Gate-Dry-Run-Test
#
# Aufruf: bash scripts/test_sandbox_isolation.sh

set -euo pipefail

cd "$(dirname "$0")/.."

LIB=scripts/sandbox_lib.sh
PASS=0
FAIL=0
ok()  { PASS=$((PASS + 1)); }
bad() { printf '❌ FAIL: %s\n' "$1" >&2; FAIL=$((FAIL + 1)); }

[[ -f "$LIB" ]] || { echo "❌ [sandbox-test] $LIB fehlt." >&2; exit 1; }
command -v git >/dev/null 2>&1 || { echo "❌ [sandbox-test] git fehlt." >&2; exit 1; }

source "$LIB"
sandbox_root SCRATCH
trap 'rm -rf "$SCRATCH"' EXIT

# ── U: die Library selbst ───────────────────────────────────────────────────
# Jede Prüfung läuft in einer eigenen Shell: sandbox_die beendet den Prozess.
lib_rc() { # $1=Kommando-Schnipsel -> Exit-Code
  bash -c "source '$PWD/$LIB' >/dev/null 2>&1; $1" >/dev/null 2>&1
  echo $?
}

expect_rc() { # $1=erwartet $2=tatsächlich $3=Name
  if [[ "$1" == "$2" ]]; then ok; else bad "$3: erwartet Exit $1, war $2"; fi
}

expect_rc 1 "$(lib_rc 'sandbox_require "" sandbox_require')" \
  "U1 leerer Sandbox-Pfad wird abgelehnt"
expect_rc 1 "$(lib_rc 'sandbox_require "relative/dir" sandbox_require')" \
  "U2 relativer Sandbox-Pfad wird abgelehnt"
expect_rc 1 "$(lib_rc 'sandbox_require "'"$PWD"'" sandbox_require')" \
  "U3 das Repo selbst wird als Sandbox abgelehnt"
u4="$(lib_rc 'sandbox_root T; sandbox_require "$T" sandbox_require')"
expect_rc 0 "$u4" "U4 sandbox_root liefert ein gültiges Verzeichnis"

# ── S: jeder betroffene Selbsttest bei kaputtem mktemp ──────────────────────
# Format: <Skript>:<prefixed|->  (prefixed = nutzt Unter-Sandboxes mit Präfix)
SCRIPTS=(
  test_generated_dashboard_staged.sh:prefixed
  test_freebuff_untracked.sh:prefixed
  test_conflict_markers.sh:prefixed
  test_guard_secrets.sh:-
  test_icu_regex_braces.sh:-
  test_changelog_automation_workflow.sh:-
  test_suppressions_register.sh:-
  test_distribution_stable.sh:-
)

REAL_MKTEMP="$(command -v mktemp)"

# Wegwerf-Repo aus dem Arbeitsbaum (getrackte Dateien, aktueller Stand).
REPO="$SCRATCH/repo"
mkdir -p "$REPO"
{ git ls-files; [[ -f "$LIB" ]] && printf '%s\n' "$LIB"; } \
  | tar -cf "$SCRATCH/tree.tar" -T -
tar -xf "$SCRATCH/tree.tar" -C "$REPO"
(
  cd "$REPO"
  git init -q
  git config user.email base@example.invalid
  git config user.name base
  git config core.autocrlf false
  git add -A >/dev/null 2>&1
  git commit -qm init
)
cp "$REPO/.git/config" "$SCRATCH/config.base"

stub_dir() { # $1=mode(m1|m2) -> Pfad zum PATH-Stub
  local dir="$SCRATCH/stub-$1"
  mkdir -p "$dir"
  if [[ "$1" == "m1" ]]; then
    printf '#!/usr/bin/env bash\nexit 1\n' > "$dir/mktemp"
  else
    # Der Vorfall: nur Aufrufe mit Präfix-Template (Pfad enthält "/") scheitern.
    cat > "$dir/mktemp" <<EOF
#!/usr/bin/env bash
for a in "\$@"; do
  case "\$a" in
    -*|"") continue;;
    */*) echo "mktemp: failed to create directory via template '\$a'" >&2; exit 1;;
  esac
done
exec "$REAL_MKTEMP" "\$@"
EOF
  fi
  chmod +x "$dir/mktemp"
  printf '%s\n' "$dir"
}

probe() { # $1=Skript $2=mode $3=Szenario-Name
  local script="$1" mode="$2" name="$3" d cfg_before n_before cfg_after n_after dirt rc out
  d="$(stub_dir "$mode")"
  cp "$SCRATCH/config.base" "$REPO/.git/config"
  git -C "$REPO" reset -q --hard HEAD
  git -C "$REPO" clean -qfd
  cfg_before="$(md5sum < "$REPO/.git/config")"
  n_before="$(git -C "$REPO" rev-list --count HEAD)"
  out="$( ( cd "$REPO" && PATH="$d:$PATH" bash "scripts/$script" ) 2>&1 )" && rc=0 || rc=$?
  cfg_after="$(md5sum < "$REPO/.git/config")"
  n_after="$(git -C "$REPO" rev-list --count HEAD)"
  dirt="$(git -C "$REPO" status --porcelain)"

  local problems=""
  [[ "$rc" -ne 0 ]] || problems+=" exit=0(fail-open)"
  [[ "$cfg_before" == "$cfg_after" ]] || problems+=" .git/config geändert"
  [[ "$n_before" == "$n_after" ]] || problems+=" $((n_after - n_before)) Commit(s) im Repo"
  [[ -z "$dirt" ]] || problems+=" Worktree geändert: $(printf '%s' "$dirt" | head -1)"
  if [[ -z "$problems" ]]; then
    ok
  else
    bad "$name: $script$problems (Ausgabe: $(printf '%s' "$out" | tail -2 | tr '\n' ' ' | cut -c1-160))"
  fi
}

for entry in "${SCRIPTS[@]}"; do
  script="${entry%%:*}"
  kind="${entry##*:}"
  [[ -f "scripts/$script" ]] || { bad "$script fehlt"; continue; }
  probe "$script" m1 "$script M1 mktemp komplett defekt"
  if [[ "$kind" == "prefixed" ]]; then
    probe "$script" m2 "$script M2 Unter-Sandbox defekt"
  fi
done

# ── R: Registrierung (Hausregel: Gate + CI + Dry-Run-Test) ──────────────────
grep -qF 'test_sandbox_isolation.sh' scripts/pre-push.sh \
  && ok || bad "scripts/pre-push.sh registriert den Selbsttest nicht"
grep -qF 'test_sandbox_isolation.sh' .github/workflows/android-ci.yml \
  && ok || bad ".github/workflows/android-ci.yml registriert den Selbsttest nicht"
grep -qF 'test_sandbox_isolation.sh' scripts/test_pre_push.sh \
  && ok || bad "scripts/test_pre_push.sh prüft den Selbsttest nicht"

echo ""
printf '✅ [sandbox-test] %d Pass, %d Fail\n' "$PASS" "$FAIL"
[[ "$FAIL" -eq 0 ]]

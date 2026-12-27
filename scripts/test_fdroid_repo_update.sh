#!/usr/bin/env bash
# Regressionstest: eigenes F-Droid-Repo (deploy-fdroid.yml).
#
# Geprüfte Szenarien:
#   R1 Trigger/Rechte/Concurrency → wöchentlich Mo 04:00 UTC + Dispatch,
#                        Minimalrechte (contents/pull-requests write, checks read),
#                        keine parallelen Repo-Läufe
#   R2 Versionswahl   → neueste Nicht-Prerelease, Dispatch-Override (Verhalten)
#   R3 Archiv         → bestücktes Archiv aus docs/fdroid/archive wird
#                        wiederhergestellt, archive_older=5 + archive_url/name,
#                        beide Indizes werden geprüft und nach docs/fdroid kopiert
#   R4 Standard-only  → nur app-standard-release.apk, Debug-APK-Schutz,
#                        committed foss-Metadata wird vor fdroid update entfernt
#   R5 Signierung/Cleanup → hash-gepinntes fdroidserver, fdroid update -v,
#                        Keystore wird nach dem Build gelöscht
#   R6 Bot-PR         → AUTOMATION_TOKEN-Fallback, REST-PR gegen develop,
#                        Branch-Rollback bei PR-Fehler, .pr_number für Merge-Step
#   R7 Auto-Merge     → pollt Build & Test + Secret Guard, squash-Merge bei
#                        Grün, fail-soft bei roten Checks (Verhalten)
#   R8 Verdrahtung    → pre-push, release-pipeline und Doku nennen den Test
#   R9 Mutationen     → Negativkontrolle grün; M1–M3 rot (archive_older,
#                        Standard-Flack, Pflicht-Check-Name)
#
# Läuft im Pre-Push-Gate und in der CI (release-pipeline.yml, Job
# "Self-Test F-Droid-Metadata (foss)"); lokal:
#   bash scripts/test_fdroid_repo_update.sh  (Exit 0 = grün)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR/.." || exit 1
source "$SCRIPT_DIR/sandbox_lib.sh"
source scripts/lib_workflow_yaml.sh

WORKFLOW="${FDROID_WORKFLOW:-.github/workflows/deploy-fdroid.yml}"
echo "▶ [test_fdroid_repo_update] Szenarien R1–R9 ($WORKFLOW)"

FAILED=0
pass() { echo "  ✅ $1"; }
fail() { echo "  ❌ $1"; FAILED=1; }

if [ ! -f "$WORKFLOW" ]; then
  echo "  ❌  Workflow fehlt: $WORKFLOW"
  exit 1
fi

# ── R1/R3–R7: Strukturvertrag am YAML-Baum (keine Zeilenfenster) ──────────
STRUCT_OUT="$(
wf_python_run - "$WORKFLOW" <<'PY'
import io
import sys
import yaml

path = sys.argv[1]
with io.open(path, encoding="utf-8") as fh:
    d = yaml.safe_load(fh) or {}

fails = []

def ok(label, cond):
    print(("OK " if cond else "FAIL ") + label)
    if not cond:
        fails.append(label)

def code_only(run):
    return "\n".join(
        line for line in str(run or "").splitlines()
        if not line.lstrip().startswith("#")
    )

job = (d.get("jobs") or {}).get("build-repo") or {}
steps = job.get("steps") or []

def step(name_part):
    return next((s for s in steps if name_part in str(s.get("name", ""))), {}) or {}

def run_of(name_part):
    return code_only(step(name_part).get("run", ""))

triggers = d.get("on")
if triggers is None:
    triggers = d.get(True)
triggers = triggers or {}

# R1: Trigger, Rechte, Concurrency
schedule = triggers.get("schedule") or []
crons = [entry.get("cron") for entry in schedule if isinstance(entry, dict)]
ok("R1.1 wöchentlicher Schedule Mo 04:00 UTC", crons == ["0 4 * * 1"])
dispatch = triggers.get("workflow_dispatch") or {}
inputs = (dispatch.get("inputs") or {}) if isinstance(dispatch, dict) else {}
version_input = inputs.get("version") or {}
ok("R1.2 workflow_dispatch version-Input (Default latest)",
   isinstance(dispatch, dict) and "workflow_dispatch" in triggers
   and version_input.get("default") == "latest")
ok("R1.3 Job-Rechte minimal (contents/pull-requests write, checks read)",
   job.get("permissions") == {
       "contents": "write",
       "pull-requests": "write",
       "checks": "read",
   })
concurrency = d.get("concurrency") or {}
ok("R1.4 Concurrency fdroid-repo mit cancel-in-progress",
   concurrency.get("group") == "fdroid-repo"
   and concurrency.get("cancel-in-progress") is True)
ok("R1.5 build-repo Job-Name vorhanden", bool(job))

# R2: Versionswahl-Quellcode
determine = run_of("Determine version")
ok("R2.1 Dispatch-Override gegen latest prüfen",
   "github.event.inputs.version" in determine and '!= "latest"' in determine)
ok("R2.2 neueste Nicht-Prerelease via gh release list",
   "gh release list --limit 1 --exclude-pre-releases" in determine
   and ".tagName" in determine)

# R3: Archiv-Persistenz und beide Repos
restore = run_of("Restore persistent archive")
build = run_of("Build F-Droid repository")
copy = run_of("Copy to docs/fdroid")
ok("R3.1 bestehende Archiv-APKs aus docs/fdroid/archive wiederherstellen",
   'cp -n "../docs/fdroid/archive/"*.apk archive/' in restore)
ok("R3.2 archive_older=5 konfiguriert", "archive_older: 5" in build)
ok("R3.3 archive_url/name/description konfiguriert",
   "archive_url: https://thoser666.github.io/Vivid/fdroid/archive" in build
   and "archive_name: Vivid Archive" in build
   and "archive_description:" in build)
ok("R3.4 repo_url/repo_name konfiguriert",
   "repo_url: https://thoser666.github.io/Vivid/fdroid/repo" in build
   and "repo_name: Vivid" in build)
ok("R3.5 fdroid update -v läuft", "fdroid update -v" in build)
ok("R3.6 beide Indizes werden geprüft",
   'if [ ! -f "repo/index.xml" ]' in build
   and 'if [ ! -f "archive/index.xml" ]' in build)
ok("R3.7 Archiv wird nach docs/fdroid kopiert",
   "cp -r fdroid/archive/. docs/fdroid/archive/" in copy)
ok("R3.8 Haupt-Repo wird frisch nach docs/fdroid kopiert",
   "rm -rf docs/fdroid/repo" in copy
   and "cp -r fdroid/repo docs/fdroid/repo" in copy)

# R4: Standard-only + Metadata-Trennschnitt
download = run_of("Download all release APKs")
ok("R4.1 nur app-standard-release.apk wird geladen",
   '--pattern "app-standard-release.apk"' in download)
ok("R4.2 keine APK-Wildcard", '--pattern "*.apk"' not in download)
ok("R4.3 Debug-APKs werden übersprungen",
   "*debug*" in download and "Skipping debug APK" in download)
ok("R4.4 Tag-Präfix verhindert Dateinamenskonflikt",
   'repo/${TAG}_' in download)
ok("R4.5 committed Metadata wird vor dem Build entfernt",
   "rm -rf metadata" in build)
ok("R4.6 nur com.vivid.yml wird generiert (kein foss im ausgeführten Code)",
   "cat > metadata/com.vivid.yml" in build and "com.vivid.foss" not in build)

# R5: Build-Tooling + Keystore-Cleanup
install_step = step("Install fdroidserver")
install_run = str(install_step.get("run", ""))
ok("R5.1 fdroidserver hash-gepinnt installiert",
   "pip install --require-hashes -r .github/requirements/fdroidserver-requirements.txt" in install_run)
ok("R5.2 Keystore wird aus dem Secret dekodiert",
   'echo "$F_DROID_KEYSTORE" | base64 -d > keystore.p12' in build)
ok("R5.3 Keystore wird nach dem Build gelöscht",
   "rm -f keystore.p12" in build)
ok("R5.4 alle F-Droid-Secrets im Build-Step",
   {"F_DROID_KEYSTORE", "F_DROID_KEY_ALIAS",
    "F_DROID_KEY_PASSWORD", "F_DROID_KEY_DNAME"}.issubset(
       set((step("Build F-Droid repository").get("env") or {}).keys())))

# R6: Bot-PR mit Credential-Fallback und Rollback
commit = run_of("Commit to PR")
commit_env = step("Commit to PR").get("env") or {}
ok("R6.1 Commit-Step nutzt AUTOMATION_TOKEN mit GITHUB_TOKEN-Fallback",
   commit_env.get("GH_TOKEN") == "${{ secrets.AUTOMATION_TOKEN || secrets.GITHUB_TOKEN }}"
   and commit_env.get("HAS_AUTOMATION_TOKEN") == "${{ secrets.AUTOMATION_TOKEN != '' }}")
ok("R6.2 Warnung bei fehlendem AUTOMATION_TOKEN",
   "::warning::AUTOMATION_TOKEN ist nicht gesetzt" in commit)
ok("R6.3 REST-PR gegen base=develop",
   "gh api repos/${{ github.repository }}/pulls" in commit
   and "-f base=develop" in commit)
ok("R6.4 PR-Rollback löscht den Bot-Branch",
   "PR-Create fehlgeschlagen" in commit
   and "gh api -X DELETE" in commit
   and "git/refs/heads/$BRANCH" in commit)
ok("R6.5 PR-Nummer wird für den Merge-Step gespeichert",
   'echo "$PR" > "$GITHUB_WORKSPACE/.pr_number"' in commit)
ok("R6.6 no-op ohne Änderungen beendet sauber",
   "git diff --cached --quiet" in commit and "No changes to commit" in commit)
ok("R6.7 Bot-Branch-Muster chore/fdroid-repo-update-*",
   'BRANCH="chore/fdroid-repo-update-$(date +%Y%m%d%H%M%S)"' in commit)
ok("R6.8 nur docs/fdroid wird für den PR gestaged",
   "git add docs/fdroid/" in commit)

# R7: Auto-Merge-Vertrag
merge_step = step("Auto-merge")
merge = run_of("Auto-merge")
merge_env = merge_step.get("env") or {}
merge_lines = [ln.strip() for ln in merge.splitlines() if ln.strip()]
ok("R7.1 Auto-Merge beginnt mit set -euo pipefail",
   bool(merge_lines) and merge_lines[0] == "set -euo pipefail")
ok("R7.2 Merge nur mit AUTOMATION_TOKEN",
   merge_env.get("HAS_AUTOMATION_TOKEN") == "${{ secrets.AUTOMATION_TOKEN != '' }}"
   and 'if [ "$HAS_AUTOMATION_TOKEN" != "true" ]' in merge)
ok("R7.3 Merge pollt genau Build & Test und Secret Guard",
   '.name == "Build & Test" or .name == "Secret Guard"' in merge)
ok("R7.4 beide Pflicht-Checks müssen success sein",
   'if [ "$SUCC" = "2" ]' in merge)
ok("R7.5 rote Checks brechen mit Fehler ab (PR bleibt offen)",
   "failure|timed_out|cancelled|action_required|startup_failure" in merge
   and 'exit 1' in merge)
ok("R7.6 Timeout nach 30 min (1800 s)",
   '"$SECONDS" -ge 1800' in merge)
ok("R7.7 REST-Squash-Merge mit PR-Titel",
   "gh api -X PUT" in merge
   and "-f merge_method=squash" in merge
   and '-f commit_title="$TITLE (#$PR)"' in merge)

if fails:
    sys.exit(1)
PY
)" || true

if [ -z "$STRUCT_OUT" ]; then
  fail "strukturelle Vertragsprüfung lieferte keine Ausgabe (PyYAML/Python fehlt?)"
else
  while IFS= read -r line; do
    case "$line" in
      OK\ *) pass "${line#OK }" ;;
      FAIL\ *) fail "${line#FAIL }" ;;
    esac
  done <<< "$STRUCT_OUT"
  if printf '%s\n' "$STRUCT_OUT" | grep -q '^FAIL '; then
    FAILED=1
  fi
fi

# ── R2.3/R2.4: Versionswahl als Verhaltenstest ────────────────────────────
DETERMINE_RUN="$(wf_step_run "$WORKFLOW" build-repo 'Determine version')"
if [ "$DETERMINE_RUN" = "-" ] || [ -z "$DETERMINE_RUN" ]; then
  fail "R2.3 run-Snippet 'Determine version' nicht extrahierbar"
else
  sandbox_root VER_SBX
  mkdir -p "$VER_SBX/bin"
  cat > "$VER_SBX/bin/gh" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$GH_ARGS_LOG"
if [ "$1" = "release" ] && [ "$2" = "list" ]; then
  printf '%s\n' "v0.5.51-beta"
  exit 0
fi
exit 1
STUB
  chmod +x "$VER_SBX/bin/gh"
  : > "$VER_SBX/args.log"
  : > "$VER_SBX/out"

  printf '%s\n' "$DETERMINE_RUN" \
    | sed -e 's/\${{ github\.event_name }}/schedule/g' \
          -e 's/\${{ github\.event\.inputs\.version }}/latest/g' > "$VER_SBX/select.sh"
  if GH_ARGS_LOG="$VER_SBX/args.log" GITHUB_OUTPUT="$VER_SBX/out" \
     PATH="$VER_SBX/bin:$PATH" bash "$VER_SBX/select.sh" > "$VER_SBX/log" 2>&1 \
     && grep -qx 'VERSION=v0.5.51-beta' "$VER_SBX/out" \
     && grep -q -- '--exclude-pre-releases' "$VER_SBX/args.log"; then
    pass "R2.3 Schedule wählt neueste Nicht-Prerelease (Verhalten)"
  else
    fail "R2.3 Schedule wählt falsche Version (Log: $(tr '\n' ' ' < "$VER_SBX/log"))"
  fi

  : > "$VER_SBX/args.log"
  : > "$VER_SBX/out"
  printf '%s\n' "$DETERMINE_RUN" \
    | sed -e 's/\${{ github\.event_name }}/workflow_dispatch/g' \
          -e 's/\${{ github\.event\.inputs\.version }}/v9.9.9-beta/g' > "$VER_SBX/select.sh"
  if GH_ARGS_LOG="$VER_SBX/args.log" GITHUB_OUTPUT="$VER_SBX/out" \
     PATH="$VER_SBX/bin:$PATH" bash "$VER_SBX/select.sh" > "$VER_SBX/log" 2>&1 \
     && grep -qx 'VERSION=v9.9.9-beta' "$VER_SBX/out" \
     && [ ! -s "$VER_SBX/args.log" ]; then
    pass "R2.4 Dispatch-Override nutzt die eingegebene Version (Verhalten)"
  else
    fail "R2.4 Dispatch-Override falsch (Log: $(tr '\n' ' ' < "$VER_SBX/log"))"
  fi
  rm -rf "$VER_SBX"
fi

# ── R7.8/R7.9: Auto-Merge als Verhaltenstest ──────────────────────────────
MERGE_RUN="$(wf_step_run "$WORKFLOW" build-repo 'Auto-merge')"
if [ "$MERGE_RUN" = "-" ] || [ -z "$MERGE_RUN" ]; then
  fail "R7.8 run-Snippet 'Auto-merge' nicht extrahierbar"
else
  sandbox_root MRG_SBX
  mkdir -p "$MRG_SBX/repo" "$MRG_SBX/bin"
  git -C "$MRG_SBX/repo" init -q
  git -C "$MRG_SBX/repo" config user.email test@example.invalid
  git -C "$MRG_SBX/repo" config user.name test
  : > "$MRG_SBX/repo/file"
  git -C "$MRG_SBX/repo" add file
  git -C "$MRG_SBX/repo" commit -q -m base
  echo "549" > "$MRG_SBX/repo/.pr_number"

  cat > "$MRG_SBX/bin/gh" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$GH_ARGS_LOG"
case "$*" in
  *"/pulls/549/merge"*)
    echo "MERGE_CALLED" >> "$GH_ARGS_LOG"
    printf '%s\n' '{"merged":true}'
    exit 0 ;;
  *"/pulls/549"*)
    printf '%s\n' "chore: update F-Droid repository"
    exit 0 ;;
  *"/check-runs"*)
    printf '%s\n' "$GH_CHECK_CONCLUSIONS"
    exit 0 ;;
esac
exit 1
STUB
  chmod +x "$MRG_SBX/bin/gh"

  printf '%s\n' "$MERGE_RUN" \
    | sed -e 's/\${{ github\.repository }}/thoser666\/Vivid/g' > "$MRG_SBX/merge.sh"

  : > "$MRG_SBX/args.log"
  if (cd "$MRG_SBX/repo" && \
      GH_ARGS_LOG="$MRG_SBX/args.log" GH_CHECK_CONCLUSIONS="success,success" \
      GITHUB_WORKSPACE="$MRG_SBX/repo" HAS_AUTOMATION_TOKEN=true \
      PATH="$MRG_SBX/bin:$PATH" bash "$MRG_SBX/merge.sh") > "$MRG_SBX/log" 2>&1 \
     && grep -q 'MERGE_CALLED' "$MRG_SBX/args.log" \
     && grep -q -- '-f merge_method=squash' "$MRG_SBX/args.log"; then
    pass "R7.8 grüne Pflicht-Checks führen zum Squash-Merge (Verhalten)"
  else
    fail "R7.8 Auto-Merge bei grünen Checks fehlgeschlagen (Log: $(tr '\n' ' ' < "$MRG_SBX/log"))"
  fi

  : > "$MRG_SBX/args.log"
  set +e
  (cd "$MRG_SBX/repo" && \
      GH_ARGS_LOG="$MRG_SBX/args.log" GH_CHECK_CONCLUSIONS="failure,success" \
      GITHUB_WORKSPACE="$MRG_SBX/repo" HAS_AUTOMATION_TOKEN=true \
      PATH="$MRG_SBX/bin:$PATH" bash "$MRG_SBX/merge.sh") > "$MRG_SBX/log" 2>&1
  MRG_RC=$?
  set -e
  if [ "$MRG_RC" -ne 0 ] && ! grep -q 'MERGE_CALLED' "$MRG_SBX/args.log"; then
    pass "R7.9 roter Pflicht-Check verhindert den Merge (Verhalten)"
  else
    fail "R7.9 Auto-Merge bei rotem Check nicht fail-closed (rc=$MRG_RC)"
  fi
  rm -rf "$MRG_SBX"
fi

# ── R8: Verdrahtung in Pre-Push, CI und Doku ───────────────────────────────
if grep -Fq 'bash scripts/test_fdroid_repo_update.sh' scripts/pre-push.sh; then
  pass "R8.1 Pre-Push ruft den Selbsttest auf"
else
  fail "R8.1 Pre-Push ruft scripts/test_fdroid_repo_update.sh nicht auf"
fi
if wf_step_run .github/workflows/release-pipeline.yml test-fdroid-metadata 'F-Droid repo update' \
   | grep -Fq 'bash scripts/test_fdroid_repo_update.sh'; then
  pass "R8.2 release-pipeline CI ruft den Selbsttest auf"
else
  fail "R8.2 release-pipeline CI ruft scripts/test_fdroid_repo_update.sh nicht auf"
fi
if grep -Fq 'scripts/test_fdroid_repo_update.sh' docs/distribution.md; then
  pass "R8.3 docs/distribution.md dokumentiert den Selbsttest"
else
  fail "R8.3 docs/distribution.md nennt scripts/test_fdroid_repo_update.sh nicht"
fi

# ── R9: Mutationen + Negativkontrolle ─────────────────────────────────────
# Die Mutationen laufen nur einmal (nicht in den rekursiven Aufrufen).
if [ "${FDROID_SKIP_MUTATIONS:-0}" != "1" ]; then
  sandbox_root MUT_SBX
  cp "$WORKFLOW" "$MUT_SBX/original.yml"

  if FDROID_SKIP_MUTATIONS=1 FDROID_WORKFLOW="$MUT_SBX/original.yml" \
     bash "$0" > "$MUT_SBX/base.log" 2>&1; then
    pass "R9.0 Negativkontrolle: unveränderte Kopie bleibt grün"
  else
    fail "R9.0 Negativkontrolle rot — Test ist nicht isoliert lauffähig"
  fi

  mutate() { # $1=alt $2=neu $3=Ausgabedatei
    local old="$1" new="$2" out="$3"
    cp "$WORKFLOW" "$out"
    OLD_TEXT="$old" NEW_TEXT="$new" wf_python_run - "$out" <<'PY'
import io
import os
import sys
path = sys.argv[1]
old = os.environ["OLD_TEXT"]
new = os.environ["NEW_TEXT"]
with io.open(path, encoding="utf-8") as fh:
    text = fh.read()
assert old in text, "Muster nicht gefunden: " + old
with io.open(path, "w", encoding="utf-8", newline="") as fh:
    fh.write(text.replace(old, new, 1))
PY
  }

  for spec in \
    "archive_older: 5|archive_older: 3|M1 archive_older" \
    "--pattern \"app-standard-release.apk\"|--pattern \"app-foss-release.apk\"|M2 Standard-Flavor" \
    ".name == \"Build & Test\" or .name == \"Secret Guard\"|.name == \"Build & Test\" or .name == \"Build & Test\"|M3 Pflicht-Check"
  do
    IFS='|' read -r old new label <<< "$spec"
    mfile="$MUT_SBX/mut-$label.yml"
    mutate "$old" "$new" "$mfile"
    set +e
    FDROID_SKIP_MUTATIONS=1 FDROID_WORKFLOW="$mfile" \
      bash "$0" > "$MUT_SBX/mut.log" 2>&1
    mrc=$?
    set -e
    if [ "$mrc" -ne 0 ]; then
      pass "R9 $label: Mutation wird rot erkannt"
    else
      fail "R9 $label: Mutation blieb grün (Guard wirkungslos)"
    fi
  done
  rm -rf "$MUT_SBX"
fi

echo ""
if [ "$FAILED" -eq 0 ]; then
  echo "✅ Alle Checks grün — F-Droid-Repo-Update-Vertrag ist abgesichert."
  exit 0
fi
echo "❌ Mindestens ein Check fehlgeschlagen — siehe oben."
exit 1

#!/usr/bin/env bash
# Regressionstest: Root-Fix gegen die CI-Suppression auf Bot-PRs.
#
# Hintergrund (Vorfall PRs #140/#142/#143): Workflows, die Bot-Branches per
# GITHUB_TOKEN pushen, erzeugen PRs, auf denen GitHub die pull_request-
# Workflows unterdrückt (Rekursions-Schutz) — die Pflicht-Checks
# "Build & Test" und "Secret Guard" laufen nie und der PR bleibt BLOCKED.
# Fix: Push läuft über ein USER-Credential (Secret AUTOMATION_TOKEN, Fallback
# GITHUB_TOKEN mit ::warning::); der PR-Create läuft per REST (`gh api .../pulls`),
# weil `gh pr create` die GraphQL-Mutation createPullRequest nutzt, an der
# Fine-grained PATs auch mit korrekter Pull-requests-Permission scheitern
# ("Resource not accessible by personal access token", Run 34022706363).
#
# Geprüfte Szenarien:
#   T1 checkout token      → Bot-PR-Workflows checken mit AUTOMATION_TOKEN-
#                            Fallback aus (credentials.OutputStream folgt dem Push)
#   T2 PR-Step GH_TOKEN    → derselbe Fallback-Ausdruck im env des Commit/PR-Steps
#   T3 Loop-Guard          → Commit-Author bleibt github-actions[bot]
#                            (hängt am Author, nicht am Credential)
#   T4 Fallback-Hinweis    → ::warning::-Zeile für fehlendes AUTOMATION_TOKEN
#                            vorhanden (alle 3 Dateien)
#   T5 release-pipeline    → user-scoped Push via git remote set-url +
#                            GH_TOKEN (scoped, kein Checkout-Token-Swap)
#   T6 F-Droid-Kommentar-Duplikat → der alte Inline-Kommentarblock wurde
#                            entfernt (kein doppeltes "Branch Protection verbietet")
#   T7 kein `gh pr create`  → GraphQL-Mutation scheitert an Fine-grained PATs;
#                            alle 3 Dateien nutzen stattdessen REST
#   T8 REST-PR-Create       → `gh api repos/.../pulls` in allen 3 Dateien
#   T9 Orphan-Rollback      → scheitert der PR-Create, wird der Bot-Branch
#                            automatisch gelöscht (Vorfall: 3 Orphan-Branches
#                            aus den 403-Runs 34021546368/34022706363/34023536729)
#                            Datei-Liste zentral: BOT_PR_FILES.
#   T10 Rebase-Härtung      → Changelog-Mirror rebaset auf weitergelaufenes
#                            develop; bei Konflikt Neugenerierung (Vorfall
#                            CONFLICTING-PR #149)
#   T12 PyPI-Drift-Wächter  → automation-pypi-drift.yml erfüllt dieselben
#                            Credential-/REST-/Rollback-/Rebase-Verträge
#                            (vierter Bot-Workflow)
#   T13 Auto-Merge          → alle Bot-Workflows pollen nach dem PR-Create
#                            die Pflicht-Checks und mergen selbst (REST-Squash,
#                            Admin-Override; Muster W12)
#   T14 PARITY-Repoint      → automation-parity-repoint.yml schreibt die
#                            Waisen-Zellen nach einem Squash-Merge selbst um
#                            (Skript + Selbsttest verdrahtet, Trigger nur
#                            push:develop, Repoint-PR ohne neue Log-Zeile)
#
# Läuft im CI (android-ci.yml, Job "Build & Test") und lokal:
# bash scripts/test_bot_pr_credentials.sh  (Exit 0 = grün)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR/.." || exit 1

echo "▶ [test_bot_pr_credentials] Szenarien T1–T13"

FAILED=0
# Zentrale Dateiliste aller Bot-PR-Workflows (T4/T7/T8/T9 + T12-Loops)
BOT_PR_FILES=(
  .github/workflows/automation-changelog.yml
  .github/workflows/deploy-fdroid.yml
  .github/workflows/release-pipeline.yml
  .github/workflows/distribution-stable.yml
  .github/workflows/automation-pypi-drift.yml
  .github/workflows/automation-parity-repoint.yml
)
T12_FILE=.github/workflows/automation-pypi-drift.yml
check() {
  local name="$1" file="$2" pattern="$3"
  if grep -qE "$pattern" "$file" 2>/dev/null; then
    echo "  ✅ $name"
  else
    echo "  ❌ $name — Muster nicht gefunden: $pattern (in $file)"
    FAILED=1
  fi
}

# T1+T2: Fallback-Ausdruck im Checkout (persistierte Push-Credentials) UND
# im env des Commit/PR-Steps (gh pr create + Push-Kontext).
check "T1a changelog: checkout token mit AUTOMATION_TOKEN-Fallback" \
  .github/workflows/automation-changelog.yml \
  'token: \$\{\{ secrets\.AUTOMATION_TOKEN \|\| secrets\.GITHUB_TOKEN \}\}'
check "T1b fdroid: checkout token mit AUTOMATION_TOKEN-Fallback" \
  .github/workflows/deploy-fdroid.yml \
  'token: \$\{\{ secrets\.AUTOMATION_TOKEN \|\| secrets\.GITHUB_TOKEN \}\}'
check "T2a changelog: PR-Step GH_TOKEN mit Fallback" \
  .github/workflows/automation-changelog.yml \
  'GH_TOKEN: \$\{\{ secrets\.AUTOMATION_TOKEN \|\| secrets\.GITHUB_TOKEN \}\}'
check "T2b fdroid: PR-Step GH_TOKEN mit Fallback" \
  .github/workflows/deploy-fdroid.yml \
  'GH_TOKEN: \$\{\{ secrets\.AUTOMATION_TOKEN \|\| secrets\.GITHUB_TOKEN \}\}'
# T2c/T2d: Der changelog-Mirror lebt seit 10.09.2026 AUCH im wöchentlichen
# distribution-stable-Workflow (gleiche Credential-Konvention wie release-pipeline).
check "T2c distribution-stable: PR-Step GH_TOKEN mit Fallback" \
  .github/workflows/distribution-stable.yml \
  'GH_TOKEN: \$\{\{ secrets\.AUTOMATION_TOKEN \|\| secrets\.GITHUB_TOKEN \}\}'
check "T2d release-pipeline: PR-Step GH_TOKEN mit Fallback" \
  .github/workflows/release-pipeline.yml \
  'GH_TOKEN: \$\{\{ secrets\.AUTOMATION_TOKEN \|\| secrets\.GITHUB_TOKEN \}\}'

# T3: Loop-Guard bleibt am Commit-Author hängen (nicht am Credential).
check "T3a changelog: Author bleibt github-actions[bot]" \
  .github/workflows/automation-changelog.yml \
  'user\.name "github-actions\[bot\]"'
check "T3b fdroid: Author bleibt github-actions[bot]" \
  .github/workflows/deploy-fdroid.yml \
  'user\.name "github-actions\[bot\]"'
check "T3c release-pipeline: Author bleibt github-actions[bot]" \
  .github/workflows/release-pipeline.yml \
  'user\.name "github-actions\[bot\]"'
check "T3d distribution-stable: Author bleibt github-actions[bot]" \
  .github/workflows/distribution-stable.yml \
  'user\.name "github-actions\[bot\]"'

# T4: Fallback-Warnhinweis in allen Bot-PR-Dateien (::annotation für die Run-Anzeige).
for f in "${BOT_PR_FILES[@]}"; do
  check "T4 ::warning:: bei fehlendem AUTOMATION_TOKEN ($(basename "$f"))" \
    "$f" '::warning::AUTOMATION_TOKEN ist nicht gesetzt'
done

# T5: release-pipeline + distribution-stable spiegeln den Changelog im
# publish-Job — dort läuft der Push user-scoped (remote set-url mit
# x-access-token:GH_TOKEN).
check "T5 release-pipeline: user-scoped Push (git remote set-url)" \
  .github/workflows/release-pipeline.yml \
  'git remote set-url origin "https://x-access-token:\$\{GH_TOKEN\}@github\.com/'
check "T5 release-pipeline: GH_TOKEN mit AUTOMATION_TOKEN-Fallback" \
  .github/workflows/release-pipeline.yml \
  'GH_TOKEN: \$\{\{ secrets\.AUTOMATION_TOKEN \|\| secrets\.GITHUB_TOKEN \}\}'
check "T5 distribution-stable: user-scoped Push (git remote set-url)" \
  .github/workflows/distribution-stable.yml \
  'git remote set-url origin "https://x-access-token:\$\{GH_TOKEN\}@github\.com/'
check "T5 distribution-stable: GH_TOKEN mit AUTOMATION_TOKEN-Fallback" \
  .github/workflows/distribution-stable.yml \
  'GH_TOKEN: \$\{\{ secrets\.AUTOMATION_TOKEN \|\| secrets\.GITHUB_TOKEN \}\}'

# T6: Duplikat-Kommentarblock im fdroid-Run-Script wurde entfernt
# (Refactoring-Artefakt-Guard).
if [ "$(grep -c "Branch Protection verbietet direkte Bot-Pushes auf develop" .github/workflows/deploy-fdroid.yml)" -le 1 ]; then
  echo "  ✅ T6 fdroid: kein duplizierter Branch-Protection-Kommentarblock"
else
  echo "  ❌ T6 fdroid: Branch-Protection-Kommentarblock doppelt"
  FAILED=1
fi

# T7+T8: PR-Create per REST statt `gh pr create` — die GraphQL-Mutation
# createPullRequest ist mit Fine-grained PATs nicht nutzbar, auch mit
# korrekter Pull-requests-Permission (Run 34022706363).
for f in "${BOT_PR_FILES[@]}"; do
  # Nur echte Kommando-Zeilen zählen (Zeilenanfang) — nicht Erwähnungen in
  # Kommentaren ("REST statt gh pr create …").
  if ! grep -qE '^[[:space:]]*gh pr create' "$f"; then
    echo "  ✅ T7 kein gh pr create ($(basename "$f"))"
  else
    echo "    ❌ T7 gh pr create noch vorhanden ($(basename "$f")) — GraphQL-Mutation scheitert an Fine-grained PATs"
    FAILED=1
  fi
  check "T8 REST-PR-Create ($(basename "$f"))" \
    "$f" 'gh api repos/\$\{\{ github\.repository \}\}/pulls -f title='
done

# T9: Orphan-Rollback — scheitert der PR-Create, muß der Bot-Branch gelöscht
# werden (Vorfall: die 403-Runs hinterließen jeweils Orphan-Branches, die
# manuell per API geräumt werden mußten). Guard: if !-Wrap um den REST-Call,
# DELETE-Ref-Call, ::error::-Ankündigung, exit 1 danach.
for f in "${BOT_PR_FILES[@]}"; do
  check "T9.1 PR-Create in if !-Rollback-Wrap ($(basename "$f"))" \
    "$f" 'if ! gh api repos/\$\{\{ github\.repository \}\}/pulls -f title='
  check "T9.2 Branch-DELETE im Rollback ($(basename "$f"))" \
    "$f" 'git/refs/heads/\$BRANCH'
  check "T9.3 Rollback-::error::($(basename "$f"))" \
    "$f" '::error::PR-Create fehlgeschlagen — Rollback'
  check "T9.4 exit 1 nach Rollback ($(basename "$f"))" \
    "$f" 'kein Orphan)'
done

# T10: Rebase-Härtung der Changelog-Mirror-Workflows — während des Runs
# gemergte develop-Commits lassen den Bot-PR sonst als CONFLICTING zurück
# (Vorfall #149). Guard: fetch nach dem Commit, Ancestor-Check HEAD~1 vs.
# origin/develop, Rebase mit Konflikt-Fallback (Neugenerierung).
# Bewusst NICHT für den PyPI-Drift-Wächter (T12): Der Merge von develop
# übernimmt die beiden geänderten Hash-Zeilen konfliktfrei in den Bot-PR,
# ein Rebase ist dort nicht nötig.
for f in .github/workflows/automation-changelog.yml \
         .github/workflows/release-pipeline.yml \
         .github/workflows/distribution-stable.yml; do
  check "T10.1 Rebase-Ancestor-Check ($(basename "$f"))" \
    "$f" 'merge-base --is-ancestor "HEAD~1" origin/develop'
  check "T10.2 Rebase-Aufruf ($(basename "$f"))" \
    "$f" 'git rebase origin/develop'
  check "T10.3 Konflikt-Fallback: abort + Neugenerierung ($(basename "$f"))" \
    "$f" 'git rebase --abort'
  check "T10.4 ::notice:: bei weitergelaufenem develop ($(basename "$f"))" \
    "$f" '::notice::develop ist während des Runs weitergelaufen'
done

# T12: PyPI-Drift-Wächter (automation-pypi-drift.yml) — vierter Bot-Workflow
# mit denselben Verträgen. Abweichungen vom Haus-Muster sind bewusst
# dokumentiert: Checkout MIT Token-Fallback (wie T1, aber ohne fetch-depth-0
# keine Replay-Risiken — der Generator braucht Netz, nicht Historie),
# workflow_dispatch OHNE dry_run-Input-Zwang (Drift-Erkennung ist von selbst
# read-only; der Push-Teil greift nur bei echtem Drift).
check "T12.1 PyPI-Drift: checkout token mit AUTOMATION_TOKEN-Fallback" \
  "$T12_FILE" \
  'token: \$\{\{ secrets\.AUTOMATION_TOKEN \|\| secrets\.GITHUB_TOKEN \}\}'
check "T12.2 PyPI-Drift: Push-Step GH_TOKEN mit Fallback" \
  "$T12_FILE" \
  'GH_TOKEN: \$\{\{ secrets\.AUTOMATION_TOKEN \|\| secrets\.GITHUB_TOKEN \}\}'
check "T12.3 PyPI-Drift: Author bleibt github-actions[bot]" \
  "$T12_FILE" \
  'user\.name "github-actions\[bot\]"'
check "T12.4 PyPI-Drift: ::warning:: bei fehlendem AUTOMATION_TOKEN" \
  "$T12_FILE" '::warning::AUTOMATION_TOKEN ist nicht gesetzt'
check "T12.5 PyPI-Drift: Drift-Erkennung per --check (read-only)" \
  "$T12_FILE" 'gen_fdroid_requirements\.py --check'
check "T12.6 PyPI-Drift: Post-Verifikation per pip-pinning-Selbsttest" \
  "$T12_FILE" 'scripts/test_pip_pinning\.sh'

# T13: Auto-Merge der Bot-PRs (Muster aus dem PyPI-Drift-Wächter, W12) — in
# allen vier Bot-Workflows. Nach dem REST-PR-Create pollen sie die Pflicht-
# Checks (Build & Test, Secret Guard) und mergen bei Grün per REST-Squash mit
# Admin-Override; fail-soft (roter Check oder Timeout → PR bleibt offen).
# Voraussetzungen: checks:read-Permission (GITHUB_TOKEN-Pfad), PR-Number-
# Capture aus der Response (erhält den T9.1-Rollback-Wrap).
for f in "${BOT_PR_FILES[@]}"; do
  check "T13.1 Auto-Merge: checks:read-Permission ($(basename "$f"))" \
    "$f" 'checks: read'
  check "T13.2 Auto-Merge: Pflicht-Checks-Polling ($(basename "$f"))" \
    "$f" '"Build & Test" or \.name == "Secret Guard"'
  check "T13.3 Auto-Merge: REST-Squash-Merge ($(basename "$f"))" \
    "$f" 'pulls/\$PR/merge'
done

# T14: PARITY-Repoint — schreibt die Waisen-Zellen nach einem Squash-Merge
# selbst um. Vertrag: nur `push: develop` (kein PR-Trigger, sonst läuft die
# Automatik auf jedem fremden Branch), Skript + Selbsttest verdrahtet, und der
# Repoint-PR fügt KEINE Log-Zeile hinzu (sonst entstünde eine Kette).
REPOINT_FILE=.github/workflows/automation-parity-repoint.yml
check "T14.1 Repoint: Skript im Run-Step" "$REPOINT_FILE" 'bash scripts/repoint_parity_log\.sh'
check "T14.2 Repoint: Mapping-Report für den PR-Text" "$REPOINT_FILE" 'repoint_parity_log\.sh --report='
check "T14.3 Repoint: Trigger nur push:develop" "$REPOINT_FILE" 'branches: \[develop\]'
if ! grep -qE '^  pull_request' "$REPOINT_FILE"; then
  echo "  ✅ T14.4 Repoint: kein pull_request-Trigger"
else
  echo "    ❌ T14.4 Repoint: pull_request-Trigger vorhanden — würde auf fremden Branches laufen"
  FAILED=1
fi
check "T14.5 Repoint-Selbsttest im CI (android-ci.yml)" \
  .github/workflows/android-ci.yml 'bash scripts/test_repoint_parity_log\.sh'
check "T14.6 Repoint-Selbsttest im Pre-Push-Gate" \
  scripts/pre-push.sh 'bash scripts/test_repoint_parity_log\.sh'
# T14.9: Der PR-Step liest den Mapping-Report. Env gilt je Step — fehlt
# REPORT dort, bricht der Step mit `set -u` ab (Run 49088182004:
# „REPORT: unbound variable"). Also muss die Zeile in beiden Steps stehen.
report_env="$(grep -c 'REPORT: \${{ runner\.temp }}/parity-repoint-report\.txt' "$REPOINT_FILE")"
if [[ "$report_env" -ge 2 ]]; then
  echo "  ✅ T14.9 Repoint: REPORT-Env in beiden Steps ($report_env)"
else
  echo "    ❌ T14.9 Repoint: REPORT-Env nur $report_env× — der PR-Step bricht mit set -u ab"
  FAILED=1
fi

for f in scripts/repoint_parity_log.sh scripts/test_repoint_parity_log.sh; do
  if [[ -f "$f" ]]; then
    echo "  ✅ T14.7 Datei vorhanden ($f)"
  else
    echo "    ❌ T14.7 Datei fehlt ($f)"
    FAILED=1
  fi
done

# T14.8: Der Repoint-PR schreibt nur hash-Zellen — keine neue Log-Zeile im
# Workflow (eine `| 2026-`-Zeile würde eine Kette auslösen).
if ! grep -qE '^\| 20[0-9]{2}-' "$REPOINT_FILE"; then
  echo "  ✅ T14.8 Repoint: keine neue Log-Zeile im Workflow (keine Kette)"
else
  echo "    ❌ T14.8 Repoint: Workflow schreibt eine Log-Zeile — Kettengefahr"
  FAILED=1
fi

echo ""
if [ "$FAILED" -eq 0 ]; then
  echo "✅ Alle Checks grün — Bot-PRs entstehen per User-Credential (AUTOMATION_TOKEN, Fallback GITHUB_TOKEN)."
  exit 0
fi
echo "❌ Mindestens ein Check fehlgeschlagen — siehe oben."
exit 1

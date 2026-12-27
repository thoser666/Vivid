#!/usr/bin/env bash
# Testet das Pre-Push-Gate (scripts/pre-push.sh) im --dry-run-Modus:
# alle drei CI-Checks müssen aufgelistet werden, ohne sie auszuführen.
# (Der Dry-Run startet kein Gradle — der Test ist schnell und offline.)
set -euo pipefail

cd "$(dirname "$0")/.."

# Gate-Ausgabe sichtbar halten: Ohne diese Sicherung stirbt der Selbsttest
# bei Gate-Exit != 0 STUMM (set -e killt vor der ersten fail()-Meldung; die
# Gate-stdout verschluckt die Command-Substitution, nur stderr waere sichtbar
# gewesen) - CI-Fall 35305701470: keine Diagnose moeglich.
gate_log="$(mktemp)"
if ! out="$(bash scripts/pre-push.sh --dry-run 2>"$gate_log")"; then
  echo "❌ FAIL: Gate-Dry-Run scheiterte (Exit $?) — Gate-stdout/stderr:"
  echo "--- stdout ---"
  printf '%s
' "$out"
  echo "--- stderr ---"
  cat "$gate_log"
  rm -f "$gate_log"
  exit 1
fi
rm -f "$gate_log"


fail() {
  echo "❌ FAIL: $1"
  exit 1
}

grep -q "testDebugUnitTest" <<< "$out" || fail "testDebugUnitTest fehlt im Dry-Run"
grep -q "lintDebug" <<< "$out" || fail "lintDebug fehlt im Dry-Run"
grep -q "check_sentry_optout_mapping.sh" <<< "$out" || fail "check_sentry_optout_mapping.sh fehlt im Dry-Run"
grep -q "check_sentry_privacy.sh" <<< "$out" || fail "check_sentry_privacy.sh fehlt im Dry-Run"
grep -q "test_sentry_privacy.sh" <<< "$out" || fail "test_sentry_privacy.sh fehlt im Dry-Run"
grep -q "test_stage_suffix_guard.sh" <<< "$out" || fail "test_stage_suffix_guard.sh fehlt im Dry-Run"
grep -q "test_release_safety.sh" <<< "$out" || fail "test_release_safety.sh fehlt im Dry-Run"
grep -q "test_roadmap_reservation.sh" <<< "$out" || fail "test_roadmap_reservation.sh fehlt im Dry-Run"
grep -q "guard_secrets.sh" <<< "$out" || fail "guard_secrets.sh fehlt im Dry-Run"
grep -q "check_i18n.sh" <<< "$out" || fail "check_i18n.sh fehlt im Dry-Run"
grep -q "test_check_i18n.sh" <<< "$out" || fail "test_check_i18n.sh fehlt im Dry-Run"
grep -q "check_markdown_anchors.sh" <<< "$out" || fail "check_markdown_anchors.sh fehlt im Dry-Run"
grep -q "test_github_anchors.sh" <<< "$out" || fail "test_github_anchors.sh fehlt im Dry-Run"
grep -q "check_parity_log.sh" <<< "$out" || fail "check_parity_log.sh fehlt im Dry-Run"
grep -q -- "--check-exists" <<< "$out" || fail "--check-exists fehlt im Dry-Run (PARITY-Log-Guard muss die Existenzprüfung aktivieren)"
grep -q "test_parity_log.sh" <<< "$out" || fail "test_parity_log.sh fehlt im Dry-Run"
grep -q "check_generated_dashboard_staged.sh" <<< "$out" || fail "check_generated_dashboard_staged.sh fehlt im Dry-Run (Dashboard-Guard)"
grep -q "test_generated_dashboard_staged.sh" <<< "$out" || fail "test_generated_dashboard_staged.sh fehlt im Dry-Run (Dashboard-Guard-Selbsttest)"
grep -q "check_freebuff_untracked.sh" <<< "$out" || fail "check_freebuff_untracked.sh fehlt im Dry-Run (Freebuff-Sandbox-Guard)"
grep -q "test_freebuff_untracked.sh" <<< "$out" || fail "test_freebuff_untracked.sh fehlt im Dry-Run (Freebuff-Sandbox-Guard-Selbsttest)"
grep -q "check_conflict_markers.sh" <<< "$out" || fail "check_conflict_markers.sh fehlt im Dry-Run (Konfliktmarker-Guard)"
grep -q "test_conflict_markers.sh" <<< "$out" || fail "test_conflict_markers.sh fehlt im Dry-Run (Konfliktmarker-Guard-Selbsttest)"
grep -q "test_sandbox_isolation.sh" <<< "$out" || fail "test_sandbox_isolation.sh fehlt im Dry-Run (Sandbox-Isolation)"
grep -q "test_issue_320_proguard.sh" <<< "$out" || fail "test_issue_320_proguard.sh fehlt im Dry-Run (R8-Keep-Rules #320 ungeprüft)"
grep -q "test_compose_mapping_canonical.rb" <<< "$out" || fail "test_compose_mapping_canonical.rb fehlt im Dry-Run (Compose-Anhang-Gegenprobe ungeprüft)"
grep -q "Alle Checks grün" <<< "$out" || fail "Abschlussmeldung fehlt im Dry-Run"

# Der Release-Build ist optional: ohne PRE_PUSH_RELEASE darf er NICHT auftauchen,
# mit PRE_PUSH_RELEASE=1 müssen BEIDE Kanäle (APK + AAB) aufgelistet sein.
if grep -q "assembleRelease" <<< "$out"; then
  fail "assembleRelease erscheint ohne PRE_PUSH_RELEASE=1 im Dry-Run"
fi
if grep -q "bundlePlayRelease" <<< "$out"; then
  fail "bundleStandardPlayRelease erscheint ohne PRE_PUSH_RELEASE=1 im Dry-Run"
fi
gate_log2="$(mktemp)"
if ! out_release="$(PRE_PUSH_RELEASE=1 bash scripts/pre-push.sh --dry-run 2>"$gate_log2")"; then
  echo "❌ FAIL: Gate-Dry-Run (PRE_PUSH_RELEASE=1) scheiterte — Gate-stdout/stderr:"
  echo "--- stdout ---"
  printf '%s
' "$out_release"
  echo "--- stderr ---"
  cat "$gate_log2"
  rm -f "$gate_log2"
  exit 1
fi
rm -f "$gate_log2"

grep -q "assembleRelease" <<< "$out_release" || fail "assembleRelease fehlt im Dry-Run mit PRE_PUSH_RELEASE=1"
grep -q "bundleStandardPlayRelease" <<< "$out_release" || fail "bundleStandardPlayRelease fehlt im Dry-Run mit PRE_PUSH_RELEASE=1"

# --quick: alle Offline-Guards, aber kein Gradle (auch nicht mit PRE_PUSH_RELEASE=1)
# und keine Emulator-Selbsttests. Dieselbe Erwartung gilt fuer --dry-run, damit
# der Test ohne Gradle-/Emulator-Laeufe auskommt.
quick_log="$(mktemp)"
if ! out_quick="$(PRE_PUSH_RELEASE=1 bash scripts/pre-push.sh --quick --dry-run 2>"$quick_log")"; then
  echo "❌ FAIL: Gate-Dry-Run (--quick) scheiterte — Gate-stdout/stderr:"
  echo "--- stdout ---"
  printf '%s\n' "$out_quick"
  echo "--- stderr ---"
  cat "$quick_log"
  rm -f "$quick_log"
  exit 1
fi
rm -f "$quick_log"

for forbidden in \
  "[dry-run] ./gradlew" \
  "[dry-run] ruby scripts/test_version_fallback.rb" \
  "[dry-run] ruby scripts/test_compose_mapping_canonical.rb" \
  "[dry-run] bash scripts/test_emulator_gate_retry.sh" \
  "[dry-run] bash scripts/test_emulator_matrix.sh"; do
  if grep -qF -- "$forbidden" <<< "$out_quick"; then
    fail "--quick darf '$forbidden' nicht ausführen"
  fi
done
grep -qF -- "[dry-run] bash scripts/check_parity_log.sh --check-exists" <<< "$out_quick" || fail "check_parity_log.sh fehlt im --quick-Dry-Run"
grep -qF -- "[snyk-policy-guard] Policy, Expiry und Workflow-Verdrahtung sind konsistent" <<< "$out_quick" || fail "check_snyk_policy.sh fehlt im --quick-Dry-Run"
grep -qF -- "--quick: braucht Gradle, übersprungen" <<< "$out_quick" || fail "Gradle-Skip-Hinweis fehlt im --quick-Dry-Run"
grep -qF -- "--quick: übersprungen" <<< "$out_quick" || fail "Gradle-Schritte-Skip-Hinweis fehlt im --quick-Dry-Run"
grep -qF -- "--quick: Emulator-Checks übersprungen" <<< "$out_quick" || fail "Emulator-Skip-Hinweis fehlt im --quick-Dry-Run"
grep -q "Alle Checks grün" <<< "$out_quick" || fail "Abschlussmeldung fehlt im --quick-Dry-Run"

[[ -f scripts/install-git-hooks.sh ]] || fail "scripts/install-git-hooks.sh fehlt"

echo "✅ Pre-Push-Gate: Dry-Run listet alle Checks (Release-Build nur optional), --quick ohne Gradle/Emulator, Installer vorhanden."

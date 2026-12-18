#!/usr/bin/env bash
set -euo pipefail  # FRUEH: jede Guard-Sektion muss fail-closed sein (Gateway: Zeile 67 war zu spaet)
# Pre-Push-Gate (Vivid): führt die gleichen Checks wie die CI lokal aus, bevor
# ein Push losgeschickt wird. Verhindert rote CI-Läufe — z. B. der Fall, dass
# ein Modul nur compiliert, aber nie getestet wurde (CI fand den verpassten
# :feature-settings-Test).
#
# Aufruf:
#   bash scripts/pre-push.sh                    # manuell (Tests + Lint + Mapping + Guard)
#   bash scripts/pre-push.sh --dry-run          # zeigt nur die Checks an (Tests/Übersicht)
#   bash scripts/pre-push.sh --quick            # alle Offline-Guards, ohne Gradle und Emulator
#   PRE_PUSH_SKIP_LINT=1 bash scripts/pre-push.sh  # Lint überspringen (nur Tests + Guard)
#   PRE_PUSH_RELEASE=1 bash scripts/pre-push.sh    # zusätzlich Release-Build (R8/ProGuard)
#
# Der Mapping-Check (check_sentry_optout_mapping.sh) läuft automatisch, wenn ein
# frisches Release-Mapping vorliegt (nach PRE_PUSH_RELEASE=1 garantiert) und
# weist nach, dass die Sentry-Opt-out-Logik im R8-Release-Build enthalten ist.
# Semantik: Ohne Release-Build weich — fehlende Kanäle meldet der Check selbst
# als „nicht gebaut“ (übersprungen), nur echte Nachweis-Fehlschläge sind rot.
# Nach PRE_PUSH_RELEASE=1 streng (--strict): beide Mappings müssen existieren.
#
# Die Release-Builds (assembleRelease + bundlePlayRelease) sind OPTIONAL: sie
# laufen R8/ProGuard + Resource-Shrinking und fangen so Signatur-/ProGuard-
# Probleme lokal, bevor sie die CI erreichen. Signierung fällt ohne die
# Play-Checkliste offline prüfen (keine Credentials oder Netzwerkanfragen)
# Fail-closed-Canary: das Gate selbst muss bei Guard-Fehlern abbrechen
# (Regression gegen das fruehere fail-open-Loch vor set -e).
#
# --quick ueberspringt alles, was Gradle oder Emulator braucht (Unit-Tests,
# Lint, Release-Builds, die beiden Gradle-Probe-Guards und die
# Emulator-Selbsttests). Alle Offline-Guards und -Selbsttests laufen weiter.
# Der Modus ist fuer schnelle Zwischenpruefungen gedacht; vor einem echten
# Push bleibt der volle Lauf der Hausstandard.
DRY_RUN=0
QUICK=0
for arg in "$@"; do
  case "$arg" in
    --dry-run) DRY_RUN=1 ;;
    --quick) QUICK=1 ;;
  esac
done
echo "▶ [pre-push] Fail-Closed-Selbsttest (scripts/test_pre_push_fail_closed.sh)"
bash scripts/test_pre_push_fail_closed.sh

# Dashboard-Guard: die generierte .freebuff/vivid-status.html bleibt untracked
# (.gitignore). Ein `git add -f` holt sie zurück in jeden Branch und erzeugt
# beim Merge Konflikte (#473) — der Guard steht deshalb ganz am Anfang und
# blockt in Sekunden, nicht erst nach dem Netzwerk-/Gradle-Block.
echo "▶ [pre-push] Dashboard-Guard (scripts/check_generated_dashboard_staged.sh)"
bash scripts/check_generated_dashboard_staged.sh
echo "▶ [pre-push] Dashboard-Guard-Selbsttest (scripts/test_generated_dashboard_staged.sh)"
bash scripts/test_generated_dashboard_staged.sh

# Freebuff-Sandbox-Guard: prüft den GESAMTEN getrackten Baum, nicht nur den
# Index des laufenden Push-Vorgangs — eine in einem anderen Branch/PR bereits
# committete .freebuff-Datei (bei #473 war das Dashboard eine der vier
# Konfliktdateien) fällt erst hier auf.
echo "▶ [pre-push] Freebuff-Sandbox-Guard (scripts/check_freebuff_untracked.sh)"
bash scripts/check_freebuff_untracked.sh
echo "▶ [pre-push] Freebuff-Sandbox-Guard-Selbsttest (scripts/test_freebuff_untracked.sh)"
bash scripts/test_freebuff_untracked.sh

# Konfliktmarker-Guard (offline, Sekunden): prüft den Index auf <<<<<<</>>>>>>>/
# |||||||-Marken. In Kotlin fällt ein steckengebliebener Merge im Build auf, in
# Markdown/YAML nicht — dort wandert er grün in den Branch (#473: PARITY.md).
echo "▶ [pre-push] Konfliktmarker-Guard (scripts/check_conflict_markers.sh)"
bash scripts/check_conflict_markers.sh
echo "▶ [pre-push] Konfliktmarker-Guard-Selbsttest (scripts/test_conflict_markers.sh)"
bash scripts/test_conflict_markers.sh

# Sandbox-Isolation (offline): kein Selbsttest darf bei kaputtem `mktemp` im
# aufrufenden Repo arbeiten. Am 12.12.2026 schrieben zwei Sandbox-Proben ihre
# Testidentitaet und `core.bare` in .git/config und dazu `base`-Commits in den
# Worktree — `set -e` ist in `if`-Bedingungen aus, das leere mktemp-Ergebnis
# lief als `git -C ""` weiter.
echo "▶ [pre-push] Sandbox-Isolation (scripts/test_sandbox_isolation.sh)"
bash scripts/test_sandbox_isolation.sh

echo "▶ [pre-push] Play-Checklisten-Selbsttest (scripts/test_play_checklist.sh)"
bash scripts/test_play_checklist.sh

echo "▶ [pre-push] Snyk-Workflow-Selbsttest (scripts/test_snyk_workflow.sh)"
bash scripts/test_snyk_workflow.sh
echo "▶ [pre-push] Snyk-Policy-Guard-Selbsttest (scripts/test_snyk_policy.sh)"
bash scripts/test_snyk_policy.sh
echo "▶ [pre-push] Snyk-Policy-Guard (scripts/check_snyk_policy.sh)"
bash scripts/check_snyk_policy.sh
echo "▶ [pre-push] Suppressions-Register-Guard (scripts/check_suppressions_register.sh)"
bash scripts/check_suppressions_register.sh
echo "▶ [pre-push] Suppressions-Register-Workflow-Selbsttest (scripts/test_suppressions_register_workflow.sh)"
bash scripts/test_suppressions_register_workflow.sh
echo "▶ [pre-push] Nightly-Instrumented-Workflow-Selbsttest (scripts/test_nightly_instrumented_workflow.sh)"
bash scripts/test_nightly_instrumented_workflow.sh
echo "▶ [pre-push] Changelog-Automation-Workflow-Selbsttest (scripts/test_changelog_automation_workflow.sh)"
bash scripts/test_changelog_automation_workflow.sh

# R8-Keep-Rules für Gson/OBS (#320 / VIVID-3V): ohne die Keep-Rules entfernt R8
# die Security-Datenklassen und das Request-Interface, und Gson scheitert erst
# zur Laufzeit mit „Abstract classes can't be instantiated!“ (handleHello). Der
# Guard ist offline und steht bewusst VOR dem Gradle-Block: ein verlorenes
# -keep soll den Push sofort blocken, nicht erst nach dem Testlauf.
echo "▶ [pre-push] ProGuard-Keep-Rules Gson/OBS (#320, scripts/test_issue_320_proguard.sh)"
bash scripts/test_issue_320_proguard.sh

echo "▶ [pre-push] Dependabot-Auto-Merge-Selbsttest (scripts/test_dependabot_auto_merge.sh)"
bash scripts/test_dependabot_auto_merge.sh

echo "▶ [pre-push] Dependency-Security-Selbsttest (scripts/test_dependency_security_constraints.sh)"
bash scripts/test_dependency_security_constraints.sh

echo "▶ [pre-push] Workflow-Security-Selbsttest (scripts/test_workflow_security.sh)"
bash scripts/test_workflow_security.sh

echo "▶ [pre-push] Zeilenfenster-Meta-Guard (scripts/test_no_line_windows.sh)"
bash scripts/test_no_line_windows.sh

echo "▶ [pre-push] Issue-Zuweisungs-Hausmuster (scripts/test_issue_assignment_rule.sh)"
bash scripts/test_issue_assignment_rule.sh

echo "▶ [pre-push] Bot-PR-Credential-Selbsttest (scripts/test_bot_pr_credentials.sh)"
bash scripts/test_bot_pr_credentials.sh
echo "▶ [pre-push] PyPI-Drift-Workflow-Selbsttest (scripts/test_pypi_drift_workflow.sh)"
bash scripts/test_pypi_drift_workflow.sh

echo "▶ [pre-push] Kotlin-2.5-Upstream-Wächter-Selbsttest (scripts/test_kotlin25_upstream.sh)"
bash scripts/test_kotlin25_upstream.sh
echo "▶ [pre-push] Play-Guard-Selbsttest (scripts/test_play_guard.sh)"
bash scripts/test_play_guard.sh
echo "▶ [pre-push] Sentry-Stats-Guard-Selbsttest (scripts/test_sentry_stats.sh)"
bash scripts/test_sentry_stats.sh
echo "▶ [pre-push] Release-Health-Gate-Selbsttest (scripts/test_release_health.sh)"
bash scripts/test_release_health.sh
echo "▶ [pre-push] Release-Health-Workflow-Selbsttest (scripts/test_release_health_workflow.sh)"
bash scripts/test_release_health_workflow.sh
echo "▶ [pre-push] Sentry-Health-Guard-Selbsttest (scripts/test_sentry_health.sh)"
bash scripts/test_sentry_health.sh
echo "▶ [pre-push] Sentry-Ops-Workflow-Selbsttest (scripts/test_sentry_ops_workflow.sh)"
bash scripts/test_sentry_ops_workflow.sh
echo "▶ [pre-push] Sentry-Triage-Workflow-Selbsttest (scripts/test_sentry_triage_workflow.sh)"
bash scripts/test_sentry_triage_workflow.sh
echo "▶ [pre-push] Sentry-Resolve-Guard-Selbsttest (scripts/test_sentry_resolve.sh)"
bash scripts/test_sentry_resolve.sh
echo "▶ [pre-push] Sentry-Issues-Guard-Selbsttest (scripts/test_sentry_issues.sh)"
bash scripts/test_sentry_issues.sh
echo "▶ [pre-push] Sentry-Mapping-Upload-Selbsttest (scripts/test_sentry_mapping_upload.sh)"
bash scripts/test_sentry_mapping_upload.sh
echo "▶ [pre-push] Sentry-Mapping-Upload-Guard (scripts/check_sentry_mapping_upload.sh)"
bash scripts/check_sentry_mapping_upload.sh
echo "▶ [pre-push] Sentry-Mapping-Release-Selbsttest (scripts/test_sentry_mapping_release.sh)"
bash scripts/test_sentry_mapping_release.sh
echo "▶ [pre-push] Sentry-Mapping-Release-Workflow-Selbsttest (scripts/test_sentry_mapping_release_workflow.sh)"
bash scripts/test_sentry_mapping_release_workflow.sh

echo "▶ [pre-push] Stable-Distribution-Kadenz-Selbsttest (scripts/test_distribution_stable.sh)"
bash scripts/test_distribution_stable.sh

echo "▶ [pre-push] F-Droid-/Izzy-Submissions-Metadata-Selbsttest (scripts/test_fdroid_metadata.sh)"
bash scripts/test_fdroid_metadata.sh
echo "▶ [pre-push] F-Droid-Builds-Block-Updater-Selbsttest (scripts/test_fdroid_metadata_update.rb)"
ruby scripts/test_fdroid_metadata_update.rb
echo "▶ [pre-push] F-Droid-Repo-Update-Selbsttest (scripts/test_fdroid_repo_update.sh)"
bash scripts/test_fdroid_repo_update.sh

echo "▶ [pre-push] SHA-256-Prüfsummen-Selbsttest (scripts/test_sha256sums.sh)"
bash scripts/test_sha256sums.sh

echo "▶ [pre-push] pip-Pinning-Selbsttest (scripts/test_pip_pinning.sh)"
bash scripts/test_pip_pinning.sh

# Drift-Semantik-Selbsttest (offline): beweist die zweistufige Semantik —
# Live-PyPI-Drift ist advisory im Push-Kontext (Same-Day-Drift darf den
# Push-CI nicht rot machen, Vorfall 30.09.2026), fail-closed nur mit
# PIP_DRIFT_STRICT=1 (Bot-Nach-Verifikation), Integrität immer strikt.
echo "▶ [pre-push] Pip-Drift-Semantik-Selbsttest (scripts/test_pip_drift_semantics.sh)"
bash scripts/test_pip_drift_semantics.sh

# Contributors-Guard (offline): CONTRIBUTORS.md (Danksagungen Dritter) muss
# den Tabellen-Vertrag halten (eine Tabelle, #Referenz, Status offen/umgesetzt).
echo "▶ [pre-push] Contributors-Guard (scripts/check_contributors.sh)"
bash scripts/check_contributors.sh
echo "▶ [pre-push] Contributors-Guard-Selbsttest (scripts/test_contributors.sh)"
bash scripts/test_contributors.sh

# Contributors-Reminder-Selbsttest (offline): beweist die Verträge des Auto-
# Issue-Workflows (State-Fenster/Marker, Fork-Erkennung inkl. gelöschter
# Forks, keine Bot-PR-Mechanik, Workflow-Permissions).
echo "▶ [pre-push] Contributors-Reminder-Selbsttest (scripts/test_contributors_reminder.sh)"
bash scripts/test_contributors_reminder.sh

if [[ "$QUICK" == "1" ]]; then
  echo "⏭️  [pre-push] Version-Code-Fallback-Selbsttest — --quick: braucht Gradle, übersprungen"
else
  echo "▶ [pre-push] Version-Code-Fallback-Selbsttest (scripts/test_version_fallback.rb)"
  ruby scripts/test_version_fallback.rb
fi

# KEYSTORE_*/UPLOAD_*-Secrets auf den Debug-Keystore zurück (gleiches Verhalten
# wie in der CI ohne Secrets).
#
# Als Git-Hook installieren:  bash scripts/install-git-hooks.sh
# Einen einzelnen Push umgehen: git push --no-verify
cd "$(dirname "$0")/.."

# JAVA_HOME automatisch setzen, falls nicht konfiguriert oder ungültig
# Bevorzugte Reihenfolge: JDK 25 (neuestes LTS) → 21 → 17 (Minimum)
if [[ -z "${JAVA_HOME:-}" ]] || [[ ! -d "$JAVA_HOME" ]]; then
  for ver in 25 21 17; do
    for dir in "/c/Program Files/Eclipse Adoptium/jdk-${ver}" "/c/Program Files/OpenJDK/jdk-${ver}" "/c/Program Files/Java/jdk-${ver}"; do
      if [[ -d "$dir" ]]; then
        export JAVA_HOME="$dir"
        echo "▶ [pre-push] JAVA_HOME gesetzt: $JAVA_HOME (JDK ${ver})"
        break 2
      fi
    done
  done
fi

run() {
  if [[ "$DRY_RUN" == "1" ]]; then
    echo "   [dry-run] $*"
  else
    "$@"
  fi
}

if [[ "$QUICK" == "1" ]]; then
  echo "⏭️  [pre-push] Gradle-Schritte (Unit-Tests, Lint, Release-Builds) — --quick: übersprungen"
else
  echo "▶ [pre-push] Unit-Tests aller Module (wie CI: ./gradlew testDebugUnitTest)"
  run ./gradlew testDebugUnitTest --console=plain

  if [[ "${PRE_PUSH_SKIP_LINT:-0}" != "1" ]]; then
    echo "▶ [pre-push] Lint (warningsAsErrors, wie CI: ./gradlew lintDebug)"
    run ./gradlew lintDebug --console=plain
    # App-Modul hat Flavor-Task-Namen (lintStandardDebug/lintFossDebug) —
    # root `lintDebug` matcht es NICHT (Lücke bis 2026-09-16: latenter
    # Lint-Fehler im Manifest war unsichtbar). Standard-Flavor genügt.
    run ./gradlew :app:lintStandardDebug --console=plain
  fi

  # Optional: Release-Builds mit R8/ProGuard + Resource-Shrinking — BEIDE Kanäle,
  # damit der anschließende Mapping-Check (release + playRelease) frische Mappings
  # vorfindet: assembleRelease (APK) + bundlePlayRelease (AAB, Upload-Key-Kanal).
  if [[ "${PRE_PUSH_RELEASE:-0}" == "1" ]]; then
    echo "▶ [pre-push] Release-Builds (R8/ProGuard, PRE_PUSH_RELEASE=1: ./gradlew assembleRelease bundleStandardPlayRelease)"
    run ./gradlew assembleRelease bundleStandardPlayRelease --console=plain
  fi
fi

# Automatischer Mapping-Check: weist nach, dass die Sentry-Opt-out-Logik in
# BEIDEN Release-Kanälen (release=APK + playRelease=AAB, R8) überlebt — Lambda
# muss in io.sentry.SentryClient inlined sein. Nach PRE_PUSH_RELEASE=1 sind die
# Mappings garantiert frisch (Pflicht). Ohne Release-Build läuft der Check
# automatisch, wenn frische Mappings vorliegen (z. B. vom letzten Release-Build);
# sonst Hinweis statt Fehlschlag, da der Release-Build bewusst optional ist.
# Fastfile-Suffix-Guard (Ruby, offline): verhindert, dass release_alpha/
# release_beta mit explizitem version: ohne Stufen-Suffix einen stabilen Tag
# erzeugen (Vorfall v0.5.1 vom 18.08.2026). Reine Funktions-/Strukturprüfung,
# kein fastlane-Lauf nötig.
echo "▶ [pre-push] Fastfile-Suffix-Guard (scripts/test_stage_suffix_guard.sh)"
run bash scripts/test_stage_suffix_guard.sh

# Geteilte Release-Safety (Ruby, offline): versionCode-Ableitung, Track-Monotonie
# (kein Downgrade) und Quer-Track-Vergleich — beide Lanes müssen dieselben
# Funktionen nutzen, damit sie nicht wieder auseinanderlaufen.
echo "▶ [pre-push] Release-Safety (scripts/test_release_safety.sh)"
run bash scripts/test_release_safety.sh

# Build-Retry-Härtung (Ruby, offline): Klassifikation transienter Fehler
# (SSL/Netz/Sentry-Mapping-Upload) vs. deterministische, Retry-Zähler und
# Backoff — release-grade Gradle-Builds dürfen an Netz-Hüpfern nicht mehr
# scheitern (Vorfall 05.09.2026: Beta-Release rot nach 5:48 min Buildzeit).
echo "▶ [pre-push] Build-Retry-Härtung (scripts/test_build_retry.sh)"
run bash scripts/test_build_retry.sh

# Emulator-Gate-Retry (bash, offline): Klassifikation Emulator-Flakiness
# (transient) vs. deterministische Fehler — der Stable-Publish-Gate-Step
# scheiterte am 24.09.2026 (Run 36025777687) an derselben Suite, die 40 min
# vorher im Tag-Run grün war. Boot-Noise aus grünen Läufen ist bewusst KEIN
# Retry-Muster (E1.3-Kernbeweis des Selbsttests).
if [[ "$QUICK" == "1" ]]; then
  echo "⏭️  [pre-push] Emulator-Gate-Retry-Selbsttest — --quick: Emulator-Checks übersprungen"
else
  echo "▶ [pre-push] Emulator-Gate-Retry-Selbsttest (scripts/test_emulator_gate_retry.sh)"
  run bash scripts/test_emulator_gate_retry.sh
fi

# Verify-Reproducibility (grep-basiert, offline): der nightly-Verify-Job muss
# die flavor-korrekten Asset-Namen/Rebuild-Pfade nutzen (Vorfall 06.09.2026:
# "app-release.apk fehlt im Release" — Asset heißt app-standard-release.apk).
echo "▶ [pre-push] Verify-Reproducibility-Selbsttest (scripts/test_verify_reproducibility.sh)"
run bash scripts/test_verify_reproducibility.sh

# Compose-Mapping-Kanonisierung (Ruby + Gradle-Probe): der Anhang, den AGP an
# mapping.txt haengt, muss reihenfolge-UNABHAENGIG sortiert werden — sonst kippen
# pg_map_hash, Sentry-ProguardUuid und damit das ganze Nightly-APK (#458). Der
# Guard prueft die EIGENSCHAFT (Permutationsinvarianz, Idempotenz,
# UTF-8-Byte-Ordnung) gegen die echte Implementierung, nicht gegen eine Kopie.
if [[ "$QUICK" == "1" ]]; then
  echo "⏭️  [pre-push] Compose-Mapping-Kanonisierung — --quick: braucht Gradle, übersprungen"
else
  echo "▶ [pre-push] Compose-Mapping-Kanonisierung (scripts/test_compose_mapping_canonical.rb)"
  run ruby scripts/test_compose_mapping_canonical.rb
fi

# Distributions-Quick-Wins (grep-basiert, offline): permanenter Latest-APK-
# Permalink im README + Prüfsummen-Anhang in beiden Publikations-Zweigen.
echo "▶ [pre-push] Distributions-Quick-Wins-Selbsttest (scripts/test_pinned_checksums.sh)"
run bash scripts/test_pinned_checksums.sh

# Emulator-Matrix (grep-basiert, offline): der Instrumented-UI-Tests-Job muss
# beide Runner-Architekturen abdecken — x86_64 authority-fähig mit KVM-
# Enablement, arm64 experimentell (Vorfall 06.09.2026: HVF HV_UNSUPPORTED auf
# macos-latest/arm64, Boot-Timeout ohne udev-perms auf Linux).
if [[ "$QUICK" == "1" ]]; then
  echo "⏭️  [pre-push] Emulator-Matrix-Selbsttest — --quick: Emulator-Checks übersprungen"
else
  echo "▶ [pre-push] Emulator-Matrix-Selbsttest (scripts/test_emulator_matrix.sh)"
  run bash scripts/test_emulator_matrix.sh
fi

# Roadmap-Reservierung (Ruby, offline): v0.6.0-beta wird abgelehnt, solange das
# Streaming-Erweiterungs-Bucket (RIST/WHIP/RTMP-Pull/4K-HEVC/SRTLA) in PARITY.md
# nicht vollständig ✅ ist — die Bucket-Nummerierung darf nicht vorzeitig belegt
# werden (RELEASE.md → Roadmap → Nummerierung).
echo "▶ [pre-push] Roadmap-Reservierung (scripts/test_roadmap_reservation.sh)"
run bash scripts/test_roadmap_reservation.sh

echo "▶ [pre-push] Sentry-beforeSend-Komposition (C0, scripts/check_sentry_optout_mapping.sh --composition-only)"
run bash scripts/check_sentry_optout_mapping.sh --composition-only

echo "▶ [pre-push] Sentry-Opt-out-Mapping-Check (scripts/check_sentry_optout_mapping.sh)"
if [[ "${PRE_PUSH_RELEASE:-0}" == "1" ]]; then
  # Nach PRE_PUSH_RELEASE=1 sind BEIDE Mappings garantiert gebaut → streng:
  # fehlendes Mapping = harter Fehler (kein stilles Überspringen).
  run bash scripts/check_sentry_optout_mapping.sh --strict
else
  # Ohne Release-Build weich: fehlende Kanäle meldet der Check als „nicht gebaut“
  # (übersprungen); Exit 1 hier = echter Nachweis-Fehlschlag auf vorhandenem Mapping.
  if [[ "$DRY_RUN" == "1" ]]; then
    echo "   [dry-run] bash scripts/check_sentry_optout_mapping.sh"
  elif bash scripts/check_sentry_optout_mapping.sh; then
    :
  else
    echo "   ⚠️  Mapping-Nachweis fehlgeschlagen — Release-Build erneut ausführen (PRE_PUSH_RELEASE=1 bash scripts/pre-push.sh)."
  fi
fi

echo "▶ [pre-push] Secret-Guard (scripts/guard_secrets.sh)"
run bash scripts/guard_secrets.sh

# Manifest-Security-Guard: allowBackup muss explizit false sein (attributfrei ==
# true == Backup inkl. OAuth-Tokens) und gestrichene Template-Attribute
# (fullBackupContent/dataExtractionRules) dürfen nicht zurückkommen (Finding #471).
echo "▶ [pre-push] Sentry-Datenschutz-Guard (scripts/check_sentry_privacy.sh)"
run bash scripts/check_sentry_privacy.sh

echo "▶ [pre-push] Sentry-Datenschutz-Guard-Selbsttest (scripts/test_sentry_privacy.sh)"
run bash scripts/test_sentry_privacy.sh

echo "▶ [pre-push] Manifest-Security-Guard (scripts/check_manifest_security.sh)"
run bash scripts/check_manifest_security.sh

echo "▶ [pre-push] Manifest-Security-Guard-Selbsttest (scripts/test_manifest_security.sh)"
run bash scripts/test_manifest_security.sh

# I18n-Guard: Externalisierungs-Gate (keine hartkodierten UI-Strings),
# values/ ↔ values-en/ Vollständigkeit und stream_url_hint-Inhalts-Guard.
echo "▶ [pre-push] I18n-Guard (scripts/check_i18n.sh)"
run bash scripts/check_i18n.sh

# I18n-Guard-Selbsttest (Fixtures): beweist, dass der Guard hartkodierte
# Strings, fehlende Übersetzungen und Hint-Rückfälle rot meldet.
echo "▶ [pre-push] I18n-Guard-Selbsttest (scripts/test_check_i18n.sh)"
run bash scripts/test_check_i18n.sh

# Markdown-Anker-Check: validiert alle internen [text](datei.md#anker)-Links
# deterministisch gegen die GitHub-Anker der Ziel-Dateien (tote Anker nach
# Abschnitts-Umbenennungen brechen so lokal, nicht erst in der CI).
echo "▶ [pre-push] Markdown-Anker-Check (scripts/check_markdown_anchors.sh)"
run bash scripts/check_markdown_anchors.sh

# GitHub-Golden-Test: beweist offline, dass die Anker-Berechnung exakt dem
# GitHub-Rendering entspricht (14 empirisch verifizierte IDs, inkl. VS16).
echo "▶ [pre-push] GitHub-Golden-Anker-Test (scripts/test_github_anchors.sh)"
run bash scripts/test_github_anchors.sh

# PARITY-Log-Guard: jeder Aktualisierungslog-Eintrag in PARITY.md muss einen
# gültigen 7-Zeichen-Commit-Hash tragen statt „—" (nachvollziehbarer Log).
# Mit --check-exists wird zusätzlich geprüft, dass der Hash existiert und ein
# Vorfahre von HEAD ist — fängt Rebase-Orphans ab (Vorfall c0fb445→7ae806a).
echo "▶ [pre-push] PARITY-Log-Guard (scripts/check_parity_log.sh)"
run bash scripts/check_parity_log.sh --check-exists

# Bot-Befehls-Doku-Guard: jeder kanonische Befehl aus BotCommandProcessor
# (Source of Truth) muss in der Quick-Reference aller drei Handbuch-Sprachen
# (DE/EN/FR) stehen — verhindert, dass neue Bot-Befehle an der Doku
# vorbeishippen (Vorfall 2026-09-07: !tts & Co. fehlten im Handbuch).
echo "▶ [pre-push] Bot-Befehls-Doku-Guard (scripts/check_bot_commands_doc.sh)"
run bash scripts/check_bot_commands_doc.sh

echo "▶ [pre-push] Wiki-Sync-Generierungs-Selbsttest (scripts/test_wiki_sync.sh)"
run bash scripts/test_wiki_sync.sh

# Security-Loop-Guard (bash): release-grade Sicherheitsregeln der Pipeline
# (Keystore-Härtung, Signatur-Check, Reproduzierbarkeit, Sentry-Opt-out,
# Bot-Credential-Warnung) müssen vorhanden bleiben — plus Fixture-Selbsttest.
echo "▶ [pre-push] Security-Loop-Selbsttest (scripts/test_security_loop.sh)"
run bash scripts/test_security_loop.sh

echo "▶ [pre-push] Security-Loop-Guard (scripts/check_security_loop.sh)"
run bash scripts/check_security_loop.sh

# PARITY-Log-Guard-Selbsttest (Fixtures): beweist, dass Platzhalter „—" und
# ungültige Hashes rot gemeldet werden und saubere Logs grün bleiben.
echo "▶ [pre-push] PARITY-Log-Guard-Selbsttest (scripts/test_parity_log.sh)"
run bash scripts/test_parity_log.sh

# Squash-Repoint-Selbsttest (Sandbox-Repos): beweist offline, dass der
# Repoint WAISEN-Zeilen (Branch-Hashes nach Squash-Merge) auf den Commit
# umschreibt, der sie einbrachte — Log und Zuordnungstabelle, Beleg-Zellen
# unberührt. Läuft als Automatik in automation-parity-repoint.yml.
echo "▶ [pre-push] Squash-Repoint-Selbsttest (scripts/test_repoint_parity_log.sh)"
run bash scripts/test_repoint_parity_log.sh

# Version-Catalog-Consistency: prüft, dass alle Artefakte desselben Maven-Groups
# denselben version.ref verwenden (keine vergessenen Version-Keys).
echo "▶ [pre-push] Version-Catalog-Check (scripts/check_version_catalog.sh)"
run bash scripts/check_version_catalog.sh

# Version-Catalog-Check-Selbsttest (Fixtures): beweist, dass konsistente Catalogs
# grün und inkonsistente rot gemeldet werden.
echo "▶ [pre-push] Version-Catalog-Check-Selbsttest (scripts/test_check_version_catalog.sh)"
run bash scripts/test_check_version_catalog.sh

# Kotlin-Sync-Guard: kotlin und jetbrainsKotlinJvm (Issue #110, Dependabot #63)
# müssen dieselbe Kotlin-Version tragen — Drift kompiliert Tooling und Module
# mit unterschiedlichen Vorlagen. Guard + Fixtures-Selbsttest.
echo "▶ [pre-push] Kotlin-Sync-Guard (scripts/check_kotlin_sync.sh)"
run bash scripts/check_kotlin_sync.sh

echo "▶ [pre-push] Kotlin-Sync-Guard-Selbsttest (scripts/test_kotlin_sync.sh)"
run bash scripts/test_kotlin_sync.sh

# EventSub-JSON-Härtung (feature-chat): Twitch erweitert EventSub-Payloads
# laufend (shared_chat, source_*); jede Json-Instanz im Chat-Produktionscode
# MUSS ignoreUnknownKeys = true setzen — sonst fallen künftige Felder Chat-
# Nachrichten still aus Overlay/Bot. Guard + Fixtures-Selbsttest.
echo "▶ [pre-push] EventSub-JSON-Härtungs-Guard (scripts/check_eventsub_json_hardening.sh)"
run bash scripts/check_eventsub_json_hardening.sh

echo "▶ [pre-push] EventSub-JSON-Härtungs-Guard-Selbsttest (scripts/test_eventsub_json_hardening.sh)"
run bash scripts/test_eventsub_json_hardening.sh
echo "▶ [pre-push] ICU-Regex-Klammer-Guard (scripts/check_icu_regex_braces.sh)"
run bash scripts/check_icu_regex_braces.sh
echo "▶ [pre-push] ICU-Regex-Klammer-Guard-Selbsttest (scripts/test_icu_regex_braces.sh)"
run bash scripts/test_icu_regex_braces.sh

# gh-CLI-Flag-Guard (Vorfall deploy-fdroid 21.09.2026): Ein Tippfehler in
# `gh release list --exclude-prereleases` scheiterte erst im CI-Job — der
# Guard validiert jede gh-Flag-Verwendung in Workflows gegen die lokale
# gh-CLI (Subcommand-Auflösung inklusive), bevor ein Run rot laufen kann.
echo "▶ [pre-push] gh-CLI-Flag-Guard (scripts/check_gh_cli_flags.sh)"
run bash scripts/check_gh_cli_flags.sh

echo "▶ [pre-push] gh-CLI-Flag-Guard-Selbsttest (scripts/test_gh_cli_flags.sh)"
run bash scripts/test_gh_cli_flags.sh

# CodeQL-Blockade-Wächter (advisory — nie push-blockierend): Frühwarnung für
# den nächsten Kotlin-Bump über dem empirisch verifizierten Extractor-Stand
# 2.4.21 (Bundle 2.27.2, Blockade am 15.10.2026 gefallen). Er warnt, sobald
# der Katalog darüber driftet — dann erst per workflow_dispatch verifizieren.
echo "▶ [pre-push] CodeQL-Blockade-Wächter (scripts/check_codeql_blockade.sh)"
run bash scripts/check_codeql_blockade.sh

echo "▶ [pre-push] CodeQL-Blockade-Wächter-Selbsttest (scripts/test_codeql_blockade.sh)"
run bash scripts/test_codeql_blockade.sh

# CodeQL-Kotlin-Trace-Selbsttest (security-codeql.yml): KEIN Kotlin-Override
# im Trace-Pfad (Pin-Step entfernt 15.10.2026), beide codeql-action-Steps
# SHA-gepinnt und kein Workflow downgradet den Katalog — der Trace baut die
# Katalog-Version wie die normale CI.
echo "▶ [pre-push] CodeQL-Kotlin-Trace-Selbsttest (scripts/test_codeql_kotlin.sh)"
run bash scripts/test_codeql_kotlin.sh

# CodeQL-Familien-Bump-Selbsttest (offline): Mutationsnachweis, dass der
# K1.4-Vertrag eine GETEILTE Familie rot meldet (Vorfall #290/#293: zwei
# gruene Einzel-PRs, beide BLOCKED auf K1.4) und eine einheitliche wieder
# gruen bleibt — plus der Dependabot-Gruppen-Vertrag, ohne den der naechste
# Familien-Bump wieder in Einzel-PRs zerfaellt und wieder BLOCKED landet.
echo "▶ [pre-push] CodeQL-Familien-Selbsttest (scripts/test_codeql_family.sh)"
run bash scripts/test_codeql_family.sh

# Dashboard aktualisieren (statisch generiert, committed)
echo "▶ [pre-push] Dashboard generieren (scripts/generate_status_dashboard.sh)"
run bash scripts/generate_status_dashboard.sh

echo "✅ [pre-push] Alle Checks grün — Push freigegeben."

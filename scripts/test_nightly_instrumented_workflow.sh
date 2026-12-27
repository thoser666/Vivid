#!/usr/bin/env bash
# Vertrags-Selbsttest für .github/workflows/nightly-instrumented.yml.
#
# Warum: ein nächtlicher Cron ist ein stiller Job. Nimmt jemand den Gradle-Task,
# den Emulator-Pin oder `set -eu` heraus, fällt das weder bei einem Push noch im
# Release-Pfad auf — der Nightly meldet dann entweder Grün ohne Testaussage oder
# gar nichts mehr. Genau diese Klasse ("Cron auf einen gelöschten Task") ist der
# Grund, warum hier jeder Workflow einen Vertrag hat.
#
# Fensterfrei: alle Struktur-Fakten kommen aus scripts/lib_workflow_yaml.sh
# (YAML-Baum) bzw. aus einer YAML-Abfrage über wf_python_run — nicht aus
# Zeilenabständen (vgl. scripts/test_no_line_windows.sh).
#
# Aufruf: bash scripts/test_nightly_instrumented_workflow.sh
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib_workflow_yaml.sh

WF=.github/workflows/nightly-instrumented.yml
JOB=instrumented-tests
STEP='Run app and feature-streaming instrumented tests'

fail() {
  echo "❌ [nightly-instrumented] $1"
  exit 1
}

[[ -s "$WF" ]] || fail "Workflow fehlt oder ist leer: $WF"

# ── N1: Auslöser, Timeout und "kein stilles Grün" in EINER YAML-Abfrage.
# PyYAML liest den Schlüssel `on` als Boolean True; beide Formen werden geprüft,
# damit ein Parserwechsel nicht plötzlich "kein Schedule" meldet.
# `continue-on-error` wird über den Baum geprüft, nicht per grep: ein grep fände
# auch die Kommentarzeile, die genau diese Regel begründet, und meldete ein
# Vergehen, das es nicht gibt.
meta="$(wf_python_run - "$WF" "$JOB" <<'PYEOF'
import sys, io, yaml

with io.open(sys.argv[1], encoding="utf-8") as fh:
    doc = yaml.safe_load(fh) or {}
job = (doc.get("jobs") or {}).get(sys.argv[2]) or {}
on = doc.get("on")
if on is None:
    on = doc.get(True)
on = on if isinstance(on, dict) else {}
crons = [str((entry or {}).get("cron")) for entry in (on.get("schedule") or [])]
coe = bool(job.get("continue-on-error")) or any(
    bool(step.get("continue-on-error")) for step in (job.get("steps") or []))
timeout = job.get("timeout-minutes")
print("crons=" + ";".join(crons))
print("dispatch=" + ("true" if "workflow_dispatch" in on else "false"))
print("coe=" + ("true" if coe else "false"))
print("timeout=" + (str(timeout) if timeout else "-"))
PYEOF
)"

meta_value() { # $1=key -> Wert der Zeile `key=wert` (leer, wenn der Key fehlt)
  printf '%s\n' "$meta" | awk -F= -v key="$1" '$1 == key { sub(/^[^=]*=/, ""); print; found = 1 } END { exit !found }'
}

[[ "$(meta_value crons)" == "17 2 * * *" ]] \
  || fail "Cron muss genau '17 2 * * *' sein (ist: '$(meta_value crons)')"
[[ "$(meta_value dispatch)" == "true" ]] \
  || fail "workflow_dispatch fehlt (manueller Probelauf vor dem ersten Cron-Lauf)"

# ── N2: Minimalprivilegien — exakt contents=read, nichts Zusätzliches.
[[ "$(wf_job_permissions "$WF" "$JOB")" == "contents=read" ]] \
  || fail "Job-Permissions müssen exakt contents=read sein (ist: $(wf_job_permissions "$WF" "$JOB"))"

# ── N3: Timeout vorhanden (ein hängender AVD darf nicht die Job-Grenze fressen).
[[ "$(meta_value timeout)" =~ ^[0-9]+$ ]] \
  || fail "Job braucht ein numerisches timeout-minutes (ist: '$(meta_value timeout)')"

# ── N4: Emulator-Action — 40-stelliger SHA-Pin, UND derselbe Pin wie im
# Release-Gate. Zwei Pins auf dieselbe Action driften sonst beim nächsten
# Dependabot-Bump auseinander, und der Nightly prüfte eine andere Runner-Version
# als der Pfad, der Releases blockiert.
emu_uses="$(wf_step_uses "$WF" "$JOB" 'android-emulator-runner')"
[[ "$emu_uses" =~ ^ReactiveCircus/android-emulator-runner@[0-9a-f]{40}$ ]] \
  || fail "Emulator-Action muss auf einen 40-stelligen Commit-SHA gepinnt sein (ist: $emu_uses)"
release_pin="$(wf_step_uses .github/workflows/release-pipeline.yml emulator-tests 'android-emulator-runner')"
stable_pin="$(wf_step_uses .github/workflows/distribution-stable.yml publish-stable 'android-emulator-runner')"
[[ "$release_pin" == "$emu_uses" ]] \
  || fail "release-pipeline.yml nutzt einen anderen Emulator-Pin ($release_pin) als der Nightly ($emu_uses)"
[[ "$stable_pin" == "$emu_uses" ]] \
  || fail "distribution-stable.yml nutzt einen anderen Emulator-Pin ($stable_pin) als der Nightly ($emu_uses)"

# ── N5: Emulator-Konfiguration — Struktur aus dem YAML-Baum, nicht aus Abstand.
expect_with() { # $1=key $2=erwarteter Wert
  local actual
  actual="$(wf_step_with "$WF" "$JOB" "$STEP" "$1")"
  [[ "$actual" == "$2" ]] || fail "with[$1] muss '$2' sein (ist: $actual)"
}
expect_with api-level 34
expect_with arch x86_64
expect_with target google_apis
expect_with force-avd-creation true
expect_with disable-animations true
expect_with disable-spellchecker true
expect_with emulator-boot-timeout 900

# emulator-options: -no-window ist Pflicht (headless Runner), und der Software-
# Renderer muss explizit stehen — ohne -gpu scheitert der Boot auf Hosted
# Runnern an fehlendem Host-GL.
emu_options="$(wf_step_with "$WF" "$JOB" "$STEP" 'emulator-options')"
for flag in -no-window -no-audio -no-boot-anim '-gpu swiftshader_indirect'; do
  case "$emu_options" in
    *"$flag"*) : ;;
    *) fail "emulator-options muss '$flag' enthalten (ist: $emu_options)" ;;
  esac
done

# ── N6: Das script-Snippet — fail-loud, POSIX-kompatibel, richtiger Scope.
# Der Gradle-Aufruf steht im `with.script` der Emulator-Action: genau dieses
# Snippet führt der Runner auf dem Gerät aus (kein eigener run-Step).
script="$(wf_step_with "$WF" "$JOB" "$STEP" script)"
[[ "$script" != "-" ]] || fail "Emulator-Step hat kein with[script]-Snippet"

# Kommentarzeilen fliegen vor der Prüfung raus: der Block dokumentiert bewusst,
# warum `pipefail` hier verboten ist — die Nennung im Kommentar ist die
# Begründung, nicht die Verletzung (dieselbe Logik wie in
# scripts/test_no_line_windows.sh, das Kommentare von der Meldung ausnimmt).
script_code="$(printf '%s\n' "$script" | grep -vE '^[[:space:]]*#' || true)"
case "$script_code" in
  *"set -eu"*) : ;;
  *) fail "script muss mit 'set -eu' fail-loud sein (sonst meldet der Runner Grün ohne Testaussage)" ;;
esac
case "$script_code" in
  *pipefail*) fail "script darf kein 'pipefail' setzen (dash: Illegal option)" ;;
esac
case "$script_code" in
  *scripts/emulator_gate_retry.sh*) : ;;
  *) fail "script muss den bestehenden Retry-Wrapper scripts/emulator_gate_retry.sh nutzen" ;;
esac
case "$script_code" in
  *:feature-streaming:connectedDebugAndroidTest*) : ;;
  *) fail "script muss :feature-streaming:connectedDebugAndroidTest ausführen" ;;
esac
case "$script_code" in
  *:app:connectedStandardDebugAndroidTest*) : ;;
  *) fail "script muss :app:connectedStandardDebugAndroidTest ausführen" ;;
esac

# Genau EINE Gradle-Invocation mit beiden Suiten: getrennte Aufrufe können das
# Single-Install-Gate verletzen (Signaturkonflikt auf dem Emulator, vgl.
# scripts/test_emulator_matrix.sh T15.4).
gradle_calls="$(printf '%s\n' "$script_code" | grep -c '\./gradlew' || true)"
[[ "$gradle_calls" == "1" ]] \
  || fail "script braucht genau eine ./gradlew-Invocation für App + feature-streaming (ist: $gradle_calls)"
gradle_call="$(printf '%s\n' "$script_code" | grep '\./gradlew' || true)"
case "$gradle_call" in
  *:app:connectedStandardDebugAndroidTest*:feature-streaming:connectedDebugAndroidTest*|*:feature-streaming:connectedDebugAndroidTest*:app:connectedStandardDebugAndroidTest*) : ;;
  *) fail "App- und feature-streaming-Task müssen in derselben Gradle-Invocation stehen" ;;
esac

# ── N7: Ergebnisse bleiben abrufbar — Upload läuft auch bei rotem Testlauf.
upload_uses="$(wf_step_uses "$WF" "$JOB" 'upload-artifact')"
[[ "$upload_uses" =~ ^actions/upload-artifact@[0-9a-f]{40}$ ]] \
  || fail "upload-artifact muss auf einen 40-stelligen Commit-SHA gepinnt sein (ist: $upload_uses)"
[[ "$(wf_step_if "$WF" "$JOB" 'upload-artifact')" == "always()" ]] \
  || fail "Report-Upload muss 'if: always()' tragen (sonst fehlt der Report genau im roten Fall)"

# ── N8: Kein stilles Grün — weder Job noch Step dürfen continue-on-error
# tragen (Wert kommt aus der YAML-Abfrage in N1).
[[ "$(meta_value coe)" == "false" ]] \
  || fail "Nightly darf kein continue-on-error tragen: ein roter Lauf ist der Befund"

echo "✅ [nightly-instrumented] Cron, Permissions, Timeout, Emulator-Pin/-Konfiguration, fail-loud script, Scope (App standard + feature-streaming in einer Invocation) und Report-Upload sind guarded."

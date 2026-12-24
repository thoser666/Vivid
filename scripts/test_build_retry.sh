#!/usr/bin/env bash
# Regressionstest: Retry-Härtung für release-grade Gradle-Builds
# (fastlane/build_retry.rb + Verdrahtung im Fastfile).
#
# Geprüfte Szenarien:
#   T1 transient, dann Erfolg   → Block läuft erneut, Ergebnis zurückgegeben
#   T2 deterministischer Fehler → KEIN Retry (sofortiger Raise, genau 1 Versuch)
#   T3 transient, dauerhaft     → Raise nach MAX_ATTEMPTS, Backoff-Delays 10s/20s
#   T4 Muster-Klassifikation    → jedes TRANSIENT_PATTERNS-Element matcht
#   T5 Verdrahtung (statisch)   → alle release-grade gradle-Aufrufe im Fastfile
#                                 sind gewrappt (assembleRelease ×2,
#                                 assembleFossRelease ×1, bundleStandardPlayRelease),
#                                 debug/test/lint bleiben bewusst ungewrappt
#   T6 message-lose Exception   → kein Crash in transient_error? (to_s-Fallback)
#   T7 Tail-Fenster (statisch)   → die gewrappten gradle-Aufrufe laufen OHNE
#                                 --stacktrace (fastlane hängt nur 500 Zeichen
#                                 an die Exception), außerhalb der Blöcke bleibt
#                                 --stacktrace erlaubt
#   T8–T10 Konfigurationsprobe   → transienter Plugin-Auflösungsfehler wird
#                                 retryt (voller Output statt 500-Zeichen-Tail),
#                                 dauerhafter Ausfall scheitert nach MAX_ATTEMPTS,
#                                 deterministischer Fehler sofort
#   T11 Probe-Verzeichnis        → gradlew wird über das Repo-Wurzelverzeichnis
#                                 gefunden, nicht über Dir.pwd (fastlane führt
#                                 Lanes in fastlane/ aus)
#
# Läuft im CI (release-pipeline.yml, Job "Self-Test Build-Retry (Hardening)")
# und lokal: bash scripts/test_build_retry.sh  (Exit 0 = grün)
# Plain Ruby, keine Fastlane-Abhängigkeit (UI wird gestubbt) — bewusst wie die
# anderen Selbsttests ohne Bundler lauffähig.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR/.." || exit 1

echo "▶ [test_build_retry] Szenarien T1–T11 gegen fastlane/build_retry.rb"

RUBY_SCRIPT=$(cat <<'RUBY'
require File.expand_path("fastlane/build_retry", Dir.pwd)

# UI-Stub (build_retry nutzt fastlane's UI — im Selbsttest ersetzt)
module UI
  @log = []
  class << self
    attr_reader :log
    def important(msg) = @log << "important: #{msg}"
    def error(msg)     = @log << "error: #{msg}"
    def message(msg)   = @log << "message: #{msg}"
  end
end

# Sleep-Stub: Delays aufzeichnen, nicht wirklich warten
DELAYS = []
BuildRetry.define_singleton_method(:delay) { |s| DELAYS << s }

TRANSIENT_MSG = "Exit status of command 'gradlew assembleRelease' was 1 instead of 0.\n" \
                "Execution failed for task ':app:uploadSentryProguardMappingsStandardRelease'\n" \
                "error: API request failed\n" \
                "1: [35] SSL connect error (Recv failure: Connection reset by peer)"

DETERMINISTIC_MSG = "Execution failed for task ':app:compileReleaseKotlin'\n" \
                    "e: error: unresolved reference: foo"

failures = 0
check = ->(label, cond) do
  if cond
    puts "  ✅ #{label}"
  else
    puts "  ❌ #{label}"
    failures += 1
  end
end

# T1: transient, dann Erfolg
attempts = 0
result = BuildRetry.with_gradle_retry("Test-Build") do
  attempts += 1
  raise TRANSIENT_MSG if attempts == 1
  "apk-built"
end
check.call("T1 retry führt Block erneut aus (2 Versuche)", attempts == 2)
check.call("T1 Ergebnis wird zurückgegeben", result == "apk-built")
check.call("T1 wichtige Warnung geloggt", UI.log.any? { |l| l.include?("Versuch 1/3") })

# T2: deterministischer Fehler — kein Retry
attempts = 0
t2_raised = false
begin
  BuildRetry.with_gradle_retry("Test-Build") do
    attempts += 1
    raise DETERMINISTIC_MSG
  end
rescue => e
  t2_raised = true
  t2_msg = e.message
end
check.call("T2 deterministischer Fehler: genau 1 Versuch", attempts == 1)
check.call("T2 deterministischer Fehler: Exception weitergereicht", t2_raised)
check.call("T2 deterministischer Fehler: Original-Nachricht erhalten", t2_msg.to_s.include?("unresolved reference"))

# T3: transient, dauerhaft → Raise nach MAX_ATTEMPTS, Backoff aufgezeichnet
attempts = 0
t3_raised = false
DELAYS.clear
begin
  BuildRetry.with_gradle_retry("Test-Build") do
    attempts += 1
    raise TRANSIENT_MSG
  end
rescue => e
  t3_raised = e.message.include?("SSL connect error")
end
check.call("T3 dauerhaft transient: MAX_ATTEMPTS Versuche", attempts == BuildRetry::MAX_ATTEMPTS)
check.call("T3 dauerhaft transient: Exception nach letztem Versuch", t3_raised)
check.call("T3 Backoff-Delays linear (10s, 20s)", DELAYS == [10, 20])
check.call("T3 finaler error-Eintrag geloggt", UI.log.any? { |l| l.start_with?("error:") && l.include?("endgültig fehlgeschlagen") })

# T4: jedes Muster klassifiziert als transient
sample_msgs = {
  /SSL connect error/i             => "error: [35] SSL connect error (Recv failure: Connection reset by peer)",
  /Connection reset by peer/i      => "TCP-Fehler: Connection reset by peer",
  /timed out/i                     => "java.net.SocketTimeoutException: connect timed out",
  /Could not resolve host/i        => "fatal: Could not resolve host: downloads.example.org",
  /Failed to connect/i             => "Failed to connect to downloads.example.org port 443",
  /uploadSentry(ProguardMappings|NativeSymbols)/i => "Execution failed for task ':app:uploadSentryProguardMappingsStandardRelease'",
  /was not found in any of the following sources/i =>
    "FAILURE: Build failed with an exception.\n* What went wrong:\n" \
    "Plugin [id: 'org.jetbrains.kotlin.jvm', version: '2.4.21', apply: false] " \
    "was not found in any of the following sources:\n- Gradle Core Plugins",
  /Received status code 429|Too Many Requests/i =>
    "> Could not GET 'https://repo.maven.apache.org/maven2/com/google/devtools/ksp/…'\n" \
    "> Received status code 429 from server: Too Many Requests"
}
mismatch = sample_msgs.reject { |re, msg| BuildRetry.transient_error?(msg) }
check.call("T4 alle Muster klassifizieren ihre Beispielmeldung als transient", mismatch.empty?)
check.call("T4b Native-Symbol-Upload-Task wird als transient erkannt",
  BuildRetry.transient_error?("Execution failed for task ':app:uploadSentryNativeSymbolsForStandardRelease'"))
check.call("T4c deterministischer Native-Fehler bleibt nicht-transient",
  !BuildRetry.transient_error?("Execution failed for task ':app:compileStandardReleaseKotlin'"))

# T6: message-lose Exception crasht nicht
no_msg_ok = false
begin
  BuildRetry.transient_error?(StandardError.new(nil))
  no_msg_ok = true
rescue => e
  puts "  (T6 raised: #{e.class}: #{e.message})"
end
check.call("T6 message-lose Exception wird sicher klassifiziert", no_msg_ok)

# T8–T10: Konfigurationsprobe (gradle_probe) — run_gradle wird gestubbt.
PLUGIN_MSG = "FAILURE: Build failed with an exception.\n* Where:\n" \
             "Build file '/repo/build.gradle.kts' line: 92\n* What went wrong:\n" \
             "Plugin [id: 'org.jetbrains.kotlin.jvm', version: '2.4.21', apply: false] " \
             "was not found in any of the following sources:\n- Gradle Core Plugins …\n" \
             "- Plugin Repositories (could not resolve plugin artifact …)\n" \
             "* Try:\n> Run with --info or --debug …\nBUILD FAILED in 17s"

probe_attempts = 0
DELAYS.clear
BuildRetry.define_singleton_method(:run_gradle) do |_args, _chdir|
  probe_attempts += 1
  [PLUGIN_MSG, probe_attempts >= 2]
end
probe_ok = BuildRetry.gradle_probe
check.call("T8 Probe retryt die Plugin-Auflösung (2 Versuche)", probe_attempts == 2)
check.call("T8 Probe liefert true nach Erfolg", probe_ok == true)
check.call("T8 Probe nutzt den linearen Backoff (10s)", DELAYS == [10])

probe_attempts = 0
DELAYS.clear
BuildRetry.define_singleton_method(:run_gradle) do |_args, _chdir|
  probe_attempts += 1
  [PLUGIN_MSG, false]
end
t9_seen = false
begin
  BuildRetry.gradle_probe
rescue BuildRetry::GradleProbeError => e
  t9_seen = e.message.include?("was not found in any of the following sources")
end
check.call("T9 dauerhafter Ausfall: MAX_ATTEMPTS Versuche", probe_attempts == BuildRetry::MAX_ATTEMPTS)
check.call("T9 Exception trägt die Ursache aus dem vollen Output", t9_seen)
check.call("T9 Backoff linear (10s, 20s)", DELAYS == [10, 20])

probe_attempts = 0
BuildRetry.define_singleton_method(:run_gradle) do |_args, _chdir|
  probe_attempts += 1
  ["e: file.kt:1:12 error: unresolved reference: foo", false]
end
t10_seen = false
begin
  BuildRetry.gradle_probe
rescue BuildRetry::GradleProbeError => e
  t10_seen = e.message.include?("unresolved reference")
end
check.call("T10 deterministischer Fehler: genau 1 Versuch", probe_attempts == 1)
check.call("T10 Exception weitergereicht", t10_seen)

# T11: die Probe findet gradlew unabhängig vom Arbeitsverzeichnis. fastlane
# führt Lanes in `fastlane/` aus — `Dir.pwd` zeigt dort auf das falsche Verzeichnis
# (Run 48986587337: Errno::ENOENT auf .../fastlane/gradlew).
repo_root = Dir.pwd
probe_root = nil
Dir.chdir("fastlane") { probe_root = BuildRetry.repo_root }
check.call("T11 Probe nutzt das Repo-Wurzelverzeichnis (cwd-unabhängig)", probe_root == repo_root)
check.call("T11 Repo-Wurzel enthält gradlew", File.exist?(File.join(BuildRetry.repo_root, "gradlew")))

exit(failures.zero? ? 0 : 1)
RUBY
)

RUBY_TMP="$(mktemp)"
trap 'rm -f "$RUBY_TMP"' EXIT
printf '%s' "$RUBY_SCRIPT" > "$RUBY_TMP"
if ! ruby "$RUBY_TMP"; then
  echo "❌ Ruby-Szenarien fehlgeschlagen"
  exit 1
fi

echo "▶ [test_build_retry] Statische Verdrahtungs-Guards (T5)"

FAIL=0
guard() {
  local label="$1" cond="$2"
  if eval "$cond"; then
    echo "  ✅ $label"
  else
    echo "  ❌ $label"
    FAIL=1
  fi
}

# require im Fastfile vorhanden
guard "require_relative \"build_retry\" im Fastfile" \
  'grep -q "require_relative \"build_retry\"" fastlane/Fastfile'

# Alle release-grade Aufrufe gewrappt: assembleRelease (2×), assembleFossRelease (1×),
# bundleStandardPlayRelease (1×) — die foss-Variante nur im Stable-Pfad von release_github
guard "with_gradle_retry-Blöcke ×4 (2 Release + 1 FOSS + 1 Play-Bundle)" \
  'test "$(grep -c "BuildRetry.with_gradle_retry" fastlane/Fastfile)" -eq 4'
guard "assembleRelease ×2 + assembleFossRelease ×1 + bundleStandardPlayRelease ×1 in Retry-Blöcken" \
  'test "$(grep -c "task: \"assembleRelease\"" fastlane/Fastfile)" -eq 2 && test "$(grep -c "task: \"assembleFossRelease\"" fastlane/Fastfile)" -eq 1 && test "$(grep -c "task: \"bundleStandardPlayRelease\"" fastlane/Fastfile)" -eq 1'

# Bewusst NICHT gewrappt (deterministisch): test/lint/debug-Builds
guard "testDebugUnitTest ungewrappt" \
  '! grep -B4 "task: \"testDebugUnitTest\"" fastlane/Fastfile | grep -q "with_gradle_retry"'
guard "lintDebug ungewrappt" \
  '! grep -B4 "task: \"lintDebug\"" fastlane/Fastfile | grep -q "with_gradle_retry"'
guard "assembleDebug ungewrappt" \
  '! grep -B4 "task: \"assembleDebug\"" fastlane/Fastfile | grep -q "with_gradle_retry"'

# SENTINEL: bestehende Retry-Härtung der Release-Publizierung nicht beschädigt
guard "gh-release-Retry (publish_release) unverändert vorhanden" \
  'test "$(grep -c "gh release create fehlgeschlagen (Versuch" fastlane/Fastfile)" -eq 2'

# T7: kein --stacktrace in den with_gradle_retry-Blöcken. fastlane legt der
# Exception nur die letzten 500 Zeichen des Outputs bei; Frames verdecken die
# Ursache und machen die Klassifikation blind (Vorfall 12.12.2026).
no_stacktrace_in_retry_blocks() {
  awk '
    /BuildRetry.with_gradle_retry/ { in_block = 1; next }
    in_block && /--stacktrace/    { bad = 1 }
    in_block && /^[[:space:]]*end[[:space:]]*$/ { in_block = 0 }
    END { exit bad ? 1 : 0 }
  ' fastlane/Fastfile
}
stacktrace_outside_retry() {
  test "$(grep -c -- '--stacktrace' fastlane/Fastfile)" -ge 3
}

guard "T7 gewrappte gradle-Aufrufe ohne --stacktrace" 'no_stacktrace_in_retry_blocks'
guard "T7 --stacktrace bleibt außerhalb der Retry-Blöcke erhalten" 'stacktrace_outside_retry'

# T8 (statisch): jede Lane mit release-grade Build prüft die Konfiguration vorab.
guard "gradle_probe in allen 3 Build-Lanes (build_release, release_github, publish_play)" \
  'test "$(grep -c "BuildRetry.gradle_probe" fastlane/Fastfile)" -eq 3'

if [ "$FAIL" -ne 0 ]; then
  echo "❌ Verdrahtungs-Guards fehlgeschlagen"
  exit 1
fi

echo "✅ [test_build_retry] Alle Szenarien grün"

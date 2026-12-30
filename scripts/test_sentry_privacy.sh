#!/usr/bin/env bash
# Selbsttest: Sentry-Datenschutz-Guard (scripts/check_sentry_privacy.sh) — offline,
# kein Netz, keine echten Sentry-Aufrufe. Kopiert die echten Quellen in die
# Sandbox und mutiert je Fall genau eine Datenschutz-Einstellung.
#
#   T1  echter Repo-Stand -> gruen
#   T2  P1 auto-init=true -> rot
#   T3  P1 doppeltes auto-init (false + true) -> rot
#   T4  P1 auto-init fehlt -> rot
#   T5  P2 attach-screenshot=true -> rot
#   T6  P2 attach-screenshot fehlt -> rot
#   T7  P3 DataCollection userInfo=true -> rot
#   T8  P3 doppelte DataCollection-Zuweisung false+true -> rot
#   T9  P3 dataCollection.apply-Block fehlt -> rot
#   T10 P4 SESSION_SAMPLE_RATE 0.5 -> rot
#   T11 P4 ERROR_SAMPLE_RATE 0.5 -> rot
#   T12 P4 App ueberschreibt sessionSampleRate mit Literal 0.5 -> rot
#   T13 P4 Replay-Plan nicht live (plan(true)) -> rot
#   T14 P4 plan(false) setzt sessionSampleRate nicht auf 0.0 -> rot
#   T15 P5 setTransportFactory durch AsyncHttpTransportFactory ersetzt -> rot
#   T16 P5 SentrySessionOptOut.kt fehlt -> rot
#   T17 P5 Forwarding-Bedingung immer true -> rot
#   T18 P5 Factory baut den Wrapper nicht mehr um den Delegate -> rot
#   T19 P5 if-Opt-out-Pruefung im Transport entfernt -> rot
#   T20 P1 Manifest fehlt -> rot (fail-closed, kein stiller Skip)
#   T21 P3 deprecated sendDefaultPii-Zuweisung -> rot
#   T22 P6 Debug-Guard aus der Init-Bedingung entfernt -> rot
#   T23 P6 FOSS-Guard aus der Init-Bedingung entfernt -> rot
set -euo pipefail

cd "$(dirname "$0")/.."

GUARD="scripts/check_sentry_privacy.sh"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

PASS=0
fail() { echo "❌ [test-sentry-privacy] $1"; exit 1; }
pass() { echo "✅ $1"; PASS=$((PASS + 1)); }

MANIFEST="app/src/main/AndroidManifest.xml"
APP_SRC="app/src/main/java/com/vivid/irlbroadcaster/VividApplication.kt"
SESSION_SRC="app/src/main/java/com/vivid/irlbroadcaster/SentrySessionOptOut.kt"
REPLAY_SRC="core/src/main/java/com/vivid/core/startup/SentryReplayPolicy.kt"

mutate_file() { # $1=Datei, $2=alt, $3=neu
  MUT_FILE="$1" MUT_OLD="$2" MUT_NEW="$3" python -X utf8 - <<'PY'
import os
path = os.environ["MUT_FILE"]
old = os.environ["MUT_OLD"]
new = os.environ["MUT_NEW"]
with open(path, encoding="utf-8") as f:
    text = f.read()
assert old in text, "Mutationsziel nicht gefunden: %r" % old
with open(path, "w", encoding="utf-8", newline="") as f:
    f.write(text.replace(old, new, 1))
PY
}

copy_mut() { # $1=Zielname, $2=Quelle, $3=alt, $4=neu
  local dst="$TMP/$1"
  cp "$2" "$dst"
  mutate_file "$dst" "$3" "$4"
  printf '%s' "$dst"
}

run_guard() { # rest = Env-Zuweisungen
  env "$@" bash "$GUARD" >"$TMP/out.txt" 2>&1
}

expect_green() { # $1=Beschreibung, rest=Env-Zuweisungen
  local desc="$1"; shift
  set +e
  run_guard "$@"
  local rc=$?
  set -e
  [[ "$rc" -eq 0 ]] || fail "$desc: Exit 0 erwartet, bekam $rc: $(tr '\n' ' ' <"$TMP/out.txt")"
  pass "$desc"
}

expect_red() { # $1=Beschreibung, $2=Meldungsfragment, rest=Env-Zuweisungen
  local desc="$1" needle="$2"; shift 2
  set +e
  run_guard "$@"
  local rc=$?
  set -e
  [[ "$rc" -eq 1 ]] || fail "$desc: Exit 1 erwartet, bekam $rc: $(tr '\n' ' ' <"$TMP/out.txt")"
  grep -q "$needle" "$TMP/out.txt" || fail "$desc: Meldung ohne '$needle': $(tr '\n' ' ' <"$TMP/out.txt")"
  pass "$desc"
}

# T1: echter Repo-Stand
expect_green "T1 echter Repo-Stand"

# P1: auto-init
f=$(copy_mut "m-auto-true.xml" "$MANIFEST" \
  '<meta-data android:name="io.sentry.auto-init" android:value="false" />' \
  '<meta-data android:name="io.sentry.auto-init" android:value="true" />')
expect_red "T2 P1 auto-init=true" "P1" "SENTRY_MANIFEST_OVERRIDE=$f"

f=$(copy_mut "m-auto-dup.xml" "$MANIFEST" \
  '<meta-data android:name="io.sentry.auto-init" android:value="false" />' \
  '<meta-data android:name="io.sentry.auto-init" android:value="false" />
    <meta-data android:name="io.sentry.auto-init" android:value="true" />')
expect_red "T3 P1 doppeltes auto-init (false+true)" "P1" "SENTRY_MANIFEST_OVERRIDE=$f"

f=$(copy_mut "m-auto-missing.xml" "$MANIFEST" \
  '<meta-data android:name="io.sentry.auto-init" android:value="false" />' '')
expect_red "T4 P1 auto-init fehlt" "P1" "SENTRY_MANIFEST_OVERRIDE=$f"

# P2: attach-screenshot
f=$(copy_mut "m-shot-true.xml" "$MANIFEST" \
  '<meta-data android:name="io.sentry.attach-screenshot" android:value="false" />' \
  '<meta-data android:name="io.sentry.attach-screenshot" android:value="true" />')
expect_red "T5 P2 attach-screenshot=true" "P2" "SENTRY_MANIFEST_OVERRIDE=$f"

f=$(copy_mut "m-shot-missing.xml" "$MANIFEST" \
  '<meta-data android:name="io.sentry.attach-screenshot" android:value="false" />' '')
expect_red "T6 P2 attach-screenshot fehlt" "P2" "SENTRY_MANIFEST_OVERRIDE=$f"

# P3: explizite DataCollection (ersetzt sendDefaultPii)
f=$(copy_mut "app-dc-userinfo-true.kt" "$APP_SRC" \
  'userInfo = false' 'userInfo = true')
expect_red "T7 P3 DataCollection userInfo=true" "P3" "SENTRY_APP_OVERRIDE=$f"

f=$(copy_mut "app-dc-userinfo-dup.kt" "$APP_SRC" \
  'userInfo = false' \
  'userInfo = false
                    userInfo = true')
expect_red "T8 P3 doppelte DataCollection-Zuweisung false+true" "P3" "SENTRY_APP_OVERRIDE=$f"

f=$(copy_mut "app-dc-missing.kt" "$APP_SRC" \
  'options.dataCollection.apply {' 'val dataCollectionRemoved = true')
expect_red "T9 P3 dataCollection.apply-Block fehlt" "P3" "SENTRY_APP_OVERRIDE=$f"

# P4: Replay-Raten
f=$(copy_mut "replay-session-rate.kt" "$REPLAY_SRC" \
  'const val SESSION_SAMPLE_RATE: Double = 0.0' 'const val SESSION_SAMPLE_RATE: Double = 0.5')
expect_red "T10 P4 SESSION_SAMPLE_RATE=0.5" "P4" "SENTRY_REPLAY_OVERRIDE=$f"

f=$(copy_mut "replay-error-rate.kt" "$REPLAY_SRC" \
  'const val ERROR_SAMPLE_RATE: Double = 1.0' 'const val ERROR_SAMPLE_RATE: Double = 0.5')
expect_red "T11 P4 ERROR_SAMPLE_RATE=0.5" "P4" "SENTRY_REPLAY_OVERRIDE=$f"

f=$(copy_mut "app-replay-literal.kt" "$APP_SRC" \
  'options.sessionReplay.sessionSampleRate = replayPlan.sessionSampleRate' \
  'options.sessionReplay.sessionSampleRate = 0.5')
expect_red "T12 P4 App ueberschreibt sessionSampleRate mit 0.5" "P4" "SENTRY_APP_OVERRIDE=$f"

f=$(copy_mut "app-replay-fixed.kt" "$APP_SRC" \
  'val replayPlan = SentryReplayPolicy.plan(sentryEnabled)' \
  'val replayPlan = SentryReplayPolicy.plan(true)')
expect_red "T13 P4 Replay-Plan nicht live" "P4" "SENTRY_APP_OVERRIDE=$f"

f=$(copy_mut "replay-disabled-not-zero.kt" "$REPLAY_SRC" \
  'Plan(0.0, 0.0, startBuffering = false)' 'Plan(0.0, 0.5, startBuffering = false)')
expect_red "T14 P4 plan(false) nicht beide Raten 0.0" "P4" "SENTRY_REPLAY_OVERRIDE=$f"

# P5: Session-Opt-out-Wrapper
f=$(copy_mut "app-no-wrapper.kt" "$APP_SRC" \
  'options.setTransportFactory(SentryOptOutTransportFactory(isEnabled = { sentryEnabled }))' \
  'options.setTransportFactory(io.sentry.AsyncHttpTransportFactory())')
expect_red "T15 P5 Transport-Wrapper durch AsyncHttpTransportFactory ersetzt" "P5" "SENTRY_APP_OVERRIDE=$f"

expect_red "T16 P5 SentrySessionOptOut.kt fehlt" "P5" "SENTRY_SESSION_OVERRIDE=$TMP/fehlt.kt"

f=$(copy_mut "session-always-forward.kt" "$SESSION_SRC" \
  'sentryEnabled || !isSentrySessionEnvelope(envelope)' 'true')
expect_red "T17 P5 Forwarding-Bedingung immer true" "P5" "SENTRY_SESSION_OVERRIDE=$f"

f=$(copy_mut "session-factory-bypass.kt" "$SESSION_SRC" \
  'SentryOptOutTransport(delegate.create(options, requestDetails), isEnabled)' \
  'delegate.create(options, requestDetails)')
expect_red "T18 P5 Factory umgeht den Wrapper" "P5" "SENTRY_SESSION_OVERRIDE=$f"

f=$(copy_mut "session-no-if.kt" "$SESSION_SRC" \
  'if (shouldForwardSentryEnvelope(envelope, isEnabled())) {' 'if (true) {')
expect_red "T19 P5 if-Opt-out-Pruefung entfernt" "P5" "SENTRY_SESSION_OVERRIDE=$f"

expect_red "T20 P1 Manifest fehlt (fail-closed)" "P1" "SENTRY_MANIFEST_OVERRIDE=$TMP/fehlt.xml"

f=$(copy_mut "app-deprecated-pii.kt" "$APP_SRC" \
  'options.dataCollection.apply {' 'options.isSendDefaultPii = false
                options.dataCollection.apply {')
expect_red "T21 P3 deprecated sendDefaultPii-Zuweisung" "P3" "SENTRY_APP_OVERRIDE=$f"

# P6: Debug-/Test-Builds schreiben nicht in Sentry (#595/#608)
f=$(copy_mut "app-debug-guard.kt" "$APP_SRC" \
  'if (!BuildConfig.FOSS_BUILD && !BuildConfig.DEBUG && !safeMode) {' \
  'if (!BuildConfig.FOSS_BUILD && !safeMode) {')
expect_red "T22 P6 Debug-Guard entfernt" "P6" "SENTRY_APP_OVERRIDE=$f"

f=$(copy_mut "app-foss-guard.kt" "$APP_SRC" \
  'if (!BuildConfig.FOSS_BUILD && !BuildConfig.DEBUG && !safeMode) {' \
  'if (!BuildConfig.DEBUG && !safeMode) {')
expect_red "T23 P6 FOSS-Guard entfernt" "P6" "SENTRY_APP_OVERRIDE=$f"

echo "✅ [test-sentry-privacy] Sentry-Datenschutz-Guard vertragstreu (T1–T23)."

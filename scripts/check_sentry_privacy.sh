#!/usr/bin/env bash
# Sentry-Datenschutz-Guard (Vivid): schreibt die Datenschutz-Einstellungen der
# Sentry-Initialisierung fest, damit sie nicht still aufweichen.
#
#   P1  Manifest: io.sentry.auto-init=false (manuelle Init in VividApplication;
#       Auto-Init wuerde die programmatischen Datenschutz-Optionen umgehen).
#   P2  Manifest: io.sentry.attach-screenshot=false — keine Crash-Screenshots
#       (Bildschirm kann Stream-Vorschau, Chat oder Zugangsdaten zeigen).
#   P3  VividApplication: expliziter options.dataCollection.apply-Block mit
#       allen automatischen Kategorien deaktiviert (userInfo, cookies,
#       urlQueryParams, httpBodies, databaseQueryData, filePaths,
#       httpHeaders request/response, graphql document/variables); genau ein
#       Block, keine deprecated sendDefaultPii-Zuweisung (keine IP-Adresse,
#       kein Geraetename).
#   P4  Replay-Raten: SentryReplayPolicy pinnt Error-Replay 1.0 und
#       Session-Replay 0.0; VividApplication verdrahtet plan(sentryEnabled)
#       genau einmal fuer onErrorSampleRate und sessionSampleRate.
#   P5  Session-Opt-out-Wrapper: VividApplication registriert
#       SentryOptOutTransportFactory genau einmal; SentrySessionOptOut.kt
#       verwirft Session-Envelopes bei deaktiviertem Reporting live pro Envelope
#       und reicht andere Envelopes an den Delegate weiter.
#   P6  Build-Gate: VividApplication initialisiert Sentry nur fuer
#       Standard-Release-Builds — die Init-Bedingung enthaelt !BuildConfig.FOSS_BUILD,
#       !BuildConfig.DEBUG und !safeMode, und es gibt genau einen
#       SentryAndroid.init(this)-Aufruf. Debug-/Test-Builds schreiben nicht in
#       das Produktions-Sentry (#595/#608, docs/sentry-issues.md §5.30).
#
# Die Pfade sind per Env ueberschreibbar (nur fuer den Offline-Selbsttest).
# Aufruf: bash scripts/check_sentry_privacy.sh
# Selbsttest: bash scripts/test_sentry_privacy.sh
set -euo pipefail

cd "$(dirname "$0")/.."

MANIFEST="${SENTRY_MANIFEST_OVERRIDE:-app/src/main/AndroidManifest.xml}"
APP_SRC="${SENTRY_APP_OVERRIDE:-app/src/main/java/com/vivid/irlbroadcaster/VividApplication.kt}"
SESSION_SRC="${SENTRY_SESSION_OVERRIDE:-app/src/main/java/com/vivid/irlbroadcaster/SentrySessionOptOut.kt}"
REPLAY_SRC="${SENTRY_REPLAY_OVERRIDE:-core/src/main/java/com/vivid/core/startup/SentryReplayPolicy.kt}"

fail() { echo "❌ [sentry-privacy] $1"; exit 1; }

require_file() { # $1=Pfad, $2=Pruef-ID
  [[ -f "$1" && -s "$1" ]] || fail "$2: Datei fehlt oder ist leer: $1"
}

check_meta_false() { # $1=meta-data-Name, $2=Pruef-ID, $3=Beschreibung
  local name="$1" id="$2" desc="$3" block
  local blocks=()
  mapfile -t blocks < <(grep -oE "<meta-data[^>]*android:name=\"${name}\"[^>]*>" "$MANIFEST" || true)
  [[ ${#blocks[@]} -gt 0 ]] || fail "$id: <meta-data android:name=\"$name\"> fehlt — $desc"
  for block in "${blocks[@]}"; do
    if [[ ! "$block" =~ android:value=\"false\" ]]; then
      fail "$id: $name muss android:value=\"false\" sein — $desc (gefunden: $block)"
    fi
  done
}

require_file "$MANIFEST" "P1"
require_file "$APP_SRC" "P3"
require_file "$REPLAY_SRC" "P4"
require_file "$SESSION_SRC" "P5"

# P1: Auto-Init aus (sonst greifen die Options aus VividApplication nicht sicher).
check_meta_false "io.sentry.auto-init" "P1" "Sentry muss manuell in VividApplication initialisiert werden"

# P2: Keine Screenshots in Crash-Reports.
check_meta_false "io.sentry.attach-screenshot" "P2" "keine Crash-Screenshots (sensitive Bildschirminhalte)"

# P3: explizite DataCollection (ersetzt das deprecated sendDefaultPii):
#     alle Kategorien aus, genau ein Block, keine sendDefaultPii-Zuweisung.
pii_count=$(grep -cE 'options\.(isSendDefaultPii|sendDefaultPii)[[:space:]]*=' "$APP_SRC" || true)
[[ "$pii_count" -eq 0 ]] || \
  fail "P3: deprecated sendDefaultPii-Zuweisung gefunden (gefunden: $pii_count) — options.dataCollection nutzen"

data_collection_count=$(grep -cF 'options.dataCollection.apply {' "$APP_SRC" || true)
[[ "$data_collection_count" -eq 1 ]] || \
  fail "P3: genau ein options.dataCollection.apply-Block erwartet (gefunden: $data_collection_count)"

check_data_collection_field() { # $1=Feld (ERE), $2=erwartete Zuweisung (literal), $3=Beschreibung
  local field="$1" expected="$2" desc="$3" assignments assignment
  assignments=$(grep -cE "^[[:space:]]*${field}[[:space:]]*=" "$APP_SRC" || true)
  [[ "$assignments" -eq 1 ]] || \
    fail "P3: genau eine DataCollection-Zuweisung fuer $desc erwartet (gefunden: $assignments)"
  assignment=$(grep -E "^[[:space:]]*${field}[[:space:]]*=" "$APP_SRC")
  assignment="${assignment#"${assignment%%[![:space:]]*}"}"
  [[ "$assignment" == "$expected" ]] || \
    fail "P3: DataCollection fuer $desc muss '$expected' sein (gefunden: $assignment)"
}

check_data_collection_field 'userInfo' 'userInfo = false' 'userInfo'
check_data_collection_field 'cookies' 'cookies = KeyValueCollectionBehavior.off()' 'cookies'
check_data_collection_field 'urlQueryParams' 'urlQueryParams = KeyValueCollectionBehavior.off()' 'URL-Query-Parameter'
check_data_collection_field 'httpBodies' 'httpBodies = emptySet()' 'HTTP-Bodies'
check_data_collection_field 'databaseQueryData' 'databaseQueryData = false' 'Database-Query-Daten'
check_data_collection_field 'filePaths' 'filePaths = false' 'Dateipfade'
check_data_collection_field 'httpHeaders\.request' 'httpHeaders.request = KeyValueCollectionBehavior.off()' 'HTTP-Request-Headers'
check_data_collection_field 'httpHeaders\.response' 'httpHeaders.response = KeyValueCollectionBehavior.off()' 'HTTP-Response-Headers'
check_data_collection_field 'graphql\.document' 'graphql.document = false' 'GraphQL-Dokument'
check_data_collection_field 'graphql\.variables' 'graphql.variables = false' 'GraphQL-Variablen'

# P4: Replay-Raten (Error-only, kein Dauer-Recording) und Verdrahtung.
grep -qF 'const val ERROR_SAMPLE_RATE: Double = 1.0' "$REPLAY_SRC" || \
  fail "P4: SentryReplayPolicy.ERROR_SAMPLE_RATE muss 1.0 sein (Error-Replay)"
grep -qF 'const val SESSION_SAMPLE_RATE: Double = 0.0' "$REPLAY_SRC" || \
  fail "P4: SentryReplayPolicy.SESSION_SAMPLE_RATE muss 0.0 sein (kein Dauer-Recording)"
grep -qE 'Plan\(ERROR_SAMPLE_RATE,[[:space:]]*SESSION_SAMPLE_RATE,[[:space:]]*startBuffering = true\)' "$REPLAY_SRC" || \
  fail "P4: SentryReplayPolicy.plan(true) muss die Rate-Konstanten verwenden"
grep -qE 'Plan\(0\.0,[[:space:]]*0\.0,[[:space:]]*startBuffering = false\)' "$REPLAY_SRC" || \
  fail "P4: SentryReplayPolicy.plan(false) muss beide Raten auf 0.0 setzen"
grep -qE 'val replayPlan = SentryReplayPolicy\.plan\(sentryEnabled\)' "$APP_SRC" || \
  fail "P4: VividApplication muss den Replay-Plan live aus sentryEnabled ableiten"
replay_assign_count=$(grep -cE 'options\.sessionReplay\.(onErrorSampleRate|sessionSampleRate)[[:space:]]*=' "$APP_SRC" || true)
[[ "$replay_assign_count" -eq 2 ]] || \
  fail "P4: genau zwei Replay-Raten-Zuweisungen erwartet (onErrorSampleRate + sessionSampleRate; gefunden: $replay_assign_count)"
grep -qE 'options\.sessionReplay\.onErrorSampleRate[[:space:]]*=[[:space:]]*replayPlan\.errorSampleRate' "$APP_SRC" || \
  fail "P4: options.sessionReplay.onErrorSampleRate muss replayPlan.errorSampleRate verwenden"
grep -qE 'options\.sessionReplay\.sessionSampleRate[[:space:]]*=[[:space:]]*replayPlan\.sessionSampleRate' "$APP_SRC" || \
  fail "P4: options.sessionReplay.sessionSampleRate muss replayPlan.sessionSampleRate verwenden"

# P5: Session-Opt-out-Wrapper registriert und wirksam.
factory_count=$(grep -cE 'options\.setTransportFactory\(' "$APP_SRC" || true)
[[ "$factory_count" -eq 1 ]] || \
  fail "P5: genau ein options.setTransportFactory-Aufruf erwartet (gefunden: $factory_count)"
grep -qE 'options\.setTransportFactory\(SentryOptOutTransportFactory\(isEnabled[[:space:]]*=[[:space:]]*\{[[:space:]]*sentryEnabled[[:space:]]*\}\)\)' "$APP_SRC" || \
  fail "P5: VividApplication muss SentryOptOutTransportFactory mit live gelesenem sentryEnabled registrieren"
grep -qF 'internal class SentryOptOutTransportFactory(' "$SESSION_SRC" || \
  fail "P5: SentryOptOutTransportFactory fehlt in SentrySessionOptOut.kt"
grep -qF 'ITransportFactory' "$SESSION_SRC" || \
  fail "P5: SentryOptOutTransportFactory muss ITransportFactory implementieren"
grep -qF 'internal class SentryOptOutTransport(' "$SESSION_SRC" || \
  fail "P5: SentryOptOutTransport fehlt in SentrySessionOptOut.kt"
grep -qF 'override fun send(envelope: SentryEnvelope, hint: Hint)' "$SESSION_SRC" || \
  fail "P5: SentryOptOutTransport muss send(envelope, hint) ueberschreiben"
grep -qF 'envelope.items.any { it.header.type == SentryItemType.Session }' "$SESSION_SRC" || \
  fail "P5: Session-Erkennung muss SentryItemType.Session pruefen"
grep -qF 'sentryEnabled || !isSentrySessionEnvelope(envelope)' "$SESSION_SRC" || \
  fail "P5: Session-Envelopes muessen bei deaktiviertem Reporting verworfen werden"
grep -qF 'if (shouldForwardSentryEnvelope(envelope, isEnabled())) {' "$SESSION_SRC" || \
  fail "P5: Transport-Wrapper muss die Opt-out-Entscheidung pro Envelope pruefen"
send_count=$(grep -cF 'delegate.send(envelope, hint)' "$SESSION_SRC" || true)
[[ "$send_count" -eq 1 ]] || \
  fail "P5: genau ein delegate.send(envelope, hint) erwartet (gefunden: $send_count)"
grep -qF 'SentryOptOutTransport(delegate.create(options, requestDetails), isEnabled)' "$SESSION_SRC" || \
  fail "P5: SentryOptOutTransportFactory muss den Wrapper um den Delegate-Transport bauen"

# P6: Debug-/Test-Builds duerfen nicht in Sentry schreiben (#595/#608).
init_guard_count=$(grep -cF 'if (!BuildConfig.FOSS_BUILD && !BuildConfig.DEBUG && !safeMode) {' "$APP_SRC" || true)
[[ "$init_guard_count" -eq 1 ]] || \
  fail "P6: Sentry-Init muss genau einmal unter 'if (!BuildConfig.FOSS_BUILD && !BuildConfig.DEBUG && !safeMode) {' stehen (gefunden: $init_guard_count)"
sentry_init_count=$(grep -cF 'SentryAndroid.init(this) {' "$APP_SRC" || true)
[[ "$sentry_init_count" -eq 1 ]] || \
  fail "P6: genau ein SentryAndroid.init(this)-Aufruf erwartet (gefunden: $sentry_init_count)"

echo "✅ [sentry-privacy] explizite DataCollection (alle Kategorien aus), keine Screenshots, Replay-Raten, Session-Opt-out-Wrapper und Debug-Gate gepinnt (P1–P6 ok)."

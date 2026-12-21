#!/usr/bin/env bash
# Selbsttest: Release-Gesundheitsgate (scripts/check_release_health.sh) — offline
# über Fixtures, kein Netz, kein echtes Token.
#   H1  Skript existiert, ausführbar (inkl. Git-Index-Modus 100755), bash-Syntax ok, Doku-Pfad genannt
#   H2  kein Token → SKIP, exit 0, Doku-Hinweis
#   H3  Fixture OK (24h beta, genug Sessions, stabile Raten) → OK + Metrik-Zeilen
#   H4  Crash-freie Rate < 99 % → WARN crash_free_below_min
#   H5  Crash-freie Rate fällt >= 0.5 pp vs. Baseline → WARN crash_free_drop
#   H6  ANR-Rate > 1 % → WARN anr_above_max
#   H7  ANR-Rate steigt >= 0.5 pp vs. Baseline → WARN anr_rise
#   H8  neue fatale unresolved Gruppe → WARN new_fatal_group
#   H9  aktive Gruppen > Baseline + 2 → WARN active_groups_above_baseline
#   H10 zu wenige Sessions (< 100) → SKIP too_few_sessions
#   H11 Fallback-Baseline 7 Tage vor Publish, wenn keine Vergleichsreleases
#   H12 72h-Fenster nur für Beta/Stable, nightly nur 24h (Fälligkeit)
#   H13 Release-Zuordnung: output-metadata.json + Tag-/Title-Fallback
#   H14 401/403/Netzwerk → SKIP; unlesbares JSON → FEHLER (exit 1)
#   H15 ANR-API-400 → Retry ohne anr_rate(), Hinweis, kein WARN
#   H16 Token-Quellen-Vertrag (stats > release-health > stats.token, nie auth.token)
#   H17 kein Token-Leak; Ergebnis-JSON mit --results
#   H18 Windows-Coding-Sicherheitsnetz (python -X utf8)
#   H19 neue nicht-fatale Fehlergruppe → WARN new_nonfatal_group; resolved/ignored zählt nicht
set -euo pipefail
cd "$(dirname "$0")/.."
fail() { echo "❌ [release-health-test] $1"; exit 1; }

guard=scripts/check_release_health.sh
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
NOW=2026-12-18T12:00:00Z
TARGET_TAG=v0.5.51-beta
TARGET_REL="com.vivid@0.5.51-beta+5512"

write_sessions() { # path release crash sessions anr
  printf '{"groups":[{"by":{"release":"%s"},"totals":{"crash_free_rate(session)":%s,"sum(session)":%s,"anr_rate()":%s}}]}' \
    "$2" "$3" "$4" "$5" > "$1"
}

base_fixture() { # $1=dir
  mkdir -p "$1"
  echo '{"id":"4509837327990784"}' > "$1/project.json"
  printf '[]' > "$1/issues.json"
  cat > "$1/releases.json" <<'JSON'
[
  {"tag_name":"v0.5.51-beta","name":"Vivid v0.5.51-beta","draft":false,"published_at":"2026-12-17T12:00:00Z"},
  {"tag_name":"v0.5.50-beta","name":"Vivid v0.5.50-beta","draft":false,"published_at":"2026-12-10T12:00:00Z"},
  {"tag_name":"v0.5.49-beta","name":"Vivid v0.5.49-beta","draft":false,"published_at":"2026-12-03T12:00:00Z"},
  {"tag_name":"v0.5.48-beta","name":"Vivid v0.5.48-beta","draft":false,"published_at":"2026-11-26T12:00:00Z"}
]
JSON
  printf '{"elements":[{"versionName":"0.5.51-beta","versionCode":5512}]}' > "$1/metadata_v0.5.51-beta.json"
  write_sessions "$1/sessions_${TARGET_REL}_24h.json" "$TARGET_REL" 0.995 400 0.004
  write_sessions "$1/sessions_com.vivid@0.5.50-beta+5502_24h.json" "com.vivid@0.5.50-beta+5502" 0.995 400 0.004
  write_sessions "$1/sessions_com.vivid@0.5.49-beta+5492_24h.json" "com.vivid@0.5.49-beta+5492" 0.995 400 0.004
  write_sessions "$1/sessions_com.vivid@0.5.48-beta+5482_24h.json" "com.vivid@0.5.48-beta+5482" 0.995 400 0.004
}

run_fix() { # $1=fixture dir, rest=args
  local dir="$1"; shift
  SENTRY_RELEASE_HEALTH_FIXTURE="$dir" SENTRY_RELEASE_HEALTH_NOW="$NOW" \
    bash "$guard" "$@"
}

# H1
[[ -s "$guard" ]] || fail "H1 Guard-Skript fehlt oder ist leer"
[[ -x "$guard" ]] || fail "H1 Guard-Skript ist nicht ausführbar"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  mode=$(git ls-files -s "$guard" | cut -d' ' -f1)
  [[ "$mode" == "100755" ]] || \
    fail "H1 Guard-Skript hat im Git-Index nicht Mode 100755 (ist: ${mode:-nicht getrackt}; Windows-Checkout verliert das Bit)"
fi
bash -n "$guard" || fail "H1 Guard-Skript: bash-Syntaxfehler"
grep -q "docs/sentry-stats.md" "$guard" || fail "H1 Guard nennt den Doku-Pfad nicht"

# H2
out=$(SENTRY_STATS_TOKEN= SENTRY_RELEASE_HEALTH_TOKEN= \
  SENTRY_PROPERTIES_FILE="$tmp/fehlt.properties" bash "$guard" 2>/dev/null) || \
  fail "H2 Guard darf ohne Token nicht scheitern (exit 0 Vertrag)"
grep -q "^SKIP:" <<<"$out" || fail "H2 SKIP erwartet"
grep -q "docs/sentry-stats.md" <<<"$out" || fail "H2 Anleitung-Pfad erwartet"

# H3 OK + Ergebnis-JSON
base_fixture "$tmp/ok"
out=$(run_fix "$tmp/ok" --results "$tmp/ok/result.json") || fail "H3 OK-Fall darf nicht scheitern"
grep -q "^OK:" <<<"$out" || fail "H3 OK-Verdict erwartet: $out"
grep -q "INFO: Release v0.5.51-beta .* sentry=com.vivid@0.5.51-beta+5512 .* Fenster=24h" <<<"$out" || \
  fail "H3 Release-/Sentry-Zuordnung + Fenster erwartet: $out"
grep -q "^CHECK: sessions=400 | crash_free=99.50% | baseline_crash_free=99.50%" <<<"$out" || \
  fail "H3 Metrik-Zeile erwartet: $out"
grep -q "^PILOT:" <<<"$out" && fail "H3 ohne --pilot keine PILOT-Zeile"
[[ -s "$tmp/ok/result.json" ]] || fail "H3 Ergebnis-JSON fehlt"
OUT_F="$tmp/ok/result.json" python -X utf8 - <<'PY' || fail "H3 Ergebnis-JSON-Vertrag verletzt"
import json, os
d = json.load(open(os.environ["OUT_F"], encoding="utf-8"))
assert isinstance(d, list) and len(d) == 1, d
r = d[0]
assert r["tag"] == "v0.5.51-beta", r
assert r["sentry_release"] == "com.vivid@0.5.51-beta+5512", r
assert r["verdict"] == "OK", r
assert r["metrics"]["sessions"] == 400, r
assert r["metrics"]["crash_free_pct"] == 99.5, r
assert len(r["metrics"]["baseline_releases"]) == 3, r
PY

# H4 crash-free below min
base_fixture "$tmp/low"
write_sessions "$tmp/low/sessions_${TARGET_REL}_24h.json" "$TARGET_REL" 0.985 400 0.004
out=$(run_fix "$tmp/low") || fail "H4 WARN darf nicht scheitern (exit 0)"
grep -q "^WARN:" <<<"$out" || fail "H4 WARN erwartet"
grep -q "crash_free_below_min" <<<"$out" || fail "H4 Grund crash_free_below_min erwartet"

# H5 crash-free drop vs baseline
base_fixture "$tmp/drop"
for f in "$tmp/drop"/sessions_com.vivid@0.5.*-beta+*_24h.json; do
  rel=$(basename "$f" | sed 's/^sessions_//; s/_24h.json$//')
  write_sessions "$f" "$rel" 0.998 400 0.004
done
write_sessions "$tmp/drop/sessions_${TARGET_REL}_24h.json" "$TARGET_REL" 0.993 400 0.004
out=$(run_fix "$tmp/drop") || fail "H5 darf nicht scheitern"
grep -q "crash_free_drop" <<<"$out" || fail "H5 Grund crash_free_drop erwartet"
grep -q "crash_free_below_min" <<<"$out" && fail "H5 99.3 % liegt nicht unter 99.0 %"

# H6 ANR above max
base_fixture "$tmp/anrmax"
write_sessions "$tmp/anrmax/sessions_${TARGET_REL}_24h.json" "$TARGET_REL" 0.995 400 0.015
out=$(run_fix "$tmp/anrmax") || fail "H6 darf nicht scheitern"
grep -q "anr_above_max" <<<"$out" || fail "H6 Grund anr_above_max erwartet"

# H7 ANR rise vs baseline (1.0 % not > 1.0 %, rise 0.6 pp)
base_fixture "$tmp/anrrise"
write_sessions "$tmp/anrrise/sessions_${TARGET_REL}_24h.json" "$TARGET_REL" 0.995 400 0.010
out=$(run_fix "$tmp/anrrise") || fail "H7 darf nicht scheitern"
grep -q "anr_rise" <<<"$out" || fail "H7 Grund anr_rise erwartet"
grep -q "anr_above_max" <<<"$out" && fail "H7 1.0 % ist nicht > 1.0 %"

# H8 new fatal unresolved group
base_fixture "$tmp/fatal"
cat > "$tmp/fatal/issues.json" <<JSON
[{"id":"1","status":"unresolved","level":"fatal","firstRelease":{"version":"$TARGET_REL"},"lastRelease":{"version":"$TARGET_REL"},"lastSeen":"2026-12-18T10:00:00Z"}]
JSON
out=$(run_fix "$tmp/fatal") || fail "H8 darf nicht scheitern"
grep -q "new_fatal_group" <<<"$out" || fail "H8 Grund new_fatal_group erwartet"

# H9 active groups > baseline + 2 (3 aktive, Baseline 0)
base_fixture "$tmp/groups"
cat > "$tmp/groups/issues.json" <<JSON
[
 {"id":"1","status":"unresolved","level":"error","firstRelease":{"version":"$TARGET_REL"},"lastRelease":{"version":"$TARGET_REL"},"lastSeen":"2026-12-18T10:00:00Z"},
 {"id":"2","status":"unresolved","level":"error","firstRelease":{"version":"$TARGET_REL"},"lastRelease":{"version":"$TARGET_REL"},"lastSeen":"2026-12-18T10:00:00Z"},
 {"id":"3","status":"unresolved","level":"error","firstRelease":{"version":"$TARGET_REL"},"lastRelease":{"version":"$TARGET_REL"},"lastSeen":"2026-12-18T10:00:00Z"}
]
JSON
out=$(run_fix "$tmp/groups") || fail "H9 darf nicht scheitern"
grep -q "active_groups_above_baseline" <<<"$out" || fail "H9 Grund active_groups_above_baseline erwartet"

# H10 too few sessions
base_fixture "$tmp/few"
write_sessions "$tmp/few/sessions_${TARGET_REL}_24h.json" "$TARGET_REL" 0.995 50 0.004
out=$(run_fix "$tmp/few") || fail "H10 SKIP darf nicht scheitern"
grep -q "^SKIP:" <<<"$out" || fail "H10 SKIP erwartet"
grep -q "too_few_sessions" <<<"$out" || fail "H10 too_few_sessions erwartet"

# H11 fallback baseline 7 days before publish
base_fixture "$tmp/fallback"
cat > "$tmp/fallback/releases.json" <<'JSON'
[{"tag_name":"v0.5.51-beta","name":"Vivid v0.5.51-beta","draft":false,"published_at":"2026-12-17T12:00:00Z"}]
JSON
write_sessions "$tmp/fallback/sessions_${TARGET_REL}_24h.json" "$TARGET_REL" 0.993 400 0.004
write_sessions "$tmp/fallback/sessions_fallback_24h.json" "" 0.998 500 0.004
out=$(run_fix "$tmp/fallback") || fail "H11 darf nicht scheitern"
grep -q "fallback_7d_baseline" <<<"$out" || fail "H11 Fallback-Hinweis erwartet"
grep -q "^WARN:" <<<"$out" || fail "H11 WARN über Fallback-Baseline erwartet"
grep -q "crash_free_drop" <<<"$out" || fail "H11 crash_free_drop gegen 7d-Baseline erwartet"

# H12 72h beta due; nightly 24h only
base_fixture "$tmp/beta72"
cat > "$tmp/beta72/releases.json" <<'JSON'
[{"tag_name":"v0.5.51-beta","name":"Vivid v0.5.51-beta","draft":false,"published_at":"2026-12-15T12:00:00Z"}]
JSON
write_sessions "$tmp/beta72/sessions_${TARGET_REL}_72h.json" "$TARGET_REL" 0.995 400 0.004
out=$(run_fix "$tmp/beta72") || fail "H12 72h-beta darf nicht scheitern"
grep -q "Fenster=72h" <<<"$out" || fail "H12 72h-Fenster erwartet: $out"
grep -q "^OK:" <<<"$out" || fail "H12 OK erwartet"

base_fixture "$tmp/nightly"
cat > "$tmp/nightly/releases.json" <<'JSON'
[{"tag_name":"nightly-20261217-120000","name":"Vivid nightly (0.5.51-nightly.55120)","draft":false,"published_at":"2026-12-17T12:00:00Z"}]
JSON
rm -f "$tmp/nightly/metadata_v0.5.51-beta.json"
write_sessions "$tmp/nightly/sessions_com.vivid@0.5.51-nightly.55120+55120_24h.json" \
  "com.vivid@0.5.51-nightly.55120+55120" 0.995 400 0.004
out=$(run_fix "$tmp/nightly") || fail "H12 nightly 24h darf nicht scheitern"
grep -q "sentry=com.vivid@0.5.51-nightly.55120+55120" <<<"$out" || fail "H12 nightly-Title-Ableitung erwartet: $out"
grep -q "Fenster=24h" <<<"$out" || fail "H12 nightly 24h-Fenster erwartet"
grep -q "^OK:" <<<"$out" || fail "H12 nightly OK erwartet"

cat > "$tmp/nightly/releases.json" <<'JSON'
[{"tag_name":"nightly-20261215-120000","name":"Vivid nightly (0.5.51-nightly.55120)","draft":false,"published_at":"2026-12-15T12:00:00Z"}]
JSON
out=$(run_fix "$tmp/nightly") || fail "H12 nightly 72h darf nicht scheitern"
grep -q "0 fällige Release-Prüfungen" <<<"$out" || fail "H12 nightly darf kein 72h-Fenster haben: $out"

# H13 stable metadata mapping
base_fixture "$tmp/stable"
cat > "$tmp/stable/releases.json" <<'JSON'
[{"tag_name":"v0.5.52","name":"Vivid v0.5.52","draft":false,"published_at":"2026-12-17T12:00:00Z"}]
JSON
printf '{"elements":[{"versionName":"0.5.52","versionCode":5524}]}' > "$tmp/stable/metadata_v0.5.52.json"
write_sessions "$tmp/stable/sessions_com.vivid@0.5.52+5524_24h.json" "com.vivid@0.5.52+5524" 0.995 400 0.004
out=$(run_fix "$tmp/stable") || fail "H13 stable darf nicht scheitern"
grep -q "sentry=com.vivid@0.5.52+5524" <<<"$out" || fail "H13 metadata-Mapping erwartet: $out"
grep -q "channel=stable" <<<"$out" || fail "H13 Kanal stable erwartet"
rm -f "$tmp/stable/metadata_v0.5.52.json"
out=$(run_fix "$tmp/stable") || fail "H13 Tag-Fallback darf nicht scheitern"
grep -q "sentry=com.vivid@0.5.52+5524" <<<"$out" || fail "H13 Tag-Ableitung erwartet: $out"
grep -q "metadata_derived" <<<"$out" || fail "H13 metadata_derived-Hinweis erwartet: $out"

# H14 Status-SKIPs + FEHLER
for st in 401 403 000; do
  base_fixture "$tmp/st$st"
  echo "$st" > "$tmp/st$st/sessions_status"
  out=$(run_fix "$tmp/st$st") || fail "H14 HTTP $st darf nicht scheitern"
  grep -q "^SKIP:" <<<"$out" || fail "H14 HTTP $st: SKIP erwartet"
done
base_fixture "$tmp/badjson"
printf '{"groups": "kaputt"}' > "$tmp/badjson/sessions_${TARGET_REL}_24h.json"
if run_fix "$tmp/badjson" >/dev/null 2>&1; then
  fail "H14 unlesbares JSON muss fail-closed (exit 1) sein"
fi

# H15 ANR 400 fallback
base_fixture "$tmp/anr400"
: > "$tmp/anr400/sessions_anr_400"
out=$(run_fix "$tmp/anr400") || fail "H15 ANR-400 darf nicht scheitern"
grep -q "anr_unavailable_http400" <<<"$out" || fail "H15 Hinweis anr_unavailable_http400 erwartet"
grep -q "^OK:" <<<"$out" || fail "H15 ohne ANR-Daten bleibt Crash-Check OK"

# H16 Token-Quellen
src=$(SENTRY_STATS_TOKEN=sntrys_A SENTRY_RELEASE_HEALTH_TOKEN=sntrys_B \
  bash "$guard" --print-token-source)
grep -q "^TOKEN_SOURCE=env:stats$" <<<"$src" || fail "H16 stats-Token hat Vorrang"
src=$(SENTRY_RELEASE_HEALTH_TOKEN=sntrys_B bash "$guard" --print-token-source)
grep -q "^TOKEN_SOURCE=env:release-health$" <<<"$src" || fail "H16 dedizierter Fallback erwartet"
mkdir -p "$tmp/props"
printf 'stats.token=sntrys_C\nauth.token=sntrys_AUTH_ONLY\n' > "$tmp/props/sentry.properties"
src=$(SENTRY_PROPERTIES_FILE="$tmp/props/sentry.properties" bash "$guard" --print-token-source)
grep -q "^TOKEN_SOURCE=stats.token$" <<<"$src" || fail "H16 stats.token-Quelle erwartet"
grep -q "sntrys" <<<"$src" && fail "H16 Token darf nie im Source-Report stehen"
printf 'auth.token=sntrys_AUTH_ONLY\n' > "$tmp/props/sentry.properties"
src=$(SENTRY_PROPERTIES_FILE="$tmp/props/sentry.properties" bash "$guard" --print-token-source)
grep -q "^TOKEN_SOURCE=none$" <<<"$src" || fail "H16 auth.token darf nie Quelle sein"

# H17 kein Token-Leak + --pilot
base_fixture "$tmp/leak"
out=$(SENTRY_STATS_TOKEN=sntrys_FAKE_LEAK_TOKEN SENTRY_RELEASE_HEALTH_FIXTURE="$tmp/leak" \
  SENTRY_RELEASE_HEALTH_NOW="$NOW" bash "$guard" --pilot) || fail "H17 darf nicht scheitern"
grep -q "sntrys_FAKE_LEAK_TOKEN" <<<"$out" && fail "H17 Token-Leak im Output"
grep -q "^PILOT: aktiv" <<<"$out" || fail "H17 --pilot muss den Pilotmodus melden"

# H18 Windows-Coding-Sicherheitsnetz (alle Python-Aufrufe mit -X utf8, wenige Phasen)
if grep -vE '^[[:space:]]*#' "$guard" | grep 'python ' | grep -v -- '-X utf8'; then
  fail "H18 Python-Aufruf ohne -X utf8 (cp1252-Crash-Risiko)"
fi
utf8_calls=$(grep -vE '^[[:space:]]*#' "$guard" | grep -c -- 'python -X utf8 - ' || true)
[ "$utf8_calls" -eq 3 ] || fail "H18 genau 3 Python-Phasen erwartet (gefunden: $utf8_calls)"

# H19 neue nicht-fatale Fehlergruppe + Negativkontrolle resolved/ignored
base_fixture "$tmp/nonfatal"
cat > "$tmp/nonfatal/issues.json" <<JSON
[{"id":"7","status":"unresolved","level":"error","firstRelease":{"version":"$TARGET_REL"},"lastRelease":{"version":"$TARGET_REL"},"lastSeen":"2026-12-18T10:00:00Z"}]
JSON
out=$(run_fix "$tmp/nonfatal" --results "$tmp/nonfatal/result.json") || fail "H19 darf nicht scheitern"
grep -q "^WARN:" <<<"$out" || fail "H19 WARN erwartet"
grep -q "new_nonfatal_group" <<<"$out" || fail "H19 Grund new_nonfatal_group erwartet"
grep -q "new_fatal_group" <<<"$out" && fail "H19 nicht-fatale Gruppe darf nicht als fatal gemeldet werden"
OUT_F="$tmp/nonfatal/result.json" python -X utf8 - <<'PY' || fail "H19 Ergebnis-JSON-Vertrag verletzt"
import json, os
d = json.load(open(os.environ["OUT_F"], encoding="utf-8"))
r = d[0]
assert r["verdict"] == "WARN", r
assert r["reasons"] == ["new_nonfatal_group"], r
assert r["metrics"]["new_groups"] == 1, r
assert r["metrics"]["new_fatal_groups"] == 0, r
assert r["metrics"]["new_nonfatal_groups"] == 1, r
PY
base_fixture "$tmp/nonfatal-done"
cat > "$tmp/nonfatal-done/issues.json" <<JSON
[
 {"id":"8","status":"resolved","level":"error","firstRelease":{"version":"$TARGET_REL"},"lastRelease":{"version":"$TARGET_REL"},"lastSeen":"2026-12-18T10:00:00Z"},
 {"id":"9","status":"ignored","level":"error","firstRelease":{"version":"$TARGET_REL"},"lastRelease":{"version":"$TARGET_REL"},"lastSeen":"2026-12-18T10:00:00Z"}
]
JSON
out=$(run_fix "$tmp/nonfatal-done") || fail "H19 Negativkontrolle darf nicht scheitern"
grep -q "^OK:" <<<"$out" || fail "H19 resolved/ignored nicht-fatale Gruppen dürfen kein WARN auslösen: $out"

echo "✅ [release-health-test] Release-Gesundheitsgate vertragstreu (H1–H19)."

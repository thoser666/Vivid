#!/usr/bin/env bash
# Selbsttest für scripts/check_parity_log.sh:
#   beweist offline mit Wegwerf-Fixtures, dass der Guard greift:
#     P1  Positiv: sauberer Log (alle Einträge mit 7-Zeichen-Hash) -> gruen
#     P2  Negativ: Platzhalter (Em-Dash) in der Commit-Spalte      -> rot
#     P3  Negativ: ungueltiger Hash (nicht-hex / falsche Laenge)    -> rot
#     P4  Positiv: Header-/Trenner-Zeilen zaehlen nicht, Backtick-
#                  Hashes sind gueltig                              -> gruen
#     P5  Real: der echte Repo-Stand (PARITY.md) ist gruen
#                  (inkl. --check-exists: alle Hashes existieren und
#                  sind Vorfahren von HEAD)                         -> gruen
#     P6  Negativ: formatgueltiger, aber NICHT existierender Hash
#                  (mit --check-exists)                             -> rot
# Läuft im CI (android-ci.yml) und lokal: bash scripts/test_parity_log.sh
#
# Hinweis: Die Fixture-Zeilen sind bewusst ASCII — das Zeichen in der
# Platzhalter-Spalte (Unicode-Em-Dash) steht nur im heredoc-Inhalt, der von
# bash literal übernommen wird; die Labels/Meldungen bleiben ASCII, damit
# der Test auf Windows-Konsolen (cp1252) nicht an UTF-8 bricht.
set -euo pipefail

cd "$(dirname "$0")/.."
CHECK="bash scripts/check_parity_log.sh"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

fail() { echo "FAIL: $1"; exit 1; }
expect_exit() { # $1 = erwarteter Exit, $2 = Beschreibung, $3 = Datei, $4 = optionale Flags
  local expected="$1" desc="$2" file="$3" flags="${4:-}" rc=0
  set +e
  # shellcheck disable=SC2086 # flags ist genau ein Token (z. B. --check-exists)
  $CHECK $flags "$file" >/dev/null 2>&1
  rc=$?
  set -e
  if [ "$rc" -ne "$expected" ]; then
    fail "$desc (Exit $rc statt $expected)"
  fi
  echo "OK: $desc (Exit $expected)"
}

# ── P1: sauberer Log ───────────────────────────────────────────────────────
cat > "$TMP/clean.md" <<'EOF'
# PARITY
## 🔄 Aktualisierungslog

| Datum | Commit | Änderung |
|-------|--------|----------|
| 2026-08-20 | `9633fbf` | I18n-Log-Hashes ergaenzt |
| 2026-08-20 | `cee9141` | I18n-Externalisierung abgeschlossen |
| 2026-08-19 | `a3af8a5` | Chat-Overlay: Inline-Twitch-Emotes |

## Andere Sektion
| 2026-08-01 | - | nicht Teil des Logs |
EOF
expect_exit 0 "P1 sauberer Log -> gruen" "$TMP/clean.md"

# ── P2: Platzhalter (Em-Dash) ─────────────────────────────────────────────────────────────
# Das Em-Dash-Zeichen steht nur im heredoc-Inhalt (bash übernimmt ihn
# literal) — die Labels bleiben ASCII, damit der Test auch auf Windows-
# Konsolen (cp1252) läuft.
cat > "$TMP/dash.md" <<'EOF'
## 🔄 Aktualisierungslog

| Datum | Commit | Änderung |
|-------|--------|----------|
| 2026-08-20 | — | I18n-Externalisierung abgeschlossen |
EOF
expect_exit 1 "P2 Platzhalter (Em-Dash) -> rot" "$TMP/dash.md"

# ── P3: ungueltiger Hash ────────────────────────────────────────────────────
cat > "$TMP/badhash.md" <<'EOF'
## 🔄 Aktualisierungslog

| Datum | Commit | Änderung |
|-------|--------|----------|
| 2026-08-20 | zzz9999 | Kein Hex-Hash |
| 2026-08-19 | abc123 | Zu kurz |
EOF
expect_exit 1 "P3 ungueltige Hashes -> rot" "$TMP/badhash.md"

# ── P4: Header-Zeile zaehlt nicht, Backtick-Hashes sind gueltig ─────────────
cat > "$TMP/header.md" <<'EOF'
## 🔄 Aktualisierungslog

| Datum | Commit | Änderung |
|-------|--------|----------|
| 2026-08-20 | `deadbee` | Sauberer Eintrag mit Backticks |
EOF
expect_exit 0 "P4 Header-/Trenner-Zeilen ignoriert, Backtick-Hashes ok -> gruen" "$TMP/header.md"

# ── Real-Check des Repos (Regression) ───────────────────────────────────────
# Mit --check-exists: alle 42 echten Einträge müssen existieren und Vorfahren
# von HEAD sein (keine Rebase-Orphans wie c0fb445 nach dem Rebase 2026-08-21).
expect_exit 0 "P5 echter Repo-Stand (PARITY.md, --check-exists) -> gruen" "PARITY.md" "--check-exists"

# ── P6: formatgültiger, aber nicht existierender Hash (--check-exists) ───────
cat > "$TMP/nonexist.md" <<'EOF'
## 🔄 Aktualisierungslog

| Datum | Commit | Änderung |
|-------|--------|----------|
| 2026-08-21 | `1111111` | Existiert nicht im Repo |
EOF
expect_exit 1 "P6 nicht-existenter Hash (--check-exists) -> rot" "$TMP/nonexist.md" "--check-exists"

echo "OK: Alle 6 Faelle gruen."

# ── P7: 8-Zeichen-Hash ist gueltig (GitHub zeigt --short kontextabhaengig 7 ODER 8 Zeichen) ─
cat > "$TMP/eight.md" <<'EOF'
## 🔄 Aktualisierungslog

| Datum | Commit | Aenderung |
|-------|--------|----------|
| 2026-10-07 | `acc75b60` | Squash-Merge auf develop (PR #276) |
EOF
expect_exit 0 "P7 8-Zeichen-Hash als gueltig erkannt -> gruen" "$TMP/eight.md"

# ── P8: Squash-Merge-Commit auf Remote-Ref (HEAD enthaelt ihn nicht, origin/develop schon)
# Simulate: waehle ein Commit, der Vorfahre von origin/develop ist, aber nicht von HEAD
# (head ist der lokale Branch, der auf einer eigenen Merge-Kopie aufbaut).
# acc75b60 ist Vorfahre von origin/develop, aber nicht von lokalem HEAD (wenn HEAD auf
# einer lokalen Merge-Kopie sitzt, z. B. c0e6f735 am Ende unseres lokalen Zweigs).
# Der Guard soll ihn trotzdem akzeptieren (automatisches fetch + erneute Pruefung).
# Test-Aufbau: erzeuge lokalen HEAD, der acc75b60 NICHT enthaelt, aber origin/develop schon.
cat > "$TMP/squash_remote.md" <<'EOF'
## 🔄 Aktualisierungslog

| Datum | Commit | Aenderung |
|-------|--------|----------|
| 2026-10-07 | `acc75b60` | Squash-Merge auf develop (PR #276) |
EOF

# Lokalen HEAD so vorbereiten, dass er acc75b60 nicht enthaelt, aber origin/develop schon:
# (wenn origin/develop aktualisiert ist und HEAD auf einem lokalen Vorgaenger sitzt,
#  dann ist acc75b60 kein Vorfahre von HEAD, aber von origin/develop.)
HEAD_BIS_ACC75B60_VORFAHRE=$(git merge-base acc75b60 origin/develop 2>/dev/null || true)
# Pruefung nur wenn head wirklich vor acc75b60 liegt (sonst ist der Test kontraproduktiv)
if git merge-base --is-ancestor acc75b60 HEAD >/dev/null 2>&1; then
  echo "OK: P8 Squash-Merge auf Remote-Ref -> (HEAD enthaelt acc75b60 ohnehin, kein separater Test noetig)"
else
  # Guard soll origin/develop als Fallback nutzen und fetchten im Guard selbst
  set +e
  bash scripts/check_parity_log.sh --check-exists "$TMP/squash_remote.md" >/dev/null 2>&1
  rc=$?
  set -e
  if [ "$rc" -eq 0 ]; then
    echo "OK: P8 Squash-Merge auf Remote-Ref (HEAD enthaelt ihn nicht, origin/develop schon) -> gruen"
  else
    fail "P8 Squash-Merge auf Remote-Ref (HEAD enthaelt ihn nicht, origin/develop schon) -> rot (Exit $rc)"
  fi
fi

# ── P9: Folgejahrgang (2027) wird ebenfalls validiert, nicht ignoriert ──────
cat > "$TMP/year2027.md" <<'EOF'
## 🔄 Aktualisierungslog

| Datum | Commit | Aenderung |
|-------|--------|----------|
| 2027-01-02 | — | Platzhalter im Folgejahr |
EOF
expect_exit 1 "P9 2027-Eintrag mit Platzhalter -> rot" "$TMP/year2027.md"

echo "OK: Alle 9 Faelle gruen."

# Sentry-Ops: Kurzübersicht (Stats, Health, Opt-out, Mapping, Watchdog)

Sentry ist die einzige Telemetrie der **Standard-Builds** — der FOSS-Build
(F-Droid) und der Startup-Safe-Mode initialisieren Sentry gar nicht. Diese
Seite fasst die Bausteine der Sentry-Ops-Landschaft kompakt zusammen;
Details stehen in den am Ende verlinkten Repo-Dokus.

## Die Bausteine

| Baustein | Was er tut | Wo er lebt | Selbsttest |
|---|---|---|---|
| 📊 **Stats** | Event-Statistiken (30 Tage) abfragen, Quota-Drops sichtbar machen | `scripts/check_sentry_stats.sh` (lokal/CI), wöchentlich im Ops-Workflow | S1–S9 |
| 🩺 **Health** | Probe-Event an den echten Ingest senden — lebt der Endpunkt, wird gedrosselt? | `scripts/check_sentry_health.sh --live` (opt-in; wöchentlich im Ops-Workflow als sanktionierter Cron-Nutzer) | HP1–HP9 |
| 🔒 **Opt-out** | Nutzer-Toggle „Fehlerberichte senden“ steuert Events **und** Error-Replay | App: `VividApplication` + `SentryOptOut.kt` + `SentryReplayPolicy` | Unit-Tests (pure Policy) |
| 🗺️ **Mapping-Upload** | ProGuard-Mappings hochladen, damit Crash-Reports symbolisiert im Dashboard landen | Release-Build: Gradle-Plugin `autoUploadProguardMapping` | Verify-Job der Release-Pipeline |
| 🗺️ **Mapping-Check** | Nach jedem Release die Debug-Kennung aus dem veröffentlichten APK mit Sentry vergleichen; fehlender Upload öffnet Issue und macht den Lauf rot | `scripts/check_sentry_mapping_release.sh`, `automation-sentry-mapping.yml` (release + stündlich + dispatch) | M1–M20, W1–W10 |
| 🔁 **Watchdog** | Neue/unresolved Sentry-Reports → automatisches GitHub-Issue (bug_report-Struktur + Sentry-Zusammenfassung, Dedup-Marker) | `scripts/check_sentry_issues.sh`, stündlich im `automation-sentry-issues.yml` (Failover zur nativen Integration) | I1–I16 |

### 📊 Stats

- Benötigt einen **User-Token mit `project:read` + `event:read`** (bewusst
  kurzlebig, 30 Tage; Anleitung:
  [docs/sentry-stats.md §1](https://github.com/thoser666/Vivid/blob/develop/docs/sentry-stats.md)).
- Token-Quellen der Reihe nach: Env/Secret `SENTRY_STATS_TOKEN` →
  `stats.token` (nur lokal, gitignorede `sentry.properties`) → `auth.token`
  (CI-Mapping-Token, ohne Lesescopes → SKIP).
- Verdicts: **OK** (Pipeline lebt) · **WARN** (verworfene Events =
  Quota-/Ratenlimit-Signal — Drops sind verlorene Crash-Berichte/Replays) ·
  **SKIP** (Token/Netz, neutral) · **FEHLER** (API-Feldformat geändert,
  fail-closed).

### 🩺 Health

- Bewusst **opt-in**: Die DSN steht im öffentlichen App-Manifest — automatische
  Proben bei jedem Push würden das Sentry-Dashboard mit Probe-Events zumüllen.
  Genau **eine Probe pro Woche** sendet der Ops-Workflow; Probe-Events tragen
  `tags.probe=health-check` und lassen sich im Dashboard filtern/löschen.
- Verdicts: **OK** (HTTP 200 ohne Rate-Limit-Header) · **WARN** (Drossel-Signal:
  `X-Sentry-Rate-Limits`/`Retry-After` oder HTTP 429) · **FEHLER** (400/401/403
  — DSN-/Envelope-Problem) · **SKIP** (Netzwerk/unerwarteter Status).

### 🔒 Opt-out (App-seitig)

- `sendDefaultPii = false`; der Toggle wirkt **live pro Event** (`beforeSend`)
  und filtert separat auch **Replay-Envelopes** (`beforeSendReplay`), weil
  Replays keine Sentry-Events sind und der normale Callback sie nicht sieht.
- **Error-Replay statt Dauer-Recording**: `onErrorSampleRate 1.0`,
  `sessionSampleRate 0.0` — ohne Fehler wird nichts aufgezeichnet oder
  hochgeladen; drei Verteidigungslinien (Rates, Buffering-Start/Stop,
  separater Callback).
- Der Toggle entscheidet nur, **was die App sendet** — nicht, was die
  Ops-Seite abfragt. Beide Welten teilen sich lediglich das Dashboard.
- **Der `environment`-Tag trägt die Build-Identität**: `io.sentry.environment`
  steht als Manifest-Meta-Data über ein `manifestPlaceholders`-Mapping in
  `app/build.gradle.kts` — `debug` → `development`, `release`/`playRelease` →
  `production`. Ohne den Eintrag defaultet Sentry überall auf `production` und
  der Tag unterscheidet Store- nicht mehr von Test-Build (#324). Ein fehlendes
  Mapping fällt beim Manifest-Merge hart auf (kein stummer Default); die drei
  Varianten tragen den gesetzten Wert nachweislich.

### 🗺️ Mapping-Upload

- Symbolisierung deobfuskiert Stacktraces im Sentry-Dashboard; das
  Gradle-Plugin lädt das ProGuard-Mapping **automatisch im Release-Build**
  hoch (kein separates sentry-cli, UUID-Verknüpfung ins Manifest).
- Dafür gilt der **CI-Token** (`auth.token` in der gitignoreden
  `sentry.properties`, Scope `org:ci`) — bewusst **ohne Lesescopes** und
  strikt getrennt vom Stats-Lese-Token: getrennte Tokens, getrennte Scopes,
  getrennte Lebensdauern.
- **Lokal nur per Opt-in:** `./gradlew :app:assembleStandardRelease
  -PsentryUpload=true`. Nötig sind der Opt-in **und** ein `auth.token` in der
  gitignoreden `sentry.properties` (dieselbe Datei liefert
  `defaults.org`/`defaults.project`); ohne `-P` lädt ein debug-signierter
  lokaler Build **nicht** hoch.
- Guard M1 prüft die drei Teile (CI-Env, Opt-in, Token-Datei) einzeln,
  Selbsttest-Mutationen T3/T8/T9 decken sie ab.
- **Ohne Token** bleibt das Flag aus und `assembleStandardRelease` läuft
  durch — der Build ist dann obfuskiert und Sentry kann `r8-map-id-…`-Frames
  nicht auflösen (genau das Bild aus #443). **Mit Token** hängt
  `uploadSentryProguardMappings<Variante>` am Release-Build; die Datei liegt
  als `app/build/outputs/mapping/<variante>/mapping.txt` bereit.
- **Nachweis am Artefakt (18.12.2026):** Der Upload landet in Sentry als
  ProGuard-**Debug-Datei** (`/files/dsyms/`, `symbolType=proguard`), verknüpft
  über die UUID in `assets/sentry-debug-meta.properties` des APKs — nicht als
  Release-Attachment (`/releases/<version>/files/` bleibt `[]`). Nightly
  `nightly-20261217-123221`: APK-UUID `1d14b5bd-dc22-382a-a54c-c69a60956227` =
  Sentry-Datei `1301185021`, Größe `104878447` = `mapping.txt`-Asset; Beta
  `v0.5.51-beta`: UUID `1b659f62-…` vorhanden. Ein `skipping upload.` im Log
  stammt nur aus dem Play-`dry_run`-Selbsttest; der Auslieferungsjob
  `Publish GitHub Release` führte
  `uploadSentryProguardMappingsStandardRelease` aus.
- **Automatischer Nachweis nach jedem Release:**
  `scripts/check_sentry_mapping_release.sh` liest die UUID aus dem
  veröffentlichten `app-standard-release.apk` und prüft per Sentry-API, ob
  dazu eine Debug-Datei mit `symbolType=proguard` existiert. Der Workflow
  `automation-sentry-mapping.yml` läuft bei `release: published`, stündlich
  (24h-Fenster) und per Dispatch. FAIL macht den Lauf rot und öffnet genau ein
  Issue pro Release (`<!-- sentry-mapping:<tag> -->`, Label `ops`); OK schließt
  es. Details: [docs/sentry-stats.md §8](https://github.com/thoser666/Vivid/blob/develop/docs/sentry-stats.md#8-mapping-check-nach-jedem-release).

### 🔁 Watchdog (Crash → GitHub-Issue)

- Stündlicher Cron (`automation-sentry-issues.yml`) zieht alle unresolved
  Sentry-Issues und öffnet für die noch nicht erfassten ein GitHub-Issue mit
  bug_report-Struktur + Sentry-Zusammenfassung (`**Level:**`-Zeile → der
  Triage-Workflow labelt automatisch `severity:*`/`crash`). Dedup über
  `<!-- vivid-sentry-issue: <sentry-id> -->`.
- **Failover zur nativen Integration** (docs/sentry-alerts.md §2): läuft jene,
  findet der Watchdog nichts Neues; bricht sie weg, fängt er die Lücke — und
  macht die Erstellung verifizierbar.

## Wöchentliche Issue-Automation

[`automation-sentry-ops.yml`](https://github.com/thoser666/Vivid/blob/develop/.github/workflows/automation-sentry-ops.yml)
führt **Stats-Guard + Health-Probe jeden Montag 06:30 UTC** aus (plus
manueller Dispatch) und verwaltet die Ergebnisse als deduplizierte Issues:

| Ergebnis | Reaktion |
|---|---|
| **WARN** (Quota-Drops bzw. Drossel-Signal) | Issue mit Guard-Ausgabe + Run-Link — kommentiert statt neu, solange eins offen ist |
| **FEHLER / Konfigurations-SKIP** (Token fehlt/ungültig, API-Format, 4xx am Ingest) | Konfigurations-Issue mit Behebungs-Hinweis |
| **OK / neutraler Netzwerk-SKIP** | offene Check-Issues schließen sich automatisch |

Fehlt das Repo-Secret `SENTRY_STATS_TOKEN`, läuft der Workflow trotzdem und
hält per Konfigurations-Issue die Erinnerung am Leben — stillem Versagen ist
damit vorgebaut. Berechtigungen: `permissions: {}` top-level, Job nur
`issues: write`, beide Actions SHA-gepinnt.

## Verweise

- [docs/sentry-alerts.md](https://github.com/thoser666/Vivid/blob/develop/docs/sentry-alerts.md) — Sentry-Alerts → GitHub-Issues mit Dringlichkeits-Label (Setup + Label-Logik)
- [docs/sentry-issues.md](https://github.com/thoser666/Vivid/blob/develop/docs/sentry-issues.md)
  — Watchdog: Crash → GitHub-Issue automatisch (Token, Dedup, Vertrag, Verdicts)
- [docs/sentry-stats.md](https://github.com/thoser666/Vivid/blob/develop/docs/sentry-stats.md)
  — Token-Anleitung (§1), wöchentlicher Ops-Workflow (§3), Health-Probe (§4),
  Sicherheit (§5)
- [RELEASE.md → 🛰️ Sentry-Ops](https://github.com/thoser666/Vivid/blob/develop/RELEASE.md)
  — interne Referenz inkl. Testschutz-Tabelle
- Scripts: [`check_sentry_stats.sh`](https://github.com/thoser666/Vivid/blob/develop/scripts/check_sentry_stats.sh)
  · [`check_sentry_health.sh`](https://github.com/thoser666/Vivid/blob/develop/scripts/check_sentry_health.sh)

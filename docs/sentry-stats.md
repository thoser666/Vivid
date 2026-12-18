# Sentry-Event-Statistiken abfragen (Lese-Token + Guard)

Der CI-Token in `sentry.properties` hat bewusst nur den Scope `org:ci`
(ProGuard-Mapping-Upload). Er kann **keine** Events/Statistiken lesen —
API-Abrufe antworten korrekt mit `403`. Für Dashboard-Statistiken (Events in
30 Tagen, Quota-Drops) gibt es einen separaten, kurzlebigen **User-Token**.

## 1. Token erstellen (Sentry Web-UI, ~2 Minuten)

1. <https://sentry.io/settings/account/api/auth-tokens/> öffnen
   (Account-Settings → Auth Tokens → **Create New Token**)
2. Token-Typ: **User Token** (nicht Internal Integration — der braucht
   Org-Owner-Rechte und ist dauerhaft)
3. Scopes **minimal** setzen:
   - `project:read` (Projekt-Details, Projekt-ID)
   - `org:read` (Organisations-Stats-Summary — der Quota-/Outcome-Abruf
     läuft über `/organizations/{org}/stats-summary/`)
   - `event:read` nur falls vorhanden (harmlos, 403-Hinweis deckt es ab)
   - nichts weiter (kein `project:write`, kein `org:write`)
4. Ablaufdatum: **30 Tage** (Sentry-Default) — bewusst kurzlebig; nach
   Ablauf einfach neu erstellen (dieser Guard fällt dann auf SKIP zurück).
5. Token kopieren (Form `sntrys_…`) — er wird nur einmal angezeigt.

## 2. Nutzung (lokal)

Entweder als Env-Var (Session-only):

```bash
SENTRY_STATS_TOKEN=sntrys_… bash scripts/check_sentry_stats.sh
```

Oder dauerhaft lokal in der gitignoreden `sentry.properties` (Projektstamm)
als eigene Zeile — **nicht** `auth.token` überschreiben (das ist das
CI-Mapping-Token):

```properties
stats.token=sntrys_…
```

Quellen-Reihenfolge: `SENTRY_STATS_TOKEN` → `stats.token` → `auth.token`
(CI-Token, meist ohne Lesescopes). `--print-token-source` meldet nur die
gewählte Quelle, nie den Token.

Ausgabe (Verdicts):

```
OK: 42 Event(s) in 30d angenommen, 0 verworfen          # Pipeline lebt
OK: 213 …, 21 client_seitig verworfen (by design: …)    # Opt-out-Discards, kein WARN
OK: 0 Events in 30d (Projekt erreichbar, ruhig)         # ruhig, aber erreichbar
WARN: 42 …, 7 verworfen (Quota-/Ratenlimit-Signal …)    # Drops → Usage prüfen
Drops-Split: rate_limited=5, invalid=2                  # Ursachen-Aufschlüsselung
SKIP: Token ohne Lesescopes — project:read + event:read nötig (docs/sentry-stats.md)
```

Bei WARN folgt auf die Zusammenfassung eine **Drops-Split**-Zeile mit den
einzelnen Outcome-Kategorien (nur Kategorien mit Werten größer 0):
`rate_limited` (inkl. Legacy-Aliase `rejected`/`rateLimited`), `invalid`,
`client_discard`, `abuse`, `cardinality_limited`. `filtered` zählt bewusst
NIE dazu (projektkonfiguriertes Inbound-Filtering ist kein Quota-Signal).
Das erlaubt die gezielte #210-Diagnose: `rate_limited` = Quota/Ratenlimit
(→ Sentry-Usage prüfen oder Sampling senken), `invalid` = malformed Events,
`client_discard` = Client hat Events selbst verworfen.

Wichtig: `client_discard` allein löst in Vivid **kein WARN** aus. Die App
verwirft Events per `beforeSend`-Opt-out gezielt selbst (SentryOptOut /
AppSettings.sentryEnabled — Privatsphäre-by-Default), sobald der Nutzer die
Fehlerberichterstattung nicht aktiviert hat. Dieser Kanak ist by design und
kein Quota-Signal: Es kommt eine informative OK-Ausgabe
(`client_seitig verworfen (by design: beforeSend-Opt-out — kein Quota-Signal)`).
WARN erscheint nur bei echten Quota-/Qualitäts-Signalen
(`rate_limited`/`invalid`/`abuse`/`cardinality_limited`). Der echte Befund von
#210 (21/21 verworfene Events waren `client_discard`) wurde so als
Opt-out-Kanal entschärft.

Exit-Codes: `0` für OK/WARN/SKIP (bewusst kein Gate-Blocker), `1` nur bei
unverständlicher API-Antwort (Feldformat geändert → fail-closed).

Ohne `SENTRY_STATS_TOKEN` fällt der Guard auf das CI-Token aus
`sentry.properties` zurück (SKIP mit Scopes-Hinweis, wenn es keine
Lesescopes hat — der Normalfall).

## 3. In CI verwenden (wöchentlicher Ops-Review-Workflow)

Der Workflow `.github/workflows/automation-sentry-ops.yml` führt Stats-Guard
**und** Health-Probe wöchentlich aus (Cron: montags 06:30 UTC, plus
`workflow_dispatch`; er ersetzt den früheren monatlichen Stats-Review) und
verwaltet die Ergebnisse als deduplizierte Issues:

- **WARN** (Stats: echte Quota-Drops `rate_limited`/`invalid`/`abuse`/
  `cardinality_limited` — oder Health: Rate-Limit-Header /
  HTTP 429) → Issue mit Guard-Ausgabe und Run-Link (kommentiert statt neu,
  solange eins offen ist). Seit #210 trägt die WARN-Ausgabe zusätzlich die
  **Drops-Split**-Zeile (Ursachen je Outcome-Kategorie) — die Diagnose, ob
  das Quota/Ratenlimit (rate_limited) oder Client-seitige Verwerfungen
  (client_discard/invalid) die Ursache sind, steht damit direkt im Issue.
  Rein client_seitige Discards (beforeSend-Opt-out by design) sind KEIN
  WARN, sondern eine informative OK-Ausgabe — hat sich in der
  #210-Diagnose als Opt-out-Kanal erwiesen (21/21 client_discard).
- **FEHLER / Konfigurations-SKIP** (Token fehlt, ungültig, ohne
  Lesescopes, API-Format geändert bzw. HTTP 400/401/403 am Ingest) →
  Konfigurations-Issue mit Behebungs-Hinweis
- **Konfigurations-SKIPs im Detail:** Der Issue-Step erkennt diese
  Guard-Texte als Konfigurationsproblem (Needle-Liste): `kein
  Sentry-Lese-Token` (404), `Token ungültig/abgelaufen` (401), `Token ohne
  Lesescopes`, `Token ohne event:read-Scope` (403) und `unerwarteter
  HTTP-Status` (400/404/500 — API-/Endpoint-Bruch). Nur diese öffnen/
  kommentieren Issues — ein SKIP-Variantentext, der nicht in der Liste
  stünde, würde fälschlich wie ein Erfolg auto-geschlossen (Fix: Issue
  #203, W8-Testschutz). Der Stats-Abruf nutzt den **Org-Outcome-Summary-
  Endpoint** (`/organizations/{org}/stats-summary/?field=sum(quantity)` —
  `accepted`/`rate_limited` je Kategorie als Quota-Signal); der frühere
  Legacy-Endpoint `/organizations/{org}/events/` antwortet inzwischen mit
  HTTP 400.
- **OK oder neutraler Netzwerk-SKIP** („Sentry nicht erreichbar“) → offene
  Check-Issues schließen sich automatisch

Das Secret `SENTRY_STATS_TOKEN` ist dafür einmalig zu hinterlegen
(User-Token aus Abschnitt 1, Scopes `project:read` + `event:read`): solange
es fehlt, läuft der Workflow trotzdem und hält per Konfigurations-Issue die
Erinnerung am Leben — stillem Versagen ist damit vorgebaut.

## 4. Health-Probe (Ingest lebendig?)

Neben der Statistik-Abfrage prüft `scripts/check_sentry_health.sh` die
andere Richtung: Ist der **Ingest-Endpunkt** des DSN-Projekts erreichbar und
wird ein minimal gültiges Probe-Event akzeptiert, ohne gedrosselt zu werden?

```bash
bash scripts/check_sentry_health.sh          # SKIP (opt-in-Vertrag)
bash scripts/check_sentry_health.sh --live   # echte Probe (POST an den Ingest)
bash scripts/check_sentry_health.sh --print-envelope   # Struktur ohne POST
bash scripts/check_sentry_health.sh --print-dsn        # KEY/HOST/PROJ aus dem Manifest
```

Verdicts: `OK` (HTTP 200, keine Rate-Limit-Header), `WARN` (200 mit
`X-Sentry-Rate-Limits`/`Retry-After`, oder 429 — Quota-/Ratenlimit-Signal),
`FEHLER` (400/401/403 — DSN-/Envelope-Problem, exit 1), `SKIP` (Netzwerk/
unerwarteter Status, exit 0).

**Bewusst opt-in:** Die DSN steht im öffentlichen Manifest — automatische
Proben bei jedem Push würden das Dashboard mit Probe-Events zumüllen. Das
Pre-Push-Gate prüft deshalb nur die Envelope-Struktur offline
(`test_sentry_health.sh`, HP1–HP9, inkl. Header-Injection-Probe). Die
Live-Probe bleibt ein Werkzeug mit Bedacht: Der **wöchentliche
Ops-Workflow (Abschnitt 3) ist der sanktionierte Cron-Nutzer** — genau eine
Probe pro Woche, disziplinierte Tag-Auswertung (Probe-Events tragen
`tags.probe=health-check` und environment `health-probe`, um sie im
Dashboard filtern/löschen zu können). Häufigere eigene Proben sind nicht
nötig — der Workflow meldet Drossel-Signale von selbst als WARN-Issue.

## 5. Sicherheit

- Der User-Token ist **kein Repo-Secret-Ersatz** für den Mapping-Upload —
  getrennte Tokens, getrennte Scopes, getrennte Lebensdauern.
- Token nie in Logs/Screenshots; der Guard gibt das Token nie aus
  (Selbsttest S7 prüft das).
- Projekt: `privat-jb/vivid` (Projekt-ID `4509837327990784`, DSN im
  App-Manifest). Der Guard liest die ID selbst aus der Projekt-API.

## 6. Erledigte Issues automatisch resolven (fix-release-Tag, Weg 3)

Erledigte („fix in nächster Version") Sentry-Issues werden beim **Stable-Schnitt**
Sentry-seitig geschlossen — per Bulk-PUT mit den Issue-IDs (Regelfall, Punkt 4)
oder automatisch beim Stable-Publish über den Tag-Vertrag (Punkt 1–3).

> **Befund 01.11.2026 (Korrektur eines falschen Schritts):** Der früher hier
> dokumentierte Schritt „im Sentry-Dashboard an das Issue ein Tag hängen" ist
> **nicht ausführbar**. Sentry kennt keine selbst setzbaren Issue-Tags: Tags
> entstehen per SDK beim Ingest und werden am Issue nur aggregiert angezeigt
> (das Issue-Detail hat keine Bearbeiten-Funktion), und die API nimmt kein
> `tags`-Feld — `PUT /projects/{org}/{project}/issues/` akzeptiert nur
> `status`, `statusDetails`, `ignoreDuration`, `isPublic`, `merge`,
> `assignedTo`, `hasSeen`, `isBookmarked`
> (<https://docs.sentry.io/api/events/bulk-mutate-a-list-of-issues/>); der
> Wunsch nach manuellen Issue-Tags ist seit 2017 offen
> (<https://github.com/getsentry/sentry/issues/5572>). Ein Issue trägt
> `fix-release` deshalb nur, wenn die **App** den Tag beim Melden mitschickt —
> der Tag-Vertrag ist ein App-Vertrag, kein Dashboard-Schritt.

Mechanik:

1. Ein Issue trägt den **Event-Tag** `fix-release: <version>` — Wert = Version
   **ohne führendes `v`**, case-insensitiv (`0.6.0-beta`, `v0.6.0-BETA` und
   `0.6.0-beta` zählen gleich). Gesetzt wird er von der **App** beim Melden
   (`Sentry.setTag`), nicht im Dashboard — siehe Befund oben. Für „fix in
   dieser Version" ohne App-Tag gilt Punkt 4.
2. Der wöchentliche Stable-Workflow (`.github/workflows/distribution-stable.yml`)
   ruft nach dem Publish des Versions-Tags den Resolve-Guard auf:
   `bash scripts/check_sentry_resolve.sh --version "$TAG"` (Step „Sentry:
   erledigte Issues resolven (fix-release → inNextRelease)").
3. Der Guard listet alle unresolved Issues des Projekts, filtert die mit
   passendem Event-Tag und markiert sie per Sentry-Bulk-Update. Ohne
   App-seitigen Tag endet er mit `OK: 0 Issues mit Tag fix-release:…` — das
   ist der Vertrag, kein Fehler.

4. **Stable-Schnitt ohne App-Tag (der Regelfall):** die beim Schnitt erledigten
   Sentry-Issues direkt resolven — im Issue-Detail über „Resolve → in next
   release" oder in einem Aufruf für alle IDs:

   ```bash
   curl -sS -X PUT -H "Authorization: Bearer $SENTRY_RESOLVE_TOKEN" \
     -H "Content-Type: application/json" \
     -d '{"status":"resolved","statusDetails":{"inNextRelease":true},"substatus":null}' \
     "https://sentry.io/api/0/projects/privat-jb/vivid/issues/?id=7821630074&id=7821627754"
   ```

   Beide Wege schicken `{"status":"resolved","statusDetails":{"inNextRelease":true},"substatus":null}`
   — genau die Nutzlast der Sentry-UI. Wichtig ist der **Endpunkt**: nur der
   Projekt-Bulk-Endpunkt `/projects/{org}/{project}/issues/` übernimmt
   `statusDetails`; der Org-Einzel-Endpunkt `/organizations/{org}/issues/{id}/`
   verwirft sie und resolvt „im aktuellen Release“ (Antwort trägt dann
   `statusDetails.inRelease`, am 28.11.2026 an #429/VIVID-5Q beobachtet,
   getsentry/sentry#66422). Ein bereits geschlossenes Issue nimmt Sentry
   ebenfalls nicht an. Der Guard liest den Zustand deshalb **zuerst** (GET je
   ID), öffnet nur ein geschlossenes Issue und prüft nach jedem PUT den
   zurückgemeldeten Status; scheitert der Versuch, stellt er den vorherigen
   Zustand wieder her (geschlossen: `resolved`, offen: `unresolved`) und
   meldet FEHLER — ein Lauf endet nie mit einem Issue, das er selbst geöffnet
   hat. Ein geschlossenes Issue mit Anker erreicht diesen Pfad nie: es gilt
   schon als erledigt. Den Ergebniszustand zeigt
   `GET /issues/{id}/` als `status: resolved` mit `statusDetails.inRelease`
   (zuletzt gesehene Version); `inNextRelease` steht nur in der PUT-Antwort,
   nicht im GET. Genau diesen Anker liest der Guard als erledigt.

   **Schutzwirkung (Sentry-Quelle `GroupResolution.has_resolution`,
   28.11.2026):** Ein Event öffnet die Gruppe nur, wenn es aus einer
   *neueren* Release kommt als der aufgelösten; ältere bleiben still.
   „Resolved in next release" hält dafür `current_release_version` fest
   (semver: die größte Release des Projekts, sonst die zuletzt beobachtete
   Release des Issues) und vergleicht `current >= event`; der gespeicherte
   Wert ist damit immer eine echte Projekt-Release.

   **Expliziter Anker — geprüft und verworfen:** `statusDetails.inRelease`
   (z. B. `0.5.52-beta`) nimmt die API an, hilft hier aber nicht: Sentry löst
   den Wert als Release des Projekts auf, und `0.5.52-beta` existiert nicht
   (Releases heißen `com.vivid@0.5.51-beta+5512`, Release-Liste 28.11.2026).
   Zudem vergleicht Sentry ohne Paketnamen — `com.vivid.debug@1.0+1` zählt als
   `1.0+1` und ist damit *neuer* als jeder `0.5.x`-Anker, ein Event aus dem
   alten Debug-Build würde die Gruppe wieder öffnen. Die inNextRelease-
   Auflösung setzt den Anker dagegen selbst auf eine reale Release.

   **In der CI (der Weg mit Schreib-Token):**
   `gh workflow run automation-sentry-resolve.yml -f ids=7822620409,7822620394`
   — der Workflow ruft denselben Guard mit `--ids` auf (optional
   `-f dry_run=true`). Genau dieser Modus ist für Befunde gedacht, die **nicht**
   „in der nächsten Version behoben", sondern als erwarteter Betriebszustand
   geschlossen werden: er setzt `{"status":"resolved"}` **ohne**
   `inNextRelease`, damit ein erneutes Auftreten die Gruppe wieder öffnet.

5. **Sentry-Ebene und GitHub-Ebene sind getrennt, aber der Watchdog zieht
   GitHub nach.** Der Resolve-Guard liest und schreibt ausschließlich die
   Sentry-API (kein `gh issue close`). Der stündliche Sentry-Watchdog
   (`scripts/check_sentry_issues.sh`) schließt dagegen offene GitHub-Issues
   mit Dedup-Marker automatisch, sobald alle verknüpften Sentry-Gruppen
   `resolved` oder `ignored` sind (Details: `docs/sentry-issues.md` §3 und §5
   Punkt 6). Das Kamera-Sammel-Issue schließt nur, wenn alle Body- und
   Kommentar-Marker erledigt sind. Ablauf beim Release-Schnitt daher:
   Sentry-Issue(s) per Bulk-PUT (Punkt 4) auf `resolved/inNextRelease`
   setzen oder als erwarteten Betriebszustand schließen → der nächste
   Watchdog-Lauf schließt das GitHub-Issue automatisch. Manuelles Schließen
   bleibt möglich; ein wieder geöffnetes Issue wird erneut geschlossen,
   solange Sentry die Gruppe als `resolved`/`ignored` meldet.

Lokal testen (Offline-Fixtures):

```bash
bash scripts/test_sentry_resolve.sh      # R1–R34, kein Netz
bash scripts/test_distribution_stable.sh # D14-Verträge des Workflow-Steps
bash scripts/check_sentry_resolve.sh --version v0.6.0-beta --dry-run   # nur anzeigen
bash scripts/check_sentry_resolve.sh --version v0.6.0-beta             # echt resolven
```

Verdicts: `OK: N Issue(s) als resolved (inNextRelease) markiert` / `OK: 0 Issues
mit Tag fix-release:…` (nichts zu tun) / `SKIP` (kein Token, HTTP 401/403/
Netzwerk/unerwarteter Status — bewusst **kein** Gate-Blocker: der Workflow-Step
läuft `continue-on-error`, ein Sentry-Ausfall blockiert die Distribution nie) /
`FEHLER` (unverständliche API-Antwort oder falscher Aufruf, exit 1).

**Token (`SENTRY_RESOLVE_TOKEN`):** eigener User-Token (gleiche UI wie Abschnitt
1, <https://sentry.io/settings/account/api/auth-tokens/>) mit Scopes
`project:write` **und** `project:read`, Ablauf 30 Tage. Lokal ablegen als Zeile
`resolve.token=…` in der gitignoreden `sentry.properties` (nicht `auth.token`
überschreiben). Quellen-Reihenfolge: `SENTRY_RESOLVE_TOKEN` → `resolve.token` →
`stats.token` → `auth.token` (die beiden Lese-Fallbacks liefern beim PUT 403 →
SKIP mit `project:write`-Hinweis). Für CI einmalig hinterlegen:

```bash
gh secret set SENTRY_RESOLVE_TOKEN --body sntrys_…
```

Die Distribution läuft ohne das Secret unverändert (der Guard fällt auf SKIP
zurück); das Issue-Tag-Contract bleibt dokumentiert und der Step ist im
Pre-Push-Gate offline abgesichert (`test_sentry_resolve.sh` R1–R11).

## 7. Release-Gesundheitsgate nach jedem Release

`scripts/check_release_health.sh` prüft nach jedem Release die Gesundheit der
Standard-Builds gegen eine Baseline und warnt bei Verschlechterung. Der
Workflow `.github/workflows/automation-release-health.yml` startet per
`release: published`, alle 6 Stunden per Cron und per `workflow_dispatch`.
Releases, die die Pipeline mit `GITHUB_TOKEN` anlegt, feuern kein
`release: published` (dokumentierte GitHub-Limitation) — der 6h-Cron deckt
sie ab, ohne im Release-Job zu warten.

### Prüfenster und Zuordnung

- Gemessen ab `published_at` des GitHub-Releases: **nightly** nur **24h**,
  **alpha/beta/rc/stable** **24h und 72h**. Fällig ist ein Fenster im
  6h-Raster (`RELEASE_HEALTH_CRON_SLACK_H`, Default 6). `--release TAG`
  prüft gezielt (manueller Dispatch), `--window auto|24h|72h` erzwingt ein
  Fenster.
- Sentry-Release = `com.vivid@<versionName>+<versionCode>`, gelesen aus
  `output-metadata.json` des Releases (Fallback: Tag/Title mit derselben
  versionCode-Formel wie `fastlane/release_safety.rb`). Der rollierende
  nightly-Tag wird nicht verwendet. Nur `environment=production` und
  Projekt `privat-jb/vivid` — FOSS/Debug liefern keine Daten (FOSS hat kein
  Sentry, Debug ist `development`).

### Schwellenwerte (Startwerte, per Env überschreibbar)

| Prüfung | WARN wenn | Env |
|---|---|---|
| Crash-freie Rate (Sessions) | `< 99.0 %` oder Abfall `>= 0.5 pp` vs. Baseline | `RELEASE_HEALTH_CRASH_FREE_MIN`, `RELEASE_HEALTH_CRASH_FREE_DROP_PP` |
| ANR-Rate (`anr_rate()`) | `> 1.0 %` oder Anstieg `>= 0.5 pp` vs. Baseline | `RELEASE_HEALTH_ANR_MAX`, `RELEASE_HEALTH_ANR_RISE_PP` |
| Aktive unresolved Crash-Gruppen | `> Baseline + 2` | `RELEASE_HEALTH_GROUPS_DELTA_MAX` |
| Neue fatale unresolved Gruppe | `firstRelease == Release` und `level: fatal` | – |
| Neue nicht-fatale unresolved Gruppen | `firstRelease == Release` und `level != fatal` | – |
| Mindestdaten | `< 100 Sessions` → SKIP (keine Aussage) | `RELEASE_HEALTH_MIN_SESSIONS` |

- **Baseline:** Median der letzten 3 vergleichbaren Releases **desselben
  Kanals** vor dem Ziel-Release (mit genug Sessions); kein Kanal-Mix. Ohne
  Vergleichsrelease: 7 Tage vor Publish als Fallback.
- **Aktive Gruppen:** unresolved Issues, deren `firstRelease` oder
  `lastRelease` das Release ist. **Neu:** `firstRelease == Release`; zählt
  unresolved Gruppen mit `level: fatal` (`new_fatal_group`) und nicht-fatale
  Gruppen (`new_nonfatal_group`).
- **ANR:** Die Sessions-API führt `anr_rate()` nur im Metrics-Backend. Antwortet
  sie mit HTTP 400, wiederholt der Guard die Abfrage ohne `anr_rate()` und
  vermerkt `anr_unavailable_http400` (kein WARN, Crash-/Gruppen-Check läuft
  weiter).

### Verdicts und Pilotmodus

- **OK** / **WARN** (exit 0, kein Release-Blocker) / **SKIP** (neutral:
  Token, Netz, zu wenige Sessions, noch nicht fällig) / **FEHLER** (exit 1:
  unlesbare API-Antwort).
- **Pilotmodus ist Default (read-only):** Der Workflow legt keine
  GitHub-Issues an, kommentiert oder schließt sie nicht. Freischalten nach
  der Pilotphase:

  ```bash
  gh variable set RELEASE_HEALTH_PILOT --body false
  ```

  Oder pro Dispatch `pilot=false`. Ohne Pilotmodus: WARN öffnet genau EIN
  Issue pro Release (Marker `<!-- release-health:<tag> -->`, Label `ops`,
  englischer Text); ein späteres OK für dasselbe Release schließt es. Ein
  neues Release schließt ältere Issues nicht. Fehler/Config-SKIPs nutzen
  `<!-- release-health-config -->`.

### Token

- Bevorzugt `SENTRY_STATS_TOKEN` (bestehender Lese-Token, braucht für die
  Sessions-API `project:read` + `org:read`); Fallback
  `SENTRY_RELEASE_HEALTH_TOKEN` (dediziert, gleiche Scopes, 30 Tage) oder
  lokal `stats.token` in `sentry.properties`. **Niemals** `SENTRY_AUTH_TOKEN`
  (Mapping-Upload, `org:ci`, keine Lesescopes). `--print-token-source` nennt
  nur die Quelle, nie den Token.
## 8. Mapping-Check nach jedem Release

Der Mapping-Upload läuft im Release-Build über das Sentry-Gradle-Plugin. Ob er
wirklich angekommen ist, prüft `scripts/check_sentry_mapping_release.sh`
automatisch am **veröffentlichten** Standard-APK:

1. APK-Asset `app-standard-release.apk` aus dem GitHub-Release laden (oder
   lokale Datei per `--apk`).
2. `assets/sentry-debug-meta.properties` lesen und alle
   `io.sentry.ProguardUuids` extrahieren (kommagetrennt möglich).
3. Pro UUID `GET /api/0/projects/<org>/<project>/files/dsyms/?debug_id=<uuid>`
   abfragen und eine Debug-Datei mit passender `uuid`/`debugId` und
   `symbolType=proguard` verlangen. Der Release-Datensatz selbst trägt keine
   Datei; die Verknüpfung läuft über die UUID.

### Trigger und Zeitfenster

`automation-sentry-mapping.yml` läuft:

- bei `release: published` (manuelle/UI-Releases),
- stündlich (`41 * * * *`) und prüft dann nicht-Draft-Releases aus den letzten
  24 Stunden mit `app-standard-release.apk` (findet per `GITHUB_TOKEN`
  erstellte Nightly-/Pipeline-Releases innerhalb einer Stunde),
- per `workflow_dispatch` mit optionalem `release`-Tag (auch ältere Releases).

### Verdicts und Issues

- **OK**: alle UUIDs aus dem APK sind in Sentry als ProGuard-Debug-Datei
  vorhanden. Ein offenes FAIL-Issue desselben Releases wird kommentiert und
  geschlossen.
- **FAIL** (exit 1, Job rot): UUID fehlt/ist ungültig, APK hat keine
  Debug-Metadaten, oder Sentry hat die UUID nicht als `proguard`-Datei. Pro
  Release entsteht genau ein Issue mit Marker
  `<!-- sentry-mapping:<tag> -->` und Label `ops`; weitere Läufe kommentieren
  es nicht erneut.
- **SKIP** (exit 0): fehlender/abgelaufener Token, fehlende Rechte, Netzwerk
  oder unbekanntes Release. Konfigurations-SKIPs halten das Issue
  `<!-- sentry-mapping-config -->` offen; ein sauberer Lauf schließt es.
- **FEHLER** (exit 1): API-Format geändert oder Bedienfehler.

### Token

Reihenfolge: `SENTRY_MAPPING_CHECK_TOKEN` (optional, dediziert) →
`SENTRY_STATS_TOKEN` → `SENTRY_RELEASE_HEALTH_TOKEN` → lokal `stats.token` in
`sentry.properties`. `SENTRY_AUTH_TOKEN` (Upload-Token, `org:ci`) wird vom
Workflow bewusst nicht verwendet; die getrennten Tokens und Scopes bleiben
erhalten. `--print-token-source` nennt nur die Quelle, nie den Token.

### Lokal testen und prüfen

```bash
bash scripts/test_release_health.sh           # H1–H19, Offline-Fixtures
bash scripts/test_release_health_workflow.sh  # W1–W10, Workflow-Struktur
bash scripts/check_release_health.sh --release v0.5.51-beta --window 24h --pilot
bash scripts/check_release_health.sh --print-token-source
```

Die Selbsttests prüfen zusätzlich den Ausführungsmodus **im Git-Index** (`100755`):
Windows-Checkouts setzen das Datei-Bit unabhängig vom Index, deshalb muss beim Anlegen
neuer Skripte `git update-index --chmod=+x <datei>` mitgepflegt werden — sonst scheitert
H1/W1 erst auf dem Linux-CI-Runner.

Fixture-Modus: `SENTRY_RELEASE_HEALTH_FIXTURE=<dir>` mit `releases.json`,
`project.json`, `issues.json`, `sessions_<sentryrelease>_<window>.json`,
optional `sessions_fallback_<window>.json`, `metadata_<tag>.json` und den
Statusmarkern `sessions_status` (HTTP-Code, Default 200) sowie
`sessions_anr_400`. Zeitpunkt deterministisch über
`SENTRY_RELEASE_HEALTH_NOW`. Das Skript ruft Python nur in drei Phasen auf
(Plan, Metadaten, Auswertung); Bash holt die Rohdaten per `curl` bzw. aus
der Fixture.

### Geprüfte offene Punkte (Stand 18.12.2026)

- **Live-Datenprobe:** Der lokale `issues.token` war abgelaufen (HTTP 403 auf
  Sessions-/Issues-/Release-Endpunkt); ein Live-Lauf gegen echte Sessions-Daten
  steht daher noch aus. Die Fixtures nutzen die dokumentierten Antwortformen
  (`groups[].totals` mit `crash_free_rate(session)`, `sum(session)`,
  `anr_rate()`); der erste Pilotlauf bestätigt sie gegen echte Daten.
- **API-Felder:** `crash_free_rate(session)` und `sum(session)` sind im
  Sessions-Endpunkt dokumentiert; `anr_rate()` ist feature-flagged und nur im
  Metrics-Backend verfügbar (400-Fallback oben). Issue-Felder `firstRelease`/
  `lastRelease`/`level`/`status` sind in der Issue-Liste dokumentiert; die
  Filterung läuft clientseitig, um die Suchgrammatik nicht vorauszusetzen.
- **Opt-out und Sessions (geschlossen, 18.12.2026):** Sentry Android hat
  `enableAutoSessionTracking` per Default `true`, und `beforeSend` sieht keine
  Session-Envelopes; `enableAutoSessionTracking` wird zudem nur beim Init vom
  Lifecycle-Watcher gelesen und taugt nicht für den Live-Toggle. Deshalb hängt
  `VividApplication` jetzt zusätzlich den Transport-Wrapper
  `SentryOptOutTransportFactory` (`SentrySessionOptOut.kt`) vor den
  SDK-Transport: Bei deaktivierten Fehlerberichten wird jede Session-Envelope
  **live pro Envelope** verworfen, bevor sie Queue oder Netzwerk erreicht —
  auch automatisch gestartete Vordergrund-/Crash-Sessions. Events
  (`beforeSend`) und Replays (`beforeSendReplay`) bleiben wie bisher gefiltert;
  bei aktivierten Fehlerberichten liefern Sessions unverändert Daten für
  Crash-freie Rate und ANR. Abgesichert durch `SentryOptOutTest` mit echten
  `SentryEnvelope`-Objekten (`SentryItemType.Session`) und Umschalten zur
  Laufzeit.

### Mapping-Release-Nachweis lokal testen und prüfen

```bash
bash scripts/test_sentry_mapping_release.sh           # M1–M20, Offline-Fixtures
bash scripts/test_sentry_mapping_release_workflow.sh  # W1–W10, Workflow-Struktur
bash scripts/check_sentry_mapping_release.sh --print-token-source
SENTRY_STATS_TOKEN=sntrys_… bash scripts/check_sentry_mapping_release.sh --release nightly-20261218-120850
bash scripts/check_sentry_mapping_release.sh --release v0.5.51-beta --apk app-standard-release.apk
```

Fixture-Modus: `SENTRY_MAPPING_FIXTURE=<dir>` mit `releases.json`,
`apks/<tag>.apk`, `debug_files.json` und optional `debug_files_status`
(HTTP-Code, Default 200); Zeitpunkt über `SENTRY_MAPPING_NOW`. Der
Offline-Selbsttest deckt OK, fehlende UUID, falschen `symbolType`, fehlende
Debug-Metadaten, ungültige UUID, mehrere UUIDs, Status-SKIPs und API-Formatfehler
ab. Die Grenze: Der Check belegt die **Anwesenheit** der Debug-Datei zur
APK-UUID, nicht die inhaltliche Gleichheit mit dem `mapping.txt`-Asset.

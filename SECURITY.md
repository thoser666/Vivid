# Security Policy

## Supported Versions

| Version | Supported          |
| ------- | ------------------ |
| 0.5.x   | :white_check_mark: |
| 0.4.x   | :white_check_mark: |
| < 0.4   | :x:                |

## Reporting a Vulnerability

If you discover a security vulnerability in Vivid, please report it responsibly.

**Do not open a public issue.** Instead, please email [vivid.security@proton.me](mailto:vivid.security@proton.me) with:

- A description of the vulnerability
- Steps to reproduce
- Potential impact
- Suggested fix (if any)

### What to expect

- **Acknowledgment** within 48 hours
- **Initial assessment** within 1 week
- **Fix or mitigation** for confirmed vulnerabilities will be prioritized
- You will be credited in the release notes (unless you prefer to remain anonymous)

### Scope

Vivid is an open-source IRL streaming app. Security issues particularly relevant to:

- **Stream keys and OAuth tokens** — must never be logged or exposed
- **Network communications** — RTMPS/TLS enforcement
- **Chat bot credentials** — bot OAuth tokens, LLM API keys
- **Remote control** — LAN-based web remote (no external exposure intended)
- **Location data** — GPS coordinates used for the text/info widget
- **Error reporting** — Sentry telemetry and opt-out behavior
- **Log data** — In-App-Log redaction and retention

### Out of scope

- Social engineering attacks
- Issues requiring physical access to the user's device
- Vulnerabilities in third-party dependencies (report these upstream)

---

## 🔒 Security Measures (Stand 2026-09-02)

### Sentry Error Reporting — Härtung

| Maßnahme | Status | Detail |
|----------|--------|--------|
| **Manual Init** | ✅ | Auto-Init im Manifest deaktiviert; `SentryAndroid.init()` in `VividApplication` |
| **DataCollection deaktiviert** | ✅ | Expliziter `options.dataCollection`-Block: User-Info, Cookies, URL-Query-Parameter, HTTP-Bodies/-Headers, DB-Abfragen, Dateipfade und GraphQL aus — keine IP-Adresse, kein Gerätename (ersetzt die abgekündigte `sendDefaultPii`-Option) |
| **beforeSend Opt-out** | ✅ | `applySentryOptOut()` verwirft alle Events wenn Nutzer das Toggle in Settings ausschaltet; live gelesen pro Event |
| **Session-Opt-out** | ✅ | `SentryOptOutTransportFactory` (`SentrySessionOptOut.kt`) verwirft Session-Envelopes bei deaktivierten Fehlerberichten live pro Envelope, bevor sie den SDK-Transport erreichen |
| **FOSS-Build deaktiviert Sentry** | ✅ | `BuildConfig.FOSS_BUILD=true` → kein Sentry-Init, kein Tracking, kein Telemetry (F-Droid-Konformität) |
| **Nur Release-Builds senden** | ✅ | `BuildConfig.DEBUG` und Safe-Mode initialisieren Sentry nicht; nur `standardRelease`/`playRelease` senden (Guard P6, `docs/sentry-issues.md` §5.30, Entscheid zu #595/#608) |
| **Screenshot-Attach deaktiviert** | ✅ | `attachScreenshot=false` — keine Bildschirmfotos in Crash-Reports |
| **Mapping-Check in CI** | ✅ | `check_sentry_optout_mapping.sh` beweist per R8-Mapping, dass die Opt-out-Logik im Release-Build enthalten ist (Pre-Push-Gate + Fastlane-CI) |
| **Datenschutz-Guard in CI** | ✅ | `check_sentry_privacy.sh` pinnt die explizite DataCollection (alle Kategorien aus, keine `sendDefaultPii`-Zuweisung), keine Screenshots (`attach-screenshot=false`), Error-only-Replay-Raten (1.0/0.0), den Session-Opt-out-Wrapper und das Debug-Gate der Sentry-Init (Pre-Push-Gate + CI); Offline-Selbsttest `test_sentry_privacy.sh` (T1–T23) |

### Log-Redactor (In-App-Logs)

Der `LogRedactor` schwärzt sensible Werte **bevor** sie in den `LogBuffer` gelangen. Betroffene Muster:

| Muster | Beispiel | Ergebnis |
|--------|----------|----------|
| `key=value` | `stream_key=abc123` | `stream_key=***` |
| `password=…` | `password=hunter2` | `password=***` |
| `token=…` | `token=xyz789` | `token=***` |
| `Bearer <token>` | `Bearer eyJhbG...` | `Bearer ***` |
| `user:pass@host` | `rtmp://user:secret@host` | `rtmp://***@host` |
| Lange Hex-Werte (≥32) | `deadbeef…` (32+ Zeichen) | `***` |

**Anwendung:** Jeder `Timber.d()`/`Timber.e()`-Aufruf wird automatisch durch `LogBufferTree` vor dem Speichern geschwärzt. Der `/logs`-Endpoint der Web-Remote-Control liefert ausschließlich geschwärzte Einträge.

### CI/CD Security Scanning

| Tool | Status | Scope |
|------|--------|-------|
| **CodeQL** | ✅ aktiv | Kotlin/Java-Codebasis, `security-extended` + `security-and-quality`, wöchentlich + pro Push. Trace-Build auf Kotlin 2.4.10 gepinnt, bis ein CodeQL-Bundle die 2.4.20-Extraktion ausliefert (github/codeql#22404) |
| **Dependabot** | ✅ aktiv | Gradle-Dependencies + GitHub Actions, gruppiert nach Kategorie |
| **DeepSource** | ✅ aktiv | Statische Kotlin-Analyse (advisory, Major/Critical blockierend) |
| **Secret-Guard** | ✅ im Pre-Push | Prüft auf ungeschützte Keystores und Klartext-Secrets |
| **SHA-Pinning** | ✅ | Alle GitHub-Actions auf immutable SHAs gepinnt (Snyk-Setup ausgenommen: offizielles `snyk/actions/setup@v1.0.0`, da Snyk die Legacy-Gradle-Images abgekündigt hat) |

### Snyk-CLI-Migration

Der Workflow `.github/workflows/security-snyk.yml` verwendet seit September 2026 nicht mehr die abgekündigte `snyk/actions/gradle-jdk17`-Docker-Action. Stattdessen werden JDK 17, `snyk/actions/setup@v1.0.0` und die Snyk-CLI direkt verwendet. Die CLI erhält gültige Verzeichnisnamen (`build,.gradle`) statt eines nicht unterstützten Glob-Musters. Test und Monitor haben jeweils ein 20-Minuten-Timeout; SARIF wird nur hochgeladen, wenn die CLI tatsächlich eine Datei erzeugt. Der Offline-Guard `scripts/test_snyk_workflow.sh` prüft diese Vorgaben.
### Snyk-Policy: rubyzip-Ignore (bewusste Risikoentscheidung)

Seit September 2026 meldet Snyk **SNYK-RUBY-RUBYZIP-19666145** (Directory Traversal in `Zip::Entry#extract`, High Severity) für `rubyzip 2.4.1`, das über `fastlane 2.237.0` in der Release-Pipeline läuft. Bewertung:

- **Kein CVE/GHSA:** OSV listet für rubyzip nur die Alt-CVEs 2017–2019; die Meldung ist Snyk-eigene Research ohne öffentliche Koordinierung.
- **Fix unerreichbar:** fastlane pinnt `rubyzip >= 2.0.0, < 3.0.0` (auch das neueste fastlane 2.239.0); gepatcht ist erst rubyzip 3.4.0+. Ein Fork von fastlane wäre unverhältnismäßig.
- **Kein Produkt-Risiko:** rubyzip läuft ausschließlich pipeline-seitig in fastlane und verpackt/entpackt nur von der Pipeline selbst erzeugte Archive (Release-APK/AAB) — keine Angreifer-kontrollierten Zip-Pfade, nichts davon landet im APK.

Entscheidung: sanktionierter Policy-Ignore in `.snyk` (reason + 90-Tage-Expiry 2026-12-10) statt unsanierter Constraint-Override-Versuche. Der Workflow übergibt die Policy an `snyk test` UND `snyk monitor` explizit per `--policy-path="$GITHUB_WORKSPACE/.snyk"` (unter `--all-projects` sonst nicht wirksam).

Absicherung gegen Verrottung durch `scripts/check_snyk_policy.sh` (Teil des Pre-Push-Gates):

1. Jeder Ignore braucht einen reason (>= 40 Zeichen) und zukünftiges `expires`.
2. Abgelaufene Einträge brechen das Gate — bewusste Reassess-Pflicht.
3. Fehlende `--policy-path`-Verdrahtung (test ODER monitor) bricht das Gate.
4. `patch:`-Direktiven sind verboten (nicht committbare Artefakte).
5. Fix-Status: Löst ein Ruby-Gem, dessen Name aus der Advisory-ID folgt (`SNYK-RUBY-RUBYZIP…` → `rubyzip`), in `Gemfile.lock` bereits eine Version ab dem Fix auf, bricht das Gate — der Eintrag schützt dann nichts mehr. Ein Gem ohne hinterlegte Fix-Version oder ohne Lock-Zeile wird gewarnt; eine fehlende Lock-Datei bricht ab, damit ein falscher Pfad nicht wie ein geprüfter Status aussieht. Anlass: der rubyzip-Ignore blieb bis 2026-12-12 in der Policy, obwohl `fastlane 2.240.1` längst `rubyzip 3.7.0` auflöste (Fix ab 3.4.0). Der frühere Online-Check (rubygems-Abfrage nach dem fastlane-Constraint) ist am selben Tag entfallen: ohne rubyzip-Ignore gibt es nichts mehr zu warnen, und er kostete jedem Gate-Lauf eine Netzabfrage.

Selbsttest: `scripts/test_snyk_policy.sh` (15 Szenarien, offline).

### Suppressions-Register

Alle Security-Suppressions (Snyk-Ignores, dismissed Code-Scanning-/Dependabot-Alerts, NOSONAR-Kommentare, Scorecard-Annotationen) sind zentral im **[Suppressions-Register](docs/security-suppressions.md)** erfasst — jeweils mit Begründung, Verantwortlichem und Prüfbis-Datum. Der Guard `scripts/check_suppressions_register.sh` (Teil des Pre-Push-Gates) blockiert Pushes bei abgelaufenen Prüffristen, undokumentierten Dismissals oder unbegründeten NOSONAR-Kommentaren. Neue Suppressionen werden **zuerst im Register** eingetragen, dann in der Quelle gesetzt.

### Workflow-Härtung (Code-Scanning-Alerts)

Die Code-Scanning-/Scorecard-Fundstellen zu GitHub-Workflows sind seit September 2026 im Quelltext behoben:

- **Least-Privilege-Permissions:** Workflows mit Schreibrechten definieren `permissions: {}` auf Top-Level (alles verweigert) und vergeben die benötigten Rechte (`contents: write`, `security-events: write`, `pull-requests: write`) nur in dem Job, der sie braucht.
- **Keine PR-Titel-Interpolation:** Der Dependabot-Auto-Merge-Workflow übergibt den PR-Titel als Step-Environment (`PR_TITLE: ${{ github.event.pull_request.title }}`) und verarbeitet ihn ausschließlich als quoted Shell-Variable — kein direktes `${{ }}`-Interpolieren in Shell-Strings (Script-Injection-Risiko).
- **Regressions-Schutz:** `scripts/test_workflow_security.sh` (Teil des Pre-Push-Gates) prüft beide Vorgaben offline und verhindert das Wiedereinchecken unsicherer Muster.

**Scorecard-Alert-Abgleich (03.09.2026):** Nach dem Hardenings-Push wurden die 9 TokenPermissions-Alerts und der kritische PR-Titel-Injection-Alert durch die frische Scorecard-Analyse automatisch geschlossen. Zusätzlich behoben: `security-scorecard.yml` triggerte auf `master` statt auf dem Default-Branch `develop` (Alerts konnten nie refreshen) und `snyk/actions/setup` ist jetzt SHA-gepinnt (`9adf32b`, verifiziert). Die drei Kotlin-Compiler-Fehlalarme (`tmp0_other_with_cast`, `$stable`-Shadowing) wurden als False Positive dismissiert — dokumentiert im Alert-Kommentar.

Verbleibende Scorecard-Hinweise (Repository-Einstellungen bzw. bewusst versionierte Artefakte, kein Anwendungscode):

- **BinaryArtifacts (#34–#40):** F-Droid-Index-JARs (`docs/fdroid/{repo,archive}`) und der Gradle-Wrapper sind erforderliche, absichtlich versionierte Artefakte. **Kontextiert (03.09.2026):** `.github/scorecard.yml` mit Maintainer-Annotations — F-Droid-JARs `not-applicable` (signierte Distributions-Indizes an clientfixen URLs) + `remediated` (reproduzieller PR-basierter Rebuild, Client-seitige Signaturprüfung), Wrapper-JAR `not-supported` (Checksummen-DB-Validierung in CI, von Scorecard nicht erkennbar), Fuzzing `not-applicable` (keine Scorecard-erkannte Fuzzer-Kategorie für Kotlin/Android). Zudem läuft der CI-Job „Build & Test“ jetzt vor jedem Gradle-Aufruf `gradle/actions/wrapper-validation` (SHA-gepinnt auf `9c971963…`, v6.3.0): prüft `gradle-wrapper.jar` gegen die offizielle Gradle-Wrapper-Checksummen-DB und schlägt bei unbekannten JARs fehl. Beides ist durch `scripts/test_workflow_security.sh` abgesichert (Annotations-Vokabular, SHA-Pin, Reihenfolge vor erstem `./gradlew`).
- **BranchProtection (#23): ✅ behoben (03.09.2026)** — Branch-Protection auf `develop` erweitert: Required Reviews (1, `dismiss_stale_reviews`, `require_last_push_approval`), Strict Required Checks (`Build & Test`, `Secret Guard`), Required Linear History, Required Conversation Resolution, Force-Push/Deletion verboten. Admins behalten den Bypass (Solo-Maintainer; sonst Deadlock, da PR-Autoren nicht sich selbst approven können).
- **CodeReview (#44): 🚧 teilweise** — Required Reviews sind jetzt aktiv (siehe BranchProtection), aber Scorecard verlangt zusätzlich Branch-Protection auf der Default-Branch plus all-*-/OOO-Reviewer-Konfiguration; der Rest ist Solo-Repo-bedingt offen.
- **Fuzzing (#43), CIIBestPractices (#45):** Prozess-/Einrichtungsthemen, keine Quellcode-Änderungen. Fuzzing ist zusätzlich per Maintainer-Annotation (`.github/scorecard.yml`, `not-applicable`) kontextiert — Scorecard erkennt keine Android/JVM-Fuzzer-Integration. Für das OpenSSF CII Best Practices Badge (Grundlage von #45) gibt es eine vollständige Kriterien-Checkliste in [`docs/cii-best-practices-badge.md`](docs/cii-best-practices-badge.md).
- **Bot-Pushes → PRs:** Direkte `git push` auf `develop` durch Workflows sind durch die Protection unzulässig; `automation-changelog.yml`, `release-pipeline.yml` (Changelog-Schritt) und `deploy-fdroid.yml` erstellen jetzt Branch + PR, gemergt wird manuell (GITHUB_TOKEN-PRs können sich nicht selbst mergen; Solo-Betreuer mergt mit Admin-Bypass).
- **PinnedDependencies (#41–#42, #464): ✅ behoben (03.09.2026)** — `pip install` in deploy-pages/deploy-fdroid ist jetzt SHA-256-verifiziert (`--require-hashes`): markdown `3.10.3` (Wheel-Hash verifiziert) und fdroidserver `2.4.5` mit **kompletter transitiver Closure** in `.github/requirements/fdroidserver-requirements.txt` (67 Pakete, generiert für ubuntu-latest/CPython 3.12; Versionsauswahl respektiert die Constraints der Eltern-Pakete, z. B. `ruamel.yaml<0.17.22`). Der Generator `scripts/gen_fdroid_requirements.py` bewertet Environment-Marker (Linux/CPython 3.12 — schließt Windows/macOS- und 3.6-Backport-Pakete aus), ergänzt manuell dokumentierte Kanten für alte sdists ohne PyPI-Metadaten (`clint → args`) und führt eine Closure-Selbstprüfung aus (fail-loud bei unvollständiger Abdeckung). Der Guard `scripts/test_pip_pinning.sh` (Teil des Pre-Push-Gates) erzwingt die Hash-Pflicht, die Verwendung der Closure-Datei, deren formale Gültigkeit und **Reproduzierbarkeit**: `gen_fdroid_requirements.py --check` vergleicht die committete Datei byte-identisch gegen eine frisch generierte Closure. Die Semantik ist seit dem 30.09.2026 zweistufig: im Push-Kontext (Pre-Push-Gate + CI) **advisory** — Live-PyPI-Drift ist ein Wartungssignal, keine Eigenschaft des Commits, und ein Same-Day-Upstream-Release darf den Push-CI nicht rot machen (Vorfall charset-normalizer 3.5.2 zwischen Regenerierung und CI-Lauf); der wöchentliche automation-pypi-drift-Workflow erkennt den Drift und öffnet den Regenerierungs-PR, dessen Nach-Verifikation mit `PIP_DRIFT_STRICT=1` **fail-closed** läuft. Integrität bleibt überall strikt: die Formalprüfung (jeder Eintrag mit SHA-256) im Guard selbst, die kryptografische Verifikation aller Hashes beim Deploy-`pip install --require-hashes`. Die Closure ist in CI live validiert (Run 33745855828: `pip install --require-hashes` inkl. `clint → args` → `Successfully installed … fdroidserver-2.4.5 …`).

### Transitive Dependency-Härtung

`build.gradle.kts` erzwingt für bekannte transitive Snyk-Fundstellen sichere Patchstände: Netty `4.1.137.Final`, Commons Lang `3.18.0`, Bouncy Castle `1.86` und Guava `33.7.2-jre`. Die Constraints gelten für alle Konfigurationen, einschließlich Android-Test-/Tooling-Abhängigkeiten — sie stehen in `allprojects { resolutionStrategy }` **und** im `buildscript { configurations.classpath }`, weil der Root-Buildscript-Classpath (AGP/Kover/Lint-Tooling) von `allprojects` nicht abgedeckt wird. `scripts/test_dependency_security_constraints.sh` schützt beide Blöcke gegen versehentliches Entfernen (block-scharf, fail-closed).

### Netzwerk-Sicherheit (Cleartext blockiert)

`app/src/main/res/xml/network_security_config.xml` setzt `cleartextTrafficPermitted="false"` für den Base-Config — Cleartext-HTTP ist damit auf **allen** Android-Versionen explizit blockiert (auf API < 28 war er implizit erlaubt; das Manifest-Attribut `android:networkSecurityConfig` verweist darauf). Die Sperre trifft den Java-HTTP-Stack: Der RTMP/RTMPS-Stream läuft über RootEncoders eigene Sockets und der OBS-Steuerungs-Client (`ws://<ip>:4455`) über Ktor-CIO-WebSockets — beide mit echten Sockets außerhalb dieser Policy (Issue #226: `ws://` zu IP-Hosts fällt sonst unter die CLEARTEXT-Sperre; OBS im eigenen LAN ist gewollt und kein HTTP-Cleartext-Fall). Alle HTTP-APIs (Twitch, Sentry, GitHub, Emote-CDNs) nutzen ausschließlich HTTPS; Chat-WebSockets (Twitch/Kick) nutzen `wss://`. Hintergrund: SonarCloud-Security-Hotspot `xml:S5332` („usesCleartextTraffic implicitly enabled for older Android versions").

### F-Droid / FOSS-Build

Der `foss`-Flavor (`com.vivid.foss`) ist vollständig frei von proprietärem Tracking:

- ✅ **Kein Sentry** — kein Error-Reporting, kein Telemetry
- ✅ **Keine Analytics** — keine Nutzungsstatistiken
- ✅ **Open-Source-only Dependencies** — alle Abhängigkeiten sind OSI-zertifiziert
- ✅ **Eigener Repo-Server** — `https://thoser666.github.io/Vivid/fdroid/repo` (letzte 5 Versionen) plus Archiv `https://thoser666.github.io/Vivid/fdroid/archive` (alle älteren Versionen)

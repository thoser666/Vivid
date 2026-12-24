# Security-Suppressions-Register

> **Zweck:** Dieses Register ist die zentrale, versionskontrollierte Übersicht **aller** Security-Suppressions in Vivid — also aller Stellen, an denen ein Sicherheitstool ein Finding meldet (oder gemeldet hätte) und wir es bewusst nicht als Code-Fix behandeln. Jeder Eintrag braucht eine **Begründung**, einen **Verantwortlichen** und ein **Prüfbis-Datum**; abgelaufene Einträge blockieren das Pre-Push-Gate (siehe [Review-Prozess](#review-prozess)).

> **English:** This register is the single source of truth for every security suppression in Vivid — each entry documents why a finding is accepted instead of fixed, who owns it, and when it must be re-reviewed. Expired entries fail the pre-push gate (`scripts/check_suppressions_register.sh`).

**Stand der Registerdaten:** 2026-12-21 · **Letzte Vollprüfung:** 2026-09-11 (Guard `check_suppressions_register.sh` gegen Live-APIs verifiziert)

<!-- review-dates
Maschinenlesbare Prüffristen — geparst von scripts/check_suppressions_register.sh.
Format pro Zeile: JJJJ-MM-TT Beschreibung. Abgelaufene Daten schlagen beim Gate an.
-->

<!-- review-dates-data
2027-04-29 PR #338: JavaScript-Browser-Widgets (#545, vormals #540) und Android-7-Vibrations-Fallback (#544), Maintainer-Review ausstehend
2027-03-01 Snyk-Ignore conscrypt (SNYK-JAVA-ORGCONSCRYPT-23051945): Re-Assessment, falls Robolectric conscrypt >= 2.10.0 zieht oder eine App-Runtime-Abhängigkeit entsteht
2027-03-11 Snyk-Ignore jaxb-core (SNYK-JAVA-ORGGLASSFISHJAXB-20883142): Re-Assessment, sobald eine jaxb-core-Version den XXE-Fix CVE-2026-92877 veröffentlicht
2027-03-11 Halbjährlicher Review: Code-Scanning-Dismissals, Dependabot-Dismissals, NOSONAR-Stellen, Scorecard-Annotationen
2027-06-12 Code-Scanning-Dismissals aus PR #522 (#566/#567): minSdk-24-Fallback und Namens-Note erneut prüfen
-->

---

## Übersicht nach Quelle

| Quelle | Suppressions-Mechanismus | Aktive Einträge | Automatisierte Prüfung |
|---|---|---|---|
| Snyk | `.snyk`-Policy (Ignore mit reason + expiry) | 2 | `check_snyk_policy.sh` (Pre-Push-Gate) |
| GitHub Code Scanning (CodeQL) | Alert-Dismissal (false positive / won't fix) + Query-Ausschluss in der Config | 24 Dismissals + 1 Query-Ausschluss | monatlicher Review-Workflow (Issue-Automat) + halbjährlicher Termin in diesem Register |
| GitHub Dependabot | Alert-Dismissal (`tolerable_risk`) | 4 (#14/#16/#26/#27 — davon 1 obsolet: #26, Graph ≥ Fix) — 5 der vormals 9 wurden durch Fixes geschlossen (#19/#20 via BC-Buildscript-Pin 1.85 am 20.09., #62/#64/#65 via Networking-Group-Bump #185 am 21.09.) | Einzel-Review 2026-09-11 (Ist-Versionen + Scope-Nachweis im Register) + monatlicher Review-Workflow |
| SonarCloud | `// NOSONAR`-Kommentare (S5332) | 3 (an 1 Stelle) | SonarCloud markiert Zeile; Review-Kontext hier |
| OpenSSF Scorecard | `.github/scorecard.yml`-Annotationen | 3 Check-Blöcke | Scorecard-Viewer zeigt Begründung neben dem Finding |
| Secret Scanning | GitHub Secret Scanning + Push Protection aktiv (seit 2026-12-21); Non-Provider Patterns und Validity Checks noch offen (deaktiviert) | 0 | GitHub Secret-Scanning-Alerts; kein Suppressionsmechanismus im Register |

**Regel:** Eine Suppression ist nur legitim, wenn sie (a) in diesem Register steht, (b) eine prüfbare Begründung hat und (c) ein Prüfbis-Datum trägt. „Damit CI grün wird" ist keine Begründung.

### Secret Scanning: Status und manuelle Schritte für optionale Funktionen

`thoser666/Vivid` ist ein öffentliches Repository eines persönlichen Accounts (`owner.type=User`). **Secret Scanning** und **Push Protection** sind für öffentliche Repositories kostenlos und seit 2026-12-21 aktiviert (`security_and_analysis` = `enabled`).

**Nicht über die API aktivierbar (Stand 2026-12-21):** `secret_scanning_non_provider_patterns` und `secret_scanning_validity_checks` bleiben `disabled`. GitHub bietet beide Funktionen laut [GitHub-Dokumentation](https://docs.github.com/en/code-security/how-tos/secure-your-secrets/detect-secret-leaks/enabling-secret-scanning-for-non-provider-patterns) nur für **organisationseigene Repositories** mit **GitHub Secret Protection** (GitHub Team/Enterprise Cloud) an. Ein `PATCH /repos/thoser666/Vivid` mit diesen Feldern liefert zwar HTTP 200, ändert die Werte aber nicht. Im Security-UI eines persönlichen öffentlichen Repositories gibt es dafür keinen wirksamen Schalter.

**Manuelle Schritte, falls diese Funktionen gewünscht sind:**

1. Das Repository in eine GitHub-Organisation übertragen (oder eine Organisation anlegen) und dort **GitHub Team** mit **GitHub Secret Protection** (bzw. GitHub Advanced Security) lizenzieren.
2. GitHub Secret Protection für das Repository in der Organisation aktivieren.
3. Im Repository unter **Settings → Security and quality → Advanced Security → Secret Protection** bei **Non-provider patterns** und **Validity checks** jeweils **Enable** wählen und **Save changes** klicken.
4. Ergebnis prüfen: `gh api repos/<org>/Vivid --jq '.security_and_analysis'` muss beide Felder als `enabled` zeigen.

---

## 1. Snyk-Policy (`.snyk`)

Maschinell geprüft durch `scripts/check_snyk_policy.sh`: reason (≥ 40 Zeichen), zukünftiges `expires`, `--policy-path`-Verdrahtung in `security-snyk.yml` (test + monitor) und der Fix-Status gegen `Gemfile.lock`. Expires-Ablauf blockiert das Gate. Ebenso blockiert ein Ruby-Ignore, dessen Gem im Lock schon eine Version ab dem Fix auflöst — der Anlass war der rubyzip-Eintrag, der drei Monate über seinen Fix (3.4.0, im Lock seit `fastlane 2.240.1` als 3.7.0) hinauslief. Nicht prüfbare Fälle (Gem fehlt im Lock, keine Fix-Version hinterlegt) melden eine `::warning::`, damit die Lücke sichtbar bleibt. Behebbare Befunde werden gepinnt statt ignoriert: `FastInfoset` steht in `build.gradle.kts` auf 2.1.2 (nur im `androidLintTool`-Classpath), der Ignore ist am 2026-12-12 entfallen. `org.glassfish.jaxb:jaxb-runtime` steht auf 4.0.9 (ebenfalls nur `androidLintTool`, behebt `CVE-2026-12603`); der verbleibende XXE-Befund in `jaxb-core` 4.0.9 (`CVE-2026-92877`, Fix auf master, noch nicht veröffentlicht) ist als befristeter Ignore registriert.

| ID | Paket / Pfad | Severity | Art | Begründung (Kurzfassung) | Expires | Verantwortlich |
|---|---|---|---|---|---|---|

| SNYK-JAVA-ORGCONSCRYPT-23051945 | conscrypt-android 2.8.0 (via Robolectric 4.18.1, test-only) | — | Bekannte Lücke in der Test-Runtime | **Test-only, nicht behebbar:** Robolectric 4.18.1 ist die neueste Version und zieht conscrypt-android 2.8.0; den Fix (>= 2.10.0) liefert sie noch nicht aus. Die Bibliothek liegt nur im Test-Classpath (JVM-Unit-Tests), nie im APK — kein Angreifer-kontrollierter TLS-Pfad im Release. Snyk-PR-Check bleibt dabei grün („No manifest changes“ nur bei reinen `app`-Runtime-Änderungen). | **2027-03-01** | thoser666 |
| SNYK-JAVA-ORGGLASSFISHJAXB-20883142 | org.glassfish.jaxb:jaxb-core 4.0.9 (via AGP lint-gradle 32.5.3, `androidLintTool`) | High | XXE Injection (CVE-2026-92877), noch ohne veröffentlichten Fix | **Build-Tooling, nicht behebbar (Stand 15.12.2026):** Der Pin von `jaxb-runtime` auf 4.0.9 behebt `CVE-2026-12603` (2.3.2 und die 3.0.x-Linie waren je nach Artefakt betroffen), zieht aber `jaxb-core` 4.0.9 mit dieser XXE. Snyk nennt einen Fix auf `master`, der noch nicht veröffentlicht ist; 4.0.9 ist die neueste Version. Das Artefakt hängt nur an AGPs Lint-Tooling (`androidLintTool`, nie im APK), und Lint parst damit AGP-/SDK-Metadaten, kein Angreifer-XML. **Trigger:** Ignore entfernen, sobald eine 4.x-Version den Fix enthält; Pin fallen lassen, sobald AGP selbst eine saubere Linie zieht. | **2027-03-11** | thoser666 |

**Re-Assessment-Trigger (vor dem Datum):** Für FastInfoset gibt es keinen Ignore mehr (seit 2026-12-12): Der Dependency-Pin in `build.gradle.kts` hält `com.sun.xml.fastinfoset:FastInfoset` auf 2.1.2; entfällt der Pin, weil AGP selbst >= 2.1.2 zieht, ist der Befund weiterhin weg — zieht AGP wieder 1.2.x, meldet Snyk erneut und der Pin muss zurück. Für conscrypt: Robolectric zieht conscrypt >= 2.10.0, oder conscrypt landet über eine andere Abhängigkeit im App-Runtime-Classpath → Ignore zurückziehen, Fix bündeln. Für `jaxb-core`: Sobald eine jaxb-core-Version den XXE-Fix (`CVE-2026-92877`) enthält, Pin auf diese Version heben und den Ignore zurückziehen; benennt AGP die Konfiguration `androidLintTool` um, greift der Pin nicht mehr und der Snyk-Lauf meldet den Befund erneut.

---

## 2. GitHub Code Scanning (CodeQL) — dismissed Alerts

Dismissals sind in GitHub nicht mit Ablaufdatum belegbar — daher werden sie hier mit einem Review-Intervall von **6 Monaten** geführt. Der Guard vergleicht Register und Live-API; Abweichungen (neue Dismissals ohne Registereintrag, verschwundene Einträge) schlagen an.

Dismissed am 2026-08-26, 2026-09-03 bzw. 2026-09-25 und 2026-12-07 durch **thoser666**, Review bis **2027-03-11**; die beiden Dismissals aus PR #522 (#566/#567) am 2026-12-12, Review bis **2027-06-12**:

| Alert # | Regel | Datei | Reason | Begründung |
|---|---|---|---|---|
| #8 | `java/android/backup-enabled` | `app/src/main/AndroidManifest.xml` | **mitigated** | **Korrigiert 2026-09-12:** Die damalige „Mitigation“ war faktisch falsch — `data_extraction_rules.xml`/`backup_rules.xml` waren leere Templates (kein echter Schutz; OAuth-Tokens in DataStore/SharedPreferences wären mitgesichert worden). Das wiedereröffnete Finding **#471** wurde stattdessen **per Code-Fix erledigt**: `android:allowBackup="false"`, Template-Dateien entfernt, Guard `check_manifest_security.sh` verhindert Regression (Dismissal #8 der alten Instanz bleibt historisch erhalten). |
| #9 | `java/android/implicit-pendingintents` | `app/src/main/java/com/vivid/irlbroadcaster/StreamingService.kt` | false positive | PendingIntent nur mit explizitem Intent auf die eigene App-Komponente (Service); kein impliziter Intent, keine fremde Component-Auflösung. |
| #10 | `java/local-variable-is-never-read` | `domain/.../RegistrationResult.kt` | false positive | Variable ist über Logger-Interpolation/`when`-Exhaustiveness formal gelesen; Meldung ist ein Grenzfall der Dead-Store-Analyse. |
| #11 | `java/local-variable-is-never-read` | `feature-chat/.../BotCommandProcessor.kt` | false positive | dito |
| #12 | `java/local-variable-is-never-read` | `feature-chat/.../ChatStreamControl.kt` | false positive | dito |
| #13 | `java/local-variable-is-never-read` | `feature-chat/.../ChatConnectionState.kt` | false positive | dito |
| #14 | `java/local-variable-is-never-read` | `feature-obs-control/.../ConnectionState.kt` | false positive | dito |
| #15 | `java/local-variable-is-never-read` | `feature-obs-control/.../ObsControlUiState.kt` | false positive | dito |
| #16 | `java/field-masks-super-field` | `feature-obs-control/.../ConnectionState.kt` | false positive | Feld verdeckt bewusst ein Interface-/Basisklassen-Feld mit gleichem Namen und identischem Zweck (State-Holding); beide werden gepflegt, kein Shadowing-Bug. |
| #17 | `java/field-masks-super-field` | `feature-streaming/.../StreamingState.kt` | false positive | dito |
| #18 | `java/field-masks-super-field` | `feature-chat/.../ThirdPartyEmoteService.kt` | false positive | dito |
| #484 | `java/field-masks-super-field` | `feature-streaming/.../RootEncoderCameraControls.kt` | false positive | **Korrigierte Ursache (2026-12-07):** Kein Anwendungsfeld, sondern der Compose-Compiler — er schreibt `public static final int $stable` in jede Klasse eines Moduls mit `compose.compiler`-Plugin, jede Unterklasse schattet damit ihre Oberklasse. Bytecode-Beleg `javap -p` auf `:feature-streaming:compileDebugKotlin`: `CameraControlPolicy` + `RootEncoderCameraControls` und `StreamingState` + `StreamingState$Failed` tragen das Feld jeweils doppelt. Die Begründung der Zeilen #16–#18 („Feld verdeckt bewusst ein Basisklassen-Feld") beschreibt denselben Befund falsch. Umbenennen hilft nicht: #318 schloss Alert 483 als `fixed`, dieselbe Instanz kam im selben Analyse-Lauf als #556 zurück. Die Regel ist deshalb repo-weit in `.github/codeql/codeql-config.yml` ausgenommen (Guard `test_codeql_kotlin.sh` K7.1–K7.3). |
| #536 | `java/field-masks-super-field` | `feature-streaming/.../StreamingState.kt` | false positive | dito — `$stable` an `StreamingState`/`StreamingState$Failed`; in der Datei gibt es kein Feld, das sich umbenennen ließe. |
| #556 | `java/field-masks-super-field` | `feature-streaming/.../Camera2PreviewControls.kt` | false positive | dito — Nachfolge-Instanz von #483: identischer Befund, neue Nummer nach der `camera`→`cameraManager`-Umbenennung aus #318. |
| #46 | `java/local-variable-is-never-read` | `feature-chat/.../ChatPollManager.kt` | false positive | dito (Dead-Store-Grenzfall) |
| #461 | `java/local-variable-is-never-read` | `feature-streaming/.../ReplayRecording.kt` | false positive | dito — **2026-09-12 zusätzlich in Source gelöst** (`as?`-Cast-Temp durch `!is`-Guard + Smart-Cast ersetzt); die wiedereröffnete Instanz **#472** persistierte im Re-Scan dennoch als Kotlin-Temp-Finding (Dateiebene 1,1, kein nachweisbarer toter Code) und wurde deshalb am **2026-09-13 als `false positive` gedismissed** (konsistent zur Sammelbegründung, wie #461). |
| #477 | `java/local-variable-is-never-read` | `feature-chat/.../ChatSharedChatState.kt` | false positive | Kotlin-Temp-Artefakt (`tmp0_other_with_cast`) in der synthetisierten equals() des data objects `Inactive`; Meldung an degenerierter Datei-Location (1,1), kein nachweisbarer toter Code — Sammelbegründung wie #12–#15/#46/#461/#472; Source-Hebellos durch den #472-Refactor-Versuch (2026-09-12) bewiesen. |
| #478 | `java/local-variable-is-never-read` | `feature-chat/.../ChatSession.kt` | false positive | dito — gleiche Artefakt-Klasse am data object `Sent` (ChatSendResult). |
| #476 | `java/deprecated-call` | `feature-widgets/.../GeocoderResolver.kt` | **won't fix** (minSdk-Fallback) | Vormals #474: Die ursprüngliche Instanz wurde per Code-Fix **2026-09-13 als `fixed` geschlossen** — auf API ≥ 33 nutzt Vivid die async-Listener-API (`resolveAsync`, `GeocodeListener`); die Query akzeptiert den Guard. Die **neue Instanz #476 (Zeile 75)** verblieb: Für Geräte unter Android 13 (minSdk 24) gibt es **keine** nicht-deprecated Alternative — der verbleibende Sync-Call `Geocoder.getFromLocation(lat, lon, max)` ist der dokumentierte Offline-Fallback (`@Suppress("DEPRECATION")`). Kein Sicherheits- oder Korrektheitsrisiko: gleiche Semantik, `isPresent()`-Guard, Fehler → `null` (Widget zeigt Platzhalter). |
| #566 | `java/confusing-method-name` | `app/.../remote/VividAgentOperations.kt` | **won't fix** | Namens-Note ohne Defekt: `REVISION` (JSON-Schlüssel, `const`) und `revision` (Schema-Primitive, `val`) sind private Member desselben Companion-Objekts; CodeQL liest die generierten Getter `getREVISION()`/`getRevision()` als verwechselbares Paar. Beide sind privat und zur Compile-Zeit aufgelöst, keine Aufrufstelle kann sich vergreifen; das Umbenennen wäre rein kosmetisch. Dismissed am 2026-12-12 im Rahmen von PR #522. |
| #567 | `java/deprecated-call` | `app/.../debug/remote/AdbAgentBootstrapProvider.kt` | **won't fix** (minSdk-Fallback) | `FileObserver(path, mask)` ist deprecated, aber der nicht-deprecated `FileObserver(File, int)` verlangt API 29 — bei `minSdk = 24` ist die String-Variante die einzige, die den unterstützten Bereich abdeckt; im Code bereits mit `@Suppress("DEPRECATION")` samt Begründung markiert. Debug-only-Provider, der `cacheDir/vivid-agent-adb` überwacht. Gleiches Muster wie #476. Dismissed am 2026-12-12 im Rahmen von PR #522. |
| #23 | `BranchProtectionID` | (Repo-Level, Branches develop + Release) | **won't fix** | OpenSSF-Scorecard: Branch-Protection „not maximal" — required approving review count = 1, kein Codeowners-Review. Als **Solo-Betreuer** nicht erfüllbar: ≥ 2 Reviewer bzw. Codeowners-Review würden jede eigene Merge-Entscheidung blockieren (Entwicklung läuft bewusst über PRs + Admin-Bypass, siehe SECURITY.md „Bot-Pushes → PRs"). Teilhärtung ist aktiv: `linear_history`, Required Checks „Build & Test" + „Secret Guard", Reviews ≥ 1. |
| #44 | `CodeReviewID` | (Repo-Level, Scorecard) | **won't fix** | OpenSSF-Scorecard-Antwort „found **0/30 approved changesets**" (verlangt ≥ 30 abgenommene Änderungen in 90 Tagen durch fremde Reviewer) — im Ein-Personen-Repo strukturell nicht erfüllbar. Review-Qualität läuft über den eigenen Pull-Request + Admin-Bypass-Workflow und die Pre-Push-Gates. |

**Sammelbegründung `local-variable-is-never-read`:** Die Meldungen betreffen temporäre Variablen, deren Wert über `when`-Exhaustiveness, Logger-Interpolation oder Data-Class-Destructuring formal konsumiert wird — die Analyse übersieht diese Konsumpfad-Klassen. Bei jedem neuen Dismissal dieser Regel ist individuell zu prüfen, dass tatsächlich kein toter Code verbleibt (toter Code wird sonst regulär entfernt, nicht dismissed).

**Query-Ausschlüsse in der Config — kein Dismissal-Fall:** Eine `query-filters: exclude`-Regel verbirgt **jede künftige** Instanz einer Query und ist damit stärker als ein Dismissal; sie wird deshalb ebenfalls hier geführt (Review-Intervall wie bei den Dismissals).

| Mechanismus | Regel | Datei | Begründung | Review bis | Verantwortlich |
|---|---|---|---|---|---|
| `query-filters: exclude: id` | `java/field-masks-super-field` | `.github/codeql/codeql-config.yml` | Die Query meldet in diesem Repo ausschließlich das Compose-generierte Feld `$stable` (Bytecode- und SARIF-Beleg in der Datei; Enums wie `VideoFilter` tragen keins). Bewusst akzeptierter Preis: ein von Hand geschriebenes, versehentlich maskierendes Feld fällt künftig nicht mehr auf. Der engere Weg — Einzel-Dismissal wie #484/#536/#556 — kehrt mit jeder neuen Unterklasse wieder und kostet jedes Mal Alert plus Registereintrag. Guard: `scripts/test_codeql_kotlin.sh` K7.1–K7.3. | **2027-03-11** | thoser666 |

---

### PR #338 — beantragte Ausnahmen, noch nicht dismissed

**Status 2026-11-03:** Die aktuellen Instanzen #545 und #544 sind offen; dies dokumentiert den begründeten
Antrag auf Maintainer-Review, keine bereits erteilte Freigabe. Die Zahl aktiver
Dismissals oben bleibt unverändert. Verantwortlich für den Antrag: **smka**;
Review bis **2027-04-29**. Entscheidung/Dismissal durch einen berechtigten Maintainer.

| Alert # | Regel / Datei | Beantragte Entscheidung | Begründung und Nachweis |
|---|---|---|---|
| #545 (vormals #540) | `java/android/websettings-javascript-enabled`, `feature-streaming/.../ui/SceneWidgetsOverlay.kt` | won't fix (benötigte Funktion) | Live-Browser-Widgets benötigen JavaScript, DOM-Speicher und WSS für Aktualisierungen. Der Nutzer wählt den HTTPS-Anbieter bewusst; TLS-Prüfung bleibt aktiv, Hauptnavigation bleibt auf diesem Origin. Datei-/Content-Zugriff, Mixed Content, automatische Fenster und Kamera-/Mikrofon-Anfragen sind gesperrt; keine native JavaScript-Bridge. HTTPS-CDNs und eingebettete HTTPS-Widgets bleiben möglich. `BrowserWidgetSecurityTest` prüft die produktive WebView-Konfiguration auf API 28/34 sowie Origin-/Ressourcen-Grenzen. Dies schützt lokale App-Daten; ein kompromittierter Widget-Anbieter bleibt innerhalb seiner Web-Inhalte vertrauensrelevant. |
| #544 | `java/deprecated-call`, `feature-widgets/.../PomodoroWidgetManager.kt` | won't fix (minSdk-Fallback) | `Vibrator.vibrate(long)` wird ausschließlich auf API 24–25 aufgerufen. `VibrationEffect` und der Ersatzaufruf existieren erst ab API 26; dort und auf neueren Geräten wird bereits die moderne API genutzt. Der lokale 400-ms-Hinweis benötigt keine externen Eingaben. `PomodoroNotifierTest` prüft beide API-Zweige auf API 24/25/26/34. Entfernen würde die Benachrichtigung auf weiterhin unterstützten Android-7-Geräten abschalten. |

Die erste JavaScript-Instanz **#540** wurde nach dem Factory-Refactoring als
behoben markiert; der Scan auf `63705234` erzeugte für denselben notwendigen
JavaScript-Aufruf die neue Instanz **#545**. Der Antrag bezieht sich auf diese
aktuelle Instanz. Im genehmigten CodeQL-Lauf auf `3ff9d613` (Check
`125756443802`, Actions-Run `41509390058`) erscheinen noch JavaScript, der
Android-7-Vibrationsaufruf und die Namenskollision `ShowMenuSystemBars` /
`showMenuSystemBars`. Die Namenskollision wird durch `MenuSystemBarsEffect`
behoben. Content-Zugriff (#546) und deprecated Insets-Wrapper (#547) werden in
diesem Check nicht mehr gemeldet; ein direkter Alert-Statusabgleich ist ohne
Code-Scanning-Rechte nicht moeglich. JavaScript und Vibration bleiben beantragte,
noch nicht freigegebene Ausnahmen.

Grundlagen: [CodeQL-Empfehlung für notwendiges JavaScript](https://codeql.github.com/codeql-query-help/java/java-android-websettings-javascript-enabled/)
und [Android-Vibrator-API](https://developer.android.com/reference/android/os/Vibrator).
Vorzeitiger Review bei Änderung der HTTPS-/WebView-Grenzen, Einführung nativer
Bridges oder Anhebung der minSdk auf 26. Analyse-Regeln und Query-Suites bleiben aktiv.

---

## 3. GitHub Dependabot — dismissed Alerts

Dismissed am 2026-08-15 durch **thoser666**, einheitlich `tolerable_risk`. **Einzel-Review 2026-09-11** (verwundbare Range vs. tatsächlich aufgelöster Version in `settings.gradle.kts`-Submission-Grafik + Runtime-Classpath-Scan beider Flavors): **#26 ist obsolet** (Graph löst 4.5.14 ≥ Fix 4.5.13 — Alert müsste bei nächster Submission automatisch auf `fixed` gehen), die übrigen 8 waren (Stand 11.09.) in der verwundbaren Range, aber durch den harten Scope-Nachweis entschärft: **keines der 9 Pakete liegt im App-Runtime-Classpath** (`:app:dependencies` standard+foss, je 1.481 Zeilen, 0 Treffer) — sie leben ausschließlich im Build-/Submission-Kontext (AGP-Tooling: jetifier, manifest-merger; Sonar-Scanner-JAR; Ktor-3.x-Buildzeitlinie). **Update 2026-09-25 (Live-Abgleich):** Fünf der neun Dismissals wurden durch Fixes geschlossen — #19/#20 am 20.09. via BC-Buildscript-Pin 1.85 (`892451c`), #62/#64/#65 am 21.09. via Networking-Group-Bump #185; dismissed verbleiben #14/#16/#26/#27. Review bis **2027-03-11**:

| Alert # | Advisory (Kurztitel) | Paket | Verwundbarer Bereich | Ist-Version (11.09.) | Status | Begründung |
|---|---|---|---|---|---|---|
| #14 | XXE Injection in JDOM | `org.jdom:jdom2` | < 2.0.6.1 | **2.0.6** | in Range (Fix 2.0.6.1) | AGP-Tooling (jetifier/manifest-merger-Kontext), nicht im App-Runtime; XML-Parsing nur über von der App kontrollierte Dokumente. |
| #16 | DoS via komprimiertem JWE-Content | `org.bitbucket.b_c:jose4j` | < 0.9.6 | **0.9.5** | in Range (Fix 0.9.6) | Build-/Submission-Kontext (Sonar-Scanner-Abhängigkeit), keine Angreifer-kontrollierten JWE-Inputs im Produktionspfad. |
| #19 | Riskante Kryptografie in bcpkix | `org.bouncycastle:bcpkix-jdk18on` | >= 1.49, < 1.84 | **1.80.2** | ✅ **fixed** (2026-09-20): BC-Buildscript-Pin 1.85 (`892451c`) hob die Submission-Grafik auf 1.85 — Alert automatisch geschlossen | Historische Begründung (11.09.): Build-/Submission-Kontext; bcpkix-Modul nicht für Signatur-/Zertifikatspfade der App verwendet, verwundbarer Codepfad im Shipped-Build nicht erreichbar. |
| #20 | LDAP Injection in bcprov | `org.bouncycastle:bcprov-jdk18on` | >= 1.74, < 1.84 | **1.80.2** | ✅ **fixed** (2026-09-20): BC-Buildscript-Pin 1.85 (`892451c`) — der angekündigte Fix-Weg ist vollzogen | Historische Begründung (11.09.): Build-/Submission-Kontext; App nutzt keine LDAP-Verbindungen. |
| #26 | XSS in Apache HttpClient (4.x) | `org.apache.httpcomponents:httpclient` | < 4.5.13 | **4.5.14** | ✅ **obsolet** (4.5.14 ≥ Fix 4.5.13), Alert verbleibt `dismissed` | Graph löst bereits die gepatchte Version auf (httpmime 4.5.6-Kette → `-> 4.5.14`). Empirisch (11.09., nach vollständiger Submission): **GitHub wandelt dismissed Alerts bei Fix nicht in `fixed`** — Auto-Resolve gilt nur für offene Alerts; der Zustand ist also registertechnisch neutral, die Befund-Substanz ist weg. |
| #27 | Uncontrolled Recursion in Commons Lang | `org.apache.commons:commons-lang3` | >= 3.0, < 3.18.0 | **3.16.0** | in Range (Fix 3.18.0) | Build-/Submission-Kontext (AGP-Tooling); Rekursionsvektor adressiert adversariale Klassennamen aus nicht vertrauenswürdiger Quelle — im Vivid-Kontext nicht vorhanden. |
| #62 | HTTP/1 Header-Parsing-Memory-Exhaustion | `org.apache.httpcomponents.core5:httpcore5` | < 5.4.3 | **5.3.6** (Cache-Beleg) | ✅ **fixed** (2026-09-21, Networking-Group-Bump #185: httpcore5 ≥ 5.4.3) | Historische Begründung (11.09.): Ktor-3.x-Buildzeitlinie (ktor-client-apache5, nicht im Vivid-Graph); DoS-Vektor adressiert Server-Parsing — im App-Runtime nicht vorhanden. |
| #64 | HPackDecoder unbegrenzte Header-Liste | `org.apache.httpcomponents.core5:httpcore5-h2` | < 5.4.3 | **5.3.6** (Cache-Beleg) | ✅ **fixed** (2026-09-21, Networking-Group-Bump #185: httpcore5-h2 ≥ 5.4.3) | Historische Begründung (11.09.): Ktor-3.x-Buildzeitlinie; HTTP/2-Decode-Pfad wird in der App nicht als Server betrieben. |
| #65 | Connection Leak bei Content-Encoding-Fehler (DoS) | `org.apache.httpcomponents.client5:httpclient5` | >= 5.0-alpha1, < 5.6.3 | **5.5.1** (Cache-Beleg) | ✅ **fixed** (2026-09-21, Networking-Group-Bump #185: httpclient5 ≥ 5.6.3) | Historische Begründung (11.09.): Ktor-3.x-Buildzeitlinie (ktor-client-apache5 3.5.2, nicht im Vivid-Graph); Pool-Exhaustion-Szenario betrifft Langzeit-Server-Verbindungen. |

**Gemeinsamer Re-Assessment-Trigger:** Dependabot öffnet automatisch neue Alerts, sobald eine betroffene Dependency die verwundbare Range verlässt — die Dismissals beziehen sich immer nur auf die notierte Range. Enthält eine neue Dependency-Version weiterhin die Range, erscheint ein neuer Alert, der neu bewertet wird. **Lehre (empirisch, korrigiert 25.09.):** Dismissed Alerts können bei Fix **doch** automatisch auf `fixed` wechseln — #19/#20 (20.09.) und #62/#64/#65 (21.09.) wechselten nach der Graph-Resubmission selbstständig auf `fixed`. Die Beobachtung vom 11.09. („#26 bleibt dismissed, obwohl der Graph ≥ Fix auflöst") trifft damit nur noch auf #26 zu — den bislang einzigen Ausnahmefall (möglicherweise, weil der Fix dort bereits zur Dismissal-Zeit im Graph lag). Für das Register zählt deshalb weiterhin nicht primär der API-Zustand, sondern die dokumentierte Ist-Version: sie ist die Wahrheit über die Befund-Substanz; der monatliche Review-Workflow gleicht den Zustand ab.

---

## 4. SonarCloud — Inline-Suppressions (`NOSONAR`)

SonarCloud listet aktuell **keine** WONTFIX-Issues und **keine** SAFE-Hotspots (API-Abgleich 2026-09-11). Im Code existieren 3 bewusste `// NOSONAR`-Kommentare (Regel **S5332: „Using clear-text protocols is security-sensitive"**):

| Datei | Regel | Begründung | Review-Intervall |
|---|---|---|---|
| `feature-settings/.../StreamPlatform.kt` (3×) | S5332 | Die `rtmp://`-Presets sind statische, vom User konfigurierbare Ingest-Endpunkte bekannter Plattformen (Twitch/YouTube/Kick). Sie werden nicht von der App selbst als Netzwerkverbindung aufgebaut (RootEncoder konvertiert `rtmp://` → `rtmps://` bei aktiviertem TLS-Toggle); die URL ist nur ein Konfigurationswert für ein Drittanbieter-Tool. Siehe SECURITY.md „Netzwerk-Sicherheit (Cleartext blockiert)". | 6 Monate → **2027-03-11** |

**Konvention:** Jedes `NOSONAR` muss mit `: bewusste…` + Verweis auf SECURITY.md bzw. dieses Register begründet werden. Ungeratene `NOSONAR`-Kommentare (ohne Begründung im selben Kommentar) schlagen beim Review an.

**Manuelle SonarCloud-UI-Aktion (kein Token/API-Dismissal):** Der Security-Hotspot `xml:S5332` („usesCleartextTraffic implicitly enabled for older Android versions", `network_security_config.xml`) lässt sich nur in der SonarCloud-Oberfläche auf **„SAFE / Abgedeckt"** reviewen — sonar-scanner/Token-basiert ist kein Dismissal möglich. Grund ist in SECURITY.md „Netzwerk-Sicherheit (Cleartext blockiert)" dokumentiert; ist der Hotspot in der UI als SAFE markiert, wird er von SonarCloud nicht mehr als neu gewertet.

---

## 5. OpenSSF Scorecard — Annotationen (`.github/scorecard.yml`)

Annotationen sind kein „Ignoring" von Findings, sondern Maintainer-erklärter Kontext, den der Scorecard-Viewer neben dem Finding anzeigt. Vollständige Begründungen stehen in der Datei selbst; hier die Kurzfassung mit Review-Datum:

| Check | Finding | Reason | Kurzbegründung | Review bis |
|---|---|---|---|---|
| `binary-artifacts` | Alerts #34–#39: `docs/fdroid/{repo,archive}/index*.jar` | `not-applicable` + `remediated` | Das sind die **signierten F-Droid-Distributions-Indizes**, die der F-Droid-Client von festen URLs lädt — Umsiedeln würde Client-URLs brechen. Integrität ist abgesichert (reproduzieller wöchentlicher Rebuild, PR-basiert, signaturverifiziert durch den Client, gehärtete Supply-Chain). | 2027-03-11 |
| `binary-artifacts` | Alert #40: `gradle/wrapper/gradle-wrapper.jar` | `not-supported` | Der Wrapper-JAR ist der Gradle-Bootstrap, byte-identisch zur offiziellen Distribution; CI validiert jede Ausführung gegen die Gradle-Wrapper-Checksummen-DB (`gradle/actions/wrapper-validation`). Scorecard hat keine Erkennung dafür. | 2027-03-11 |
| `fuzzing` | Alert #43: „no fuzzer integrations found" | `not-applicable` | Scorecard erkennt nur Go/Haskell/JS/Erlang-Fuzzer sowie OSS-Fuzz (C/C++). Vivid ist eine reine Kotlin/Android-App (memory-safe, kein C/C++ im eigenen Code) — ein echter Fuzzer würde den Score nicht verändern. | 2027-03-11 |

---

## Review-Prozess

1. **Halbjährlicher Termin (nächster: 2027-03-11):** Alle Einträge mit `Review bis`/`Expires` durchgehen — per `gh api` die dismissals gegen die Tabelle abgleichen, Snyk-Expiry prüfen, `NOSONAR`-Stellen neu bewerten.
2. **Ablauf-Schutz:** Der Guard `scripts/check_suppressions_register.sh` (Teil des Pre-Push-Gates) blockiert Pushes, sobald ein Datum in der Vergangenheit liegt, ein Snyk-Ignore ohne reason/expiry existiert, ein Register-Eintrag fehlt (Alert-Gegenprobe) oder ein `NOSONAR` ohne Begründung im Code steht.
3. **Monatliche Automatisierung:** Der Workflow `.github/workflows/automation-suppressions-register.yml` (Cron: 11. des Monats, 06:00 UTC, manuell per `workflow_dispatch` triggerbar) führt den Guard im **Live-Modus** aus. Bei Divergenz (neue Dismissals ohne Registereintrag, abgelaufene Fristen, Snyk-Divergenz, unbegründetes NOSONAR) öffnet er das Review-Issue „Suppressions-Register: monatlicher Review — Divergenz oder abgelaufene Fristen“ bzw. kommentiert es (Marker-idempotent); ist das Register konsistent, wird das offene Review-Issue automatisch geschlossen.
4. **Neue Suppression anlegen:** Erst hier eintragen (Begründung + Datum + Verantwortlicher), dann in der jeweiligen Quelle suppressen. Suppression ohne Registereintrag = Gate-Fail.
5. **Suppression entfernen:** Eintrag aus dem Register löschen, in der Quelle zurücknehmen (Alert reopen / `.snyk`-Zeile entfernen / `NOSONAR` löschen), Register-Hash im Guard aktualisiert sich automatisch.

### Verantwortlichkeiten

| Quelle | Owner | Eskalation |
|---|---|---|
| `.snyk` + Scorecard-Annotationen | thoser666 | bei Severity-Änderung: sofort |
| Code Scanning / Dependabot Dismissals | thoser666 | halbjährlicher Review, sonst bei neuem Alert |
| SonarCloud NOSONAR | thoser666 | bei Regel-Update (S5332-Verhalten) |

### Guard & Selbsttest

| Prüfung | Skript | Verhalten |
|---|---|---|
| Register-Hygiene (offline) | `scripts/check_suppressions_register.sh` | Fehlt das Register, ist ein Review-Datum ungültig oder liegt in der Vergangenheit, divergieren SNYK-IDs zwischen `.snyk` und Register, trägt ein `NOSONAR` keine Begründung oder fehlt die Scorecard-Referenz → Gate-Fail |
| Live-Gegenprobe (optional) | dito, mit Netzwerk | Jeder per GitHub-API gelistete dismissed Code-Scanning-/Dependabot-Alert muss im Register stehen — neue Dismissals ohne Registereintrag schlagen an. Bei Netzwerk-/Berechtigungsfehlern neutral (bricht das Gate nie) |
| Selbsttest | `scripts/test_suppressions_register.sh` | 13 Offline-Fixtures (gültig, abgelaufen, ungültiges Kalenderdatum, NOSONAR ohne Begründung, Register-Divergenz in beide Richtungen, fehlende Dateien, leerer Prüffrist-Block, G7 mit 403 → neutral, G7-Divergenz dismissed-ohne-Register → rot, G7-konsistent → grün; letztere per Stub-gh) |
| Review-Workflow-Selbsttest | `scripts/test_suppressions_register_workflow.sh` | 15 Offline-Checks zu `automation-suppressions-register.yml`: Cron/Trigger, Minimalprivilegien, SHA-Pinning, Live-Modus, Idempotenz, Issue-Close, Gate-Konsistenz |

### Changelog des Registers

| Datum | Änderung |
|---|---|
| 2026-12-15 | **JAXB-Runtime auf 4.0.9 gepinnt, verbleibende jaxb-core-XXE befristet ignoriert (`CVE-2026-12603` / `CVE-2026-92877`):** Der Snyk-Befund vom 13.12.2026 (Uncontrolled Recursion in `DOMScanner.visit`, High) in `org.glassfish.jaxb:jaxb-runtime:2.3.2` blockierte #541. Das Artefakt hängt ausschliesslich an AGPs Lint-Tooling (`androidLintTool` → `com.android.tools:repository:32.5.3`), nicht am App-Runtime-Classpath. Kein veröffentlichter Stand ist frei von einer High: 2.3.2 = 24334069, 3.0.2 = 24334070 in `jaxb-core` (< 4.0.8), 4.0.9 = XXE 20883142 in `jaxb-core` (Fix auf master, noch nicht veröffentlicht; Snyk-Lauf 49476892677 und 49478260677 belegen beide Folgebefunde). Deshalb `resolutionStrategy.force("org.glassfish.jaxb:jaxb-runtime:4.0.9")` im `androidLintTool`-Block (behebt CVE-2026-12603) plus befristeter `.snyk`-Ignore für SNYK-JAVA-ORGGLASSFISHJAXB-20883142 mit Reason und Prüffrist 2027-03-11. **Belege:** `:app:dependencyInsight --configuration androidLintTool` zeigt `2.3.2 -> 4.0.9 (forced)`, `standardDebugRuntimeClasspath`/`standardReleaseRuntimeClasspath` ohne Treffer; `:app:lintStandardDebug` grün; `test_dependency_security_constraints.sh` block-scharf erweitert (Sperre gegen `allprojects`, Pin im `androidLintTool`-Block); `check_snyk_policy.sh` und `check_suppressions_register.sh` (inkl. G7) grün. **Grenze:** Der grüne Snyk-PR-Lauf steht noch aus; der Ignore fällt mit dem ersten jaxb-core-Release, das CVE-2026-92877 behebt. |
| 2026-12-12 | **PR #522 gemergt (`6922caf`), zwei Dismissals registriert (#566/#567):** Der `FileObserver`-Befund ist bei `minSdk = 24` nicht behebbar (der nicht-deprecated Konstruktor verlangt API 29), der Namensbefund `REVISION`/`revision` ist eine Notiz ohne Aufrufstellen-Risiko. Beide als `won't fix` dismissed, Prüffrist 2027-06-12. Dieselbe PR hat 13 PARITY-Log-Zeilen auf den Squash-Commit `6922caf` repointet, weil die Branch-Hashes nach dem Squash keine Vorfahren von `develop` mehr waren. |
| 2026-12-12 | **FastInfoset-Ignore zurückgezogen — der Pin ist belegt:** `com.sun.xml.fastinfoset:FastInfoset` steht in `build.gradle.kts` auf **2.1.2** (Fix-Linie, `CVE-2026-148633`). Beleg: `:app:dependencies --configuration androidLintTool` löst `1.2.16 -> 2.1.2` auf, und `./gradlew :app:lintStandardDebug` läuft mit dieser Auflösung durch (5m33s, `No issues found.` — gleiches Ergebnis wie der Lauf mit 1.2.16). Damit ist die frühere Begründung („Force-Upgrade ohne Lint-Nachweis riskanter als der Befund") widerlegt: Das Artefakt liegt in keiner App-Runtime-Konfiguration, der Pin bewegt nur AGPs Lint-Tooling. Ignore und Prüffrist sind entfernt; die Snyk-Policy hat damit noch **einen** Eintrag (conscrypt, test-only). **Grenze:** der Snyk-CI-Lauf auf dem PR ist der letzte Beleg und steht noch aus. |
| 2026-12-12 | **rubyzip-Ignore entfernt, FastInfoset registriert:** Der rubyzip-Eintrag war gegenstandslos — `Gemfile.lock` löst `rubyzip 3.7.0` auf, fastlane 2.240.1 verlangt bereits `>= 3.4.0, < 4.0.0`, der Fix ist also installiert. Er ist aus `.snyk` und Register gelöscht, statt die Frist zu verlängern. Neu dokumentiert ist der Snyk-Befund vom 10.12.2026 (`CVE-2026-148633`, HIGH): Das Artefakt hängt ausschließlich an AGPs Lint-Tooling, die App-Runtime-Konfiguration enthält 0 Treffer, und Vivid parst kein Fast-Infoset-Dokument. Prüffrist 2027-03-11 wie die übrigen Einträge. **Noch am selben Tag zurückgezogen** — der Pin auf 2.1.2 ist mit einem echten Lint-Lauf belegt (Eintrag oben). |
| 2026-12-07 | **Review-Nachträge zu `c57a787`:** Die Query-Ausnahme selbst ist jetzt als eigener Mechanismus registriert (sie verbirgt jede künftige Instanz, nicht nur die drei dismissed Alerts), die Übersicht nennt sie neben den Dismissals. Im Config-File korrigiert: `$stable` steht nicht in *jeder* Klasse (Enums/Companion/anonyme Klassen ausgenommen, Gegenprobe `VideoFilter`), die fünf SARIF-Treffer waren drei offene Alerts plus zwei ältere Dismissals, und der Trade-off (ein echtes Maskierungsfeld fiele künftig nicht auf) steht jetzt bei der Begründung. |
| 2026-12-07 | **Code-Scanning-`$stable`-Familie registriert (#484/#536/#556):** Ursache ist das Compose-generierte Feld `$stable`, nicht ein Anwendungsfeld — die Regel ist in `.github/codeql/codeql-config.yml` repo-weit ausgenommen (Guard `test_codeql_kotlin.sh` K7.1–K7.3) und die drei Instanzen sind als `false positive` dismissed. Anlass war der Fehlschlag von #318: die Umbenennung `camera`→`cameraManager` schloss #483 als `fixed`, die identische Instanz erschien im selben Lauf als #556. |
| 2026-09-25 | **Dependabot-Sektion aktualisiert:** Live-Abgleich der 9 Dismissals — 5 wurden durch Fixes automatisch geschlossen (#19/#20 am 20.09. via BC-Buildscript-Pin 1.85, `892451c`; #62/#64/#65 am 21.09. via Networking-Group-Bump #185), dismissed verbleiben #14/#16/#26/#27 (davon #26 obsolet, Graph ≥ Fix). Lehre #26 korrigiert: Dismissed→fixed-Wechsel ist empirisch belegt (Gegenbeobachtung zur 11.09.-These); Quellentabelle (4 statt 9) und Statuszeilen nachgezogen. Zusätzlich #477/#478 Code-Scanning-Dismissals registriert (Kotlin-Temp-Artefakte, false positive) — Code Scanning 0 offen. |
| 2026-09-13 | **Re-Scan-Verifikation:** `#471 backup-enabled`, `#473 local-variable-is-never-read` und der **ursprüngliche `#474 deprecated-call`** wurden per Code-Fix analyseseitig als `fixed` geschlossen (der async-`GeocodeListener`-Pfad ab API 33 greift; die Query akzeptiert den SDK-Guard). Für den verbleibenden minSdk-24-Sync-Fallback erzeugte der Scan die **neue Instanz #476** (Zeile 75) — diese wurde per GitHub-API als `won't fix` dismissed (Register-Zeile #474 → #476 umgetitelt). `#472` persistierte trotz Source-Refactor (`!is`-Guard) als Kotlin-Temp-Finding (Dateiebene) und wurde am selben Tag als `false positive` gedismissed. **Repos-level Findings #23 (`BranchProtectionID`) und #44 (`CodeReviewID`/Scorecard)** als `won't fix` dismissed — Solo-Projekt: Codeowners-/Multi-Reviewer-Regeln und 30 fremde Approvals in 90 Tagen sind strukturell nicht erfüllbar; Teilhärtung (linear_history, Required Checks, 1 Review) bleibt aktiv. Damit sind **alle CodeQL-Alerts geschlossen** (0 offen). SonarCloud-Hinweis ergänzt: `xml:S5332`-Hotspot ist nur per **manueller UI-Aktion** als SAFE reviewbar (kein Token-/API-Dismissal). Register-Guard-Selbsttest um die beiden G7-Richtungen erweitert (T11: dismissed ohne Registereintrag → rot, T12: dismissed im Register → grün, offline per Stub-gh). |
| 2026-09-11 | Erstfassung: 1 Snyk-Ignore, 13 Code-Scanning-Dismissals, 9 Dependabot-Dismissals, 3 NOSONAR, 3 Scorecard-Annotationen erfasst. |
| 2026-09-12 | **Code-Scanning-Alerts aufgearbeitet:** `#471 backup-enabled` per Code-Fix erledigt (`allowBackup=false`; die frühere „Mitigation“ via leeren Template-Rules war wirkungslos), `#472/#473` Dead-Code-Fixes, `#474 deprecated-call` per API-33+-async-Pfad entschärft + Dismissal für den minSdk-24-Fallback. Registriert: Guard `check_manifest_security.sh` + Selbsttest. |
| 2026-09-11 | Monatlicher Review-Workflow ergänzt (`automation-suppressions-register.yml`, Cron Tag 11): Live-Guard mit Issue-Automat (öffnen/kommentieren/schließen, Marker-idempotent) + Workflow-Selbsttest (15 Checks, CI + Pre-Push-Gate). |
| 2026-09-11 | **Einzel-Review der 9 Dependabot-Dismissals**: #26 httpclient obsolet (Graph löst 4.5.14 ≥ Fix 4.5.13), 8× in Range mit Ist-Version + hartem Scope-Nachweis (keines im App-Runtime-Classpath, `:app:dependencies` standard+foss je 1.481 Zeilen) — Tabelle um Ist-Version/Status erweitert. |

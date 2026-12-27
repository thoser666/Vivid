# Release Notes: Vivid v0.5.52-beta

**Release Date:** 2026-12-27
**Version:** 0.5.52-beta (versionCode 5522, nach `major*1_000_000 + minor*1_000 + patch*10 + 2`)
**Channel:** Beta (GitHub Releases → „Latest" → Obtainium → eigenes F-Droid-Repo)

> **Warum dieser Cut:** Patch-Beta der `0.5.x`-Linie nach `v0.5.51-beta`
> (27.11.2026). Sie bündelt die seither auf develop gemergten Crash-, Kamera-
> und Build-Fixes, die Bedienungs-Verbesserungen aus #473 und #522 sowie die
> Beta-fertigen Sentry-, Doku- und F-Droid-PRs #575, #573, #574, #612 und
> #549. `0.6.0-beta` bleibt für das Streaming-Erweiterungs-Bucket reserviert.

## 🎉 Highlights (neu gegenüber v0.5.51-beta)

### 🎛️ Bedienung
- **Easy- und Studio-Modus (#473):** Die Streaming-Oberfläche ist in einen
  einfachen Easy-Modus und den vollen Studio-Ablauf getrennt. Neue Nutzer
  sehen Szenen-, Quellen- und OBS-Steuerung erst, wenn sie sie brauchen. Die
  Idle-Quellen-Vorschau nutzt die Szenen-Pipeline; Screen-Capture-Consent
  läuft über den Foreground-Service-Pfad. Dazu kommt die bedingte UVC-Quelle.
- **USB-Steuerung (#522):** CLI, MCP und eigene Clients können Vivid per
  ADB-autorisierter WebSocket-Steuerung bedienen (Beitrag von `nglmercer`).

### 🔧 Stabilität
- **GL-Teardown-Crash #453/#445 (#565):** Szenenbilder laufen jetzt über die
  App-Uhr, damit RootEncoder beim Teardown keine `RejectedExecutionException`
  mehr wirft.
- **Kamera-Fehler mit Geräte-Fallback (#569):** RootEncoder-Kamera-Fehler
  werden an einer Grenze klassifiziert (#497/#500/#499/#350/#336/#412).
  Stream- und Idle-Kamera-Fehler fallen einmal auf ein sicheres
  720p/30-H.264-Profil zurück; danach erscheinen lokalisierte Meldungen für
  Gerätezustände. Die High-Speed-Bridge fällt auf den Standardmodus zurück.
- **Foreground-Service-Deadline (#513):** `onStartCommand` beantwortet die
  5-Sekunden-Deadline einmal ganz vorn, vor jeder Auswertung und Engine-Arbeit.
  Die Medienprojektion wird außerdem früh genug deklariert.
- **Remote-Port-Race und erwartete TLS/WHIP-Aborts (#559):** Ein fremder
  Portbesitzer zwischen Probe und Bind wechselt sauber auf den nächsten Port.
  Erwartete TLS-Abbrüche und der exakte WHIP-Abbruch ohne ICE-Kandidaten werden
  gezielt gefiltert; unbekannte Fehler bleiben sichtbar.
- **Szenen-Vorschau und Sprache (#526/#516):** Vorschau-Achsen kommen aus der
  Komposition, die Sprachwahl nutzt den reinen Sprach-Tag.

### 🛡️ Sentry-Ops und Guardrails
- **Datenschutz-Guard (#576):** CI pinnt `io.sentry.auto-init=false`,
  `attach-screenshot=false` und die explizite `DataCollection` mit allen zehn
  automatischen Kategorien aus; die abgekündigte Option `sendDefaultPii` wird
  abgelehnt. Dazu kommt das Session-Opt-out auf Envelope-Ebene.
- **Native Symbole und Event-Token (#489/#602):** Release-Builds laden ELF-
  Symbole und Unwind-Informationen aller `.so` hoch; Event-Stacks sind mit
  `SENTRY_EVENTS_TOKEN` (`event:read`) lesbar.
- **Release-Health-Gate (#575):** Neue nicht-fatale Fehlergruppen lösen jetzt
  symmetrisch zu fatalen Gruppen eine Warnung aus.
- **Mapping-Upload-Prüfung nach jedem Release (#573):** Der Check vergleicht
  die Sentry-Debug-ID des veröffentlichten Standard-APK mit Sentry und
  verlangt einen passenden ProGuard-Eintrag. Fehlschläge werden sichtbar und
  als dedupliziertes Issue gemeldet.
- **Automatisches Schließen von Sentry-Issues (#574):** Der Watchdog schließt
  GitHub-Issues, wenn alle verknüpften Sentry-Gruppen resolved oder ignored
  sind. Die Kamera-Sammelzeile schließt erst, wenn auch alle Kommentar-Marker
  geklärt sind.

## 🐛 Fixes
- **Help im Easy-Modus (#621):** Der Help-Eintrag ist jetzt auch im
  Easy-Modus im Controls-Menü verfügbar; der Replay-Library-Eintrag bleibt
  Studio-only.
- Erwartete Betriebszustände loggen als `Timber.w` (#567), damit echte Fehler
  in Logs und Sentry leichter auffallen.
- Alte CodeQL-Alerts sind behoben und Dismissals dokumentiert (#597).
- Snyk-Highs: `conscrypt-openjdk-uber` 2.10.0 und `jaxb-runtime` 4.0.10 sind
  gepinnt (#599).
- Build und Abhängigkeiten: Compose BOM 2026.12.00, Hilt 2.61, KSP 2.3.15,
  Sentry Gradle Plugin 6.29.0 und `kotlin-metadata-jvm`-Pin (#600). Kotlin
  bleibt bis zur CodeQL-Unterstützung auf 2.4.21; #606 beobachtet das täglich.
- Release Drafter nutzt das v8-Schema (#609/#581); der zuvor rote
  `update_release_draft`-Check ist wieder grün.

## 🧪 Tests & Guardrails
- Sentry-Datenschutz: P1–P5 und T1–T21 grün; Release-Health: H1–H19 und
  W1–W10 grün; Mapping-Upload: M1–M20 (63 Checks) und W1–W10 (32 Checks) grün;
  Sentry-Issues: I1–I36 grün.
- Neue Regressionstests decken den Remote-Bind-Race, die Kamera-Fallbacks,
  die Foreground-Deadline und die Sprach-/Vorschauachsen ab.
- F-Droid-Repo-Update-Guard (#549): R1–R9 prüfen Trigger und Rechte,
  Archiv-Persistenz, Standard-only, Keystore-Cleanup, Bot-PR-Rollback und
  Auto-Merge inklusive Negativkontrolle und Mutationen.
- Changelog-Mirror verwendet einen offenen PR weiter (#553); Release Drafter
  und die Abhängigkeits-Guards laufen mit Selbsttests.

## 📝 Doku
- `README.md`, `docs/index.md`, `RELEASE.md` und `PARITY.md` stehen auf einem
  Stand (#612): Kotlin-Badge 2.4.21, einheitliche Einführung, Parity-Zähler
  44 ✅ / 7 🚧 / 38 📋 und die reservierte `v0.6.0-beta`-Bucket-Beschreibung.

## ⚠️ Bekannte offene Punkte
- **#453/#445** sind in Sentry noch offen. Der Fix aus #565 steckt in diesem
  Beta und wird nach der Veröffentlichung beobachtet.
- **#504** (Kotlin-2.5-Bump) bleibt offen, solange CodeQL und Hilt den Stand
  nicht unterstützen; #606 meldet den Fortschritt.
- **#615** (automatischer Parity-Repoint) ist ebenfalls offen und mechanisch.

## 📥 Installation & Update

| Kanal | Bezug |
|-------|-------|
| **GitHub Releases** | „Latest" (diese Version) — FOSS-/Standard-APK + `SHA256SUMS.txt` |
| **Obtainium** | zieht automatisch das neueste GitHub-Release |
| **Eigenes F-Droid-Repo** | wöchentlicher Build aus den Stable-Releases |
| **F-Droid Hauptrepo** | FOSS-Metadaten gepflegt; Einreichung folgt |

- **Update-Pfad:** von `0.5.51-beta` (5512) direkt installierbar (5522 > 5512);
  nightly → beta ✅; beta → nightly wäre ein Downgrade (vorher deinstallieren).
- **Prüfsummen:** `SHA256SUMS.txt` im Release, `cosign verify-blob` mit
  `SHA256SUMS.txt.bundle`.
- **FOSS-Hinweis:** Alle Änderungen sind flavor-unabhängig und wirken identisch
  in beiden Builds.

## 🔗 Referenzen

- Release-Strategie: [RELEASE.md](../RELEASE.md) → Beta-Strategie
- Reproduzierbarkeit: [RELEASE.md](../RELEASE.md) → Automatischer CI-Check
- Parität: [PARITY.md](../PARITY.md) (ständiges Protokoll aller Änderungen)

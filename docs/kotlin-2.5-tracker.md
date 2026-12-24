# Kotlin 2.5: Upstream-Wächter und Tracking (#504)

Kotlin 2.5.0 ist in Vivid doppelt blockiert. Der Dependabot-PR [#504](https://github.com/thoser666/Vivid/pull/504) bleibt offen, bis beide Upstream-Seiten nachziehen. Das Tracking-Issue ist [#605](https://github.com/thoser666/Vivid/issues/605).

| Blocker | Stand (24.12.2026) | Wächter-Signal |
|---|---|---|
| **CodeQL** | CodeQL CLI 2.27.7 lehnt Kotlin 2.5.0 mit `Kotlin version 2.5.0 is too recent. CodeQL currently supports versions below 2.4.30` ab. Upstream-Tracking: [github/codeql#23167](https://github.com/github/codeql/issues/23167), Umsetzung [github/codeql#23511](https://github.com/github/codeql/pull/23511). Erwartet ab CodeQL **2.27.8**. | Issue #23167 ist geschlossen, PR #23511 ist gemergt und die neueste stabile `github/codeql-cli-binaries`-Version ist `>= 2.27.8`. |
| **Hilt** | Hilt 2.61 nutzt `kotlin-metadata-jvm` 2.3.21 (liest Metadata nur bis 2.4.0). | Neueste stabile `com.google.dagger:hilt-android`-Version auf Maven Central; deren `dagger-compiler`-POM deklariert `kotlin-metadata-jvm >= 2.5.0`. |

## Automatischer Ablauf

- Workflow: [`.github/workflows/automation-kotlin25-watchdog.yml`](../.github/workflows/automation-kotlin25-watchdog.yml), täglich 05:43 UTC und per `workflow_dispatch`.
- Skript: [`scripts/check_kotlin25_upstream.py`](../scripts/check_kotlin25_upstream.py), nur Python-Standardbibliothek.
- Selbsttest: [`scripts/test_kotlin25_upstream.sh`](../scripts/test_kotlin25_upstream.sh) (Offline-Fixtures für CodeQL-Issue/PR/Release, Hilt-Metadata/POM und Kommentar-Idempotenz; im Pre-Push-Gate und in der CI).
- Solange ein Blocker offen ist, schreibt der Lauf nur die Step-Summary und postet nichts.
- Sind **beide** bereit, postet der Wächter genau einmal einen Kommentar mit Marker `<!-- vivid-kotlin25-upstream-ready -->` an [#605](https://github.com/thoser666/Vivid/issues/605). Weitere Läufe erkennen den Marker und posten nicht erneut.
- Manuelle Vorschau ohne Kommentar: `gh workflow run automation-kotlin25-watchdog.yml -f dry_run=true`.

Der Wächter ändert keine Versionen und merged nichts. Er meldet nur, damit der Bump in #504 bewusst mit grünem CodeQL-Lauf erfolgen kann.

## Wenn beide Signale grün sind

1. #504 auf `develop` aktualisieren und die volle CI plus einen CodeQL-Lauf auf dem Branch ausführen.
2. Hilt auf eine Version mit `kotlin-metadata-jvm >= 2.5.0` heben und den Build verifizieren.
3. `scripts/check_codeql_blockade.sh` (`KNOWN_EXTRACTOR_KOTLIN` / `KNOWN_EXTRACTOR_BUNDLE`) sowie die CodeQL-Hinweise in `scripts/test_codeql_kotlin.sh` und `RELEASE.md` im selben Change nachziehen.
4. Erst nach grünem CodeQL-Lauf mergen; danach #504 und #605 schließen.

## Grenzen

- Der CodeQL-Check prüft Issue-Status, PR-Merge und CLI-Release-Version, aber keinen echten Extraktor-Lauf. Die Bundle-Lag-Lehre aus `RELEASE.md` bleibt deshalb Pflicht: Vor dem Merge muss ein CodeQL-Lauf auf dem Kandidaten-Branch grün sein.
- Der Hilt-Check liest das `kotlin-metadata-jvm`-Artefakt aus dem `dagger-compiler`-POM der neuesten stabilen Version. Fehlt der Eintrag oder ist er nicht lesbar, gilt Hilt als *nicht bereit* (kein stiller Fehlalarm).
- Der Wächter läuft nur per Cron/Dispatch und pusht nichts; er kann keinen Loop auslösen.

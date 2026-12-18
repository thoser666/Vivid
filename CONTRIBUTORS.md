# Contributors / Danksagung

> **English summary:** This file credits **third-party contributors** (people
> outside the core maintainer team) and what they implemented — following the
> acknowledgment practice of projects like OBS Studio. One table only, columns
> `Person | Beitrag | Referenz | Status`, where `Referenz` is a GitHub
> issue/PR number (`#123`) and `Status` is `offen` (announced, not merged yet)
> or `umgesetzt` (merged/released). A maintainer adds the row on acceptance; the
> structure is enforced by `scripts/check_contributors.sh` (pre-push gate + CI).

Hier werden **Dritte** (Personen außerhalb des Kern-Teams) mit ihren Beiträgen
gewürdigt — angelehnt an die Danksagungs-Praxis von Projekten wie OBS Studio.
Beim Annehmen eines Beitrags (merged PR bzw. angenommenes Feature-Request)
ergänzt ein Maintainer die Zeile; `offen` → `umgesetzt`, sobald die Arbeit
gemergt ist. Erlaubte Werte und Struktur sind in `CONTRIBUTING.md` dokumentiert.

| Person | Beitrag | Referenz | Status |
|--------|---------|----------|--------|
| smka (Ilya K) | In-App-Sprachauswahl + russische Lokalisierung (Appearance-Einstellungen, `values-ru`) | #213 | umgesetzt |
| smka (Ilya K) | Kamera-Vorschau wiederhergestellt + seitenverhältnistreu (Idle-Camera2-Preview vor dem Stream, Buffer/View auf unterstützte Ausgabe-Größen gematcht, Guards gegen Kamera-Konkurrenz) | #230 | umgesetzt |
| smka (Ilya K) | Main-Screen refaktoriert (Controls-Menü statt überlappender App-Bar, Scenes im Bottom-Sheet) + Kamera-Controls an den offenen Camera2-Manager, lokale MP4-Aufnahme ohne Stream, Idle-Preview durch GL (Filter/LUT/Boost), LUT-Indexierung korrigiert + trilineare Interpolation | #253 | umgesetzt |
| smka (Ilya K) | Streaming-Bitrate an RootEncoder-Grenze (App-Ökosystem in kbit/s, Encoder-Flächen in bit/s, Fehler-Alignment + Safe-Top-Off) + einheitlicher Stream-Start und Wiederherstellung des Encoder-States nach Fehlerfällen | #276 | umgesetzt |
| smka (Ilya K) | Opt-in-60-FPS-Kameramodus (Standard bleibt Default): Einstellungs-Sektion „Kamera-Modus“ mit Hardware-/Codec-Check und gemessener Encoder-FPS, High-Speed-Camera2 → AVC → Hardware-Decoder → bestehende GL-Pipeline inkl. Filtern/Overlays, sichtbarer Fallback; Bild-Orientierung beim Streamstart korrigiert, Buffer-Abbau im Bridge, Aufnahme-Wechsel ohne AAC-Neustart, kompakte lokale Preview-Labels (Modus/Bitrate/Uptime) statt Diagnose-Panel, Bestätigung für Stop, de/en/fr/ru-Strings, Regressionstests + Architektur-Doku | #322 | umgesetzt |
| smka (Ilya K) | Szenen-Widgets im Stream und in der Aufnahme (wiederverwendbare Widget-Bibliothek mit Platzierung, Reihenfolge und Sichtbarkeit pro Szene, Layout-Editor, Browser- und Pomodoro-Widgets, persistente Pomodoro-Laufzeit), überarbeitete Settings- und Controls-Oberfläche mit Kamera-Zoom und festem Portrait-/Landscape-Modus, Sentry-Watchdog-Schleife bei leerer Kandidatenliste korrigiert, Proguard-/CodeQL-Nacharbeiten, Tests und Architektur-Doku | #338 | umgesetzt |
| smca | WHIP P0-Spike (RFC 9725 HTTP signaling: POST/PATCH/DELETE, ETag-Handling, StateFlow, failure taxonomy) | #307 | offen |
| smca | UVC video source support via Pedro's MultiDisplay library | #305 | offen |
| nglmercer (memelser) | GPU-Szenen-Kompositor & Capture-Pipeline nach OBS-Vorbild zu #306 (versionierte Szenendiagramme, geteilte Quellen-Producer, GLES/FBO-Composition für RTMP+MP4 über einen Hardware-Encoder, encoder-freie Camera2/UVC/MediaProjection-Quellen, Compose-Editor mit Undo/Redo, Architektur-Doku) | #330 | umgesetzt |
| nglmercer (memelser) | Easy-/Studio-Modus für den Streaming-Screen: separater Easy-Einstieg (ohne Szenen-, OBS- und Replay-Einträge) und vollständiger Studio-Workflow, Start-Gate über das Preflight-Panel auch im Easy-Pfad, UVC-Quelle nur bei angeschlossenem USB-Gerät samt Engine-Gate, persistierter `UiMode`-Parser mit EASY-Fallback | #473 | umgesetzt |
| nglmercer (memelser) | USB-Steuerung für CLI, MCP und eigene Clients: versionierte Agent-Control-API per WebSocket mit Sitzungsrechten, `vividctl`/Python-Client/MCP-Server, ADB-Freigabe für Agent-Sitzungen, Agent-Operationen für Einstellungen, Szenen, Streaming, Aufnahme und Kamera, USB-Smoke-Test und Architektur-Doku (`docs/architecture/agent-control.md`) | #522 | umgesetzt |

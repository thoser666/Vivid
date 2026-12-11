# Vivid-Steuerungs-API

Die Steuerungs-API liefert den API-Teil von [Issue #359](https://github.com/thoser666/Vivid/issues/359). CLI, Skripte, MCP-Clients und eigene Anwendungen nutzen dieselben Methoden und Sitzungsrechte, um ein verbundenes Gerät einzurichten, den Stream zu bedienen und Änderungen aus der Android-Oberfläche zu beobachten.

## Transport und Zugriff

Der bestehende LAN-Server bietet `GET /status`, `POST /start`, `POST /stop` und `GET /logs`. Der OBS-WebSocket ist eine ausgehende Verbindung von Vivid zu OBS Studio. Die Vivid-API hat einen eigenen Ktor-CIO-Listener mit `GET /api/v1/ws` als WebSocket-Upgrade am Loopback-Interface `127.0.0.1`. Clients auf dem Rechner erreichen diesen Listener über `adb forward` auf einem vom Nutzer autorisierten Android-Gerät. Die App zeigt den tatsächlichen Port an. Dieser Pfad nutzt dieselbe Implementierung in `standard` und `foss`. [Bestehender LAN-Server](../../core/src/main/java/com/vivid/core/remote/RemoteControlServer.kt), [OBS-Client](../../core/src/main/java/com/vivid/core/network/obs/OBSWebSocketClient.kt), [ADB-Portweiterleitung](https://developer.android.com/tools/adb#forwardports), [Ktor-WebSockets](https://ktor.io/docs/server-websockets.html).

- Der Nutzer aktiviert die **USB-Steuerung** in **Remote & Privacy**, wählt die erlaubten Aktionen und erzeugt lokal ein separates, befristetes Sitzungstoken. Die Verbindung prüft `Authorization: Bearer …` vor dem Upgrade. Widerruf und Ablauf schließen bestehende Sitzungen und sperren weitere Befehle. Der Safe Mode lässt den Listener aus.
- Berechtigungen gelten für jede Methode und jedes Ereignis. Lesen, Konfigurieren, Live-Steuerung, OBS-Aktionen, Zugangsdaten, Diagnose und Bildvorschau erhalten eigene Berechtigungen. Der Loopback-Dienst akzeptiert in dieser Version native Clients wie `vividctl`. Browser-Upgrades mit `Origin` werden abgewiesen. Der bestehende LAN-Listener bekommt die neue Route nicht registriert.
- Ein berechtigter Client kann Geräteberechtigungen und ausstehenden Zustimmungsbedarf abfragen. Android bestätigt Systemberechtigungen, MediaProjection, Dateiauswahl und interaktive OAuth-Anmeldung auf dem Gerät. Falls ein Start eine sichtbare Activity oder eine Freigabe benötigt, liefert die API einen konkreten Status, etwa `APP_NOT_FOREGROUND` oder `USER_ACTION_REQUIRED`. [Android-Vorgaben für Foreground Services](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start).
- Die Browseroberfläche und eine kontinuierliche Vorschau aus #359 können später denselben Vertrag über eine explizit aktivierte, verschlüsselte LAN-Verbindung verwenden. Für einen konkreten Android-Client auf demselben Gerät kann ein Binder/AIDL-Adapter dieselben Befehle an die Anwendungslogik delegieren. Der USB-Pfad liefert den Rechnerzugang für diese PR.

## Verwendung

Auf dem Android-Gerät in **Einstellungen** den Modus **Studio** wählen und **Remote & Datenschutz → USB-Steuerung** öffnen. Gewünschte Berechtigungen auswählen, die USB-Sitzung starten und den angezeigten Port verwenden. USB-Debugging und der Computer müssen in Android bereits autorisiert sein. Die CLI fragt interaktiv nach dem Token. Für wiederholte Aufrufe unterstützt sie eine lokale Tokendatei über `--token-file`. Fokus auf Bildkoordinaten benötigt eine sichtbare Kameravorschau.

```bash
python3 -m pip install websocket-client
python3 scripts/vividctl.py --device-port <port> capabilities
python3 scripts/vividctl.py --device-port <port> call profiles.list
python3 scripts/vividctl.py --device-port <port> call stream.preflight
python3 scripts/vividctl.py --device-port <port> watch
```

`--device` wählt bei mehreren ADB-Geräten die Seriennummer aus. Die Befehle leiten einen freien Host-Port weiter und entfernen die Weiterleitung am Ende. Über `--params-file -` liest `call` Parameter aus stdin. Schlüssel, Passwörter und Tokens können so übergeben werden, ohne sie als Prozessargumente zu hinterlegen. `upload <Datei>` liefert eine Medien-ID für Bild- und Videoquellen. Für eine explizit wiederholbare Live-Aktion kann der Client mit `--operation-id` denselben Bezeichner erneut verwenden.

### MCP und eigene Clients

`vivid_mcp.py` ist ein lokaler MCP-Server über stdio. Er veröffentlicht die für die aktuelle Vivid-Sitzung erlaubten Methoden als Werkzeuge mit typisierten Parametern. `vivid_app_info`, `vivid_stream_preflight` und `vivid_preview_capture` verwenden direkt die gleichnamigen RPC-Operationen. `vivid_plan` und `vivid_apply` nutzen dieselbe deklarative Konfiguration wie die CLI. Die Bildvorschau wird als MCP-Bild ausgeliefert. [MCP Python SDK](https://github.com/modelcontextprotocol/python-sdk).

```bash
python3 -m venv .venv
.venv/bin/python -m pip install 'mcp==2.3.0' 'websocket-client==1.9.2'
```

Beispiel für einen MCP-Host, der lokale Server über `mcpServers` einträgt. Die Pfade bezeichnen das Vivid-Checkout und seine virtuelle Umgebung.

```json
{
  "mcpServers": {
    "vivid": {
      "command": "/pfad/zu/Vivid/.venv/bin/python",
      "args": ["/pfad/zu/Vivid/scripts/vivid_mcp.py", "--debug-app", "com.vivid.foss.debug", "--scope", "READ"]
    }
  }
}
```

Für die manuelle USB-Kopplung erhält der MCP-Server `--device-port PORT --token-file DATEI`. Mit `--device SERIENNUMMER` lässt sich die Installation bei mehreren Geräten wählen. Zum Lesen und Ändern von Einstellungen werden `--scope READ --scope CONFIGURE` kombiniert. Debug-Clients mit denselben Rechten teilen die laufende Sitzung. Eine explizite Rechteänderung oder ein Widerruf beendet diese Sitzung und die bisherige MCP-Instanz kann sie nicht fortsetzen. `--credentials-file` liefert Zugangsdaten für `vivid_plan` und `vivid_apply` aus einer lokal vom Betreiber angegebenen Datei.

Python-Skripte können mit `PYTHONPATH=/pfad/zu/Vivid/scripts` direkt den gemeinsamen Client verwenden. Seine `connection()`-Methode unterstützt mehrere Aufrufe auf einer Verbindung und `events()` liefert Snapshot und Zustandsänderungen. Andere Sprachen verwenden nach `adb forward tcp:0 tcp:GERÄTEPORT` denselben WebSocket-Vertrag am ausgegebenen Host-Port. [Python-Client](../../scripts/vivid_client.py).

```python
from vivid_client import VividClient

client = VividClient(debug_app="com.vivid.foss.debug", scopes=["READ"])
with client.connection() as vivid:
    print(vivid.call("app.info"))
    print(vivid.call("stream.get"))
```

### Automatisierung über ADB im Debug-Build

Auf einem bereits autorisierten Testgerät öffnet `vividctl --debug-app` die Sitzung ohne Bedienung der Kopplungsseite. Der Client schreibt seine Anfrage mit Androids `run-as` in den privaten App-Cache und liest dort Port und Token. Der Debug-Einstiegspunkt ist Teil der Standard- und FOSS-Debug-Builds. Der Client startet die App beim ersten Zugriff und holt sie bei Bedarf ausdrücklich mit `--foreground` nach vorn. Android verwaltet weiterhin die Freigaben für USB-Debugging, Installation, Systemberechtigungen und Bildschirmaufnahme. [Android `run-as`](https://android.googlesource.com/platform/system/core/+/refs/heads/main/run-as/run-as.cpp).

```bash
python3 scripts/vividctl.py --debug-app com.vivid.foss.debug capabilities
python3 scripts/vividctl.py --debug-app com.vivid.debug --foreground call stream.preflight
python3 scripts/vividctl.py --debug-app com.vivid.debug --scope READ call app.info
python3 scripts/vividctl.py --debug-app com.vivid.debug revoke
```

Standardmäßig erhält der autorisierte Debug-Client alle Agentenrechte. Wiederholte `--scope`-Optionen beschränken sie. Weitere Befehle mit denselben Rechten verwenden die gültige Debug-Sitzung weiter und beziehen nach Ablauf eine neue. Eine manuell gekoppelte Sitzung bleibt unter Kontrolle der Android-Oberfläche.

`watch` setzt eine unterbrochene Debug-Sitzung mit denselben Rechten fort. Nach USB-Verlust, Ablauf oder App-Neustart erhält der Client einen neuen Snapshot mit Sequenz `0`. Die Wartezeit pro Unterbrechung beträgt standardmäßig 120 Sekunden und lässt sich mit `watch --reconnect-timeout SEKUNDEN` einstellen. `0` schaltet die Wiederverbindung ab. Widerruf und Wechsel der Debug-Rechte beenden die bisherige Subscription. Eine neue Kopplung erfolgt dann erst durch einen ausdrücklich gestarteten Befehl. Bei manueller Kopplung endet `watch`, sobald die Verbindung endet.

### Deklarative Konfiguration

Die Konfigurationsdatei kann `settings`, `profiles`, `widgets`, `scenes` und `activeProfile` enthalten. Einträge werden über einen eindeutigen Namen oder eine vorhandene Geräte-ID gefunden. Mit `id` lässt sich ein bestehender Eintrag umbenennen. Neu angelegte Widgets können in Szenen über `"@Name"` als `widgetId` und bei `WIDGET`-Quellen als `locator` referenziert werden. Eine fehlende Eigenschaft bleibt unverändert. Deklarierte Szenenlisten und Kompositionen ersetzen die jeweilige Eigenschaft. `activeProfile: null` hebt die Profilauswahl auf.

```json
{
  "settings": {"localOverlays.showFps": true},
  "profiles": [{"name": "Studio", "streamUrl": "rtmp://ingest.example/live", "videoBitrateKbps": 6000}],
  "widgets": [{"name": "Uhr", "type": "TEXT", "configuration": {"widgetShowTime": true}}],
  "scenes": [{"name": "Kamera", "widgets": [{"widgetId": "@Uhr"}]}],
  "activeProfile": "Studio"
}
```

```bash
python3 scripts/vividctl.py --debug-app com.vivid.foss.debug plan vivid.json > plan.json
python3 scripts/vividctl.py --debug-app com.vivid.foss.debug apply vivid.json --expect-plan plan.json
```

`plan` liest die Zustände und zeigt das Diff. `apply` nutzt dieselben Daten für die Revisionsprüfung und meldet jeden bestätigten Schritt. Mit `--expect-plan` prüft es zusätzlich das zuvor gespeicherte Diff gegen den aktuellen Stand. Bei einem Konflikt endet die Folge nach den bereits bestätigten Änderungen. Bei einem Verbindungsabbruch meldet der Client den Ausgang des letzten Schreibschritts als unbekannt. Ein erneutes `plan` liest den aktuellen Zustand. Für geschwärzte URL-Bestandteile zeigt das Diff einen Prüfhinweis, da nur der Ursprung lesbar ist. Beim Anwenden meldet die gespeicherte Revision, ob sich das Ziel geändert hat.

`--credentials-file` übergibt Zugangsdaten getrennt von der Konfiguration. Die separate JSON-Datei hat die Form `{"settings": {"chatBotApiKey": "…"}, "profiles": {"Studio": {"streamKey": "…"}}}`. Profilschlüssel beziehen sich auf den Namen oder die explizite ID des dazugehörigen Konfigurationseintrags. Inhalte der Zugangsdaten und geschwärzte URL-Bestandteile fehlen im Diff. Ein erneuter Aufruf ohne `--credentials-file` verwendet die gespeicherten Zugangsdaten weiter. Nur einer der Dateiparameter kann `-` für stdin verwenden.

### Zusammengesetzte Einzelbildvorschau

```bash
python3 scripts/vividctl.py --debug-app com.vivid.foss.debug --foreground preview vivid.jpg
```

`preview.capture` liefert ein JPEG des aktiven Vivid-Renderpfads mit höchstens 480 Pixeln an der längsten Seite. Szene, Widgets, Filter und eingeblendete Datenschutzmasken stammen aus der Ausgabe der Engine. Der Abruf erfordert das Recht `PREVIEW`, die sichtbare App und eine laufende Bildquelle mit den nötigen Android-Freigaben. Bei nicht bereitem oder stummgeschaltetem Bild meldet Vivid `PREVIEW_UNAVAILABLE`. Die CLI legt die Ausgabedatei neu an und gibt Dateiname und Bildgröße als JSON aus.

## Bedienumfang

Der Methodenkatalog liefert die aufrufbaren Methoden, ihre Parameter und die Rechte der aktuellen Sitzung.

| Bereich | Bedienung und Konfiguration |
|---|---|
| Streaming und Profile | Profile auflisten, anlegen, bearbeiten, löschen, umsortieren und aktivieren oder deaktivieren. Plattform, primäres und optionales zweites Ziel, TLS, Encoder, Codec, Auflösung, FPS, Bitrate, GOP, Low-Light, Fallback, adaptive Bitrate, Replay-Audio und Twitch-Kanaldaten einstellen. Preflight, Start, Stop und Abbruch während der Vorbereitung auslösen. Aktiven Stream und Zielzustände beobachten. |
| OBS | Profilspezifische Verbindung verwalten und testen. Vorhandene OBS-Aktionen für Szenen, Streaming, Aufnahme, Audio-Mute, Sync-Offset, Screenshot und Blackout anbieten. Verfügbare Szenen und Eingänge anhand ihrer Kennungen auflisten. |
| Kamera, Quellen und Replay | `camera.get` zeigt Objektive, USB-Geräte und Reglerbereiche. Kamera-Methoden schalten Objektiv, Zoom, Fokus, Belichtung, Weißabgleich und Lampe. Filter, LUT und Farbraum sind Live-Aktionen. Presets, Stabilisierung, Spiegelung und Kameramodus sind Einstellungen. `source.select` wählt die Quelle. Replay-Methoden starten oder beenden die Aufnahme, zeigen Clips und löschen einzelne Einträge. |
| Szenen, Widgets und Medien | `scenes.*` und `widgets.*` verwalten Definitionen, Reihenfolge, Ebenen, Geometrie, Sichtbarkeit und Übergänge. `scenes.activate` übernimmt die gespeicherte Szene in die Engine. `scenes.setAutoSwitch` konfiguriert den automatischen Wechsel. `pomodoro.*` steuert die Timer. `assets.*` übernimmt PNG, JPEG, WebP und MP4 in privaten App-Speicher. |
| Chat, Bot und Twitch | Kanal und Plattform-Overlays, Emotes, Layout, Farben und Testaktionen konfigurieren. Bot-Modus, Konten, LLM-Anbieter, Modelle, Prompts, Limits, Moderation und Owner-Einstellungen verwalten. Twitch-Anmeldung und Notification-Listener führen bei Bedarf zum lokalen Freigabeschritt. |
| Erscheinungsbild, Datenschutz und Diagnose | Betriebsmodus, vorhandene Anzeigeoptionen, Theme und Akzent ändern. Privatzonen, Unschärfe und weitere Filter konfigurieren. Telemetrie-Einstellungen nur bei Verfügbarkeit im Flavor anzeigen. Version, Update-Status, verfügbare Diagnosewerte und geschwärzte Logs lesen. Kopplung, Widerruf und die Rechte der Agentensteuerung werden am Gerät verwaltet. |

## API-Vertrag

- `/api/v1/ws` verwendet Nachrichten im Format von JSON-RPC 2.0. Vivid v1 nimmt einzelne Aufrufe mit `id` und benannten Parametern entgegen. `capabilities.get` liefert den Methodenkatalog, den Zugriff per `allowed` und die Eingabeform per `inputSchema` als JSON Schema. Das bisherige Feld `params` bleibt für bestehende Clients verfügbar. `camera.get`, `stream.preflight` und `app.info` melden Hardware-, Berechtigungs- und Flavor-Informationen. [JSON-RPC 2.0](https://www.jsonrpc.org/specification).
- Mit `source.select` und `kind: UVC` wählt der Client ein USB-Gerät über `id` aus `camera.get.uvcDevices`. Ohne `id` verwendet Vivid das erste aufgelistete Gerät. Für UVC-Quellen im Szenengraphen liefert derselbe Eintrag den `locator`. Die USB-Freigabe erfolgt auf Android.
- Persistente Änderungen verwenden typisierte Felder und die zuletzt gelesene `expectedRevision`. Die Revision ist eine Zeichenkette aus dem Inhalt derselben DataStore-Ressource. Prüfung, Validierung und Schreiben erfolgen in einer Transaktion. Lokale UI-Änderungen sind beim nächsten Vergleich sichtbar. Bei `REVISION_CONFLICT` liest der Client die Ressource erneut und entscheidet über die Änderung. Nach einem Prozessneustart werden Revisionen neu bezogen.
- Profiländerungen melden `effective: nextStart`. Live-Aktionen setzen explizite Zielwerte. `camera.setTorch` erwartet etwa `enabled`. `stream.start` bestätigt die Annahme und `stream.get` oder `state.changed` meldet das tatsächliche Ergebnis.
- `events.subscribe` liefert einen Snapshot aus Ressourcenrevisionen und Laufzeitstatus. Danach folgen `state.changed`-Nachrichten mit Sequenznummern. Nach einer Unterbrechung bezieht der Client einen frischen Snapshot. Start, Stop, Replay-Aufnahme und OBS-Screenshot erwarten eine `operationId`. Die Sitzung hält die letzten 128 Belege für Wiederholungen innerhalb ihrer Laufzeit. Nach einem Prozessneustart prüft der Client den Zustand vor einer erneuten Live-Aktion.
- Schlüssel, Passwörter und Tokens sind nur schreibbar. Antworten und Events melden höchstens, ob ein Wert gesetzt ist. Das gilt auch für Werte in URLs, Logs und Fehlermeldungen. Ändert der Client das Ziel einer vorhandenen Zugangsdatenkonfiguration, muss er die Zugangsdaten explizit ersetzen oder entfernen. Der Medien-Upload prüft Typ und Größe und gibt eine ID zurück. Eingaben verwenden ausschließlich freigegebene Methoden und Felder.

Der Client liest die echte Revision aus `profiles.list` und sendet sie zusammen mit den geänderten Feldern. `profiles.update` antwortet mit der bereinigten Profilliste, Auswahl und neuer Revision.

```json
{"jsonrpc":"2.0","id":"42","method":"profiles.update","params":{"id":"profile-1","expectedRevision":"<revision>","changes":{"videoBitrateKbps":6000}}}
```

## Architektur

`AgentControlServer` verwaltet den Loopback-Listener, die Sitzung und das RPC-Format. `VividAgentOperations` verbindet die Methoden per Hilt mit den Fachoperationen. WebSocket-Nachrichten und RPC-Antworten sind auf 256 KiB begrenzt. Die Sitzung erlaubt vier parallele Verbindungen. Uploads besitzen je nach Medientyp eigene Größen- und Speichergrenzen. [Listener](../../core/src/main/java/com/vivid/core/remote/AgentControlServer.kt), [Methodenkatalog](../../app/src/main/java/com/vivid/irlbroadcaster/remote/VividAgentOperations.kt).

`SettingsRepository`, `SceneRepository` und `ZoneRepository` schreiben DataStore und vergleichen Ressourcenrevisionen innerhalb der jeweiligen Transaktion. `StreamStartCoordinator`, `StreamingEngine` und `SceneController` übernehmen Live-Aktionen. OBS-Befehle nutzen denselben Client und werten dessen Request-Antwort aus. DataStore-Flows und Zustandsquellen der Engine liefern Ereignisse für lokale und entfernte Änderungen. [Profile](stream-profiles.md), [Szenen und Widgets](scenes-widgets.md), [vividctl](../../scripts/vividctl.py).

## Abnahme

- Der Agent erkennt die Fähigkeiten eines angeschlossenen Geräts und kann ein Profil mit zwei Zielen, eine OBS-Verbindung, Chat, Kamera, Szenen und Widgets konfigurieren. Die Werte werden in der Android-Oberfläche angezeigt und sind nach einem Neustart erhalten. Eine UI-Änderung erscheint beim Client ohne erneute Kopplung.
- Ein gleichzeitiger UI-Schreibzugriff führt bei einem veralteten RPC-Stand zu einem Konflikt. Eine ungültige Mehrfeldänderung hinterlässt keine Teiländerung. Tests decken bestehende Profil- und Szenendaten, unbekannte Felder sowie Grenzen für Bitrate, GOP und Kameraeigenschaften ab.
- Ein Gerätetest über USB prüft Preflight, Start an einem Test-Ingest, Szenenwechsel, Kameraaktion, Replay, Stop und Wiederverbindung. Er prüft außerdem fehlende Rechte, verweigerte Aufnahmefreigabe und die Abbildung von `PREPARING` bis zum tatsächlichen Ergebnis. Die OBS-Aktionen werden gegen eine Testinstanz geprüft.
- Transporttests prüfen Loopback-Bindung, Kompatibilität der vier HTTP-Routen, ungültige und widerrufene Tokens, fehlende Methodenrechte, Sitzungsablauf und Größenlimits. Test-Zugangsdaten erscheinen in keiner Antwort, keinem Ereignis und keinem Log. `standard` und `foss` erhalten jeweils einen Build und einen Verbindungstest.

Der Geräte-Smoke-Test `AgentControlInstrumentedTest` öffnet die Agentensteuerung in der Oberfläche, prüft eine Lesesitzung und deren Widerruf und ändert in einer zweiten Sitzung eine gespeicherte Overlay-Einstellung. Er prüft auch den Konflikt einer veralteten Revision und stellt den ursprünglichen Wert wieder her. Auf einer dedizierten Testinstallation von Standard oder FOSS wird er mit `-e runAgentControl true` aktiviert. [Gerätetest](../../app/src/androidTest/java/com/vivid/irlbroadcaster/AgentControlInstrumentedTest.kt).

Der Live-Test derselben Klasse wird mit `-e runAgentLive true` aktiviert. Zwei lokale RTMP-Empfänger akzeptieren die ausgehenden Streams unter den mit `-e localRtmpPort PORT` und `-e localSecondaryRtmpPort PORT` angegebenen Ports. Mit `adb reverse tcp:PORT tcp:PORT` erreicht das Gerät jeweils den Empfänger auf dem Testrechner. Der Test legt Profil, Szene und Widget über WebSocket an, prüft die ausstehende Bildschirmfreigabe, aktiviert einen Kamerafilter, zeichnet einen lokalen Replay auf und prüft nach dem Stoppen den Status über eine neue WebSocket-Verbindung.

Der Hosttest `python3 scripts/test_vividctl.py` prüft Diff, Revisionskonflikte, Schreibrechte und Wiederverbindung. `python3 scripts/test_vivid_mcp.py` prüft über das MCP SDK die Werkzeuge, ihre Rechte, die Konfiguration, das Bildformat und den Umgang mit einem widerrufenen Zugriff. Der End-to-End-Test verwendet eine dedizierte Debug-Installation mit Kamera- und Mikrofonberechtigungen, ein bereits autorisiertes ADB-Gerät sowie `websocket-client`, `ffmpeg` und `ffprobe` auf dem Rechner. Er startet die App neu, prüft `plan/apply`, den nächsten Watch-Snapshot nach dem Prozessneustart, das JPEG und den Widerruf. Zwei lokale Empfänger bestätigen Video. Der Test stellt die geänderten Einstellungen wieder her und entfernt seine Daten und Weiterleitungen.

```bash
python3 scripts/test_vivid_agent_device.py --device SERIENNUMMER --debug-app com.vivid.foss.debug
python3 scripts/test_vivid_agent_device.py --device SERIENNUMMER --debug-app com.vivid.debug
```

Der optionale OBS-Test verwendet eine isolierte lokale OBS-Instanz mit der Szene `Vivid Agent Fixture` und dem Audioeingang `Vivid Fixture Audio`. `VIVID_TEST_OBS_PORT` und `VIVID_TEST_OBS_PASSWORD` aktivieren ihn. Für den zusätzlichen RTMP-Test zeigt der OBS-Streamdienst auf einen lokalen Testempfänger und `VIVID_TEST_OBS_INGEST=local` aktiviert die Übertragung. `VIVID_TEST_OBS_CAPTURE` zeigt auf die Datei des Empfängers, `VIVID_TEST_OBS_RECORDINGS` auf das temporäre Aufnahmeverzeichnis von OBS. [OBS-Test](../../app/src/test/java/com/vivid/irlbroadcaster/remote/AgentObsTest.kt).

Die Agentensteuerung nutzt dieselbe Streaming-Pipeline wie die App und setzt in beiden Varianten auf Ktor und Android-Plattformwerkzeuge. [Vivid-Vision](../vision.md), [Remote-Control-Roadmap](../../RELEASE.md).

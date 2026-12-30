# Audiokette, Mikrofon-Mute und Pegelanzeige

Die Audiokette (#583) verarbeitet das Mikrofonsignal auf dem Gerät, bevor es
an den Encoder geht. Mute und Pegelanzeige (#483) zeigen den tatsächlichen
Mikrofonzustand im Streaming-Screen und in der Benachrichtigung.

## Signalfluss

```
Mikrofon-PCM16 → Mute → Pegel-Tap → Noise Gate → AGC → Limiter → Encoder
```

- Eingang: 32 kHz, Stereo, PCM16. Intern wird in Float gerechnet und stereo-
  gekoppelt (ein Gain für beide Kanäle).
- Der Prozessor arbeitet ohne Lookahead und ohne Allokation pro Paket im
  Normalbetrieb; Puffer und Frame werden wiederverwendet.
- Die Kette ist reines Kotlin und nutzt keine Plattform-`AudioEffect`-API. Sie
  funktioniert daher auch im FOSS-Build und ohne Geräte-Effekte.

## Mute und Pegel

- **Mute** sendet stille PCM-Pakete mit derselben Größe und demselben
  Zeitstempel. Die Verbindung und der Encoder bleiben aktiv; es gibt keinen
  Teardown. Beim Mute werden die Filter zurückgesetzt. Beim Unmute folgen ein
  10-ms-Fade-in und AGC bei 0 dB.
- **Pegel-Tap** sitzt nach Mute und vor Gate, AGC und Limiter. Stille meldet
  `-120 dBFS`. Der Peak-Hold wird mitgeführt.
- Die Runtime-Daten (`MicAudioState`) werden auf 20 Hz (50 ms) gedrosselt
  ausgegeben; Zustandswechsel wie Gate oder Mute kommen sofort.
- **Bypass:** Ist die Kette aus, läuft der Original-Frame byte-identisch durch.
  Bei einer Verarbeitungs-Exception geht der Pfad fail-open weiter; bei Mute
  bleibt das Null-PCM erhalten.
- **Diagnosegründe (`MicBypassReason`):** `CHAIN_DISABLED`, `NON_MIC_INPUT`,
  `UNSUPPORTED_SCHEMA`, `PROCESSING_ERROR`, `LEGACY_PATH`.

## Presets

Die gespeicherten Parameter sind maßgeblich. `presetId` markiert nur die
gewählte Auswahl; eine Änderung an einem Regler wechselt auf `CUSTOM`.

| Preset | Gate | AGC | Limiter |
|--------|------|-----|---------|
| `OFF` | Kette aus | — | — |
| `QUIET_ROOM` | Standardwerte: Schalter an, Schwelle -48 dB, Hysterese 6 dB, Hold 150 ms, Floor -30 dB | Ziel -18 dB, +12/-6 dB | Decke -1 dB |
| `OUTDOORS_WIND` | Schalter an, Schwelle -38 dB, Hysterese 8 dB, Hold 120 ms, Floor -24 dB | Ziel -18 dB, +9/-9 dB | Decke -1.5 dB |
| `LOUD_CROWD` | Schalter aus | Ziel -18 dB, +3/-12 dB | Decke -1 dB |
| `CUSTOM` | aktuelle Werte | aktuelle Werte | aktuelle Werte |

Eigene Presets speichern die aktuellen Werte unter einem Namen. Es gibt
maximal 8 eigene Presets (`MAX_USER_PRESETS`).

## Persistenz und Schema-Version

Die Konfiguration liegt in einer eigenen DataStore-Datei (`AudioChainRepository`,
Schlüssel `audio_chain_config`), getrennt von `StreamProfile` und `AppSettings`.
Das Dokument ist versioniert (`AudioChainDocument.schemaVersion`, aktuell `1`)
und enthält `muted`, `chainEnabled`, `presetId`, `parameters` und `userPresets`.

- Fehlerhaftes JSON oder `schemaVersion < 1`: Defaults werden verwendet, ein
  `CORRUPT`-Hinweis wird gesetzt; das Rohdokument bleibt bis zur nächsten
  Änderung erhalten.
- `schemaVersion > 1`: Die Kette wird nicht angewendet (`FUTURE_SCHEMA`,
  `writable=false`), und das Dokument wird nie von einer älteren App
  überschrieben.
- Werte werden beim Laden normalisiert und auf sichere Grenzen geklemmt.

## Oberfläche

- **Streaming-Screen:** In der unteren Steuerzeile sitzen der Mute-Umschalter
  (48 dp, `Role.Switch`, `stateDescription`), der Pegelbalken mit stabiler
  Null-Linie und der textuelle Gate-/Bypass-Status. Die Preset-Auswahl öffnet
  sich aus dem Controls-Menü.
- **Benachrichtigung:** Bei Mute zeigt der laufende Stream den Mute-Status; sie
  kann dem Mute-Zustand nicht widersprechen.
- **Stille-Wächter:** Läuft der Stream (`StreamingState.Streaming`), ist das
  Mikrofon nicht stumm und bleibt der gemessene Eingangspegel 10 s lang bei
  höchstens -90 dBFS, erscheint eine eigene Benachrichtigung mit hoher
  Priorität („Kein Mikrofon-Ton“). Der Wächter prüft alle 500 ms, auch wenn bei
  Stille kein neuer Zustand eintrifft. Sobald Ton zurückkommt, das Mikrofon
  stumm geschaltet oder der Stream beendet wird, verschwindet die
  Benachrichtigung. Pfade ohne gemessenen Mikrofonpegel (`LEGACY_PATH`,
  `NON_MIC_INPUT`, `UNSUPPORTED_SCHEMA`, `PROCESSING_ERROR`) lösen keinen
  Fehlalarm aus. Ohne `POST_NOTIFICATIONS` wird keine Benachrichtigung
  eingeblendet.
- **Einstellungen → Audio:** Kette ein/aus, Mute, Presets, eigene Presets,
  Regler für Gate, AGC und Limiter sowie Live-Diagnose (Pegel, Peak-Hold, Gate,
  AGC-Gain, Limiter, Bypass-Grund). Bei ausgeschalteter Kette sind die Regler
  deaktiviert.

## Grenzen und offene Punkte

- Die Verarbeitung hängt nur am Mikrofonpfad der Szene
  (`SceneAudioInputKind.MICROPHONE`). Datei-Audio und Stille bleiben
  unverändert; bei einem Quellwechsel werden die Filter zurückgesetzt.
- Der alte Pfad (`MultiCamera2`/`prepareAudio`) kann die Kette nicht
  einhängen. Er zeigt den Bypass-Grund `LEGACY_PATH` sichtbar in der Diagnose.
- Es gibt keine Offline-/Hardware-Messung im CI. Die Geräteprüfung mit einem
  zweiten Zuhörer (Mute/Unmute, Headset-/Lautsprecherroute) und mit
  entzogener Mikrofonberechtigung ist ein manueller Schritt und in diesem
  Stand nicht protokolliert.
- Mikrofon-Verwaltung, Auto-Switch für externe Mikrofone und Sync-Offset sind
  nicht Teil dieser Änderung.

## Tests

- `AudioChainSettingsTest`: Presets, Normalisierung, Schema-Grenzen.
- `AudioChainRepositoryTest`: Defaults, kaputtes JSON, Zukunftsschema,
  Schreibschutz, eigene Presets.
- `MicrophoneAudioProcessorTest`: Bypass, Mute/Unmute, Gate-Hysterese/Hold,
  AGC-Grenzen und Einfrieren, Limiter-Decke, Paketgrenzen.
- `SceneAudioRouterSourceTest`: Mikrofonroute, Mute, Quellwechsel, Zustand.
- `StreamingViewModelTest`, `SceneEncoderSessionTest`: Persistenz, Weitergabe
  an Engine/Session, Mute und Preset-Auswahl.
- `StreamingScreenRobolectricTest`, `SettingsAudioScreenRobolectricTest`,
  `AudioChainSettingsViewModelTest`: Semantik, 48-dp-Schalter, Menü, Dialog,
  Regler und Diagnose.
- `MicSilenceWatchdogTest`: Haltedauer, Rücksetzen durch kurzen Ton, Mute,
  Nicht-Live-Zustände, Schwellwertgrenze, gemessene vs. nicht gemessene Pfade.
- `StreamingServiceMicSilenceWatchdogTest`: Benachrichtigung nach 10 s mit
  hoher Priorität, Entfernen bei Ton/Mute/Stopp, kein Alarm bei nicht
  messbaren Pfaden oder in Nicht-Live-Zuständen.

# Audiokette, Mikrofon-Mute und Pegelanzeige

Die Audiokette (#583) verarbeitet das Mikrofonsignal auf dem Gerät, bevor es
an den Encoder geht. Mute und Pegelanzeige (#483) zeigen den tatsächlichen
Mikrofonzustand im Streaming-Screen und in der Benachrichtigung. Der
Sync-Offset verzögert das Mikrofon-Audio relativ zum Video. Fehlgeschlagene
`prepareAudio()`-/`prepareVideo()`-Aufrufe nennen ihre Ursache sichtbar in der
App.

## Signalfluss

```
Mikrofon-PCM16 → Mute → Pegel-Tap → Noise Gate → AGC → Limiter → Sync-Offset → Encoder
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
- **Bypass:** Sind Kette und Sync-Offset aus (0 ms), läuft der Original-Frame
  byte-identisch durch. Ist nur die Kette aus und der Sync-Offset größer als 0,
  wird der unveränderte Frame verzögert. Bei einer Verarbeitungs-Exception geht
  der Pfad fail-open weiter; bei Mute bleibt das Null-PCM erhalten.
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

## Sync-Offset

Der Sync-Offset ist ein positiver Wert von 0 bis 500 ms (`MAX_SYNC_OFFSET_MS`).
Er verzögert das Mikrofon-Audio relativ zum Video, damit Bild und Ton besser
zusammenpassen. Kürzere Werte als 0 ms kann der Echtzeit-Pfad nicht ausgeben;
Audio kann nur später, nicht früher beim Encoder ankommen.

- Der Prozessor schiebt die PCM16-Stereo-Frames durch einen Ringpuffer. Die
  Verzögerung ist sample-genau (`ms × 32 kHz / 1000` Frames) und arbeitet ohne
  Allokation pro Paket im Normalbetrieb.
- Die Verzögerung sitzt nach dem Limiter. Der Pegel-Tap misst weiterhin den
  aktuellen Eingang, nicht das verzögerte Signal.
- Der Sync-Offset wirkt auch bei ausgeschalteter Audiokette. Bei 0 ms bleibt der
  Bypass byte-identisch.
- Ein Quellwechsel (`resetForSource`), Mute/Unmute und eine geänderte
  Offset-Zahl leeren den Ringpuffer. So kann nach einem Mute kein altes Audio
  austreten. Beim Unmute startet der Puffer mit Stille.
- Der Sync-Offset gilt nur für den Mikrofonpfad der Szene. Datei-Audio, Stille
  und der alte Pfad (`MultiCamera2`/`prepareAudio`) bleiben unverändert.

## Persistenz und Schema-Version

Die Konfiguration liegt in einer eigenen DataStore-Datei (`AudioChainRepository`,
Schlüssel `audio_chain_config`), getrennt von `StreamProfile` und `AppSettings`.
Das Dokument ist versioniert (`AudioChainDocument.schemaVersion`, aktuell `2`)
und enthält `muted`, `chainEnabled`, `presetId`, `parameters`, `userPresets` und
`syncOffsetMs`.

- Fehlerhaftes JSON oder `schemaVersion < 1`: Defaults werden verwendet, ein
  `CORRUPT`-Hinweis wird gesetzt; das Rohdokument bleibt bis zur nächsten
  Änderung erhalten.
- Dokumente mit `schemaVersion 1` (ohne `syncOffsetMs`) werden geladen, mit
  `syncOffsetMs = 0` ergänzt und beim nächsten Schreiben auf Schema 2 gehoben.
- `schemaVersion > 2`: Die Kette wird nicht angewendet (`FUTURE_SCHEMA`,
  `writable=false`), und das Dokument wird nie von einer älteren App
  überschrieben. Eine App auf Schema 1 behandelt Schema 2 genauso.
- Werte werden beim Laden normalisiert und auf sichere Grenzen geklemmt;
  `syncOffsetMs` wird auf 0 bis 500 ms begrenzt.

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
- **Einstellungen → Audio:** Kette ein/aus, Mute, Sync-Offset (0 bis 500 ms),
  Presets, eigene Presets, Regler für Gate, AGC und Limiter sowie Live-Diagnose
  (Pegel, Peak-Hold, Gate, AGC-Gain, Limiter, Sync-Offset, Bypass-Grund). Bei
  ausgeschalteter Kette sind die Regler für Gate, AGC und Limiter deaktiviert;
  der Sync-Offset bleibt editierbar.

## Vorbereitungsfehler in der UI

- Scheitert `prepareAudio()` oder `prepareVideo()` beim Stream-Start, setzt die
  Engine eine eigene, lokalisierte Fehlerursache: `streaming_error_audio_preparation`
  für Audio, `streaming_error_video_preparation` für Video. Scheitern beide
  Schritte oder schlägt eine andere Quelle fehl, bleibt
  `streaming_error_encoder_preparation` („Audio/Video konnte nicht vorbereitet
  werden“).
- Das gilt für den Kamera-Pfad (`MultiCamera2`) und die Szenen-Session
  (`SceneEncoderSession.lastPreparationFailure`). Ein Video-Fehler überspringt
  die Audio-Vorbereitung; der Grund nennt dann Video.
- Die lokalisierte Ursache erscheint im Streaming-Screen als Fehlerbanner mit
  `streaming_error_prefix` und bleibt sichtbar, bis der Nutzer es antippt oder
  einen neuen Start versucht. Rohe Bibliotheksfehler (`reason` ohne `reasonRes`)
  verschwinden weiterhin nach drei Sekunden.
- Die Benachrichtigung nutzt denselben lokalisierten Text
  (`StreamingServiceSupport.failureText`).

## Grenzen und offene Punkte

- Die Verarbeitung hängt nur am Mikrofonpfad der Szene
  (`SceneAudioInputKind.MICROPHONE`). Datei-Audio und Stille bleiben
  unverändert; bei einem Quellwechsel werden die Filter zurückgesetzt.
- Der alte Pfad (`MultiCamera2`/`prepareAudio`) kann die Kette und den
  Sync-Offset nicht einhängen. Er zeigt den Bypass-Grund `LEGACY_PATH` sichtbar
  in der Diagnose.
- Es gibt keine Offline-/Hardware-Messung im CI. Die Geräteprüfung mit einem
  zweiten Zuhörer (Mute/Unmute, Headset-/Lautsprecherroute) und mit
  entzogener Mikrofonberechtigung ist ein manueller Schritt und in diesem
  Stand nicht protokolliert.
- Mikrofon-Verwaltung und Auto-Switch für externe Mikrofone sind nicht Teil
  dieser Änderung.
- Die tatsächliche Wirkung des Sync-Offsets auf Bild und Ton ist nicht im CI
  messbar; eine manuelle Prüfung mit einem zweiten Gerät steht aus.

## Tests

- `AudioChainSettingsTest`: Presets, Normalisierung, Schema-Grenzen.
- `AudioChainRepositoryTest`: Defaults, kaputtes JSON, Zukunftsschema,
  Schreibschutz, eigene Presets.
- `MicrophoneAudioProcessorTest`: Bypass, Mute/Unmute, Gate-Hysterese/Hold,
  AGC-Grenzen und Einfrieren, Limiter-Decke, Paketgrenzen; Sync-Offset
  (sample-genaue Verzögerung im Bypass und nach der Kette, Pegel sofort,
  Puffer-Reset bei Quellwechsel und Mute/Unmute).
- `SceneAudioRouterSourceTest`: Mikrofonroute, Mute, Quellwechsel, Zustand;
  Sync-Offset nur auf Mikrofon-PCM, Datei-Audio bleibt unverändert.
- `StreamingViewModelTest`, `SceneEncoderSessionTest`: Persistenz, Weitergabe
  an Engine/Session, Mute und Preset-Auswahl; Vorbereitungsgrund Audio/Video.
- `StreamingEngineTest`, `StreamingEngineSceneOutputTest`: getrennte
  Audio-/Video-Fehlerursachen im `StreamingState.Failed`.
- `StreamingScreenRobolectricTest`, `SettingsAudioScreenRobolectricTest`,
  `AudioChainSettingsViewModelTest`: Semantik, 48-dp-Schalter, Menü, Dialog,
  Regler, Sync-Offset und Diagnose; dauerhaft sichtbares Fehlerbanner bei
  lokalisierter Ursache.
- `MicSilenceWatchdogTest`: Haltedauer, Rücksetzen durch kurzen Ton, Mute,
  Nicht-Live-Zustände, Schwellwertgrenze, gemessene vs. nicht gemessene Pfade.
- `StreamingServiceMicSilenceWatchdogTest`: Benachrichtigung nach 10 s mit
  hoher Priorität, Entfernen bei Ton/Mute/Stopp, kein Alarm bei nicht
  messbaren Pfaden oder in Nicht-Live-Zuständen.

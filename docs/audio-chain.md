# Audiokette, Mikrofon-Mute und Pegelanzeige

Die Audiokette (#583) verarbeitet das Mikrofonsignal auf dem Gerät, bevor es
an den Encoder geht. Mute und Pegelanzeige (#483) zeigen den tatsächlichen
Mikrofonzustand im Streaming-Screen und in der Benachrichtigung. Der
Sync-Offset verzögert das Mikrofon-Audio relativ zum Video. Drei getrennte
Audio-Busse (#649) mischen Mikrofon, Szenen-Medien und App-Cues vor dem
Encoder. Fehlgeschlagene `prepareAudio()`-/`prepareVideo()`-Aufrufe nennen ihre
Ursache sichtbar in der App.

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

## Audio-Busse und Bus-Presets (#649)

Drei Busse werden getrennt eingestellt und dann gemischt:

- `MICROPHONE`: Mikrofon der Szene. Die Mikrofonkette (Mute, Pegel-Tap, Gate,
  AGC, Ketten-Limiter) und der Sync-Offset laufen vor dem Mikrofon-Bus.
- `MEDIA`: nur Szenen-Datei- und Video-Audio (`SceneFileAudioSource` in der
  Szenen-Session).
- `CUES`: nur App-Cues. Darunter fallen keine Systemtöne,
  Benachrichtigungstöne, Audio aus der Bildschirmaufnahme oder wiedergegebenes
  Geräte-Audio.

```
Mikrofon-PCM → Mute → Pegel-Tap → Gate → AGC → Ketten-Limiter → Sync-Offset ─┐
                                                                             ├─ [MICROPHONE-Bus: Gain → Bus-Mute → Bus-Limiter] ─┐
Szenen-Datei/Video-PCM ──────────────────────────────────────────────────────┤                                                  ├─ Summe → Safety-Limiter → Encoder
App-Cue-PCM ─────────────────────────────────────────────────────────────────┴─ [MEDIA-Bus: Gain → Bus-Mute → Bus-Limiter] ───────┤
                                                                                 [CUES-Bus:  Gain → Bus-Mute → Bus-Limiter] ────────┘
```

Bus-Strips:

- `AudioBusStrip` enthält `gainDb` (-60 bis +12 dB), `muted` und `limiter`
  (`LimiterSettings`, Decke -12 bis 0 dB). Standard: Gain 0 dB, nicht stumm,
  Limiter an mit Decke -1 dB und Release 80 ms.
- Der Ketten-Limiter bleibt vor dem Sync-Offset und Teil des Mikrofon-Presets.
  Der Mikrofon-Bus-Limiter sitzt nach Bus-Gain und Bus-Mute und wirkt auch bei
  ausgeschalteter Kette.
- Mikrofon-Mute (`muted`) sendet wie bisher Stille und leert den
  Sync-Offset-Ringpuffer. Bus-Mute blendet in 10 ms aus und lässt den
  Ringpuffer weiterlaufen. Das alte Feld `muted` ist nur noch ein Spiegel von
  `busMix.microphone.muted`.
- Der Safety-Limiter nach der Summe ist immer an, mit Decke -1 dB und Release
  80 ms. Er ist nicht einstellbar.

Mixer (`AudioBusMixer` in `feature-streaming`):

- `AudioBus` (`MICROPHONE`, `MEDIA`, `CUES`), `BusInput` (`push`, `drained`),
  `AudioBusMixer` (`configure`, `input`, `bind`, `clockSource`, `render`,
  `reset`, `micState`, `snapshot`).
- Jeder Bus hat einen festen FIFO von 40 ms (2 Pakete à 20 ms bei 32 kHz
  stereo). `render` entnimmt pro Bus ein Paket; fehlende Frames werden mit
  Stille gefüllt und als Unterlauf gezählt. Mehr als 40 ms im Puffer verwerfen
  das älteste Paket und zählen einen Überlauf.
- Den Takt gibt die aktive Primärquelle vor: Mikrofon, sonst Medien, sonst
  Cues. Bei Cues löst der Cue-Aufruf (`pushCue`) den `render`-Aufruf aus; einen
  eigenen Timer gibt es nicht. Busse werden am FIFO-Anfang ausgerichtet, die
  Cue-Zeit ist auf etwa ±20 ms genau.
- Nach dem Aufwärmen gibt es keine Allokation pro Paket. Bus-Gain und Mute
  laufen als 10-ms-Rampe; Bus- und Safety-Limiter arbeiten ohne Lookahead.
- Eine Exception in einem Bus setzt nur diesen Bus zurück und liefert dort
  Stille. Die anderen Busse laufen weiter. Bei einem Mikrofonfehler meldet
  `MicAudioState` zusätzlich `PROCESSING_ERROR`.
- `SceneAudioRouterSource` hält einen Mikrofon- und einen Medien-Platz plus den
  Cue-Eingang; alle dürfen gleichzeitig laufen. Ein Quellwechsel leert nur den
  betroffenen Bus. Datei-EOF und Dateifehler liefern nur auf dem Medienbus
  Stille.
- `MicAudioState` bleibt eine abgeleitete Sicht auf Mikrofonbus und
  Mikrofonkette. `AudioBusMixState` liefert je Bus `levelDbfs`,
  `peakHoldDbfs`, `limiterActive`, `underrunCount` und `overflowCount`,
  gedrosselt auf 20 Hz.

Bus-Presets (`AudioBusPresetId`), Gain in dB:

| Preset | Mikrofon | Medien | Hinweise |
|--------|----------|--------|----------|
| `BALANCED` | 0, Limiter -1 | 0, Limiter -1 | 0, Limiter -1 |
| `MIC_PRIORITY` | +3, Limiter -1 | -6, Limiter -1 | -6, Limiter -1 |
| `MEDIA_PRIORITY` | -3, Limiter -1 | +3, Limiter -1 | 0, Limiter -1 |
| `SILENCE` | Mute an, 0 | Mute an, 0 | Mute an, 0 |
| `CUSTOM` | aktuelle Werte | aktuelle Werte | aktuelle Werte |

- Eine manuelle Änderung an einem Bus-Regler setzt `busPresetId = CUSTOM`.
- Eigene Bus-Presets speichern die drei Strips unter einem Namen, maximal 8.
- Mikrofon-Ketten-Presets und Bus-Presets sind unabhängig.

Szenenbindung:

- `StreamScene.audioBusPresetId` nennt ein festes Bus-Preset oder `user:<id>`.
  `null` bedeutet: Bus-Mix beim Szenenwechsel nicht ändern.
- Beim Anwenden einer Szene ruft `SceneController`
  `AudioChainRepository.applySceneBusPreset` auf. Eine unbekannte oder
  gelöschte Referenz behält den Mix und setzt einen Hinweis; der Streaming-Screen
  zeigt ihn als Meldung und leert ihn beim Antippen.
- Das Preset wirkt nur beim Szenenwechsel. Spätere manuelle Änderungen bleiben
  bis zum nächsten Szenenwechsel.

Cues:

- `AppCueSource` lädt PCM16-Stereo-Frames für den `CUES`-Bus. Eine fehlende oder
  unlesbare Cue liefert `null`, schreibt einen Log-Eintrag und der Bus sendet
  Stille. `SceneEncoderSession.pushCue` mischt Cue-PCM in den Bus.
- Eine Cue-Auslöse-UI und eine Cue-Bibliothek sind noch nicht Teil dieser
  Änderung (offene Entscheidung in #649).

## Persistenz und Schema-Version

Die Konfiguration liegt in einer eigenen DataStore-Datei (`AudioChainRepository`,
Schlüssel `audio_chain_config`), getrennt von `StreamProfile` und `AppSettings`.
Das Dokument ist versioniert (`AudioChainDocument.schemaVersion`, aktuell `3`)
und enthält `muted`, `chainEnabled`, `presetId`, `parameters`, `userPresets`,
`syncOffsetMs`, `busMix`, `busPresetId` und `userBusPresets`.

- Fehlerhaftes JSON oder `schemaVersion < 1`: Defaults werden verwendet, ein
  `CORRUPT`-Hinweis wird gesetzt; das Rohdokument bleibt bis zur nächsten
  Änderung erhalten.
- Dokumente mit `schemaVersion 1` oder `2` werden geladen und migriert:
  `syncOffsetMs = 0` bei Schema 1, `muted` wird zu
  `busMix.microphone.muted`, alle Bus-Gains sind 0 dB, alle Bus-Limiter an mit
  Decke -1 dB und Release 80 ms. `busPresetId` ist `CUSTOM`, wenn das Mikrofon
  stumm war, sonst `BALANCED`. Beim nächsten Schreiben gilt Schema 3.
- Ein unbekannter `busPresetId` oder eine fehlende `userBusPresets`-Referenz
  fällt auf `CUSTOM` zurück; die Buswerte bleiben erhalten.
- `schemaVersion > 3`: Die Kette wird nicht angewendet (`FUTURE_SCHEMA`,
  `writable=false`), und das Dokument wird nie von einer älteren App
  überschrieben.
- Werte werden beim Laden normalisiert und auf sichere Grenzen geklemmt;
  `syncOffsetMs` wird auf 0 bis 500 ms, Bus-Gain auf -60 bis +12 dB begrenzt.
- Alte Szenen-JSON lädt mit `audioBusPresetId = null`. Eine ältere App liest
  Szenen wegen `ignoreUnknownKeys` noch, verliert das Feld aber beim nächsten
  Speichern einer Szene.

## Oberfläche

- **Streaming-Screen:** In der unteren Steuerzeile sitzen der Mute-Umschalter
  (48 dp, `Role.Switch`, `stateDescription`), der Pegelbalken mit stabiler
  Null-Linie und der textuelle Gate-/Bypass-Status. Die Preset-Auswahl öffnet
  sich aus dem Controls-Menü; derselbe Dialog zeigt die drei Bus-Pegel und ob
  ein Bus-Limiter aktiv ist. Ein unbekanntes Szenen-Bus-Preset erscheint als
  kurze Meldung.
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
  der Sync-Offset bleibt editierbar. Der Abschnitt „Busse“ hat Bus-Preset-Chips,
  eigene Bus-Presets und je Bus eine Karte mit Gain, Mute und Limiter; die
  Diagnose zeigt die drei Bus-Pegel und den Limiter-Status.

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

- Die Mikrofonkette und der Sync-Offset wirken nur auf den Mikrofonbus der
  Szene. Medien- und Cue-PCM laufen ohne Kette und ohne Sync-Offset; bei einem
  Quellwechsel werden die Filter des betroffenen Busses zurückgesetzt.
- Der alte Pfad (`MultiCamera2`/`prepareAudio`) kann Kette, Sync-Offset und
  Busse nicht einhängen. Er zeigt den Bypass-Grund `LEGACY_PATH` sichtbar in
  der Diagnose.
- Für den `CUES`-Bus gibt es noch keine Cue-Auslöse-UI und keine Cue-Bibliothek.
  Es gibt nur den Misch-Pfad (`pushCue`) und `AppCueSource`.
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
- `AudioBusSettingsTest`: Bus-Strips, Gain-/Limiter-Grenzen, feste Bus-Presets,
  `CUSTOM` bei manueller Änderung, eigene Bus-Presets (max. 8), Fallback bei
  unbekannter ID, Mikrofon-Mute-Spiegel.
- `AudioChainRepositoryTest`: Defaults, kaputtes JSON, Zukunftsschema,
  Schreibschutz, eigene Presets; Migration Schema 1/2 → 3, Szenen-Bus-Preset
  inklusive unbekannter Referenz, Mute-Spiegel.
- `AudioBusMixerTest`: Summe von drei Bussen mit Gain, Bus-Mute-Rampe, Bus- und
  Ketten-Limiter getrennt, Safety-Limiter, fehlende Frames und Zähler,
  Überlauf, Bind-Reset nur je Bus, Taktwahl, Puffer-Wiederverwendung.
- `AppCueSourceTest`: Cue laden, fehlende/leere Cue, Fehler-Log.
- `MicrophoneAudioProcessorTest`: Bypass, Mute/Unmute, Gate-Hysterese/Hold,
  AGC-Grenzen und Einfrieren, Limiter-Decke, Paketgrenzen; Sync-Offset
  (sample-genaue Verzögerung im Bypass und nach der Kette, Pegel sofort,
  Puffer-Reset bei Quellwechsel und Mute/Unmute).
- `SceneAudioRouterSourceTest`: Mikrofonroute, Mute, Quellwechsel, Zustand;
  Sync-Offset nur auf Mikrofon-PCM, Datei-Audio bleibt unverändert; Mikrofon
  und Szenen-Medien mischen gleichzeitig, App-Cue auf dem Cues-Bus.
- `StreamingViewModelTest`, `SceneEncoderSessionTest`: Persistenz, Weitergabe
  an Engine/Session, Mute und Preset-Auswahl; Vorbereitungsgrund Audio/Video.
- `StreamingEngineTest`, `StreamingEngineSceneOutputTest`: getrennte
  Audio-/Video-Fehlerursachen im `StreamingState.Failed`.
- `StreamingScreenRobolectricTest`, `SettingsAudioScreenRobolectricTest`,
  `AudioChainSettingsViewModelTest`: Semantik, 48-dp-Schalter, Menü, Dialog,
  Regler, Sync-Offset und Diagnose; Bus-Abschnitt mit Preset-Auswahl,
  Bus-Mute und Bus-Diagnose; dauerhaft sichtbares Fehlerbanner bei
  lokalisierter Ursache.
- `MicSilenceWatchdogTest`: Haltedauer, Rücksetzen durch kurzen Ton, Mute,
  Nicht-Live-Zustände, Schwellwertgrenze, gemessene vs. nicht gemessene Pfade.
- `StreamingServiceMicSilenceWatchdogTest`: Benachrichtigung nach 10 s mit
  hoher Priorität, Entfernen bei Ton/Mute/Stopp, kein Alarm bei nicht
  messbaren Pfaden oder in Nicht-Live-Zuständen.

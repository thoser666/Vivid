# Akku- und Temperaturprofile (#589)

Vivid wählt für jeden Stream ein Profil, das Bitrate und Bildrate an Akku,
Ladezustand, Gerätetemperatur und Netz anpasst. Das Profil wird pro Stream in
den Video-Einstellungen gewählt und bleibt gespeichert.

## Modi

| Modus | Verhalten |
|-------|-----------|
| `AUTO` | Die reine Policy wählt `MAX_QUALITY`, `BALANCED` oder `SAVER` aus dem Gerätezustand |
| `MAX_QUALITY` | Manueller Override, keine Drosselung (konfiguriertes Maximum) |
| `BALANCED` | Manueller Override, 70 % Bitrate, höchstens 30 fps |
| `SAVER` | Manueller Override, 40 % Bitrate, höchstens 24 fps |

Die Caps gelten relativ zum konfigurierten Maximum (`videoBitrateKbps` bzw.
Preset-Bitrate, `videoFps` bzw. Preset-Bildrate). Die Bitrate fällt nie unter
1 000 kbit/s und überschreitet nie den konfigurierten Wert.

## Automatik und Hysterese

Eingangsgrößen (`PowerSnapshot`): Akkustand in Prozent (`-1` = unbekannt),
Ladezustand, Android-Thermalstatus und Netzklasse (WLAN/Mobilfunk/Offline).

- `SAVER`: Akku ≤ 20 % ohne Ladekabel oder Thermalstatus `SEVERE` und höher.
- `BALANCED`: Akku ≤ 45 % ohne Ladekabel, Thermalstatus `MODERATE` oder
  Mobilfunk.
- Sonst `MAX_QUALITY`. Unbekannte Werte (z. B. Thermalstatus auf Android < 10)
  senken das Profil nicht.

Hysterese:

- Rückkehr aus `SAVER` erst ab 28 % Akku oder am Ladekabel und ohne heißen
  Sensor; Rückkehr aus `BALANCED` erst ab 52 % oder am Ladekabel und ohne
  warmen Sensor.
- Herabstufung wirkt nach 5 s gehaltenem Zustand (`DOWNGRADE_HOLD_MS`),
  Heraufstufung nach 30 s (`UPGRADE_HOLD_MS`). Schwankt der Akku um eine
  Schwelle, bleibt das Profil stabil.
- Ein Moduswechsel setzt die Hysterese zurück; ein manueller Modus gilt sofort.

## Wirkung im Stream

- **Beim Start:** Bildrate und Bitrate gehen bereits gedrosselt in
  `prepareVideo` (Kamera- und Szenen-Pfad).
- **Während des Streams:** Die Policy läuft an den Bitraten-Samples des Encoders
  (Intervall 2 s). Eine Herabstufung senkt die Ziel-Bitrate sofort über
  `setVideoBitrateOnFly` bzw. `setBitrateKbps` der Szenen-Session. Der
  Adaptive-Bitrate-Controller bekommt die Profilgrenze als Obergrenze
  (`setMaxBitrateKbps`), damit er sie nie überschreitet.
- **Nächster Start:** Bildraten- und Auflösungsgrenzen werden nicht im laufenden
  Encoder gewechselt (RootEncoder unterstützt das ohne Neustart nicht). Sie
  greifen beim nächsten Stream-Start. Die Statusanzeige zeigt die Caps.

## Android-Adapter

`AndroidPowerState` liest `BatteryManager`, `PowerManager.currentThermalStatus`
(API 29+, sonst `UNKNOWN`) und `ConnectivityManager`. Fehlende Dienste oder
fehlende Rechte liefern unbekannte Werte statt Fehler. Es gibt keine Telemetrie
und keinen Netzzugriff.

## Oberfläche

- **Einstellungen → Streaming & OBS → Stream → Video:** Auswahl `Automatisch`,
  `Max. Qualität`, `Ausgewogen`, `Sparmodus` (`StreamEncoderSettings`).
- **Streaming-Screen:** kompakte Statuszeile unter der Vorschau mit aktivem
  Profil, Grund und Obergrenzen (`PowerProfileBadge`). Sie ist auch in der
  Idle-Vorschau sichtbar, wenn sich das Profil ändert.

## Persistenz

Das Feld `streamPowerMode` liegt in `StreamProfile` (pro Stream) und in
`AppSettings` (aktiver Stream). Bestehende Profile und Installationen lesen
`AUTO` als Default. Der Schlüssel `stream_power_mode` bleibt für die
Legacy-Ablage erhalten.

## Grenzen

- Die tatsächliche Wirkung auf Temperatur, Akkuverbrauch und Stream-Stabilität
  ist nicht im CI messbar. Eine manuelle Geräteprüfung mit mindestens zwei
  Profilen steht aus.
- Der alte Pfad (`MultiCamera2` ohne Szenen-Session) erhält die Bitraten-Grenze
  über `setVideoBitrateOnFly`, Bildraten- und Auflösungsgrenzen nur beim Start.

## Tests

- `StreamPowerProfileTest` (domain): Caps, Schwellen, Ladezustand, Thermalstufen,
  Hysterese, Haltezeiten, manueller Override, Reset.
- `AdaptiveBitrateControllerTest`: `setMaxBitrateKbps` senkt die Ziel-Bitrate und
  hebt die Obergrenze für spätere Erhöhungen.
- `SettingsRepositoryTest`: Default `AUTO`, Persistenz in Profil und Legacy-Ablage.
- `StreamingPowerProfileTest`: Anzeige in der Idle-Vorschau, Start-Caps über den
  `StreamStartCoordinator`, Live-Drosselung, Obergrenze mit adaptiver Bitrate.
- `PowerStateSourceTest`: Thermalstatus- und Netz-Mapping.
- `PowerProfileBadgeRobolectricTest`, `StreamProfilesScreenTest`,
  `SettingsViewModelTest`: Anzeige, Auswahl im Draft und Speichern.

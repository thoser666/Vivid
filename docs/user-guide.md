# 📖 Vivid — Bedienungsanleitung

> **Kurzversion:** Stream-URL + Key eintragen → **Go Live** tippen → fertig.
> Diese Anleitung geht jeden Schritt im Detail durch.

Vivid ist eine IRL-Streaming-App für Android (RTMP/SRT/RTMPS), die Chat-Overlay,
KI-Bot und Kamera-Steuerung in einer App vereint — inspiriert von [Moblin](https://github.com/eerimoq/moblin).

- 📥 **Installieren:** [Releases-Seite](../../releases) oder [Obtainium](#1-installation)
- 🤖 **Bot-Doku:** [docs/ai-chat-bot.md](ai-chat-bot.md)
- 📋 **Roadmap:** [PARITY.md](../PARITY.md) · [RELEASE.md](../RELEASE.md)
- ❓ **Probleme:** [FAQ in der README](../README.md#-faq--häufige-probleme)
- 🇬🇧 **English version:** [docs/user-guide.en.md](user-guide.en.md) · 🇫🇷 **Version française :** [docs/user-guide.fr.md](user-guide.fr.md)

---

## Inhaltsverzeichnis

1. [Installation](#1-installation)
2. [Erststart & Berechtigungen](#2-erststart--berechtigungen)
3. [Stream konfigurieren](#3-stream-konfigurieren)
4. [Go Live](#4-go-live)
5. [Kamera-Steuerung (Tap-to-Focus, Zoom, Stabilisierung, Taschenlampe)](#5-kamera-steuerung)
6. [Manuelle Kamera-Steuerung (Fokus, Linsen-Auswahl)](#6-manuelle-kamera-steuerung)
7. [Chat-Overlay](#7-chat-overlay)
8. [KI-Chat-Bot](#8-ki-chat-bot)
9. [OBS Studio steuern](#9-obs-studio-steuern)
10. [Web-Remote-Control (Stream per Browser steuern)](#10-web-remote-control)
11. [Einstellungen — Die sieben Kategorien](#11-einstellungen--die-sieben-kategorien)
12. [Updates](#12-updates)
13. [Sprache (pro App)](#13-sprache-pro-app)

---

## 1. Installation

> Vivid ist noch nicht im Play Store. APKs werden als GitHub-Releases veröffentlicht.

1. Öffne die [**Releases-Seite**](../../releases)
2. Lade **„Latest"** (stabil) oder ein **Nightly/Alpha** (Prerelease) herunter — die Datei heißt `app-release.apk`
3. Öffne die APK im Dateimanager → Android fragt nach **„Unbekannte Quellen"** → erlauben
4. **Installieren** — fertig

**Alternativ mit Obtainium (automatische Updates):**
Siehe [README → Automatic updates (F-Droid Repository)](../README.md#-automatic-updates-f-droid-repository).

> 🔒 Alle offiziellen APKs sind mit demselben Release-Key signiert — Updates installieren nahtlos übereinander.

---

## 2. Erststart & Berechtigungen

Beim ersten Öffnen zeigt Vivid den **Streaming-Screen** (Live-Vorschau). Bevor du zum ersten Mal **Go Live** gehst, braucht die App drei Berechtigungen:

| Berechtigung | Wofür | Wann gefragt |
|---|---|---|
| **Kamera** | Live-Bild vom Gerät streamen | Beim ersten **Go Live** |
| **Mikrofon** | Audio/Commentary aufnehmen | Beim ersten **Go Live** |
| **Benachrichtigungen** | Foreground-Service (Stream läuft weiter im Hintergrund) | Beim ersten **Go Live** (ab Android 13) |

> **Hintergrund-Streaming:** Der Stream läuft weiter, wenn du die App verlässt (Home-Taste),
> den Bildschirm ausschaltest oder die App aus der Übersicht wischst — die Vorschau
> kommt beim erneuten Öffnen automatisch zurück. Eine persistente Notification mit
> **Stop**-Aktion zeigt den Stream-Status.

---

## 3. Stream konfigurieren

Öffne die **Einstellungen** (⚙️ oben rechts im Streaming-Screen) → **„Streaming & OBS"**.

Hier stehen gespeicherte Streams. „Stream erstellen“ führt über Twitch, YouTube,
Kick oder Benutzerdefiniert zu Name, URL, Schlüssel, TLS und „Speichern“.
Der Switch aktiviert einen Stream; ein anderer Switch deaktiviert den vorherigen.
Alle dürfen aus sein. „Start streaming“ startet den ausgewählten Stream.
Gedrückt halten und Ziehen am Griff sortiert die Streams; Loslassen speichert die Reihenfolge. Antippen der Zeile öffnet eigene Seiten für Multi-Streaming, Video
(Auflösung/Codec, FPS, LLB, 1–15 Mbit/s und Schlüsselbildintervall), Replay,
Twitch-Kanalsteuerung (nur Twitch) und OBS-Fernsteuerung mit eigenem Switch.
Änderungen mit „Speichern“ auf der Stream-Detailseite übernehmen.

### 3.1 Plattform-Vorlage wählen

Vivid bietet Vorlagen für die gängigsten Plattformen:

| Vorlage | Server-URL | Was du brauchst |
|---|---|---|
| **Twitch** | `rtmp://live.twitch.tv/live/` | Stream-Key (aus [Creator Dashboard](https://dashboard.twitch.tv/) → Settings → Stream) |
| **YouTube** | *[aus YouTube Studio]* | Stream-URL + Stream-Key (aus [YouTube Studio](https://studio.youtube.com/) → Go Live → Stream) |
| **Kick** | `rtmp://ingest.kick.com/live/` | Stream-Key (aus [Kick Dashboard](https://kick.com/dashboard) → Settings → Stream Settings) |
| **Benutzerdefiniert** | *(leer — du trägst die URL ein)* | RTMP(S)/SRT-URL + Stream-Key (z. B. [Owncast](https://owncast.online), Restream.io, etc.) |

### 3.2 Felder ausfüllen

1. **Plattform-Vorlage** antippen → die URL wird vorausgefüllt
2. **Stream-URL** ggf. anpassen (z. B. `rtmps://` für TLS — das **„TLS"**-Toggle aktiviert Verschlüsselung)
3. **Stream-Key** eintragen
4. **Stream-Namen** eingeben, **Speichern** antippen und den Stream in der Liste aktivieren

### 3.3 Multi-Streaming (zwei Ziele parallel)

Optional kannst du einen **zweiten RTMP-Zielort** konfigurieren:
- In **„Multi-Streaming (optional)"** die sekundäre URL + Key eintragen
- Beim **Go Live** starten beide Ziele gleichzeitig
- Jedes Ziel zeigt seinen eigenen Status (bereit / verbinde… / sendet live / fehlgeschlagen)
- Fällt ein Ziel aus, stoppt nur dieses — das andere streamt weiter

> Ideal für gleichzeitiges Streamen zu Twitch + YouTube.

### 3.4 Go-Live-Self-Check

Vor dem Start prüft Vivid die Konfiguration und zeigt klare Meldungen:
- ❌ **Fehler** (blockiert den Start): Keine URL, ungültiges Protokoll, kein Host
- ⚠️ **Warnung** (blockiert nicht): Stream-Key fehlt (manche Plattformen brauchen keinen)

---

## 4. Go Live

1. Zurück zum **Streaming-Screen** (← Pfeil oben links, falls du in den Einstellungen bist)
2. **Go Live**-Button tippen (unten Mitte)
3. Vivid verbindet sich — Status wechselt zu **„Bereite vor…"** → **„sendet live"**
4. Die Status-Anzeige zeigt jeden Zielort einzeln (bei Multi-Streaming)

Scheitert die Vorbereitung von Audio oder Video, bleibt die Ursache im Streaming-Screen sichtbar („Audio konnte nicht vorbereitet werden (Mikrofon/Encoder)“ bzw. „Video konnte nicht vorbereitet werden (Kamera/Encoder)“), bis du das Banner antippst. Mute und Pegelanzeige stehen in der unteren Steuerzeile, der Sync-Offset unter **Einstellungen → Audio**.

**Akku- und Temperaturprofil:** Unter **Einstellungen → Streaming & OBS → Stream öffnen → Video** wählst du **Automatisch**, **Max. Qualität**, **Ausgewogen** oder **Sparmodus**. Die Automatik senkt Bitrate und Bildrate bei niedrigem Akku, Gerätewärme oder Mobilfunk und wechselt mit Hysterese. Ein manueller Modus hat Vorrang. Der Streaming-Screen zeigt das aktive Profil, den Grund und die Obergrenzen. Eine niedrigere Bitrate wirkt sofort; Bildraten- und Auflösungsgrenzen greifen beim nächsten Stream-Start. Details: [Akku- und Temperaturprofile](power-profiles.md).

Das Menü **Steuerung** bündelt Kamera, Bildschirm und Video als Quellen, danach **Aufnahme**, Kamera-Steuerung, Filter, Helligkeitsanhebung, LUT und Farbverarbeitung. Das Zahnrad oben rechts öffnet die Einstellungen. Szenen werden unter **Einstellungen → Szenen & Widgets** verwaltet: Szenen und gemeinsame Widgets lassen sich sortieren, einschalten und per Wischen löschen. Jede Szene hat eine Kamera, Bildschirmübertragung oder leere Quelle und eigene Widget-Positionen. Automatischer Wechsel und Datenschutz stehen unter den beiden Listen. **Aufnahme** speichert das aktuelle Kameravideo als lokale MP4, auch ohne Stream-URL oder aktiven Stream. Eine leere Stream-URL wird erst nach dem Tippen auf Start angezeigt. Kamera-Steuerung und Bildeffekte funktionieren auch in der Idle-Vorschau, wenn die Kamera-Permission bereits erteilt ist.

### Stream beenden

- **Stop**-Button im Streaming-Screen, **oder**
- **Stop** in der Notification-Leiste

> Der Stream stoppt sauber — der KI-Bot (falls aktiv) fährt ebenfalls automatisch herunter.

---

## 5. Kamera-Steuerung

Direkt auf der **Streaming-Vorschau** (auch **vor** dem Go Live benutzbar):

| Aktion | Wie |
|---|---|
| **Tap-to-Focus** | Einzelner Tipp auf die Vorschau → fokussiert auf diese Stelle |
| **Pinch-Zoom** | Zwei Finger aufziehen/zusammenziehen → Zoom (geclampt auf den Kamera-Bereich) |
| **Zoom zurücksetzen** | Doppeltipp auf die Vorschau → Zoom = 1.0 |

Öffne **Steuerung** oben links im Streaming-Screen:

| Button | Funktion |
|---|---|
| **🔦 Taschenlampe** | Schaltet die Taschenlampe (Torch/Lantern) an/aus — auch als `!torch`-Bot-Befehl vom Streamer steuerbar |
| **Stabilisierung** | Optische (OIS) bevorzugt, sonst digitale (EIS) Bildstabilisierung an/aus |
| **Fokus-Lock** | Auto-Focus ⇄ Unendlich-Lock (gegen Fokus-Hunting bei Regen/Schmutz auf der Linse — ideal für Drive-/Train-Streams) |

> Die Buttons wirken auf die **echte RootEncoder-Kamera** — nicht nur auf die Vorschau.

Im Menü **Steuerung** des Streaming-Screens öffnet **Hilfe** die In-App-Hilfe: Kurztipps, Bot-Befehlsübersicht und direkte Links zu dieser Bedienungsanleitung (🇩🇪/🇬🇧), zur Bot-Doku und zum Issue-Tracker.

---

## 6. Manuelle Kamera-Steuerung

Für detaillierte Kontrolle über Fokus und Linsen-Auswahl:

1. **Einstellungen** → **„Kamera-Steuerung"**

### 6.1 Fokus

- **Fokus-Slider** (0–10): Stelle den Fokusabstand manuell ein
  - **0 = Unendlich** (Landschaft, weite Aufnahmen)
  - **10 = Makro** (Nahaufnahmen, Details)
- Die Einstellung wirkt direkt auf die Kamera und überlebt Stream-Start/Stop

### 6.2 Linsen-Auswahl

Wenn dein Gerät mehrere Kameras hat (z. B. Ultraweit/Weit/Tele):

| Linse | Typischer Einsatz |
|-------|-------------------|
| **Ultraweit** | Breite Landschaften, Gruppenfotos |
| **Weit** (Standard) | Alltag, Street-Streaming |
| **Tele** | Detailaufnahmen, Sport, Entferntes |

> Die Verfügbarkeit hängt vom Gerät ab — nicht alle Kameras bieten alle Linsen.

### 6.3 Zoom, Stabilisierung und Spiegelung

**Kamera-Steuerung → Zoom** speichert getrennte Vorgaben für Rück- und
Frontkamera. Standard hinten: 0,5×, 1×, 1,5×, 2×; vorne: 0,5×, 1×.
Werte antippen zum Bearbeiten, erstellen oder per Löschsymbol entfernen.
Vorgaben am linken Griff lange drücken und innerhalb der jeweiligen
Kameraliste ziehen. Die Reihenfolge wird beim Loslassen gespeichert; Abbrechen
stellt die alte Reihenfolge wieder her. Andere Änderungen werden sofort
gespeichert. Die Geschwindigkeit (Standard 5,0; Bereich 0,1–10 Zoom-Einheiten
pro Sekunde) steuert Übergänge zwischen Vorgaben. Diese Seite bearbeitet die
Vorgaben; das spätere Zoom-Widget verwendet dieselben Einstellungen. Die
verfügbaren Zoom-Werte hängen von der Kamera ab.

Stabilisierung: Aus, Standard (OIS, sonst EIS), Kinematisch (EIS). Die verfügbaren
Optionen hängen von der aktiven Kamera ab; kein herstellerspezifischer
Kinomodus. Frontkamera spiegeln wirkt auf Vorschau und gesendetes/aufgezeichnetes
Video, niemals auf die Rückkamera. Bei Fußball vom stabilen Schwenkstativ mit
Aus beginnen, Standard nur bei verbleibenden Vibrationen ausprobieren.

### 6.4 Tipps

- **Tap-to-Focus** auf der Vorschau überschreibt die manuelle Einstellung temporär
- **Fokus-Lock** (Button oben rechts) hält den aktuellen Fokus fest
- Für **Drive-/Train-Streams**: Fokus auf Unendlich + Stabilisierung an

---

## 7. Chat-Overlay

Das Twitch-Chat-Overlay zeigt den Chat deines Kanals **über der Streaming-Vorschau**.
Optional lässt sich zusätzlich der Live-Chat eines YouTube-Kanals einblenden (Multi-
Plattform-Chat, Phase P1) — beide Chats laufen gemergt in dasselbe Overlay.

### 7.1 Aktivieren

1. **Einstellungen** → **„Szenen & Widgets"**
2. Ein **Chat-Overlay**-Widget hinzufügen (oder das migrierte Widget öffnen) und den Schalter in der Widget-Liste einschalten.
3. **Chat-Kanal** eintragen (dein Twitch-Kanalname, z. B. `thoser666`)
4. Optional: **YouTube-Chat** einschalten und die **YouTube-Kanal-ID** (`UC…`)
   eintragen — der Live-Chat wird anonym gelesen (kein OAuth) und im selben
   Overlay gemergt; YouTube-Nachrichten tragen ein rotes ▶-Plattform-Badge.
5. Optional: **Kick-Chat** einschalten und den **Kick-Kanal-Slug** eintragen —
   auch dieser Chat wird anonym gelesen (Pusher-Protokoll, kein OAuth) und im
   selben Overlay gemergt; Kick-Nachrichten tragen ein grünes K-Plattform-Badge.
6. Widget speichern, eine Szene öffnen und über **Aus Widgets hinzufügen** zuordnen. Das Widget in der Szene einschalten und die Szene aktivieren.

### 7.2 Was du brauchst

Das Overlay liest den Chat über **Twitch EventSub** (nicht IRC). Dafür braucht es die
**Bot-Zugangsdaten** (siehe [KI-Chat-Bot](#8-ki-chat-bot) → Bot-Login + OAuth-Token):
- Der Bot-Token muss den Scope `user:read:chat` enthalten
- Für Event-Alerts (Follows/Subs): Bot muss **Moderator** im Kanal sein (`moderator:read:followers`)
  und `channel:read:subscriptions` besitzen

### 7.3 Was das Overlay zeigt

- Die letzten Chat-Nachrichten unten links (mit Twitch-Farbe pro User)
- **Twitch-Badges** (Broadcaster/Mod/Sub) vor dem Username als CDN-Bilder
- **Inline-Emotes** (Twitch-Emotes als Bilder direkt im Text, via Coil)
- **Event-Alerts** als farbige Zeilen über den Nachrichten:
  - 🟢 Follow · 🟣 Sub · 🔵 Gift-Sub · 🟦 Resub · 🟠 Raid
  - Automatisch ausgeblendet nach 10 Sekunden
- **🔗 Shared-Chat-Hinweis** (dezente Zeile): Läuft eine Twitch-Shared-Chat-Session („Stream Together“), steht solange „Gemeinsamer Chat“ mit dem Session-Host bzw. der Kanal-Anzahl (als Host) — verschwindet automatisch mit Session-Ende

### 7.4 Test-Alert (vor dem Go Live)

Um das Overlay vor dem Stream zu testen:
- **`!testalert follow`** (oder `sub`, `gift`, `resub`, `raid`, `hype`) im Chat tippen (Owner-only)
- Der Alert erscheint sofort im Overlay

---

## 8. KI-Chat-Bot

Der Bot verbindet sich automatisch beim **Go Live** mit dem Twitch-Chat und fährt bei
**Streamende** herunter. Die vollständige Anleitung steht in [docs/ai-chat-bot.md](ai-chat-bot.md).

### 8.1 Modus wählen

| Modus | Beschreibung |
|---|---|
| **Bot (wie Moblin)** | Deterministische `!`-Befehle (`!help`, `!uptime`, `!tts`, `!bot`) — **kein LLM nötig** |
| **KI autonom** | Die KI entscheidet selbst, ob und wie sie antwortet (inkl. bewusstem Schweigen) |

### 8.2 Einrichtung

**Einstellungen** → **„Chat-Bot & KI"**:

1. **Bot-Login** (Twitch-Username des Bots) eintragen
2. **Twitch-OAuth-Token** (Scope `user:read:chat` + `user:write:chat`; für Moderation `moderator:manage:banned_users`) — als Passwortfeld mit Sichtbarkeits-Toggle
3. **Twitch-App-Client-ID** (für EventSub + Helix)
4. Für den KI-Modus: **LLM-Basis-URL**, **API-Key** und **Modell** eintragen (OpenAI-kompatibel → OpenAI, Gemini, Groq, DeepSeek, Ollama im LAN)

### 8.3 Begrenzungen (Kosten-Schutz)

Drei einstellbare Limits (alle `0` = aus):
- **Per-Viewer-Cooldown** (Default 60 s) — ein Viewer bekommt nicht öfter als X Sekunden eine Antwort
- **Per-Viewer-Cap pro Stream** — max. Antworten pro Viewer pro Stream
- **Stunden-Budget** — max. Antworten pro Stunde (Kosten-Deckel)

**Schnellstart-Presets:** Locker (30/0/0) · Balanced (60/10/120) · Streng (180/5/60) — ein Tipper füllt alle drei Felder. Die zuletzt gewählte Stufe wird gespeichert und beim App-Start wiederhergestellt.

**Live-Verbrauch** im Settings-Screen: Antworten/Stunde (vs. Budget), Stream-Total, Top-Viewer.

### 8.4 Owner-Befehle (nur der Streamer)

| Befehl | Wirkung |
|---|---|
| `!start` / `!go-live` | Stream starten |
| `!stop` / `!end` | Stream stoppen |
| `!diag` / `!status` | Diagnose-Lauf: Stream-Status, OBS, 11 Konfigurations-Checks + KI-Empfehlung |
| `!ask <frage>` | Frage an die exklusive Owner-KI (Fallback: Viewer-KI, sonst deterministisch) |
| `!testalert <type>` | Test-Alert für das Overlay (`follow`/`sub`/`gift`/`resub`/`raid`/`hype`) |
| `!torch` | Taschenlampe umschalten (Alias: `!lantern`/`!flashlight`) |
| `!ban <user>` | Viewer verbannen |
| `!timeout <user> <min?>` | Viewer timeouten (Default 5 Min) |
| `!delete <count?>` | Letzte Nachrichten löschen |

> Owner = eigener Eintrag in der Allow-List (`chat_bot_owner_logins` in den Settings) **oder** Kanal-Inhaber (Broadcaster-Badge zählt nur im konfigurierten Kanal — fremde Badges aus Shared-Chat-Sessions nicht).
> Antworten gehen per **Whisper** (privat), wenn der Toggle aktiv ist.
> Viewer-Befehle: `!help`, `!uptime`, `!song`, `!next`, `!pause`, `!bot`.

### 8.5 Koexistenz mit anderen Bots

Läuft ein anderer Bot im selben Kanal (z. B. Rivulet):
- **`chat_bot_ignore_bots`**: Andere Bot-Logins komplett ignorieren
- **Command-Scope**: `ALL` (jeder Befehl), `MENTION` (nur `@vividbot !help`), `PREFIX` (nur `!v!help` mit Präfix `v`)
- Fremde Befehle außerhalb des Scopes → kein „Unbekannter Befehl"-Echo (der andere Bot ungestört)

---

## 9. OBS Studio steuern

Vivid kann OBS Studio über **WebSocket** steuern (Szenen wechseln, Recording/Stream starten/stoppen).

### Einrichtung

1. **In OBS:** Extras → **WebSocket-Server-Einstellungen** → *„WebSocket-Server aktivieren"* anhaken (Port `4455`)
2. Optional **Passwort** setzen
3. **IP des OBS-Rechners** ermitteln (Windows: `ipconfig`, Mac/Linux: `ip addr`) — Handy und PC im **selben WLAN**
4. **In Vivid:** Einstellungen → **Streaming & OBS** → Stream öffnen → **OBS-Fernsteuerung**:
   - Host = IP des PCs
   - Port = `4455`
   - Passwort (falls gesetzt)
   - **TLS-Toggle** (`wss://` für Remote, `ws://` für LAN)
5. **Steuerung** → **OBS-Steuerung öffnen** im Streaming-Screen

> Probleme? Siehe [OBS-FAQ](../README.md#-faq--häufige-probleme).

### OBS per QR-Code importieren

Falls dein OBS einen QR-Code anzeigt (Format `obsws://host:port/pw`), kannst du ihn im
Einstellungen-Screen importieren — Host, Port und Passwort werden automatisch übernommen.

---

## 10. Web-Remote-Control

Steuere den Stream von jedem Browser im selben WLAN:

1. **Einstellungen** → **Remote & Datenschutz** → **Web-Remote-Control**
2. **Token** notieren (wird einmalig erzeugt)
3. **Handy-IP** ermitteln (Android: Einstellungen → WLAN → Verbundenes Netz → Details)
4. **Status abfragen** (ohne Token):
   ```
   curl http://<handy-ip>:8080/status
   ```
5. **Stream starten/stoppen** (mit Token):
   ```
   curl -X POST http://<handy-ip>:8080/start -H "Authorization: Bearer <token>"
   curl -X POST http://<handy-ip>:8080/stop  -H "Authorization: Bearer <token>"
   ```

> 🔒 Der Server läuft nur, solange die App geöffnet ist. Aktionen brauchen das Token.
> Android 17: Falls `/status` nicht erreichbar ist → „LAN-Zugriff für Remote-Control erlauben" in den Settings.
> Port belegt (EADDRINUSE)? Ab v0.5.16-beta startet die App trotzdem; seit der Fallback-Kette wählt der Server automatisch den nächsten freien Port (8080 → 8081 → 8082 → 8083 → zufällig) — den aktiven Port zeigt dir die App unter **Remote & Datenschutz** an. Den Server-Autostart kannst du dort ebenfalls abschalten.

---

## 11. Einstellungen — Die sieben Kategorien

Der Einstellungen-Screen ist in sieben Kategorien gegliedert (wie Moblin):

| Kategorie | Inhalt |
|---|---|
| 🎬 **Streaming & OBS** | Gespeicherte Streams (Twitch/YouTube/Kick/Custom), ein aktiver Stream, eigene Video-/Replay-/Multi-Streaming-/OBS-Einstellungen inklusive Akku-/Temperaturprofil ([Details](power-profiles.md)) |
| 🎨 **Darstellung** | Zuerst Betriebsmodus: Hochformat (Standard) / Querformat, sofort gespeichert; Gerätedrehung wechselt den Modus nicht. Design-Modus (System/Hell/Dunkel/AMOLED) + Akzentfarbe (6 kuratierte Farben, Vivid-Grün als Standard) |
| 🧩 **Szenen & Widgets** | Twitch-Chat-Overlay (Kanal + Toggle; optional YouTube- und Kick-Chat gemergt, anonym gelesen), Text-/Info-Widget (Zeit/GPS/Geschwindigkeit/Höhenmeter — je mit Toggle + Runtime-Permission; eigener Template-Text mit Variablen wie `{time}`, `{speed}`, `{road}`, `{city}`, `{country}` — Ortsnamen werden automatisch per Reverse-Geocoding ermittelt und zwischengespeichert) |
| 🎤 **Audio** | Audiokette aus Noise Gate, AGC und Limiter mit Presets, Mute und Pegelanzeige für das Mikrofon, Audio-Verzögerung (Sync-Offset, 0–500 ms) für den Bild-/Ton-Ausgleich sowie Live-Diagnose. Details: [Audiokette](audio-chain.md) |
| 💬 **Chat-Bot & KI** | Betriebsmodus, Bot-Konto (Login/Token/Client-ID), LLM-Endpunkt/Key/Modell/Prompt, Cooldown, Mentions-only, Rate-Limit, Limits + Presets, Owner-Zugriff (Allow-List + Owner-KI), Media-Befehle, Benachrichtigungszugriff |
| 🔒 **Remote & Datenschutz** | Web-Remote-Control (Token + LAN-Zugriff, Autostart-Toggle), Sentry-Fehlerberichte + Error-Replay (Opt-out-Toggle) |
| ℹ️ **Über & Updates** | Version, Update-Badge, manuelle Update-Suche (GitHub Releases), Release-Notes |

---

## 12. Updates

### Automatisch (Obtainium)

Siehe [README → Automatic updates (F-Droid Repository)](../README.md#-automatic-updates-f-droid-repository).

### Manuell

1. **Einstellungen** → **Über & Updates**
2. Das **Update-Badge** erscheint automatisch (1-h-Cache), falls eine neuere Version existiert
3. **„Nach Updates suchen"** tippen → zeigt die neueste GitHub-Release inkl. Release-Notes
4. APK von der [Releases-Seite](../../releases) herunterladen und installieren

> Der Check schlägt niemals ein Downgrade vor (Nightly → Nightly/Alpha/Beta/Stable).

---

## 13. Sprache (pro App)

Vivid gibt es auf **Deutsch, Englisch, Französisch und Russisch**. Wähle die Sprache unter **Einstellungen → Darstellung → Sprache** auf jeder unterstützten Android-Version. Ab **Android 13** kannst du sie auch in den Android-App-Einstellungen festlegen:

1. Öffne die **App-Infos** von Vivid (lange auf das App-Symbol tippen → ⓘ, oder **Einstellungen → Apps → Vivid**)
2. **Sprache** antippen
3. Eine der vier Sprachen wählen — **System** folgt der Systemsprache

- Die Einstellung wirkt sofort, ohne Neustart der App
- Auf Android 12 und älter speichert der In-App-Sprach-Picker deine Wahl
- Chat-Nachrichten, Stream und Overlays sind nicht betroffen — die Einstellung steuert nur die App-Oberfläche

> 💡 Du streamst z. B. auf Englisch? Vivid kann trotzdem auf Deutsch bedient werden — oder umgekehrt.

---

## Quick-Reference: Alle Bot-Befehle

| Befehl | Wer? | Wirkung |
|---|---|---|
| `!help` / `!commands` / `!hilfe` | Alle | Verfügbare Befehle anzeigen |
| `!uptime` | Alle | Stream-Dauer anzeigen |
| `!tts` | Owner | Chat-Vorlesen (Text-to-Speech) an/aus |
| `!bot` | Alle | Bot-Info anzeigen |
| `!song` / `!nowplaying` | Alle | Aktueller Titel (Media-Player) |
| `!next` / `!skip` | Owner + Mod | Nächster Titel |
| `!pause` | Owner + Mod | Wiedergabe pausieren |
| `!play` | Owner + Mod | Wiedergabe fortsetzen |
| `!prev` / `!previous` | Owner + Mod | Vorheriger Titel |
| `!start` / `!go-live` | Owner | Stream starten |
| `!stop` / `!end` | Owner | Stream stoppen |
| `!diag` / `!status` | Owner | Diagnose-Lauf |
| `!ask <frage>` | Owner | Frage an die Owner-KI |
| `!testalert <type>` | Owner | Test-Alert für das Overlay |
| `!torch` | Owner | Taschenlampe umschalten |
| `!fix` | Owner | Auto-fixbare Probleme beheben |
| `!filter <name>` | Owner | Video-Effekt umschalten/anzeigen |
| `!boost` | Owner | Low-Light-Boost umschalten |
| `!battery` / `!akku` | Owner | Akkustand anzeigen |
| `!lut <name?>` | Owner | 3D-LUT-Preset wechseln |
| `!colorspace <name?>` | Owner | Color-Space wechseln |
| `!poll <frage> \| <A> \| <B> [\| <C> [\| <D>]]` | Owner | Chat-Umfrage starten (2–4 Optionen) |
| `!vote <nummer\|text>` | Alle | Stimme in der aktiven Umfrage abgeben |
| `!pollend` / `!endpoll` | Owner | Umfrage beenden + Ergebnis bekanntgeben |
| `!ban <user>` | Owner | Viewer verbannen |
| `!timeout <user> <min?>` | Owner | Viewer timeouten |
| `!delete <count?>` | Owner | Nachrichten löschen |

> **PREFIX-Scope** (Koexistenz): `!v!help`, `!v!uptime`, … (Präfix `v` = Standard).
> Befehle sind case-insensitive und können mitten in der Nachricht stehen (`@vividbot !help`).

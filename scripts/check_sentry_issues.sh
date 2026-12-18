#!/usr/bin/env bash
# Sentry-Issues-Guard (Vivid): Watchdog-/Failover-Schicht zur nativen
# Sentry-GitHub-Integration (docs/sentry-alerts.md §2).
#
# Was er tut: zieht ALLE unresolved Sentry-Issues des Projekts, filtert die
# bereits als GitHub-Issue erfassten per Marker
#     <!-- vivid-sentry-issue: <sentry-id> -->
# und öffnet für die restlichen ein GitHub-Issue mit bug_report-artiger
# Struktur + Sentry-Zusammenfassung (Level-Zeile, Top-Frame/Metadata,
# Permalink, Events-/Nutzer-Count, First/Last-Seen). Die "Level:"-Zeile im
# Body wird vom Triage-Workflow (automation-sentry-triage.yml) automatisch in
# ein severity:*-Label + ggf. crash-Label übersetzt — exakt wie bei der
# nativen Route.
#
# Verhältnis zur nativen Integration: Läuft jene (Echtzeit-Alert-Regel), sind
# alle unresolved Issues bereits via Marker erfasst → der Guard findet nichts
# Neues (Dedup-Zähler "0 neue"). Bricht sie weg (Integration nicht verbunden,
# Alert-Regel fehlt/defekt), fängt dieser stündliche Cron die Lücke und macht
# die Erstellung von außen überprüfbar. KEIN Ersatz für die Echtzeit-Route.
#
# Auto-Close (docs/sentry-issues.md §3/§5): Offene GitHub-Issues mit
# Dedup-Marker werden geschlossen, sobald ALLE verknüpften Sentry-Gruppen
# `resolved` oder `ignored` sind. Dafür zieht der Lauf zusätzlich die
# Sentry-Listen `is:resolved` und `is:ignored`; nur ein Marker-Treffer mit
# bekanntem geschlossenem Status schließt (nie raten, nie wieder öffnen).
# Das Kamera-Sammel-Issue trägt mehrere Marker im Body und weitere in seinen
# Kommentaren — es schließt erst, wenn alle dort verknüpften Gruppen erledigt
# sind und die Kommentarliste lesbar war.
#
# Verdicts (bewusst KEIN Gate-Blocker — fehlender Token/Netz ist neutral):
#   OK     — N Issue(s) neu als GitHub-Issue erstellt / alle bereits erfasst
#            Vor der Summary steht je bereits erfasster Gruppe eine Zeile
#            `RECORDED_GROUP: <shortId> | <lastSeen> | <Events> | <Titel>`
#            (neueste zuerst) — sonst bliebe die Ereignisebene unsichtbar: ein
#            Report, der weiter feuert, zaehlt in derselben Zahl wie ein ruhiger.
#            Dazu je erfasster Gruppe eine Zeile
#            `RELEASE_AGE: <shortId> | <release> | <Abstand> | <newest|behind|stale>`:
#            der versionCode des Latest-Events gegen den neuesten Code im Satz.
#            lastSeen sagt nur, DASS ein Report feuert; der Abstand sagt, ob er
#            auf einem veralteten Build feuert (§5.19/§5.20). Schwelle fuer
#            `stale` = SENTRY_RELEASE_AGE_STALE (Default 50 Codes); eine
#            unlesbare Spur bleibt `unknown` und ist kein Blocker.
#   SKIP   — kein Sentry-Token, kein GitHub-Token, HTTP 401/403/Netz
#   FEHLER — unverständliche API-Antwort oder Aufruf-Fehler (exit 1)
#
# Tokens & Quellen (docs/sentry-issues.md):
#   SENTRY_ISSUES_TOKEN — User-Token, Scope project:read (30 Tage)
#   SENTRY_EVENTS_TOKEN — User-Token, Scope event:read (nur Event-Calls; fehlt er, Fallback auf die Issues-Kette)
#   GITHUB_ISSUES_TOKEN — GitHub-Token (CI: secrets.GITHUB_TOKEN)
#   sentry.properties: issues.token → resolve.token → stats.token → auth.token
#   --print-token-source meldet nur die gewählte QUELLE, nie den Token.
#
# Aufruf-Konvention: Python-Heredocs laufen mit `python -X utf8` (cp1252-
# Windows-Crash-Regression, siehe test_sentry_resolve.sh R12).
#
# Fixture-Modus für Offline-Tests: SENTRY_ISSUES_FIXTURE=<dir> mit
#   issues.json    — Sentry-Issues-Liste (Array)
#   ghissues.json  — GitHub-Issue-Bestand (Array, nur .title/.body genutzt)
#   getstatus      — simulierter Sentry-HTTP-Code (Default 200)
#   gh_getstatus   — simulierter GitHub-Listen-HTTP-Code (Default 200)
#   ghstatus       — simulierter GitHub-Erstell-HTTP-Code (Default 201)
#   event_<sid>.json  — Latest-Event-Antwort (200 → Release-Spur im Body)
#   eventstatus_<sid> — simulierter HTTP-Code für den Event-Call (z.B. 403)
#   gh_commentstatus  — simulierter HTTP-Code für den Rollup-Kommentar (Default 201)
#   gh_closestatus    — simulierter HTTP-Code für das Auto-Close-PATCH (Default 200)
#   comments_<num>.json — Kommentare eines bestehenden Sammel-Issues (Marker-Erkennung)
#   ghissues.json enthält offene/geschlossene Issues mit .state/.number/.body/.pull_request
#
# Kamera-Klasse (docs/sentry-issues.md §5.10): die Varianten dieser Klasse
# (idlePreview-Flag, Kamera-Id, obfuskierter Namens-Prefix, „recover exhausted“)
# sind je eine eigene Sentry-Gruppe — als Einzel-Issues entsteht daraus
# Beleg-Rauschen (36 offene Issues aus einer Gerätequelle). Diese Klasse bekommt
# EIN Sammel-Issue: neue Varianten werden dort als Kommentar ergänzt, die
# Dedup-Marker der enthaltenen Gruppen stehen im Body des Sammel-Issues. Die
# Sentry-Gruppe bleibt unangetastet — die Sichtbarkeit aus §5.9/§5.10 gilt
# weiter, nur eben gebündelt. Ausgenommen bleiben die in §5.10 benannten echten
# Defekte (CAMERA_DISCONNECTED, fehlgeschlagene Konfiguration): sie werden
# weiterhin als Einzel-Issue eröffnet.
#
# --print-event-tags SID[,SID…] — read-only Diagnosemodus: zieht pro SID das
# Latest-Event und druckt eine `EVENT_TAGS <sid>: k=v, …`-Zeile (Release-Spur
# für Befundkommentare, z.B. zum Auflösen der Build-Identität). Ohne
# GitHub-Aufrufe, ohne Token-Ausgabe; nutzt dieselben Endpunkte/Fixtures wie
# die Anreicherung oben. Neutraler SKIP (exit 0) bei fehlendem Token oder
# unlesbarer Antwort — FEHLER (exit 1) nur bei fehlender/ungültiger SID-Liste.
# Body-Anreicherung: pro neuem Issue zusätzlich die Stack-Spur aus demselben
# Latest-Event — Culprit plus die drei neuesten Frames (in_app markiert), als
# `- **Stack (Latest-Event):** …`-Zeile direkt unter der Release-Spur. Der
# bisherige Body trug nur den Top-Frame aus den Issue-Metadaten; die
# Zuordnung brauchte damit immer den Sentry-Zugriff, der beim lokalen Token
# mit HTTP 403 endet (#445). Beide Event-Formen werden gelesen (Exception-
# Kette und Thread-Dump), nicht lesbar ⇒ Fallback-Zeile ohne Blocker.
#
# --attach-event-stack SID[,SID…] — dauerhafter Event-Zugriff: zieht pro SID
# denselben Stack wie --print-event-stack und hängt ihn als Kommentar an das
# GitHub-Issue, das den Dedup-Marker `<!-- vivid-sentry-issue: <sid> -->`
# trägt. Hintergrund: lokal endet der Event-Call am Issue-Token mit HTTP 403
# (der Token hat keine event:read-Scope), das CI-Secret des Watchdogs kann es.
# Damit die Frames nicht im Run-Log versanden, wird der Kommentar idempotent
# über `<!-- vivid-event-stack: <sid> -->` gesetzt (zweiter Lauf ergänzt
# nichts). Neutrale SKIP-Zeilen (exit 0) bei fehlendem Event-Token, unlesbarem
# Stack, fehlendem Issue oder fehlender GitHub-Schreibscope; FEHLER (exit 1)
# nur bei fehlender/ungültiger SID-Liste.
#
# Event-Token: SENTRY_EVENTS_TOKEN → `events.token` in sentry.properties →
# bisherige Kette. Die Issues-Liste bleibt auf dem Issue-Token (project:read).
#
# Quelle des Tokens wie immer: SENTRY_ISSUES_TOKEN → issues.token → …
set -euo pipefail
cd "$(dirname "$0")/.."

ORG="${SENTRY_ORG:-privat-jb}"
PROJECT_SLUG="${SENTRY_PROJECT:-vivid}"
GH_REPO="${GITHUB_REPOSITORY:-thoser666/Vivid}"
DOCS_HINT="docs/sentry-issues.md"
FIXTURE="${SENTRY_ISSUES_FIXTURE:-}"
PROPS="${SENTRY_PROPERTIES_FILE:-sentry.properties}"
API="https://sentry.io/api/0"
GH_API="https://api.github.com"

dryrun=0
print_src=0
print_tags=0
tags_sids=""
print_stack=0
stack_sids=""
attach_stack=0
attach_sids=""
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) dryrun=1; shift ;;
    --print-token-source) print_src=1; shift ;;
    --print-event-tags)
      print_tags=1
      shift
      tags_sids="${1:-}"
      if [ $# -gt 0 ]; then shift; fi
      ;;
    --print-event-stack)
      print_stack=1
      shift
      stack_sids="${1:-}"
      if [ $# -gt 0 ]; then shift; fi
      ;;
    --attach-event-stack)
      attach_stack=1
      shift
      attach_sids="${1:-}"
      if [ $# -gt 0 ]; then shift; fi
      ;;
    *)
      echo "FEHLER: unbekanntes Argument: $1 (Aufruf: scripts/check_sentry_issues.sh [--dry-run] [--print-token-source] [--print-event-tags SID[,SID…]] [--print-event-stack SID[,SID…]] [--attach-event-stack SID[,SID…]])"
      exit 1 ;;
  esac
done

# Arbeitsverzeichnis: überschreibbar für Tests (SENTRY_ISSUES_WORKDIR +
# SENTRY_ISSUES_KEEP=1, damit Payloads inspizierbar bleiben).
tmp="${SENTRY_ISSUES_WORKDIR:-}"
if [ -z "$tmp" ]; then tmp=$(mktemp -d); fi
mkdir -p "$tmp"
if [ "${SENTRY_ISSUES_KEEP:-}" != "1" ]; then
  trap 'rm -rf "$tmp"' EXIT
fi

# ── Token-Quelle (Sentry) ────────────────────────────────────────────────
token=""
source="none"
if [ "${SENTRY_ISSUES_TOKEN+x}" = "x" ]; then
  token="$SENTRY_ISSUES_TOKEN"
  source="env"
elif [ -z "$FIXTURE" ] && [ -f "$PROPS" ]; then
  read_prop() {
    (grep -E "^$1=" "$PROPS" 2>/dev/null || true) \
      | tail -1 | cut -d= -f2- | tr -d '\r' | sed 's/^"\(.*\)"$/\1/'
  }
  token=$(read_prop 'issues\.token')
  source="issues.token"
  if [ -z "$token" ]; then
    token=$(read_prop 'resolve\.token')
    source="resolve.token"
  fi
  if [ -z "$token" ]; then
    token=$(read_prop 'stats\.token')
    source="stats.token"
  fi
  if [ -z "$token" ]; then
    token=$(read_prop 'auth\.token')
    source="auth.token"
  fi
fi
if [ "$print_src" = "1" ]; then
  echo "TOKEN_SOURCE=$source"
  exit 0
fi

# ── Event-Token (eigene Scope) ────────────────────────────────────────────
# Events brauchen `event:read`; der Issue-Token hat das oft nicht (HTTP 403
# lokal, das CI-Secret schon). Vorrang: SENTRY_EVENTS_TOKEN → events.token in
# sentry.properties → bisherige Kette. Ein leeres SENTRY_EVENTS_TOKEN (fehlendes
# CI-Secret setzt die Env-Variable leer) zaehlt wie nicht gesetzt und faellt
# auf die bestehende Kette zurueck. Die Issues-Liste bleibt bewusst auf dem
# Issue-Token (project:read), ein reiner event:read-Token würde sie brechen.
events_token="$token"
if [ -n "${SENTRY_EVENTS_TOKEN:-}" ]; then
  events_token="$SENTRY_EVENTS_TOKEN"
elif [ -z "$FIXTURE" ] && [ -f "$PROPS" ]; then
  et=$(grep -E '^events\.token=' "$PROPS" 2>/dev/null | tail -1 | cut -d= -f2- \
    | tr -d '\r' | sed 's/^"\(.*\)"$/\1/' || true)
  [ -n "$et" ] && events_token="$et"
fi

# ── Read-only Diagnosemodus: Event-Tags pro SID (kein GitHub-Zugriff) ──────
if [ "$print_tags" = "1" ]; then
  # Der Token unten wird für die Event-Calls auf die Event-Scope-Instanz
  # umgestellt: dieser Modus liest nur Events, nie die Issues-Liste.
  token="$events_token"
  if [ -z "$token" ]; then
    echo "SKIP: kein Event-Lese-Token — SENTRY_EVENTS_TOKEN (Scope event:read) oder events.token in sentry.properties setzen (Token-Erstellung: $DOCS_HINT)"
    exit 0
  fi
  if [ -z "$tags_sids" ]; then
    echo "FEHLER: --print-event-tags benötigt eine kommagetrennte SID-Liste (Aufruf: scripts/check_sentry_issues.sh --print-event-tags 7806859006,7806863798)"
    exit 1
  fi
  for sid in $(printf '%s' "$tags_sids" | tr ',' ' '); do
    case "$sid" in
      ''|*[!0-9]*)
        echo "EVENT_TAGS $sid: SKIP (ungültige SID — nur Ziffern erlaubt)"
        continue ;;
    esac
    evstatus=""
    evfile="$tmp/event_print.json"
    if [ -n "$FIXTURE" ]; then
      if [ -f "$FIXTURE/event_${sid}.json" ]; then
        evstatus=200
        cp "$FIXTURE/event_${sid}.json" "$evfile"
      elif [ -f "$FIXTURE/eventstatus_${sid}" ]; then
        evstatus=$(tr -d '[:space:]' < "$FIXTURE/eventstatus_${sid}")
      else
        echo "EVENT_TAGS $sid: SKIP (kein Event-Fixture für diese SID)"
        continue
      fi
    else
      evstatus=$(curl -sS -o "$evfile" -w '%{http_code}' \
        -H "Authorization: Bearer $token" \
        "$API/issues/$sid/events/latest/" 2>/dev/null || true)
      [ -n "$evstatus" ] || evstatus=000
    fi
    SID="$sid" EVSTATUS="$evstatus" EVENTFILE="$evfile" python -X utf8 - 2>/dev/null <<'PYTAGS' || true
import json, os, sys

# Gleiches Tag-Set wie die Anreicherung (§3): Versions-Spur + Umfeld-Tags;
# das release-Objekt füllt release/dist, falls die Tags fehlen.
ALLOWED = ["app.version_code", "app.version", "release", "dist", "os", "device", "environment"]

def tag_pairs(t):
    out = {}
    if isinstance(t, dict):
        out = {str(k): str(v) for k, v in t.items()}
    elif isinstance(t, list):
        for e in t:
            if isinstance(e, dict) and "key" in e:
                out[str(e.get("key"))] = str(e.get("value") or "")
            elif isinstance(e, (list, tuple)) and len(e) == 2:
                out[str(e[0])] = str(e[1])
    return out

sid = os.environ["SID"]
status = os.environ["EVSTATUS"]
if status != "200":
    print("EVENT_TAGS %s: not readable (HTTP %s)" % (sid, status))
    sys.exit(0)
try:
    ev = json.load(open(os.environ["EVENTFILE"], encoding="utf-8"))
except Exception:
    print("EVENT_TAGS %s: not readable (HTTP 200, invalid JSON)" % sid)
    sys.exit(0)
if not isinstance(ev, dict):
    print("EVENT_TAGS %s: not readable (HTTP 200, non-object payload)" % sid)
    sys.exit(0)
tags = tag_pairs(ev.get("tags"))
rel = ev.get("release")
if isinstance(rel, dict):
    tags.setdefault("release", str(rel.get("version") or ""))
    tags.setdefault("dist", str(rel.get("dist") or ""))
vals = []
for k in ALLOWED:
    v = (tags.get(k) or "").strip()
    if v and v.lower() != "unknown":
        vals.append("%s=%s" % (k, v))
if vals:
    print("EVENT_TAGS %s: %s" % (sid, ", ".join(vals[:12])[:500]))
else:
    print("EVENT_TAGS %s: HTTP 200 without claimed tags" % sid)
PYTAGS
  done
  exit 0
fi

# ── Read-only Diagnosemodus: Exception-/Thread-Stack pro SID (kein GitHub) ──
# Attribution nach §5.1 braucht den Stack, nicht nur die Versions-Spur. Der
# lokale Token hat oft keine Event-Lesescope (403), das CI-Secret schon —
# deshalb derselbe Weg wie --print-event-tags: gleiche Endpunkte, gleiche
# Fixtures, Ausgabe ohne Token. Gedruckt wird die Kette des LATEST-Events
# (neueste Frames zuerst), in_app-Frames markiert; bei ANR/nativen Events
# ohne Exception-Entry stattdessen der gecrashte bzw. aktuelle Thread.
if [ "$print_stack" = "1" ]; then
  # Wie --print-event-tags: nur Event-Calls, deshalb Token auf Event-Scope.
  token="$events_token"
  if [ -z "$token" ]; then
    echo "SKIP: kein Event-Lese-Token — SENTRY_EVENTS_TOKEN (Scope event:read) oder events.token in sentry.properties setzen (Token-Erstellung: $DOCS_HINT)"
    exit 0
  fi
  if [ -z "$stack_sids" ]; then
    echo "FEHLER: --print-event-stack benötigt eine kommagetrennte SID-Liste (Aufruf: scripts/check_sentry_issues.sh --print-event-stack 7821630074,7821627754)"
    exit 1
  fi
  for sid in $(printf '%s' "$stack_sids" | tr ',' ' '); do
    case "$sid" in
      ''|*[!0-9]*)
        echo "EVENT_STACK $sid: SKIP (ungültige SID — nur Ziffern erlaubt)"
        continue ;;
    esac
    evstatus=""
    evfile="$tmp/event_stack_print.json"
    if [ -n "$FIXTURE" ]; then
      if [ -f "$FIXTURE/event_${sid}.json" ]; then
        evstatus=200
        cp "$FIXTURE/event_${sid}.json" "$evfile"
      elif [ -f "$FIXTURE/eventstatus_${sid}" ]; then
        evstatus=$(tr -d '[:space:]' < "$FIXTURE/eventstatus_${sid}")
      else
        echo "EVENT_STACK $sid: SKIP (kein Event-Fixture für diese SID)"
        continue
      fi
    else
      evstatus=$(curl -sS -o "$evfile" -w '%{http_code}'         -H "Authorization: Bearer $token"         "$API/issues/$sid/events/latest/" 2>/dev/null || true)
      [ -n "$evstatus" ] || evstatus=000
    fi
    SID="$sid" EVSTATUS="$evstatus" EVENTFILE="$evfile" python -X utf8 - 2>/dev/null <<'PYSTACK' || true
import json, os, sys

# Stack-Spur für die Attributionspflicht (§5.1). Beide Event-Formen werden
# gelesen: entries[type=exception] (Java/Kotlin-Crash, ANR-Report) und
# entries[type=threads] (native Aborts, Thread-Dumps). Frames stehen in
# Sentry-Reihenfolge (ältester zuerst) — gedruckt wird umgekehrt, damit der
# Auslöser oben steht.
sid = os.environ["SID"]
status = os.environ["EVSTATUS"]
if status != "200":
    print("EVENT_STACK %s: not readable (HTTP %s)" % (sid, status))
    sys.exit(0)
try:
    ev = json.load(open(os.environ["EVENTFILE"], encoding="utf-8"))
except Exception:
    print("EVENT_STACK %s: not readable (HTTP 200, invalid JSON)" % sid)
    sys.exit(0)
if not isinstance(ev, dict):
    print("EVENT_STACK %s: not readable (HTTP 200, non-object payload)" % sid)
    sys.exit(0)

def frames_of(stacktrace):
    out = []
    for f in (stacktrace or {}).get("frames") or []:
        if not isinstance(f, dict):
            continue
        loc = f.get("filename") or f.get("module") or "?"
        fn = f.get("function") or "?"
        ln = f.get("lineno")
        mark = " [in_app]" if f.get("in_app") else ""
        out.append("%s:%s in %s%s" % (loc, "?" if ln is None else ln, fn, mark))
    return out

values = []
for entry in ev.get("entries") or []:
    if not isinstance(entry, dict):
        continue
    if entry.get("type") == "exception":
        data = entry.get("data") or {}
        for v in data.get("values") or []:
            if isinstance(v, dict):
                values.append(v)
    elif entry.get("type") == "threads":
        data = entry.get("data") or {}
        threads = [t for t in (data.get("values") or []) if isinstance(t, dict)]
        picked = [t for t in threads if t.get("crashed")]
        if not picked:
            picked = [t for t in threads if t.get("current")]
        if not picked:
            picked = threads[:1]
        for t in picked:
            values.append({"type": "Thread",
                           "value": t.get("name") or t.get("id") or "?",
                           "stacktrace": t.get("stacktrace")})

if not values:
    print("EVENT_STACK %s: HTTP 200 without exception/thread stack" % sid)
    sys.exit(0)

print("EVENT_STACK %s: %d exception(s)/thread(s)" % (sid, len(values)))
for v in values[:3]:
    typ = str(v.get("type") or "Throwable")
    val = str(v.get("value") or "")
    print("  %s: %s" % (typ, val[:200]))
    for i, line in enumerate(reversed(frames_of(v.get("stacktrace"))[-15:]), 1):
        print("    #%-2d %s" % (i, line[:220]))
def _classify_deobfuscation(values):
    r8 = vivid = total = 0
    for v in values:
        for f in (v.get("stacktrace") or {}).get("frames") or []:
            if not isinstance(f, dict):
                continue
            total += 1
            # Alle String-Felder des Frames absuchen statt einen Key zu raten:
            # die r8-Id steht je nach SDK-Version in module, filename oder
            # abs_path. Der erste Anlauf las nur module/filename und meldete
            # fuer alle fuenf Feld-SIDs "no-app-frames", obwohl deren Frames
            # nachweislich r8-map-id-Traeger sind — ein still falsches Gruen.
            blob = " ".join(v for v in f.values() if isinstance(v, str))
            if "r8-map-id-" in blob:
                r8 += 1
            if "com.vivid" in blob:
                vivid += 1
    if vivid:
        return "mapped", r8, vivid, total
    if r8:
        return "obfuscated", r8, vivid, total
    if total:
        return "no-app-frames", r8, vivid, total
    return "no-frames", r8, vivid, total

# Gegencheck zum Mapping-Upload (§5.9): ob Sentry die Frames dieses Events
# aufloesen kann, ist an den Frames selbst ablesbar — ein Build ohne
# hochgeladenes Mapping traegt `r8-map-id-…`-Module und Ein-Buchstaben-Namen,
# ein Build mit Mapping `com.vivid.…`-Klassen.
_state, _r8, _vivid, _total = _classify_deobfuscation(values)
print("EVENT_DEOBFUSCATION %s: %s (%d r8-map-id frame(s), %d com.vivid frame(s), %d frame(s) total)"
      % (sid, _state, _r8, _vivid, _total))
PYSTACK
  done
  exit 0
fi

# ── Stack als Nachtrag ans zugeordnete GitHub-Issue ───────────────────────
# Der lokale `issues.token` scheitert an der Event-API mit HTTP 403, das
# CI-Secret nicht. Damit die Frames nicht im Run-Log versanden, holt dieser
# Modus denselben Stack (`--print-event-stack`) und kommentiert ihn am Issue,
# das den Dedup-Marker `<!-- vivid-sentry-issue: <sid> -->` trägt. Idempotent
# über `<!-- vivid-event-stack: <sid> -->`: ein zweiter Lauf ergänzt nichts.
# Vertrag wie die übrigen Modi: fehlender Token / unlesbarer Stack / fehlendes
# Issue ⇒ SKIP-Zeile (exit 0); FEHLER (exit 1) nur bei fehlender SID-Liste.
if [ "$attach_stack" = "1" ]; then
  if [ -z "$events_token" ]; then
    echo "SKIP: kein Event-Lese-Token — SENTRY_EVENTS_TOKEN (Scope event:read) oder events.token in sentry.properties setzen; das CI-Secret des Watchdogs hat die Scope ($DOCS_HINT)"
    exit 0
  fi
  if [ -z "$attach_sids" ]; then
    echo "FEHLER: --attach-event-stack benötigt eine kommagetrennte SID-Liste (Aufruf: scripts/check_sentry_issues.sh --attach-event-stack 7837272225,7849844885)"
    exit 1
  fi
  if [ -z "${GITHUB_ISSUES_TOKEN:-}" ] && [ -z "$FIXTURE" ]; then
    echo "SKIP: kein GitHub-Token (GITHUB_ISSUES_TOKEN) — der Nachtrag braucht issues:write ($DOCS_HINT)"
    exit 0
  fi
  for sid in $(printf '%s' "$attach_sids" | tr ',' ' '); do
    case "$sid" in
      ''|*[!0-9]*)
        echo "EVENT_STACK_ATTACH $sid: SKIP (ungültige SID — nur Ziffern erlaubt)"
        continue ;;
    esac
    # Kind ohne Workdir starten: sonst raeumt dessen EXIT-Trap das Verzeichnis
    # des aufrufenden Laufs weg (SENTRY_ISSUES_WORKDIR wird vererbt).
    stack_text=$(SENTRY_ISSUES_WORKDIR= SENTRY_ISSUES_KEEP= \
      bash "$0" --print-event-stack "$sid" 2>/dev/null || true)
    case "$stack_text" in
      ""|*"not readable"*|*"SKIP: kein Event-Lese-Token"*|*"SKIP (kein Event-Fixture"*)
        echo "EVENT_STACK_ATTACH $sid: SKIP (Stack nicht lesbar — kein Kommentar angelegt)"
        continue ;;
    esac
    # Issue-Nummer über den Dedup-Marker (state=all, Pull Requests ausgenommen).
    ghfiles=""
    if [ -n "$FIXTURE" ]; then
      if [ -f "$FIXTURE/ghissues.json" ]; then ghfiles="$FIXTURE/ghissues.json"; fi
      if [ -z "$ghfiles" ] && [ -f "$FIXTURE/issues.json" ]; then ghfiles="$FIXTURE/issues.json"; fi
    else
      for gp in 1 2 3; do
        curl -sS -o "$tmp/attach_gh.$gp" -H "Authorization: Bearer ${GITHUB_ISSUES_TOKEN:-}" \
          -H "Accept: application/vnd.github+json" \
          "$GH_API/repos/$GH_REPO/issues?state=all&per_page=100&page=$gp" 2>/dev/null || true
      done
      ghfiles="$tmp/attach_gh.1 $tmp/attach_gh.2 $tmp/attach_gh.3"
    fi
    num=$(SID="$sid" python -X utf8 - $ghfiles 2>/dev/null <<'PYATTR' || true
import json, os, re, sys

sid = os.environ["SID"]
pat = re.compile(r"vivid-sentry-issue:\s*%s(?!\d)" % re.escape(sid))
for path in sys.argv[1:]:
    try:
        data = json.load(open(path, encoding="utf-8"))
    except Exception:
        continue
    if not isinstance(data, list):
        continue
    for it in data:
        if not isinstance(it, dict) or it.get("pull_request"):
            continue
        if it.get("number") and pat.search(str(it.get("body") or "")):
            print(it["number"])
            sys.exit(0)
PYATTR
)
    if [ -z "$num" ]; then
      echo "EVENT_STACK_ATTACH $sid: SKIP (kein GitHub-Issue mit Marker vivid-sentry-issue)"
      continue
    fi
    # Idempotenz: derselbe Marker im Kommentar-Bestand? (state=all-Nachtrag)
    if [ -n "$FIXTURE" ] && [ -f "$FIXTURE/comments_$num.json" ]; then
      cfrag="$FIXTURE/comments_$num.json"
    elif [ -n "$FIXTURE" ]; then
      printf '[]' > "$tmp/comments_$num.json"
      cfrag="$tmp/comments_$num.json"
    else
      cstatus=$(curl -sS -o "$tmp/comments_$num.json" -w '%{http_code}' \
        -H "Authorization: Bearer ${GITHUB_ISSUES_TOKEN:-}" \
        -H "Accept: application/vnd.github+json" \
        "$GH_API/repos/$GH_REPO/issues/$num/comments?per_page=100" 2>/dev/null || true)
      if [ "$cstatus" != "200" ]; then
        echo "EVENT_STACK_ATTACH $sid: SKIP (Kommentarliste HTTP ${cstatus:-000})"
        continue
      fi
      cfrag="$tmp/comments_$num.json"
    fi
    if grep -qF "<!-- vivid-event-stack: $sid -->" "$cfrag" 2>/dev/null; then
      echo "EVENT_STACK_ATTACH $sid: vorhanden (in #$num) — nichts ergänzt"
      continue
    fi
    SID="$sid" STACK_TEXT="$stack_text" python -X utf8 - > "$tmp/attach_$sid.json" <<'PYATTR2'
import json, os

sid = os.environ["SID"]
text = os.environ.get("STACK_TEXT", "").rstrip()
body = ("<!-- vivid-event-stack: %s -->\n"
        "## Event stack (latest event, Sentry `%s`)\n\n"
        "Gezogen mit einem Token mit `event:read` (docs/sentry-issues.md §1/§4): "
        "der lokale `issues.token` scheitert an der Event-API mit HTTP 403, das "
        "CI-Secret des Watchdogs nicht.\n\n"
        "```\n%s\n```\n") % (sid, sid, text)
print(json.dumps({"body": body}))
PYATTR2
    if [ -n "$FIXTURE" ]; then
      poststatus=$(cat "$FIXTURE/gh_commentstatus" 2>/dev/null || echo 201)
    else
      poststatus=$(curl -sS -o "$tmp/attach_post_$sid.json" -w '%{http_code}' \
        -X POST -H "Authorization: Bearer ${GITHUB_ISSUES_TOKEN:-}" \
        -H "Accept: application/vnd.github+json" -H "Content-Type: application/json" \
        -d @"$tmp/attach_$sid.json" \
        "$GH_API/repos/$GH_REPO/issues/$num/comments" 2>/dev/null || true)
      [ -n "$poststatus" ] || poststatus=000
    fi
    case "$poststatus" in
      200|201) echo "EVENT_STACK_ATTACH $sid: kommentiert in #$num" ;;
      401|403) echo "SKIP: GitHub-Token ohne issues:write — Nachtrag übersprungen ($DOCS_HINT)"; exit 0 ;;
      *) echo "EVENT_STACK_ATTACH $sid: SKIP (Kommentar HTTP $poststatus)" ;;
    esac
  done
  exit 0
fi

# ── API-Status-SKIPs ─────────────────────────────────────────────────────
skip_sentry_status() {
  case "$1" in
    000) echo "SKIP: Sentry nicht erreichbar (Netzwerk, Issues-Abfrage) — kein Watchdog-Lauf ($DOCS_HINT)"; exit 0 ;;
    401) echo "SKIP: Sentry-Token ungültig/abgelaufen — neu erstellen ($DOCS_HINT)"; exit 0 ;;
    403) echo "SKIP: Sentry-Token ohne Lesescopes — project:read nötig ($DOCS_HINT)"; exit 0 ;;
    *)   echo "SKIP: unerwarteter HTTP-Status $1 (Sentry-Issues-Abfrage)"; exit 0 ;;
  esac
}
skip_gh_status() {
  case "$1" in
    000) echo "SKIP: GitHub nicht erreichbar (Netzwerk, Issue-Listen/-Erstellung)"; exit 0 ;;
    401) echo "SKIP: GitHub-Token ungültig — GITHUB_ISSUES_TOKEN prüfen ($DOCS_HINT)"; exit 0 ;;
    403) echo "SKIP: GitHub-Token ohne issues:write — GITHUB_ISSUES_TOKEN/Workflow-Permissions prüfen ($DOCS_HINT)"; exit 0 ;;
    404) echo "SKIP: GitHub-Repo $GH_REPO nicht gefunden bzw. kein Zugriff"; exit 0 ;;
    *)   echo "SKIP: unerwarteter HTTP-Status $1 (GitHub-API)"; exit 0 ;;
  esac
}

# ── Phase A-Vorbereitung: Quellen (Sentry + GitHub-Bestand) ─────────────
frag_files=""
closed_frag_files=""
gh_files=""
rollup_num=""
rollup_comments_file=""
rc=0
if [ -n "$FIXTURE" ]; then
  if [ ! -d "$FIXTURE" ]; then echo "SKIP: Fixture-Verzeichnis fehlt: $FIXTURE"; exit 0; fi
  getstatus=$(cat "$FIXTURE/getstatus" 2>/dev/null || echo 200)
  [ "$getstatus" = "200" ] || skip_sentry_status "$getstatus"
  frag_files="$FIXTURE/issues.json"
  gh_getstatus=$(cat "$FIXTURE/gh_getstatus" 2>/dev/null || echo 200)
  if [ "$gh_getstatus" = "200" ]; then
    gh_files="$FIXTURE/ghissues.json"
  else
    skip_gh_status "$gh_getstatus"
  fi
else
  if [ -z "$token" ]; then
    echo "SKIP: kein Sentry-Lese-Token — SENTRY_ISSUES_TOKEN setzen oder issues.token in sentry.properties ablegen (Token-Erstellung: $DOCS_HINT)"
    exit 0
  fi
  if [ -z "${GITHUB_ISSUES_TOKEN:-}" ]; then
    echo "SKIP: kein GitHub-Token (GITHUB_ISSUES_TOKEN) — Dedup wäre blind, keine Erstellung ohne Bestandsabgleich ($DOCS_HINT)"
    exit 0
  fi

  # Sentry-Issues (unresolved, sort=new) mit Pagination.
  : > "$tmp/frags"
  cursor=""
  for page in $(seq 1 25); do
    url="$API/projects/$ORG/$PROJECT_SLUG/issues/?query=is:unresolved&sort=new&limit=100"
    if [ -n "$cursor" ]; then url="$url&cursor=$cursor"; fi
    getstatus=$(curl -sS -D "$tmp/hdr.$page" -o "$tmp/page.$page" -w '%{http_code}' \
      -H "Authorization: Bearer $token" "$url" 2>/dev/null || echo 000)
    if [ "$getstatus" != "200" ]; then skip_sentry_status "$getstatus"; fi
    echo "$tmp/page.$page" >> "$tmp/frags"
    frag_files=$(cat "$tmp/frags")
    cursor=$(CURLHDR="$tmp/hdr.$page" python -X utf8 - <<'PY'
import os, re
h = open(os.environ["CURLHDR"], encoding="utf-8", errors="replace").read()
m = re.search(r'<([^>]*cursor=[^>]*)>\s*;\s*rel="next"', h)
print(m.group(1) if m else "")
PY
)
    [ -z "$cursor" ] && break
  done

  # Sentry-Issues (resolved/ignored) für den Auto-Close-Abgleich, je Status
  # mit eigener Pagination. Ein Fehler hier ist ein neutraler SKIP (vor jeder
  # GitHub-Schreibaktion), damit nie ohne vollständige Sicht geschlossen wird.
  : > "$tmp/closed_frags"
  for closed_q in resolved ignored; do
    cursor=""
    for page in $(seq 1 25); do
      url="$API/projects/$ORG/$PROJECT_SLUG/issues/?query=is:$closed_q&sort=new&limit=100"
      if [ -n "$cursor" ]; then url="$url&cursor=$cursor"; fi
      getstatus=$(curl -sS -D "$tmp/hdr_${closed_q}.$page" -o "$tmp/page_${closed_q}.$page" -w '%{http_code}' \
        -H "Authorization: Bearer $token" "$url" 2>/dev/null) || getstatus=000
      [ -n "$getstatus" ] || getstatus=000
      if [ "$getstatus" != "200" ]; then skip_sentry_status "$getstatus"; fi
      echo "$tmp/page_${closed_q}.$page" >> "$tmp/closed_frags"
      cursor=$(CURLHDR="$tmp/hdr_${closed_q}.$page" python -X utf8 - <<'PY'
import os, re
h = open(os.environ["CURLHDR"], encoding="utf-8", errors="replace").read()
m = re.search(r'<([^>]*cursor=[^>]*)>\s*;\s*rel="next"', h)
print(m.group(1) if m else "")
PY
)
      [ -z "$cursor" ] && break
    done
  done
  closed_frag_files=$(cat "$tmp/closed_frags")

  # GitHub-Bestand (state=all → auch geschlossene Issues deduplizieren Markern).
  : > "$tmp/ghfrags"
  gh_next="$GH_API/repos/$GH_REPO/issues?state=all&per_page=100&page=1"
  for page in $(seq 1 25); do
    gh_getstatus=$(curl -sS -D "$tmp/ghhdr.$page" -o "$tmp/ghpage.$page" -w '%{http_code}' \
      -H "Authorization: Bearer ${GITHUB_ISSUES_TOKEN:-}" \
      -H "Accept: application/vnd.github+json" "$gh_next" 2>/dev/null || echo 000)
    if [ "$gh_getstatus" != "200" ]; then skip_gh_status "$gh_getstatus"; fi
    echo "$tmp/ghpage.$page" >> "$tmp/ghfrags"
    gh_files=$(cat "$tmp/ghfrags")
    gh_next=$(CURLHDR="$tmp/ghhdr.$page" python -X utf8 - <<'PY'
import os, re
h = open(os.environ["CURLHDR"], encoding="utf-8", errors="replace").read()
m = re.search(r'<([^>]+)>\s*;\s*rel="next"', h)
print(m.group(1) if m else "")
PY
)
    [ -z "$gh_next" ] && break
  done
fi

# Offenes Kamera-Sammel-Issue finden und seine Kommentarliste laden: dort
# stehen die Dedup-Marker späterer Varianten, die im Body fehlen. Ohne lesbare
# Kommentare wird das Sammel-Issue nie automatisch geschlossen (fail-safe).
if [ -n "$gh_files" ]; then
  rollup_num=$(SENTRY_ISSUES_GH_FILES="$gh_files" python -X utf8 - 2>/dev/null <<'PYROLLUP' || true
import json, os
ROLLUP = "<!-- vivid-sentry-camera-rollup -->"
for f in os.environ["SENTRY_ISSUES_GH_FILES"].split():
    try:
        data = json.load(open(f, encoding="utf-8"))
    except Exception:
        continue
    if not isinstance(data, list):
        continue
    for it in data:
        if not isinstance(it, dict) or it.get("pull_request"):
            continue
        body = str(it.get("body") or "")
        state = str(it.get("state") or "open").lower()
        if ROLLUP in body and state == "open" and it.get("number"):
            print(it["number"])
            raise SystemExit(0)
PYROLLUP
)
  if [ -n "$rollup_num" ]; then
    if [ -n "$FIXTURE" ]; then
      if [ -f "$FIXTURE/comments_$rollup_num.json" ]; then
        rollup_comments_file="$FIXTURE/comments_$rollup_num.json"
      fi
    else
      cst=$(curl -sS -D "$tmp/rollup_comments.hdr" -o "$tmp/rollup_comments.json" -w '%{http_code}' \
        -H "Authorization: Bearer ${GITHUB_ISSUES_TOKEN:-}" \
        -H "Accept: application/vnd.github+json" \
        "$GH_API/repos/$GH_REPO/issues/$rollup_num/comments?per_page=100" 2>/dev/null) || cst=000
      [ -n "$cst" ] || cst=000
      # Mehr als 100 Kommentare (Link rel=next): nicht nur die erste Seite
      # lesen, sonst koennte ein spaeter Marker fehlen -> Rollup bleibt offen.
      if [ "$cst" = "200" ] && ! grep -q 'rel="next"' "$tmp/rollup_comments.hdr" 2>/dev/null; then
        rollup_comments_file="$tmp/rollup_comments.json"
      fi
    fi
  fi
fi

# ── Phase A: Kandidaten offline berechnen (kein Netz). Bei Kandidaten
# werden GitHub-Payloads als Dateien geschrieben + Marker WOULD_ISSUE=N;
# bei 0 Kandidaten druckt sie das OK-Urteil selbst.
out_a=$(SENTRY_ISSUES_FRAG_FILES="$frag_files" \
  SENTRY_ISSUES_GH_FILES="$gh_files" \
  SENTRY_ISSUES_ROLLUP_NUMBER="$rollup_num" \
  SENTRY_ISSUES_ROLLUP_COMMENTS="$rollup_comments_file" \
  SENTRY_ISSUES_API="$API" \
  SENTRY_ISSUES_ORG="$ORG" \
  SENTRY_ISSUES_PROJECT="$PROJECT_SLUG" \
  SENTRY_ISSUES_TMP="$tmp" python -X utf8 - $closed_frag_files 2>/dev/null <<'PY' || rc=$?
import json, os, re, sys

# Kamera-Klasse (§5.10): gebündelt statt ein Issue pro Variante. Die
# Dedup-Marker der Mitglieder stehen im Body des Sammel-Issues, damit die
# bestehende Dedup-Logik sie ohne Sonderfall als "bereits erfasst" liest.
ROLLUP_MARKER = "<!-- vivid-sentry-camera-rollup -->"
CAMERA_RE = re.compile(
    r"(Camera no detected|Open camera [^\n]*failed|Camera error \(|"
    r"Camera recover exhausted|Idle camera:|CAMERA_DISCONNECTED)")
# Ausnahmen (§5.10): ein getrenntes Kameragerät und eine fehlgeschlagene
# Konfiguration sind echte Defekte, keine Gerätezustands-Variante — sie bleiben
# Einzel-Issues, damit der Fehler nicht im Sammel-Issue verschwindet.
CAMERA_EXCEPTION_RE = re.compile(r"(CAMERA_DISCONNECTED|Configuration failed)")

frag_files = [f for f in os.environ["SENTRY_ISSUES_FRAG_FILES"].split() if f]
# Geschlossene Fragmente als Kommandozeilen-Argumente: MSYS konvertiert jeden
# Pfad einzeln (eine env-Liste wuerde nur den ersten Pfad auf Windows mappen).
closed_frag_files = [f for f in sys.argv[1:] if f]
gh_files = [f for f in os.environ["SENTRY_ISSUES_GH_FILES"].split() if f]
rollup_num = os.environ.get("SENTRY_ISSUES_ROLLUP_NUMBER", "")
rollup_comments_file = os.environ.get("SENTRY_ISSUES_ROLLUP_COMMENTS", "")

def load_json(f, what):
    try:
        data = json.load(open(f, encoding="utf-8"))
    except Exception as e:
        print("FEHLER: %s-Antwort (%s) ist kein gültiges JSON (%s)" % (what, f, e))
        sys.exit(1)
    if not isinstance(data, list):
        print("FEHLER: %s-Antwort (%s) ist keine Liste — API-Feldformat geändert?" % (what, f))
        sys.exit(1)
    return data

issues = []
for f in frag_files:
    issues.extend(load_json(f, "Sentry-Issues"))
closed_issues = []
for f in closed_frag_files:
    closed_issues.extend(load_json(f, "Sentry-resolved/ignored"))

# Status der verknüpften Sentry-Gruppen für den Auto-Close-Abgleich. In
# Fixture-Läufen stehen resolved/ignored ebenfalls in issues.json; live kommen
# sie aus den separaten is:resolved-/is:ignored-Abfragen.
closed_status = {}
for it in issues + closed_issues:
    if not isinstance(it, dict):
        continue
    status = str(it.get("status") or "").lower()
    if status in ("resolved", "ignored"):
        closed_status[str(it.get("id", "?"))] = status

rollup_comment_markers = []
rollup_comments_known = False
if rollup_comments_file:
    try:
        comments = json.load(open(rollup_comments_file, encoding="utf-8"))
    except Exception:
        comments = []
    if isinstance(comments, list):
        rollup_comments_known = True
        for c in comments:
            if isinstance(c, dict):
                for m in re.finditer(r"vivid-sentry-issue:\s*(\d+)", str(c.get("body") or "")):
                    rollup_comment_markers.append(m.group(1))

existing_markers = set()
open_gh_issues = []
rollup_number = ""
for f in gh_files:
    for it in load_json(f, "GitHub-Issues"):
        if not isinstance(it, dict):
            continue
        if it.get("pull_request"):
            continue
        body = str(it.get("body") or "")
        markers = []
        for m in re.finditer(r"vivid-sentry-issue:\s*(\d+)", body):
            existing_markers.add(m.group(1))
            markers.append(m.group(1))
        is_rollup = ROLLUP_MARKER in body
        if is_rollup and it.get("number"):
            rollup_number = it.get("number")
        state = str(it.get("state") or "open").lower()
        if state == "open" and it.get("number") and markers:
            markers = sorted(set(markers))
            comments_known = True
            if is_rollup:
                if str(it.get("number")) == str(rollup_num or ""):
                    comments_known = rollup_comments_known
                    markers = sorted(set(markers + rollup_comment_markers))
                else:
                    # Keine Kommentarliste für dieses Rollup geladen: nie raten.
                    comments_known = False
            open_gh_issues.append({
                "number": str(it.get("number")),
                "markers": markers,
                "rollup": is_rollup,
                "comments_known": comments_known,
            })

MARKER_TEMPLATE = "<!-- vivid-sentry-issue: %s -->"
def norm_head(s):
    return " ".join((s or "").split())

candidates = []
rollup_rows = []
already_reported = 0
recorded_rows = []
for it in issues:
    if not isinstance(it, dict):
        continue
    if str(it.get("status") or "").lower() in ("resolved", "ignored"):
        continue
    sid = str(it.get("id", "?"))
    if sid in existing_markers:
        already_reported += 1
        # Ereignisebene (§5.17): fuer bereits erfasste Gruppen blieb lastSeen
        # bisher unsichtbar — eine Gruppe, die weiter feuert, sah im Lauf wie
        # Ruhe aus. Die Felder werden hier direkt gelesen, weil die ausfuehrliche
        # Auswertung erst nach dem Dedup-Zweig folgt.
        recorded_rows.append({
            "sid": sid,
            "short": str(it.get("shortId") or ("SID-" + sid)),
            "last": str(it.get("lastSeen") or "-"),
            "count": str(it.get("count") or "0"),
            "title": norm_head(str(it.get("title") or "Unbekannter Fehler"))[:150],
        })
        continue
    title = str(it.get("title") or "Unbekannter Fehler")
    if len(title) > 120:
        title = title[:117] + "..."
    short = str(it.get("shortId") or ("SID-" + sid))
    level = str(it.get("level") or "error")
    metadata = it.get("metadata") or {}
    mtype = str(metadata.get("type") or "")
    mvalue = str(metadata.get("value") or "")
    mfunc = str(metadata.get("function") or "")
    mfile = str(metadata.get("filename") or "")
    top = (mfile and ("%s:%s" % (mfile, mfunc))) or mfunc or mtype or title
    permalink = str(it.get("permalink") or (
        "https://sentry.io/organizations/%s/issues/%s/?project=%s" % (
            os.environ["SENTRY_ISSUES_ORG"], sid, os.environ["SENTRY_ISSUES_PROJECT"])))
    count = str(it.get("count") or "0")
    users = str(it.get("userCount") or "0")
    first = str(it.get("firstSeen") or "-")
    last = str(it.get("lastSeen") or "-")

    # Kamera-Klasse: nicht als Einzel-Issue kandidieren lassen.
    if ((CAMERA_RE.search(title) or CAMERA_RE.search(mvalue))
            and not CAMERA_EXCEPTION_RE.search(title + " " + mvalue)):
        rollup_rows.append({"sid": sid, "short": short, "title": norm_head(title),
                            "level": level, "count": count, "users": users,
                            "last": last, "permalink": permalink})
        continue

    tag_line = ""
    allowed = {"os", "device", "dist", "environment", "release"}
    vals = []
    for t in it.get("tags") or []:
        if isinstance(t, dict):
            k, v = str(t.get("key") or ""), str(t.get("value") or "")
        else:
            continue
        if k.lower() in allowed and v and v.lower() != "unknown":
            vals.append("%s=%s" % (k, v))
    if vals:
        joined = ", ".join(vals[:8])
        tag_line = "- **Tags:** %s" % (joined[:300])

    typeline = ""
    if mtype and mvalue:
        typeline = "- **Typ/Wert:** %s: %s" % (mtype, mvalue[:240])
    elif mtype:
        typeline = "- **Typ:** %s" % mtype

    body = "\n".join([
        MARKER_TEMPLATE % sid,
        "",
        "## Beschreibung / Description",
        "",
        "Sentry-Report: %s" % norm_head(short),
        "",
        "- **Top-Frame:** %s" % norm_head(top)[:200],
        typeline,
        "- **Sentry-Issue:** %s" % short,
        "- **Permalink:** %s" % permalink,
        "- **Level:** %s" % level,
        "- **Events:** %s (%s Nutzer betroffen)" % (count, users),
        "- **Erstmals gesehen:** %s" % first,
        "- **Zuletzt:** %s" % last,
        tag_line,
        "",
        "[Vollständigen Report in Sentry öffnen](%s)" % permalink,
        "",
        "## Schritte zum Reproduzieren / Steps to reproduce",
        "",
        "Stacktrace & Kontext im Sentry-Report (Permalink oben).",
        "",
        "## Weitere Infos / Additional context",
        "",
        "Automatisch erstellt vom Sentry-Issues-Watchdog (scripts/check_sentry_issues.sh, "
        "stündlicher Cron). Autorität: Org %s, Projekt %s (%s). Details: docs/sentry-issues.md." % (
            os.environ["SENTRY_ISSUES_ORG"], os.environ["SENTRY_ISSUES_PROJECT"], short),
    ])
    payload = {
        "title": "[Sentry] %s" % title,
        "body": body,
        "labels": ["sentry"],
    }
    candidates.append((sid, title, last, payload))

candidates.sort(key=lambda c: c[2])  # deterministisch: ältestes lastSeen zuerst

out = os.environ["SENTRY_ISSUES_TMP"]
for i, (sid, title, _last, payload) in enumerate(candidates, 1):
    with open(os.path.join(out, "issue_%d.json" % i), "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False)
    # sid-Übergabe an Phase B (Event-Tags-Anreicherung pro neuem Issue).
    with open(os.path.join(out, "sid_%d.txt" % i), "w", encoding="utf-8") as fh:
        fh.write(sid + "\n")
    print("CANDIDATE: %s → %s" % (sid, title))

def _md_row(r):
    return "| %s | %s | %s | %s | %s |" % (
        r["short"], r["level"], r["count"], r["last"][:19],
        r["title"].replace("|", "\\|")[:150])

def _markers(rows):
    return ["<!-- vivid-sentry-issue: %s -->" % r["sid"] for r in rows]

if rollup_rows:
    rollup_rows.sort(key=lambda r: r["last"])
    table = ["| Sentry | Level | Events | Zuletzt | Titel |", "|---|---|---|---|---|"]
    table += [_md_row(r) for r in rollup_rows]
    head = [
        ROLLUP_MARKER,
        "",
        "## Kamera-Klasse: ein Sammel-Issue (docs/sentry-issues.md §5.10)",
        "",
        "Alle offenen Sentry-Gruppen der Kamera-Klasse landen hier — statt in einem",
        "eigenen Issue pro Variante (idlePreview-Flag, Kamera-Id, obfuskierter",
        "Namens-Prefix). Die Klasse ist laut §5.10 erwarteter Gerätezustand auf dem",
        "Entwicklungsgerät (V2454A) und kein App-Defekt; die Sichtbarkeit bleibt, weil",
        "jede neue Variante hier als Kommentar auftaucht und die Sentry-Gruppe selbst",
        "unangetastet bleibt (keine Ignore-Regel, kein Filtern — §5.9).",
        "",
        "Der stündliche Watchdog hängt neue Varianten an dieses Issue an, statt ein",
        "Einzel-Issue zu eröffnen.",
        "",
    ]
    tail = ["", "## Erfasste Gruppen (Dedup-Marker)", "",
            "<details><summary>Marker</summary>", ""] + _markers(rollup_rows) + ["", "</details>"]
    with open(os.path.join(os.environ["SENTRY_ISSUES_TMP"], "rollup_body.json"),
              "w", encoding="utf-8") as fh:
        json.dump({"title": "[Sentry] Kamera-Klasse: Sammel-Issue (docs/sentry-issues.md §5.10)",
                   "body": "\n".join(head + table + tail), "labels": ["sentry"]}, fh,
                  ensure_ascii=False)
    comment = (["Neue Kamera-Gruppen aus diesem Watchdog-Lauf:", ""] + table +
               ["", "<details><summary>Dedup-Marker</summary>", ""] +
               _markers(rollup_rows) + ["", "</details>"])
    with open(os.path.join(os.environ["SENTRY_ISSUES_TMP"], "rollup_comment.json"),
              "w", encoding="utf-8") as fh:
        json.dump({"body": "\n".join(comment)}, fh, ensure_ascii=False)
    for r in rollup_rows:
        print("ROLLUP_ROW: %s → %s" % (r["sid"], r["title"]))

close_list = []
close_skips = []
for g in open_gh_issues:
    markers = g["markers"]
    states = {sid: closed_status.get(sid) for sid in markers}
    all_closed = bool(markers) and all(states.values())
    if all_closed and (not g["rollup"] or g["comments_known"]):
        reasons = "+".join(sorted(set(states.values())))
        close_list.append((g["number"], markers, reasons, g["rollup"]))
    elif g["rollup"]:
        closed_n = sum(1 for st in states.values() if st)
        if closed_n or all_closed:
            why = ("comments unavailable" if all_closed and not g["comments_known"]
                   else "%d/%d linked Sentry group(s) resolved/ignored" % (closed_n, len(markers)))
            close_skips.append((g["number"], why))

close_list.sort(key=lambda c: c[0])
with open(os.path.join(out, "close_list.tsv"), "w", encoding="utf-8", newline="\n") as fh:
    for number, markers, reasons, is_rollup in close_list:
        fh.write("%s\t%s\t%s\t%s\n" % (
            number, ",".join(markers), reasons, "rollup" if is_rollup else "single"))
for number, markers, reasons, is_rollup in close_list:
    print("CLOSE: #%s | sentry=%s | status=%s | %s" % (
        number, ",".join(markers), reasons,
        "rollup_all_resolved_or_ignored" if is_rollup else "linked_resolved_or_ignored"))
for number, why in close_skips:
    print("CLOSE_SKIP: #%s | rollup kept open (%s)" % (number, why))
print("WOULD_CLOSE=%d" % len(close_list))
print("CAMERA_ROLLUP=%d" % len(rollup_rows))
print("ROLLUP_ISSUE=%s" % rollup_number)
if recorded_rows:
    recorded_rows.sort(key=lambda r: r["last"], reverse=True)
    for r in recorded_rows:
        print("RECORDED_GROUP: %s | %s | %s | %s" % (
            r["short"], r["last"][:19], r["count"], r["title"]))
    # SID-Zuordnung fuer die Release-Alter-Phase (Bash kann nicht zurueckfragen):
    # eine Zeile `<shortId> <sid>` je erfasster Gruppe.
    # newline="\n": Windows-Textmodus schriebe CRLF, und die SID-Liste der
    # Alter-Phase wuerde am \r scheitern (nur die letzte SID bliebe gueltig).
    with open(os.path.join(out, "recorded_refs.txt"), "w", encoding="utf-8", newline="\n") as fh:
        for r in recorded_rows:
            fh.write("%s %s\n" % (r["short"], r["sid"]))
print("Sentry: %d unresolved geprüft | bereits erfasst: %d | neu: %d" % (
    len(issues), already_reported, len(candidates)))
print("WOULD_ISSUE=%d" % len(candidates))
sys.exit(0)
PY
)
printf '%s\n' "$out_a"
if [ "$rc" -ne 0 ]; then
  exit "$rc"
fi

# Fehlerfälle daraus direkt weiterleiten (Fail-closed).
if printf '%s\n' "$out_a" | grep -q '^FEHLER:' ; then
  printf '%s\n' "$out_a" | grep '^FEHLER:'
  exit 1
fi

count=$(printf '%s\n' "$out_a" | grep -o 'WOULD_ISSUE=[0-9]*' | cut -d= -f2)
if [ -z "$count" ]; then
  echo "FEHLER: Phase-A-Output ohne WOULD_ISSUE-Marker — Script-Formatbruch?"
  exit 1
fi

# Kamera-Klasse (§5.10): Anzahl der Gruppen für das Sammel-Issue + dessen Nummer,
# falls es bereits existiert (dann Kommentar statt Neuanlage).
rollup_count=$(printf '%s\n' "$out_a" | grep -o 'CAMERA_ROLLUP=[0-9]*' | cut -d= -f2)
if [ -z "$rollup_count" ]; then
  echo "FEHLER: Phase-A-Output ohne CAMERA_ROLLUP-Marker — Script-Formatbruch?"
  exit 1
fi
rollup_issue=$(printf '%s\n' "$out_a" | grep -o 'ROLLUP_ISSUE=[0-9]*' | cut -d= -f2 || true)
close_count=$(printf '%s\n' "$out_a" | grep -o 'WOULD_CLOSE=[0-9]*' | cut -d= -f2 || true)
if [ -z "$close_count" ]; then
  echo "FEHLER: Phase-A-Output ohne WOULD_CLOSE-Marker — Script-Formatbruch?"
  exit 1
fi

# ── Release-Alter je erfasster Gruppe (read-only, §5.19/§5.20) ────────────
# lastSeen sagt nur, DASS ein Report feuert. Der versionCode des Latest-Events
# gegen den neuesten Code im Satz sagt, ob er auf einem veralteten Build feuert —
# genau der Fall, der bei VIVID-57 (§5.20) nur ueber einen manuellen Dispatch
# auffiel. Gelesen wird derselbe Endpunkt wie --print-event-tags (Fixture-faehig,
# kein GitHub-Zugriff); nicht lesbar ⇒ `unknown`, nie ein Blocker.
if [ -s "$tmp/recorded_refs.txt" ] && [ -n "$token" ]; then
  age_sids=$(cut -d' ' -f2 "$tmp/recorded_refs.txt" | tr -d '\r' | paste -sd, -)
  if [ -n "$age_sids" ]; then
    bash "$0" --print-event-tags "$age_sids" > "$tmp/recorded_tags.txt" 2>/dev/null || true
    SHORTMAP="$tmp/recorded_refs.txt" AGEFILE="$tmp/recorded_tags.txt" \
      STALE_CODES="${SENTRY_RELEASE_AGE_STALE:-50}" python -X utf8 - 2>/dev/null <<'PYAGE' || true
import os, re

def short_map(path):
    out = {}
    try:
        for line in open(path, encoding="utf-8"):
            parts = line.split()
            if len(parts) >= 2:
                out[parts[1]] = parts[0]
    except OSError:
        return out
    return out

short_of = short_map(os.environ["SHORTMAP"])
rows = []
try:
    tag_lines = open(os.environ["AGEFILE"], encoding="utf-8").read().splitlines()
except OSError:
    tag_lines = []
for line in tag_lines:
    m = re.match(r"EVENT_TAGS (\d+): (.*)", line.strip())
    if not m:
        continue
    sid, body = m.group(1), m.group(2)
    short = short_of.get(sid, "SID-" + sid)
    if body.startswith(("SKIP", "not readable", "HTTP 200")):
        rows.append((short, "", None))
        continue
    kv = {}
    for part in body.split(", "):
        if "=" in part:
            k, v = part.split("=", 1)
            kv[k.strip()] = v.strip()
    rel = kv.get("release") or ""
    code = kv.get("app.version_code") or (rel.rsplit("+", 1)[-1] if "+" in rel else "")
    try:
        code_i = int(code)
    except (TypeError, ValueError):
        code_i = None
    rows.append((short, rel, code_i))

codes = [r[2] for r in rows if r[2] is not None]
newest = max(codes) if codes else None
try:
    stale = int(os.environ.get("STALE_CODES") or 50)
except ValueError:
    stale = 50
rows.sort(key=lambda r: (r[2] is None, -(r[2] or 0), r[0]))
for short, rel, code in rows:
    if code is None or newest is None:
        print("RELEASE_AGE: %s | %s | - | unknown" % (short, rel or "-"))
        continue
    delta = newest - code
    mark = "newest" if delta == 0 else ("stale" if delta >= stale else "behind")
    print("RELEASE_AGE: %s | %s | %d | %s" % (short, rel or "-", delta, mark))
PYAGE
  fi
fi

if [ "$count" = "0" ] && [ "$rollup_count" = "0" ] && [ "$close_count" = "0" ]; then
  echo "OK: 0 neue Sentry-Issues — alle unresolved Reports sind bereits als GitHub-Issue erfasst (Watchdog: nichts zu tun)"
  exit 0
fi

if [ "$dryrun" = "1" ]; then
  echo "OK (dry-run): $count Issue(s) würden neu als GitHub-Issue erstellt — keine Erstellung ausgeführt"
  if [ "$rollup_count" != "0" ]; then
    echo "OK (dry-run): $rollup_count Kamera-Gruppe(n) würden im Sammel-Issue erfasst — nichts angelegt/kommentiert"
  fi
  if [ "$close_count" != "0" ]; then
    echo "OK (dry-run): $close_count GitHub-Issue(s) würden wegen resolved/ignored Sentry-Gruppen geschlossen — keine Änderung ausgeführt"
  fi
  exit 0
fi

# ── Auto-Close: offene GitHub-Issues mit erledigter Sentry-Gruppe schließen ──
# Payload-Vertrag: state=closed + state_reason=completed. Nur offene Issues aus
# dem Bestand oben werden angefasst; bereits geschlossene und PRs nie.
close_payload="$tmp/gh_close_payload.json"
printf '{"state":"closed","state_reason":"completed"}\n' > "$close_payload"
closed=0
if [ "$close_count" != "0" ] && [ -s "$tmp/close_list.tsv" ]; then
  while IFS=$'\t' read -r cnum cmarkers creason ckind; do
    [ -n "$cnum" ] || continue
    if [ -n "$FIXTURE" ]; then
      cstatus=$(cat "$FIXTURE/gh_closestatus" 2>/dev/null || echo 200)
      cp "$close_payload" "$tmp/gh_close_$cnum.json" 2>/dev/null || true
    else
      cstatus=$(curl -sS -o "$tmp/gh_close_$cnum.json" -w '%{http_code}' \
        -X PATCH -H "Authorization: Bearer ${GITHUB_ISSUES_TOKEN:-}" \
        -H "Accept: application/vnd.github+json" -H "Content-Type: application/json" \
        -d @"$close_payload" \
        "$GH_API/repos/$GH_REPO/issues/$cnum" 2>/dev/null) || cstatus=000
      [ -n "$cstatus" ] || cstatus=000
    fi
    case "$cstatus" in
      200)
        echo "CLOSED: #$cnum | sentry=$cmarkers | status=$creason | $ckind"
        closed=$((closed + 1)) ;;
      404|410)
        echo "CLOSE_SKIP: #$cnum (HTTP $cstatus) — Issue nicht mehr vorhanden" ;;
      401|403)
        skip_gh_status "$cstatus" ;;
      *)
        echo "CLOSE_SKIP: #$cnum (HTTP $cstatus) — nicht geschlossen" ;;
    esac
  done < "$tmp/close_list.tsv"
fi

# ── Phase B: GitHub-Issues erstellen (live) bzw. Status simulieren (Fixture) ──
created=0
enriched=0
degraded=0
for ((i = 1; i <= count; i++)); do
  payload="$tmp/issue_$i.json"
  sid=$(cat "$tmp/sid_$i.txt" 2>/dev/null || true)

  # ── Event-Tags (Release-Spur) nachziehen — CI-Workaround (docs/sentry-issues.md
  # §3): derselbe SENTRY_ISSUES_TOKEN wie die Issues-Liste, ein Event-Call pro
  # NEUEM Issue. Ein Token ohne Org-Mitgliedschaft/Event-Leserecht fällt weich
  # aus (Fallback-Zeile im Body, kein Blocker — Watchdog-Verdicts bleiben
  # OK/SKIP). Offline deterministisch: in Fixture-Modus nur bei
  # event_<sid>.json (200) bzw. eventstatus_<sid> (simulierter Code).
  evstatus=""
  if [ -n "$FIXTURE" ]; then
    if [ -f "$FIXTURE/event_${sid}.json" ]; then
      evstatus=200
      cp "$FIXTURE/event_${sid}.json" "$tmp/event_$i.json"
    elif [ -f "$FIXTURE/eventstatus_${sid}" ]; then
      evstatus=$(tr -d '[:space:]' < "$FIXTURE/eventstatus_${sid}")
    fi
  elif [ -n "$sid" ]; then
          evstatus=$(curl -sS -o "$tmp/event_$i.json" -w '%{http_code}' \
      -H "Authorization: Bearer $events_token" \
      "$API/issues/$sid/events/latest/" 2>/dev/null || true)
    [ -n "$evstatus" ] || evstatus=000
  fi
  if [ -n "$evstatus" ]; then
    if EVSTATUS="$evstatus" EVENTFILE="$tmp/event_$i.json" \
       PAYLOADFILE="$payload" python -X utf8 - 2>/dev/null <<'PYEVENT'
import json, os, sys

# Release-Spur aus dem Latest-Event: dieselbe Allowlist wie die Issue-Tags
# (os/device/dist/environment/release) plus die Versions-Tags, die das SDK
# seit 27.09.2026 (ea16fadc) setzt — app.version_code trägt den versionCode
# der Crash-Sitzung, release/dist die versionName-Spur. Beide Event-Formen
# werden gelesen: [[k, v], …] (Event-API) und [{key, value}, …] (Issue-API);
# das release-Objekt füllt release/dist, falls die Tags fehlen.
ALLOWED = ["app.version_code", "app.version", "release", "dist", "os", "device", "environment"]

def tag_pairs(t):
    out = {}
    if isinstance(t, dict):
        out = {str(k): str(v) for k, v in t.items()}
    elif isinstance(t, list):
        for e in t:
            if isinstance(e, dict) and "key" in e:
                out[str(e.get("key"))] = str(e.get("value") or "")
            elif isinstance(e, (list, tuple)) and len(e) == 2:
                out[str(e[0])] = str(e[1])
    return out

status = os.environ["EVSTATUS"]
http = status  # unverfälscht: `status` wird unten für die Tag-Auswertung verfeinert
line = None
ev = None
if status == "200":
    try:
        ev = json.load(open(os.environ["EVENTFILE"], encoding="utf-8"))
    except Exception:
        ev = None
    if isinstance(ev, dict):
        tags = tag_pairs(ev.get("tags"))
        rel = ev.get("release")
        if isinstance(rel, dict):
            tags.setdefault("release", str(rel.get("version") or ""))
            tags.setdefault("dist", str(rel.get("dist") or ""))
        vals = []
        for k in ALLOWED:
            v = (tags.get(k) or "").strip()
            if v and v.lower() != "unknown":
                vals.append("%s=%s" % (k, v))
        if vals:
            line = "- **Release-Spur (Latest-Event):** %s" % (", ".join(vals[:8])[:300])
        else:
            line = "- **Release-Spur (Latest-Event):** HTTP 200 ohne belegte Tags"
            status = "200-ohne-tags"
    else:
        line = "- **Release-Spur (Latest-Event):** nicht lesbar (HTTP 200, ungültiges JSON)"
        status = "200-ungueltig"
else:
    line = ("- **Release-Spur (Latest-Event):** nicht lesbar (HTTP %s) — "
            "Versions-Spur manuell ziehen (docs/sentry-issues.md §5.1)" % status)

# Stack-Spur für den Body: dieselbe Kette wie --print-event-stack, gekürzt auf
# Culprit + drei neueste Frames (Sentry liefert ältester zuerst). Ohne diese
# Zeile bleibt der Body beim Top-Frame der Issue-Metadaten — für die
# Attribution (§5.1) zu wenig, siehe #445.
def stack_frames(stacktrace):
    out = []
    for f in (stacktrace or {}).get("frames") or []:
        if not isinstance(f, dict):
            continue
        loc = f.get("filename") or f.get("module") or "?"
        fn = f.get("function") or "?"
        ln = f.get("lineno")
        mark = " [in_app]" if f.get("in_app") else ""
        out.append("%s:%s in %s%s" % (loc, "?" if ln is None else ln, fn, mark))
    return out


def headline_stack(event):
    values = []
    for entry in event.get("entries") or []:
        if not isinstance(entry, dict):
            continue
        if entry.get("type") == "exception":
            for v in (entry.get("data") or {}).get("values") or []:
                if isinstance(v, dict):
                    values.append(v)
        elif entry.get("type") == "threads":
            threads = [t for t in (entry.get("data") or {}).get("values") or []
                       if isinstance(t, dict)]
            picked = ([t for t in threads if t.get("crashed")]
                      or [t for t in threads if t.get("current")] or threads[:1])
            for t in picked:
                values.append({"type": "Thread",
                               "value": t.get("name") or t.get("id") or "?",
                               "stacktrace": t.get("stacktrace")})
    for v in values:
        frames = stack_frames(v.get("stacktrace"))
        if frames:
            return v, frames
    return (values[0] if values else {}), []


stack_line = None
if http == "200" and isinstance(ev, dict):
    head, frames = headline_stack(ev)
    if frames:
        culprit = str(ev.get("culprit") or "").strip() or str(head.get("function") or "")
        if not culprit:
            culprit = "%s: %s" % (head.get("type") or "Throwable", head.get("value") or "")
        stack_line = ("- **Stack (Latest-Event):** culprit `%s` — %s" % (
            culprit.strip()[:160], " ← ".join(list(reversed(frames))[:3])))[:700]
    else:
        stack_line = ("- **Stack (Latest-Event):** HTTP 200 ohne Exception-/Thread-Frames "
                      "(Zuordnung nur über den Permalink)")
elif http == "200":
    stack_line = "- **Stack (Latest-Event):** nicht lesbar (HTTP 200, ungültiges JSON)"
else:
    stack_line = ("- **Stack (Latest-Event):** nicht lesbar (HTTP %s) — Stack per CI-Input "
                  "`event_stack` ziehen (docs/sentry-issues.md §4)" % http)

with open(os.environ["PAYLOADFILE"], encoding="utf-8") as fh:
    payload = json.load(fh)
lines = str(payload.get("body") or "").split("\n")
inserts = [x for x in (line, stack_line) if x]
for idx, existing in enumerate(lines):
    if existing.startswith("- **Zuletzt:**"):
        lines[idx + 1:idx + 1] = inserts
        break
else:
    lines.extend(inserts)
payload["body"] = "\n".join(lines)
with open(os.environ["PAYLOADFILE"], "w", encoding="utf-8") as fh:
    json.dump(payload, fh, ensure_ascii=False)
sys.exit(0 if status == "200" else 3)
PYEVENT
    then
      enriched=$((enriched + 1))
    else
      degraded=$((degraded + 1))
    fi
  fi

  if [ -n "$FIXTURE" ]; then
    ghstatus=$(cat "$FIXTURE/ghstatus" 2>/dev/null || echo 201)
  else
    ghstatus=$(curl -sS -o "$tmp/gh_create_$i.json" -w '%{http_code}' \
      -X POST -H "Authorization: Bearer ${GITHUB_ISSUES_TOKEN:-}" \
      -H "Accept: application/vnd.github+json" -H "Content-Type: application/json" \
      -d @"$payload" "$GH_API/repos/$GH_REPO/issues" 2>/dev/null || echo 000)
  fi
  case "$ghstatus" in
    200|201)
      num=$(grep -o '"number": *[0-9]*' "$tmp/gh_create_$i.json" 2>/dev/null | head -1 | grep -o '[0-9]*' || true)
      echo "ISSUE: #${num:-?} erstellt — $(python -X utf8 -c "import json,sys;print(json.load(open(sys.argv[1],encoding='utf-8'))['title'])" "$payload")"
      created=$((created + 1)) ;;
    401|403) skip_gh_status "$ghstatus" ;;
    422)
      echo "FEHLER: GitHub lehnt Issue-Payload ab (HTTP 422) — Payload/Repo-Konvention prüfen (Label 'sentry', Titel-Länge)"
      echo "Verfügbare Secrets/Endpoints sind NICHT betroffen — Details in $tmp/gh_create_$i.json"
      exit 1 ;;
    *) skip_gh_status "$ghstatus" ;;
  esac
done

# ── Kamera-Klasse: Sammel-Issue anlegen bzw. neue Varianten kommentieren ──
if [ "$rollup_count" != "0" ]; then
  if [ -n "$rollup_issue" ]; then
    rp="$tmp/rollup_comment.json"
    rurl="$GH_API/repos/$GH_REPO/issues/$rollup_issue/comments"
    rfix="gh_commentstatus"
    rkind="ergänzt"
  else
    rp="$tmp/rollup_body.json"
    rurl="$GH_API/repos/$GH_REPO/issues"
    rfix="ghstatus"
    rkind="angelegt"
  fi
  if [ -n "$FIXTURE" ]; then
    rstatus=$(cat "$FIXTURE/$rfix" 2>/dev/null || echo 201)
    : > "$tmp/gh_rollup.json"
  else
    rstatus=$(curl -sS -o "$tmp/gh_rollup.json" -w '%{http_code}' \
      -X POST -H "Authorization: Bearer ${GITHUB_ISSUES_TOKEN:-}" \
      -H "Accept: application/vnd.github+json" -H "Content-Type: application/json" \
      -d @"$rp" "$rurl" 2>/dev/null || echo 000)
  fi
  case "$rstatus" in
    200|201)
      rnum=$(grep -o '"number": *[0-9]*' "$tmp/gh_rollup.json" 2>/dev/null | head -1 | grep -o '[0-9]*' || true)
      [ -n "$rnum" ] || rnum="${rollup_issue:-?}"
      echo "ROLLUP: $rollup_count neue Kamera-Gruppe(n) → Sammel-Issue #$rnum $rkind"
      ;;
    401|403) skip_gh_status "$rstatus" ;;
    422)
      echo "FEHLER: GitHub lehnt Rollup-Payload ab (HTTP 422) — Sammel-Issue-Vertrag prüfen"
      exit 1 ;;
    *) skip_gh_status "$rstatus" ;;
  esac
fi

echo "Event-Tags: $enriched Issue(s) mit Release-Spur angereichert, $degraded ohne Lesbarkeit (Fallback-Zeile im Body)."
if [ "$closed" != "0" ]; then
  echo "Auto-Close: $closed GitHub-Issue(s) geschlossen (Sentry-Gruppe resolved/ignored)."
fi
echo "OK: $created Issue(s) neu als GitHub-Issue erstellt (Watchdog) — Sentry-Triage labelt automatisch nach (severity/crash)."
exit 0

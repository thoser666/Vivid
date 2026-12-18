#!/usr/bin/env bash
# Release-Gesundheitsgate (Vivid): prüft nach jedem Release die Crash-freie
# Rate, offene Crash-Gruppen und ANR-Trends gegen eine Baseline und warnt bei
# Verschlechterung. Bewusst KEIN Release-Blocker: WARN endet mit exit 0; nur
# FEHLER (unverständliche API-Antwort) endet mit exit 1. Der Workflow
# (automation-release-health.yml) läuft getrennt von der Release-Pipeline und
# legt im Pilotmodus (Default) keine GitHub-Issues an.
#
# Prüffenster (gemessen ab `published_at` des GitHub-Releases):
#   - nightly: nur 24h
#   - alpha/beta/rc/stable: 24h und 72h
# Fällig ist ein Fenster im 6h-Raster (Cron alle 6h) innerhalb von
# [Fenster, Fenster + RELEASE_HEALTH_CRON_SLACK_H) — kein Warten im Job.
#
# Metriken (nur Standard-Builds: Sentry-Release com.vivid@<version>+<code>,
# environment production; FOSS/Debug haben keine Sentry-Daten):
#   - Crash-freie Rate (Session): < 99.0 % oder Abfall >= 0.5 pp vs. Baseline
#   - ANR-Rate (Session-API anr_rate()): > 1.0 % oder Anstieg >= 0.5 pp
#   - Neue fatale unresolved Crash-Gruppe (firstRelease == Release, level fatal)
#   - Neue nicht-fatale unresolved Fehlergruppe (firstRelease == Release, level != fatal)
#   - Aktive unresolved Crash-Gruppen > Baseline + 2
#   - Mindestens 100 Sessions, sonst SKIP (keine Aussage)
# Baseline: Median der letzten 3 vergleichbaren Releases desselben Kanals
# (vor dem Ziel-Release, mit genug Sessions); Fallback: 7 Tage vor Publish.
# Kein Kanal-Mix (nightly vs. beta/stable).
#
# Verdicts: OK / WARN / SKIP (neutral: Token/Netz/zu wenige Sessions/nicht
# fällig) / FEHLER (API-Format geändert, exit 1).
#
# Release-Zuordnung: output-metadata.json-Asset des GitHub-Releases
# (versionName/versionCode); Fallback: Tag/Title-Ableitung mit derselben
# versionCode-Formel wie fastlane/release_safety.rb. Der rollierende
# nightly-Tag wird nicht als Sentry-Release verwendet.
#
# Token-Quellen (nie SENTRY_AUTH_TOKEN — der kann nur Mappings hochladen):
#   1. SENTRY_STATS_TOKEN (bevorzugter, bestehender Lese-Token)
#   2. SENTRY_RELEASE_HEALTH_TOKEN (dedizierter Fallback)
#   3. sentry.properties: stats.token
# --print-token-source meldet nur die QUELLE, nie den Token.
#
# Fixture-Modus (offline, kein Netz): SENTRY_RELEASE_HEALTH_FIXTURE=<dir> mit
#   releases.json, project.json, issues.json, sessions_<sentryrelease>_<window>.json,
#   sessions_fallback_<window>.json (optional), metadata_<tag>.json (optional),
#   Statusmarker: sessions_status (HTTP-Code, Default 200) und sessions_anr_400
#   (simuliert 400 bei anr_rate()).
# --results <file> schreibt die Ergebnisliste als JSON für den Workflow.
#
# Ablauf: Bash holt die Rohdaten (curl bzw. Fixture) und ruft Python nur in
# drei Phasen auf — Plan (Projekt/fällige Ziele/Baseline-Kandidaten),
# Metadaten (versionName/versionCode je Tag) und Auswertung (Scores/Ergebnisse).
# Alle Python-Aufrufe laufen mit `python -X utf8` (Windows-cp1252-Falle).
set -euo pipefail
cd "$(dirname "$0")/.."

ORG="${SENTRY_ORG:-privat-jb}"
PROJECT_SLUG="${SENTRY_PROJECT:-vivid}"
GH_REPO="${GITHUB_REPOSITORY:-thoser666/Vivid}"
DOCS_HINT="docs/sentry-stats.md"
FIXTURE="${SENTRY_RELEASE_HEALTH_FIXTURE:-}"
PROPS="${SENTRY_PROPERTIES_FILE:-sentry.properties}"
API="https://sentry.io/api/0"
GH_API="https://api.github.com"
NOW="${SENTRY_RELEASE_HEALTH_NOW:-$(date -u +%Y-%m-%dT%H:%M:%SZ)}"

CRASH_FREE_MIN="${RELEASE_HEALTH_CRASH_FREE_MIN:-99.0}"
CRASH_FREE_DROP_PP="${RELEASE_HEALTH_CRASH_FREE_DROP_PP:-0.5}"
ANR_MAX="${RELEASE_HEALTH_ANR_MAX:-1.0}"
ANR_RISE_PP="${RELEASE_HEALTH_ANR_RISE_PP:-0.5}"
GROUPS_DELTA_MAX="${RELEASE_HEALTH_GROUPS_DELTA_MAX:-2}"
MIN_SESSIONS="${RELEASE_HEALTH_MIN_SESSIONS:-100}"
CRON_SLACK_H="${RELEASE_HEALTH_CRON_SLACK_H:-6}"
PILOT="${RELEASE_HEALTH_PILOT:-false}"

release_arg=""
window_arg="auto"
results_arg=""
print_src=0
while [ $# -gt 0 ]; do
  case "$1" in
    --release) release_arg="${2:-}"; shift 2 ;;
    --window) window_arg="${2:-auto}"; shift 2 ;;
    --results) results_arg="${2:-}"; shift 2 ;;
    --pilot) PILOT="true"; shift ;;
    --print-token-source) print_src=1; shift ;;
    *)
      echo "FEHLER: unbekanntes Argument: $1 (Aufruf: scripts/check_release_health.sh [--release TAG] [--window auto|24h|72h] [--results FILE] [--pilot] [--print-token-source])"
      exit 1 ;;
  esac
done
case "$window_arg" in
  auto|24h|72h) : ;;
  *) echo "FEHLER: --window muss auto, 24h oder 72h sein (ist: $window_arg)"; exit 1 ;;
esac

# ── Token-Quelle (nie SENTRY_AUTH_TOKEN) ─────────────────────────────────
token=""
source="none"
if [ -n "${SENTRY_STATS_TOKEN:-}" ]; then
  token="$SENTRY_STATS_TOKEN"
  source="env:stats"
elif [ -n "${SENTRY_RELEASE_HEALTH_TOKEN:-}" ]; then
  token="$SENTRY_RELEASE_HEALTH_TOKEN"
  source="env:release-health"
elif [ -z "$FIXTURE" ] && [ -f "$PROPS" ]; then
  token=$( (grep -E '^stats\.token=' "$PROPS" 2>/dev/null || true) \
    | tail -1 | cut -d= -f2- | tr -d '\r' | sed 's/^"\(.*\)"$/\1/')
  if [ -n "$token" ]; then source="stats.token"; fi
fi
if [ "$print_src" = "1" ]; then
  echo "TOKEN_SOURCE=$source"
  exit 0
fi

if [ -n "$FIXTURE" ] && [ ! -d "$FIXTURE" ]; then
  echo "SKIP: Fixture-Verzeichnis fehlt: $FIXTURE"
  exit 0
fi

skip_status() {
  case "$1" in
    000) echo "SKIP: Sentry/GitHub nicht erreichbar (Netzwerk)"; exit 0 ;;
    401) echo "SKIP: Token ungültig/abgelaufen — neu erstellen ($DOCS_HINT)"; exit 0 ;;
    403) echo "SKIP: Token ohne Lesescopes — project:read + org:read nötig ($DOCS_HINT)"; exit 0 ;;
    404) echo "SKIP: Projekt/Release nicht gefunden ($DOCS_HINT)"; exit 0 ;;
    *)   echo "SKIP: unerwarteter HTTP-Status $1"; exit 0 ;;
  esac
}

if [ -z "$FIXTURE" ] && [ -z "$token" ]; then
  echo "SKIP: kein Sentry-Lese-Token — SENTRY_STATS_TOKEN oder SENTRY_RELEASE_HEALTH_TOKEN setzen (Doku: $DOCS_HINT)"
  exit 0
fi

gh_token="${GITHUB_TOKEN:-${GH_TOKEN:-}}"
if [ -z "$FIXTURE" ] && [ -z "$gh_token" ]; then
  echo "SKIP: kein GitHub-Token (GITHUB_TOKEN) für die Release-Liste ($DOCS_HINT)"
  exit 0
fi

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

native_path() { # POSIX-Pfad für Python-Dateiinhalte (Windows-tauglich)
  if command -v cygpath >/dev/null 2>&1; then
    cygpath -m "$1"
  else
    printf '%s' "$1"
  fi
}
TMP_NATIVE="$(native_path "$tmp")"
results_out_native=""
if [ -n "$results_arg" ]; then
  results_out_native="$(native_path "$results_arg")"
fi

# ── Rohdaten: Projekt + GitHub-Releases ───────────────────────────────────
if [ -n "$FIXTURE" ]; then
  PROJECT_FILE="$FIXTURE/project.json"
  if [ -f "$FIXTURE/releases.json" ]; then
    cp "$FIXTURE/releases.json" "$tmp/releases.json"
  else
    printf '[]' > "$tmp/releases.json"
  fi
else
  st=$(curl -sS -o "$tmp/project.json" -w '%{http_code}' \
    -H "Authorization: Bearer $token" "$API/projects/$ORG/$PROJECT_SLUG/" 2>/dev/null || echo 000)
  case "$st" in 200) : ;; *) skip_status "$st" ;; esac
  PROJECT_FILE="$tmp/project.json"
  st=$(curl -sS -o "$tmp/releases.json" -w '%{http_code}' \
    -H "Authorization: Bearer $gh_token" -H "Accept: application/vnd.github+json" \
    "$GH_API/repos/$GH_REPO/releases?per_page=50" 2>/dev/null || echo 000)
  case "$st" in 200) : ;; *) skip_status "$st" ;; esac
fi

# ── Python-Phase 1: Plan (Projekt-ID, fällige Ziele, Baseline-Kandidaten) ──
PROJECT_FILE="$PROJECT_FILE" RELEASES_FILE="$tmp/releases.json" PLAN_OUT="$tmp/plan.txt" \
  TAG_ARG="$release_arg" WINDOW_ARG="$window_arg" NOW="$NOW" SLACK="$CRON_SLACK_H" \
  python -X utf8 - <<'PY'
import datetime, json, os

def parse_ts(ts):
    return datetime.datetime.strptime(ts[:19], "%Y-%m-%dT%H:%M:%S").replace(
        tzinfo=datetime.timezone.utc)

def channel_of(r):
    tag = str(r.get("tag_name") or "")
    name = str(r.get("name") or "")
    if tag.startswith("nightly-") or tag == "nightly" or "nightly" in name.lower():
        return "nightly"
    v = tag[1:] if tag.startswith("v") else tag
    low = (v + " " + name).lower()
    if "alpha" in low:
        return "alpha"
    if "beta" in low:
        return "beta"
    if "-rc" in low or ".rc" in low:
        return "rc"
    return "stable"

lines = []
project_file = os.environ["PROJECT_FILE"]
try:
    proj = json.load(open(project_file, encoding="utf-8"))
    project_id = str(proj.get("id", "")) if isinstance(proj, dict) else ""
except Exception:
    project_id = ""
if not project_id:
    lines = ["FEHLER|Projekt-Antwort ohne numerische id — Sentry-API-Feldformat geändert?"]
else:
    try:
        data = json.load(open(os.environ["RELEASES_FILE"], encoding="utf-8"))
        if not isinstance(data, list):
            raise ValueError("keine Liste")
    except json.JSONDecodeError as e:
        data = None
        lines = ["FEHLER|Release-Liste ist kein gültiges JSON (%s)" % e]
    except Exception:
        data = None
        lines = ["FEHLER|Release-Liste ist keine Liste — API-Feldformat geändert?"]

if not lines:
    now = parse_ts(os.environ["NOW"])
    slack = float(os.environ["SLACK"])
    tag_arg = os.environ["TAG_ARG"].strip()
    win_arg = os.environ["WINDOW_ARG"].strip()

    releases = []
    for r in data:
        if not isinstance(r, dict) or r.get("draft"):
            continue
        pub = str(r.get("published_at") or "")
        if not pub:
            continue
        try:
            p = parse_ts(pub)
        except Exception:
            continue
        age = (now - p).total_seconds() / 3600.0
        releases.append((r, pub, p, age))

    def asset_url(tag):
        for r in data:
            if not isinstance(r, dict) or r.get("tag_name") != tag:
                continue
            for a in r.get("assets") or []:
                if isinstance(a, dict) and a.get("name") == "output-metadata.json":
                    return str(a.get("url") or "-") or "-"
        return "-"

    def append_target(idx, r, pub, p, age, ch, win):
        win_h = 72 if win == "72h" else 24
        start = p.strftime("%Y-%m-%dT%H:%M:%SZ")
        end = (p + datetime.timedelta(hours=win_h)).strftime("%Y-%m-%dT%H:%M:%SZ")
        fbstart = (p - datetime.timedelta(hours=168)).strftime("%Y-%m-%dT%H:%M:%SZ")
        tag = str(r.get("tag_name") or "")
        lines.append("TARGET|%s|%s|%s|%.1f|%s|%s|%s|%s|%s" % (
            idx, tag, pub, age, ch, win, start, end, fbstart))
        tags.add(tag)
        cands = []
        for b in data:
            if not isinstance(b, dict) or b.get("draft") or not b.get("published_at"):
                continue
            btag = str(b.get("tag_name") or "")
            if btag == tag or channel_of(b) != ch:
                continue
            try:
                bp = parse_ts(str(b["published_at"]))
            except Exception:
                continue
            if bp < p:
                cands.append((bp, btag, str(b["published_at"])))
        cands.sort(reverse=True)
        for bp, btag, bpub in cands[:6]:
            bstart = bp.strftime("%Y-%m-%dT%H:%M:%SZ")
            bend = (bp + datetime.timedelta(hours=win_h)).strftime("%Y-%m-%dT%H:%M:%SZ")
            lines.append("BASE|%s|%s|%s|%s|%s" % (idx, btag, bpub, bstart, bend))
            tags.add(btag)

    tags = set()
    if tag_arg:
        match = [x for x in releases if str(x[0].get("tag_name") or "") == tag_arg]
        if not match:
            lines.append("FEHLER|Release %s nicht in der GitHub-Release-Liste gefunden" % tag_arg)
        else:
            r, pub, p, age = match[0]
            ch = channel_of(r)
            if win_arg == "auto":
                if age >= 72 and ch != "nightly":
                    win = "72h"
                elif age >= 24:
                    win = "24h"
                else:
                    lines.append("NOT_DUE|%s|%.1f" % (tag_arg, age))
                    win = ""
            else:
                win = win_arg
            if win:
                lines.append("PROJECT_ID|%s" % project_id)
                append_target(1, r, pub, p, age, ch, win)
    else:
        idx = 0
        for r, pub, p, age in releases:
            ch = channel_of(r)
            win = ""
            if 24.0 <= age < 24.0 + slack:
                win = "24h"
            elif ch != "nightly" and 72.0 <= age < 72.0 + slack:
                win = "72h"
            if win:
                idx += 1
                append_target(idx, r, pub, p, age, ch, win)
        if idx == 0:
            lines.append("NONE")
        else:
            lines.insert(0, "PROJECT_ID|%s" % project_id)
    if any(l.startswith(("TARGET|", "PROJECT_ID|")) for l in lines):
        for tag in sorted(tags):
            lines.append("META|%s|%s" % (tag, asset_url(tag)))

open(os.environ["PLAN_OUT"], "w", encoding="utf-8").write("\n".join(lines) + "\n")
PY

if grep -q '^FEHLER|' "$tmp/plan.txt"; then
  grep '^FEHLER|' "$tmp/plan.txt" | cut -d'|' -f2- | sed 's/^/FEHLER: /'
  exit 1
fi
if grep -q '^NOT_DUE|' "$tmp/plan.txt"; then
  line=$(grep '^NOT_DUE|' "$tmp/plan.txt")
  tag=$(printf '%s' "$line" | cut -d'|' -f2)
  age=$(printf '%s' "$line" | cut -d'|' -f3)
  echo "SKIP: Release $tag noch nicht fällig (Alter ${age}h < 24h)"
  exit 0
fi
if grep -q '^NONE$' "$tmp/plan.txt"; then
  echo "OK: 0 fällige Release-Prüfungen (kein Release im 24h/72h-Fenster)"
  if [ "$PILOT" = "true" ]; then
    echo "PILOT: aktiv — read-only, keine GitHub-Issues werden angelegt/geschlossen"
  fi
  exit 0
fi

# ── Unresolved Issues laden (einmalig, paginiert) ─────────────────────────
if [ -n "$FIXTURE" ]; then
  if [ -f "$FIXTURE/issues.json" ]; then
    cp "$FIXTURE/issues.json" "$tmp/issues.json"
  else
    printf '[]' > "$tmp/issues.json"
  fi
else
  cursor=""
  for page in $(seq 1 10); do
    url="$API/projects/$ORG/$PROJECT_SLUG/issues/?query=is:unresolved&limit=100"
    if [ -n "$cursor" ]; then url="$url&cursor=$cursor"; fi
    st=$(curl -sS -D "$tmp/issues_hdr.$page" -o "$tmp/issues_page.$page.json" \
      -w '%{http_code}' -H "Authorization: Bearer $token" "$url" 2>/dev/null || echo 000)
    case "$st" in 200) : ;; *) skip_status "$st" ;; esac
    cursor=""
    while IFS= read -r hline; do
      hline=${hline%$'\r'}
      case "$hline" in
        [Ll][Ii][Nn][Kk]:*)
          case "$hline" in
            *'rel="next"'*)
              cursor=$(printf '%s' "$hline" | sed -E 's/.*<([^>]*cursor=[^>]*)>[[:space:]]*;[[:space:]]*rel="next".*/\1/') ;;
          esac
          break ;;
      esac
    done < "$tmp/issues_hdr.$page"
    case "$cursor" in http*) : ;; *) cursor="" ;; esac
    [ -z "$cursor" ] && break
  done
fi

# ── Metadaten-Assets laden (eine Datei je Tag) ─────────────────────────────
while IFS='|' read -r kind f1 f2 _ _ _ _ _ _ _; do
  if [ "$kind" != "META" ]; then continue; fi
  tag="$f1"
  url="$f2"
  safe=$(printf '%s' "$tag" | tr -c 'A-Za-z0-9._-' '_')
  out="$tmp/meta_$safe.json"
  if [ -n "$FIXTURE" ]; then
    if [ -f "$FIXTURE/metadata_$tag.json" ]; then
      cp "$FIXTURE/metadata_$tag.json" "$out"
    fi
  elif [ -n "$url" ] && [ "$url" != "-" ]; then
    curl -sS -L -o "$out" -H "Authorization: Bearer $gh_token" \
      -H "Accept: application/octet-stream" "$url" 2>/dev/null || rm -f "$out"
  fi
done < "$tmp/plan.txt"

# ── Python-Phase 2: versionName/versionCode je Tag ─────────────────────────
PLAN_FILE="$TMP_NATIVE/plan.txt" META_DIR="$TMP_NATIVE" \
  RELEASES_FILE="$TMP_NATIVE/releases.json" META_MAP_OUT="$TMP_NATIVE/meta_map.txt" \
  python -X utf8 - <<'PY'
import json, os, re

plan_file = os.environ["PLAN_FILE"]
meta_dir = os.environ["META_DIR"]
tags = []
for line in open(plan_file, encoding="utf-8"):
    parts = line.rstrip("\n").split("|")
    if parts[0] in ("TARGET", "BASE") and len(parts) > 2:
        tag = parts[2]
        if tag and tag not in tags:
            tags.append(tag)

releases = []
try:
    data = json.load(open(os.environ["RELEASES_FILE"], encoding="utf-8"))
    if isinstance(data, list):
        releases = data
except Exception:
    pass

def derive_code(name):
    m = re.match(r"^(\d+)\.(\d+)(?:\.(\d+))?(?:[-.]?(alpha|beta|rc))?",
                 name.strip().removeprefix("v"))
    if not m:
        return ""
    major, minor = int(m.group(1)), int(m.group(2))
    patch = int(m.group(3) or 0)
    stage = {"alpha": 1, "beta": 2, "rc": 3}.get(m.group(4), 4)
    return str(major * 1000000 + minor * 1000 + patch * 10 + stage)

out = []
for tag in tags:
    safe = re.sub(r"[^A-Za-z0-9._-]", "_", tag)
    meta_file = os.path.join(meta_dir, "meta_%s.json" % safe)
    version_name = ""
    version_code = ""
    source = ""
    if os.path.exists(meta_file):
        try:
            d = json.load(open(meta_file, encoding="utf-8"))
            el = (d.get("elements") or [{}])[0]
            vn = str(el.get("versionName") or "")
            vc = el.get("versionCode")
            if vn and vc is not None:
                version_name, version_code, source = vn, str(int(vc)), "metadata"
        except Exception:
            pass
    if not source:
        title = ""
        for r in releases:
            if isinstance(r, dict) and r.get("tag_name") == tag:
                title = str(r.get("name") or "")
                break
        if tag.startswith("v"):
            vn = tag[1:]
            vc = derive_code(vn)
            if vc:
                version_name, version_code, source = vn, vc, "derived"
        elif tag.startswith("nightly-"):
            m = re.search(r"Vivid nightly \(([^)]+)\)", title)
            if m:
                vn = m.group(1).strip()
                m2 = re.search(r"-nightly\.(\d+)$", vn)
                if m2:
                    version_name, version_code, source = vn, m2.group(1), "derived"
    if source:
        out.append("%s|%s|%s|%s" % (tag, version_name, version_code, source))

open(os.environ["META_MAP_OUT"], "w", encoding="utf-8").write("\n".join(out) + ("\n" if out else ""))
PY

declare -A META_MAP=()
while IFS='|' read -r mtag mver mcode msource; do
  if [ -n "$mtag" ]; then
    META_MAP["$mtag"]="$mver|$mcode|$msource"
  fi
done < "$tmp/meta_map.txt"
meta_lookup() { printf '%s' "${META_MAP[$1]:-}"; }

# ── Sessions-Abfrage ──────────────────────────────────────────────────────
fetch_sessions() { # $1=outdatei $2=sentry-release|"" $3=start $4=end $5=window $6=with_anr
  local out="$1" rel="$2" start="$3" end="$4" win="$5" with_anr="$6" st src
  if [ -n "$FIXTURE" ]; then
    st=$(cat "$FIXTURE/sessions_status" 2>/dev/null || echo 200)
    if [ "$st" = "200" ] && [ "$with_anr" = "1" ] && [ -f "$FIXTURE/sessions_anr_400" ]; then
      st=400
    fi
    if [ "$st" = "200" ]; then
      if [ -n "$rel" ]; then
        src="$FIXTURE/sessions_${rel}_${win}.json"
      else
        src="$FIXTURE/sessions_fallback_${win}.json"
      fi
      if [ -f "$src" ]; then cp "$src" "$out"; else st=404; fi
    fi
    echo "$st"
    return 0
  fi
  local args=(--get "$API/organizations/$ORG/sessions/"
    -H "Authorization: Bearer $token"
    --data-urlencode "environment=production"
    --data-urlencode "project=$PROJECT_ID"
    --data-urlencode "start=$start"
    --data-urlencode "end=$end"
    --data-urlencode "interval=1d"
    --data-urlencode "includeSeries=0"
    --data-urlencode "includeTotals=1"
    --data-urlencode "field=crash_free_rate(session)"
    --data-urlencode "field=sum(session)")
  if [ "$with_anr" = "1" ]; then
    args+=(--data-urlencode "field=anr_rate()")
  fi
  if [ -n "$rel" ]; then
    args+=(--data-urlencode "query=release:$rel")
  fi
  st=$(curl -sS -o "$out" -w '%{http_code}' "${args[@]}" 2>/dev/null || echo 000)
  echo "$st"
}

PROJECT_ID=$(grep '^PROJECT_ID|' "$tmp/plan.txt" | cut -d'|' -f2)
mapfile -t TARGET_LINES < <(grep '^TARGET|' "$tmp/plan.txt")
: > "$tmp/fetch_plan.txt"

for line in "${TARGET_LINES[@]}"; do
  IFS='|' read -r _ idx tag published age_h channel window start end fbstart <<<"$line"
  meta=$(meta_lookup "$tag")
  if [ -z "$meta" ]; then
    printf 'MISSING|%s\n' "$idx" >> "$tmp/fetch_plan.txt"
    continue
  fi
  version_name=${meta%%|*}
  rest=${meta#*|}
  version_code=${rest%%|*}
  meta_source=${rest#*|}
  sentry_release="com.vivid@${version_name}+${version_code}"
  printf 'RELEASE|%s|%s|%s\n' "$idx" "$sentry_release" "$meta_source" >> "$tmp/fetch_plan.txt"

  anr_supported=1
  st=$(fetch_sessions "$tmp/target_${idx}.json" "$sentry_release" "$start" "$end" "$window" 1)
  if [ "$st" = "400" ]; then
    anr_supported=0
    st=$(fetch_sessions "$tmp/target_${idx}.json" "$sentry_release" "$start" "$end" "$window" 0)
  fi
  case "$st" in
    200) : ;;
    400) echo "FEHLER: Sessions-Abfrage abgelehnt (HTTP 400) — Sentry-API-Feldformat geändert?"; exit 1 ;;
    *) skip_status "$st" ;;
  esac
  printf 'TARGET|%s|%s|%s\n' "$idx" "$(native_path "$tmp/target_${idx}.json")" "$anr_supported" >> "$tmp/fetch_plan.txt"

  bseq=0
  while IFS='|' read -r _ bidx btag _ bstart bend; do
    [ "$bidx" = "$idx" ] || continue
    bmeta=$(meta_lookup "$btag")
    [ -z "$bmeta" ] && continue
    bver=${bmeta%%|*}
    brest=${bmeta#*|}
    bcode=${brest%%|*}
    brel="com.vivid@${bver}+${bcode}"
    bout="$tmp/baseline_${idx}_${bseq}.json"
    bst=$(fetch_sessions "$bout" "$brel" "$bstart" "$bend" "$window" "$anr_supported")
    if [ "$bst" = "400" ] && [ "$anr_supported" = "1" ]; then
      bst=$(fetch_sessions "$bout" "$brel" "$bstart" "$bend" "$window" 0)
    fi
    if [ "$bst" = "200" ]; then
      printf 'BASE|%s|%s|%s|%s|%s\n' "$idx" "$bseq" "$btag" "$brel" "$(native_path "$bout")" >> "$tmp/fetch_plan.txt"
      bseq=$((bseq + 1))
    fi
  done < <(grep "^BASE|${idx}|" "$tmp/plan.txt")

  fbst=$(fetch_sessions "$tmp/fallback_${idx}.json" "" "$fbstart" "$published" "$window" "$anr_supported")
  if [ "$fbst" = "400" ] && [ "$anr_supported" = "1" ]; then
    fbst=$(fetch_sessions "$tmp/fallback_${idx}.json" "" "$fbstart" "$published" "$window" 0)
  fi
  if [ "$fbst" = "200" ]; then
    printf 'FALLBACK|%s|%s\n' "$idx" "$(native_path "$tmp/fallback_${idx}.json")" >> "$tmp/fetch_plan.txt"
  fi
done

# ── Python-Phase 3: Auswertung, Ergebnis-JSONs und Gesamt-Verdict ──────────
PLAN_FILE="$TMP_NATIVE/plan.txt" FETCH_PLAN="$TMP_NATIVE/fetch_plan.txt" \
  TMP_DIR="$TMP_NATIVE" RESULTS_OUT="$results_out_native" \
  PILOT="$PILOT" \
  TH_CRASH_MIN="$CRASH_FREE_MIN" TH_CRASH_DROP="$CRASH_FREE_DROP_PP" \
  TH_ANR_MAX="$ANR_MAX" TH_ANR_RISE="$ANR_RISE_PP" \
  TH_GROUPS_DELTA="$GROUPS_DELTA_MAX" TH_MIN_SESSIONS="$MIN_SESSIONS" \
  python -X utf8 - <<'PY'
import datetime, glob, json, os, statistics, sys

tmp_dir = os.environ["TMP_DIR"]
TH_CRASH_MIN = float(os.environ["TH_CRASH_MIN"])
TH_CRASH_DROP = float(os.environ["TH_CRASH_DROP"])
TH_ANR_MAX = float(os.environ["TH_ANR_MAX"])
TH_ANR_RISE = float(os.environ["TH_ANR_RISE"])
TH_GROUPS_DELTA = float(os.environ["TH_GROUPS_DELTA"])
TH_MIN_SESSIONS = int(float(os.environ["TH_MIN_SESSIONS"]))

targets = {}
for line in open(os.environ["PLAN_FILE"], encoding="utf-8"):
    p = line.rstrip("\n").split("|")
    if p[0] == "TARGET":
        targets[p[1]] = {
            "tag": p[2], "published": p[3], "age": p[4], "channel": p[5],
            "window": p[6],
        }

fetches = {idx: {"missing": False, "release": "", "meta_source": "",
                 "target": "", "anr": "1", "baselines": [], "fallback": ""}
           for idx in targets}
for line in open(os.environ["FETCH_PLAN"], encoding="utf-8"):
    p = line.rstrip("\n").split("|")
    if len(p) < 2 or p[1] not in fetches:
        continue
    f = fetches[p[1]]
    if p[0] == "MISSING":
        f["missing"] = True
    elif p[0] == "RELEASE":
        f["release"], f["meta_source"] = p[2], p[3]
    elif p[0] == "TARGET":
        f["target"], f["anr"] = p[2], p[3]
    elif p[0] == "BASE":
        f["baselines"].append((p[3], p[4], p[5]))
    elif p[0] == "FALLBACK":
        f["fallback"] = p[2]

issues_file = os.path.join(tmp_dir, "issues.json")
issues = None
if os.path.exists(issues_file):
    try:
        issues = json.load(open(issues_file, encoding="utf-8"))
        if not isinstance(issues, list):
            raise ValueError("non-list payload")
    except Exception as e:
        print("FEHLER: Issues-Antwort ist unlesbar (%s) — Sentry-API-Feldformat geändert?" % e)
        sys.exit(1)
else:
    issues = []
    for path in sorted(glob.glob(os.path.join(tmp_dir, "issues_page.*.json"))):
        try:
            d = json.load(open(path, encoding="utf-8"))
            if isinstance(d, list):
                issues.extend(d)
        except Exception:
            continue

def parse_sessions(path, release):
    d = json.load(open(path, encoding="utf-8"))
    if not isinstance(d, dict) or not isinstance(d.get("groups"), list):
        raise ValueError("missing groups")
    groups = d["groups"]
    if not groups:
        return {"sessions": 0, "crash": None, "anr": None}
    g = groups[0]
    for cand in groups:
        by = cand.get("by") if isinstance(cand, dict) else None
        if isinstance(by, dict) and by.get("release") == release:
            g = cand
            break
    totals = g.get("totals") if isinstance(g, dict) else None
    if not isinstance(totals, dict):
        raise ValueError("missing totals")
    def val(key):
        raw = totals.get(key)
        if raw is None:
            return None
        try:
            return float(raw)
        except (TypeError, ValueError):
            return None
    crash = val("crash_free_rate(session)")
    sess = val("sum(session)")
    anr = val("anr_rate()")
    return {"sessions": int(sess or 0), "crash": crash, "anr": anr}

def rel_ver(x):
    if isinstance(x, dict):
        return str(x.get("version") or "")
    if isinstance(x, str):
        return x
    return ""

def active_counts(rel):
    active = new = fatal = nonfatal = 0
    for it in issues:
        if not isinstance(it, dict):
            continue
        if str(it.get("status") or "") in ("resolved", "ignored"):
            continue
        first = rel_ver(it.get("firstRelease"))
        last = rel_ver(it.get("lastRelease"))
        if first == rel or last == rel:
            active += 1
        if first == rel:
            new += 1
            if str(it.get("level") or "").lower() == "fatal":
                fatal += 1
            else:
                nonfatal += 1
    return active, new, fatal, nonfatal

def is_usable(parsed):
    return parsed["sessions"] >= TH_MIN_SESSIONS and parsed["crash"] is not None

def pct(x):
    return None if x is None else round(x * 100.0, 4)

def fmt(x, unit="%"):
    return "n/a" if x is None else ("%.2f%s" % (x, unit))

results = []
for current_idx in sorted(targets, key=int):
    t = targets[current_idx]
    f = fetches[current_idx]
    tag = t["tag"]
    if f["missing"]:
        res = {
            "tag": tag, "sentry_release": "", "channel": t["channel"],
            "window": t["window"], "age_hours": float(t["age"]),
            "published_at": t["published"],
            "verdict": "SKIP", "reasons": ["release_metadata_unmapped"],
            "metrics": {}, "thresholds": {}, "notes": ["release_metadata_unmapped"],
        }
        results.append(res)
        print("SKIP: Release %s: Sentry-Release nicht ableitbar (kein output-metadata.json, Tag/Title unlesbar)" % tag)
        print("VERDICT: %s = SKIP (release_metadata_unmapped)" % tag)
        continue

    sentry_release = f["release"]
    try:
        target = parse_sessions(f["target"], sentry_release)
    except Exception as e:
        print("FEHLER: Session-Antwort für %s ist unlesbar (%s) — Sentry-API-Feldformat geändert?" % (tag, e))
        sys.exit(1)

    baselines = []
    for btag, brel, bpath in f["baselines"]:
        try:
            parsed = parse_sessions(bpath, brel)
        except Exception:
            continue
        if is_usable(parsed):
            baselines.append((btag, brel, parsed))
    baselines = baselines[:3]

    notes = []
    if f["meta_source"] == "derived":
        notes.append("metadata_derived")
    if f["anr"] != "1":
        notes.append("anr_unavailable_http400")

    base_crash = None
    base_anr = None
    base_groups = None
    if baselines:
        base_crash = statistics.median([b[2]["crash"] for b in baselines])
        anr_vals = [b[2]["anr"] for b in baselines if b[2]["anr"] is not None]
        if anr_vals:
            base_anr = statistics.median(anr_vals)
        base_groups = statistics.median([active_counts(b[1])[0] for b in baselines])
    elif f["fallback"] and os.path.exists(f["fallback"]):
        try:
            fp = parse_sessions(f["fallback"], "")
            if fp["crash"] is not None:
                base_crash = fp["crash"]
                if fp["anr"] is not None:
                    base_anr = fp["anr"]
                notes.append("fallback_7d_baseline")
        except Exception:
            pass
        if base_crash is not None:
            pub = datetime.datetime.strptime(t["published"][:19], "%Y-%m-%dT%H:%M:%S")
            since = pub - datetime.timedelta(days=7)
            cnt = 0
            for it in issues:
                if not isinstance(it, dict):
                    continue
                if str(it.get("status") or "") in ("resolved", "ignored"):
                    continue
                ls = str(it.get("lastSeen") or "")
                try:
                    lsd = datetime.datetime.strptime(ls[:19], "%Y-%m-%dT%H:%M:%S")
                except Exception:
                    continue
                if since <= lsd <= pub:
                    cnt += 1
            base_groups = cnt

    active, new, new_fatal, new_nonfatal = active_counts(sentry_release)
    cf = pct(target["crash"])
    anr = pct(target["anr"])
    base_cf_pct = pct(base_crash)
    base_anr_pct = pct(base_anr)

    verdict = "OK"
    reasons = []
    if target["sessions"] < TH_MIN_SESSIONS:
        verdict = "SKIP"
        reasons = ["too_few_sessions"]
    elif cf is None:
        verdict = "SKIP"
        reasons = ["crash_free_rate_missing"]
    else:
        if cf < TH_CRASH_MIN:
            reasons.append("crash_free_below_min")
        if base_cf_pct is not None and (base_cf_pct - cf) >= TH_CRASH_DROP - 1e-9:
            reasons.append("crash_free_drop")
        if anr is None:
            if "anr_unavailable_http400" not in notes:
                notes.append("anr_rate_missing")
        else:
            if anr > TH_ANR_MAX:
                reasons.append("anr_above_max")
            if base_anr_pct is not None and (anr - base_anr_pct) >= TH_ANR_RISE - 1e-9:
                reasons.append("anr_rise")
        if new_fatal > 0:
            reasons.append("new_fatal_group")
        if new_nonfatal > 0:
            reasons.append("new_nonfatal_group")
        if base_groups is not None and active > base_groups + TH_GROUPS_DELTA:
            reasons.append("active_groups_above_baseline")
        if reasons:
            verdict = "WARN"

    metrics = {
        "sessions": target["sessions"],
        "crash_free_pct": cf,
        "baseline_crash_free_pct": base_cf_pct,
        "anr_pct": anr,
        "baseline_anr_pct": base_anr_pct,
        "active_groups": active,
        "baseline_groups": base_groups,
        "new_groups": new,
        "new_fatal_groups": new_fatal,
        "new_nonfatal_groups": new_nonfatal,
        "baseline_releases": [b[0] for b in baselines],
    }
    thresholds = {
        "crash_free_min_pct": TH_CRASH_MIN,
        "crash_free_drop_pp": TH_CRASH_DROP,
        "anr_max_pct": TH_ANR_MAX,
        "anr_rise_pp": TH_ANR_RISE,
        "groups_delta_max": TH_GROUPS_DELTA,
        "min_sessions": TH_MIN_SESSIONS,
    }
    res = {
        "tag": tag,
        "sentry_release": sentry_release,
        "channel": t["channel"],
        "window": t["window"],
        "age_hours": float(t["age"]),
        "published_at": t["published"],
        "verdict": verdict,
        "reasons": reasons,
        "metrics": metrics,
        "thresholds": thresholds,
        "notes": notes,
    }
    results.append(res)

    print("INFO: Release %s | channel=%s | sentry=%s | Alter=%sh | Fenster=%s | Basis=%s" % (
        tag, t["channel"], sentry_release, t["age"], t["window"],
        ",".join(b[0] for b in baselines) if baselines else ("7d-fallback" if base_crash is not None else "keine")))
    print("CHECK: sessions=%d | crash_free=%s | baseline_crash_free=%s | anr=%s | baseline_anr=%s | groups=%d | baseline_groups=%s | new_groups=%d | new_fatal=%d | new_nonfatal=%d" % (
        target["sessions"], fmt(cf), fmt(base_cf_pct), fmt(anr), fmt(base_anr_pct),
        active, "n/a" if base_groups is None else ("%.1f" % base_groups), new, new_fatal, new_nonfatal))
    if notes:
        print("NOTE: %s" % ", ".join(notes))
    print("VERDICT: %s = %s%s" % (
        tag, verdict, (" (" + ",".join(reasons) + ")") if reasons else ""))

results_out = os.environ.get("RESULTS_OUT") or ""
if results_out:
    json.dump(results, open(results_out, "w", encoding="utf-8"), ensure_ascii=False)

counts = {"OK": 0, "WARN": 0, "SKIP": 0}
warn_tags = []
for r in results:
    v = r.get("verdict") if r.get("verdict") in counts else "SKIP"
    counts[v] += 1
    if v == "WARN":
        warn_tags.append(str(r.get("tag") or "?"))

if os.environ.get("PILOT") == "true":
    print("PILOT: aktiv — read-only, keine GitHub-Issues werden angelegt/geschlossen")
if counts["WARN"] > 0:
    print("WARN: %d Release(s) mit Gesundheitswarnung (%s)" % (counts["WARN"], ",".join(warn_tags)))
    sys.exit(0)
if counts["OK"] == 0 and counts["SKIP"] > 0:
    print("SKIP: %d Release-Prüfung(en) ohne belastbare Daten (Details oben)" % counts["SKIP"])
    sys.exit(0)
print("OK: %d Release-Prüfung(en) im Gesundheitscheck OK, %d SKIP" % (counts["OK"], counts["SKIP"]))
sys.exit(0)
PY

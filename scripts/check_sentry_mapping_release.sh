#!/usr/bin/env bash
# Sentry-Mapping-Nachweis am veröffentlichten Release (Vivid):
# Prüft nach jedem Release, ob die Sentry-Debug-Kennung aus dem
# veröffentlichten Standard-APK in Sentry als ProGuard-Debug-Datei vorhanden
# ist. Fängt damit einen fehlgeschlagenen oder übersprungenen
# ProGuard-Mapping-Upload auf, bevor Crash-Berichte obfuskiert bleiben.
#
# Ablauf:
#   1. APK aus dem GitHub-Release laden (Asset app-standard-release.apk) bzw.
#      Fixture/lokale Datei (--apk) verwenden.
#   2. assets/sentry-debug-meta.properties lesen und alle
#      io.sentry.ProguardUuids (kommagetrennt möglich) extrahieren.
#   3. Pro UUID die Sentry-Debug-Dateien abfragen:
#      GET /api/0/projects/<org>/<project>/files/dsyms/?debug_id=<uuid>
#      und eine Datei mit passender UUID/debugId und symbolType=proguard
#      verlangen. Der Release-Datensatz selbst trägt keine Datei; das
#      Gradle-Plugin verknüpft die Debug-Datei über diese UUID.
#
# Trigger im Workflow automation-sentry-mapping.yml:
#   - release: published (manuelle/UI-Releases)
#   - stündlicher Cron (findet Releases, die per GITHUB_TOKEN erstellt wurden)
#   - workflow_dispatch mit --release TAG
# Ohne --release prüft das Skript alle nicht-Draft-Releases aus den letzten
# SINCE_HOURS (Default 24), die ein app-standard-release.apk-Asset haben.
#
# Verdicts:
#   OK     — alle APK-UUIDs sind in Sentry als ProGuard-Debug-Datei vorhanden
#   FAIL   — UUID im APK fehlt/ungültig oder in Sentry nicht als ProGuard-Datei
#            vorhanden (exit 1; Workflow öffnet genau ein Issue pro Release)
#   SKIP   — Token/Netz/Release nicht gefunden (exit 0; Workflow führt
#            Konfigurations-SKIPs als Konfigurations-Issue)
#   FEHLER — API-Format/Bedienfehler (exit 1)
#
# Token-Quellen (nie SENTRY_AUTH_TOKEN — der Upload-Token bleibt getrennt):
#   1. SENTRY_MAPPING_CHECK_TOKEN (optionaler dedizierter Lese-Token)
#   2. SENTRY_STATS_TOKEN (bestehender Lese-Token, project:read)
#   3. SENTRY_RELEASE_HEALTH_TOKEN (Fallback)
#   4. sentry.properties: stats.token (nur lokal)
# --print-token-source nennt nur die QUELLE, nie den Token.
#
# Fixture-Modus (offline, kein Netz): SENTRY_MAPPING_FIXTURE=<dir> mit
#   releases.json (GitHub-API-Liste oder Einzelobjekt),
#   apks/<tag>.apk,
#   debug_files.json (Liste der Debug-Dateien),
#   optional debug_files_status (HTTP-Code, Default 200).
# Zeitpunkt deterministisch über SENTRY_MAPPING_NOW.
# --results <file> schreibt die Ergebnisliste als JSON für den Workflow.
#
# Alle Python-Aufrufe laufen mit `python -X utf8` (Windows-cp1252-Falle).
set -euo pipefail
cd "$(dirname "$0")/.."

ORG="${SENTRY_ORG:-privat-jb}"
PROJECT_SLUG="${SENTRY_PROJECT:-vivid}"
GH_REPO="${GITHUB_REPOSITORY:-thoser666/Vivid}"
FIXTURE="${SENTRY_MAPPING_FIXTURE:-}"
PROPS="${SENTRY_PROPERTIES_FILE:-sentry.properties}"
API="https://sentry.io/api/0"
GH_API="https://api.github.com"
NOW="${SENTRY_MAPPING_NOW:-$(date -u +%Y-%m-%dT%H:%M:%SZ)}"
SINCE_HOURS="${SENTRY_MAPPING_SINCE_HOURS:-24}"
APK_ASSET="app-standard-release.apk"
DOCS_HINT="docs/sentry-stats.md"

release_arg=""
results_arg=""
apk_arg=""
print_src=0
while [ $# -gt 0 ]; do
  case "$1" in
    --release) release_arg="${2:-}"; shift 2 ;;
    --since-hours) SINCE_HOURS="${2:-}"; shift 2 ;;
    --results) results_arg="${2:-}"; shift 2 ;;
    --apk) apk_arg="${2:-}"; shift 2 ;;
    --print-token-source) print_src=1; shift ;;
    *)
      echo "FEHLER: unbekanntes Argument: $1 (Aufruf: scripts/check_sentry_mapping_release.sh [--release TAG] [--since-hours N] [--results FILE] [--apk FILE] [--print-token-source])"
      exit 1 ;;
  esac
done
if ! [[ "$SINCE_HOURS" =~ ^[0-9]+$ ]] || [ "$SINCE_HOURS" -lt 1 ]; then
  echo "FEHLER: --since-hours muss eine positive Zahl sein (ist: $SINCE_HOURS)"
  exit 1
fi
if [ -n "$apk_arg" ] && [ -z "$release_arg" ]; then
  echo "FEHLER: --apk braucht --release TAG (zur Zuordnung im Ergebnis)"
  exit 1
fi

# ── Token-Quelle (nie SENTRY_AUTH_TOKEN) ──────────────────────────────────
token=""
source="none"
if [ -n "${SENTRY_MAPPING_CHECK_TOKEN:-}" ]; then
  token="$SENTRY_MAPPING_CHECK_TOKEN"
  source="env:mapping-check"
elif [ -n "${SENTRY_STATS_TOKEN:-}" ]; then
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

if [ -n "$results_arg" ]; then
  printf '[]\n' > "$results_arg"
fi

if [ -n "$FIXTURE" ] && [ ! -d "$FIXTURE" ]; then
  echo "SKIP: Fixture-Verzeichnis fehlt: $FIXTURE"
  exit 0
fi
if [ -z "$FIXTURE" ] && [ -z "$token" ]; then
  echo "SKIP: kein Sentry-Lese-Token — SENTRY_MAPPING_CHECK_TOKEN oder SENTRY_STATS_TOKEN setzen (Doku: $DOCS_HINT)"
  exit 0
fi

gh_token="${GITHUB_TOKEN:-${GH_TOKEN:-}}"
if [ -z "$FIXTURE" ] && [ -z "$apk_arg" ] && [ -z "$gh_token" ]; then
  echo "SKIP: kein GitHub-Token (GITHUB_TOKEN) für Release-Liste/APK-Download ($DOCS_HINT)"
  exit 0
fi

tmp=$(mktemp -d)
native_path() { # POSIX-Pfad für Python-Dateizugriffe (Windows-tauglich)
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
results_jsonl_native="$TMP_NATIVE/results.jsonl"

finalize_results() {
  [ -n "$results_arg" ] || return 0
  RESULTS_JSONL="$results_jsonl_native" RESULTS_OUT="$results_out_native" \
    python -X utf8 - <<'PY'
import json, os
rows = []
try:
    with open(os.environ["RESULTS_JSONL"], encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if line:
                rows.append(json.loads(line))
except FileNotFoundError:
    pass
with open(os.environ["RESULTS_OUT"], "w", encoding="utf-8", newline="\n") as fh:
    json.dump(rows, fh, ensure_ascii=False, indent=2)
    fh.write("\n")
PY
}
trap 'finalize_results || true; rm -rf "$tmp"' EXIT

append_result() { # $1 tag $2 published $3 apk_uuid $4 verdict $5 reason $6 missing $7 found_lines
  [ -n "$results_arg" ] || return 0
  RESULTS_JSONL="$results_jsonl_native" \
  R_TAG="$1" R_PUBLISHED="$2" R_APK_UUID="$3" R_VERDICT="$4" \
  R_REASON="$5" R_MISSING="$6" R_FOUND="$7" APK_ASSET_CONST="$APK_ASSET" \
    python -X utf8 - <<'PY'
import json, os
files = []
for line in os.environ.get("R_FOUND", "").splitlines():
    parts = line.split("|")
    if len(parts) >= 4:
        size = int(parts[2]) if parts[2].isdigit() else None
        files.append({
            "uuid": parts[0],
            "id": parts[1],
            "size": size,
            "dateCreated": parts[3],
            "symbolType": "proguard",
        })
obj = {
    "tag": os.environ["R_TAG"],
    "published_at": os.environ.get("R_PUBLISHED") or None,
    "apk_asset": os.environ.get("APK_ASSET_CONST", "app-standard-release.apk"),
    "apk_uuid": os.environ.get("R_APK_UUID") or None,
    "verdict": os.environ["R_VERDICT"],
    "reason": os.environ["R_REASON"],
    "missing_uuids": [x for x in os.environ.get("R_MISSING", "").split(",") if x],
    "sentry_files": files,
}
with open(os.environ["RESULTS_JSONL"], "a", encoding="utf-8", newline="\n") as fh:
    fh.write(json.dumps(obj, ensure_ascii=False) + "\n")
PY
}

# ── GitHub-Releases laden ─────────────────────────────────────────────────
if [ -n "$apk_arg" ]; then
  printf '[]' > "$tmp/releases.json"
elif [ -n "$FIXTURE" ]; then
  if [ ! -f "$FIXTURE/releases.json" ]; then
    echo "FEHLER: Fixture-Datei fehlt: $FIXTURE/releases.json ($DOCS_HINT)"
    exit 1
  fi
  cp "$FIXTURE/releases.json" "$tmp/releases.json"
else
  if [ -n "$release_arg" ]; then
    gh_url="$GH_API/repos/$GH_REPO/releases/tags/$release_arg"
  else
    gh_url="$GH_API/repos/$GH_REPO/releases?per_page=30"
  fi
  st=$(curl -sS -L -o "$tmp/releases.json" -w '%{http_code}' \
    -H "Authorization: Bearer $gh_token" \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    "$gh_url" 2>/dev/null) || st=000
  [ -n "$st" ] || st=000
  case "$st" in
    200) : ;;
    000) echo "SKIP: GitHub nicht erreichbar (Netzwerk)"; exit 0 ;;
    401) echo "SKIP: GitHub-Token ungültig/abgelaufen"; exit 0 ;;
    403) echo "SKIP: GitHub-Token ohne Rechte"; exit 0 ;;
    404) echo "SKIP: Release nicht gefunden ($DOCS_HINT)"; exit 0 ;;
    *) echo "FEHLER: unerwarteter GitHub-Status $st beim Laden der Releases"; exit 1 ;;
  esac
fi

# ── Phase 1: Plan (Ziel-Releases aus --release oder Zeitfenster) ──────────
RELEASES_FILE="$tmp/releases.json" PLAN_OUT="$tmp/plan.txt" \
  TAG_ARG="$release_arg" APK_ARG="$apk_arg" NOW="$NOW" \
  SINCE_HOURS="$SINCE_HOURS" ASSET_NAME="$APK_ASSET" \
  python -X utf8 - <<'PY'
import datetime, json, os

def parse_ts(ts):
    return datetime.datetime.strptime(ts[:19], "%Y-%m-%dT%H:%M:%S").replace(
        tzinfo=datetime.timezone.utc)

tag_arg = os.environ["TAG_ARG"].strip()
apk_arg = os.environ["APK_ARG"].strip()
asset_name = os.environ["ASSET_NAME"]
lines = []

if apk_arg:
    if not tag_arg:
        lines = ["FEHLER\t--apk braucht --release TAG"]
    else:
        lines = ["TARGET\t%s\tLOCAL\t" % tag_arg]
else:
    try:
        with open(os.environ["RELEASES_FILE"], encoding="utf-8") as fh:
            raw = json.load(fh)
        if isinstance(raw, dict):
            data = [raw]
        elif isinstance(raw, list):
            data = raw
        else:
            raise ValueError("keine Liste oder kein Objekt")
    except json.JSONDecodeError as e:
        data = None
        lines = ["FEHLER\tRelease-Antwort ist kein gültiges JSON (%s)" % e]
    except Exception:
        data = None
        lines = ["FEHLER\tRelease-Antwort ist keine Liste — API-Feldformat geändert?"]

    if not lines:
        def apk_url_of(r):
            for a in r.get("assets") or []:
                if isinstance(a, dict) and a.get("name") == asset_name:
                    return str(a.get("browser_download_url") or a.get("url") or "")
            return ""

        if tag_arg:
            matches = [r for r in data if isinstance(r, dict) and r.get("tag_name") == tag_arg]
            if not matches:
                lines = ["SKIP\tRelease %s nicht gefunden (%s)" % (tag_arg, "GitHub-API")]
            elif matches[0].get("draft"):
                lines = ["SKIP\tRelease %s ist ein Draft" % tag_arg]
            else:
                r = matches[0]
                url = apk_url_of(r)
                if not url:
                    lines = ["SKIP\tRelease %s hat kein %s-Asset" % (tag_arg, asset_name)]
                else:
                    lines = ["TARGET\t%s\t%s\t%s" % (
                        tag_arg, url, str(r.get("published_at") or ""))]
        else:
            now = parse_ts(os.environ["NOW"])
            since = float(os.environ["SINCE_HOURS"])
            targets = []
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
                if age > since:
                    continue
                tag = str(r.get("tag_name") or "")
                url = apk_url_of(r)
                if not tag or not url:
                    continue
                targets.append((p, tag, url, pub))
            targets.sort(reverse=True)
            for _, tag, url, pub in targets:
                lines.append("TARGET\t%s\t%s\t%s" % (tag, url, pub))
            if not targets:
                lines = ["OK\tkeine veröffentlichten Releases mit %s in den letzten %sh" % (
                    asset_name, os.environ["SINCE_HOURS"])]

with open(os.environ["PLAN_OUT"], "w", encoding="utf-8", newline="\n") as fh:
    fh.write("\n".join(lines) + "\n")
PY

idx=0
overall_fail=0
while IFS=$'\t' read -r kind a b c; do
  [ -n "${kind:-}" ] || continue
  case "$kind" in
    SKIP) echo "SKIP: $a"; exit 0 ;;
    OK) echo "OK: $a"; exit 0 ;;
    FEHLER) echo "FEHLER: $a"; exit 1 ;;
    TARGET) : ;;
    *) echo "FEHLER: unerwarteter Plandatensatz: $kind"; exit 1 ;;
  esac
  idx=$((idx + 1))
  tag="$a"
  apk_url="$b"
  published_at="$c"

  # ── APK aus dem veröffentlichten Release besorgen ──────────────────────
  apk_file="$tmp/apk_$idx.bin"
  if [ -n "$apk_arg" ]; then
    if [ ! -f "$apk_arg" ]; then
      echo "FEHLER: --apk Datei nicht gefunden: $apk_arg"
      exit 1
    fi
    apk_file="$apk_arg"
  elif [ -n "$FIXTURE" ]; then
    if [ ! -f "$FIXTURE/apks/$tag.apk" ]; then
      echo "FEHLER: Fixture-APK fehlt: $FIXTURE/apks/$tag.apk"
      exit 1
    fi
    apk_file="$FIXTURE/apks/$tag.apk"
  else
    st=$(curl -sS -L --retry 2 -o "$apk_file" -w '%{http_code}' "$apk_url" 2>/dev/null) || st=000
    [ -n "$st" ] || st=000
    case "$st" in
      200) : ;;
      000) echo "SKIP: GitHub nicht erreichbar (Netzwerk)"; exit 0 ;;
      401) echo "SKIP: GitHub-Token ungültig/abgelaufen"; exit 0 ;;
      403) echo "SKIP: GitHub-Token ohne Rechte"; exit 0 ;;
      404) echo "SKIP: Release oder APK-Asset nicht gefunden"; exit 0 ;;
      *) echo "FEHLER: unerwarteter GitHub-Status $st beim APK-Download"; exit 1 ;;
    esac
  fi
  apk_native="$(native_path "$apk_file")"

  # ── Phase 2: Debug-Kennung aus dem APK lesen ───────────────────────────
  extract_out=$(APK_FILE="$apk_native" python -X utf8 - <<'PY'
import os, re, zipfile
path = os.environ["APK_FILE"]
try:
    with zipfile.ZipFile(path) as z:
        try:
            raw = z.read("assets/sentry-debug-meta.properties")
        except KeyError:
            print("NO_META")
            raise SystemExit(0)
except zipfile.BadZipFile:
    print("BAD_ZIP")
    raise SystemExit(0)
except OSError:
    print("READ_ERROR")
    raise SystemExit(0)

value = ""
for line in raw.decode("utf-8", "replace").splitlines():
    if line.startswith("io.sentry.ProguardUuids="):
        value = line.split("=", 1)[1].strip()
        break
if not value:
    print("NO_UUID")
    raise SystemExit(0)
items = [x.strip().lower() for x in value.split(",") if x.strip()]
uuid_re = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
if not items or any(not uuid_re.match(x) for x in items):
    print("INVALID_UUID")
    raise SystemExit(0)
print("UUID|" + ",".join(items))
PY
)

  case "$extract_out" in
    UUID\|*)
      uuids_csv="${extract_out#UUID|}"
      IFS=',' read -ra UUIDS <<< "$uuids_csv"
      ;;
    *)
      reason="apk_invalid_zip"
      msg="APK ist kein lesbares ZIP-Archiv"
      case "$extract_out" in
        NO_META) reason="apk_without_debug_meta"; msg="assets/sentry-debug-meta.properties fehlt im APK" ;;
        NO_UUID) reason="apk_without_proguard_uuid"; msg="io.sentry.ProguardUuids fehlt oder ist leer" ;;
        INVALID_UUID) reason="apk_invalid_proguard_uuid"; msg="io.sentry.ProguardUuids ist keine gültige UUID" ;;
        READ_ERROR) reason="apk_unreadable"; msg="APK konnte nicht gelesen werden" ;;
      esac
      append_result "$tag" "$published_at" "" "FAIL" "$reason" "" ""
      echo "CHECK: release=$tag | apk_uuid=none | sentry_files=none | missing_uuids=none"
      echo "FAIL: Mapping-Upload für $tag nicht nachweisbar — $msg ($DOCS_HINT)"
      overall_fail=1
      continue
      ;;
  esac

  # ── Phase 3: Sentry nach jeder Debug-UUID fragen ───────────────────────
  found_lines=""
  missing_csv=""
  fail_reason=""
  for uuid in "${UUIDS[@]}"; do
    body="$tmp/debug_$idx.json"
    body_native="$(native_path "$body")"
    if [ -n "$FIXTURE" ]; then
      st=200
      if [ -f "$FIXTURE/debug_files_status" ]; then
        st=$(tr -d '\r\n' < "$FIXTURE/debug_files_status")
      fi
      if [ -f "$FIXTURE/debug_files.json" ]; then
        cp "$FIXTURE/debug_files.json" "$body"
      else
        printf '[]\n' > "$body"
      fi
    else
      st=$(curl -sS -o "$body" -w '%{http_code}' --get \
        -H "Authorization: Bearer $token" \
        --data-urlencode "debug_id=$uuid" \
        "$API/projects/$ORG/$PROJECT_SLUG/files/dsyms/" 2>/dev/null) || st=000
      [ -n "$st" ] || st=000
    fi
    case "$st" in
      200) : ;;
      000) echo "SKIP: Sentry nicht erreichbar (Netzwerk)"; exit 0 ;;
      401) echo "SKIP: Token ungültig/abgelaufen — neu erstellen ($DOCS_HINT)"; exit 0 ;;
      403) echo "SKIP: Token ohne Lesescopes — project:read + org:read nötig ($DOCS_HINT)"; exit 0 ;;
      404) echo "SKIP: Projekt nicht gefunden ($DOCS_HINT)"; exit 0 ;;
      *) echo "SKIP: unerwarteter HTTP-Status $st ($DOCS_HINT)"; exit 0 ;;
    esac

    parsed=$(BODY_FILE="$body_native" UUID="$uuid" python -X utf8 - <<'PY'
import json, os
uuid = os.environ["UUID"].lower()
try:
    with open(os.environ["BODY_FILE"], encoding="utf-8") as fh:
        data = json.load(fh)
except Exception as e:
    print("BAD_JSON|%s" % type(e).__name__)
    raise SystemExit(0)
if not isinstance(data, list):
    print("NOT_LIST")
    raise SystemExit(0)
found = None
other_types = []
for d in data:
    if not isinstance(d, dict):
        continue
    ids = [str(d.get("uuid") or "").lower(), str(d.get("debugId") or "").lower()]
    if uuid in ids:
        if str(d.get("symbolType") or "").lower() == "proguard":
            found = d
            break
        other_types.append(str(d.get("symbolType") or "?"))
if found:
    print("FOUND|%s|%s|%s|%s" % (
        found.get("id", ""), found.get("size", ""),
        found.get("dateCreated", ""), found.get("symbolType", "")))
elif other_types:
    print("WRONG_TYPE|%s" % ",".join(other_types))
else:
    print("MISSING")
PY
)
    p_kind="${parsed%%|*}"
    p_rest="${parsed#*|}"
    case "$p_kind" in
      FOUND)
        IFS='|' read -r s_id s_size s_date s_type <<< "$p_rest"
        found_lines+="$uuid|$s_id|$s_size|$s_date"$'\n'
        ;;
      MISSING)
        missing_csv="${missing_csv:+$missing_csv,}$uuid"
        [ -n "$fail_reason" ] || fail_reason="mapping_missing_in_sentry"
        ;;
      WRONG_TYPE)
        missing_csv="${missing_csv:+$missing_csv,}$uuid"
        [ -n "$fail_reason" ] || fail_reason="mapping_not_proguard"
        ;;
      BAD_JSON)
        echo "FEHLER: Sentry-Antwort ist kein gültiges JSON ($p_rest) ($DOCS_HINT)"
        exit 1
        ;;
      NOT_LIST)
        echo "FEHLER: Sentry-Antwort für Debug-Dateien ist keine Liste — API-Feldformat geändert? ($DOCS_HINT)"
        exit 1
        ;;
      *)
        echo "FEHLER: unerwartete Parser-Antwort: $parsed ($DOCS_HINT)"
        exit 1
        ;;
    esac
  done

  files_summary=$(printf '%s' "$found_lines" | tr '\n' ';')
  if [ -n "$fail_reason" ]; then
    append_result "$tag" "$published_at" "$uuids_csv" "FAIL" "$fail_reason" "$missing_csv" "$found_lines"
    echo "CHECK: release=$tag | apk_uuid=$uuids_csv | sentry_files=${files_summary:-none} | missing_uuids=$missing_csv"
    if [ "$fail_reason" = "mapping_not_proguard" ]; then
      echo "FAIL: Mapping-Upload für $tag falsch — UUID(s) $missing_csv in Sentry nicht als ProGuard-Debug-Datei ($DOCS_HINT)"
    else
      echo "FAIL: Mapping-Upload für $tag fehlt in Sentry — UUID(s) $missing_csv nicht als ProGuard-Debug-Datei gefunden ($DOCS_HINT)"
    fi
    overall_fail=1
  else
    append_result "$tag" "$published_at" "$uuids_csv" "OK" "mapping_confirmed" "" "$found_lines"
    echo "CHECK: release=$tag | apk_uuid=$uuids_csv | sentry_files=$files_summary | missing_uuids=none"
    echo "OK: Mapping-Upload für $tag bestätigt — UUID $uuids_csv in Sentry als ProGuard-Debug-Datei gefunden ($DOCS_HINT)"
  fi
done < "$tmp/plan.txt"

if [ "$idx" -eq 0 ]; then
  echo "FEHLER: leerer Prüfplan — kein Release verarbeitet ($DOCS_HINT)"
  exit 1
fi
exit "$overall_fail"

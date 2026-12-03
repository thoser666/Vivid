#!/usr/bin/env bash
# Guard: keine generierten .freebuff-Artefakte im getrackten Baum.
#
# Warum: /.freebuff/ ist der lokale Agent-Workspace (.gitignore) und wird
# generiert (u. a. .freebuff/vivid-status.html). Der Staging-Guard
# (scripts/check_generated_dashboard_staged.sh) sieht nur den Index des
# laufenden Push-Vorgangs — eine Datei, die in einem anderen Branch oder PR
# bereits committet ist, erkennt er nicht; sie wandert beim Merge mit
# (#473: das Dashboard war eine von vier Konfliktdateien).
#
# Geprüft wird deshalb der GESAMTE Index (git ls-files), unabhängig davon,
# wer die Datei committet hat und in welchem Branch sie liegt.
#
# Aufruf: bash scripts/check_freebuff_untracked.sh
set -euo pipefail

repo="$(git rev-parse --show-toplevel 2>/dev/null)" \
  || { echo "❌ [freebuff-guard] kein Git-Repository." >&2; exit 1; }
cd "$repo"

tracked=()
while IFS= read -r path; do
  [[ -n "$path" ]] && tracked+=("$path")
done < <(git ls-files -- .freebuff)

if (( ${#tracked[@]} > 0 )); then
  echo "❌ [freebuff-guard] generierte .freebuff-Dateien sind getrackt:" >&2
  printf '   %s\n' "${tracked[@]}" >&2
  echo "   Sie gehören untracked (.gitignore: /.freebuff/) — entfernen mit:" >&2
  echo "   git rm --cached <pfad>   (die Datei bleibt lokal erhalten)" >&2
  exit 1
fi

echo "✅ [freebuff-guard] kein generiertes .freebuff-Artefakt ist getrackt."

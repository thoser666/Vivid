#!/usr/bin/env bash
# Guard: die generierte Dashboard-Datei darf nicht im Index landen.
#
# Warum: .freebuff/vivid-status.html wird von
# scripts/generate_status_dashboard.sh erzeugt und steht in .gitignore. Das
# frühere Muster verlangte aber `git add -f` + Commit, sodass jeder Branch
# eine eigene Fassung mitschleppte; bei #473 waren Dashboard und PARITY.md
# zwei von vier Konfliktdateien. Seit der Umstellung bleibt die Datei
# untracked — dieser Guard verhindert, dass ein `git add -f` sie zurückholt.
#
# Geprüft wird nur, ob ein nicht-löschender Index-Eintrag für die Datei
# existiert. Eine gestagte Löschung (die Umstellung selbst) ist erlaubt.
#
# Aufruf: bash scripts/check_generated_dashboard_staged.sh
set -euo pipefail

DASHBOARD=".freebuff/vivid-status.html"

repo="$(git rev-parse --show-toplevel 2>/dev/null)" \
  || { echo "❌ [dashboard-guard] kein Git-Repository." >&2; exit 1; }
cd "$repo"

staged="$(git diff --cached --name-only --diff-filter=ACMRTUXB -- "$DASHBOARD")"
if [[ -n "$staged" ]]; then
  echo "❌ [dashboard-guard] $DASHBOARD ist gestaged (git add -f?)." >&2
  echo "   Die Datei ist generiert und bleibt untracked (.gitignore: /.freebuff/)." >&2
  echo "   Ein Commit holt sie in jeden Branch zurück und erzeugt Merge-Konflikte (#473)." >&2
  echo "   Zurücknehmen: git restore --staged $DASHBOARD" >&2
  exit 1
fi

echo "✅ [dashboard-guard] $DASHBOARD ist nicht gestaged (generiert, bleibt untracked)."

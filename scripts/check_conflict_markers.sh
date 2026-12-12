#!/usr/bin/env bash
# Guard: keine Git-Konfliktmarker im getrackten Index.
#
# Warum: nach einem Merge bleiben `<<<<<<<`/`>>>>>>>`-Zeilen leicht stehen. In
# Kotlin ist das ein Syntaxfehler (der Build wird rot und meldet es), in
# Markdown, YAML oder Properties ist es nur Text — der gebrochene Merge landet
# grün im Branch und fällt erst beim Lesen auf. Genau diese Klasse traf den Baum
# bei #473 (PARITY.md musste zweimal von Hand aufgelöst werden).
#
# Geprüft wird der Index (`git grep --cached`), also das, was der nächste Commit
# mitnimmt; konfliktbehaftete Pfade stehen dort ebenfalls.
#
# Geprüft werden nur eindeutige Marken:
#   <<<<<<< ours    >>>>>>> theirs    ||||||| base (diff3)
# `=======` bleibt absichtlich außen vor: als Setext-Unterstreichung
# ("=======" unter einer Überschrift) ist es in Markdown legitim, ein
# Blanket-Check würde die Doku falsch rot melden.
#
# Aufruf: bash scripts/check_conflict_markers.sh
set -euo pipefail

repo="$(git rev-parse --show-toplevel 2>/dev/null)" \
  || { echo "❌ [conflict-guard] kein Git-Repository." >&2; exit 1; }
cd "$repo"

# Die Alternativen bleiben getrennt: der Selbsttest entfernt genau eine davon
# als Mutation und beweist damit, dass jede Marke einzeln geprüft wird.
OURS='<{7}( |$)'
THEIRS='>{7}( |$)'
BASE='\|{7}( |$)'
PATTERN="^($OURS|$THEIRS|$BASE)"

# Der Selbsttest erzeugt die Marken als Fixture und ist deshalb ausgenommen.
EXCLUDE=':!scripts/test_conflict_markers.sh'

set +e
hits="$(git grep --cached -I -l -E "$PATTERN" -- . "$EXCLUDE")"
rc=$?
set -e

case "$rc" in
  0)
    echo "❌ [conflict-guard] Konfliktmarker im Index:" >&2
    printf '%s\n' "$hits" | sed 's/^/   /' >&2
    echo "   Auflösen, stagen, dann erneut prüfen." >&2
    exit 1
    ;;
  1)
    echo "✅ [conflict-guard] keine Konfliktmarker im Index."
    ;;
  *)
    # Fail-closed: ein fehlgeschlagenes `git grep` (kein Repo, kaputter Index)
    # darf nicht wie ein grüner Lauf aussehen.
    echo "❌ [conflict-guard] Prüfung nicht ausführbar (git grep Exit $rc)." >&2
    exit 1
    ;;
esac

#!/usr/bin/env bash
# Fail-closed Sandbox-Verzeichnisse für die Selbsttests.
#
# Vorfall 12.12.2026 (Pre-Push-Gate): In einer Sandbox-Probe schlug
# `mktemp -d "$TMP/sN.XXXXXX"` fehl. Die Szenario-Funktionen laufen aus
# `if "$szenario" …; then` heraus — dort ist `set -e` AUSGESCHALTET. Das leere
# Ergebnis lief deshalb weiter: `git -C "" …` und `git init` arbeiteten im
# AUFRUFENDEN Repository. Ergebnis: Testidentität (`user.name=…-guard-test`)
# und `core.bare` in `.git/config`, dazu `base`-Commits im Worktree.
#
# Deshalb laufen alle Sandbox-Pfade hier durch. Ein leerer, relativer oder im
# Repo liegender Pfad bricht ab, bevor irgendein git-Aufruf ihn benutzt.
#
# Benutzung — Zuordnung an eine Variable, KEINE Command-Substitution: in
# `$(sandbox_root)` beendet `exit` nur die Subshell, und der Aufrufer liefe mit
# leerem Wert weiter (genau der Fehler von oben).
#
#   source scripts/sandbox_lib.sh
#   sandbox_root TMP                   # mkdir -d, Pfad in $TMP
#   sandbox_new_dir d "$TMP" s1        # mkdir -d "$TMP/s1.XXXXXX", Pfad in $d
#   sandbox_require "$1" make_repo     # prüft einen übergebenen Pfad
#   sandbox_require_dir "$1" guard_rc  # wie oben, muss aber schon existieren

sandbox_repo_root() { # Repo-Wurzel relativ zur Library (scripts/..)
  cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd
}

sandbox_die() { # $1..=Meldung
  printf '❌ [sandbox] %s\n' "$*" >&2
  printf '❌ [sandbox] Abbruch — es wird kein Testlauf im aufrufenden Repository ausgeführt.\n' >&2
  exit 1
}

sandbox_require() { # $1=Pfad $2=Quelle (für die Meldung); Verzeichnis darf noch fehlen
  local p="${1:-}" src="${2:-Sandbox}" root resolved
  [[ -n "$p" ]] || sandbox_die "$src: leerer Sandbox-Pfad (mktemp fehlgeschlagen?)."
  case "$p" in
    /* | [A-Za-z]:/* | [A-Za-z]:\\*) ;;
    *) sandbox_die "$src: relativer Sandbox-Pfad '$p'." ;;
  esac
  root="$(sandbox_repo_root)"
  if [[ -d "$p" ]]; then
    resolved="$(cd "$p" && pwd)"
    case "$resolved/" in
      "$root"/*) sandbox_die "$src: Sandbox liegt im Repo ($resolved)." ;;
    esac
  else
    case "$p/" in
      "$root"/*) sandbox_die "$src: Sandbox liegt im Repo ($p)." ;;
    esac
  fi
  if [[ -e "$p" && ! -d "$p" ]]; then
    sandbox_die "$src: '$p' existiert, ist aber kein Verzeichnis."
  fi
  return 0
}

sandbox_require_dir() { # $1=Pfad $2=Quelle — Verzeichnis muss existieren
  sandbox_require "${1:-}" "${2:-Sandbox}"
  [[ -d "${1:-}" ]] || sandbox_die "${2:-Sandbox}: '${1:-}' ist kein Verzeichnis."
}

# Die Zuweisung läuft bewusst direkt hier mit `printf -v` und NICHT über eine
# Hilfsfunktion: ein `local` der Hilfsfunktion wäre für den Aufrufer unsichtbar
# (dynamischer Scope endet beim Rücksprung) und der Aufrufer liefe mit leerem
# Wert weiter — derselbe Fehlerpfad wie der Vorfall.
# Der interne Name darf nicht wie eine typische Aufrufer-Variable heißen:
# `printf -v "$target"` setzt die Variable, die im *dynamischen* Scope sichtbar
# ist — bei einem eigenen `local d` wäre das die eigene Kopie statt der des
# Aufrufers (Fehler beim ersten Anlauf: „d: unbound variable").
sandbox_root() { # $1=Zielvariable — Wurzel für einen Testlauf
  local _sbx_target="${1:?sandbox_root braucht eine Zielvariable}" _sbx_dir
  _sbx_dir="$(mktemp -d 2>/dev/null)" || _sbx_dir=""
  sandbox_require_dir "$_sbx_dir" "sandbox_root (mktemp -d)"
  printf -v "$_sbx_target" '%s' "$_sbx_dir"
}

sandbox_new_dir() { # $1=Zielvariable $2=Elternverzeichnis $3=Präfix
  local _sbx_target="${1:?sandbox_new_dir braucht eine Zielvariable}"
  local _sbx_parent="${2:-}" _sbx_pre="${3:-sbx}" _sbx_dir
  sandbox_require_dir "$_sbx_parent" "sandbox_new_dir (Elternverzeichnis)"
  _sbx_dir="$(mktemp -d "$_sbx_parent/$_sbx_pre.XXXXXX" 2>/dev/null)" || _sbx_dir=""
  sandbox_require_dir "$_sbx_dir" "sandbox_new_dir $_sbx_parent/$_sbx_pre"
  printf -v "$_sbx_target" '%s' "$_sbx_dir"
}

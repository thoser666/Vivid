#!/usr/bin/env bash
# Vertrags-Selbsttest für die Changelog-Mirror-Workflows:
#   .github/workflows/automation-changelog.yml
#   .github/workflows/release-pipeline.yml
#   .github/workflows/distribution-stable.yml
#
# Warum: der Changelog-Spiegel legte pro Release einen neuen Branch + PR an
# (`chore/changelog-<zeitstempel>`). Blieb der PR rot liegen, erzeugte der
# nächste Release einen zweiten PR für denselben generierten Block — belegt an
# #459 (22.11.2026, grün, nie gemergt) und #487 (30.11.2026, rot am
# Parity-Guard, weil die Basis den Hash-Fix nicht kannte). Beide PRs fügten
# oben im Block `nightly.753` bzw. `nightly.800` ein; `nightly.753` stand nach
# dem Merge eines späteren Laufs bereits in `develop`.
#
# Der Fix: existiert ein offener Bot-PR, wird dessen Branch auf den frischen
# `develop`-Stand neu aufgebaut und aktualisiert (der Generator ist idempotent,
# also derselbe Block plus neue Releases) — PR-Nummer, Review-Thread und
# Check-Historie bleiben. Nur ohne offenen PR entsteht ein neuer Branch + PR.
# Der Reuse-Pfad lebte seit 01.12.2026 nur in automation-changelog.yml; die
# Inline-Mirror in release-pipeline.yml und distribution-stable.yml waren
# Kopien ohne ihn. Dort entstanden die offenen Altlasten #496, #518, #524,
# #534, #542 und #550 (je ein neuer Zeitstempel-PR pro Nightly). Am 15.12.2026
# ist die Reuse-Logik in alle drei Mirrors nachgezogen und der Vertrag hier auf
# alle drei ausgeweitet.
#
# Geprüft wird für jeden Mirror:
#   1. Struktur über scripts/lib_workflow_yaml.sh (fensterfrei): Reuse-Pfad,
#      genau EIN PR-Create, unveränderte Permissions/Actor-Guard/Auto-Merge.
#   2. Verhalten: der run-Block des Commit-Steps läuft in einer echten
#      Git-Sandbox (echtes `git`, gestubbter `gh`) in drei Zuständen —
#      offener PR, kein offener PR, CHANGELOG bereits aktuell.
#   3. Mutationsproben je Mirror: Reuse-Pfad entfernt bzw. Branch-Präfix
#      verändert muss das Reuse-Szenario rot machen.
#
# Aufruf: bash scripts/test_changelog_automation_workflow.sh
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib_workflow_yaml.sh

# workflow|job|step|label
WORKFLOWS=(
  ".github/workflows/automation-changelog.yml|update|Commit to PR if changed|automation-changelog"
  ".github/workflows/release-pipeline.yml|publish-release|Update CHANGELOG.md from GitHub releases|release-pipeline"
  ".github/workflows/distribution-stable.yml|publish-stable|Update CHANGELOG.md from GitHub releases|distribution-stable"
)
AUTO_WF=.github/workflows/automation-changelog.yml
AUTO_JOB=update

PASS=0
FAIL=0
ok()  { PASS=$((PASS + 1)); }
bad() { printf '❌ FAIL: %s\n' "$1" >&2; FAIL=$((FAIL + 1)); }

for entry in "${WORKFLOWS[@]}"; do
  IFS='|' read -r wf _job _step _label <<< "$entry"
  [[ -f "$wf" ]] || { echo "❌ [changelog-wf] $wf fehlt." >&2; exit 1; }
done
command -v git >/dev/null 2>&1 || { echo "❌ [changelog-wf] git fehlt." >&2; exit 1; }

# Sandbox fail-closed: ein leeres mktemp-Ergebnis darf nie zu `git -C ""` im
# aufrufenden Repo werden (Vorfall 12.12.2026).
source scripts/sandbox_lib.sh
sandbox_root TMP
trap 'rm -rf "$TMP"' EXIT

# jq wertet im gh-Stub den --jq-Ausdruck des Steps wirklich aus (wie echtes gh).
# Ohne jq wäre der PR-Filter ungeprüft und der Guard trotzdem grün — deshalb
# harte Voraussetzung wie in scripts/test_dependabot_auto_merge.sh.
command -v jq >/dev/null 2>&1 \
  || { echo "❌ [changelog-wf] jq fehlt — der gh-Stub braucht es fuer --jq." >&2; exit 1; }

snippet_for() { # $1=wf $2=job $3=step -> run-Snippet ohne CR
  local snippet
  snippet="$(wf_step_run "$1" "$2" "$3")"
  if [[ "$snippet" == "-" || -z "$snippet" ]]; then
    return 1
  fi
  printf '%s' "${snippet//$'\r'/}"
}

# ── Fixtures + gh-Stub ───────────────────────────────────────────────────────
FIX="$TMP/fixtures"
mkdir -p "$FIX" "$TMP/bin"

NEW_TAG="nightly-20261201-0000"
BOT_BRANCH="chore/changelog-update-20261130181511"
printf '%s' 'Vivid nightly (0.5.52-nightly.801)' > "$FIX/$NEW_TAG.name"
printf '%s' '2026-12-01T00:00:00Z' > "$FIX/$NEW_TAG.publishedAt"
printf '%s' 'Nightly feature build.' > "$FIX/$NEW_TAG.body"

# Release-Liste so, wie `gh release list … --jq '…'` sie liefert (keine Drafts,
# neueste zuerst) — der Generator grept `"tagName":"…"` aus dem JSON.
cat > "$FIX/list-new.json" <<EOF
[{"tagName":"$NEW_TAG","name":"Vivid nightly (0.5.52-nightly.801)","isDraft":false,"publishedAt":"2026-12-01T00:00:00Z"}]
EOF
cat > "$FIX/list-current.json" <<'EOF'
[{"tagName":"nightly-20261130-0000","name":"Vivid nightly (0.5.52-nightly.800)","isDraft":false,"publishedAt":"2026-11-30T00:00:00Z"}]
EOF
# Ein fremder PR liegt davor: der Filter muss ihn über das Branch-Präfix
# aussortieren, sonst würde ein Dependabot-PR weitergeführt.
cat > "$FIX/pull-open.json" <<'EOF'
[{"number":490,"head":{"ref":"dependabot/github_actions/actions-7821"},"base":{"ref":"develop"}},
 {"number":487,"head":{"ref":"chore/changelog-update-20261130181511"},"base":{"ref":"develop"}}]
EOF
printf '[]\n' > "$FIX/pull-none.json"

cat > "$TMP/bin/gh" <<'STUB'
#!/usr/bin/env bash
# gh-Stub: protokolliert jeden Aufruf und beantwortet die vier Aufrufarten des
# Commit-Steps. `--jq` wird gegen die Fixture ausgewertet (wie echtes gh).
printf '%s\n' "$*" >> "$GH_LOG"
case "${1:-}" in
  api)
    case "${2:-}" in
      *pulls\?state=open*) jq -r "${4:?--jq fehlt}" "$GH_PULLS" ;;
      *pulls)              printf '{"number":%s}\n' "${GH_CREATE_NUMBER:-999}" ;;
      *)                   exit 0 ;;   # -X DELETE (Rollback) u. ä.
    esac
    ;;
  release)
    case "${2:-}" in
      list) cat "$GH_LIST" ;;
      view)
        tag="$3"; shift 3
        field=""; prev=""
        for a in "$@"; do
          [[ "$prev" == "--json" ]] && field="$a"
          prev="$a"
        done
        cat "$GH_FIXTURES/$tag.$field"
        ;;
      *) exit 0 ;;
    esac
    ;;
  *) exit 0 ;;
esac
STUB
chmod +x "$TMP/bin/gh"

# ── Git-Sandbox: Bare-Origin + Arbeitsklon mit offenem Bot-Branch ───────────
# Aufbau: develop trägt den generierten Block mit dem Release `nightly.800`;
# der Bot-Branch ist der Kopf des offenen PRs und einen Commit hinter develop.
make_sandbox() { # $1 = Verzeichnis
  sandbox_require "$1" make_sandbox
  local d="$1"
  rm -rf "$d"
  mkdir -p "$d"
  git init -q --bare "$d/origin.git"
  git init -q "$d/repo"
  git -C "$d/repo" checkout -q -b develop
  git -C "$d/repo" remote add origin "$d/origin.git"
  # Der Push-Step setzt für release-pipeline/distribution-stable die Remote-URL
  # auf das User-Credential. In der Sandbox zeigt exact diese URL per insteadOf
  # auf das lokale Bare-Repo — der echte `git remote set-url`-Befehl bleibt im
  # Snippet unverändert und wird mit ausgeführt.
  git -C "$d/repo" config "url.$d/origin.git.insteadOf" \
    "https://x-access-token:stub-token@github.com/test/vivid.git"
  git -C "$d/repo" config user.name test
  git -C "$d/repo" config user.email test@example.invalid
  # Kein autocrlf: sonst würde das Umschreiben der Datei als "geänderter"
  # Inhalt gelten und S3 (unverändert) wäre ein Fehlschlag aus Zeilenenden.
  git -C "$d/repo" config core.autocrlf false
  {
    printf '%s\n' '# Changelog' ''
    printf '%s\n' '<!-- CHANGELOG-START -->'
    printf '%s\n' '## 🌙 **Nightly** 0.5.52-nightly.800 — 2026-11-30' ''
    printf '%s\n' '[GitHub-Release](https://github.com/test/vivid/releases/tag/nightly-20261130-0000)'
    printf '%s\n' '<!-- CHANGELOG-END -->'
  } > "$d/repo/CHANGELOG.md"
  # Der Generator ist Teil des Repos, das der Job auscheckt.
  mkdir -p "$d/repo/scripts"
  cp "$PWD/scripts/update_changelog.sh" "$d/repo/scripts/update_changelog.sh"
  git -C "$d/repo" add CHANGELOG.md scripts/update_changelog.sh
  git -C "$d/repo" commit -q -m "chore: seed changelog"
  git -C "$d/repo" push -q origin develop

  git -C "$d/repo" checkout -q -b "$BOT_BRANCH"
  printf '%s\n' '' '## 🟡 **Beta** v0.5.51-beta — 2026-11-27' >> "$d/repo/CHANGELOG.md"
  git -C "$d/repo" commit -q -am "docs: Update CHANGELOG from GitHub releases"
  git -C "$d/repo" push -q origin "$BOT_BRANCH"
  git -C "$d/repo" checkout -q develop
  git -C "$d/repo" fetch -q origin
  git -C "$d/repo" reset -q --hard develop
}

# Der Step ersetzt nur `${{ github.repository }}`; alles andere ist Shell.
# Vorher läuft — wie im Job — der Generator-Step „Update CHANGELOG.md from
# GitHub releases", damit der Commit-Step denselben Arbeitsbaum-Zustand sieht.
run_snippet() { # $1 = Snippet, $2 = Sandbox, $3 = pull-fixture, $4 = release-liste
  local code="${1//'${{ github.repository }}'/test/vivid}"
  : > "$2/gh.log"
  rm -f "$2/repo/.pr_number"
  ( cd "$2/repo" \
    && export PATH="$TMP/bin:$PATH" \
       GH_LOG="$2/gh.log" \
       GH_PULLS="$3" \
       GH_LIST="$4" \
       GH_FIXTURES="$FIX" \
       GH_TOKEN=stub-token \
       GITHUB_REPOSITORY=test/vivid \
       GITHUB_WORKSPACE="$2/repo" \
       HAS_AUTOMATION_TOKEN=true \
    && bash --noprofile --norc -eo pipefail -c 'bash scripts/update_changelog.sh' \
    && bash --noprofile --norc -eo pipefail -c "$code" ) >"$2/out" 2>&1
}
branches() { git --git-dir="$1/origin.git" for-each-ref --format='%(refname:short)' refs/heads/; }
# Bot-Branches, die NICHT der vorgegebene PR-Kopf sind: nur die zählen für
# "wurde ein neuer Branch angelegt?". Der Seed-Branch hat dasselbe Namensschema.
new_bot_branches() { branches "$1" | grep -vxF "$BOT_BRANCH" || true; }
created_pr() { grep -q '^api repos/test/vivid/pulls -f title=' "$1/gh.log"; }

# ── Szenarien (Rückgabe 0 = Erwartung erfüllt) ──────────────────────────────
# S1: offener PR → derselbe Branch/Branch-Name wird weitergeführt, kein Create.
sc_reuse() { # $1 = Snippet
  local d="$TMP/reuse"
  make_sandbox "$d" || { echo "Sandbox-Aufbau fehlgeschlagen: $d" >&2; return 1; }
  run_snippet "$1" "$d" "$FIX/pull-open.json" "$FIX/list-new.json" || return 1
  [ "$(cat "$d/repo/.pr_number" 2>/dev/null)" = "487" ] || return 1
  created_pr "$d" && return 1
  # Kein zweiter Bot-Branch auf dem Remote.
  [ "$(branches "$d" | grep -c 'chore/changelog' || true)" -eq 1 ] || return 1
  # Der neue Eintrag steht auf dem PR-Branch …
  git --git-dir="$d/origin.git" show "refs/heads/$BOT_BRANCH:CHANGELOG.md" \
    | grep -qF "$NEW_TAG" || return 1
  # … und der Branch ist auf develop neu aufgebaut (Beta-Zeile aus dem alten
  # PR-Kopf ist weg, die develop-Zeile ist da).
  git --git-dir="$d/origin.git" show "refs/heads/$BOT_BRANCH:CHANGELOG.md" \
    | grep -qF "0.5.52-nightly.800" || return 1
  ! git --git-dir="$d/origin.git" show "refs/heads/$BOT_BRANCH:CHANGELOG.md" \
    | grep -qF "v0.5.51-beta" || return 1
}

# S2: kein offener PR → genau ein neuer Branch + PR.
sc_create() { # $1 = Snippet
  local d="$TMP/create"
  make_sandbox "$d" || { echo "Sandbox-Aufbau fehlgeschlagen: $d" >&2; return 1; }
  run_snippet "$1" "$d" "$FIX/pull-none.json" "$FIX/list-new.json" || return 1
  [ "$(cat "$d/repo/.pr_number" 2>/dev/null)" = "999" ] || return 1
  created_pr "$d" || return 1
  # automation-changelog nennt neue Branches chore/changelog-update-<ts>,
  # release-pipeline/distribution-stable chore/changelog-<ts> — beide zählen.
  [ "$(new_bot_branches "$d" | grep -c 'chore/changelog\(-update\)\?-[0-9]\{14\}$' || true)" -eq 1 ] || return 1
  [ "$(new_bot_branches "$d" | grep -c "$NEW_TAG" || true)" -eq 0 ] || return 1
  local new_branch
  new_branch="$(new_bot_branches "$d" | grep 'chore/changelog\(-update\)\?-[0-9]\{14\}$' || true)"
  git --git-dir="$d/origin.git" show "refs/heads/$new_branch:CHANGELOG.md" | grep -qF "$NEW_TAG" || return 1
}

# S3: CHANGELOG schon aktuell → weder PR noch Branch.
sc_unchanged() { # $1 = Snippet
  local d="$TMP/unchanged"
  make_sandbox "$d" || { echo "Sandbox-Aufbau fehlgeschlagen: $d" >&2; return 1; }
  run_snippet "$1" "$d" "$FIX/pull-none.json" "$FIX/list-current.json" || return 1
  created_pr "$d" && return 1
  [ ! -f "$d/repo/.pr_number" ] || return 1
  [ "$(new_bot_branches "$d" | grep -c 'chore/changelog\(-update\)\?-[0-9]\{14\}$' || true)" -eq 0 ] || return 1
}

expect() { # $1=Name $2=Szenario $3=Snippet $4=pass|fail
  local res
  if "$2" "$3"; then res=pass; else res=fail; fi
  if [ "$res" = "$4" ]; then ok; else bad "$1: erwartet '$4', erhalten '$res'"; fi
}

# mutate: ersetzt genau eine Textstelle des Snippets ("$2" als gequotetes
# Muster = literal, kein Globbing). Bricht ab, wenn das Muster fehlt.
mutate() { # $1=Snippet $2=alt $3=neu
  case "$1" in
    *"$2"*) ;;
    *) echo "Mutation nicht anwendbar (Muster fehlt): $2" >&2; return 2 ;;
  esac
  printf '%s' "${1/"$2"/"$3"}"
}

# ── Verhalten + Mutationen für jeden Mirror ────────────────────────────────
for entry in "${WORKFLOWS[@]}"; do
  IFS='|' read -r WF JOB STEP LABEL <<< "$entry"
  if ! SNIPPET="$(snippet_for "$WF" "$JOB" "$STEP")"; then
    echo "❌ [changelog-wf] $LABEL: run-Snippet des Steps '$STEP' nicht lesbar." >&2
    exit 1
  fi
  expect "$LABEL S1 offener PR wird weitergeführt (kein neuer Branch/PR)" sc_reuse "$SNIPPET" pass
  expect "$LABEL S2 ohne offenen PR entsteht genau ein neuer Branch/PR" sc_create "$SNIPPET" pass
  expect "$LABEL S3 unverändertes CHANGELOG erzeugt nichts" sc_unchanged "$SNIPPET" pass

  if ! M1="$(mutate "$SNIPPET" 'if [ -n "$EXISTING" ]; then' 'if false; then')"; then
    echo "❌ [changelog-wf] $LABEL: Mutation M1 nicht anwendbar." >&2
    exit 1
  fi
  expect "$LABEL M1 ohne Reuse-Pfad legt wieder einen PR an" sc_reuse "$M1" fail
  if ! M2="$(mutate "$SNIPPET" 'startswith("chore/changelog")' 'startswith("chore/changelog-nope")')"; then
    echo "❌ [changelog-wf] $LABEL: Mutation M2 nicht anwendbar." >&2
    exit 1
  fi
  expect "$LABEL M2 falsches Branch-Präfix findet den PR nicht mehr" sc_reuse "$M2" fail
done

# ── Struktur (fensterfrei: Werte aus dem YAML-Baum) ─────────────────────────
SCEN_PASS=$PASS
STRUCT_FROM=$PASS
for entry in "${WORKFLOWS[@]}"; do
  IFS='|' read -r WF JOB STEP LABEL <<< "$entry"
  SNIPPET="$(snippet_for "$WF" "$JOB" "$STEP" || true)"
  # Kommentarzeilen fliegen für die Struktur-Prüfung raus: die Blöcke zitieren
  # bewusst den alten Zustand („pro Release einen neuen Branch"), das ist die
  # Begründung und keine Verletzung.
  SNIPPET_CODE="$(printf '%s\n' "$SNIPPET" | grep -vE '^[[:space:]]*#' || true)"

  grep -qF 'pulls?state=open' <<<"$SNIPPET_CODE" \
    && ok || bad "$LABEL: Step fragt offene PRs nicht ab (pulls?state=open fehlt)"
  grep -qF 'startswith("chore/changelog")' <<<"$SNIPPET_CODE" \
    && ok || bad "$LABEL: Step filtert den Bot-Branch nicht über das Präfix"
  grep -qF 'git checkout -B "$BRANCH" origin/develop' <<<"$SNIPPET_CODE" \
    && ok || bad "$LABEL: Reuse-Pfad baut den Bot-Branch nicht auf develop neu auf"
  grep -qF -- '--force-with-lease' <<<"$SNIPPET_CODE" \
    && ok || bad "$LABEL: Reuse-Pfad pusht ohne --force-with-lease (nach dem Neuaufbau nie fast-forward)"
  creates="$(grep -c 'pulls -f title=' <<<"$SNIPPET_CODE" || true)"
  [[ "$creates" -eq 1 ]] \
    && ok || bad "$LABEL: Erwartet genau EIN PR-Create im Step (gefunden: $creates)"
done

perms="$(wf_job_permissions "$AUTO_WF" "$AUTO_JOB")"
[[ "$perms" == "checks=read;contents=write;pull-requests=write" ]] \
  && ok || bad "Job-Permissions verändert (ist: $perms)"

actor_guard="$(wf_job_if "$AUTO_WF" "$AUTO_JOB")"
[[ "$actor_guard" == "github.actor != 'dependabot[bot]'" ]] \
  && ok || bad "Actor-Guard verändert (ist: $actor_guard)"

auto_merge="$(wf_step_run "$AUTO_WF" "$AUTO_JOB" 'Auto-merge')"
[[ "$auto_merge" != "-" ]] \
  && ok || bad "Auto-merge-Step fehlt"
grep -qF 'Build & Test' <<<"$auto_merge" && grep -qF 'Secret Guard' <<<"$auto_merge" \
  && ok || bad "Auto-merge pollt nicht mehr beide Pflicht-Checks"

echo ""
printf '✅ [changelog-wf] %d Pass, %d Fail (%d Verhaltens-/Mutations-Checks, %d Struktur-Checks)\n' \
  "$PASS" "$FAIL" "$SCEN_PASS" "$((PASS - STRUCT_FROM))"
[[ "$FAIL" -eq 0 ]]

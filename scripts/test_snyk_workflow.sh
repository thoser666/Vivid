#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib_workflow_yaml.sh
file=.github/workflows/security-snyk.yml
fail() { echo "❌ [snyk-workflow-test] $1"; exit 1; }
[[ -s "$file" ]] || fail "Workflow fehlt oder ist leer"

markers=(
  # setup-Action muss SHA-gepinnt sein (keine beweglichen Tags)
  'snyk/actions/setup@9adf32b1121593767fc3c057af55b55db032dc04'
  'snyk test --all-projects'
  '--exclude=build,.gradle'
  'actions/setup-java@'
  "java-version: '17'"
  'timeout-minutes: 20'
  'sarif-file-output=./snyk-results.sarif'
  'hashFiles('
  'security-events: write'
  # Dependabot-Skip (SNYK-0005-Vertrag): Job-Level-Skip für dependabot[bot]
  "if: github.actor != 'dependabot[bot]'"
  # Fork-Skip (PR #230): SNYK_TOKEN fließt nicht in Fork-PR-Runs, die CLI
  # scheitert sonst reproduzierbar — der Job skippt Fork-PRs komplett.
  "(github.event_name != 'pull_request' || github.event.pull_request.head.repo.fork == false)"
)
for marker in "${markers[@]}"; do
  grep -Fq -- "$marker" "$file" || fail "Pflichtmarker fehlt: $marker"
done

if grep -Eq 'snyk/actions/(gradle-jdk17|gradle-jdk21)@' "$file"; then
  fail "abgekündigte Snyk-Gradle-Action wird weiterhin verwendet"
fi

# Dependabot-Skip-Vertrag: Der Monitor darf NICHT vom Actor-Skip betroffen
# sein — das Dashboard-Update bleibt schedule/dispatch-seitig (sonst würde
# der Skip ein echtes Überwachungsloch reißen).
# Struktur, nicht Abstand: war ein `grep -A2`-Fenster auf den Job-Key.
# Jetzt wird die if-Bedingung des Jobs direkt aus dem YAML gelesen und exakt
# verglichen — so faellt auch eine zusaetzlich gesetzte Actor-Bedingung auf.
[[ "$(wf_job_if "$file" snyk-monitor)" == "github.event_name == 'schedule' || github.event_name == 'workflow_dispatch'" ]] \
  || fail "snyk-monitor if muss genau schedule||workflow_dispatch sein (Skip darf den Monitor nicht betreffen) (ist: $(wf_job_if "$file" snyk-monitor))"

# SARIF-Multi-Run-Vertrag (Enforcement 30.09.2026, Run 36667123590): Snyk
# schreibt ein Run-Objekt pro Projekt in EINE Datei; GitHub lehnt mehrere
# Runs derselben Kategorie ab. Der Fixup-Step muss existieren, vor dem
# Upload liegen und je Run eine eigene automationDetails.id vergeben.
grep -Fq 'Make SARIF categories unique per project' "$file" \
  || fail "SARIF-Kategorie-Fixup-Step fehlt (Multi-Run-Upload wird von GitHub abgelehnt)"
grep -Fq 'automationDetails' "$file" \
  || fail "Fixup muss je Run eine eigene automationDetails.id (Kategorie) vergeben"
FIXUP_LINE=$(grep -n 'Make SARIF categories unique per project' "$file" | cut -d: -f1)
UPLOAD_LINE=$(grep -n 'upload-sarif@' "$file" | cut -d: -f1)
[[ -n "$FIXUP_LINE" && -n "$UPLOAD_LINE" && "$FIXUP_LINE" -lt "$UPLOAD_LINE" ]] \
  || fail "SARIF-Fixup muss VOR dem Upload-Schritt liegen"

# ── Verhaltensproben: Retry-/Auth-Vertrag des Test-Steps ───────────────────
# Der run:-Block läuft im Workflow unter `bash -e`. Genau das brach die
# Retry-Schleife: ein nacktes `snyk test` mit Exit 2 beendete den Step sofort
# (Run 46642947630 am 01.12.2026 — ein Versuch, snyk_test_rc leer, Meldung
# „nach 3 Retries" obwohl nie wiederholt wurde). Deshalb wird das Snippet aus
# dem YAML gezogen und mit Stubs (snyk, sleep) wirklich ausgeführt.
SNIPPET="$(wf_step_run "$file" snyk-test 'Run Snyk test')"
[[ "$SNIPPET" != "-" && -n "$SNIPPET" ]] || fail "run-Snippet 'Run Snyk test' nicht lesbar"
SNIPPET="${SNIPPET//$'\r'/}"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/bin" "$TMP/work"

# sleep-Stub: der Retry-Backoff (30s/60s) läuft im Test sofort durch.
printf '#!/usr/bin/env bash\nexit 0\n' > "$TMP/bin/sleep"
# snyk-Stub: protokolliert Aufrufe, gibt den übergebenen CLI-Text aus und
# liefert je Aufruf den nächsten Exit-Code aus $STUB_CODES.
cat > "$TMP/bin/snyk" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$STUB_CALLS"
[ -n "${STUB_LOG:-}" ] && printf '%s\n' "$STUB_LOG"
if [ -n "${STUB_CODES:-}" ]; then
  n="$(wc -l < "$STUB_CALLS" | tr -d ' ')"
  code="$(sed -n "${n}p" "$STUB_CODES")"
  exit "${code:-0}"
fi
exit 0
STUB
chmod +x "$TMP/bin/sleep" "$TMP/bin/snyk"

step_rc=0
step_calls=0
run_step() { # $1 = Exit-Codes je Versuch ("2 2 0"), $2 = CLI-Text
  printf '%s\n' $1 > "$TMP/codes"
  : > "$TMP/calls"
  : > "$TMP/github_output"
  rm -rf "$TMP/work"; mkdir -p "$TMP/work"
  step_rc=0
  ( cd "$TMP/work" \
    && PATH="$TMP/bin:$PATH" \
       STUB_CALLS="$TMP/calls" \
       STUB_CODES="$TMP/codes" \
       STUB_LOG="${2:-}" \
       GITHUB_OUTPUT="$TMP/github_output" \
       GITHUB_WORKSPACE="$TMP/work" \
       RUNNER_TEMP="$TMP/work" \
       bash --noprofile --norc -e -c "$SNIPPET" ) > "$TMP/out" 2>&1 || step_rc=$?
  step_calls="$(wc -l < "$TMP/calls" | tr -d ' ')"
}

check_step() { # $1=Name $2=Codes $3=CLI-Text $4=erwarteter rc $5=erwartete Aufrufe
  run_step "$2" "$3"
  if [[ "$step_rc" -eq "$4" && "$step_calls" -eq "$5" ]]; then
    echo "  ✅ $1 (rc=$step_rc, Aufrufe=$step_calls)"
  else
    fail "$1: erwartet rc=$4/Aufrufe=$5, erhalten rc=$step_rc/Aufrufe=$step_calls — Ausgabe: $(tr '\n' ' ' < "$TMP/out")"
  fi
}

check_step "CLI-Fehler wird wiederholt bis Erfolg (2,2,0)" "2 2 0" "" 0 3
check_step "Befund Exit 1 bricht sofort ab (kein Retry)" "1" "" 1 1
check_step "CLI-Fehler bleibt nach 3 Versuchen rot (2,2,2)" "2 2 2" "" 2 3
grep -qx 'snyk_test_rc=2' "$TMP/github_output" \
  || fail "snyk_test_rc wird bei persistentem CLI-Fehler nicht geschrieben (Folge-Step liest leer)"
check_step "Auth-Fehler (SNYK-0005/401) bricht nach 1 Versuch ab" "2" \
  $'ERROR   Authentication error (SNYK-0005)\nStatus:  401 Unauthorized' 2 1
grep -qx 'snyk_auth=1' "$TMP/github_output" \
  || fail "snyk_auth wird bei SNYK-0005/401 nicht gesetzt (Meldung bleibt generisch)"

# Der Abschluss-Step muss die Rotation nennen, sonst bleibt der 401 wieder ein
# stummer Fehlschlag (genau der Zustand vom 28.11.–01.12.2026).
FAIL_STEP="$(wf_step_run "$file" snyk-test 'Fail on high-severity findings or persistent CLI errors')"
[[ "$FAIL_STEP" == *"gh secret set SNYK_TOKEN"* ]] \
  || fail "Fail-Step nennt die Token-Rotation nicht (SNYK-0005 bleibt ohne Handlungsanweisung)"

echo "✅ [snyk-workflow-test] CLI-Migration, JDK, Timeout, SARIF-Guard, Dependabot- und Fork-Skip, SARIF-Kategorie-Fixup sowie Retry-/Auth-Verhalten (4 Proben) sind geprüft."

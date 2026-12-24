#!/usr/bin/env bash
# Selbsttest: Release-Health-Workflow (automation-release-health.yml) — offline,
# Struktur über YAML (lib_workflow_yaml.sh), kein Netz, keine GitHub-Aufrufe.
#   W1  Skripte/Tests existieren, ausführbar (inkl. Git-Index-Modus 100755), Syntax ok, Workflow vorhanden
#   W2  YAML gültig
#   W3  Trigger: release published, 6h-Cron, workflow_dispatch mit pilot-Input
#   W4  Minimalprivilegien: permissions {} top-level, Job exakt contents+issues
#   W5  Actions SHA-gepinnt, Checkout ohne persist-credentials
#   W6  Token-Verdrahtung: SENTRY_STATS_TOKEN + SENTRY_RELEASE_HEALTH_TOKEN,
#       SENTRY_AUTH_TOKEN kommt nicht vor
#   W7  Kein langer Wait im Workflow; Script-Aufruf mit --results/--pilot;
#       Step continue-on-error, tee + PIPESTATUS
#   W8  Issue-Automation: Marker pro Release, Label ops, Dedup, Auto-Close bei
#       OK, Config-Issue, Pilot-Default read-only (return vor API-Writes)
#   W9  Kein ${{ }} in run-Blöcken (DangerousWorkflowID)
#   W10 Pre-Push-Gate verdrahtet beide Selbsttests
set -u
cd "$(dirname "$0")/.."
source scripts/lib_workflow_yaml.sh

PASS=0
FAIL=0
ok()   { PASS=$((PASS + 1)); echo "  ✅ $1"; }
fail() { FAIL=$((FAIL + 1)); echo "  ❌ $1"; }
check() {
  local desc="$1"; shift
  if "$@" >/dev/null 2>&1; then ok "$desc"; else fail "$desc"; fi
}

WF=".github/workflows/automation-release-health.yml"
SCRIPT="scripts/check_release_health.sh"

echo "▶ [release-health-workflow-test] Prüfungen W1–W10 gegen $WF"

# W1
check "W1 Guard-Skript ausführbar + Syntax ok" \
  bash -c '[ -x scripts/check_release_health.sh ] && bash -n scripts/check_release_health.sh'
check "W1 Selbsttest-Skripte ausführbar" \
  bash -c '[ -x scripts/test_release_health.sh ] && [ -x scripts/test_release_health_workflow.sh ]'
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  for f in "$SCRIPT" scripts/test_release_health.sh scripts/test_release_health_workflow.sh; do
    check "W1 Git-Modus 100755 für $f" \
      bash -c '[[ "$(git ls-files -s "$1" | cut -d" " -f1)" == "100755" ]]' _ "$f"
  done
else
  echo "  (kein Git-Repo — Git-Modus-Prüfung übersprungen)"
fi
check "W1 Workflow existiert" [ -f "$WF" ]

# W2
check "W2 YAML gültig" wf_python_run -c "import yaml,sys; yaml.safe_load(open('$WF', encoding='utf-8'))"

# W3
check "W3 Trigger release published" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
# YAML parses bare key `on` as boolean True in PyYAML 1.1
on = d.get("on", d.get(True))
assert isinstance(on, dict), on
rel = on.get("release")
assert isinstance(rel, dict) and "published" in (rel.get("types") or []), rel
assert isinstance(on.get("schedule"), list) and on["schedule"], on
assert "workflow_dispatch" in on, on
PY
check "W3 6h-Cron vorhanden" \
  wf_python_run - "$WF" <<'PY'
import re, sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
on = d.get("on", d.get(True))
crons = [s.get("cron", "") for s in on.get("schedule") or []]
assert any(re.match(r"^\d+ \*/(6) \* \* \*$", c) for c in crons), crons
PY
check "W3 Dispatch-Input pilot default true" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
on = d.get("on", d.get(True))
inputs = on.get("workflow_dispatch", {}).get("inputs", {})
p = inputs.get("pilot", {})
assert p.get("type") == "boolean" and p.get("default") is True, p
assert "release" in inputs and "window" in inputs, inputs
PY

# W4
check "W4 permissions: {} top-level" grep -q "^permissions: {}" "$WF"
check "W4 Job-Permissions exakt contents=read;issues=write" \
  bash -c '[ "$(source scripts/lib_workflow_yaml.sh; wf_job_permissions "'"$WF"'" health)" = "contents=read;issues=write" ]'

# W5
check "W5 checkout SHA-gepinnt" \
  bash -c '[[ "$(source scripts/lib_workflow_yaml.sh; wf_step_uses "'"$WF"'" health checkout)" =~ ^actions/checkout@[0-9a-f]{40}$ ]]'
check "W5 github-script SHA-gepinnt" \
  bash -c '[[ "$(source scripts/lib_workflow_yaml.sh; wf_step_uses "'"$WF"'" health github-script)" =~ ^actions/github-script@[0-9a-f]{40}$ ]]'
check "W5 Checkout ohne persist-credentials" \
  bash -c '[ "$(source scripts/lib_workflow_yaml.sh; wf_step_with "'"$WF"'" health checkout persist-credentials)" = "false" ]'

# W6
check "W6 SENTRY_STATS_TOKEN verdrahtet" grep -q "SENTRY_STATS_TOKEN: \${{ secrets.SENTRY_STATS_TOKEN }}" "$WF"
check "W6 SENTRY_RELEASE_HEALTH_TOKEN verdrahtet" grep -q "SENTRY_RELEASE_HEALTH_TOKEN: \${{ secrets.SENTRY_RELEASE_HEALTH_TOKEN }}" "$WF"
if grep -Eq "SENTRY_AUTH_TOKEN[[:space:]]*:|secrets\\.SENTRY_AUTH_TOKEN|AUTH_TOKEN: \\$\\{\\{" "$WF" scripts/check_release_health.sh; then
  fail "W6 SENTRY_AUTH_TOKEN darf nicht als Token-Quelle verwendet werden (Upload-Token)"
else
  ok "W6 SENTRY_AUTH_TOKEN ist keine Token-Quelle"
fi
check "W6 GITHUB_TOKEN für die Release-Liste verdrahtet" grep -q "GITHUB_TOKEN: \${{ secrets.GITHUB_TOKEN }}" "$WF"

# W7
check "W7 kein langer Wait (kein sleep im Workflow)" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
for name, job in (d.get("jobs") or {}).items():
    for st in job.get("steps") or []:
        run = str(st.get("run") or "")
        assert "sleep " not in run, (name, st.get("name"))
PY
check "W7 Script-Aufruf mit --results" grep -q -- "--results" "$WF"
check "W7 Script-Aufruf mit --pilot bei Pilotmodus" grep -q -- "--pilot" "$WF"
check "W7 Step continue-on-error" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
steps = d["jobs"]["health"]["steps"]
st = next(s for s in steps if "Release-Gesundheitsgate" in str(s.get("name")))
assert st.get("continue-on-error") is True, st
run = str(st.get("run") or "")
assert "tee health-output.txt" in run and "PIPESTATUS" in run, run
PY

# W8
check "W8 Marker release-health:<tag> vorhanden" grep -q 'release-health:\${tag}' "$WF"
check "W8 Label ops am WARN-Issue gesetzt" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
steps = d["jobs"]["health"]["steps"]
st = next(s for s in steps if "github-script" in str(s.get("uses")))
src = st["with"]["script"]
pos = src.index("title: `[Release Health] WARN")
block = src[pos:pos + 400]
assert "labels: ['ops']" in block, block
PY
check "W8 Dedup über Marker (listForRepo + findByMarker)" \
  bash -c 'grep -q "issues.listForRepo" "'"$WF"'" && grep -q "findByMarker" "'"$WF"'" && grep -q "createComment" "'"$WF"'" && grep -q "issues.create" "'"$WF"'"'
check "W8 Auto-Close bei OK (state closed)" \
  bash -c 'grep -q "r.verdict === .OK. && existing && existing.state === .open." "'"$WF"'" && grep -q "state: .closed." "'"$WF"'"'
check "W8 WARN-Body meldet neue nicht-fatale Gruppen" grep -q 'new_nonfatal_groups' "$WF"
check "W8 Config-Issue-Pfad vorhanden" grep -q "release-health-config" "$WF"
check "W8 Pilot-Default read-only (früher return vor API-Writes)" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
steps = d["jobs"]["health"]["steps"]
st = next(s for s in steps if "github-script" in str(s.get("uses")))
src = st["with"]["script"]
assert "PILOT_VAR || 'true'" in src, "pilot default true fehlt"
pilot_pos = src.index("if (pilot)")
ret_pos = src.index("return;", pilot_pos)
list_pos = src.index("issues.listForRepo", pilot_pos)
assert pilot_pos < ret_pos < list_pos, "Pilot-return muss vor dem ersten Issue-Write stehen"
assert "PILOT_INPUT: ${{ inputs.pilot }}" in yaml.safe_dump(st.get("env") or {}), st.get("env")
PY

# W9
check "W9 kein \${{ }} in run-Blöcken" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
for name, job in (d.get("jobs") or {}).items():
    for st in job.get("steps") or []:
        run = str(st.get("run") or "")
        assert "${{" not in run, (name, st.get("name"), run)
PY

# W10
check "W10 Selbsttest Release-Health im Pre-Push-Gate" grep -q "scripts/test_release_health.sh" scripts/pre-push.sh
check "W10 Selbsttest Release-Health-Workflow im Pre-Push-Gate" grep -q "scripts/test_release_health_workflow.sh" scripts/pre-push.sh

# Token nie im Output
if grep -E "echo.*\\\$\\{?(SENTRY_STATS_TOKEN|SENTRY_RELEASE_HEALTH_TOKEN)" "$WF" "$SCRIPT" >/dev/null; then
  fail "Token nie im Output"
else
  ok "Token nie im Output"
fi

echo "▶ [release-health-workflow-test] $PASS grün, $FAIL rot"
[ "$FAIL" -eq 0 ] && { echo "✅ [release-health-workflow-test] Release-Health-Workflow vertragstreu (W1–W10)."; exit 0; }
exit 1

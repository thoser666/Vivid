#!/usr/bin/env bash
# Selbsttest: Sentry-Mapping-Workflow (automation-sentry-mapping.yml) — offline,
# Struktur über YAML (lib_workflow_yaml.sh), kein Netz, keine GitHub-Aufrufe.
#   W1  Skripte/Tests existieren, ausführbar, Syntax ok, Workflow vorhanden
#   W2  YAML gültig
#   W3  Trigger: release published, stündlicher Cron, workflow_dispatch
#   W4  Minimalprivilegien: permissions {} top-level, Job exakt contents+issues
#   W5  Actions SHA-gepinnt, Checkout ohne persist-credentials
#   W6  Token-Verdrahtung: Mapping-Check/Stats/Release-Health, kein AUTH_TOKEN
#   W7  Script-Aufruf mit --results, 24h-Fenster, kein sleep, Outcome-Env
#   W8  Issue-Automation: Marker pro Release, Label ops, Dedup, Auto-Close,
#       Konfigurations-Issue, FAIL-Titel
#   W9  Kein ${{ }} in run-Blöcken (DangerousWorkflowID)
#   W10 Pre-Push-Gate verdrahtet beide Selbsttests; Doku nennt sie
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

WF=".github/workflows/automation-sentry-mapping.yml"
SCRIPT="scripts/check_sentry_mapping_release.sh"

echo "▶ [sentry-mapping-workflow-test] Prüfungen W1–W10 gegen $WF"

# W1
check "W1 Guard-Skript ausführbar + Syntax ok" \
  bash -c '[ -x scripts/check_sentry_mapping_release.sh ] && bash -n scripts/check_sentry_mapping_release.sh'
check "W1 Selbsttest-Skripte ausführbar" \
  bash -c '[ -x scripts/test_sentry_mapping_release.sh ] && [ -x scripts/test_sentry_mapping_release_workflow.sh ]'
check "W1 Workflow existiert" [ -f "$WF" ]

# W2
check "W2 YAML gültig" wf_python_run -c "import yaml; yaml.safe_load(open('$WF', encoding='utf-8'))"

# W3
check "W3 Trigger release published + schedule + dispatch" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
on = d.get("on", d.get(True))
assert isinstance(on, dict), on
rel = on.get("release")
assert isinstance(rel, dict) and "published" in (rel.get("types") or []), rel
assert isinstance(on.get("schedule"), list) and on["schedule"], on
assert "workflow_dispatch" in on, on
PY
check "W3 stündlicher Cron vorhanden" \
  wf_python_run - "$WF" <<'PY'
import re, sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
on = d.get("on", d.get(True))
crons = [s.get("cron", "") for s in on.get("schedule") or []]
assert any(re.match(r"^\d+ \* \* \* \*$", c) for c in crons), crons
PY
check "W3 Dispatch-Input release vorhanden" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
on = d.get("on", d.get(True))
inputs = on.get("workflow_dispatch", {}).get("inputs", {})
assert "release" in inputs, inputs
assert inputs["release"].get("type") == "string", inputs["release"]
assert inputs["release"].get("required") is False, inputs["release"]
PY

# W4
check "W4 permissions: {} top-level" grep -q "^permissions: {}" "$WF"
check "W4 Job-Permissions exakt contents=read;issues=write" \
  bash -c '[ "$(source scripts/lib_workflow_yaml.sh; wf_job_permissions "'"$WF"'" mapping)" = "contents=read;issues=write" ]'

# W5
check "W5 checkout SHA-gepinnt" \
  bash -c '[[ "$(source scripts/lib_workflow_yaml.sh; wf_step_uses "'"$WF"'" mapping checkout)" =~ ^actions/checkout@[0-9a-f]{40}$ ]]'
check "W5 github-script SHA-gepinnt" \
  bash -c '[[ "$(source scripts/lib_workflow_yaml.sh; wf_step_uses "'"$WF"'" mapping github-script)" =~ ^actions/github-script@[0-9a-f]{40}$ ]]'
check "W5 Checkout ohne persist-credentials" \
  bash -c '[ "$(source scripts/lib_workflow_yaml.sh; wf_step_with "'"$WF"'" mapping checkout persist-credentials)" = "false" ]'

# W6
check "W6 SENTRY_MAPPING_CHECK_TOKEN verdrahtet" grep -q "SENTRY_MAPPING_CHECK_TOKEN: \${{ secrets.SENTRY_MAPPING_CHECK_TOKEN }}" "$WF"
check "W6 SENTRY_STATS_TOKEN verdrahtet" grep -q "SENTRY_STATS_TOKEN: \${{ secrets.SENTRY_STATS_TOKEN }}" "$WF"
check "W6 SENTRY_RELEASE_HEALTH_TOKEN verdrahtet" grep -q "SENTRY_RELEASE_HEALTH_TOKEN: \${{ secrets.SENTRY_RELEASE_HEALTH_TOKEN }}" "$WF"
check "W6 GITHUB_TOKEN verdrahtet" grep -q "GITHUB_TOKEN: \${{ secrets.GITHUB_TOKEN }}" "$WF"
if grep -Eq "SENTRY_AUTH_TOKEN[[:space:]]*:|secrets\\.SENTRY_AUTH_TOKEN|AUTH_TOKEN: \\$\\{\\{" "$WF" "$SCRIPT"; then
  fail "W6 SENTRY_AUTH_TOKEN darf nicht als Token-Quelle verwendet werden (Upload-Token)"
else
  ok "W6 SENTRY_AUTH_TOKEN ist keine Token-Quelle"
fi

# W7
check "W7 kein langer Wait (kein sleep im Workflow)" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
for name, job in (d.get("jobs") or {}).items():
    for st in job.get("steps") or []:
        assert "sleep " not in str(st.get("run") or ""), (name, st.get("name"))
PY
check "W7 Script-Aufruf mit --results + 24h-Fenster" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
steps = d["jobs"]["mapping"]["steps"]
st = next(s for s in steps if "Mapping-Upload am veröffentlichten APK" in str(s.get("name")))
assert st.get("id") == "mapping", st
env = st.get("env") or {}
assert env.get("SENTRY_MAPPING_SINCE_HOURS") == "24", env
assert env.get("TARGET_RELEASE") == "${{ inputs.release || github.event.release.tag_name }}", env
run = str(st.get("run") or "")
assert "--results" in run and "mapping-check-results.json" in run, run
assert "tee mapping-check-output.txt" in run and "PIPESTATUS" in run, run
PY
check "W7 Issue-Step läuft auch bei Script-Fehler mit Outcome-Env" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
steps = d["jobs"]["mapping"]["steps"]
st = next(s for s in steps if "github-script" in str(s.get("uses")))
assert st.get("if") == "always()", st
env = st.get("env") or {}
assert env.get("SCRIPT_OUTCOME") == "${{ steps.mapping.outcome }}", env
PY

# W8
check "W8 Marker sentry-mapping:<tag> vorhanden" grep -q 'sentry-mapping:\${tag}' "$WF"
check "W8 FAIL-Titel + Label ops" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
steps = d["jobs"]["mapping"]["steps"]
st = next(s for s in steps if "github-script" in str(s.get("uses")))
src = st["with"]["script"]
assert "title: `[Sentry Mapping] Missing upload for ${r.tag}`" in src, src
assert "labels: ['ops']" in src, src
assert "r.verdict === 'FAIL'" in src, src
assert "r.verdict === 'OK' && existing && existing.state === 'open'" in src, src
PY
check "W8 Dedup über Marker + Issue-API" \
  bash -c 'grep -q "issues.listForRepo" "'"$WF"'" && grep -q "findByMarker" "'"$WF"'" && grep -q "issues.create" "'"$WF"'" && grep -q "issues.update" "'"$WF"'" && grep -q "createComment" "'"$WF"'"'
check "W8 Auto-Close bei OK (state closed)" grep -q "state: 'closed'" "$WF"
check "W8 Config-Issue-Pfad vorhanden" bash -c 'grep -q "sentry-mapping-config" "'"$WF"'" && grep -q "Sentry mapping check: configuration or API error" "'"$WF"'"'
check "W8 Config-Fix nennt Token + Doku §8" bash -c 'grep -q "SENTRY_MAPPING_CHECK_TOKEN" "'"$WF"'" && grep -q "docs/sentry-stats.md §8" "'"$WF"'"'
check "W8 Ergebnis-Body nennt UUID/Release/Run" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
steps = d["jobs"]["mapping"]["steps"]
st = next(s for s in steps if "github-script" in str(s.get("uses")))
src = st["with"]["script"]
for needle in ["APK mapping UUID", "Missing UUIDs in Sentry", "Run: ${runUrl}", "closes when a later check verifies"]:
    assert needle in src, needle
PY

# W9
check "W9 kein \${{ }} in run-Blöcken" \
  wf_python_run - "$WF" <<'PY'
import sys, yaml
d = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
for name, job in (d.get("jobs") or {}).items():
    for st in job.get("steps") or []:
        run = str(st.get("run") or "")
        expr_open = "$" + "{{"
        assert expr_open not in run, (name, st.get("name"), run)
PY

# W10
check "W10 Selbsttest Mapping-Nachweis im Pre-Push-Gate" grep -q "scripts/test_sentry_mapping_release.sh" scripts/pre-push.sh
check "W10 Selbsttest Mapping-Workflow im Pre-Push-Gate" grep -q "scripts/test_sentry_mapping_release_workflow.sh" scripts/pre-push.sh
check "W10 Doku nennt Skript + Workflow" \
  bash -c 'grep -q "check_sentry_mapping_release.sh" docs/sentry-stats.md && grep -q "automation-sentry-mapping.yml" docs/sentry-stats.md'

# Token nie im Output
if grep -E "echo.*\\$\\{?(SENTRY_STATS_TOKEN|SENTRY_MAPPING_CHECK_TOKEN|SENTRY_RELEASE_HEALTH_TOKEN)" "$WF" "$SCRIPT" >/dev/null; then
  fail "Token nie im Output"
else
  ok "Token nie im Output"
fi

echo "▶ [sentry-mapping-workflow-test] $PASS grün, $FAIL rot"
[ "$FAIL" -eq 0 ] && { echo "✅ [sentry-mapping-workflow-test] Mapping-Workflow vertragstreu (W1–W10)."; exit 0; }
exit 1

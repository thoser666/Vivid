#!/usr/bin/env bash
# Selbsttest fuer den Kotlin-2.5-Upstream-Waechter (#504, Tracking #605).
#
# Offline und deterministisch: alle Upstream-Antworten kommen aus Fixtures
# (KOTLIN25_FIXTURE_*), Kommentare werden in eine Datei statt an GitHub
# geschrieben (KOTLIN25_COMMENT_OUT). Kein Netz, kein Token.
#
# Abgedeckte Faelle:
#   T1  aktueller Stand: CodeQL offen, Hilt 2.61 -> nicht bereit, kein Kommentar
#   T2  nur CodeQL bereit -> noch kein Kommentar
#   T3  nur Hilt bereit -> noch kein Kommentar
#   T4  beide bereit -> genau ein idempotenter Kommentar an #605
#   T5  bestehender Marker -> kein Duplikat
#   T6  dry_run -> kein Kommentar, aber sichtbarer Ready-Text
#   T7  Bundle-Lag: Issue zu + PR gemergt, aber CLI noch 2.27.7 -> nicht bereit
#   T8  Hilt-Vorabversion (2.62-alpha) wird ignoriert, stabil bleibt 2.61
#   T9  numerischer Versionsvergleich: CLI 2.27.10, Metadata 2.10.0 -> bereit
#   T10 Hilt-POM ohne kotlin-metadata-jvm -> nicht bereit (kein Fehlalarm)
#   T11 kaputtes Fixture -> Exit 1 statt stiller Fehler
#   T12 bereit ohne GitHub-Token -> Exit 1 statt stiller Nicht-Kommentar
#   W1-W8 Workflow-Vertrag (Cron/Dispatch, Rechte, SHA-Pin, Env, kein Loop)
#          und Gate-Verdrahtung (Pre-Push, CI, Workflow-Security-Liste).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SCRIPT="$ROOT/scripts/check_kotlin25_upstream.py"
WF="$ROOT/.github/workflows/automation-kotlin25-watchdog.yml"
DOC="$ROOT/docs/kotlin-2.5-tracker.md"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
FIX="$TMP/fixtures"
mkdir -p "$FIX"
OUT_FILE="$TMP/out.txt"
SUMMARY_FILE="$TMP/summary.md"

PASS=0
FAIL=0
ok() { echo "  OK   $1"; PASS=$((PASS + 1)); }
bad() { echo "  FAIL $1"; FAIL=$((FAIL + 1)); }

# ── Fixtures ────────────────────────────────────────────────────────────────
cat > "$FIX/codeql_issue_open.json" <<'EOF'
{"state":"open","html_url":"https://github.com/github/codeql/issues/23167"}
EOF
cat > "$FIX/codeql_issue_closed.json" <<'EOF'
{"state":"closed","html_url":"https://github.com/github/codeql/issues/23167"}
EOF
cat > "$FIX/codeql_issue_bad.json" <<'EOF'
{"state": "open",
EOF
cat > "$FIX/codeql_pr_open.json" <<'EOF'
{"state":"open","merged":false,"merged_at":null,"html_url":"https://github.com/github/codeql/pull/23511"}
EOF
cat > "$FIX/codeql_pr_merged.json" <<'EOF'
{"state":"closed","merged":true,"merged_at":"2027-01-05T12:00:00Z","html_url":"https://github.com/github/codeql/pull/23511"}
EOF
cat > "$FIX/release_2277.json" <<'EOF'
{"tag_name":"v2.27.7","html_url":"https://github.com/github/codeql-cli-binaries/releases/tag/v2.27.7"}
EOF
cat > "$FIX/release_2278.json" <<'EOF'
{"tag_name":"v2.27.8","html_url":"https://github.com/github/codeql-cli-binaries/releases/tag/v2.27.8"}
EOF
cat > "$FIX/release_22710.json" <<'EOF'
{"tag_name":"v2.27.10","html_url":"https://github.com/github/codeql-cli-binaries/releases/tag/v2.27.10"}
EOF
cat > "$FIX/hilt_meta_261.xml" <<'EOF'
<metadata><versioning><versions><version>2.60.1</version><version>2.61</version><version>2.62-alpha</version></versions></versioning></metadata>
EOF
cat > "$FIX/hilt_meta_262.xml" <<'EOF'
<metadata><versioning><versions><version>2.61</version><version>2.62</version><version>2.63-beta</version></versions></versioning></metadata>
EOF
cat > "$FIX/hilt_meta_2621.xml" <<'EOF'
<metadata><versioning><versions><version>2.61</version><version>2.62.1</version></versions></versioning></metadata>
EOF
cat > "$FIX/pom_2321.xml" <<'EOF'
<project><dependencies><dependency><groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-metadata-jvm</artifactId><version>2.3.21</version></dependency></dependencies></project>
EOF
cat > "$FIX/pom_250.xml" <<'EOF'
<project><dependencies><dependency><groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-metadata-jvm</artifactId><version>2.5.0</version></dependency></dependencies></project>
EOF
cat > "$FIX/pom_2100.xml" <<'EOF'
<project><dependencies><dependency><groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-metadata-jvm</artifactId><version>2.10.0</version></dependency></dependencies></project>
EOF
cat > "$FIX/pom_none.xml" <<'EOF'
<project><dependencies><dependency><groupId>com.google.guava</groupId><artifactId>guava</artifactId><version>33.0.0-jre</version></dependency></dependencies></project>
EOF
cat > "$FIX/comments_empty.json" <<'EOF'
[]
EOF
cat > "$FIX/comments_marker.json" <<'EOF'
[{"id":1,"body":"earlier\n<!-- vivid-kotlin25-upstream-ready -->\nrest"}]
EOF

# run_watch <issue> <pr> <release> <hilt meta> <pom> <comments> <comment_out> [dry]
run_watch() {
  local issue="$1" pr="$2" release="$3" meta="$4" pom="$5" comments="$6" comment_out="$7" dry="${8:-}"
  : > "$SUMMARY_FILE"
  if env -u GITHUB_TOKEN -u GH_TOKEN \
    GITHUB_REPOSITORY="thoser666/Vivid" \
    GITHUB_STEP_SUMMARY="$SUMMARY_FILE" \
    KOTLIN25_TRACKING_ISSUE="605" \
    KOTLIN25_DRY_RUN="$dry" \
    KOTLIN25_COMMENT_OUT="$comment_out" \
    KOTLIN25_FIXTURE_CODEQL_ISSUE="$issue" \
    KOTLIN25_FIXTURE_CODEQL_PR="$pr" \
    KOTLIN25_FIXTURE_CODEQL_RELEASE="$release" \
    KOTLIN25_FIXTURE_HILT_METADATA="$meta" \
    KOTLIN25_FIXTURE_HILT_POM="$pom" \
    KOTLIN25_FIXTURE_ISSUE_COMMENTS="$comments" \
    python3 "$SCRIPT" >"$OUT_FILE" 2>&1; then
    RC=0
  else
    RC=$?
  fi
  OUT="$(cat "$OUT_FILE")"
  SUMMARY="$(cat "$SUMMARY_FILE")"
}

expect_rc() { # $1=label $2=expected
  if [ "$RC" -eq "$2" ]; then ok "$1 (Exit $RC)"; else bad "$1 (Exit $RC, erwartet $2)"; fi
}
expect_out() { # $1=label $2=needle
  if grep -qF -- "$2" "$OUT_FILE"; then ok "$1"; else bad "$1 (fehlt: '$2')"; fi
}
expect_no_out() { # $1=label $2=needle
  if grep -qF -- "$2" "$OUT_FILE"; then bad "$1 (unerwartet: '$2')"; else ok "$1"; fi
}
expect_file() { # $1=label $2=path
  if [ -f "$2" ]; then ok "$1"; else bad "$1 (Datei fehlt: $2)"; fi
}
expect_no_file() { # $1=label $2=path
  if [ -e "$2" ]; then bad "$1 (Datei existiert: $2)"; else ok "$1"; fi
}
expect_in_file() { # $1=label $2=path $3=needle
  if grep -qF -- "$3" "$2"; then ok "$1"; else bad "$1 (fehlt in Datei: '$3')"; fi
}

echo "▶ [kotlin25-upstream-test] Verhaltensproben T1-T12"

# T1: aktueller Stand (alles blockiert)
rm -f "$TMP/comment_t1.txt"
run_watch "$FIX/codeql_issue_open.json" "$FIX/codeql_pr_open.json" "$FIX/release_2277.json" \
  "$FIX/hilt_meta_261.xml" "$FIX/pom_2321.xml" "$FIX/comments_empty.json" "$TMP/comment_t1.txt"
expect_rc "T1 aktueller Stand" 0
expect_out "T1 nicht bereit gemeldet" "KOTLIN25_READY=false"
expect_out "T1 CodeQL nicht bereit" "CodeQL: not ready"
expect_out "T1 Hilt nicht bereit" "Hilt: not ready"
expect_no_file "T1 kein Kommentar" "$TMP/comment_t1.txt"
if grep -qF "Overall:** waiting" "$SUMMARY_FILE"; then ok "T1 Summary waiting"; else bad "T1 Summary waiting fehlt"; fi

# T2: nur CodeQL bereit
rm -f "$TMP/comment_t2.txt"
run_watch "$FIX/codeql_issue_closed.json" "$FIX/codeql_pr_merged.json" "$FIX/release_2278.json" \
  "$FIX/hilt_meta_261.xml" "$FIX/pom_2321.xml" "$FIX/comments_empty.json" "$TMP/comment_t2.txt"
expect_rc "T2 nur CodeQL bereit" 0
expect_out "T2 CodeQL bereit" "CodeQL: ready"
expect_out "T2 Hilt nicht bereit" "Hilt: not ready"
expect_out "T2 insgesamt nicht bereit" "KOTLIN25_READY=false"
expect_no_file "T2 kein Kommentar" "$TMP/comment_t2.txt"

# T3: nur Hilt bereit
rm -f "$TMP/comment_t3.txt"
run_watch "$FIX/codeql_issue_open.json" "$FIX/codeql_pr_open.json" "$FIX/release_2277.json" \
  "$FIX/hilt_meta_262.xml" "$FIX/pom_250.xml" "$FIX/comments_empty.json" "$TMP/comment_t3.txt"
expect_rc "T3 nur Hilt bereit" 0
expect_out "T3 CodeQL nicht bereit" "CodeQL: not ready"
expect_out "T3 Hilt bereit" "Hilt: ready"
expect_out "T3 insgesamt nicht bereit" "KOTLIN25_READY=false"
expect_no_file "T3 kein Kommentar" "$TMP/comment_t3.txt"

# T4: beide bereit -> ein Kommentar an Tracking #605
rm -f "$TMP/comment_t4.txt"
run_watch "$FIX/codeql_issue_closed.json" "$FIX/codeql_pr_merged.json" "$FIX/release_2278.json" \
  "$FIX/hilt_meta_262.xml" "$FIX/pom_250.xml" "$FIX/comments_empty.json" "$TMP/comment_t4.txt"
expect_rc "T4 beide bereit" 0
expect_out "T4 Ready true" "KOTLIN25_READY=true"
expect_out "T4 Kommentar gepostet" "COMMENT_POSTED on #605"
expect_file "T4 Kommentardatei" "$TMP/comment_t4.txt"
expect_in_file "T4 Marker" "$TMP/comment_t4.txt" "<!-- vivid-kotlin25-upstream-ready -->"
expect_in_file "T4 PR #504 verlinkt" "$TMP/comment_t4.txt" "#504"
expect_in_file "T4 CodeQL-Version" "$TMP/comment_t4.txt" "2.27.8"
expect_in_file "T4 Hilt-Version" "$TMP/comment_t4.txt" "Hilt 2.62"
expect_in_file "T4 Metadata-Version" "$TMP/comment_t4.txt" "kotlin-metadata-jvm 2.5.0"

# T5: bestehender Marker -> kein Duplikat
rm -f "$TMP/comment_t5.txt"
run_watch "$FIX/codeql_issue_closed.json" "$FIX/codeql_pr_merged.json" "$FIX/release_2278.json" \
  "$FIX/hilt_meta_262.xml" "$FIX/pom_250.xml" "$FIX/comments_marker.json" "$TMP/comment_t5.txt"
expect_rc "T5 Marker vorhanden" 0
expect_out "T5 bereits kommentiert" "ALREADY_COMMENTED on #605"
expect_no_file "T5 kein Duplikat" "$TMP/comment_t5.txt"

# T6: dry_run -> sichtbar, aber kein Kommentar
rm -f "$TMP/comment_t6.txt"
run_watch "$FIX/codeql_issue_closed.json" "$FIX/codeql_pr_merged.json" "$FIX/release_2278.json" \
  "$FIX/hilt_meta_262.xml" "$FIX/pom_250.xml" "$FIX/comments_empty.json" "$TMP/comment_t6.txt" "true"
expect_rc "T6 dry_run" 0
expect_out "T6 dry_run markiert" "DRY_RUN_READY"
expect_out "T6 Marker im Dry-Run-Text" "<!-- vivid-kotlin25-upstream-ready -->"
expect_no_file "T6 kein Kommentar bei dry_run" "$TMP/comment_t6.txt"

# T7: Bundle-Lag (Issue zu + PR gemergt, aber CLI noch 2.27.7)
rm -f "$TMP/comment_t7.txt"
run_watch "$FIX/codeql_issue_closed.json" "$FIX/codeql_pr_merged.json" "$FIX/release_2277.json" \
  "$FIX/hilt_meta_262.xml" "$FIX/pom_250.xml" "$FIX/comments_empty.json" "$TMP/comment_t7.txt"
expect_rc "T7 Bundle-Lag" 0
expect_out "T7 CodeQL nicht bereit" "CodeQL: not ready"
expect_out "T7 CLI-Grenze" "v2.27.7 (< 2.27.8)"
expect_out "T7 insgesamt nicht bereit" "KOTLIN25_READY=false"
expect_no_file "T7 kein Kommentar" "$TMP/comment_t7.txt"

# T8: Vorabversion ignorieren (2.62-alpha), stabil bleibt 2.61
run_watch "$FIX/codeql_issue_closed.json" "$FIX/codeql_pr_merged.json" "$FIX/release_2278.json" \
  "$FIX/hilt_meta_261.xml" "$FIX/pom_2321.xml" "$FIX/comments_empty.json" "$TMP/comment_t8.txt"
expect_rc "T8 Vorabversion" 0
expect_out "T8 stabile Hilt-Version gewaehlt" "latest stable Hilt 2.61"
expect_no_out "T8 Alpha nicht gewaehlt" "Hilt 2.62-alpha"
expect_out "T8 insgesamt nicht bereit" "KOTLIN25_READY=false"

# T9: numerischer Versionsvergleich (2.27.10 > 2.27.8, 2.10.0 > 2.5.0)
rm -f "$TMP/comment_t9.txt"
run_watch "$FIX/codeql_issue_closed.json" "$FIX/codeql_pr_merged.json" "$FIX/release_22710.json" \
  "$FIX/hilt_meta_2621.xml" "$FIX/pom_2100.xml" "$FIX/comments_empty.json" "$TMP/comment_t9.txt"
expect_rc "T9 numerischer Vergleich" 0
expect_out "T9 Ready" "KOTLIN25_READY=true"
expect_out "T9 CLI 2.27.10" "v2.27.10"
expect_out "T9 Hilt 2.62.1" "Hilt 2.62.1"
expect_out "T9 Metadata 2.10.0" "kotlin-metadata-jvm 2.10.0"
expect_file "T9 Kommentar" "$TMP/comment_t9.txt"

# T10: POM ohne kotlin-metadata-jvm -> nicht bereit
rm -f "$TMP/comment_t10.txt"
run_watch "$FIX/codeql_issue_closed.json" "$FIX/codeql_pr_merged.json" "$FIX/release_2278.json" \
  "$FIX/hilt_meta_262.xml" "$FIX/pom_none.xml" "$FIX/comments_empty.json" "$TMP/comment_t10.txt"
expect_rc "T10 POM ohne Metadata" 0
expect_out "T10 Hilt nicht bereit" "Hilt: not ready"
expect_out "T10 fehlende Deklaration" "declares no kotlin-metadata-jvm"
expect_out "T10 insgesamt nicht bereit" "KOTLIN25_READY=false"
expect_no_file "T10 kein Kommentar" "$TMP/comment_t10.txt"

# T11: kaputtes Fixture -> Exit 1, keine stille Erfolgsmeldung
rm -f "$TMP/comment_t11.txt"
run_watch "$FIX/codeql_issue_bad.json" "$FIX/codeql_pr_merged.json" "$FIX/release_2278.json" \
  "$FIX/hilt_meta_262.xml" "$FIX/pom_250.xml" "$FIX/comments_empty.json" "$TMP/comment_t11.txt"
expect_rc "T11 kaputtes JSON" 1
expect_out "T11 Fehlermeldung" "::error::[kotlin25-watchdog]"
expect_no_file "T11 kein Kommentar" "$TMP/comment_t11.txt"

# T12: bereit, aber kein Token und kein COMMENT_OUT -> Exit 1
run_watch "$FIX/codeql_issue_closed.json" "$FIX/codeql_pr_merged.json" "$FIX/release_2278.json" \
  "$FIX/hilt_meta_262.xml" "$FIX/pom_250.xml" "$FIX/comments_empty.json" ""
expect_rc "T12 fehlendes Token" 1
expect_out "T12 Token-Fehler" "GITHUB_TOKEN/GH_TOKEN missing"
expect_no_out "T12 kein falscher Erfolg" "COMMENT_POSTED"

echo ""
echo "▶ [kotlin25-upstream-test] Workflow-Vertrag W1-W8"

# W1: Datei + Trigger (Cron + Dispatch, kein push/pull_request)
if [ -s "$WF" ]; then ok "W1 Workflow vorhanden"; else bad "W1 Workflow fehlt"; fi
if grep -Fq "cron: '43 5 * * *'" "$WF"; then ok "W1 taeglicher Cron 05:43 UTC"; else bad "W1 Cron fehlt"; fi
if grep -Fq "workflow_dispatch:" "$WF"; then ok "W1 workflow_dispatch"; else bad "W1 workflow_dispatch fehlt"; fi
if grep -Eq '^[[:space:]]{2}(push|pull_request):' "$WF"; then
  bad "W1 Loop-Risiko: push/pull_request-Trigger"
else
  ok "W1 keine push/pull_request-Trigger"
fi

# W2: Minimalrechte (top-level leer, Job issues:write)
source "$ROOT/scripts/lib_workflow_yaml.sh"
if grep -Eq '^permissions:[[:space:]]*\{\}[[:space:]]*$' "$WF"; then ok "W2 permissions: {} top-level"; else bad "W2 top-level permissions fehlt"; fi
perms="$(wf_job_permissions "$WF" watch 2>/dev/null || true)"
if [ "$perms" = "issues=write" ]; then ok "W2 Job-Permissions exakt issues=write"; else bad "W2 Job-Permissions falsch: '$perms'"; fi

# W3: SHA-Pin + persist-credentials
if grep -Eq 'uses: actions/checkout@[0-9a-f]{40}' "$WF"; then ok "W3 checkout SHA-gepinnt"; else bad "W3 checkout-Pin fehlt"; fi
if grep -Fq 'persist-credentials: false' "$WF"; then ok "W3 persist-credentials false"; else bad "W3 persist-credentials false fehlt"; fi

# W4: Env-Verdrahtung ohne Input-Interpolation im run-Block
token_env="$(wf_step_env "$WF" watch "Check upstream readiness" "GITHUB_TOKEN" 2>/dev/null || true)"
if [ "$token_env" = '${{ secrets.GITHUB_TOKEN }}' ]; then ok "W4 GITHUB_TOKEN verdrahtet"; else bad "W4 GITHUB_TOKEN falsch: '$token_env'"; fi
track_env="$(wf_step_env "$WF" watch "Check upstream readiness" "KOTLIN25_TRACKING_ISSUE" 2>/dev/null || true)"
if [ "$track_env" = "605" ]; then ok "W4 Tracking-Issue 605 verdrahtet"; else bad "W4 Tracking-Issue falsch: '$track_env'"; fi
dry_env="$(wf_step_env "$WF" watch "Check upstream readiness" "KOTLIN25_DRY_RUN" 2>/dev/null || true)"
if [ "$dry_env" = '${{ inputs.dry_run }}' ]; then ok "W4 dry_run ueber Env verdrahtet"; else bad "W4 dry_run falsch: '$dry_env'"; fi
run_block="$(wf_step_run "$WF" watch "Check upstream readiness" 2>/dev/null || true)"
if printf '%s' "$run_block" | grep -qF "python3 scripts/check_kotlin25_upstream.py"; then
  ok "W4 Skriptaufruf im Step"
else
  bad "W4 Skriptaufruf fehlt"
fi
if [[ "$run_block" == *'${{'* ]]; then bad "W4 Input-Interpolation im run-Block"; else ok "W4 kein \${{ }} im run-Block"; fi

# W5: Skript-Konstanten passen zum Workflow
if grep -Fq 'DEFAULT_TRACKING_ISSUE = "605"' "$SCRIPT"; then ok "W5 Standard-Tracking 605 im Skript"; else bad "W5 Standard-Tracking 605 fehlt"; fi
if grep -Fq 'READY_MARKER = "<!-- vivid-kotlin25-upstream-ready -->"' "$SCRIPT"; then ok "W5 Ready-Marker im Skript"; else bad "W5 Ready-Marker fehlt"; fi

# W6: Doku nennt Tracking + Wächter
if [ -s "$DOC" ] && grep -Fq "#605" "$DOC" && grep -Fq "automation-kotlin25-watchdog.yml" "$DOC"; then
  ok "W6 Doku verlinkt Tracking und Workflow"
else
  bad "W6 Doku unvollstaendig"
fi

# W7: Gate- und CI-Verdrahtung
if grep -Fq 'scripts/test_kotlin25_upstream.sh' "$ROOT/scripts/pre-push.sh"; then ok "W7 Selbsttest im Pre-Push-Gate"; else bad "W7 Pre-Push-Verdrahtung fehlt"; fi
if grep -Fq 'scripts/test_kotlin25_upstream.sh' "$ROOT/.github/workflows/android-ci.yml"; then ok "W7 Selbsttest in CI"; else bad "W7 CI-Verdrahtung fehlt"; fi
if grep -Fq 'automation-kotlin25-watchdog.yml' "$ROOT/scripts/test_workflow_security.sh"; then ok "W7 Workflow in Workflow-Security-Liste"; else bad "W7 Workflow-Security-Liste fehlt"; fi

# W8: Keine Schreibwege ausser dem Kommentar (kein Push/PR im Skript)
if grep -Eq 'git push|gh pr create|pulls.*merge' "$SCRIPT"; then bad "W8 Schreibweg ausser Kommentar im Skript"; else ok "W8 Skript ist reiner Kommentar-Waechter"; fi

echo ""
if [ "$FAIL" -gt 0 ]; then
  echo "FAIL [kotlin25-upstream-test] $FAIL von $((PASS + FAIL)) Proben fehlgeschlagen."
  exit 1
fi
echo "OK [kotlin25-upstream-test] alle $PASS Proben gruen (T1-T12, W1-W8)."

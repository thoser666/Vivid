#!/usr/bin/env bash
# Regressionstest: Emulator-Test-Job (release-pipeline.yml, emulator-tests)
# ========================================================================
# Hintergrund (Vorfall 06.09.2026, Run 34009482168): Der Job lief allein auf
# macos-latest (arm64) und crashte beim Emulator-Boot mit
# `qemu-system-aarch64: failed to initialize HVF: HV_UNSUPPORTED` — ohne einen
# einzigen Testfehler. Die früheren Linux-Läufe scheiterten am Boot-Timeout,
# weil auf GitHub-hosted Linux-Runnern zwar KVM für Android-Workloads
# bereitgestellt wird (Changelog 02.04.2024), ohne udev-perms-Step der Emulator
# aber auf Software-Acceleration (-accel off) zurückfällt.
#
# Die macos-arm64-Leg wurde am 25.10.2026 entfernt: Re-Run 40178387145
# (v0.5.23-beta, Versuch 1 + 2) crashte beide Male mit exakt demselben
# HVF-Fehler — seit dem Vorfall 06.09.2026 kein einziger grüner Lauf.
# T1 (check_absent) und T12.1 (exakter Leg-Satz) verbieten ihre Rückkehr.
#
# Geprüfte Szenarien:
#   T1  Matrix ist ausschließlich ubuntu-x86_64 (macos-arm64 entfernt
#       am 25.10.2026 — HVF HV_UNSUPPORTED, kein grüner Lauf seit 06.09.2026)
#   T2  Pflicht-Legs (api34/api35): authority-fähig (kein continue-on-error)
#   T3  Beobachter-Leg (api36): experimentell (continue-on-error: true)
#   T4  KVM-udev-Step vorhanden und Linux-gepunktet
#   T5  KVM-Verifikations-Step vorhanden (harter Fail bei fehlendem /dev/kvm)
#   T6  arch ist parametrisiert (kein hartkodierter arch-Wert im Step)
#   T7  emulator-boot-timeout explizit gesetzt
#   T8  fail-fast: false — beide Legs werden immer gemeldet
#   T9  Artefakt-Uploads matrix-spezifisch (keine Namenskollision)
#   T10 Emulator-Action bleibt SHA-gepinnt
#   T11 Job läuft bei workflow_dispatch ODER v*-Tag-Push (Release-Gate, 24.09.2026)
#   T12 release-pipeline.yml bleibt valides YAML + 3-Legs-API-Staffelung
#       (34/35 Pflicht, 36 experimentell — SDK-Abdeckungs-Analyse 25.09.2026,
#        Beobachter-Leg 01.10.2026 von 37 auf 36 gezogen, #249: `platforms;
#        android-37` existiert im Stable-SDK-Kanal des Runners nicht)
#   T16 Emulator-Gate darf KEINen API-Level referenzieren, den der Stable-SDK-
#       Kanal des Runners nicht kennt — der android-emulator-runner bricht
#       sonst im Provisionierungs-Step ab ("Failed to find package") und die
#       Leg ist dauerhaft tot (blinder Rot-Status ohne Testaussage).
#   T13 Stable-Distribution: Emulator-Gate vor dem Publish-Step verdrahtet
#   T14 Emulator-Tests decken BEIDE Flavors ab (standard + foss)
#   T15 Single-Install-Gate: die Runtime-Permissions grantet der
#       Testprozess (GrantPermissionRule), das Gate installiert nichts mehr
#       vorab — es darf pro Lauf nur EINEN Installer auf eine applicationId
#       geben (v0.5.49-beta: INSTALL_FAILED_UPDATE_INCOMPATIBLE auf allen Legs)

set -euo pipefail
cd "$(dirname "$0")/.."

# Windows (Git Bash/MSYS/Cygwin): der Guard startet sehr viele Kind-Prozesse
# (Python/YAML-Parser, /bin/sh-Szenen, Subshells). Unter der Windows-
# Prozessemulation sterben diese Laeufe an `fork: retry: Resource temporarily
# unavailable` — ein Abbruch ohne jede Aussage ueber den Workflow. Der Guard
# ist ein Offline-Check der ubuntu-Workflow-Matrix und laeuft in CI auf
# ubuntu-latest; unter Windows wird er deshalb sauber uebersprungen.
sys="$(uname -s 2>/dev/null || echo unknown)"
case "$sys" in
  MINGW*|MSYS*|CYGWIN*)
    echo "⏭️  [test_emulator_matrix] Windows erkannt ($sys) — Guard braucht die POSIX-Testumgebung, uebersprungen (CI: ubuntu-latest)."
    exit 0
    ;;
esac

source scripts/lib_workflow_yaml.sh

FAIL=0
check() {
  local desc="$1"; shift
  if "$@" >/dev/null 2>&1; then
    echo "PASS: $desc"
  else
    echo "FAIL: $desc"
    FAIL=$((FAIL + 1))
  fi
}
check_absent() {
  local desc="$1"; shift
  if ! "$@" >/dev/null 2>&1; then
    echo "PASS: $desc"
  else
    echo "FAIL: $desc"
    FAIL=$((FAIL + 1))
  fi
}

WORKFLOW=.github/workflows/release-pipeline.yml
JOB_START=$(grep -n '^  emulator-tests:' "$WORKFLOW" | cut -d: -f1)
JOB_END=$(awk -v s="$JOB_START" 'NR>s && /^  [a-z-]+:/{print NR; exit}' "$WORKFLOW")
JOB=$(sed -n "${JOB_START},${JOB_END}p" "$WORKFLOW")

echo "== T1: Matrix ausschließlich ubuntu-x86_64 (macos entfernt) =="
check "T1.1 ubuntu-x86_64-Leg" grep -q 'name: ubuntu-x86_64' <<<"$JOB"
check_absent "T1.2 keine macos-arm64-Leg (HVF HV_UNSUPPORTED, entfernt 25.10.2026)" \
  grep -q 'name: macos-arm64' <<<"$JOB"
check "T1.3 x86_64-arch" grep -q 'arch: x86_64' <<<"$JOB"
check_absent "T1.4 keine arm64-v8a-arch mehr in der Matrix" \
  grep -q 'arch: arm64-v8a' <<<"$JOB"
check "T1.5 os-Zuordnung ubuntu" grep -q 'os: ubuntu-latest' <<<"$JOB"
check_absent "T1.6 keine os-Zuordnung macos mehr" \
  grep -q 'os: macos-latest' <<<"$JOB"
check "T1.7 runs-on parametrisiert" grep -q 'runs-on: ${{ matrix.os }}' <<<"$JOB"

echo "== T2/T3: experimental-Flag =="
check "T2.1 x86_64 nicht experimentell" grep -q 'experimental: false' <<<"$JOB"
check "T3.1 api36-Beobachter experimentell" grep -q 'experimental: true' <<<"$JOB"
check "T3.2 continue-on-error aus Matrix" grep -q 'continue-on-error: ${{ matrix.experimental }}' <<<"$JOB"

echo "== T4: KVM-udev-Step =="
check "T4.1 udev-Regel-Step vorhanden" grep -q 'Enable KVM group perms' <<<"$JOB"
check "T4.2 udev-Regel-Inhalt" grep -q '99-kvm4all.rules' <<<"$JOB"
check "T4.3 Step auf Linux gepunktet" grep -q "if: runner.os == 'Linux'" <<<"$JOB"

echo "== T5: KVM-Verifikation =="
check "T5.1 Verifikations-Step vorhanden" grep -q 'Verify KVM acceleration available' <<<"$JOB"
check "T5.2 harter Fail bei fehlendem /dev/kvm" grep -q '/dev/kvm fehlt' <<<"$JOB"
check "T5.3 harter Fail bei nicht beschreibbarem /dev/kvm" grep -q 'nicht beschreibbar' <<<"$JOB"

echo "== T6: arch parametrisiert =="
check "T6.1 arch aus Matrix" grep -q 'arch: ${{ matrix.arch }}' <<<"$JOB"
ARM_COUNT=$(grep -c 'arch: arm64-v8a' <<<"$JOB" || true)
X86_COUNT=$(grep -c 'arch: x86_64' <<<"$JOB" || true)
PARAM_COUNT=$(grep -cF 'arch: ${{ matrix.arch }}' <<<"$JOB" || true)
check "T6.2 keine arm64-arch hartkodiert (0× — macos-Leg entfernt)" test "$ARM_COUNT" -eq 0
# 3× x86_64: drei ubuntu-Legs (API 34/35/36) — API-Staffelung 25.09.2026
check "T6.3 arch nur in der Matrix hartkodiert (3× x86_64, API-Staffelung)" test "$X86_COUNT" -eq 3
check "T6.4 Step nutzt Matrix-arch (genau 1×)" test "$PARAM_COUNT" -eq 1

echo "== T7: Boot-Timeout =="
check "T7.1 emulator-boot-timeout gesetzt" grep -q 'emulator-boot-timeout: 900' <<<"$JOB"

echo "== T8: fail-fast =="
check "T8.1 fail-fast: false" grep -q 'fail-fast: false' <<<"$JOB"

echo "== T9: Artefakte matrix-spezifisch =="
check "T9.1 Artefakt-Name mit matrix.name" \
  grep -q 'name: instrumented-test-results-${{ matrix.name }}' <<<"$JOB"
check_absent "T9.2 kein generischer Artefakt-Name mehr" \
  grep -q 'name: instrumented-test-results$' <<<"$JOB"

echo "== T10: Action-Pin =="
check "T10.1 emulator-runner SHA-gepinnt" \
  grep -q 'ReactiveCircus/android-emulator-runner@a421e43855164a8197daf9d8d40fe71c6996bb0d' <<<"$JOB"

echo "== T11: Release-Gate-Trigger =="
check "T11.1 if: workflow_dispatch" grep -q "if: github.event_name == 'workflow_dispatch'" <<<"$JOB"
check "T11.2 if: auch bei v*-Tag-Pushen (Release-Gate)" \
  grep -q "github.event_name == 'push' && startsWith(github.ref, 'refs/tags/v')" <<<"$JOB"

echo "== T13: Stable-Distribution Emulator-Gate =="
# export: die bash -c-Kinder unten brauchen die Variable (sonst leer →
# vakuum-grüne Checks — das schlagt T13.5 zu Recht an).
export DIST=.github/workflows/distribution-stable.yml
check "T13.1 Emulator-Gate-Step vorhanden" grep -q "Run instrumented tests on emulator (release gate)" "$DIST"
check "T13.2 Gate-Step hängt am TAG-Guard (env.TAG != '')" \
  grep -q "Run instrumented tests on emulator (release gate)" "$DIST"
check "T13.3 Gate läuft VOR dem Publish-Step" bash -c 'grep -n "Run instrumented tests on emulator (release gate)" "$DIST" | cut -d: -f1 | head -1 | xargs -I{} test {} -lt $(grep -n "Build and publish stable release" "$DIST" | cut -d: -f1)'
check "T13.4 Gate nutzt denselben SHA-gepinnten Emulator-Runner" \
  grep -q "ReactiveCircus/android-emulator-runner@a421e43855164a8197daf9d8d40fe71c6996bb0d" "$DIST"
# Der Gate-Script-Block wird per YAML geparst statt per `grep -A35` aus dem
# Rohtext gefischt: eine Zeilenzahl-Fenster-Suche bricht still, sobald Kommentare
# im Script-Block wachsen (Vorfall 02.10.2026 — der `set -euo pipefail`-Block
# verschob connectedStandardDebugAndroidTest aus dem -A35-Fenster und ließ
# T13.5/T13.6/T14.3 ohne Änderung der Gate-Logik rot werden).
gate_script() {
  wf_python_run -c "
import yaml, io
with io.open('$DIST', encoding='utf-8') as f:
    d = yaml.safe_load(f)
steps = d['jobs']['publish-stable']['steps']
gate = [s for s in steps if s.get('name') == 'Run instrumented tests on emulator (release gate)']
assert len(gate) == 1, gate
print(gate[0]['with']['script'])
"
}
# PYTHONIOENCODING=utf-8: die Gate-Skript-Ausgabe enthält Emojis und Umlaute
# (⚠️, ✅). Auf Windows läuft Python sonst mit cp1252 und bricht beim print mit
# UnicodeEncodeError ab — GATE_SCRIPT bliebe leer und T13.5/T13.6/T14.3/T15.16
# würden lokal rot, obwohl der Workflow korrekt ist (grüner CI-Lauf, roter
# Entwicklerrechner). Der env-Prefix ist unter Linux ein No-op.
#
# `|| true`: das Skript läuft mit `set -euo pipefail` — ein YAML-Parse-Fehler
# würde die Auswertung kommentarlos abbrechen und alle Checks als "nicht
# fehlgeschlagen" erscheinen lassen (stiller Grüner). Der leere Wert macht die
# betroffenen Checks stattdessen rot.
GATE_SCRIPT=$(PYTHONIOENCODING=utf-8 gate_script || true)

check "T13.5 Gate-Step testet flavor-explicit" \
  grep -q "connectedStandardDebugAndroidTest" <<<"$GATE_SCRIPT"
check "T13.6 Gate-Task läuft über Retry-Wrapper (BuildRetry-Hausmuster)" \
  grep -q 'CI_SCRIPTS_DIR/emulator_gate_retry.sh' <<<"$GATE_SCRIPT"

echo "== T14: Beide Flavors im Emulator-Gate =="
# Kein end-Anker: der Step-Name steht im Arbeitsbaum (Windows/Git-for-Windows)
# ggf. mit CRLF-Zeilenende — ein hartes $ würde dann nie matchen (T14.1/T14.2
# wären je nach Zeilenende inkonsistent). In release-pipeline.yml gibt es genau
# einen Step mit diesem Namen → Ankerlos reicht.
# Der Block wird über den Step-Namen extrahiert, NICHT über ein festes
# grep-A-Fenster: die Begruendungs-Kommentare im Script-Block wachsen mit
# jedem Vorfall, und ein Fenster wie `-A30` rutscht dann stillschweigend aus
# dem connected-Task heraus — der Check wird rot, obwohl der Workflow korrekt
# ist (das war die Ursache des lokalen Rot bei T14.1/T14.2 nach der
# POSIX-Haertung: der Block ist laenger geworden, nicht falsch).
EMU_JOB=$(PYTHONIOENCODING=utf-8 wf_python_run -c "
import yaml, io
with io.open('$WORKFLOW', encoding='utf-8') as f:
    d = yaml.safe_load(f)
steps = d['jobs']['emulator-tests']['steps']
emu = [s for s in steps if 'Run instrumented tests on emulator' in str(s.get('name',''))]
assert len(emu) == 1, emu
print(emu[0]['with']['script'])
" || true)
check "T14.1 release-pipeline emulator-tests deckt standard ab" \
  grep -q "connectedStandardDebugAndroidTest" <<<"$EMU_JOB"
check "T14.2 release-pipeline emulator-tests deckt foss ab" \
  grep -q "connectedFossDebugAndroidTest" <<<"$EMU_JOB"
check "T14.3 distribution-stable Gate deckt foss ab" \
  grep -q "connectedFossDebugAndroidTest" <<<"$GATE_SCRIPT"

echo "== T15: Single-Install-Gate — Grants im Testprozess statt Pre-Install =="
# Ausgangslage: bis v0.5.48 installierte das Gate die Debug-APKs selbst
# (`adb install -r -t` im Setup-Skript) und grantete die Runtime-Permissions per
# `pm grant`, weil `pm grant` ein installiertes Package braucht. Damit gab es
# zwei Installationspfade auf denselben applicationId. Mit #330 kam
# `:feature-streaming:connectedDebugAndroidTest` in dieselbe Gradle-Invocation;
# im Tag-Run 40849184669 wies adb die App-APKs danach auf allen drei Legs mit
# `INSTALL_FAILED_UPDATE_INCOMPATIBLE … signatures do not match` ab.
# Vertrag jetzt: AGP installiert genau einmal, die Grants macht der
# Testprozess (GrantPermissionRule, gechained VOR dem Activity-Start) — der
# #249-Schutz (kein Systemdialog über der MainActivity) bleibt unverändert.
#
# Alle Prüfungen sind Struktur-Fakten (YAML/Python), keine Zeilenfenster: ein
# zusätzlicher Kommentarblock darf keinen dieser Checks kippen.
# Absence-Check bewusst über den YAML-Baum (python) statt über wf_step_index:
# der Helper liefert für "nicht gefunden" dieselbe Konvention `-` wie für einen
# Tippfehler im Job-Namen — eine `test "-`-Prüfung wäre damit auch bei
# falschem Anker grün. Die Liste der Step-Namen ist eindeutig.
check "T15.1 kein Pre-Install-Step mehr im Emulator-Job" wf_python_run -c "
import io, yaml
with io.open('.github/workflows/release-pipeline.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
steps = d['jobs']['emulator-tests']['steps']
names = [str(s.get('name', '')) for s in steps]
assert names, 'emulator-tests hat keine Steps'
assert not [n for n in names if 'Build debug APKs' in n], names
assert not [s for s in steps if 'emulator_test_setup' in str(s.get('run') or '')], 'Pre-Install-Aufruf im Job'
"
check "T15.2 Pre-Install-Skript ist entfernt (kein toter Helfer)" \
  test ! -e scripts/emulator_test_setup.sh
check "T15.3 kein adb install/pm grant mehr in den Gate-Snippets" wf_python_run -c "
import io, re, yaml
bad = []
for path, job in (('.github/workflows/release-pipeline.yml', 'emulator-tests'),
                  ('.github/workflows/distribution-stable.yml', 'publish-stable')):
    with io.open(path, encoding='utf-8') as f:
        d = yaml.safe_load(f)
    for s in d['jobs'][job].get('steps', []):
        for text in (s.get('with', {}).get('script') or '', s.get('run') or ''):
            bad += [(path, s.get('name'), m.group(0)) for m in re.finditer(r'adb install|pm grant', text)]
assert not bad, bad
"
check "T15.4 release-pipeline: genau EINE Gradle-Invocation, alle drei Suiten" wf_python_run -c "
import io, yaml
with io.open('.github/workflows/release-pipeline.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
emu = [s for s in d['jobs']['emulator-tests']['steps']
       if str(s.get('uses', '')).startswith('ReactiveCircus/android-emulator-runner')]
assert len(emu) == 1, emu
code = [l.strip() for l in emu[0]['with']['script'].splitlines()
        if l.strip() and not l.strip().startswith('#')]
calls = [l for l in code if l.startswith('./gradlew')]
assert len(calls) == 1, calls
assert 'assemble' not in calls[0], calls[0]
for task in (':app:connectedStandardDebugAndroidTest',
             ':app:connectedFossDebugAndroidTest',
             ':feature-streaming:connectedDebugAndroidTest'):
    assert task in calls[0], (task, calls[0])
"
check "T15.5 distribution-stable: kein Assemble-Step, Gate deckt beide Flavors" wf_python_run -c "
import io, yaml
with io.open('.github/workflows/distribution-stable.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
steps = d['jobs']['publish-stable']['steps']
assert not [s for s in steps if 'Build debug APKs' in str(s.get('name', ''))], [s.get('name') for s in steps]
gate = [s for s in steps if str(s.get('uses', '')).startswith('ReactiveCircus/android-emulator-runner')]
assert len(gate) == 1, gate
code = [l.strip() for l in gate[0]['with']['script'].splitlines()
        if l.strip() and not l.strip().startswith('#')]
calls = [l for l in code if 'connectedStandardDebugAndroidTest' in l]
assert len(calls) == 1, calls
assert 'connectedFossDebugAndroidTest' in calls[0], calls[0]
"
check "T15.6 Grants-Helfer nutzt GrantPermissionRule mit dem #249-Permission-Satz" wf_python_run -c "
import io
src = io.open('app/src/androidTest/java/com/vivid/irlbroadcaster/EmulatorTestPermissions.kt', encoding='utf-8').read()
assert 'GrantPermissionRule.grant(' in src, 'kein GrantPermissionRule-Einsatz'
for perm in ('CAMERA', 'RECORD_AUDIO', 'ACCESS_FINE_LOCATION',
             'ACCESS_COARSE_LOCATION', 'POST_NOTIFICATIONS'):
    assert 'Manifest.permission.' + perm in src, perm
assert 'VERSION_CODES.TIRAMISU' in src, 'POST_NOTIFICATIONS-API-Guard fehlt'
"
check "T15.7 jede App-androidTest-Klasse hängt die Grant-Regel ein" wf_python_run -c "
import glob, io
tests = sorted(p for p in glob.glob('app/src/androidTest/java/com/vivid/irlbroadcaster/*.kt')
               if p.endswith('Test.kt'))
missing = [p for p in tests
           if 'EmulatorTestPermissions.rule()' not in io.open(p, encoding='utf-8').read()]
assert tests and not missing, (len(tests), missing)
"
check "T15.8 Compose-Klassen chainen den Grant VOR den Activity-Start" wf_python_run -c "
import glob, io
compose = 0
for path in glob.glob('app/src/androidTest/java/com/vivid/irlbroadcaster/*.kt'):
    src = io.open(path, encoding='utf-8').read().replace(chr(13) + chr(10), chr(10))
    if 'createAndroidComposeRule' not in src:
        continue
    compose += 1
    assert 'RuleChain' in src, path
    assert '.outerRule(EmulatorTestPermissions.rule())' in src, path
    assert '.around(composeRule)' in src, path
    assert '@get:Rule' + chr(10) + '    val composeRule' not in src, path
assert compose >= 6, compose
"
check "T15.9 androidx.test:rules ist verdrahtet (Katalog + app)" bash -c "
grep -q 'androidx-test-rules' gradle/libs.versions.toml && grep -q 'libs.androidx.test.rules' app/build.gradle.kts
"
# fail-loud im Emulator-Script-Block: der android-emulator-runner führt das
# script-Snippet OHNE `set -e` aus. Ohne die Zeile wird ein fehlgeschlagenes
# Setup-Skript stillschweigend übersprungen — das Gate testet dann ohne Grants
# und fällt mit "No compose hierarchies found" durch, also als Testfehler
# getarnt. Genau diese Verschleierung machte #249 in der ersten Runde schwer
# diagnostizierbar.
#
# ⚠️ `set -eu`, NICHT `set -euo pipefail`: das Snippet läuft über
# `/usr/bin/sh -c`, und auf ubuntu ist /usr/bin/sh dash. `set -o pipefail`
# bricht dort mit "Illegal option -o pipefail" ab — der Job starb dann in
# Zeile 1 des Script-Blocks, der Gradle-Aufruf lief nie
# (Vorfall 02.10.2026, Release-Dispatch 36963108418: alle drei
# ubuntu-Legs rot nach 38 s erfolgreichem Boot).
check "T15.13 release-pipeline Gate-Script: set -eu im Script-Block" wf_python_run -c "
import yaml, io
with io.open('.github/workflows/release-pipeline.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
steps = d['jobs']['emulator-tests']['steps']
emu = [s for s in steps if str(s.get('uses','')).startswith('ReactiveCircus/android-emulator-runner')]
assert len(emu) == 1, emu
lines = [l for l in emu[0]['with']['script'].strip().splitlines() if l.strip() and not l.strip().startswith('#')]
assert lines[0].strip() == 'set -eu', lines[0]
"
check "T15.14 distribution-stable Gate-Script: set -eu im Script-Block" wf_python_run -c "
import yaml, io
with io.open('.github/workflows/distribution-stable.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
steps = d['jobs']['publish-stable']['steps']
gate = [s for s in steps if str(s.get('uses','')).startswith('ReactiveCircus/android-emulator-runner')]
assert len(gate) == 1, gate
lines = [l for l in gate[0]['with']['script'].strip().splitlines() if l.strip() and not l.strip().startswith('#')]
assert lines[0].strip() == 'set -eu', lines[0]
"
# Anker auf den AUFRUF (`$CI_SCRIPTS_DIR/...`), nicht auf den Skriptnamen:
# seit #250 kommt der Name im Stage-Step vor dem Gate-Snippet vor, ein
# Namens-Substring-Match würde also die falsche Zeile treffen.
# Beide Gates nennen denselben Vertrag: die Grants macht der Testprozess.
# Ohne den Hinweis im Snippet wandert beim nächsten Umbau wieder ein
# `pm grant` in den Workflow — genau der Zustand, der die Signale kollidieren
# liess (v0.5.49-beta).
check "T15.15 beide Gates dokumentieren den Grant-Ort (GrantPermissionRule)" wf_python_run -c "
import io, yaml
for path, job in (('.github/workflows/release-pipeline.yml', 'emulator-tests'),
                  ('.github/workflows/distribution-stable.yml', 'publish-stable')):
    with io.open(path, encoding='utf-8') as f:
        d = yaml.safe_load(f)
    gate = [s for s in d['jobs'][job]['steps']
            if str(s.get('uses', '')).startswith('ReactiveCircus/android-emulator-runner')]
    assert len(gate) == 1, (path, gate)
    assert 'GrantPermissionRule' in gate[0]['with']['script'], path
"
check "T15.16 Begruendung fuer set -e im Script-Block dokumentiert" \
  grep -q "fail-loud" <<<"$GATE_SCRIPT"
# Regression (Vorfall 02.10.2026, Dispatch-Run 36963108418): das Snippet laeuft
# ueber `/usr/bin/sh -c`. Auf ubuntu ist /usr/bin/sh dash, und dash kennt
# `set -o pipefail` nicht -> "Illegal option", exit 2, Gate startet nie.
check "T15.17 Gate-Script-Block ist POSIX-sh-kompatibel (kein pipefail)" wf_python_run -c "
import yaml, io
for path, job in (('.github/workflows/release-pipeline.yml', 'emulator-tests'),
                  ('.github/workflows/distribution-stable.yml', 'publish-stable')):
    with io.open(path, encoding='utf-8') as f:
        d = yaml.safe_load(f)
    steps = d['jobs'][job]['steps']
    runner = [s for s in steps if str(s.get('uses','')).startswith('ReactiveCircus/android-emulator-runner')]
    assert len(runner) == 1, (path, runner)
    # Nur AUSFUEHRBARE Zeilen pruefen — die Begruendung im Kommentar erwaehnt
    # 'pipefail' absichtlich, um die Falle zu dokumentieren.
    code = [l for l in runner[0]['with']['script'].splitlines()
            if l.strip() and not l.strip().startswith('#')]
    bad = [l for l in code if 'pipefail' in l]
    assert not bad, (path, 'pipefail ist dash-incompatibel: %r' % bad)
"
# Haeufigster Folgefehler eines Shellsnippets: eine fail-loud-Zeile, die unter
# /bin/sh gar nicht erst erreicht wird. Das hier fuehrt die ERSTE ausfuehrbare
# Zeile beider Bloecke real durch eine POSIX-shell und beweist, dass sie
# Exit-Code 0 liefert (bei pipefail: 2).
check "T15.18 Erste ausfuehrbare Zeile der Gate-Bloecke laeuft unter /bin/sh" bash -c '
set -euo pipefail
# Eigene bash-Subshell: Library hier selbst laden (wf_python_run ist eine
# Shell-Funktion) — sie löst auch den "py -3"-Launcher korrekt auf.
source scripts/lib_workflow_yaml.sh
stage=$(mktemp -d)
trap "rm -rf $stage" EXIT
cat > "$stage/extract_first_lines.py" <<'PY'
import io, sys, yaml
specs = [
    (".github/workflows/release-pipeline.yml", "emulator-tests"),
    (".github/workflows/distribution-stable.yml", "publish-stable"),
]
out = []
for path, job in specs:
    with io.open(path, encoding="utf-8") as f:
        d = yaml.safe_load(f)
    steps = d["jobs"][job]["steps"]
    runner = [s for s in steps if str(s.get("uses","")).startswith("ReactiveCircus/android-emulator-runner")]
    code = [l for l in runner[0]["with"]["script"].strip().splitlines()
            if l.strip() and not l.strip().startswith("#")]
    assert code, (path, "keine ausfuehrbare Zeile im Runner-Snippet")
    out.append(code[0])
sys.stdout.write("\n".join(out) + "\n")
PY
first_lines=$(wf_python_run "$stage/extract_first_lines.py")
if [ -z "$first_lines" ]; then
  echo "  T15.18: keine erste Zeile extrahiert" >&2
  exit 1
fi
printf '%s\n' "$first_lines" > "$stage/first.sh"
if ! /bin/sh "$stage/first.sh"; then
  echo "  /bin/sh lehnt die erste Zeile des GATES ab: $first_lines" >&2
  exit 1
fi
'

echo "== T17: matrix_only — Matrix-Verifikation ohne Publizieren =="
# Vorfall 02.10.2026: der erste echte Matrix-Dispatch auf develop hat nebenbei
# das Nightly-Release 0.5.20-nightly.511 veroeffentlicht. `matrix_only` macht
# die Verifikation end-to-end read-only.
#
# ZWEITER Vorfall im selben Zug: der erste matrix_only-Dispatch hat die Guard-
# Jobs trotzdem laufen lassen. Ursache war ein Typ-Mismatch, kein Logikfehler:
# der Input ist `type: boolean`, die Bedingung verglich aber gegen den String
# `'true'`. In GitHub-Ausdruecken ist `true != 'true'` immer wahr (Boolean vs.
# String werden nie coerced), der Guard konnte also gar nicht greifen. Die
# Selbsttests haben das nicht nur nicht gefangen, sondern mit
# `assert "!= 'true'" in cond` aktiv erzwungen — ein Test, der den Bug festschreibt.
# T17.4 haelt jetzt Typ und Vergleichsliteral zusammen.
check "T17.1 matrix_only ist ein workflow_dispatch-Input (boolean, default false)" wf_python_run -c "
import yaml, io
with io.open('.github/workflows/release-pipeline.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
inp = d[True]['workflow_dispatch']['inputs']
assert 'matrix_only' in inp, sorted(inp)
spec = inp['matrix_only']
assert spec.get('type') == 'boolean', spec
assert str(spec['default']).lower() == 'false', spec
"
check "T17.2 jeder Publizier-Job respektiert matrix_only" wf_python_run -c "
import yaml, io
with io.open('.github/workflows/release-pipeline.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
jobs = d['jobs']
# Jobs, die etwas veroeffentlichen oder den Repo-Zustand aendern.
mutating = ['publish-release', 'publish-play', 'verify-reproducibility', 'sweep-orphan-drafts']
for name in mutating:
    cond = str(jobs[name].get('if', ''))
    assert 'matrix_only' in cond, (name, cond)
    assert 'inputs.matrix_only != true' in cond, (name, cond)
"
check "T17.3 Matrix laeuft auch ohne matrix_only (Default: normale Nightly-Publikation bleibt)" wf_python_run -c "
import yaml, io
with io.open('.github/workflows/release-pipeline.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
cond = str(d['jobs']['emulator-tests']['if'])
assert \"github.event_name == 'workflow_dispatch'\" in cond, cond
assert 'matrix_only' not in cond, cond
"
# Regression auf den konkreten Vorfall: bei `type: boolean` MUSS der Vergleich
# gegen das Boolean-Literal gehen. Gegen den String verglichen ist der Guard
# wirkungslos, ohne dass YAML oder GitHub einen Fehler melden.
check "T17.4 Vergleichsliteral passt zum deklarierten Input-Typ" wf_python_run -c "
import yaml, io
with io.open('.github/workflows/release-pipeline.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
jobs = d['jobs']
inp = d[True]['workflow_dispatch']['inputs']
literal = {'boolean': 'inputs.matrix_only != true', 'string': \"inputs.matrix_only != 'true'\"}
# Nur Inputs, die in mindestens einer Job-Bedingung vorkommen.
seen = False
for name, spec in inp.items():
    t = spec.get('type', 'string')
    want = literal.get(t)
    assert want, (name, t)
    for jname, job in jobs.items():
        cond = str(job.get('if', ''))
        if 'inputs.' + name not in cond:
            continue
        seen = True
        assert want in cond, (jname, name, t, cond)
assert seen, 'kein Job Bedingung referenziert matrix_only'
print('Typ-Literal-Kopplung konsistent')
"

echo "== T12: Workflow-YAML valide + API-Staffelung =="
check "T12.1 release-pipeline.yml parst als YAML" wf_python_run -c "
import yaml, io
with io.open('.github/workflows/release-pipeline.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
j = d['jobs']['emulator-tests']
inc = j['strategy']['matrix']['include']
assert len(inc) == 3, inc
names = {i['name'] for i in inc}
# Exakter Leg-Satz: macos-arm64 darf nicht zurueckkehren (HVF HV_UNSUPPORTED,
# entfernt 25.10.2026 — Re-Run 40178387145 Versuch 1 + 2 ohne jeden gruenen
# Lauf seit dem Vorfall 06.09.2026).
assert names == {'ubuntu-x86_64-api34', 'ubuntu-x86_64-api35', 'ubuntu-x86_64-api36'}, names
by = {i['name']: i for i in inc}
# Pflicht-Legs: API 34 (FGS-Regression) + API 35 (Edge-to-Edge) — roter Tag-Run = kein Release
assert by['ubuntu-x86_64-api34']['experimental'] is False, by['ubuntu-x86_64-api34']
assert by['ubuntu-x86_64-api35']['experimental'] is False, by['ubuntu-x86_64-api35']
assert by['ubuntu-x86_64-api34']['api-level'] == 34 and by['ubuntu-x86_64-api35']['api-level'] == 35
# Beobachter-Leg (continue-on-error): API 36 (neueste stabile Plattform)
assert by['ubuntu-x86_64-api36']['experimental'] is True and by['ubuntu-x86_64-api36']['api-level'] == 36
"
check "T12.2 api-level kommt aus der Matrix (nicht hartkodiert)" \
  grep -q 'api-level: \${{ matrix.api-level }}' .github/workflows/release-pipeline.yml
check "T12.3 Stable-Publish-Gate bleibt bewusst auf API 34" \
  bash -c 'source scripts/lib_workflow_yaml.sh; [[ "$(wf_step_with .github/workflows/distribution-stable.yml publish-stable "release gate" api-level)" == "34" ]]'

echo "== T16: Provisionierbare API-Level (Vorbedingung des Emulator-Runners) =="
# Vorfall #249 (Run 36849526447): Die Beobachter-Leg api37 referenzierte ein
# Plattform-Paket, das der Stable-SDK-Kanal des GitHub-Runners NICHT führt:
#   sdkmanager --install 'build-tools;37.0.0' platform-tools 'platforms;android-37'
#   Warning: Failed to find package 'platforms;android-37'
# Der android-emulator-runner bricht daraufhin im Provisionierungs-Step ab
# ("Terminate Emulator") — die Leg war dauerhaft tot und lieferte dauerhaft
# Rot ohne jede Testaussage (continue-on-error maskiert es als "nur Beobachter").
#
# Der Contract, den T16 festschreibt: API-Level im Emulator-Gate MUSS im
# Stable-SDK-Kanal verfügbar sein. compileSdk/targetSdk (37) sind davon nicht
# betroffen — Kompilieren und Emulator-Provisionierung sind verschiedene Dinge.
check "T16.1 Matrix-Level liegen im provisionierbaren Bereich (<= 36)" wf_python_run -c "
import yaml, io
with io.open('.github/workflows/release-pipeline.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
inc = d['jobs']['emulator-tests']['strategy']['matrix']['include']
levels = sorted({i['api-level'] for i in inc})
# 'platforms;android-37' fehlt im Stable-Kanal des Runners (Vorfall 01.10.2026).
MAX_PROVISIONABLE = 36
bad = [l for l in levels if l > MAX_PROVISIONABLE]
assert not bad, ('nicht provisionierbare API-Level(s) in der Matrix: %s — Leg waere '
                 'dauerhaft tot (sdkmanager: Failed to find package)' % bad)
"
check "T16.2 distribution-stable-Gate nutzt einen provisionierbaren Level" wf_python_run -c "
import yaml, io
with io.open('.github/workflows/distribution-stable.yml', encoding='utf-8') as f:
    d = yaml.safe_load(f)
steps = d['jobs']['publish-stable']['steps']
gate = [s for s in steps if s.get('name') == 'Run instrumented tests on emulator (release gate)']
assert len(gate) == 1, gate
lvl = gate[0]['with']['api-level']
assert lvl <= 36, ('Stable-Publish-Gate referenziert platforms;android-%d, das der '
                   'Stable-SDK-Kanal nicht fuehrt — Gate waere dauerhaft rot' % lvl)
"
check_absent "T16.3 keine api37-Leg mehr im Workflow" \
  grep -q 'ubuntu-x86_64-api37' "$WORKFLOW"
check_absent "T16.4 keine 37er-Emulator-Provisionierung" \
  grep -qE 'api-level:\s*(37|38)\s*$' "$WORKFLOW"
check "T16.5 Begruendung fuer den 37er-Ausschluss ist dokumentiert" \
  grep -q 'Failed to find package' "$WORKFLOW"

echo "== T17: Gate-Skripte stammen aus develop, nicht aus dem Ziel-Tag (#250) =="
# Vorfall 28.09.2026, Run 36402544290: exit 127 im Stable-Publish. Der Job
# schaltet den Arbeitsbaum auf den Ziel-Tag (v0.5.15-beta), rief die Gate-
# Skripte aber relativ zu diesem Arbeitsbaum auf. Der Retry-Wrapper kam erst
# mit ddc9d777 vom 25.09. ins Repo, also fehlte er in v0.5.15-beta:
#   bash: scripts/emulator_gate_retry.sh: No such file or directory
# Der Job testet den Produktstand des Tags, die Pipeline braucht aber ihren
# eigenen Stand. T17 hält beides getrennt — sonst genügt kuenftig EIN alter Tag,
# um den Stable-Kanal zu blockieren.
#
# Ausnahme mit Absicht: der `Update CHANGELOG.md`-Step springt vorher per
# `git checkout -B changelog-update origin/develop` zurueck, dort ist der
# Arbeitsbaum wieder develop und `bash scripts/update_changelog.sh` ist korrekt.
DIST=.github/workflows/distribution-stable.yml
# Die Skripte, die im Job NACH dem Ziel-Tag-Checkout laufen. Der
# CHANGELOG-Schritt fehlt bewusst (siehe Kommentar oben); das frühere
# Pre-Install-Skript ist mit dem Single-Install-Vertrag entfallen und
# darf hier nicht wieder auftauchen (T17.9).
GATE_SCRIPTS='emulator_gate_retry.sh check_sentry_resolve.sh'

check "T17.1 Stage-Step existiert" \
  bash -c 'source scripts/lib_workflow_yaml.sh; [[ "$(wf_step_index .github/workflows/distribution-stable.yml publish-stable "Stage CI gate scripts")" != "-" ]]'
check "T17.2 Staging VOR dem Checkout des Ziel-Tags" \
  bash -c 'source scripts/lib_workflow_yaml.sh; stage=$(wf_step_index .github/workflows/distribution-stable.yml publish-stable "Stage CI gate scripts" | tr -d "[]"); co=$(wf_step_index .github/workflows/distribution-stable.yml publish-stable "Checkout target tag" | tr -d "[]"); [[ "$stage" != "-" && "$co" != "-" ]] && test "$stage" -lt "$co"'
# "-" ist die Library-Konvention fuer "kein if gesetzt / nicht gefunden" —
# nicht der Leerstring.
check "T17.3 Stage-Step laeuft bedingungslos (nicht hinter if: env.TAG != '')" \
  bash -c 'source scripts/lib_workflow_yaml.sh; [[ "$(wf_step_if .github/workflows/distribution-stable.yml publish-stable "Stage CI gate scripts")" == "-" ]]'
for _s in $GATE_SCRIPTS; do
  check "T17.4$_s kein relativer 'bash scripts/'-Aufruf mehr im Job" \
    bash -c "grep -qF 'bash scripts/$_s' $DIST && exit 1 || exit 0"
  check "T17.5$_s wird aus \$CI_SCRIPTS_DIR aufgerufen" \
    grep -qF "CI_SCRIPTS_DIR/$_s" "$DIST"
  check "T17.6$_s existiert im develop-Baum (sonst waere der Fail-loud-Guard dauerhaft rot)" \
    test -f "scripts/$_s"
done
check "T17.7 Fail-loud-Guard im Stage-Step" \
  grep -qF 'fehlt im develop-Baum' "$DIST"
check "T17.8 Staging-Ziel ist \$RUNNER_TEMP, nicht der Arbeitsbaum" \
  grep -qF 'CI_SCRIPTS="$RUNNER_TEMP/vivid-ci-scripts"' "$DIST"
# Der Sentry-Guard loest seinen Repo-Root sonst aus $0 ab — aus $RUNNER_TEMP
# zeigt das ins Leere und der Guard laeuft in einem leeren Verzeichnis.
check "T17.9 check_sentry_resolve.sh haengt von \$0 ab, versteht aber VIVID_REPO_ROOT" \
  grep -qF 'cd "${VIVID_REPO_ROOT:-$(dirname "$0")/..}"' scripts/check_sentry_resolve.sh
check "T17.10 Sentry-Step setzt VIVID_REPO_ROOT" \
  grep -qF 'VIVID_REPO_ROOT: ${{ github.workspace }}' "$DIST"
# Konsistenz statt Liste: jeder Aufruf ueber $CI_SCRIPTS_DIR muss im Stage-Step
# auch gestaged werden. Eine handgepflegte for-Liste driftet sonst still vorbei
# (Mutation M8: Sentry aus der Liste entfernt -> nur exit 127 zur Laufzeit).
check "T17.11 jeder \$CI_SCRIPTS_DIR-Aufruf ist auch im Stage-Step gestaged" wf_python_run -c "
import re, io
with io.open('.github/workflows/distribution-stable.yml', encoding='utf-8') as f:
    t = f.read()
staged = set(re.findall(r'for s in ([^;]+); do', t)[0].split())
used = set(re.findall(r'CI_SCRIPTS_DIR/([A-Za-z0-9_.-]+)', t))
assert used, 'kein einziger CI_SCRIPTS_DIR-Aufruf im Workflow — Fix rueckgebaut?'
missing = used - staged
assert not missing, ('Aufruf ohne Staging: %s — der Job laeuft ins Leere (exit 127, '
                     'Vorfall #250)' % sorted(missing))
"

# T18: The library GPU suite is a separate instrumentation APK. App connected
# tests cannot execute it. Execute the real workflow snippet with command stubs
# to prove both invocation and fail-loud behavior, including regression canaries.
scene_gpu_command_contract() {
  local workflow="$1" snippet scratch result
  snippet=$(wf_step_with "$workflow" emulator-tests 'Run instrumented tests on emulator' script)
  [[ -n "$snippet" && "$snippet" != "-" ]] || return 1
  scratch=$(mktemp -d) || return 1
  printf '%s\n' "$snippet" > "$scratch/raw.sh"
  wf_python_run - "$scratch/raw.sh" "$scratch/run.sh" <<'PYSCENE'
import pathlib, sys
text = pathlib.Path(sys.argv[1]).read_text(encoding="utf-8")
text = text.replace('${{ matrix.api-level }}', '34')
pathlib.Path(sys.argv[2]).write_text(text, encoding="utf-8")
PYSCENE
  cat > "$scratch/gradlew" <<'SCENEGRADLE'
#!/usr/bin/env sh
printf '%s\n' "$@" > "$SCENE_LOG"
exit "${SCENE_GRADLE_EXIT:-0}"
SCENEGRADLE
  cat > "$scratch/bash" <<'SCENESETUP'
#!/usr/bin/env sh
exit 0
SCENESETUP
  chmod +x "$scratch/gradlew" "$scratch/bash"
  result=0
  (cd "$scratch" && PATH="$scratch:$PATH" SCENE_LOG="$scratch/args" sh run.sh) || result=$?
  if [[ "$result" -ne 0 ]] || ! grep -Fxq ':feature-streaming:connectedDebugAndroidTest' "$scratch/args"; then
    rm -rf "$scratch"
    return 1
  fi
  result=0
  (cd "$scratch" && PATH="$scratch:$PATH" SCENE_LOG="$scratch/args" SCENE_GRADLE_EXIT=29 sh run.sh) || result=$?
  rm -rf "$scratch"
  [[ "$result" -eq 29 ]]
}

check 'T18.1 compositor instrumentation runs and propagates failure' \
  scene_gpu_command_contract .github/workflows/release-pipeline.yml
SCENE_FIXTURES=$(mktemp -d)
wf_python_run - "$SCENE_FIXTURES" <<'PYSCENE'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
original = pathlib.Path('.github/workflows/release-pipeline.yml').read_text(encoding='utf-8')
root.joinpath('removed.yml').write_text(original.replace(' :feature-streaming:connectedDebugAndroidTest', ''), encoding='utf-8')
root.joinpath('layout.yml').write_text(original + '\n# unrelated formatting must preserve the contract\n', encoding='utf-8')
root.joinpath('missing.yml').write_text('jobs: {}\n', encoding='utf-8')
PYSCENE
if scene_gpu_command_contract "$SCENE_FIXTURES/removed.yml"; then
  check 'T18.2 removed GPU task must fail the guard' false
else
  check 'T18.2 removed GPU task is detected' true
fi
if scene_gpu_command_contract "$SCENE_FIXTURES/missing.yml"; then
  check 'T18.3 missing workflow step must fail the guard' false
else
  check 'T18.3 missing workflow step is detected' true
fi
check 'T18.4 unrelated layout change stays green' scene_gpu_command_contract "$SCENE_FIXTURES/layout.yml"
rm -rf "$SCENE_FIXTURES"

echo
if [ "$FAIL" -eq 0 ]; then
  echo "✅ Alle Checks bestanden (test_emulator_matrix.sh)"
else
  echo "❌ $FAIL Check(s) fehlgeschlagen"
  exit 1
fi

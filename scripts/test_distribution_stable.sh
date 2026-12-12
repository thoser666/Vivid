#!/usr/bin/env bash
# Regressionstest: wöchentliche Stable-Distribution (distribution-stable.yml).
#
# Vertrag (docs/distribution.md, seit 10.09.2026):
#   - Stable-GitHub-Releases erscheinen NUR wöchentlich (Mo 03:00 UTC) oder
#     manuell per workflow_dispatch — NIEMALS bei push/tag/release-Ereignissen.
#   - Nightly (täglich) läuft UNVERÄNDERT in release-pipeline.yml.
#   - Der Job wählt die neueste NICHT vollständig verteilte v*-Version, baut
#     sie mit `release_github tag:"$TAG"` (beide Flavor-APKs + SHA256SUMS),
#     signiert die SHA256SUMS.txt keyless per sigstore/cosign (id-token: write,
#     .bundle als Release-Asset — Completeness = 4 Assets) und spiegelt
#     danach CHANGELOG.md (GH_TOKEN-Ereignisse feuern kein release:published —
#     Update läuft inline, wie in release-pipeline.yml).
#   - Sind alle Versionen vollständig verteilt, endet der Lauf sauber (exit 0).
#   - deploy-fdroid.yml feuert seitdem auf wöchentlichem Schedule + Manuell,
#     KEIN release:published mehr; das Repo lädt nur den Standard-Flavor
#     (app-standard-release.apk), sonst doppelte versionCodes im Repo.
#
# Läuft im CI (release-pipeline.yml, Job "Self-Test Stable-Distribution")
# und lokal: bash scripts/test_distribution_stable.sh  (Exit 0 = grün)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR/.." || exit 1
source "$SCRIPT_DIR/sandbox_lib.sh"
# Interpreter über die Library: bar `python` trägt auf Windows kein PyYAML
# (nur der `py -3`-Launcher), sonst wären D11/D15/D20 lokal rot ohne Fehler.
source scripts/lib_workflow_yaml.sh

DIST=.github/workflows/distribution-stable.yml
FDROID=.github/workflows/deploy-fdroid.yml
RELEASE=.github/workflows/release-pipeline.yml

echo "▶ [test_distribution_stable] Szenarien D1–D21"

FAILED=0
check() {
  local name="$1" file="$2" pattern="$3"
  if grep -qE -- "$pattern" "$file" 2>/dev/null; then
    echo "  ✅ $name"
  else
    echo "  ❌ $name — Muster nicht gefunden: $pattern (in $file)"
    FAILED=1
  fi
}
notcheck() {
  local name="$1" file="$2" pattern="$3"
  if grep -qE -- "$pattern" "$file" 2>/dev/null; then
    echo "  ❌ $name — Muster DARF nicht vorkommen: $pattern (in $file)"
    FAILED=1
  else
    echo "  ✅ $name"
  fi
}

# D1: Wöchentlicher Trigger (Mo 03:00 UTC) — die Stable-Publikation darf nie
# bei einem Event< alle 7 Tage dauern, niemals häufiger.
check "D1.1 weekly schedule Mo 03:00 UTC" "$DIST" "cron: '0 3 \* \* 1'"
check "D1.2 workflow_dispatch (Nachholen)" "$DIST" "workflow_dispatch:"

# D2: Keine Event-Trigger — push/tags/release dürfen NICHT stabil publizieren
# (GitHub unterscheidet nicht, welcher Cron einen Schedule-Run ausgelöst hat →
# ein zweiter Cron in release-pipeline.yml hätte Stable fälschlich täglich
# publiziert; das ist der Grund für den separaten Workflow).
notcheck "D2.1 kein push-Trigger" "$DIST" '^[[:space:]]{2}push:'
notcheck "D2.2 kein pull_request-Trigger" "$DIST" '^[[:space:]]{2}pull_request:'
notcheck "D2.3 kein release-Trigger" "$DIST" '^[[:space:]]{2}release:'
notcheck "D2.4 kein Tag-Push-Publizier-(if)-Pfad" "$DIST" 'startsWith\(github\.ref, .refs/tags/v.\)'

# D3: Der tag-bestimmende Schritt validiert Dispatch-Inputs und existierende
# Tags (fehlende Tags = klarer Abbruch, kein stilles Versagen).
check "D3.1 version-Input-Validierung (^vX.Y.Z…)" "$DIST" 'v\[0-9\]\+\\\.\[0-9\]\+\\\.\[0-9\]\+'
check "D3.2 Tag-Existenz-Check" "$DIST" 'git show-ref --verify --quiet "refs/tags/\$TAG"'

# D4: Semver-Sortierung und Vollständigkeits-Prüfung (BEIDE Flavor-APKs +
# SHA256SUMS + cosign-Signatur .sig) — unveröffentlichte oder unvollständige
# Versionen werden gewählt.
check "D4.1 semver-Sortierung" "$DIST" 'git tag -l "v\*" --sort=-v:refname'
check "D4.2 Vollständigkeits-Assets (app-standard-release.apk)" "$DIST" 'index\("app-standard-release\.apk"\)'
check "D4.3 Vollständigkeits-Assets (app-foss-release.apk)" "$DIST" 'index\("app-foss-release\.apk"\)'
check "D4.4 Vollständigkeits-Assets (SHA256SUMS.txt)" "$DIST" 'index\("SHA256SUMS\.txt"\)'
check "D4.5 Vollständigkeits-Assets (cosign-Bundle SHA256SUMS.txt.bundle)" "$DIST" 'index\("SHA256SUMS\.txt\.bundle"\)'

# D5: Alles verteilt → sauberer exit 0 (kein Fehlschlag-Alarm bei Leerlauf).
check "D5.1 No-Op-Notice" "$DIST" '::notice::Alle v\*-Versionen'
check "D5.2 exit 0 auf No-Op" "$DIST" 'NO_TARGET=true'
check "D5.3 nachfolgende Steps am TAG-Guard hängen" "$DIST" "if: env.TAG != ''"

# D6: Publikation läuft über release_github MIT explizitem Tag (Stable-Pfad im
# Fastfile: beide Flavor-APKs + SHA256SUMS — siehe T5 im test_build_retry.sh).
check "D6.1 release_github tag:\$TAG" "$DIST" 'release_github tag:"\$TAG"'
check "D6.2 Keystore-Härtung (Debug-Key-Schutz)" "$DIST" 'KEYSTORE_BASE64 fehlt'

# D7: CHANGELOG-Spiegelung inline (GH_TOKEN-Releases feuern kein release:published).
check "D7.1 changelog-Mirror-Step" "$DIST" 'Update CHANGELOG.md from GitHub releases'
check "D7.2 update_changelog.sh" "$DIST" 'scripts/update_changelog.sh'
check "D7.3 Serialsierungs-Koncurrency ohne cancelling" "$DIST" 'cancel-in-progress: false'

# D8: release-pipeline publiziert NICHT mehr bei v*-Tag-Push (Push-Pfad raus).
notcheck "D8.1 kein refs/tags/v-Publizier-Pfad in publish-release" \
  "$RELEASE" "startswith\(github.ref, 'refs/tags/v'\)"
# Der Guard ist seit 02.10.2026 ein YAML-Block-Skalar (>-) mit zwei Zeilen:
# erst schedule||dispatch, dann matrix_only. Deshalb beide Zeilen einzeln
# pruefen statt einer festen Ein-Zeilen-Zeichenkette — sonst wird der Check
# stillschweigend rot, sobald der Bedingungsklammer umformatiert wird, ohne
# dass sich das Verhalten geaendert haette.
check "D8.2 nightly bleibt Schedule/Manual" \
  "$RELEASE" "github.event_name == 'schedule' \|\| github.event_name == 'workflow_dispatch'"
check "D8.2b nightly-Publish respektiert matrix_only" \
  "$RELEASE" "inputs.matrix_only != true"
check "D8.3 nightly-Cron bleibt täglich" "$RELEASE" "cron: '0 6 \* \* \*'"

# D9: deploy-fdroid feuert NICHT mehr bei release:published.
notcheck "D9.1 kein release-Trigger in deploy-fdroid" "$FDROID" '^[[:space:]]{2}release:'
check "D9.2 weekly repo-Schedule Mo 04:00 UTC" "$FDROID" "cron: '0 4 \* \* 1'"

# D10: Self-hosted F-Droid-Repo lädt NUR den Standard-Flavor (foss-APK + foss
# Checksummen im Stable-Release dürfen nicht die versionCode-Eindeutigkeit im
# Repo brechen — fdroid update würde zwei APKs derselben Version sehen).
check "D10.1 nur app-standard-release.apk herunterladen" \
  "$FDROID" --pattern "app-standard-release.apk"
notcheck "D10.2 kein .apk-Wildcard-Download mehr" "$FDROID" '--pattern "\*\.apk"'

# D11: YAML-Validität (python + pyyaml; lokal/CI übersprungen, wenn beides
# fehlt — die Workflows sind durch andere Guards abgedeckt).
if wf_python_run -c 'import yaml' >/dev/null 2>&1; then
  for f in "$DIST" "$FDROID" "$RELEASE"; do
    if wf_python_run - "$f" <<'PY' 2>/dev/null
import io, sys, yaml
src = io.open(sys.argv[1], encoding="utf-8").read()
# YAML 1.1: "on:" parst als boolean True → key 'true'; für den Validity-Check egal
data = yaml.safe_load(src)
assert isinstance(data, dict), "root muss Mapping sein"
PY
    then
      echo "  ✅ D11 $(basename "$f") parst als YAML"
    else
      echo "  ❌ D11 $(basename "$f") parst NICHT als YAML"
      FAILED=1
    fi
  done
else
  echo "  (python/pyyaml nicht verfügbar — YAML-Parse-Check übersprungen)"
fi

# D12: Es existiert ein Selbsttest, der den release_github-STABLE-Pfad (foss)
# und die Vollständigkeitsregel absichert (ASCII-Stern als ansi-proof).
check "D12.1 test_sha256sums.sh existiert" \
  scripts/test_sha256sums.sh 'sha256sum -c'
check "D12.2 hardening-Test deckt den incompleteness-Pfad ab" \
  scripts/test_publish_release_hardening.sh 'S8: published, aber nur Standard-APK'

# D13: sigstore/cosign keyless-Signatur der SHA256SUMS.txt (seit 10.09.2026).
# Der publish-stable-Job braucht id-token: write für das ambient OIDC-Token;
# signiert wird die vom Release HERUNTERGELADENE Datei (nicht das lokale
# Build-Artefakt), damit die Signatur exakt die veröffentlichten Bytes deckt.
check "D13.1 id-token: write (OIDC für cosign keyless)" \
  "$DIST" 'id-token: write'
check "D13.2 cosign-installer SHA-gepinnt (v4.1.4)" \
  "$DIST" 'sigstore/cosign-installer@881c63bd87e38389154debd8331404ce7ca8a3ab'
check "D13.3 cosign-installer-Versionskommentar" "$DIST" '# v4.1.4'
check "D13.4 sign-blob erzeugt Sigstore-Bundle (v3-Default)" "$DIST" 'cosign sign-blob SHA256SUMS.txt --bundle'
check "D13.5 Bundle-Pfad deterministisch" "$DIST" '--bundle SHA256SUMS.txt.bundle'
check "D13.6 Bundle-Upload in dasselbe Release (idempotent)" "$DIST" 'gh release upload "\$TAG" SHA256SUMS.txt.bundle --clobber'
check "D13.7 Signatur-Input ist heruntergeladene Release-Checksummen" \
  "$DIST" 'gh release download "\$TAG" -p SHA256SUMS.txt'
# D13.8: Die v2-Assets (.sig/.crt) dürfen nicht mehr hochgeladen werden —
# der v3-Bundle-Default ersetzt sie; Uploads gingen sonst an die falschen
# Asset-Namen und das Completeness-Check (D4.5) würde nie grün.
notcheck "D13.8 keine v2-Signatur-Uploads (.sig/.crt) mehr" \
  "$DIST" 'gh release upload "\$TAG" SHA256SUMS.txt.sig'
# D13.9: BEIDE cosign-Steps (Install + Sign) hängen am TAG-Guard — sonst würde
# im No-Target-Fall (alles verteilt) ungesichert mit leerem $TAG gearbeitet.
if awk '/name: Install cosign/{c1=1} /name: Sign SHA256SUMS and attach/{c2=1} c1 && !c2 && /env.TAG != ./{g1=1} c2 && /env.TAG != ./{g2=1} END { exit !(g1 && g2) }' "$DIST"; then
  echo "  ✅ D13.9 beide cosign-Steps hängen am TAG-Guard"
else
  echo "  ❌ D13.9 mindestens ein cosign-Step fehlt der TAG-Guard"
  FAILED=1
fi

# D13.10: Der Sign-Step setzt GH_REPO — er läuft in $RUNNER_TEMP (außerhalb
# des git-Workspaces), wo gh das Repository nicht aus dem remote ableiten
# kann (Run 35496094329: "failed to run git: fatal: not a git repository").
if awk '/name: Sign SHA256SUMS and attach/{s=1} s && /GH_REPO: .*github\.repository/{g=1} s && /^        run:/{exit !(g)}' "$DIST"; then
  echo "  ✅ D13.10 Sign-Step setzt GH_REPO (gh cwd-unabhängig in \$RUNNER_TEMP)"
else
  echo "  ❌ D13.10 Sign-Step setzt kein GH_REPO — gh scheitert in \$RUNNER_TEMP"
  FAILED=1
fi

# D13.11: Der Installer pinnt cosign auf v3.1.3 — die Signatur läuft über
# das v3-Sigstore-Bundle (Signatur + Zertifikat + Rekor-Eintrag in einer
# Datei); die verwaiste v2-Welt (.sig/.crt) ist eingestellt.
if awk '/name: Install cosign/{s=1; next} s && /cosign-release: .v3\.1\.3./{g=1} s && /^      - name:/{exit !g}' "$DIST"; then
  echo "  ✅ D13.11 cosign auf v3.1.3 gepinnt (Bundle-Default ist der Ziel-Stand)"
else
  echo "  ❌ D13.11 cosign nicht auf v3.1.3 gepinnt — die Bundle-Verträge sind nicht garantiert"
  FAILED=1
fi

# D14: Sentry-Resolve-Step (Weg-3-Automation, 25.09.2026): Beim Stable-Publish
# werden Issues mit Issue-Tag `fix-release: <version>` als resolved/inNextRelease
# markiert (Vertrag: docs/sentry-stats.md Abschnitt 6). Der Step
#   - läuft NACH dem Publish am TAG-Guard (kein Lauf im No-Target-Fall),
#   - ist continue-on-error (Sentry-Ausfall blockiert die Distribution nie),
#   - nutzt das eigene SENTRY_RESOLVE_TOKEN-Secret (project:write).
check "D14.1 Resolve-Step vorhanden" "$DIST" 'Sentry: erledigte Issues resolven'
check "D14.2 Guard mit Version aufgerufen" "$DIST" 'CI_SCRIPTS_DIR/check_sentry_resolve\.sh" --version "\$TAG"'
check "D14.3 eigenes Secret verdrahtet" "$DIST" 'SENTRY_RESOLVE_TOKEN: \${{ secrets\.SENTRY_RESOLVE_TOKEN }}'
check "D14.4 Guard-Script existiert" scripts/check_sentry_resolve.sh 'fix-release: <version>'
check "D14.5 Guard-Selbsttest existiert" scripts/test_sentry_resolve.sh 'inNextRelease'
# D14.6: Der Resolve-Step hängt am TAG-Guard UND ist continue-on-error —
# sonst würde er im No-Target-Fall (alles verteilt) mit leerem \$TAG laufen
# oder ein Sentry-Problem die Wochen-Publikation brechen.
if awk '/name: Sentry: erledigte Issues resolven/{s=1; next} s && /continue-on-error: true/{ce=1} s && /if: env.TAG != ./{g=1} s && /^      - name:/{exit !(ce && g)}' "$DIST"; then
  echo "  ✅ D14.6 Resolve-Step hängt am TAG-Guard + continue-on-error"
else
  echo "  ❌ D14.6 Resolve-Step fehlt TAG-Guard oder continue-on-error"
  FAILED=1
fi

# D15: Single-Install-Gate (Auslöser Tag-Run 40849184669):
# Das Gate installierte die Debug-APKs bis v0.5.48 selbst (`adb install` im
# Setup-Skript) und grantete die Permissions per `pm grant`, danach installierte
# der connected-Task dieselben applicationIds noch einmal. Seit #330 die
# Library-Suite in derselben Gradle-Invocation läuft, kollidierten die Signer:
# `INSTALL_FAILED_UPDATE_INCOMPATIBLE … signatures do not match` auf allen drei
# Legs. Vertrag jetzt: EIN Installer (AGP), Grants im Testprozess
# (GrantPermissionRule, gechained VOR dem Activity-Start) — der #249-Schutz
# (kein Systemdialog über der MainActivity) bleibt unverändert.
# D15.1/D15.3 bewusst STRUKTURELL (nur run/script-Blöcke, keine Kommentare):
# die Begründung dieses Umbaus nennt die alten Befehle absichtlich, ein
# Datei-weites grep würde also die eigene Dokumentation als Verstoß melden.
if wf_python_run -c "
import io, yaml
with io.open('$DIST', encoding='utf-8') as f:
    d = yaml.safe_load(f)
steps = d['jobs']['publish-stable']['steps']
code = [(s.get('run') or '') + str(s.get('with', {}).get('script') or '') for s in steps]
blob = chr(10).join(code)
assert 'emulator_test_setup' not in blob, 'Pre-Install-Skript wird noch aufgerufen'
assert 'adb install' not in blob and 'pm grant' not in blob, 'Shell-Grants noch im Gate'
"; then
  echo "  ✅ D15.1 kein Pre-Install/Shell-Grant mehr im Gate (run/script-Blöcke)"
else
  echo "  ❌ D15.1 Gate ruft noch das Pre-Install-Skript oder Shell-Grants auf"
  FAILED=1
fi
notcheck "D15.2 kein Debug-APK-Assemble-Step mehr" "$DIST" 'Build debug APKs for emulator gate'
check "D15.3 Gate-Retry-Wrapper fährt beide Flavors" "$DIST" 'emulator_gate_retry\.sh" ./gradlew :app:connectedStandardDebugAndroidTest :app:connectedFossDebugAndroidTest'
# D15.4: Grants laufen im Testprozess — Helfer + Dependency sind der Ersatz für
# die Shell-Grants. Fehlt eines, testet das Gate ohne Permissions und fällt mit
# "No compose hierarchies found" durch (der #249-Zustand, nur anders getarnt).
if wf_python_run -c "
import glob, io
helper = 'app/src/androidTest/java/com/vivid/irlbroadcaster/EmulatorTestPermissions.kt'
src = io.open(helper, encoding='utf-8').read()
assert 'GrantPermissionRule.grant(' in src, 'kein GrantPermissionRule'
assert 'libs.androidx.test.rules' in io.open('app/build.gradle.kts', encoding='utf-8').read()
tests = sorted(p for p in glob.glob('app/src/androidTest/java/com/vivid/irlbroadcaster/*.kt')
               if p.endswith('Test.kt'))
missing = [p for p in tests if 'EmulatorTestPermissions.rule()' not in io.open(p, encoding='utf-8').read()]
assert tests and not missing, missing
"; then
  echo "  ✅ D15.4 Grants laufen im Testprozess (Helfer + Dependency + alle Klassen)"
else
  echo "  ❌ D15.4 Grants fehlen im Testprozess — Gate würde ohne Permissions testen"
  FAILED=1
fi

# ── D16 (#259): Untergrenze der Tag-Auswahl ──────────────────────────────
# Der Schedule durchsucht die v*-Tags absteigend und nimmt den ersten nicht
# vollständig verteilten. Der ERSTE vollständig verteilte Release beendet die
# Suche — er ist die Untergrenze; alles Ältere ist obsolet und wird nie
# nachgeholt. Ohne diese Grenze fiel die Schleife (continue) durch alle
# vollständigen Releases bis zum nächsten Loch und hätte überholte Tags wie
# v0.5.15-beta als stable publiziert.
#
# D16.4ff sind VERHALTENSTests: das echte run-Snippet wird aus dem Workflow
# extrahiert (wf_step_run) und mit gestubbtem git/gh ausgeführt. Geprüft wird,
# welcher Tag tatsächlich gewählt wird — nicht, ob eine Zeile im YAML steht.
# Erst dadurch ist der Floor belegt statt behauptet.
source "$SCRIPT_DIR/lib_workflow_yaml.sh"

check "D16.1 Untergrenzen-Meldung im Skript" "$DIST" 'Untergrenze; ältere Tags werden nicht nachgeholt'
check "D16.2 No-Op-Notice nennt obsolete Alt-Tags" "$DIST" 'gelten seit #259 als obsolet'
# continue darf als alleinstehende Anweisung nirgends mehr vorkommen (Zeile 110
# war die einzige). Anker bewusst auf die Statement-Form, nicht auf das Wort:
# continue-on-error (Zeile 283) ist ein Step-Schlüssel und völlig legitim.
notcheck "D16.3 kein continue-Statement mehr in der Auswahl" "$DIST" '^[[:space:]]+continue[[:space:]]*$'

D16_RUN="$(wf_step_run "$DIST" publish-stable 'Determine target stable version')"
if [ "$D16_RUN" = "-" ] || [ -z "$D16_RUN" ]; then
  echo "  ❌ D16.4 run-Snippet nicht extrahierbar (wf_step_run gab '-' zurück) — Verhaltenstests entfallen"
  FAILED=1
  D16_RUN=""
else
  echo "  ✅ D16.4 run-Snippet strukturell extrahiert (wf_step_run)"
fi

# Führt das Auswahl-Snippet mit gestubbtem git/gh aus.
#   $1 D16_TAGS       — Tags absteigend (je eine Zeile)
#   $2 D16_COMPLETE   — davon vollständig verteilt (4 Assets, kein Prerelease)
#   $3 D16_INCOMPLETE — davon Release da, aber ohne .bundle
# Ergebnis: D16_GOT (gewählter TAG) bzw. D16_NOTICE=1 (NO_TARGET), D16_LOG.
d16_select() {
  # Fail-closed: ein leerer Pfad würde `mkdir -p "$sandbox/bin"` auf /bin
  # legen (Vorfall 12.12.2026: Sandbox-Proben schrieben ins Haupt-Repo).
  local sandbox
  sandbox_root sandbox
  mkdir -p "$sandbox/bin"
  cat > "$sandbox/bin/git" <<'STUB'
#!/usr/bin/env bash
case "$1" in
  tag) printf '%s\n' "$D16_TAGS" ;;
  show-ref)
    case "$*" in *" refs/tags/$4 ") exit 0 ;; esac
    exit 1 ;;
  *) exit 1 ;;
esac
STUB
  cat > "$sandbox/bin/gh" <<'STUB'
#!/usr/bin/env bash
tag="$3"
if printf '%s\n' "$D16_COMPLETE" | grep -qxF "$tag"; then
  printf '%s\n' '{"isDraft":false,"isPrerelease":false,"assets":[{"name":"app-standard-release.apk"},{"name":"app-foss-release.apk"},{"name":"SHA256SUMS.txt"},{"name":"SHA256SUMS.txt.bundle"}]}'
  exit 0
fi
if printf '%s\n' "$D16_INCOMPLETE" | grep -qxF "$tag"; then
  printf '%s\n' '{"isDraft":false,"isPrerelease":false,"assets":[{"name":"app-standard-release.apk"},{"name":"app-foss-release.apk"},{"name":"SHA256SUMS.txt"}]}'
  exit 0
fi
exit 1
STUB
  chmod +x "$sandbox/bin/git" "$sandbox/bin/gh"
  # GitHub-Ausdrücke sind kein bash-Syntax ("${ {" = bad substitution) und
  # müssen vor dem Ausführen durch Laufzeitwerte ersetzt werden.
  printf '%s\n' "$D16_RUN" \
    | sed -e 's/\${{ github\.event_name }}/schedule/g' \
          -e 's/\${{ github\.event\.inputs\.version }}//g' > "$sandbox/select.sh"
  D16_GOT=""; D16_NOTICE=""
  : > "$sandbox/env"; : > "$sandbox/out"
  GITHUB_ENV="$sandbox/env" GITHUB_OUTPUT="$sandbox/out" \
  D16_TAGS="$1" D16_COMPLETE="$2" D16_INCOMPLETE="$3" \
  PATH="$sandbox/bin:$PATH" bash "$sandbox/select.sh" > "$sandbox/log" 2>&1
  D16_RC=$?
  if grep -q 'NO_TARGET=true' "$sandbox/env" 2>/dev/null; then
    D16_NOTICE=1
  else
    D16_GOT="$(sed -n 's/^TAG=//p' "$sandbox/env" | head -1)"
  fi
  D16_LOG="$(cat "$sandbox/log")"
  rm -rf "$sandbox"
  return 0
}

if [ -n "$D16_RUN" ]; then
  # D16.5 (#259-Regression): v0.5.20-beta ist vollständig, darunter liegen
  # v0.5.15-beta und v0.5.14 ohne Release. Erwartet: Untergrenze greift,
  # NICHTS zu tun. Mit continue wären hier v0.5.15-beta/v0.5.14 erschienen.
  d16_select "v0.5.20-beta
v0.5.19-beta
v0.5.16-beta
v0.5.15-beta
v0.5.14" "v0.5.20-beta
v0.5.19-beta
v0.5.16-beta" ""
  if [ "$D16_NOTICE" = "1" ] && [ "$D16_GOT" = "" ]; then
    echo "  ✅ D16.5 Untergrenze: vollständige Releases dahinter werden nicht nachgeholt"
  else
    echo "  ❌ D16.5 Floor verletzt — gewählt: '${D16_GOT:-<kein TAG>}', NO_TARGET=${D16_NOTICE:-0} (erwartet: kein TAG). Log: $D16_LOG"
    FAILED=1
  fi

  # D16.6: Repair-Pfad bleibt erhalten — v0.5.20-beta ist NEUER als die
  # Untergrenze (v0.5.19-beta, vollständig), hat Release, aber kein .bundle
  # ⇒ muss repariert werden. Wichtig: der unvollständige Tag muss ÜBER der
  # Grenze liegen, sonst greift die Grenze korrekt und es gibt nichts zu tun.
  d16_select "v0.5.20-beta
v0.5.19-beta
v0.5.15-beta" "v0.5.19-beta" "v0.5.20-beta"
  if [ "$D16_GOT" = "v0.5.20-beta" ]; then
    echo "  ✅ D16.6 Repair-Pfad: unvollständiges Release neuer als Floor wird gewählt"
  else
    echo "  ❌ D16.6 gewählt: '${D16_GOT:-<kein TAG>}' statt v0.5.20-beta. Log: $D16_LOG"
    FAILED=1
  fi

  # D16.7: Neuester Tag ohne Release ⇒ wird veröffentlicht (Floor greift erst
  # DARÜBER, nie darunter).
  d16_select "v0.6.0-beta
v0.5.20-beta" "v0.5.20-beta" ""
  if [ "$D16_GOT" = "v0.6.0-beta" ]; then
    echo "  ✅ D16.7 Neuester Tag ohne Release wird veröffentlicht"
  else
    echo "  ❌ D16.7 gewählt: '${D16_GOT:-<kein TAG>}' statt v0.6.0-beta. Log: $D16_LOG"
    FAILED=1
  fi

  # D16.8: Repo ohne jedes vollständige Release (früher Bestand) ⇒ es gibt
  # keine Untergrenze, der neueste Tag muss gewählt werden.
  d16_select "v0.6.0-beta
v0.5.9-beta" "" "v0.6.0-beta"
  if [ "$D16_GOT" = "v0.6.0-beta" ]; then
    echo "  ✅ D16.8 Ohne vollständiges Release kein Floor — neuester Tag wird gewählt"
  else
    echo "  ❌ D16.8 gewählt: '${D16_GOT:-<kein TAG>}' statt v0.6.0-beta. Log: $D16_LOG"
    FAILED=1
  fi
fi

# D20: Im script:-Block des android-emulator-runners kein Backslash (#265).
#
# Die Fehlerklasse ist ein Escape, kein Zeilenenden-Problem. Vorfall
# Run 37188281176 (04.10.2026): der Aufruf von emulator_gate_retry.sh stand
# als Backslash + literales 'r' (Bytes 5c 72) + ganz normalem LF im Blob.
# Ein Backslash vor einem Buchstaben ist in der Shell ein Escape, kein
# Zeilenumbruch — er verschwindet lautlos, die Folgezeile wird ein eigenes
# Kommando, und das Skript startete mit $@ = 'r':
#   emulator_gate_retry.sh: line 85: r: command not found  -> exit 127
# Der Stable-Publish scheiterte daran deterministisch und der cosign-Step
# (Sign SHA256SUMS) wurde nie ausgefuehrt — .bundle nachziehen unmoeglich.
#
# Wichtig zur Abgrenzung: der Blob im Repo ist LF (core.autocrlf=true legt
# das beim Commit fest; gegengeprueft an e6c2c7e7: 0 CR im Workflow-Blob).
# Ein CR erreicht den Runner also gar nicht. Es geht rein um den Inhalt.
#
# Geprueft wird strukturell ueber ALLE Workflows, nicht nur diesen einen: die
# Fehlerklasse ist nicht dateigebunden, und der Emulator-Runner steckt in
# release-pipeline.yml ebenfalls.
D20_HITS="$(wf_python_run - <<'PYEOF'
import glob, io, sys, yaml
bad = []
for wf in sorted(glob.glob(".github/workflows/*.yml")):
    try:
        d = yaml.safe_load(io.open(wf, encoding="utf-8"))
    except Exception as e:
        print("PARSE-ERROR %s: %s" % (wf, e))
        sys.exit(1)
    for jname, job in (d.get("jobs") or {}).items():
        for st in (job.get("steps") or []):
            if "android-emulator-runner" not in str(st.get("uses", "")):
                continue
            script = str((st.get("with") or {}).get("script", ""))
            for n, line in enumerate(script.split("\n"), 1):
                t = line.rstrip()
                if t.endswith("\\"):
                    bad.append("%s:%s:%d (Zeilenfortsetzung)" % (wf, jname, n))
                elif "\\r" in t and not t.lstrip().startswith("#"):
                    # Backslash + literales r ausserhalb eines Kommentars: das
                    # Escape, das den exit 127 erzeugt hat.
                    bad.append("%s:%s:%d (Backslash + literales r)" % (wf, jname, n))
for b in bad:
    print(b)
PYEOF
)"
if [ -z "$D20_HITS" ]; then
  echo "PASS: D20.1 script:-Block ohne Backslash am Zeilenende und ohne Backslash + r"
else
  echo "FAIL: D20.1 script:-Block mit Backslash am Zeilenende oder mit Backslash + r:"
  echo "$D20_HITS" | sed 's/^/    /'
  FAILED=1
fi

# D21: Fail-Loud der Publish-/Merge-Snippets (distribution-stable). Beide
# Snippets sind publish-kritisch: ein still auf blosses `set -e`
# zurückgebauter Scope überlebt einen ungesetzten Variablennamen (ohne -u)
# und einen toten Pipe-Teil (ohne -pipefail). Die Erwartung ist EXAKT — jede
# Aufweichung wird rot; ein Tippfehler im Step-Namen liefert "-" vom
# wf_step_run-Helper und ebenfalls rot (kein Stillgruen bei unbekanntem Pfad).
stage_first="$(wf_step_run "$DIST" publish-stable 'Stage CI gate scripts' \
  | tr -d '\r' | awk 'NF && $1 !~ /^#/ {print; exit}')"
merge_first="$(wf_step_run "$DIST" publish-stable 'Auto-merge (checks' \
  | tr -d '\r' | awk 'NF && $1 !~ /^#/ {print; exit}')"
if [ "$stage_first" = "set -eu" ]; then
  echo "  ✅ D21.1 Stage-CI-gate-Scripts-Snippet beginnt mit set -eu"
else
  echo "  ❌ D21.1 Stage-Snippet beginnt mit '$stage_first' (erwartet set -eu)"
  FAILED=1
fi
if [ "$merge_first" = "set -euo pipefail" ]; then
  echo "  ✅ D21.2 Auto-Merge-Snippet beginnt mit set -euo pipefail (Pipes)"
else
  echo "  ❌ D21.2 Auto-Merge-Snippet beginnt mit '$merge_first' (erwartet set -euo pipefail)"
  FAILED=1
fi

echo ""
if [ "$FAILED" -eq 0 ]; then
  echo "✅ Alle Checks grün — Stable-Distribution läuft wöchentlich, Nightly täglich."
  exit 0
fi
echo "❌ Mindestens ein Check fehlgeschlagen — siehe oben."
exit 1

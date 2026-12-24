# frozen_string_literal: true

require "open3"

# Retry-Härtung für release-grade Gradle-Builds (assembleRelease /
# bundleStandardPlayRelease) gegen TRANSIENTE Fehler.
#
# Motivation (05.09.2026, Run 33952343595): Der Beta-Release v0.5.12-beta
# scheiterte im Task :app:uploadSentryProguardMappingsStandardRelease an einem
# transienten SSL-Fehler ("SSL connect error (Recv failure: Connection reset
# by peer)") — NACH 5:48 Minuten Buildzeit, ohne Release. Der Sentry-Upload
# läuft als Gradle-Task im Build (Auto-Upload der ProGuard-Mappings) und ist
# damit die einzige Netzwerk-abhängige Stufe innerhalb der sonst
# deterministischen Release-Builds. Ein Retry mit Backoff baut in dem Fall
# erneut — dank Gradle-Build-Cache kostet der zweite Versuch nur den
# fehlgeschlagenen Task, nicht die vollen Build-Minuten.
#
# bewusst ENG gefasst: Alles andere (Kompilierfehler, Testfehler, fehlende
# Keystores, falsche Signatur-Parameter) ist deterministisch und scheitert
# weiterhin beim ersten Versuch — kein Maskieren echter Bugs, keine
# verbrannten CI-Minuten durch wahllose Retries.
#
# Grenze der Erkennung (12.12.2026, Run 48970062972): fastlane hängt an die
# Exception nur die LETZTEN 500 Zeichen des Build-Outputs
# (fastlane/lib/fastlane/helper/sh_helper.rb: `result[-500..-1]`). Gemessen am
# fehlgeschlagenen Lauf: die Ursache („What went wrong: Plugin ... was not
# found") lag 28.312 Zeichen vor dem Build-Ende — hinter den `--stacktrace`-
# Frames und selbst ohne Frames noch ~600 Zeichen vor dem Tail. Ein
# Plugin-Aufl\u00f6sungs-Fehler ist damit aus der Exception nie erkennbar. Zwei
# Konsequenzen: (1) die gewrappten gradle-Aufrufe laufen ohne `--stacktrace`,
# damit g\u00e4ngige Task-Fehler im Fenster bleiben (T7), und (2) die lanes pr\u00fcfen
# die Konfiguration vorab mit `gradle_probe` — der Helper sieht dort den
# VOLLEN Output und kann den transienten Aufl\u00f6sungsfehler retryen (T8–T10).
module BuildRetry
  # Muster, die auf transiente (Netzwerk-/API-)Fehler hindeuten und einen
  # Retry rechtfertigen. Erweiterbar — neue Muster nur mit Beleg
  # (fehlgeschlagener CI-Log) aufnehmen.
  TRANSIENT_PATTERNS = [
    /SSL connect error/i,              # sentry-cli/okhttp SSL-Handshake-Fehler (Vorfall 05.09.2026)
    /Connection reset by peer/i,       # TCP-Abbruch mid-transfer
    /Connection timed out|connect timed out/i,
    /Could not resolve host|UnknownHost/i, # DNS-Hüpfer des Runners
    /Failed to connect/i,
    /uploadSentry(ProguardMappings|NativeSymbols)/i,
                                       # Sentry-Upload-Tasks (ProGuard-Mapping + Native-Symbole) sind
                                       # inhärent netzwerkabhängig; nicht-netzwerkige Ursachen
                                       # (z. B. ungültiger Token) scheitern auch nach 3 Versuchen →
                                       # Run bleibt rot, nichts wird maskiert
    /Received status code 429|Too Many Requests/i, # Maven Central rate-limitet die
                                       # geteilten Runner-IPs (12.12.2026: ':core:kspDebugKotlin'
                                       # in Run 48986587337 an 429 gescheitert); der Retry
                                       # wartet 10 s/20 s, danach bleibt der Run rot
    /was not found in any of the following sources/i # Gradle-Plugin-Marker/Buildscript-
                                       # Auflösung (nur so meldet Gradle die Ursache).
                                       # Vorfall 12.12.2026: kotlin.jvm 2.4.21 in
                                       # Run 48970062972, roborazzi in 48654588800 —
                                       # beide Plugins existieren (HTTP 200) und
                                       # spätere develop-Runs waren grün; eine
                                       # wirklich fehlende Version scheitert auch
                                       # nach 3 Versuchen → nichts maskiert
  ].freeze

  MAX_ATTEMPTS = 3
  BASE_DELAY_SECONDS = 10 # linearer Backoff: 10 s nach Versuch 1, 20 s nach Versuch 2

  # Fehler der Konfigurationsprobe. Traegt den vollen Gradle-Output, damit
  # transient_error? die Ursache sieht (fastlane's sh kuerzt auf 500 Zeichen).
  class GradleProbeError < StandardError; end

  GRADLE_PROBE_TASK = "help"
  PROBE_OUTPUT_TAIL_BYTES = 4000

  module_function

  # True, wenn die Fehlermeldung auf einen transienten Fehler hindeutet.
  # Erwartet die Fehlermeldung (inkl. Build-Output-Tail, wie fastlane sie in
  # der Exception führt — "Exit status ... was N instead of 0" + letzte 500
  # Zeichen des Outputs; die relevante Task-/Fehlerzeile steht am Build-Ende
  # und ist damit im Tail enthalten). Fuer Fehler aus der Konfigurationsphase
  # siehe gradle_probe: dort wird der volle Output klassifiziert.
  def transient_error?(message)
    msg = message.to_s
    TRANSIENT_PATTERNS.any? { |pattern| pattern.match?(msg) }
  end

  # Führt den Block aus und wiederholt ihn bei transienten Fehlern
  # (MAX_ATTEMPTS Versuche, linearer Backoff). Deterministische Fehler
  # werden unverzüglich weitergereicht.
  def with_gradle_retry(description)
    attempts = 0
    begin
      attempts += 1
      yield
    rescue StandardError => e
      raise unless transient_error?(e.message)

      if attempts < MAX_ATTEMPTS
        wait = BASE_DELAY_SECONDS * attempts
        UI.important("#{description} fehlgeschlagen (Versuch #{attempts}/#{MAX_ATTEMPTS}, vermutlich transient) — retry in #{wait}s: #{e.message.to_s.lines.first&.strip}")
        delay(wait)
        retry
      end
      UI.error("#{description} endgültig fehlgeschlagen nach #{attempts} Versuchen (transienter Fehler blieb bestehen)")
      raise
    end
  end

  # Konfigurationsprobe vor dem teuren Build: loest Plugin-Marker und
  # Buildscript-Repositories auf (Task `help`, ~20-40 s) und legt sie in den
  # Gradle-Cache — der anschliessende Build braucht die Repositories dann nicht
  # mehr. Der Fehler traegt den vollen Output-Tail, weil fastlane ihn sonst auf
  # 500 Zeichen kuerzt (siehe Kopfkommentar). Eine wirklich fehlende
  # Plugin-Version scheitert auch nach MAX_ATTEMPTS → nichts wird maskiert.
  def gradle_probe(task: GRADLE_PROBE_TASK, gradle_home: repo_root)
    with_gradle_retry("Gradle-Konfigurationsprobe (#{task})") do
      wrapper = Gem.win_platform? ? "gradlew.bat" : "gradlew"
      output, ok = run_gradle(
        [File.join(gradle_home, wrapper), task, "--no-daemon", "--console=plain"],
        gradle_home
      )
      raise GradleProbeError, (output[-PROBE_OUTPUT_TAIL_BYTES..] || output.to_s) unless ok

      true
    end
  end

  # Repo-Wurzel — NICHT `Dir.pwd`: fastlane wechselt beim Ausfuehren einer Lane
  # in das `fastlane/`-Verzeichnis, dort liegt kein `gradlew` (Run 48986587337
  # scheiterte mit Errno::ENOENT auf .../fastlane/gradlew).
  def repo_root
    File.expand_path("..", __dir__)
  end

  # Fuehrt den gradle-Aufruf aus und liefert [output, erfolg]. Ausgelagert,
  # damit der Selbsttest den Prozess stubben kann (kein gradle im Test).
  def run_gradle(args, chdir)
    output, status = Open3.capture2e(*args, chdir: chdir)
    [output, status.success?]
  end

  # Ausgelagert, damit der Selbsttest das Warten stubben kann (kein echtes
  # Sleep in der CI).
  def delay(seconds)
    sleep(seconds)
  end
end

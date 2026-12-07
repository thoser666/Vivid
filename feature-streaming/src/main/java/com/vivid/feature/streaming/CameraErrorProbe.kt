package com.vivid.feature.streaming

import android.util.Range
import android.util.Size
import com.pedro.encoder.input.video.Camera2ResolutionCalculator
import com.pedro.encoder.input.video.CameraHelper
import kotlin.math.abs

/**
 * Was der Stream-Pfad beim gescheiterten Kamera-Configure tatsächlich angefordert
 * und bekommen hätte (#500/#499, `docs/sentry-issues.md` §5.25).
 *
 * Der Anlass ist eine Messlücke, kein Verdacht: RootEncoder nennt die gewählte
 * Auflösung nur in seiner eigenen `Log.i`
 * (`Camera2ApiManager.prepareCamera`: `optimal resolution set to: WxH`) und den
 * AE-Bereich nur in `adaptFpsRange` (`fps: L - U`). Beide Zeilen sind
 * `android.util.Log` und erreichen Sentry **nie** — `sentry-android-timber`
 * hängt an Timber, nicht an `Log`. Ein `Configuration failed` war damit in der
 * Gruppe `Camera error (stream): Configuration failed` nicht beantwortbar.
 *
 * Deshalb bilden [resolveStreamResolution] und [selectStreamFpsRange] die
 * Auswahl der Library mit ihren **öffentlichen** Eingaben nach (gleiche
 * Rechenwege, gleiche Filter). Sie sind bewusst pur: keine Kamera, kein
 * Android-Framework außer `Size`/`Range` — dadurch im Unit-Test prüfbar.
 */
internal data class StreamCameraProbe(
    /** Angeforderte Größe/Bildrate, z. B. `1920x1080@30`; `null` = unbekannt. */
    val request: String?,
    /**
     * Die Auflösung, die RootEncoder **gesetzt hat**: aufgelöst gegen [facing],
     * nicht gegen die aktuelle Kamera-Id (`prepareCamera` fragt
     * `getCameraResolutions(facing)`). `null` = nicht bestimmbar.
     */
    val resolved: String?,
    /** Der AE-Bereich, den die Library für [facing] setzen würde, z. B. `30-30`. */
    val fpsRange: String?,
    /** Blickrichtung, gegen die aufgelöst wurde (`back`/`front`); `null` = unbekannt. */
    val facing: String?,
    /** Startversuch 1, 2, …; `null` = noch kein Start, also keine Aussage. */
    val attempt: Int?,
)

/**
 * Blickrichtung als kurzer Wert für den Breadcrumb.
 *
 * Sie steht neben `cameraId`, weil RootEncoder seine Kamera nach `facing` sucht:
 * bleibt `facing` nach einem gescheiterten Open auf dem alten Wert stehen,
 * während der Fehlertext schon die neue Id nennt, zeigt erst dieses Paar die
 * Abweichung (§5.25). Unbekannt bleibt `null` statt einer geratenen Seite.
 */
internal fun describeFacing(facing: CameraHelper.Facing?): String? = when (facing) {
    CameraHelper.Facing.BACK -> "back"
    CameraHelper.Facing.FRONT -> "front"
    else -> null
}

/** Formatiert die Anforderung; unvollständige Werte werden zu `null` statt zu `0x0@0`. */
internal fun describeStreamRequest(width: Int, height: Int, fps: Int): String? = when {
    width <= 0 || height <= 0 -> null
    fps <= 0 -> "${width}x$height"
    else -> "${width}x${height}@$fps"
}

/**
 * Die Auflösung, die RootEncoder aus der Anforderung wählt.
 *
 * Delegiert an [Camera2ResolutionCalculator] statt den Rechenweg zu kopieren:
 * derselbe Code, der die `optimal resolution set to:`-Zeile erzeugt, kann nicht
 * von ihr abweichen. Ohne unterstützte Größen bleibt es bei `null`, damit der
 * Breadcrumb keine erfundene Auflösung nennt.
 */
internal fun resolveStreamResolution(width: Int, height: Int, supported: List<Size>): Size? {
    if (width <= 0 || height <= 0 || supported.isEmpty()) return null
    return Camera2ResolutionCalculator.getOptimalResolution(Size(width, height), supported.toTypedArray())
}

/**
 * Der AE-Bereich, den `Camera2ApiManager.adaptFpsRange` setzen würde.
 *
 * Nachbau der Library-Auswahl (RootEncoder 2.7.5, `adaptFpsRange`): Start beim
 * ersten Bereich, dann nur Bereiche, die die Zielbildrate einschließen, Maß ist
 * der Abstand der Bereichsmitte zur Zielbildrate; bei Gleichstand gewinnt die
 * nähere Obergrenze. Der Pixel-4a-Filter der Library
 * (`CameraHelper.discardCamera2Fps`) läuft über [discard] mit, damit der
 * gemeldete Bereich dem gesetzten entspricht.
 *
 * Ohne Bereichsangaben `null` — dann ist keine Aussage möglich und der
 * Breadcrumb schweigt dazu.
 */
internal fun selectStreamFpsRange(
    expectedFps: Int,
    ranges: List<Range<Int>>,
    facing: CameraHelper.Facing,
    discard: (Range<Int>, CameraHelper.Facing) -> Boolean = { range, face ->
        CameraHelper.discardCamera2Fps(range, face)
    },
): Range<Int>? {
    if (ranges.isEmpty()) return null
    var closest = ranges.first()
    var measure = abs(closest.lower - expectedFps) + abs(closest.upper - expectedFps)
    for (range in ranges) {
        if (discard(range, facing)) continue
        if (range.lower > expectedFps || range.upper < expectedFps) continue
        val current = abs((range.lower + range.upper) / 2 - expectedFps)
        when {
            current < measure -> {
                closest = range
                measure = current
            }
            current == measure && abs(range.upper - expectedFps) < abs(closest.upper - expectedFps) -> {
                closest = range
                measure = current
            }
        }
    }
    return closest
}

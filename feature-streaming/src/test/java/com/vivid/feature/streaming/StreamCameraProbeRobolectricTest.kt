package com.vivid.feature.streaming

import android.util.Range
import android.util.Size
import com.pedro.encoder.input.video.CameraHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Messwerte für den Stream-Kamera-Fehlerpfad (`docs/sentry-issues.md` §5.25,
 * #500/#499).
 *
 * RootEncoder nennt die gewählte Auflösung nur in einer eigenen `Log.i`
 * (`optimal resolution set to: WxH`) und den AE-Bereich nur in `adaptFpsRange`
 * (`fps: L - U`). Beide Zeilen erreichen Sentry nicht, weil
 * `sentry-android-timber` an Timber hängt und nicht an `android.util.Log`.
 * Deshalb bildet [resolveStreamResolution] / [selectStreamFpsRange] die Auswahl
 * der Library mit ihren öffentlichen Eingaben nach — hier wird geprüft, dass
 * das Ergebnis den Rechenweg der Library trifft, inklusive der Sonderfälle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamCameraProbeRobolectricTest {

    @Test
    fun `the request keeps the fps only when it is known`() {
        assertEquals("1920x1080@30", describeStreamRequest(1920, 1080, 30))
        assertEquals("1920x1080", describeStreamRequest(1920, 1080, 0))
        assertNull(describeStreamRequest(0, 1080, 30))
        assertNull(describeStreamRequest(1920, 0, 30))
    }

    @Test
    fun `a supported request is reported unchanged`() {
        val supported = listOf(Size(640, 480), Size(1280, 720), Size(1920, 1080), Size(3840, 2160))

        assertEquals(Size(1920, 1080), resolveStreamResolution(1920, 1080, supported))
    }

    @Test
    fun `an unsupported size of the same aspect snaps to the next larger supported one`() {
        val supported = listOf(Size(1280, 720), Size(1920, 1080))

        // Library: erst gleiches Seitenverhältnis filtern, dann absteigend nach Höhe sortieren
        // und den Eintrag direkt über der Anforderung nehmen (1600x900 ist 16:9, aber unbekannt).
        assertEquals(Size(1920, 1080), resolveStreamResolution(1600, 900, supported))
    }

    @Test
    fun `a portrait request is rotated before the lookup`() {
        assertEquals(
            Size(1920, 1080),
            resolveStreamResolution(1080, 1920, listOf(Size(1920, 1080))),
        )
    }

    @Test
    fun `an aspect ratio the camera does not support is reported as requested`() {
        // Kein gleiches Seitenverhältnis → die Library behält die Anforderung bei.
        assertEquals(Size(1000, 1000), resolveStreamResolution(1000, 1000, listOf(Size(1920, 1080))))
    }

    @Test
    fun `without supported sizes there is no claim`() {
        assertNull(resolveStreamResolution(1920, 1080, emptyList()))
    }

    @Test
    fun `the fps range mirrors the library midpoint selection`() {
        val ranges = listOf(Range(15, 30), Range(30, 30), Range(60, 60))

        // (15,30) Mitte 22 → Abstand 8; (30,30) Mitte 30 → Abstand 0. (60,60) enthält 30 nicht.
        assertEquals(
            Range(30, 30),
            selectStreamFpsRange(30, ranges, CameraHelper.Facing.BACK),
        )
    }

    @Test
    fun `a tie on the midpoint prefers the closer upper bound`() {
        // (15,45) und (30,30) haben beide Mitte 30 → Gleichstand, dann gewinnt die nähere
        // Obergrenze (30 statt 45) — genau die Tie-Break-Regel aus adaptFpsRange.
        assertEquals(
            Range(30, 30),
            selectStreamFpsRange(30, listOf(Range(15, 45), Range(30, 30)), CameraHelper.Facing.BACK),
        )
    }

    @Test
    fun `a range outside the target keeps the library's first entry`() {
        assertEquals(
            Range(60, 60),
            selectStreamFpsRange(30, listOf(Range(60, 60)), CameraHelper.Facing.BACK),
        )
    }

    @Test
    fun `the discard rule of the library is honoured`() {
        // Pixel 4a wirft 30/15-fps-Bereiche weg; hier simuliert, damit der nachgebaute
        // Filter nachweislich angewendet wird und nicht nur existiert.
        assertEquals(
            Range(30, 30),
            selectStreamFpsRange(60, listOf(Range(30, 30), Range(60, 60)), CameraHelper.Facing.BACK) {
                    range,
                    _,
                ->
                range.upper == 60
            },
        )
    }

    @Test
    fun `no supported range means no claim`() {
        assertNull(selectStreamFpsRange(30, emptyList(), CameraHelper.Facing.BACK))
    }

    @Test
    fun `the context line carries all five probe values in a stable order`() {
        val text = describeCameraError(
            path = CameraErrorPath.STREAM,
            cameraId = "5",
            isStreaming = true,
            isRecording = false,
            environment = CameraEnvironment(
                availableIds = listOf("0", "5"),
                concurrentGroups = listOf(listOf("0", "1")),
            ),
            request = "1920x1080@30",
            resolution = "1920x1080",
            fpsRange = "30-30",
            facing = "back",
            attempt = 2,
        )

        assertEquals(
            "path=stream cameraId=5 available=[0,5] concurrent=[0,1] " +
                "streaming=true recording=false request=1920x1080@30 " +
                "resolved=1920x1080 fpsRange=30-30 facing=back attempt=2",
            text,
        )
    }

    @Test
    fun `the facing is named so it can be compared with the camera id`() {
        assertEquals("back", describeFacing(CameraHelper.Facing.BACK))
        assertEquals("front", describeFacing(CameraHelper.Facing.FRONT))
        assertNull(describeFacing(null))
    }

    @Test
    fun `unknown probe values are omitted instead of reported as zero`() {
        val text = describeCameraError(
            path = CameraErrorPath.STREAM,
            cameraId = "5",
            isStreaming = true,
            isRecording = false,
            environment = CameraEnvironment(),
        )

        assertFalse(text.contains("request="))
        assertFalse(text.contains("resolved="))
        assertFalse(text.contains("fpsRange="))
        assertFalse(text.contains("facing="))
        assertFalse(text.contains("attempt="))
    }
}

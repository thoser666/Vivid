package com.vivid.feature.streaming

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.video.CameraCallbacks
import com.pedro.library.multiple.MultiCamera2
import com.pedro.library.multiple.MultiDisplay
import com.pedro.library.multiple.MultiFromFile
import com.pedro.library.multiple.MultiType
import com.pedro.library.view.GlStreamInterface
import com.vivid.core.data.CameraMode
import com.vivid.core.data.EncoderCapabilities
import com.vivid.core.data.EncoderPreset
import com.vivid.core.data.ResolvedEncoderConfig
import com.vivid.core.data.VideoCodecPreference
import com.vivid.feature.streaming.source.DisplayFactory
import com.vivid.feature.streaming.source.PlayerFactory
import com.vivid.feature.streaming.source.VideoSourceRegistry
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val LIVE_URL = "rtmp://localhost/live/stream"

/**
 * Geräte-Fallback für die gebündelten Kamerafehler (#500/#499/#350/#336/#412).
 *
 * Der Stream-Pfad wiederholte einen gescheiterten Session-Aufbau bisher nicht: `Configuration
 * failed` landete nur im Log, der Nutzer sah den rohen RootEncoder-Text oder einen falschen
 * Encoder-Fehler. Jetzt gilt während `Preparing` genau **ein** Fallback mit sicherem Profil
 * (720p/30, H.264), danach ein klarer lokalisierter Fehler. Ein Open-/Disconnect-Fehler hat
 * keinen Profil-Fallback, sondern beendet den Start sofort mit der passenden Geräte-Meldung.
 * Eine getrennte Kamera während des Sendens beendet den Stream sauber statt ihn ohne Bilder
 * weiterlaufen zu lassen.
 */
class StreamingEngineDeviceFallbackTest {

    private lateinit var context: Context
    private lateinit var camera: MultiCamera2
    private lateinit var streamingEngine: StreamingEngine
    private var callbacks: CameraCallbacks? = null
    private var checkers: List<ConnectChecker> = emptyList()
    private var scheduledRecoveries = 0
    private var cameraStreaming = false
    private var prepareVideoCalls = 0

    @BeforeEach
    fun setUp() {
        context = mockk(relaxed = true)
        every { context.getSystemService(Context.WINDOW_SERVICE) } returns
            mockk<android.view.WindowManager>(relaxed = true)
        every { context.checkSelfPermission(Manifest.permission.CAMERA) } returns
            PackageManager.PERMISSION_GRANTED
        camera = mockk(relaxed = true)
        every { camera.prepareAudio() } returns true
        every { camera.isStreaming } answers { cameraStreaming }
        every { camera.isRecording } returns false
        every { camera.currentCameraId } returns "5"
        every { camera.glInterface } returns mockk<GlStreamInterface>(relaxed = true)
        every { camera.setCameraCallbacks(any()) } answers { callbacks = firstArg() }
        every { camera.prepareVideo() } returns true
        every { camera.prepareVideo(any(), any(), any(), any(), any(), any()) } answers {
            prepareVideoCalls += 1
            true
        }
        every { camera.startStream(any(), any(), any()) } answers {
            cameraStreaming = true
        }
        every { camera.stopStream() } answers {
            cameraStreaming = false
        }

        streamingEngine = StreamingEngine(
            context,
            object : CameraFactory {
                override fun create(connectCheckers: List<ConnectChecker>): MultiCamera2 {
                    checkers = connectCheckers
                    return camera
                }
            },
            object : DisplayFactory {
                override fun create(connectCheckers: List<ConnectChecker>): MultiDisplay =
                    mockk(relaxed = true)
            },
            object : PlayerFactory {
                override fun create(connectCheckers: List<ConnectChecker>): MultiFromFile =
                    mockk(relaxed = true)
            },
            VideoSourceRegistry(),
        )
        streamingEngine.timeSource = { 1_000L }
        streamingEngine.readBitrateDiagnostics = {
            EncoderBitrateDiagnostics("test.encoder", EncoderBitrateMode.CBR, true, 6_000)
        }
        streamingEngine.displayRotationDegrees = { 0 }
        streamingEngine.cameraAvailability = { true }
        streamingEngine.encoderCapabilities = object : EncoderCapabilities {
            override fun supports(mime: String, width: Int, height: Int, fps: Int) = true
        }
        streamingEngine.captureCapabilities = { CameraCaptureCapabilities { _, _, _ -> true } }
        streamingEngine.scheduleRecoveryPreview = { _, _ -> scheduledRecoveries += 1 }
        streamingEngine.launchCameraOpen = { it() }
        streamingEngine.runOnMain = { it() }
        streamingEngine.initializeCamera()
        streamingEngine.configureEncoder(
            ResolvedEncoderConfig(VideoCodecPreference.H265, EncoderPreset.S_4K60, false),
            autoFallback = true,
        )
    }

    private fun startPreparing() {
        streamingEngine.startStream(LIVE_URL)
        assertEquals(
            StreamingState.Preparing,
            streamingEngine.streamingState.value,
            "Vorbedingung: der Streamstart wartet auf die Kamera",
        )
    }

    @Test
    fun `failed stream configure retries once with the safe device profile`() {
        startPreparing()
        assertEquals(1, prepareVideoCalls)

        callbacks!!.onCameraError("Configuration failed")

        assertEquals(
            CameraModeNotice.DEVICE_FALLBACK,
            streamingEngine.cameraModeStatus.value.notice,
            "der Nutzer sieht, dass das Standardprofil verwendet wird",
        )
        assertEquals(CameraMode.STANDARD, streamingEngine.cameraModeStatus.value.applied)
        verify(atLeast = 1) { camera.stopStream() }
        verify(exactly = 1) { camera.prepareVideo(1280, 720, 30, any(), any(), any()) }
        verify(atLeast = 1) { camera.setVideoCodec(VideoCodec.H264) }
        verify(atLeast = 1) { camera.startStream(MultiType.RTMP, 0, LIVE_URL) }
        assertEquals(2, prepareVideoCalls, "ein normaler Aufbau plus genau ein Fallback")
        assertEquals(
            StreamingState.Preparing,
            streamingEngine.streamingState.value,
            "der Fallback startet den Streamstart neu, statt den Nutzer zu blockieren",
        )
    }

    @Test
    fun `create capture session failure also uses the device fallback`() {
        startPreparing()

        callbacks!!.onCameraError("Create capture session failed: CAMERA_DISCONNECTED (2)")

        assertEquals(CameraModeNotice.DEVICE_FALLBACK, streamingEngine.cameraModeStatus.value.notice)
        verify(exactly = 1) { camera.prepareVideo(1280, 720, 30, any(), any(), any()) }
        assertEquals(2, prepareVideoCalls)
    }

    @Test
    fun `a second session failure ends the stream with a clear configuration error`() {
        startPreparing()
        callbacks!!.onCameraError("Configuration failed")

        callbacks!!.onCameraError("Configuration failed")

        assertEquals(
            StreamingState.Failed(reasonRes = R.string.streaming_error_camera_configuration),
            streamingEngine.streamingState.value,
            "nach dem einen Fallback nennt Vivid die Ursache verständlich",
        )
        assertEquals(2, prepareVideoCalls, "kein zweiter Fallback und keine Schleife")
        assertEquals(1, scheduledRecoveries, "die Vorschau wird einmal verzögert wiederhergestellt")
        verify(atLeast = 1) { camera.stopStream() }
    }

    @Test
    fun `an open failure uses the device message without a profile retry`() {
        startPreparing()

        callbacks!!.onCameraError("Open camera 5 failed")

        assertEquals(
            StreamingState.Failed(reasonRes = R.string.streaming_error_camera_busy),
            streamingEngine.streamingState.value,
        )
        assertEquals(1, prepareVideoCalls, "eine nicht verfügbare Kamera wird nicht mit anderem Profil geöffnet")
        assertEquals(1, scheduledRecoveries)
        verify(atLeast = 1) { camera.stopStream() }
    }

    @Test
    fun `a camera disconnect while live stops the stream cleanly`() {
        startPreparing()
        checkers.first().onConnectionSuccess()
        assertEquals(StreamingState.Streaming, streamingEngine.streamingState.value)

        callbacks!!.onCameraDisconnected()

        assertEquals(
            StreamingState.Failed(reasonRes = R.string.streaming_error_camera_disconnected),
            streamingEngine.streamingState.value,
            "ein Stream ohne Kamerabilder wird beendet und klar gemeldet",
        )
        assertTrue(
            streamingEngine.targetStates.value.all { it.status == StreamTargetStatus.FAILED },
            "auch die Ziele tragen den Fehlerzustand",
        )
        assertEquals(1, scheduledRecoveries)
        verify(atLeast = 1) { camera.stopStream() }
    }

    @Test
    fun `a fresh user start gets a fresh fallback budget`() {
        startPreparing()
        callbacks!!.onCameraError("Configuration failed")
        callbacks!!.onCameraError("Configuration failed")
        assertEquals(2, prepareVideoCalls)

        clearMocks(camera, answers = false, recordedCalls = true)
        streamingEngine.startStream(LIVE_URL)
        callbacks!!.onCameraError("Configuration failed")

        verify(exactly = 1) { camera.prepareVideo(1280, 720, 30, any(), any(), any()) }
        assertEquals(CameraModeNotice.DEVICE_FALLBACK, streamingEngine.cameraModeStatus.value.notice)
    }
}

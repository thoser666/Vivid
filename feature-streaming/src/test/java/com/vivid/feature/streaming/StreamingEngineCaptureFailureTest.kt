package com.vivid.feature.streaming

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.pedro.common.ConnectChecker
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
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import timber.log.Timber

private const val LIVE_URL = "rtmp://localhost/live/stream"

/** Wartezeit auf den asynchronen Fehlerpfad (siehe `awaitCaptureFailure`). */
private const val CAPTURE_FAILURE_TIMEOUT_MS = 5_000L

/**
 * Fehlerpfad der High-Speed-Bridge (#497, „High-speed camera disconnected“).
 *
 * [HighSpeedGlBridge] meldet eine getrennte Kamera (`onDisconnected`), einen
 * Kamera-Fehler oder eine gescheiterte Session über `onFailure`; die Engine
 * reicht das an [StreamingEngine.handleExperimentalCaptureFailure] weiter. Der
 * Pfad warf bisher nur eine Log-Zeile — der Stream lief ohne Bilder weiter und
 * die Vorschau zeigte „experimentell“ statt der Ursache.
 *
 * Geprüft wird der Vertrag dieses Pfads: Bridge und Stream werden gestoppt
 * (Ziele, geteilter Encoder, Bridge-Ressourcen) und der UI-Zustand meldet
 * [CameraModeNotice.CAPTURE_FAILED] — der einzige Ort, an dem die getrennte
 * Kamera im Vordergrund ankommt.
 */
class StreamingEngineCaptureFailureTest {

    private lateinit var camera: MultiCamera2
    private lateinit var gl: GlStreamInterface
    private lateinit var streamingEngine: StreamingEngine
    private lateinit var capture: ExperimentalCapture

    private var checkers: List<ConnectChecker> = emptyList()

    /** Callback, den die Engine an die Bridge übergibt (`onFailure`). */
    private var bridgeFailure: ((Throwable) -> Unit)? = null

    @BeforeEach
    fun setUp() {
        camera = mockk(relaxed = true)
        gl = mockk(relaxed = true)
        every { camera.glInterface } returns gl
        every { camera.zoomRange } returns null
        every { camera.currentCameraId } returns "0"
        every { camera.isStreaming } returns false
        every { camera.prepareAudio() } returns true
        every { camera.prepareVideo() } returns true
        every { camera.prepareVideo(any(), any(), any(), any(), any(), any()) } returns true

        val context = mockk<Context>(relaxed = true)
        every { context.getSystemService(Context.WINDOW_SERVICE) } returns
            mockk<android.view.WindowManager>(relaxed = true)
        every { context.checkSelfPermission(Manifest.permission.CAMERA) } returns
            PackageManager.PERMISSION_DENIED

        val adapter = mockk<RootEncoderExternalCapture>(relaxed = true)
        every { adapter.prepare(any(), any(), any()) } returns gl
        capture = mockk(relaxed = true)
        every { capture.prepare() } returns true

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
        streamingEngine.encoderCapabilities = object : EncoderCapabilities {
            override fun supports(mime: String, width: Int, height: Int, fps: Int) = true
        }
        streamingEngine.captureCapabilities = { CameraCaptureCapabilities { _, _, _ -> true } }
        streamingEngine.cameraAvailability = { true }
        streamingEngine.scheduleRecoveryPreview = { _, _ -> }
        // Wie in den Nachbartests: Vorbereitung, Kamera-Open und Main-Rückkehr
        // laufen inline, damit die Reihenfolge deterministisch bleibt.
        streamingEngine.launchCameraPreparation = { it() }
        streamingEngine.launchCameraOpen = { it() }
        streamingEngine.runOnMain = { it() }
        streamingEngine.externalCaptureFactory = { adapter }
        streamingEngine.experimentalProfile = { _, _ ->
            ExperimentalCameraProfile(
                ResolvedEncoderConfig(VideoCodecPreference.H264, EncoderPreset.FHD60, false),
                120,
                "encoder",
                "decoder",
            )
        }
        streamingEngine.experimentalCaptureFactory = { _, _, _, onFailure ->
            bridgeFailure = onFailure
            capture
        }
    }

    /** Startet den Stream über die Bridge bis zum laufenden Transport. */
    private fun startThroughBridge() {
        streamingEngine.initializeCamera()
        assertTrue(streamingEngine.configureCameraMode(CameraMode.EXPERIMENTAL_60_FPS))
        streamingEngine.startStream(LIVE_URL)
        assertEquals(
            CameraMode.EXPERIMENTAL_60_FPS,
            streamingEngine.cameraModeStatus.value.applied,
            "Vorbedingung: die Bridge trägt den Stream",
        )

        // RootEncoder meldet den laufenden Transport zurück (im Test ersetzt).
        every { camera.isStreaming } returns true
        // Ein Checker je Ziel-Slot (die Engine legt MAX_STREAM_TARGETS an); der
        // Stream hat ein Ziel, also meldet Slot 0 den laufenden Transport.
        checkers.first().onConnectionSuccess()
        assertEquals(
            StreamingState.Streaming,
            streamingEngine.streamingState.value,
            "Vorbedingung: der Stream läuft",
        )
    }

    @Test
    fun `a failed high-speed bridge stops the stream and reports CAPTURE_FAILED`() {
        startThroughBridge()
        val failure = bridgeFailure ?: error("Die Engine hat keinen Fehler-Callback an die Bridge gegeben")
        val logs = mutableListOf<Pair<Int, String>>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                logs += priority to message
            }
        }

        Timber.plant(tree)
        try {
            failure(IllegalStateException("High-speed camera disconnected"))
        } finally {
            Timber.uproot(tree)
        }

        assertTrue(
            logs.any {
                it.first == android.util.Log.WARN &&
                    it.second.startsWith("Experimental camera capture failed")
            },
            "eine getrennte Hochgeschwindigkeits-Kamera ist ein erwarteter Gerätezustand (Timber.w): $logs",
        )
        assertTrue(
            logs.none { it.first >= android.util.Log.ERROR },
            "kein Sentry-Event für einen behandelten Gerätezustand: $logs",
        )
        val status = awaitCaptureFailure()
        assertEquals(
            StreamingState.Idle,
            streamingEngine.streamingState.value,
            "eine getrennte Kamera beendet den Stream statt ihn ohne Bilder weiterlaufen zu lassen",
        )
        verify { camera.stopStream(MultiType.RTMP, 0) }
        verify { camera.stopStream() }
        verify { capture.close() }
        assertFalse(status.preparing, "der Fehlerzustand ersetzt die Vorbereitung, statt sie zu erben")
        assertEquals(
            CameraMode.STANDARD,
            status.applied,
            "nach dem Ausfall der Hochgeschwindigkeits-Kamera gilt der Geräte-Fallback auf den Standardmodus",
        )
    }

    @Test
    fun `after a bridge failure the next start uses standard capture`() {
        startThroughBridge()
        val failure = bridgeFailure ?: error("Die Engine hat keinen Fehler-Callback an die Bridge gegeben")
        failure(IllegalStateException("High-speed camera disconnected"))
        awaitCaptureFailure()

        every { camera.isStreaming } returns false
        streamingEngine.startStream(LIVE_URL)

        verify { camera.prepareVideo() }
        assertEquals(
            CameraMode.STANDARD,
            streamingEngine.cameraModeStatus.value.applied,
            "der nächste Start nach dem Bridge-Ausfall nimmt den Standardpfad",
        )
    }

    /**
     * Der Fehler kommt aus einem Bridge-Thread; die Behandlung läuft deshalb auf
     * [StreamingEngine.captureScope] (IO-Dispatcher) und ist nicht synchron mit
     * dem Callback. Das Setzen der Notice ist die **letzte** Anweisung des
     * Fehlerpfads — wer sie gesehen hat, hat auch die Stopps davor gesehen.
     */
    private fun awaitCaptureFailure(): CameraModeStatus = runBlocking {
        withTimeout(CAPTURE_FAILURE_TIMEOUT_MS) {
            streamingEngine.cameraModeStatus.first { it.notice == CameraModeNotice.CAPTURE_FAILED }
        }
    }
}

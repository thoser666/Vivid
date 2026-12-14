package com.vivid.feature.streaming

import android.content.Context
import com.pedro.common.ConnectChecker
import com.pedro.library.multiple.MultiCamera2
import com.pedro.library.multiple.MultiDisplay
import com.pedro.library.multiple.MultiFromFile
import com.pedro.library.multiple.MultiType
import com.pedro.library.view.GlStreamInterface
import com.vivid.core.data.PrivacyZone
import com.vivid.feature.streaming.source.DisplayFactory
import com.vivid.feature.streaming.source.PlayerFactory
import com.vivid.feature.streaming.source.VideoSourceKind
import com.vivid.feature.streaming.source.VideoSourceRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Deckt die Filter-/Effekt-API der [StreamingEngine] ab: Idle-Guards (vor
 * `initializeCamera` bzw. ohne GL-Interface) und die camera-attached Pfade
 * mit gemocktem [GlStreamInterface].
 *
 * JVM-Realität: RootEncoder-Render-Klassen werfen im Unit-Test (GL/Bitmap
 * nicht gemockt), die Fabriken fangen das und liefern null — die Engine
 * verdrahtet dann korrekt `clearFilters()`. Genau dieses Verhalten wird
 * hier verifiziert (App-Verhalten auf dem Gerät: echte Renders via setFilter).
 * Die Controller-Logik selbst decken LowLightBoostControllerTest /
 * VideoFilterControllerTest / LutControllerTest ab.
 */
class StreamingEngineFiltersTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var context: Context
    private lateinit var camera: MultiCamera2
    private lateinit var glStreamInterface: GlStreamInterface
    private lateinit var cameraFactory: CameraFactory
    private lateinit var displayFactory: DisplayFactory
    private lateinit var playerFactory: PlayerFactory

    /** Der gemockte RootEncoder-Player hinter der PlayerFactory (Replay-Quelle). */
    private lateinit var replayPlayer: MultiFromFile

    private lateinit var streamingEngine: StreamingEngine

    @BeforeEach
    fun setUp() {
        context = mockk(relaxed = true)
        every { context.getSystemService(Context.WINDOW_SERVICE) } returns mockk<android.view.WindowManager>(relaxed = true)
        // ReplayStorage leitet aus context.filesDir ab — im JVM-Test ein echtes
        // Temp-Verzeichnis, damit kein Mock-File mit null-path durchs API läuft.
        every { context.filesDir } returns tempDir
        camera = mockk(relaxed = true)
        every { camera.prepareAudio() } returns true
        every { camera.prepareVideo() } returns true
        glStreamInterface = mockk(relaxed = true)
        every { camera.glInterface } returns glStreamInterface
        cameraFactory = object : CameraFactory {
            override fun create(connectCheckers: List<ConnectChecker>): MultiCamera2 = camera
        }
        displayFactory = object : DisplayFactory {
            override fun create(connectCheckers: List<ConnectChecker>): MultiDisplay = mockk(relaxed = true)
        }
        replayPlayer = mockk(relaxed = true)
        playerFactory = object : PlayerFactory {
            override fun create(connectCheckers: List<ConnectChecker>): MultiFromFile = replayPlayer
        }
        streamingEngine = StreamingEngine(
            context,
            cameraFactory,
            displayFactory,
            playerFactory,
            VideoSourceRegistry(),
        )
        streamingEngine.readBitrateDiagnostics = {
            EncoderBitrateDiagnostics("test.encoder", EncoderBitrateMode.CBR, true, 6_000)
        }
        // Fehlerpfad-Tests stossen die Vorschau-Wiederherstellung an; deren
        // Produktions-Default ist `Handler.postDelayed` (JVM-Stub wirft).
        streamingEngine.scheduleRecoveryPreview = { _, _ -> }
        // A1: Kamera-Open laeuft im Produktionspfad im Hintergrund — hier inline.
        streamingEngine.launchCameraOpen = { it() }
        streamingEngine.runOnMain = { it() }
    }

    // ------------------------------------------------------------------
    // Idle-Guards: ohne Kamera/GL bleibt alles No-Op (kein Crash).
    // ------------------------------------------------------------------

    @Test
    fun `setVideoFilter returns false before the camera is initialized`() {
        assertFalse(streamingEngine.setVideoFilter(VideoFilter.GRAYSCALE))
        assertEquals(VideoFilter.NONE, streamingEngine.activeFilter.value)
    }

    @Test
    fun `nextVideoFilter without a camera keeps NONE`() {
        assertEquals(VideoFilter.NONE, streamingEngine.nextVideoFilter())
    }

    @Test
    fun `toggleLowLightBoost returns false before the camera is initialized`() {
        assertFalse(streamingEngine.toggleLowLightBoost())
        assertFalse(streamingEngine.lowLightBoostEnabled.value)
    }

    @Test
    fun `setLutPreset returns false before the camera is initialized`() {
        assertFalse(streamingEngine.setLutPreset(LutPreset.WARM))
        assertEquals(LutPreset.NONE, streamingEngine.activeLutPreset.value)
    }

    @Test
    fun `setColorSpace returns false before the camera is initialized`() {
        assertFalse(streamingEngine.setColorSpace(ColorSpace.DISPLAY_P3))
        assertEquals(ColorSpace.SRGB, streamingEngine.activeColorSpace.value)
    }

    @Test
    fun `selectLens and getAvailableLenses are safe without a camera`() {
        assertFalse(streamingEngine.selectLens("0"))
        assertTrue(streamingEngine.getAvailableLenses().isEmpty())
    }

    @Test
    fun `manual focus is a no-op without a camera`() {
        // Darf nicht werfen (safe-call in der Engine).
        streamingEngine.setManualFocusDistance(2.5f)
    }

    @Test
    fun `capability probes are false without a camera`() {
        assertFalse(streamingEngine.hasIsoControl())
        assertFalse(streamingEngine.hasEvControl())
    }

    @Test
    fun `replay controls are safe without a camera`() = runTest {
        // startReplay braucht die Kamera (ReplayRecorder), darf nicht werfen.
        assertFalse(streamingEngine.startReplay(0L))
        assertNull(streamingEngine.stopReplay())
        streamingEngine.pruneReplays()
        assertEquals(ReplayState.Idle, streamingEngine.replayState.first())
    }

    @Test
    fun `useReplayAsSource switches to the replay source and exposes the file`() {
        val file = File(tempDir, "replay-use.mp4").apply { writeText("x") }
        every { replayPlayer.prepareVideo(file.absolutePath) } returns true
        every { replayPlayer.prepareAudio(file.absolutePath) } returns true

        val ok = streamingEngine.useReplayAsSource(file)

        assertTrue(ok)
        assertEquals(VideoSourceKind.REPLAY, streamingEngine.activeSourceKind.value)
        assertEquals(file, streamingEngine.activeReplayFile)
    }

    @Test
    fun `useReplayAsSource keeps the previous source when the file cannot be prepared`() {
        val file = File(tempDir, "replay-bad.mp4").apply { writeText("x") }
        every { replayPlayer.prepareVideo(file.absolutePath) } returns false

        val ok = streamingEngine.useReplayAsSource(file)

        assertFalse(ok)
        assertEquals(VideoSourceKind.CAMERA, streamingEngine.activeSourceKind.value)
        assertNull(streamingEngine.activeReplayFile)
    }

    @Test
    fun `replay source streams and stops via the engine`() {
        val file = File(tempDir, "replay-stream.mp4").apply { writeText("x") }
        every { replayPlayer.prepareVideo(file.absolutePath) } returns true
        every { replayPlayer.prepareAudio(file.absolutePath) } returns true
        streamingEngine.useReplayAsSource(file)

        streamingEngine.startStream("rtmp://live.example/app")

        assertEquals(StreamingState.Preparing, streamingEngine.streamingState.value)
        verify { replayPlayer.startStream(MultiType.RTMP, 0, "rtmp://live.example/app") }

        streamingEngine.stopStream()

        assertEquals(StreamingState.Idle, streamingEngine.streamingState.value)
        verify { replayPlayer.stopStream(MultiType.RTMP, 0) }
    }

    @Test
    fun `reset helpers are no-ops without a camera`() {
        streamingEngine.resetVideoFilter()
        streamingEngine.resetLowLightBoost()
        streamingEngine.resetLut()
        assertEquals(VideoFilter.NONE, streamingEngine.activeFilter.value)
    }

    // ------------------------------------------------------------------
    // Camera-attached Pfade: Engine verdrahtet Controller -> GL-Interface.
    // JVM: Render-Fabrik liefert null -> Engine ruft clearFilters() auf.
    // ------------------------------------------------------------------

    @Test
    fun `setVideoFilter updates state and wires the null render to clearFilters`() = runTest {
        streamingEngine.initializeCamera()

        assertTrue(streamingEngine.setVideoFilter(VideoFilter.GRAYSCALE))
        assertEquals(VideoFilter.GRAYSCALE, streamingEngine.activeFilter.value)
        verify(exactly = 1) { glStreamInterface.clearFilters() }
        verify(exactly = 0) { glStreamInterface.setFilter(any()) }
    }

    @Test
    fun `setVideoFilter NONE clears the filters`() = runTest {
        streamingEngine.initializeCamera()

        assertTrue(streamingEngine.setVideoFilter(VideoFilter.NONE))
        assertEquals(VideoFilter.NONE, streamingEngine.activeFilter.value)
        verify(exactly = 1) { glStreamInterface.clearFilters() }
    }

    @Test
    fun `nextVideoFilter cycles through filters and clears on the gl interface`() = runTest {
        streamingEngine.initializeCamera()

        val first = streamingEngine.nextVideoFilter()
        val second = streamingEngine.nextVideoFilter()
        assertTrue(first != VideoFilter.NONE)
        assertTrue(second != first)
        assertEquals(second, streamingEngine.activeFilter.value)
        verify(exactly = 2) { glStreamInterface.clearFilters() }
    }

    @Test
    fun `toggleLowLightBoost toggles state and wires clearFilters`() = runTest {
        streamingEngine.initializeCamera()

        assertTrue(streamingEngine.toggleLowLightBoost())
        assertTrue(streamingEngine.lowLightBoostEnabled.value)

        assertFalse(streamingEngine.toggleLowLightBoost())
        assertFalse(streamingEngine.lowLightBoostEnabled.value)

        // Beide Toggles: Render null (JVM) -> jeweils clearFilters.
        verify(exactly = 2) { glStreamInterface.clearFilters() }
    }

    @Test
    fun `setLutPreset selects the preset and wires clearFilters`() = runTest {
        streamingEngine.initializeCamera()

        // setPreset liefert true, sobald sich der Preset ändert — unabhängig
        // davon, ob die Render-Erzeugung im JVM-Test gelang (hier: null).
        assertTrue(streamingEngine.setLutPreset(LutPreset.WARM))
        assertEquals(LutPreset.WARM, streamingEngine.activeLutPreset.value)
        verify(exactly = 1) { glStreamInterface.clearFilters() }

        // Gleicher Preset -> false, keine weitere GL-Aktion.
        assertFalse(streamingEngine.setLutPreset(LutPreset.WARM))
        verify(exactly = 1) { glStreamInterface.clearFilters() }
    }

    @Test
    fun `setColorSpace updates the state without a filter crash`() = runTest {
        streamingEngine.initializeCamera()

        streamingEngine.setColorSpace(ColorSpace.APPLE_LOG)
        assertEquals(ColorSpace.APPLE_LOG, streamingEngine.activeColorSpace.value)
    }

    @Test
    fun `resetLut returns the preset to NONE`() = runTest {
        streamingEngine.initializeCamera()

        streamingEngine.resetLut()
        assertEquals(LutPreset.NONE, streamingEngine.activeLutPreset.value)
    }

    @Test
    fun `startReplay records via the camera and stop returns to idle`() = runTest {
        streamingEngine.initializeCamera()
        val observedState = streamingEngine.replayState

        // Record must prepare encoders even when no stream is running.
        assertTrue(streamingEngine.startReplay(1_700_000_000_000L))
        verify(exactly = 1) { camera.startRecord(any<String>()) }
        assertTrue(observedState.first() is ReplayState.Recording)
        verify(exactly = 1) { camera.prepareAudio() }
        verify(exactly = 1) { camera.prepareVideo() }

        // stop: Datei existiert nicht wirklich -> Rückgabe null, State Idle.
        assertNull(streamingEngine.stopReplay())
        verify(exactly = 1) { camera.stopRecord() }
        assertEquals(ReplayState.Idle, observedState.first())
    }

    @Test
    fun `recording during streaming does not prepare the running encoders again`() {
        streamingEngine.initializeCamera()
        every { camera.isStreaming } returns true
        assertTrue(streamingEngine.startReplay(1_700_000_000_000L))
        verify(exactly = 0) { camera.prepareAudio() }
        verify(exactly = 0) { camera.prepareVideo() }
        verify(exactly = 1) { camera.startRecord(any<String>()) }
        verify(exactly = 1) { camera.setRecordController(any()) }
    }

    @Test
    fun `failed encoder preparation leaves recording idle`() {
        streamingEngine.initializeCamera()
        every { camera.prepareVideo() } returns false
        assertFalse(streamingEngine.startReplay())
        assertEquals(ReplayState.Idle, streamingEngine.replayState.value)
        verify(exactly = 0) { camera.startRecord(any<String>()) }
    }

    @Test
    fun `starting a stream while recording reuses encoders`() {
        streamingEngine.initializeCamera()
        every { camera.isRecording } returns true
        streamingEngine.startStream(listOf("rtmp://example.com/live"))
        verify(exactly = 0) { camera.prepareAudio() }
        verify(exactly = 0) { camera.prepareVideo() }
        verify(exactly = 1) { camera.startStream(MultiType.RTMP, 0, "rtmp://example.com/live") }
    }

    // ------------------------------------------------------------------
    // P1: Manuelle Zonen (Skizze §5) — Mapping + Idle-Guard.
    // ------------------------------------------------------------------

    @Test
    fun `toPrivacyEllipse flips y and keeps x and radii`() {
        val ellipse = PrivacyZone(
            centerX = 0.25f,
            centerY = 0.75f,
            radiusX = 0.1f,
            radiusY = 0.2f,
        ).toPrivacyEllipse()

        assertEquals(0.25f, ellipse.centerX)
        assertEquals(0.25f, ellipse.centerY)
        assertEquals(0.1f, ellipse.radiusX)
        assertEquals(0.2f, ellipse.radiusY)
    }

    @Test
    fun `setPrivacyZones without a camera is a no-op on the gl path`() {
        streamingEngine.setPrivacyZones(
            listOf(PrivacyZone(0.25f, 0.75f, 0.1f, 0.2f)),
        )

        // Keine GL-Pipeline -> kein Ketten-Rebuild (der Soll-Zustand wird beim
        // Stream-Start nachgeholt).
        verify(exactly = 0) { glStreamInterface.clearFilters() }
    }

    @Test
    fun `setPrivacyZones with a camera applies the mapping and rebuilds the chain`() {
        streamingEngine.initializeCamera()

        streamingEngine.setPrivacyZones(
            listOf(
                PrivacyZone(0.25f, 0.75f, 0.1f, 0.2f),
                PrivacyZone(0.5f, 0.5f, 0.2f, 0.2f),
            ),
        )

        // Mapping + Ketten-Rebuild laufen; die Ellipsen-Uniforms selbst sind
        // Render-Zustand (App-Verifikation auf dem Gerät, wie bei P0).
        verify(atLeast = 1) { glStreamInterface.clearFilters() }
    }

    @Test
    fun `scene edits update an existing compositor without rebuilding the capture chain`() {
        streamingEngine.initializeCamera()
        val graph = com.vivid.core.data.SceneComposition(
            sources = listOf(com.vivid.core.data.SceneSource("camera", com.vivid.core.data.SceneSourceType.CAMERA)),
            layers = listOf(com.vivid.core.data.SceneLayer("camera-layer", "camera")),
        )
        streamingEngine.setSceneComposition(graph)
        val moved = graph.copy(
            layers = listOf(
                graph.layers.single().copy(
                    transform = com.vivid.core.data.SceneTransform(x = 0.2f, width = 0.7f),
                ),
            ),
        )
        streamingEngine.setSceneComposition(moved, animate = false)
        assertEquals(moved, streamingEngine.sceneComposition.value)
        verify(exactly = 0) { glStreamInterface.clearFilters() }
        verify(exactly = 1) {
            glStreamInterface.setFilter(
                match<com.pedro.encoder.input.gl.render.filters.BaseFilterRender> {
                    it is com.vivid.feature.streaming.compositor.gl.SceneFilterChainRender
                },
            )
        }
        streamingEngine.setSceneComposition(null)
        assertNull(streamingEngine.sceneComposition.value)
        verify(exactly = 0) { glStreamInterface.clearFilters() }
        verify(exactly = 1) { glStreamInterface.setFilter(any<com.pedro.encoder.input.gl.render.filters.BaseFilterRender>()) }
    }

    @Test
    fun `scene configuration before camera initialization is retained without GL access`() {
        val graph = com.vivid.core.data.SceneComposition()
        streamingEngine.setSceneComposition(graph)
        assertEquals(graph, streamingEngine.sceneComposition.value)
        verify(exactly = 0) { glStreamInterface.clearFilters() }
        assertTrue(streamingEngine.sceneProducerStates.value.isEmpty())
    }
}

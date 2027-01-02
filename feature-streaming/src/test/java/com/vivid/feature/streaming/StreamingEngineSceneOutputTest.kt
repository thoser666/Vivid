package com.vivid.feature.streaming

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.Surface
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.video.Camera2ApiManager
import com.pedro.library.multiple.MultiCamera2
import com.pedro.library.view.GlStreamInterface
import com.vivid.core.data.*
import com.vivid.feature.streaming.compositor.encoding.MediaPreparationFailure
import com.vivid.feature.streaming.compositor.encoding.SceneEncoderSession
import com.vivid.feature.streaming.compositor.gl.AndroidSceneTextureProvider
import com.vivid.feature.streaming.source.*
import io.mockk.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class StreamingEngineSceneOutputTest {
    @TempDir lateinit var files: File
    private val camera = mockk<MultiCamera2>(relaxed = true)
    private val legacyGl = mockk<GlStreamInterface>(relaxed = true)
    private val sceneGl = mockk<GlStreamInterface>(relaxed = true)
    private val session = mockk<SceneEncoderSession>(relaxed = true)
    private val context = mockk<Context>(relaxed = true)
    private val targets = mutableSetOf<Int>()
    private var recording = false
    private var running = false
    private var checkers = emptyList<ConnectChecker>()
    private var created = 0
    private var sceneEncoderSize = testPoint(1280, 720)
    private fun testPoint(width: Int, height: Int) = android.graphics.Point().apply {
        x = width
        y = height
    }

    private fun graph() = SceneComposition(
        sources = listOf(SceneSource(SCENE_IMAGE, SceneSourceType.IMAGE, "content://image")),
        layers = listOf(SceneLayer("image-layer", SCENE_IMAGE)),
    )

    private fun cameraGraph() = SceneComposition(
        sources = listOf(SceneSource(SCENE_CAMERA, SceneSourceType.CAMERA, "0")),
        layers = listOf(SceneLayer("camera-layer", SCENE_CAMERA)),
    )

    private fun engine(playerFactory: PlayerFactory = mockk(relaxed = true)): StreamingEngine {
        every { camera.glInterface } returns legacyGl
        every { context.filesDir } answers { files }
        every { context.checkSelfPermission(Manifest.permission.CAMERA) } returns PackageManager.PERMISSION_DENIED
        sceneEncoderSize = testPoint(1280, 720)
        every { session.gl } returns sceneGl
        every { sceneGl.encoderSize } answers { sceneEncoderSize }
        every { sceneGl.setEncoderSize(any(), any()) } answers {
            sceneEncoderSize = testPoint(firstArg(), secondArg())
        }
        every { session.isStreaming } answers { targets.isNotEmpty() }
        every { session.isRecording } answers { recording }
        every { sceneGl.isRunning } answers { running }
        every { session.prepare(any(), any(), any(), any()) } returns true
        every { session.lastPreparationFailure } returns null
        every { session.startTarget(any(), any()) } answers {
            targets.add(firstArg())
            running = true
            Unit
        }
        every { session.stopTarget(any()) } answers {
            targets.remove(firstArg<Int>())
            Unit
        }
        every { session.startRecording(any(), any(), any()) } answers {
            recording = true
            running = true
            true
        }
        every { session.stopRecording() } answers { recording = false }
        every { session.startPreview(any(), any(), any()) } answers { running = true }
        every { session.stopPreview() } answers { if (targets.isEmpty() && !recording) running = false }
        return StreamingEngine(
            context,
            object : CameraFactory {
                override fun create(connectCheckers: List<ConnectChecker>) = camera
            },
            mockk(relaxed = true),
            playerFactory,
            VideoSourceRegistry(),
        ).also { engine ->
            engine.sceneSessionFactory = {
                checkers = it
                created++
                session
            }
            engine.dispatchSceneTask = { it() }
            engine.launchCameraOpen = { it() }
            engine.runOnMain = { it() }
            engine.timeSource = { 1_000L }
            engine.sceneFileReadable = { true }
            engine.encoderCapabilities = object : EncoderCapabilities {
                override fun supports(mime: String, width: Int, height: Int, fps: Int) = true
            }
        }
    }

    @Test fun `native scene keeps portrait and saved stream profile settings`() {
        val engine = engine()
        engine.configureStreamVideo(
            AppSettings(
                appOrientation = AppOrientation.PORTRAIT,
                videoBitrateKbps = 4_500,
                keyframeIntervalSeconds = 3,
            ),
        )
        engine.configureEncoder(
            ResolvedEncoderConfig(
                VideoCodecPreference.H264,
                EncoderPreset.FHD60,
                false,
                fps = 30,
            ),
            autoFallback = true,
        )
        engine.setSceneComposition(graph())
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        verify(exactly = 1) { session.prepare(match { it.fps == 30 }, true, 4_500, 3) }
        engine.configureStreamVideo(AppSettings(appOrientation = AppOrientation.LANDSCAPE))
        verify(exactly = 1) { session.prepare(any(), any(), any(), any()) }
    }

    @Test fun `scene preview and streaming never enable RootEncoder's internal force render`() {
        val engine = engine()
        val surface = mockk<Surface>(relaxed = true)
        engine.setSceneComposition(graph())
        engine.attachPreview(surface, 640, 360)
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        engine.stopStream()
        verify(exactly = 0) { sceneGl.setForceRender(any(), any()) }
        verify(atLeast = 1) { session.startPreview(any(), any(), any()) }
        verify(atLeast = 1) { session.prepare(any(), any(), any(), any()) }
    }

    @Test fun `image scene starts without camera permission and uses only the scene transport`() {
        val engine = engine()
        val fallbackDriver = mockk<com.pedro.library.view.ForceRenderer>(relaxed = true)
        engine.sceneRenderClock = com.vivid.feature.streaming.compositor.SceneRenderClock(fallbackDriver)
        engine.setSceneComposition(graph())
        assertFalse(engine.sceneNeedsCameraPermission())
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE, SCENE_RTMP_TWO_LIVE))
        assertEquals(1, created)
        verify(exactly = 0) {
            camera.prepareVideo()
            camera.prepareAudio()
            camera.startStream(any(), any(), any())
        }
        verify(exactly = 1) { session.prepare(any(), any(), any(), any()) }
        checkers[0].onConnectionSuccess()
        checkers[1].onConnectionSuccess()
        assertEquals(StreamingState.Streaming, engine.streamingState.value)
        assertEquals(1_000L, engine.streamStartedAtMs.value)
        assertEquals(2, targets.size)
        verify(exactly = 0) { fallbackDriver.start(any()) }
        engine.stopStream()
        assertTrue(targets.isEmpty())
        assertEquals(StreamingState.Idle, engine.streamingState.value)
        assertNull(engine.streamStartedAtMs.value)
    }

    @Test fun `portrait scene preview keeps the composed output axes`() {
        val engine = engine()
        val surface = mockk<Surface>(relaxed = true)
        engine.setSceneComposition(graph().copy(canvasWidth = 720, canvasHeight = 1280))

        engine.attachPreview(surface, 1080, 2400)

        verify { sceneGl.setPreviewIsPortrait(true) }
        verify { sceneGl.setPreviewRotation(0) }
        verify { sceneGl.setAspectRatioMode(com.pedro.encoder.utils.gl.AspectRatioMode.Adjust) }
    }

    @Test fun `landscape scene preview does not swap the composed axes`() {
        val engine = engine()
        val surface = mockk<Surface>(relaxed = true)
        engine.setSceneComposition(graph().copy(canvasWidth = 1280, canvasHeight = 720))

        engine.attachPreview(surface, 2400, 1080)

        // The compositor output is already axis-aligned: landscape must not be reported as portrait.
        verify { sceneGl.setPreviewIsPortrait(false) }
        verify { sceneGl.setPreviewRotation(0) }
        verify { sceneGl.setAspectRatioMode(com.pedro.encoder.utils.gl.AspectRatioMode.Adjust) }
    }

    /**
     * Die Achsen der komponierten Vorschau kommen aus der Leinwand, nicht aus
     * `gl.encoderSize`. Während der Stream läuft, meldet `encoderSize` das
     * Ausgabeformat des Encoders; eine Portrait-Leinwand auf einem
     * Landscape-Stream darf die Vorschau deshalb nicht als Landscape melden.
     *
     * Attach-Aufrufstelle: `attachPreview` bei laufender Szenen-Session
     * (`sceneEncoding()` ⇒ direkt `attachPreviewIfRunning`, ohne `startScenePreview`).
     *
     * Mutationsnachweis: den Composed-Zweig wieder auf
     * `gl.setPreviewIsPortrait(gl.encoderSize.y > gl.encoderSize.x)` stellen ⇒ dieser
     * Fall wird rot (`false` statt `true`), [landscapeCompositionKeepsItsAxes] ebenfalls.
     */
    @Test fun `portrait composition keeps its axes on a landscape stream output`() {
        val engine = engine()
        val surface = mockk<Surface>(relaxed = true)
        engine.setSceneComposition(graph().copy(canvasWidth = 720, canvasHeight = 1280))
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))

        // Der Encoder hat sein eigenes Format: Landscape, obwohl die Leinwand Portrait ist.
        sceneEncoderSize = testPoint(1920, 1080)
        engine.attachPreview(surface, 1080, 2400)

        verify(exactly = 1) { sceneGl.setPreviewIsPortrait(true) }
        verify(exactly = 0) { sceneGl.setPreviewIsPortrait(false) }
        verify(exactly = 1) { sceneGl.setPreviewRotation(0) }
        verify(exactly = 1) { sceneGl.setAspectRatioMode(com.pedro.encoder.utils.gl.AspectRatioMode.Adjust) }
    }

    /** Gegenrichtung: eine Landscape-Leinwand bleibt Landscape, auch wenn der Encoder Portrait meldet. */
    @Test fun `landscape composition keeps its axes on a portrait stream output`() {
        val engine = engine()
        val surface = mockk<Surface>(relaxed = true)
        engine.setSceneComposition(graph().copy(canvasWidth = 1280, canvasHeight = 720))
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))

        sceneEncoderSize = testPoint(720, 1280)
        engine.attachPreview(surface, 2400, 1080)

        verify(exactly = 1) { sceneGl.setPreviewIsPortrait(false) }
        verify(exactly = 0) { sceneGl.setPreviewIsPortrait(true) }
    }

    /**
     * Seitenverhältnis der Vorschau bei nicht-quadratischen Leinwänden.
     *
     * Ein vertauschtes `w`/`h` (gedrehtes Vorschaubild) oder ein quadratisch
     * gerundeter Rahmen fällt hier auf: die Vorschau meldet die Leinwand-Größe,
     * die Achsenmarke folgt der Leinwand, und die Surface-Größe geht unverändert
     * an GL (RootEncoder skaliert sie selbst per `AspectRatioMode.Adjust`).
     *
     * Die Surface hat in jedem Fall ein anderes, aber gleich ausgerichtetes
     * Format als die Leinwand — würde die Achsenmarke der Surface folgen statt
     * der Leinwand, wären die Fälle mit abweichendem Format nicht mehr korrekt.
     */
    @Test fun `non-square compositions keep their preview aspect instead of a swapped frame`() {
        val cases = listOf(
            Triple(1080, 1920, 1080 to 2400), // 9:16 auf einem höheren Portrait-Surface
            Triple(1920, 1080, 2400 to 1080), // 16:9 auf einem breiteren Landscape-Surface
            Triple(1440, 1080, 1920 to 1200), // 4:3
            Triple(540, 1260, 720 to 1680), // 3:7, deutlich schmaler als das Surface
        )
        for ((width, height, surfaceSize) in cases) {
            running = false
            val engine = engine()
            clearMocks(sceneGl, answers = false)
            val surface = mockk<Surface>(relaxed = true)
            engine.setSceneComposition(graph().copy(canvasWidth = width, canvasHeight = height))

            engine.attachPreview(surface, surfaceSize.first, surfaceSize.second)

            val portrait = height > width
            assertEquals(width to height, engine.scenePreviewSize(), "Leinwand $width×$height")
            verify(exactly = 1) { sceneGl.setPreviewResolution(surfaceSize.first, surfaceSize.second) }
            verify(exactly = 1) { sceneGl.setPreviewIsPortrait(portrait) }
            verify(exactly = 0) { sceneGl.setPreviewIsPortrait(!portrait) }
        }
    }

    /**
     * `scenePreviewSize()` folgt derselben Regel wie die Achsen: Bei einer
     * Szenen-Session liefert die Leinwand das Format.
     *
     * Während der Encoder läuft, meldet `encoderSize` das Stream-Format. Laufen
     * Encoder-Format und Leinwand auseinander, muss die Vorschau der Leinwand
     * folgen — sonst steht der Editor-Rahmen quer zum Bild.
     *
     * Mutationsnachweis: `scenePreviewSize()` wieder auf `gl.encoderSize` stellen
     * ⇒ dieser Fall und die Gegenrichtung werden rot, die Legacy-Kontrolle bleibt grün.
     */
    @Test fun `portrait canvas wins over a landscape encoder output in the preview size`() {
        val engine = engine()
        engine.setSceneComposition(graph().copy(canvasWidth = 720, canvasHeight = 1280))
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))

        sceneEncoderSize = testPoint(1920, 1080)

        assertEquals(720 to 1280, engine.scenePreviewSize())
    }

    @Test fun `landscape canvas wins over a portrait encoder output in the preview size`() {
        val engine = engine()
        engine.setSceneComposition(graph().copy(canvasWidth = 1280, canvasHeight = 720))
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))

        sceneEncoderSize = testPoint(720, 1280)

        assertEquals(1280 to 720, engine.scenePreviewSize())
    }

    /** Negativkontrolle: ohne Szenen-Session bleibt das Encoder-Format die Quelle. */
    @Test fun `without a scene session the preview size keeps the encoder format`() {
        val engine = engine()
        engine.initializeCamera()
        every { camera.isStreaming } returns true
        every { legacyGl.isRunning } returns true
        every { legacyGl.encoderSize } returns testPoint(1080, 1920)

        assertEquals(1080 to 1920, engine.scenePreviewSize())
    }

    /**
     * Attach-Aufrufstelle: ein zweites `attachPreview` auf dieselbe Surface. Die
     * Session läuft schon, `startScenePreview` kehrt früh zurück und die Achsen
     * dürfen trotzdem nicht aus dem inzwischen gesetzten Encoder-Format kommen.
     */
    @Test fun `a second preview attach keeps the composition axes instead of the encoder output`() {
        val engine = engine()
        val surface = mockk<Surface>(relaxed = true)
        engine.setSceneComposition(graph().copy(canvasWidth = 720, canvasHeight = 1280))
        engine.attachPreview(surface, 1080, 2400)
        assertTrue(running)

        sceneEncoderSize = testPoint(1920, 1080)
        clearMocks(sceneGl, answers = false)
        engine.attachPreview(surface, 1080, 2400)

        verify(exactly = 1) { sceneGl.setPreviewResolution(1080, 2400) }
        verify(exactly = 1) { sceneGl.setPreviewIsPortrait(true) }
        verify(exactly = 0) { sceneGl.setPreviewIsPortrait(false) }
    }

    /**
     * Negativkontrolle: ohne Szenen-Session bleibt die Achsenwahl der Legacy-Pfad.
     *
     * Ein laufender Legacy-Stream mit gespeicherter Komposition zeichnet die Ebenen
     * zwar über den Filter, seine Ausgabe behält aber die Achsen des Legacy-Encoders.
     * Die Leinwand darf hier nicht durchschlagen: die Landscape-Leinwand würde sonst
     * `setPreviewIsPortrait(false)` erzwingen, während der Legacy-Pfad aus der
     * Encoder-Rotation (`encoderRotationDegrees` 90) `true` und eine
     * Kamerarotation setzt.
     */
    @Test fun `a legacy stream with a saved composition keeps the legacy preview axes`() {
        val engine = engine()
        engine.initializeCamera()
        every { camera.isStreaming } returns true
        every { legacyGl.isRunning } returns true
        engine.setSceneComposition(graph().copy(canvasWidth = 1280, canvasHeight = 720))

        engine.attachPreview(mockk(relaxed = true), 1920, 1080)

        assertEquals(0, created, "a legacy stream must not start a scene session")
        verify(exactly = 1) { legacyGl.setCameraOrientation(any<Int>()) }
        verify(exactly = 1) { legacyGl.setPreviewIsPortrait(true) }
        verify(exactly = 0) { legacyGl.setPreviewIsPortrait(false) }
    }

    @Test fun `scene recording and two streams retain one prepared output until both consumers stop`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        assertTrue(engine.startReplay(100L, includeAudio = false))
        assertTrue(engine.replayState.value is ReplayState.Recording)
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE, SCENE_RTMP_TWO_LIVE))
        verify(exactly = 1) { session.prepare(any(), any(), any(), any()) }
        engine.stopStream()
        assertTrue(recording)
        engine.stopReplay()
        assertFalse(recording)
        assertEquals(ReplayState.Idle, engine.replayState.value)
        verify { session.startRecording(any(), false, any()) }
    }

    @Test fun `idle image preview creates no hardware encoder and scene edits keep its session`() {
        val engine = engine()
        val surface = mockk<Surface>(relaxed = true)
        engine.setSceneComposition(graph())
        engine.attachPreview(surface, 640, 360)
        engine.setSceneComposition(graph().copy(layers = listOf(SceneLayer("image-layer", SCENE_IMAGE, SceneTransform(width = .5f)))))
        assertEquals(1, created)
        verify(exactly = 0) { session.prepare(any(), any(), any(), any()) }
        verify(atLeast = 1) { session.startPreview(surface, 640, 360) }
        engine.detachPreview(surface)
        assertFalse(running)
        engine.setSceneComposition(null)
        verify { session.close() }
        assertNull(engine.sceneComposition.value)
    }

    /**
     * #330: Eine Szenen-Session ohne eigene Kamera läuft, ohne dass die
     * Encoder-Kamera im Bild ist. Die Verdrahtung in `initializeCameraControls`
     * muss für diesen Fall `null` liefern — nicht `encoderControls`. Sonst
     * landet der erste Gestenzug (Zoom, Torch, Stabilisierung, EV, AWB) auf
     * einer Kamera, die die Szene gar nicht zeigt, und ihre Session wird von
     * außen mitgesteuert.
     *
     * Die Fassade selbst deckt [ActiveCameraControlsTest] ab; hier steht nur
     * die Engine-seitige Entscheidung, welcher Controller aufgelöst wird.
     *
     * Mutationsnachweis (Hausregel): `?: encoderControls` zurück in den
     * Szenen-Zweig von `initializeCameraControls` ⇒ dieser Fall wird rot
     * (Null-Interaktionen unten), die übrigen Szenen-Ausgabetests bleiben grün.
     */
    @Test fun `camera-free scene never routes controls to the encoder camera`() {
        val engine = engine()
        engine.initializeCamera()
        engine.setSceneComposition(graph())
        engine.attachPreview(mockk(relaxed = true), 640, 360)
        assertEquals(1, created)

        // Ab hier nur Steuerbefehle — was die Fassade anfasst, steht unten.
        clearMocks(camera, answers = true)

        // Szenen-Session aktiv, aber ohne Kamera-Quelle: neutrale Antworten,
        // kein Erfolg behauptet.
        assertFalse(engine.toggleStabilization())
        assertFalse(engine.toggleTorch())
        assertFalse(engine.setExposure(1))
        assertFalse(engine.setAutoExposure(false))
        assertFalse(engine.setAutoWhiteBalance(true))
        assertFalse(engine.hasWhiteBalanceControl())
        assertTrue(engine.getAvailableLenses().isEmpty())
        engine.zoomBy(2f)
        engine.resetZoom()
        engine.setManualFocusDistance(0.5f)

        // Kein einziger Steuerbefehl darf die Encoder-Kamera erreichen.
        verify(exactly = 0) {
            camera.zoom
            camera.zoomRange
            camera.setZoom(any<Float>())
            camera.enableVideoStabilization()
            camera.disableVideoStabilization()
            camera.enableOpticalVideoStabilization()
            camera.disableOpticalVideoStabilization()
            camera.isVideoStabilizationEnabled
            camera.isOpticalVideoStabilizationEnabled
            camera.enableLantern()
            camera.disableLantern()
            camera.isLanternEnabled
            camera.isLanternSupported
            camera.getExposure()
            camera.setExposure(any<Int>())
            camera.getMinExposure()
            camera.getMaxExposure()
            camera.enableAutoExposure()
            camera.disableAutoExposure()
            camera.isAutoExposureEnabled
            camera.enableAutoWhiteBalance(any<Int>())
            camera.disableAutoWhiteBalance()
            camera.isAutoWhiteBalanceEnabled
            camera.getAutoWhiteBalanceModesAvailable()
            camera.setFocusDistance(any<Float>())
        }
    }

    /**
     * #330: der umgekehrte Übergang — eine Szenen-Session läuft ohne Kamera
     * und bekommt später eine Kamera-Quelle. Die Fassade muss ihre Befehle
     * dann auf deren `Camera2ApiManager` umhängen (nicht auf die Encoder-Kamera,
     * die die Szene nicht zeigt), und beim Entfernen der Quelle wieder auf
     * neutrale Werte zurückfallen.
     *
     * Der Provider liefert `camera(id)` erst nach einem echten GL-Attach, den
     * ein JVM-Test nie fährt; deshalb ersetzt eine Attrappe `sceneTextures`
     * (dasselbe Reflection-Muster wie [sceneRender] für den Renderer).
     *
     * Mutationsnachweis: den Szenen-Zweig in `initializeCameraControls` auf
     * `encoderControls` festlegen ⇒ `toggleTorch` bleibt false, der Befehl
     * landet auf der Encoder-Kamera und der Fall wird rot.
     */
    @Test fun `scene camera takes over controls when a camera source appears`() {
        val engine = engine()
        val encoderCamera = camera
        val sceneCamera = mockk<Camera2ApiManager>(relaxed = true)
        engine.initializeCamera()
        engine.setSceneComposition(graph())
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        assertEquals(1, created)

        // Die Kamera-Quelle kommt in die laufende Szenen-Session dazu.
        engine.setSceneComposition(cameraGraph())
        installSceneTextures(engine, SCENE_CAMERA, sceneCamera)
        clearMocks(encoderCamera, answers = true)
        every { sceneCamera.isLanternEnabled } returnsMany listOf(false, true)

        assertTrue(engine.toggleTorch())
        assertTrue(engine.torchEnabled.value)
        verify(exactly = 1) { sceneCamera.enableLantern() }
        verify(exactly = 0) {
            encoderCamera.enableLantern()
            encoderCamera.disableLantern()
        }

        // Quelle wieder entfernt: neutrale Fassade, keine Kamera wird gesteuert.
        engine.setSceneComposition(graph())
        clearMocks(sceneCamera, answers = true)
        assertFalse(engine.toggleTorch())
        verify(exactly = 0) {
            sceneCamera.enableLantern()
            sceneCamera.disableLantern()
        }
        verify(exactly = 0) {
            encoderCamera.enableLantern()
            encoderCamera.disableLantern()
        }
    }

    @Test fun `one failed target preserves the remaining connection and retired callbacks are ignored`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE, SCENE_RTMP_TWO_LIVE))
        checkers[1].onConnectionSuccess()
        checkers[0].onConnectionFailed("offline")
        assertEquals(setOf(1), targets)
        assertEquals(StreamingState.Streaming, engine.streamingState.value)
        engine.stopStream()
        engine.setSceneComposition(null)
        checkers[1].onConnectionFailed("retired")
        assertEquals(StreamingState.Idle, engine.streamingState.value)
    }

    @Test fun `clearing a composition during recording retains its encoder and creates a default graph`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        engine.startReplay(100L, false)
        engine.setSceneComposition(null)
        assertNotNull(engine.sceneComposition.value)
        assertTrue(recording)
        verify(exactly = 0) { session.close() }
        engine.stopReplay()
    }

    @Test fun `failed encoder preparation restores idle scene preview without starting transports`() {
        val engine = engine()
        val surface = mockk<Surface>(relaxed = true)
        engine.setSceneComposition(graph())
        engine.attachPreview(surface, 640, 360)
        clearMocks(session, answers = false, recordedCalls = true, childMocks = false)
        every { session.prepare(any(), any(), any(), any()) } returns false
        every { session.lastPreparationFailure } returns null
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        verify(exactly = 0) { session.startTarget(any(), any()) }
        verify(atLeast = 1) { session.startPreview(surface, 640, 360) }
        assertEquals(
            StreamingState.Failed(reasonRes = R.string.streaming_error_encoder_preparation),
            engine.streamingState.value,
        )
        assertTrue(running)
    }

    @Test fun `scene audio preparation failure names the audio step in the failed state`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        every { session.prepare(any(), any(), any(), any()) } returns false
        every { session.lastPreparationFailure } returns MediaPreparationFailure.AUDIO
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        assertEquals(
            StreamingState.Failed(reasonRes = R.string.streaming_error_audio_preparation),
            engine.streamingState.value,
        )
        verify(exactly = 0) { session.startTarget(any(), any()) }
    }

    @Test fun `scene video preparation failure names the video step in the failed state`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        every { session.prepare(any(), any(), any(), any()) } returns false
        every { session.lastPreparationFailure } returns MediaPreparationFailure.VIDEO
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        assertEquals(
            StreamingState.Failed(reasonRes = R.string.streaming_error_video_preparation),
            engine.streamingState.value,
        )
        verify(exactly = 0) { session.startTarget(any(), any()) }
    }

    @Test fun `native screen scene offers recording without a camera base source`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        assertTrue(engine.switchSource(VideoSourceKind.SCREEN_CAPTURE))
        assertTrue(engine.canRecordReplay())
        assertFalse(engine.sceneNeedsCameraPermission())
        assertTrue(engine.startReplay(100L, false))
        engine.stopReplay()
    }

    @Test fun `scene added to existing legacy stream starts an independent clock and clearing it retires ticks`() {
        val engine = engine()
        val driver = mockk<com.pedro.library.view.ForceRenderer>(relaxed = true)
        val tick = slot<() -> Unit>()
        every { driver.start(capture(tick)) } just Runs
        engine.sceneRenderClock = com.vivid.feature.streaming.compositor.SceneRenderClock(driver)
        engine.initializeCamera()
        every { camera.isStreaming } returns true
        every { legacyGl.isRunning } returns true
        engine.setSceneComposition(graph())
        tick.captured()
        verify { legacyGl.onFrameAvailable(null) }
        verify(exactly = 0) {
            camera.prepareVideo()
            camera.prepareAudio()
        }
        assertEquals(0, created)
        engine.setSceneComposition(graph().copy(canvasWidth = 1920))
        verify(exactly = 1) { driver.start(any()) }
        engine.setSceneComposition(null)
        clearMocks(legacyGl, answers = false, recordedCalls = true, childMocks = false)
        tick.captured()
        verify(exactly = 0) { legacyGl.onFrameAvailable(any()) }
    }

    @Test fun `stopping a headless legacy stream retires its scene clock`() {
        val engine = engine()
        val driver = mockk<com.pedro.library.view.ForceRenderer>(relaxed = true)
        val tick = slot<() -> Unit>()
        every { driver.start(capture(tick)) } just Runs
        engine.sceneRenderClock = com.vivid.feature.streaming.compositor.SceneRenderClock(driver)
        engine.initializeCamera()
        var live = true
        every { camera.isStreaming } answers { live }
        every { legacyGl.isRunning } answers { live }
        every { camera.stopStream() } answers { live = false }
        engine.setSceneComposition(graph())
        engine.stopStream()
        clearMocks(legacyGl, answers = false, recordedCalls = true, childMocks = false)
        live = true // Even if this old GL is restarted, its retired callback must stay inert.
        tick.captured()
        verify(exactly = 0) { legacyGl.onFrameAvailable(any()) }
    }

    private fun installSceneTextures(
        engine: StreamingEngine,
        sourceId: String,
        camera: Camera2ApiManager,
    ) {
        val textures = mockk<AndroidSceneTextureProvider>(relaxed = true)
        every { textures.camera(sourceId) } returns camera
        StreamingEngine::class.java.getDeclaredField("sceneTextures").apply {
            isAccessible = true
            set(engine, textures)
        }
    }

    private fun sceneRender(engine: StreamingEngine): com.vivid.feature.streaming.compositor.gl.SceneCompositorFilterRender =
        StreamingEngine::class.java.getDeclaredField("sceneRender").run {
            isAccessible = true
            get(engine) as com.vivid.feature.streaming.compositor.gl.SceneCompositorFilterRender
        }

    @Test fun `effect changes reuse the scene renderer queued for the current GL owner`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        engine.attachPreview(mockk(relaxed = true), 640, 360)
        val first = sceneRender(engine)
        engine.setVideoFilter(VideoFilter.GRAYSCALE)
        assertSame(first, sceneRender(engine))
        engine.setVideoFilter(VideoFilter.SEPIA)
        assertSame(first, sceneRender(engine))
        assertFalse(first.isReleased)
    }

    @Test fun `a released scene renderer is replaced after the same GL owner restarts`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        engine.attachPreview(mockk(relaxed = true), 640, 360)
        val first = sceneRender(engine)
        running = false
        first.release()
        assertTrue(first.isReleased)
        running = true
        engine.setVideoFilter(VideoFilter.GRAYSCALE)
        assertNotSame(first, sceneRender(engine))
        assertFalse(sceneRender(engine).isReleased)
    }

    @Test fun `the first filter selection and its replacement reach the existing scene output immediately`() {
        val queued = slot<com.pedro.encoder.input.gl.render.filters.BaseFilterRender>()
        every { sceneGl.setFilter(capture(queued)) } just Runs
        val engine = engine()
        engine.setSceneComposition(graph())
        engine.attachPreview(mockk(relaxed = true), 640, 360)
        val chain = queued.captured as com.vivid.feature.streaming.compositor.gl.SceneFilterChainRender
        val gray = mockk<com.pedro.encoder.input.gl.render.filters.BaseFilterRender>(relaxed = true)
        val sepia = mockk<com.pedro.encoder.input.gl.render.filters.BaseFilterRender>(relaxed = true)
        mockkObject(VideoFilterController.Companion)
        try {
            every { VideoFilterController.createFilterRender(VideoFilter.GRAYSCALE) } returns gray
            every { VideoFilterController.createFilterRender(VideoFilter.SEPIA) } returns sepia
            assertTrue(engine.setVideoFilter(VideoFilter.GRAYSCALE))
            assertSame(gray, chain.requestedChain().last())
            assertTrue(engine.setVideoFilter(VideoFilter.SEPIA))
            assertSame(sepia, chain.requestedChain().last())
            verify(exactly = 1) { sceneGl.setFilter(any<com.pedro.encoder.input.gl.render.filters.BaseFilterRender>()) }
        } finally { unmockkObject(VideoFilterController.Companion) }
    }

    @Test fun `live movie switch uses scene audio without preparing a legacy file encoder`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        assertTrue(engine.startReplay(100L, true))
        val uri = mockk<android.net.Uri>()
        every { uri.scheme } returns "content"
        every { uri.toString() } returns SCENE_CONTENT_MOVIE
        assertTrue(engine.setVideoPlayerUri(uri))
        assertTrue(engine.switchSource(VideoSourceKind.VIDEO_PLAYER))
        val next = engine.sceneComposition.value!!
        assertEquals(graph().sources.first(), next.sources.first { it.id == SCENE_IMAGE })
        val video = next.sources.single { it.type == SceneSourceType.VIDEO }
        assertEquals(SCENE_CONTENT_MOVIE, video.locator)
        verify(exactly = 1) { session.prepare(any(), any(), any(), any()) }
        verify(exactly = 0) { session.close() }
        for (field in listOf("videoPlayerSource", "replaySource")) {
            assertNull(StreamingEngine::class.java.getDeclaredField(field).apply { isAccessible = true }.get(engine))
        }
        assertTrue(recording)
        assertEquals(setOf(0), targets)
    }

    @Test fun `replay routes audio after the first video frame and follows only its current loop identity`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        val replay = File(files, SCENE_REPLAY_MP4).apply { writeBytes(byteArrayOf(1)) }
        val inputs = mutableListOf<com.vivid.feature.streaming.compositor.audio.SceneAudioInput?>()
        every { session.setAudioInput(any(), any()) } answers {
            inputs.add(firstArg())
            Unit
        }
        assertTrue(engine.useReplayAsSource(replay))
        assertTrue(inputs.last()!!.create() is com.pedro.encoder.input.sources.audio.SilenceAudioSource)
        val source = engine.sceneComposition.value!!.sources.single { it.type == SceneSourceType.VIDEO }
        val textures = mockk<com.vivid.feature.streaming.compositor.gl.AndroidSceneTextureProvider>(relaxed = true)
        val identity = Any()
        val playback = com.vivid.feature.streaming.compositor.capture.SceneVideoPlayback(identity, 12.5, 0)
        every { textures.videoPlayback(source.id) } returns playback
        StreamingEngine::class.java.getDeclaredField("sceneTextures").apply { isAccessible = true }.set(engine, textures)
        StreamingEngine::class.java.getDeclaredMethod("sceneSourceReady", String::class.java).apply { isAccessible = true }
            .invoke(engine, source.id)
        assertTrue(inputs.last()!!.create() is com.vivid.feature.streaming.compositor.audio.SceneFileAudioSource)
        val loop = StreamingEngine::class.java.getDeclaredMethod(
            "sceneVideoLooped",
            String::class.java,
            com.vivid.feature.streaming.compositor.capture.SceneVideoPlayback::class.java,
        ).apply { isAccessible = true }
        every { textures.videoPlayback(source.id) } returns playback.copy(positionSeconds = 0.0, cycle = 1)
        loop.invoke(engine, source.id, playback.copy(positionSeconds = 0.0, cycle = 1))
        verify(exactly = 1) { session.seekFileAudio(0.0) }
        loop.invoke(engine, source.id, playback.copy(identity = Any(), positionSeconds = 0.0, cycle = 2))
        verify(exactly = 1) { session.seekFileAudio(any()) }
        verify(exactly = 1) { session.prepare(any(), any(), any(), any()) }
    }

    @Test fun `an unreadable replay leaves the live scene and selected source untouched`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        val previous = engine.activeSourceKind.value
        val file = File(files, "broken.mp4").apply { writeBytes(byteArrayOf(1)) }
        engine.sceneFileReadable = { false }
        assertFalse(engine.useReplayAsSource(file))
        assertEquals(previous, engine.activeSourceKind.value)
        assertEquals(graph(), engine.sceneComposition.value)
        assertNull(engine.activeReplayFile)
        verify(exactly = 0) { session.close() }
    }

    private fun movieUri(name: String) = mockk<android.net.Uri>().also { uri ->
        every { uri.scheme } returns "content"
        every { uri.toString() } returns "content://$name"
    }

    private fun fullImageGraph() = graph().copy(
        sources = List(SceneComposition.MAX_SOURCES) { SceneSource("image-$it", SceneSourceType.IMAGE, "content://image-$it") },
        layers = List(SceneComposition.MAX_SOURCES) { SceneLayer("layer-$it", "image-$it") },
    )

    @Test fun `a rejected live movie change restores its previous document and graph`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        val first = movieUri("first")
        assertTrue(engine.setVideoPlayerUri(first))
        assertTrue(engine.switchSource(VideoSourceKind.VIDEO_PLAYER))
        val full = fullImageGraph()
        engine.setSceneComposition(full)
        assertFalse(engine.setVideoPlayerUri(movieUri("second")))
        val selected = StreamingEngine::class.java.getDeclaredField("sceneVideoUri").apply { isAccessible = true }.get(engine)
        assertSame(first, selected)
        assertEquals(full, engine.sceneComposition.value)
        verify(exactly = 1) { session.prepare(any(), any(), any(), any()) }
    }

    @Test fun `a rejected replay switch restores the previous file selection`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        val first = File(files, "first.mp4").apply { writeBytes(byteArrayOf(1)) }
        val second = File(files, "second.mp4").apply { writeBytes(byteArrayOf(2)) }
        assertTrue(engine.useReplayAsSource(first))
        assertTrue(engine.switchSource(VideoSourceKind.CAMERA))
        val full = fullImageGraph()
        engine.setSceneComposition(full)
        assertFalse(engine.useReplayAsSource(second))
        assertEquals(first, engine.activeReplayFile)
        assertEquals(VideoSourceKind.CAMERA, engine.activeSourceKind.value)
        assertEquals(full, engine.sceneComposition.value)
    }

    private fun verifyLegacyFileHandoff(kind: VideoSourceKind) {
        val old = mockk<com.pedro.library.multiple.MultiFromFile>(relaxed = true)
        val fresh = mockk<com.pedro.library.multiple.MultiFromFile>(relaxed = true)
        for (player in listOf(old, fresh)) {
            every { player.isStreaming } returns false
            every { player.prepareVideo(any<Context>(), any<android.net.Uri>()) } returns true
            every { player.prepareAudio(any<Context>(), any<android.net.Uri>()) } returns true
            every { player.prepareVideo(any<String>()) } returns true
            every { player.prepareAudio(any<String>()) } returns true
        }
        val retiredCallbacks = mutableListOf<List<ConnectChecker>>()
        var allocated = 0
        val factory = object : PlayerFactory {
            override fun create(connectCheckers: List<ConnectChecker>): com.pedro.library.multiple.MultiFromFile {
                retiredCallbacks.add(connectCheckers)
                return if (allocated++ == 0) old else fresh
            }
        }
        val engine = engine(factory)
        val uri = movieUri(SCENE_MOVIE)
        val replay = File(files, SCENE_REPLAY_MP4).apply { writeBytes(byteArrayOf(1)) }
        if (kind == VideoSourceKind.VIDEO_PLAYER) {
            assertTrue(engine.setVideoPlayerUri(uri))
            assertTrue(engine.switchSource(kind))
        } else {
            assertTrue(engine.useReplayAsSource(replay))
        }
        engine.setSceneComposition(graph())
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        verifyOrder {
            old.stopStream()
            session.prepare(any(), any(), any(), any())
        }
        assertEquals(1, allocated)
        checkers[0].onConnectionSuccess()
        retiredCallbacks.first()[0].apply {
            onConnectionStarted("rtmp://retired/live")
            onConnectionFailed("retired")
            onDisconnect()
            onAuthError()
            onNewBitrate(1234)
            onConnectionSuccess()
        }
        assertEquals(StreamingState.Streaming, engine.streamingState.value)
        assertNull(engine.targetStates.value.first().bitrateKbps)
        engine.stopStream()
        engine.setSceneComposition(null)
        assertEquals(1, allocated, "Removing a scene must not eagerly allocate legacy encoders")
        engine.startStream(listOf("rtmp://restored/live"))
        assertEquals(2, allocated)
        if (kind == VideoSourceKind.VIDEO_PLAYER) {
            verify(exactly = 1) {
                fresh.prepareVideo(context, uri)
                fresh.prepareAudio(context, uri)
            }
        } else {
            verify(exactly = 1) {
                fresh.setLoopMode(true)
                fresh.prepareVideo(replay.absolutePath)
                fresh.prepareAudio(replay.absolutePath)
            }
        }
        verify(exactly = 1) { fresh.startStream(com.pedro.library.multiple.MultiType.RTMP, 0, "rtmp://restored/live") }
        retiredCallbacks.last()[0].onConnectionSuccess()
        assertEquals(StreamingState.Streaming, engine.streamingState.value)
    }

    @Test fun `prepared legacy movie encoders retire before native output and restore lazily`() =
        verifyLegacyFileHandoff(VideoSourceKind.VIDEO_PLAYER)

    @Test fun `prepared legacy replay encoders retire before native output and restore lazily`() =
        verifyLegacyFileHandoff(VideoSourceKind.REPLAY)

    @Test fun `a missing legacy movie fails every requested target without allocating a scene output`() {
        val engine = engine()
        assertTrue(engine.switchSource(VideoSourceKind.VIDEO_PLAYER))
        val urls = listOf(SCENE_RTMP_ONE_LIVE, SCENE_RTMP_TWO_LIVE)
        engine.startStream(urls)
        assertTrue(engine.streamingState.value is StreamingState.Failed)
        assertEquals(urls, engine.targetStates.value.map { it.url })
        assertTrue(engine.targetStates.value.all { it.status == StreamTargetStatus.FAILED })
        assertEquals(0, created)
    }

    @Test fun `the selected movie ends once while independent video layers and replay sources loop`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        assertTrue(engine.setVideoPlayerUri(movieUri(SCENE_MOVIE)))
        assertTrue(engine.switchSource(VideoSourceKind.VIDEO_PLAYER))
        val primary = engine.sceneComposition.value!!.sources.single { it.type == SceneSourceType.VIDEO }
        val looping = StreamingEngine::class.java.getDeclaredMethod("sceneVideoLooping", SceneSource::class.java)
            .apply { isAccessible = true }
        assertEquals(false, looping.invoke(engine, primary))
        assertEquals(true, looping.invoke(engine, primary.copy(id = "independent-video", videoLoop = true)))
        val replay = File(files, SCENE_REPLAY_MP4).apply { writeBytes(byteArrayOf(1)) }
        assertTrue(engine.useReplayAsSource(replay))
        val current = engine.sceneComposition.value!!
        val primaryId = current.layers.first { it.followsPrimaryInput }.sourceId
        assertEquals(true, looping.invoke(engine, current.sources.single { it.id == primaryId }))
    }

    @Test fun `main input switches reuse an independent camera without changing its view or source definition`() {
        val engine = engine()
        val movie = SceneSource(SCENE_MOVIE, SceneSourceType.VIDEO, SCENE_CONTENT_MOVIE, videoLoop = false)
        val camera = SceneSource("rear", SceneSourceType.CAMERA, "rear-device")
        val independent = SceneLayer("rear-view", camera.id, SceneTransform(width = .3f, height = .3f))
        val input = SceneComposition(
            sources = listOf(movie, camera),
            primaryInputConfigured = true,
            layers = listOf(SceneLayer("main", movie.id, followsPrimaryInput = true), independent),
        )
        engine.setSceneComposition(input)
        assertTrue(engine.setVideoPlayerUri(movieUri(SCENE_MOVIE)))
        assertTrue(engine.switchSource(VideoSourceKind.VIDEO_PLAYER))
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        assertTrue(engine.switchSource(VideoSourceKind.CAMERA))
        val switched = engine.sceneComposition.value!!
        assertEquals(input.sources, switched.sources)
        assertEquals(camera.id, switched.layers.first().sourceId)
        assertEquals(independent, switched.layers.last())
        assertTrue(engine.switchSource(VideoSourceKind.VIDEO_PLAYER))
        assertEquals(input, engine.sceneComposition.value)
        verify(exactly = 1) { session.prepare(any(), any(), any(), any()) }
    }

    @Test fun `clearing a scene during recording retains the current clip instead of an inactive saved clip`() {
        val engine = engine()
        engine.setSceneComposition(graph())
        assertTrue(engine.setVideoPlayerUri(movieUri("first")))
        assertTrue(engine.switchSource(VideoSourceKind.VIDEO_PLAYER))
        assertTrue(engine.startReplay(100L, false))
        assertTrue(engine.setVideoPlayerUri(movieUri("second")))
        val selected = engine.sceneComposition.value!!.layers.first { it.followsPrimaryInput }.sourceId
        engine.setSceneComposition(null)
        assertEquals(selected, engine.sceneComposition.value!!.sources.single().id)
        assertEquals("content://second", engine.sceneComposition.value!!.sources.single().locator)
        verify(exactly = 1) { session.prepare(any(), any(), any(), any()) }
        verify(exactly = 0) { session.close() }
    }

    @Test fun `lens changes reuse an existing camera producer while the main movie stays selected`() {
        val engine = engine()
        val manager = mockk<android.hardware.camera2.CameraManager>()
        every { context.getSystemService(Context.CAMERA_SERVICE) } returns manager
        every { manager.cameraIdList } returns arrayOf("rear", SCENE_FRONT)
        for ((id, facing) in listOf(
            "rear" to android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK,
            SCENE_FRONT to android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT,
        )) {
            val metadata = mockk<android.hardware.camera2.CameraCharacteristics>()
            every { metadata.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) } returns facing
            every { manager.getCameraCharacteristics(id) } returns metadata
        }
        val movie = SceneSource(SCENE_MOVIE, SceneSourceType.VIDEO, SCENE_CONTENT_MOVIE, videoLoop = false)
        val rear = SceneSource("rear", SceneSourceType.CAMERA, "rear")
        val front = SceneSource(SCENE_FRONT, SceneSourceType.CAMERA, SCENE_FRONT)
        val main = SceneLayer("main", movie.id, followsPrimaryInput = true)
        val frontView = SceneLayer("front-view", front.id)
        val input = SceneComposition(
            sources = listOf(movie, rear, front),
            primaryInputConfigured = true,
            layers = listOf(main, SceneLayer("rear-view", rear.id), frontView),
        )
        engine.setSceneComposition(input)
        assertTrue(engine.setVideoPlayerUri(movieUri(SCENE_MOVIE)))
        assertTrue(engine.switchSource(VideoSourceKind.VIDEO_PLAYER))
        engine.startStream(listOf(SCENE_RTMP_ONE_LIVE))
        val frontManager = mockk<com.pedro.encoder.input.video.Camera2ApiManager>(relaxed = true)
        every { frontManager.getCurrentCameraId() } returns SCENE_FRONT
        every { frontManager.cameraFacing } returns com.pedro.encoder.input.video.CameraHelper.Facing.FRONT
        val textures = mockk<com.vivid.feature.streaming.compositor.gl.AndroidSceneTextureProvider>(relaxed = true)
        every { textures.camera(front.id) } returns frontManager
        every { textures.captureReady(front.id) } returns true
        StreamingEngine::class.java.getDeclaredField("sceneTextures").apply { isAccessible = true }.set(engine, textures)
        val attached = mutableListOf<com.pedro.encoder.input.video.Camera2ApiManager>()
        engine.idleFaceDetectableFactory = {
            attached.add(it)
            mockk(relaxed = true)
        }
        assertTrue(engine.selectLens(SCENE_FRONT))
        assertEquals(listOf(frontManager), attached)
        assertTrue(engine.isFrontCamera())
        val changed = engine.sceneComposition.value!!
        assertEquals(input.sources, changed.sources)
        assertEquals(main, changed.layers.first())
        assertEquals(frontView, changed.layers.last())
        assertEquals(front.id, changed.layers[1].sourceId)
        assertEquals(VideoSourceKind.VIDEO_PLAYER, engine.activeSourceKind.value)
        verify(exactly = 1) { session.prepare(any(), any(), any(), any()) }
    }

    @Test fun `selecting a movie does not turn an independent looping view of the same file into a once only clip`() {
        val engine = engine()
        val loop = SceneSource("loop", SceneSourceType.VIDEO, "content://shared", videoLoop = true)
        val view = SceneLayer("loop-view", loop.id)
        engine.setSceneComposition(graph().copy(sources = graph().sources + loop, layers = graph().layers + view))
        assertTrue(engine.setVideoPlayerUri(movieUri("shared")))
        assertTrue(engine.switchSource(VideoSourceKind.VIDEO_PLAYER))
        val selected = engine.sceneComposition.value!!
        val mainId = selected.layers.first { it.followsPrimaryInput }.sourceId
        assertNotEquals(loop.id, mainId)
        assertEquals(false, selected.sources.single { it.id == mainId }.videoLoop)
        assertEquals(loop, selected.sources.single { it.id == loop.id })
        assertEquals(view, selected.layers.single { it.id == view.id })
        val roleCleared = selected.copy(layers = selected.layers.filterNot { it.followsPrimaryInput })
        engine.setSceneComposition(roleCleared)
        assertEquals(false, engine.sceneComposition.value!!.sources.single { it.id == mainId }.videoLoop)
    }

    @Test fun `screen consent targets the bound source rather than an inactive saved screen`() {
        val engine = engine()
        val old = SceneSource("old-screen", SceneSourceType.SCREEN_CAPTURE)
        val selected = old.copy(id = "selected-screen")
        engine.setSceneComposition(
            SceneComposition(
                sources = listOf(old, selected),
                primaryInputConfigured = true,
                layers = listOf(SceneLayer("main", selected.id, followsPrimaryInput = true)),
            ),
        )
        val manager = mockk<android.media.projection.MediaProjectionManager>()
        val intent = mockk<android.content.Intent>()
        every { context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) } returns manager
        every { manager.createScreenCaptureIntent() } returns intent
        assertSame(intent, engine.createScreenCaptureConsentIntent())
        val requested = StreamingEngine::class.java.getDeclaredField("requestedSceneProjectionId").apply { isAccessible = true }.get(engine)
        assertEquals(selected.id, requested)
    }
}

private const val SCENE_CAMERA = "camera"
private const val SCENE_CONTENT_MOVIE = "content://movie"
private const val SCENE_FRONT = "front"
private const val SCENE_IMAGE = "image"
private const val SCENE_MOVIE = "movie"
private const val SCENE_REPLAY_MP4 = "replay.mp4"
private const val SCENE_RTMP_ONE_LIVE = "rtmp://one/live"
private const val SCENE_RTMP_TWO_LIVE = "rtmp://two/live"

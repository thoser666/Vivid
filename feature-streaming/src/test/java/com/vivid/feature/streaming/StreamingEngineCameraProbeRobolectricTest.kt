package com.vivid.feature.streaming

import android.graphics.Point
import android.util.Range
import android.util.Size
import androidx.test.core.app.ApplicationProvider
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.video.CameraCallbacks
import com.pedro.encoder.input.video.CameraHelper
import com.pedro.library.multiple.MultiCamera2
import com.pedro.library.multiple.MultiDisplay
import com.pedro.library.multiple.MultiFromFile
import com.pedro.library.view.GlStreamInterface
import com.vivid.core.data.EncoderPreset
import com.vivid.core.data.ResolvedEncoderConfig
import com.vivid.core.data.VideoCodecPreference
import com.vivid.feature.streaming.source.DisplayFactory
import com.vivid.feature.streaming.source.PlayerFactory
import com.vivid.feature.streaming.source.VideoSourceRegistry
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import timber.log.Timber

/**
 * Der Stream-Fehlerpfad nennt seit §5.25 die fünf Werte, die einen
 * `Configuration failed` beantwortbar machen (#500/#499): Anforderung,
 * aufgelöste Auflösung, AE-Bereich, die Blickrichtung, gegen die sie aufgelöst
 * wurde, und der wievielte Startversuch es war.
 *
 * Geprüft wird die **Verdrahtung** durch die Engine — die Auswahl selbst deckt
 * [StreamCameraProbeRobolectricTest] ab. Die Werte stammen bewusst aus den
 * öffentlichen Eingaben der Library (`getResolutions`, `getSupportedFps`), weil
 * RootEncoders eigene `Log.i`-Zeilen (`optimal resolution set to:`, `fps: L - U`)
 * Sentry nie erreichen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamingEngineCameraProbeRobolectricTest {

    private lateinit var camera: MultiCamera2
    private lateinit var streamingEngine: StreamingEngine

    private val logs = mutableListOf<Pair<Int, String>>()

    private val recordingTree = object : Timber.Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            logs += priority to message
        }
    }

    @Before
    fun setUp() {
        camera = mockk(relaxed = true)
        every { camera.prepareAudio() } returns true
        every { camera.prepareVideo() } returns true
        every { camera.prepareVideo(any(), any(), any(), any(), any(), any()) } returns true
        every { camera.currentCameraId } returns "5"
        every { camera.cameraFacing } returns CameraHelper.Facing.BACK
        every { camera.getResolutions("5") } returns
            listOf(Size(1280, 720), Size(1920, 1080), Size(3840, 2160))
        every { camera.getSupportedFps(null, CameraHelper.Facing.BACK) } returns
            listOf(Range(15, 30), Range(30, 30), Range(60, 60))
        every { camera.glInterface } returns mockk<GlStreamInterface>(relaxed = true).also {
            every { it.encoderSize } returns Point(1920, 1080)
        }

        streamingEngine = StreamingEngine(
            ApplicationProvider.getApplicationContext(),
            object : CameraFactory {
                override fun create(connectCheckers: List<ConnectChecker>): MultiCamera2 = camera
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
        streamingEngine.displayRotationDegrees = { 0 }
        streamingEngine.cameraAvailability = { true }
        streamingEngine.launchCameraOpen = { it() }
        streamingEngine.runOnMain = { it() }
        streamingEngine.cameraEnvironment = { CameraEnvironment() }
        streamingEngine.facingResolutions = {
            listOf(Size(1280, 720), Size(1920, 1080), Size(3840, 2160))
        }
        streamingEngine.configureEncoder(
            ResolvedEncoderConfig(
                codec = VideoCodecPreference.H264,
                preset = EncoderPreset.FHD30,
                fallbackApplied = false,
            ),
            autoFallback = true,
        )

        Timber.plant(recordingTree)
    }

    @After
    fun tearDown() {
        Timber.uproot(recordingTree)
    }

    private fun contextLines() =
        logs.map { it.second }.filter { it.startsWith("Camera error context:") }

    private fun startStream() =
        streamingEngine.startStream(listOf("rtmp://127.0.0.1:1935/live/vivid"))

    @Test
    fun `a failed stream configure reports request, resolved size, fps range and the attempt`() {
        var callbacks: CameraCallbacks? = null
        every { camera.setCameraCallbacks(any()) } answers { callbacks = firstArg() }
        streamingEngine.initializeCamera()
        logs.clear()

        startStream()
        callbacks!!.onCameraError("Configuration failed")

        assertEquals(
            "Camera error context: path=stream cameraId=5 available=[] concurrent=[] " +
                "streaming=false recording=false request=1920x1080@30 " +
                "resolved=1920x1080 fpsRange=30-30 facing=back attempt=1",
            contextLines().single(),
        )
    }

    @Test
    fun `resolved names the size of the facing camera, not of the reported id`() {
        // Die Id 5 kennt 1920x1080, die Kamera hinter `facing` nur 1280x720:
        // gesetzt hat die Library die 1280x720, also muss der Breadcrumb sie nennen.
        streamingEngine.facingResolutions = { listOf(Size(1280, 720)) }
        var callbacks: CameraCallbacks? = null
        every { camera.setCameraCallbacks(any()) } answers { callbacks = firstArg() }
        streamingEngine.initializeCamera()
        logs.clear()

        startStream()
        callbacks!!.onCameraError("Configuration failed")

        assertEquals(
            "Camera error context: path=stream cameraId=5 available=[] concurrent=[] " +
                "streaming=false recording=false request=1920x1080@30 " +
                "resolved=1280x720 fpsRange=30-30 facing=back attempt=1",
            contextLines().single(),
        )
    }

    @Test
    fun `a second start after a stop reports attempt two`() {
        var callbacks: CameraCallbacks? = null
        every { camera.setCameraCallbacks(any()) } answers { callbacks = firstArg() }
        streamingEngine.initializeCamera()

        startStream()
        callbacks!!.onCameraError("Configuration failed")
        streamingEngine.stopStream()
        logs.clear()

        startStream()
        callbacks!!.onCameraError("Configuration failed")

        assertEquals(
            "Camera error context: path=stream cameraId=5 available=[] concurrent=[] " +
                "streaming=false recording=false request=1920x1080@30 " +
                "resolved=1920x1080 fpsRange=30-30 facing=back attempt=2",
            contextLines().single(),
        )
    }
}

package com.vivid.feature.streaming

import android.content.Context
import android.content.pm.PackageManager
import com.pedro.common.ConnectChecker
import com.pedro.library.multiple.MultiCamera2
import com.pedro.library.multiple.MultiDisplay
import com.pedro.library.multiple.MultiFromFile
import com.pedro.library.view.GlStreamInterface
import com.vivid.core.data.AppOrientation
import com.vivid.core.data.AppSettings
import com.vivid.core.data.EncoderCapabilities
import com.vivid.core.data.EncoderPreset
import com.vivid.core.data.NetworkClass
import com.vivid.core.data.PowerProfileReason
import com.vivid.core.data.PowerSnapshot
import com.vivid.core.data.PowerStreamingProfile
import com.vivid.core.data.ResolvedEncoderConfig
import com.vivid.core.data.SettingsRepository
import com.vivid.core.data.StreamingPowerMode
import com.vivid.core.data.ThermalLevel
import com.vivid.core.data.VideoCodecPreference
import com.vivid.feature.streaming.source.DisplayFactory
import com.vivid.feature.streaming.source.PlayerFactory
import com.vivid.feature.streaming.source.VideoSourceRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val POWER_LIVE_URL = "rtmp://live.example/app"

class StreamingPowerProfileTest {

    private lateinit var camera: MultiCamera2
    private lateinit var display: MultiDisplay
    private lateinit var player: MultiFromFile
    private lateinit var cameraFactory: CameraFactory
    private lateinit var streamingEngine: StreamingEngine
    private lateinit var context: Context
    private var checkers: List<ConnectChecker> = emptyList()

    private val healthy = PowerSnapshot(90, charging = false, thermal = ThermalLevel.NONE, network = NetworkClass.WIFI)

    @BeforeEach
    fun setUp() {
        camera = mockk(relaxed = true)
        every { camera.glInterface } returns mockk<GlStreamInterface>(relaxed = true)
        every { camera.zoomRange } returns null
        cameraFactory = object : CameraFactory {
            override fun create(connectCheckers: List<ConnectChecker>): MultiCamera2 {
                checkers = connectCheckers
                return camera
            }
        }
        val displayFactory = object : DisplayFactory {
            override fun create(connectCheckers: List<ConnectChecker>): MultiDisplay {
                display = mockk(relaxed = true)
                return display
            }
        }
        val playerFactory = object : PlayerFactory {
            override fun create(connectCheckers: List<ConnectChecker>): MultiFromFile {
                player = mockk(relaxed = true)
                return player
            }
        }
        context = mockk(relaxed = true)
        every { context.checkSelfPermission(android.Manifest.permission.CAMERA) } returns PackageManager.PERMISSION_DENIED
        streamingEngine = StreamingEngine(context, cameraFactory, displayFactory, playerFactory, VideoSourceRegistry())
        streamingEngine.timeSource = { 0L }
        streamingEngine.readBitrateDiagnostics = {
            EncoderBitrateDiagnostics("test.encoder", EncoderBitrateMode.CBR, true, 6_000)
        }
        streamingEngine.captureCapabilities = { CameraCaptureCapabilities { _, _, _ -> true } }
        streamingEngine.encoderCapabilities = object : EncoderCapabilities {
            override fun supports(mime: String, width: Int, height: Int, fps: Int) = true
        }
        streamingEngine.scheduleRecoveryPreview = { _, _ -> }
        streamingEngine.launchCameraOpen = { it() }
        streamingEngine.runOnMain = { it() }
        streamingEngine.powerSnapshotProvider = { healthy }
    }

    private fun streamingCameraReady() {
        every { camera.isStreaming } returns false
        every { camera.prepareAudio() } returns true
        every { camera.prepareVideo() } returns true
        every { camera.prepareVideo(any(), any(), any(), any(), any(), any()) } returns true
    }

    @Test
    fun `manual mode publishes the active profile reason and caps during idle preview`() {
        streamingEngine.configurePowerProfile(StreamingPowerMode.SAVER)
        val decision = requireNotNull(streamingEngine.powerProfile.value)
        assertEquals(PowerStreamingProfile.SAVER, decision.profile)
        assertEquals(PowerProfileReason.MANUAL, decision.reason)
        assertEquals(2_400, decision.caps.maxBitrateKbps)
        assertEquals(24, decision.caps.maxFps)

        streamingEngine.configurePowerProfile(StreamingPowerMode.AUTO)
        val auto = requireNotNull(streamingEngine.powerProfile.value)
        assertEquals(PowerStreamingProfile.MAX_QUALITY, auto.profile)
        assertEquals(PowerProfileReason.HEALTHY, auto.reason)
        assertEquals(6_000, auto.caps.maxBitrateKbps)
    }

    @Test
    fun `coordinator start applies saver caps to frame rate and bitrate`() = runTest {
        streamingCameraReady()
        streamingEngine.initializeCamera()
        streamingEngine.powerSnapshotProvider = { PowerSnapshot(10, charging = false, thermal = ThermalLevel.NONE, network = NetworkClass.WIFI) }
        val repository = mockk<SettingsRepository> {
            every { appSettingsFlow } returns MutableStateFlow(
                AppSettings(
                    appOrientation = AppOrientation.LANDSCAPE,
                    streamUrl = POWER_LIVE_URL,
                    streamKey = "key-1",
                    videoCodecPreference = VideoCodecPreference.H264,
                    encoderPreset = EncoderPreset.FHD30,
                    streamPowerMode = StreamingPowerMode.AUTO,
                ),
            )
        }
        val launcher = mockk<StreamingServiceLauncher>(relaxed = true)
        every { launcher.startStreaming(any()) } answers { streamingEngine.startStream(firstArg<List<String>>()) }
        val coordinator = StreamStartCoordinator(repository, streamingEngine, launcher, streamingEngine.encoderCapabilities)
        coordinator.start()

        verify(exactly = 1) { camera.prepareVideo(1920, 1080, 24, 2_400_000, 2, 0) }
        val decision = requireNotNull(streamingEngine.powerProfile.value)
        assertEquals(PowerStreamingProfile.SAVER, decision.profile)
        assertEquals(24, decision.caps.maxFps)
        assertEquals(2_400, decision.caps.maxBitrateKbps)
    }

    @Test
    fun `coordinator start keeps the configured maximum on a healthy phone`() = runTest {
        streamingCameraReady()
        streamingEngine.initializeCamera()
        val repository = mockk<SettingsRepository> {
            every { appSettingsFlow } returns MutableStateFlow(
                AppSettings(
                    appOrientation = AppOrientation.LANDSCAPE,
                    streamUrl = POWER_LIVE_URL,
                    streamKey = "key-1",
                    videoCodecPreference = VideoCodecPreference.H264,
                    encoderPreset = EncoderPreset.FHD30,
                    videoBitrateKbps = 5_000,
                    streamPowerMode = StreamingPowerMode.AUTO,
                ),
            )
        }
        val launcher = mockk<StreamingServiceLauncher>(relaxed = true)
        every { launcher.startStreaming(any()) } answers { streamingEngine.startStream(firstArg<List<String>>()) }
        StreamStartCoordinator(repository, streamingEngine, launcher, streamingEngine.encoderCapabilities).start()

        verify(exactly = 1) { camera.prepareVideo(1920, 1080, 30, 5_000_000, 2, 0) }
        assertEquals(PowerStreamingProfile.MAX_QUALITY, streamingEngine.powerProfile.value?.profile)
    }

    @Test
    fun `live downgrade lowers the bitrate after the hold time even with adaptive bitrate off`() = runTest {
        streamingCameraReady()
        streamingEngine.initializeCamera()
        streamingEngine.configureEncoder(
            ResolvedEncoderConfig(VideoCodecPreference.H264, EncoderPreset.FHD30, fallbackApplied = false),
            autoFallback = true,
        )
        var snapshot = healthy
        streamingEngine.powerSnapshotProvider = { snapshot }
        var now = 0L
        streamingEngine.timeSource = { now }
        streamingEngine.configurePowerProfile(StreamingPowerMode.AUTO)
        assertEquals(PowerStreamingProfile.MAX_QUALITY, streamingEngine.powerProfile.value?.profile)
        streamingEngine.startStream(POWER_LIVE_URL)
        every { camera.isStreaming } returns true

        snapshot = healthy.copy(batteryPercent = 10)
        val calls = mutableListOf<Int>()
        every { camera.setVideoBitrateOnFly(any()) } answers { calls.add(firstArg()) }
        // First sample starts the 5 s downgrade timer, still max quality.
        now = 2_000
        checkers[0].onNewBitrate(4_000_000)
        assertEquals(PowerStreamingProfile.MAX_QUALITY, streamingEngine.powerProfile.value?.profile)
        assertTrue(calls.isEmpty())
        // After 5 s the saver profile applies caps live: 40 % of 6000 kbps.
        now = 7_000
        checkers[0].onNewBitrate(2_000_000)
        assertEquals(PowerStreamingProfile.SAVER, streamingEngine.powerProfile.value?.profile)
        assertEquals(listOf(2_400_000), calls)
        assertEquals(2_400, streamingEngine.bitrateDiagnostics.value?.targetKbps)
    }

    @Test
    fun `adaptive bitrate never exceeds the active power cap`() = runTest {
        streamingCameraReady()
        streamingEngine.initializeCamera()
        streamingEngine.configureEncoder(
            ResolvedEncoderConfig(VideoCodecPreference.H264, EncoderPreset.FHD30, fallbackApplied = false),
            autoFallback = true,
        )
        var now = 0L
        streamingEngine.timeSource = { now }
        streamingEngine.powerSnapshotProvider = { healthy.copy(batteryPercent = 30) }
        streamingEngine.configurePowerProfile(StreamingPowerMode.AUTO)
        streamingEngine.configureAdaptiveBitrate(true)
        assertEquals(PowerStreamingProfile.BALANCED, streamingEngine.powerProfile.value?.profile)
        val calls = mutableListOf<Int>()
        every { camera.setVideoBitrateOnFly(any()) } answers { calls.add(firstArg()) }
        streamingEngine.startStream(POWER_LIVE_URL)

        repeat(40) {
            now += 2_500
            checkers[0].onNewBitrate(4_200_000)
        }
        val decision = requireNotNull(streamingEngine.powerProfile.value)
        assertEquals(PowerStreamingProfile.BALANCED, decision.profile)
        assertTrue(calls.all { it <= 4_200_000 }, "adaptive target exceeded the power cap: $calls")
    }
}

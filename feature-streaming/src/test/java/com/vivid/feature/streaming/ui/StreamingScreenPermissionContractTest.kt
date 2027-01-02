package com.vivid.feature.streaming.ui

import android.Manifest
import android.app.Application
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.vivid.feature.chat.twitch.TwitchChannelUiState
import com.vivid.feature.chat.twitch.TwitchChannelViewModel
import com.vivid.feature.streaming.ColorSpace
import com.vivid.feature.streaming.FocusMode
import com.vivid.feature.streaming.LutPreset
import com.vivid.feature.streaming.ReplayState
import com.vivid.feature.streaming.StreamTargetState
import com.vivid.feature.streaming.StreamTargetStatus
import com.vivid.feature.streaming.StreamingEngine
import com.vivid.feature.streaming.StreamingState
import com.vivid.feature.streaming.StreamingViewModel
import com.vivid.feature.streaming.VideoFilter
import com.vivid.feature.streaming.source.VideoSourceKind
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowActivity

private const val START_STREAM_LABEL = "Start Streaming"

/**
 * Screen navigation never requests permissions automatically. MainActivity owns a
 * separate, one-time first-launch request (covered by MainActivityE2ERobolectricTest).
 * These isolated screen tests cover idle-preview guards and explicit Start retries
 * after denial, without opening the Activity's onboarding request.
 * Permissions are granted/denied before setContent, mirroring the test-process
 * GrantPermissionRule in EmulatorTestPermissions. AGP remains the only installer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StreamingScreenPermissionContractTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var engine: StreamingEngine
    private lateinit var viewModel: StreamingViewModel
    private lateinit var twitchViewModel: TwitchChannelViewModel

    private val streamingState = MutableStateFlow<StreamingState>(StreamingState.Idle)
    private val targetStates = MutableStateFlow<List<StreamTargetState>>(emptyList())

    private val appContext = ApplicationProvider.getApplicationContext<Application>()

    private fun grant(vararg permissions: String) {
        shadowOf(appContext as ContextWrapper).grantPermissions(*permissions)
    }

    private fun deny(vararg permissions: String) {
        shadowOf(appContext as ContextWrapper).denyPermissions(*permissions)
    }

    @Before
    fun setUp() {
        com.vivid.feature.streaming.PreflightSession.warningsAcknowledged = false
        engine = mockk(relaxed = true)
        every { engine.cameraModeStatus } returns MutableStateFlow(com.vivid.feature.streaming.CameraModeStatus())
        every { engine.micAudioState } returns MutableStateFlow(com.vivid.core.data.MicAudioState())
        every { engine.streamingState } returns streamingState
        every { engine.streamStartedAtMs } returns MutableStateFlow<Long?>(null)
        every { engine.targetStates } returns targetStates
        every { engine.activeEncoder } returns MutableStateFlow(null)
        every { engine.bitrateDiagnostics } returns MutableStateFlow(null)
        every { engine.powerProfile } returns MutableStateFlow<com.vivid.core.data.PowerProfileDecision?>(null)
        every { engine.measuredEncoderFps } returns MutableStateFlow(null)
        every { engine.focusMode } returns MutableStateFlow(FocusMode.AUTO)
        every { engine.stabilizationEnabled } returns MutableStateFlow(false)
        every { engine.torchEnabled } returns MutableStateFlow(false)
        every { engine.activeSourceKind } returns MutableStateFlow(VideoSourceKind.CAMERA)
        every { engine.uvcVideoDevices } returns MutableStateFlow<List<com.vivid.feature.streaming.UvcDeviceSnapshot>>(emptyList())
        every { engine.sceneNeedsCameraPermission() } returns true
        every { engine.canRecordReplay() } returns true
        every { engine.sceneComposition } returns MutableStateFlow(null)
        every { engine.sceneProducerStates } returns MutableStateFlow(emptyMap())
        every { engine.activeFilter } returns MutableStateFlow(VideoFilter.NONE)
        every { engine.lowLightBoostEnabled } returns MutableStateFlow(false)
        every { engine.activeLutPreset } returns MutableStateFlow(LutPreset.NONE)
        every { engine.activeColorSpace } returns MutableStateFlow(ColorSpace.SRGB)
        every { engine.replayState } returns MutableStateFlow<ReplayState>(ReplayState.Idle)
        every { engine.exposure } returns MutableStateFlow(0)
        every { engine.exposureRange } returns MutableStateFlow<IntRange?>(null)
        every { engine.autoExposureEnabled } returns MutableStateFlow(true)
        every { engine.autoWhiteBalanceEnabled } returns MutableStateFlow(true)
        every { engine.hasWhiteBalanceControl() } returns false

        viewModel = mockk(relaxed = true)
        every { viewModel.streamingEngine } returns engine
        every { viewModel.sceneEditor } returns MutableStateFlow(null)
        every { viewModel.configIssues } returns MutableStateFlow(emptyList())
        every { viewModel.scenes } returns MutableStateFlow(emptyList())
        every { viewModel.appSettings } returns MutableStateFlow(com.vivid.core.data.AppSettings(uiMode = com.vivid.core.data.UiMode.STUDIO))
        every { viewModel.activeSceneId } returns MutableStateFlow<String?>(null)
        every { viewModel.autoSwitchEnabled } returns MutableStateFlow(false)
        every { viewModel.autoSwitchIntervalSeconds } returns MutableStateFlow(30L)
        every { viewModel.privacyEnabled } returns MutableStateFlow(false)
        every { viewModel.privacyZones } returns MutableStateFlow(emptyList())
        every { viewModel.fullFrameBlurEnabled } returns MutableStateFlow(false)
        every { viewModel.audioChainState } returns MutableStateFlow(com.vivid.core.data.AudioChainState())
        every { viewModel.audioChainState } returns MutableStateFlow(com.vivid.core.data.AudioChainState())

        twitchViewModel = mockk(relaxed = true)
        every { twitchViewModel.uiState } returns MutableStateFlow(TwitchChannelUiState())
    }

    /** Setzt den Screen mit leerem Overlay-Slot (keine hiltViewModel-Kinder im Test). */
    private fun setContent() {
        composeRule.setContent {
            StreamingScreen(
                navController = mockk(relaxed = true),
                viewModel = viewModel,
                twitchViewModel = twitchViewModel,
                overlayContent = {},
            )
        }
    }

    /**
     * Der letzte vom Activity-Result-Registry-Pfad angestoßene Permission-Request
     * (Robolectric-Spiegel des Systemdialogs — genau das, was auf dem Emulator
     * als GrantPermissionsActivity über der MainActivity erschien), null = kein
     * Request (Vertrag: Screen-Eintritt darf nie anfragen).
     */
    private fun lastRequestedPermission(): ShadowActivity.PermissionsRequest? =
        shadowOf(composeRule.activity).lastRequestedPermission

    @Test
    fun `entry without camera permission requests nothing and keeps the ui intact`() {
        deny(Manifest.permission.CAMERA)

        setContent()
        composeRule.waitForIdle()

        // #249-Kernvertrag: Der Eintritt startet keinen Systemdialog — der
        // Semantik-Baum bleibt vollständig (das instrumentierte Pendant dieses
        // Vertrags ist der StartupSmokeTest auf dem Emulator ohne Grants).
        composeRule.onNodeWithText("Controls").assertIsDisplayed()
        composeRule.onNodeWithText(START_STREAM_LABEL).assertIsDisplayed()
        org.junit.Assert.assertNull(
            "Screen-Eintritt darf keinen Permission-Request auslösen (#249)",
            lastRequestedPermission(),
        )
        verify(exactly = 0) { viewModel.startStream() }
    }

    @Test
    fun `entry with camera permission granted starts the idle preview`() {
        grant(Manifest.permission.CAMERA)

        setContent()

        composeRule.onNodeWithText(START_STREAM_LABEL).assertIsDisplayed()
        // Entweder der Entry-Effekt oder der ON_RESUME-Beobachter (beide Pfade
        // sind erlaubt, exakt gezählt wird nur der verbotene Auto-Request).
        verify(atLeast = 1) { engine.startIdlePreviewIfReady() }
    }

    @Test
    fun `go live without camera permission shows the gap before requesting`() {
        // Spiegelbild der Emulator-Matrix-Grants: OHNE die drei Go-Live-Permissions
        // zeigt der Go-Live-Pfad sie erst als Panel-Zeilen (#484); erst
        // "Trotzdem starten" fordert exakt die fehlenden drei an
        // (POST_NOTIFICATIONS ab API 33 — die Robolectric-Config pinnt SDK 34).
        deny(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS,
        )

        setContent()
        composeRule.onNodeWithText(START_STREAM_LABEL).performClick()
        composeRule.waitForIdle()

        org.junit.Assert.assertNull(
            "Der erste Startversuch zeigt erst das Panel statt anzufragen",
            lastRequestedPermission(),
        )
        composeRule.onNodeWithTag("stream_preflight_panel").assertIsDisplayed()
        verify(exactly = 0) { viewModel.startStream() }

        composeRule.onNodeWithText("Start anyway").performClick()
        composeRule.waitForIdle()

        val request = lastRequestedPermission()
        org.junit.Assert.assertNotNull(
            "Go-Live muss die fehlenden Permissions anfordern (User-Geste)",
            request,
        )
        org.junit.Assert.assertEquals(
            setOf(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS,
            ),
            request!!.requestedPermissions.toSet(),
        )
        // Aber der Stream startet nicht, bevor gegranted wurde.
        verify(exactly = 0) { viewModel.startStream() }
    }

    @Test
    fun `go live with all permissions granted starts the stream without a request`() {
        // Spiegelbild der Emulator-Matrix-Grants (#249): CAMERA + RECORD_AUDIO
        // + POST_NOTIFICATIONS (API-34-Laufwerk) — Go-Live startet direkt.
        grant(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS,
        )

        setContent()
        composeRule.onNodeWithText(START_STREAM_LABEL).performClick()
        composeRule.waitForIdle()

        verify(exactly = 1) { viewModel.startStream() }
    }

    @Test
    fun `target status rows render while streaming regardless of permission state`() {
        // Regressionsschutz für den Vorfallsymptom-Kern: auch in der
        // Streaming-Zustandsdarstellung darf kein Dialog-Pfad den Baum leeren.
        grant(Manifest.permission.CAMERA)
        streamingState.value = StreamingState.Streaming
        targetStates.value = listOf(
            StreamTargetState(url = "rtmp://a.example/live", status = StreamTargetStatus.STREAMING),
        )

        setContent()

        composeRule.onNodeWithTag("stream_status_overlay").assertIsDisplayed()
    }
}

private const val SCENE_START_STREAMING = "Start Streaming"

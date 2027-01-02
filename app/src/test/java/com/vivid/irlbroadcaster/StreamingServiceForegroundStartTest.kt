package com.vivid.irlbroadcaster

import android.app.Application
import android.app.Notification
import android.content.Intent
import android.content.pm.ServiceInfo
import com.vivid.R
import com.vivid.core.data.MicAudioState
import com.vivid.feature.chat.bot.ChatBotController
import com.vivid.feature.streaming.ReplayState
import com.vivid.feature.streaming.StreamingEngine
import com.vivid.feature.streaming.StreamingState
import com.vivid.feature.streaming.source.VideoSourceKind
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val TEST_URL = "rtmp://localhost/live/stream"

/**
 * #493 (Sentry VIVID-5X): `startForegroundService()` verlangt innerhalb von 5 s
 * ein `startForeground()`, sonst beendet AMS den Prozess mit
 * `Context.startForegroundService() did not then call Service.startForeground()`.
 *
 * Geprüft wird der Vertrag, den der Service jetzt an genau einer Stelle erfüllt:
 * **der Foreground-Start steht vor jeder Auswertung** — vor dem Lesen des
 * MediaProjection-Consents, vor `initializeCamera()` und vor `startStream()` —
 * und die Notification ist die Start-Notification, nicht ein Zustand, den die
 * Vorbereitung erst herstellen müsste.
 *
 * Nicht mit `Robolectric.buildService(...).create()`: `@AndroidEntryPoint` würde
 * dort den echten Graphen injizieren und die hier gesetzten Mocks überschreiben.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StreamingServiceForegroundStartTest {

    private lateinit var streamingEngine: StreamingEngine
    private lateinit var chatBotController: ChatBotController
    private lateinit var service: StreamingService

    private val streamingState = MutableStateFlow<StreamingState>(StreamingState.Idle)
    private val activeSourceKind = MutableStateFlow(VideoSourceKind.CAMERA)
    private val sceneProjection = MutableStateFlow(false)
    private val replayState = MutableStateFlow<ReplayState>(ReplayState.Idle)

    /** Notification, die beim ersten Engine-Zugriff bereits stand (oder null). */
    private var notificationAtEngineCall: Notification? = null

    /** FGS-Typ, der beim ersten Engine-Zugriff gesetzt war (0 = kein Foreground). */
    private var typeAtEngineCall: Int = 0

    @Before
    fun setUp() {
        streamingEngine = mockk(relaxed = true)
        every { streamingEngine.streamingState } returns streamingState
        every { streamingEngine.activeSourceKind } returns activeSourceKind
        every { streamingEngine.sceneProjectionActive } returns sceneProjection
        every { streamingEngine.replayState } returns replayState
        every { streamingEngine.micAudioState } returns MutableStateFlow(MicAudioState())
        every { streamingEngine.targetStates } returns MutableStateFlow(emptyList())
        chatBotController = mockk(relaxed = true)

        service = Robolectric.buildService(StreamingService::class.java).get()
        service.streamingEngine = streamingEngine
        service.chatBotController = chatBotController
    }

    private fun startIntent(urls: List<String>) = Intent(
        RuntimeEnvironment.getApplication(),
        StreamingService::class.java,
    )
        .setAction(StreamingServiceSupport.ACTION_START_STREAM)
        .putStringArrayListExtra(StreamingServiceSupport.EXTRA_STREAM_URLS, ArrayList(urls))

    private fun grantIntent() = Intent(RuntimeEnvironment.getApplication(), StreamingService::class.java)
        .setAction(StreamingServiceSupport.ACTION_GRANT_SCENE_PROJECTION)
        .putExtra(StreamingServiceSupport.EXTRA_SCENE_SOURCE_ID, "scene-source-1")
        .putExtra(StreamingServiceSupport.EXTRA_PROJECTION_RESULT, android.app.Activity.RESULT_OK)
        .putExtra(StreamingServiceSupport.EXTRA_PROJECTION_DATA, Intent())
    // Der Consent-Payload muss vorhanden sein, damit die Auswertung überhaupt
    // bis zur Kompositions-Prüfung kommt (dort wird der Foreground-Zustand
    // gemessen). Ein leerer Intent kehrt vorher zurück — siehe Kommentar im
    // Service: der Foreground-Start liegt davor.

    private fun stopIntent() = Intent(RuntimeEnvironment.getApplication(), StreamingService::class.java)
        .setAction(StreamingServiceSupport.ACTION_STOP_STREAM)

    private fun grantForegroundServicePermissions() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            android.Manifest.permission.CAMERA,
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    @Test
    fun `start puts the start notification up before the engine touches the camera`() {
        grantForegroundServicePermissions()
        every { streamingEngine.initializeCamera() } answers {
            notificationAtEngineCall = shadowOf(service).lastForegroundNotification
        }

        service.onStartCommand(startIntent(listOf(TEST_URL)), 0, 1)

        val notification = notificationAtEngineCall
        assertNotNull("vor initializeCamera() muss startForeground() gelaufen sein", notification)
        assertEquals(
            "die Notification ist die Start-Notification, kein Engine-Zustand",
            RuntimeEnvironment.getApplication().getString(R.string.notif_title_preparing),
            notification!!.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        verify { streamingEngine.startStream(listOf(TEST_URL)) }
    }

    @Test
    fun `scene projection grant enters the foreground before the consent is read`() {
        grantForegroundServicePermissions()
        every { streamingEngine.sceneComposition } answers {
            notificationAtEngineCall = shadowOf(service).lastForegroundNotification
            // Der Typ wird hier mitgeschnitten, weil teardown() den
            // Foreground-Zustand gleich wieder zurücknimmt (der Service beendet
            // sich, weil der Consent unbrauchbar ist).
            typeAtEngineCall = service.foregroundServiceType
            MutableStateFlow(null)
        }

        service.onStartCommand(grantIntent(), 0, 1)

        assertNotNull("der Grant-Pfad muss die FGS-Frist zuerst erfüllen", notificationAtEngineCall)
        // Ohne den Typ mediaProjection würde die Projektion danach mit einer
        // SecurityException sterben (VIVID-39) — er muss also schon bei diesem
        // startForeground() gesetzt sein, nicht erst im Consent-Zweig.
        assertTrue(
            "mediaProjection-Typ fehlt: $typeAtEngineCall",
            typeAtEngineCall and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION != 0,
        )
        verify(exactly = 0) { streamingEngine.grantSceneProjection(any(), any()) }
    }

    @Test
    fun `start without a stream target answers the deadline by stopping itself`() {
        service.onStartCommand(startIntent(emptyList()), 0, 1)

        assertNull(
            "ein Start ohne Ziel setzt keine Notification, die sofort zurückgenommen würde",
            shadowOf(service).lastForegroundNotification,
        )
        assertTrue("der Start ohne Ziel muss sich selbst beenden", shadowOf(service).isStoppedBySelf)
        verify(exactly = 0) { streamingEngine.reportStreamStartFailure() }
        verify(exactly = 0) { streamingEngine.startStream(any<List<String>>()) }
    }

    @Test
    fun `stop never enters the foreground`() {
        service.onStartCommand(stopIntent(), 0, 1)

        assertNull("ein Stop baut keinen Foreground-Zustand auf", shadowOf(service).lastForegroundNotification)
        assertTrue("der Stop muss den Service beenden", shadowOf(service).isStoppedBySelf)
        verify { streamingEngine.stopStream() }
    }
}

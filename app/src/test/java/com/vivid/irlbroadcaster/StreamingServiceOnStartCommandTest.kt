package com.vivid.irlbroadcaster

import android.app.Application
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import com.vivid.core.data.MicAudioState
import com.vivid.feature.chat.bot.ChatBotController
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
import timber.log.Timber

private const val TEST_URL = "rtmp://localhost/live/stream"

/**
 * #493 (`ForegroundServiceDidNotStartInTimeException`).
 *
 * Der Service wird mit `startForegroundService()` gestartet. Android beendet den
 * Prozess, wenn danach weder `startForeground()` noch ein Selbst-Stopp folgt —
 * genau das passierte, als `onStartCommand` ohne Stream-Ziel oder ohne
 * durchsetzbaren FGS-Typ zurückkehrte. Geprüft wird für beide Actions der
 * Vertrag: **entweder** ein Foreground-Start mit Notification **oder** der
 * Selbst-Stopp; nie eine Rückkehr ohne beides.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StreamingServiceOnStartCommandTest {

    private lateinit var streamingEngine: StreamingEngine
    private lateinit var chatBotController: ChatBotController
    private lateinit var service: StreamingService

    private val streamingState = MutableStateFlow<StreamingState>(StreamingState.Idle)
    private val sceneProjection = MutableStateFlow(false)

    @Before
    fun setUp() {
        streamingEngine = mockk(relaxed = true)
        every { streamingEngine.activeSourceKind } returns MutableStateFlow(VideoSourceKind.CAMERA)
        every { streamingEngine.streamingState } returns streamingState
        every { streamingEngine.sceneProjectionActive } returns sceneProjection
        every { streamingEngine.micAudioState } returns MutableStateFlow(MicAudioState())
        every { streamingEngine.targetStates } returns MutableStateFlow(emptyList())
        chatBotController = mockk(relaxed = true)

        // Bewusst ohne create(): @AndroidEntryPoint injiziert dort den echten
        // Graphen und würde die hier gesetzten Mocks überschreiben. Der
        // Base-Context (getString, getSystemService, stopSelf) hängt schon am
        // Controller-Instanz; onStartCommand braucht kein onCreate.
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
    fun `start stream enters the foreground with camera and microphone types`() {
        grantForegroundServicePermissions()

        val result = service.onStartCommand(startIntent(listOf(TEST_URL)), 0, 1)

        assertEquals(Service.START_NOT_STICKY, result)
        // Die Notification ist der Beleg für den Foreground-Start: fehlt sie,
        // beendet Android den Prozess (FGS-Timeout); ein fehlgeschlagener Start
        // nimmt sie über stopForeground(REMOVE) in teardown() wieder zurück.
        assertNotNull(
            "startForeground() muss gelaufen sein und darf nicht zurückgenommen worden sein",
            shadowOf(service).lastForegroundNotification,
        )
        val type = service.foregroundServiceType
        assertTrue(
            "der Kamera-Typ muss gesetzt sein: $type",
            type and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA != 0,
        )
        assertTrue(
            "der Mikrofon-Typ muss gesetzt sein: $type",
            type and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0,
        )
        verify { streamingEngine.initializeCamera() }
        verify { streamingEngine.startStream(listOf(TEST_URL)) }
        verify { chatBotController.onStreamStarted() }
    }

    @Test
    fun `start stream without foreground service type stops itself instead of waiting for AMS`() {
        // Keine FGS-Berechtigung erteilt → foregroundServiceType() ist 0 und
        // startForeground() würde auf API 34 mit SecurityException enden.
        service.onStartCommand(startIntent(listOf(TEST_URL)), 0, 1)

        assertNull(
            "ohne FGS-Typ darf gar kein Foreground-Start versucht werden",
            shadowOf(service).lastForegroundNotification,
        )
        assertTrue("der Service muss sich selbst stoppen", shadowOf(service).isStoppedBySelf)
        verify { streamingEngine.reportStreamStartFailure() }
        verify(exactly = 0) { streamingEngine.startStream(any<List<String>>()) }
    }

    @Test
    fun `a throwing stream start tears the foreground down and stays not sticky`() {
        grantForegroundServicePermissions()
        every { streamingEngine.startStream(any<List<String>>()) } throws
            IllegalStateException("encoder not ready")

        val logs = mutableListOf<Pair<Int, String>>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                logs += priority to message
            }
        }
        Timber.plant(tree)
        val result = try {
            service.onStartCommand(startIntent(listOf(TEST_URL)), 0, 1)
        } finally {
            Timber.uproot(tree)
        }

        assertEquals(Service.START_NOT_STICKY, result)
        // teardown() nimmt den Foreground-Zustand zurück: sonst bliebe die
        // „Vorbereitung"-Notification für einen Start stehen, der nie kam.
        assertNull(
            "ein gescheiterter Start darf keine Foreground-Notification stehen lassen",
            shadowOf(service).lastForegroundNotification,
        )
        assertTrue("teardown() muss den Service beenden", shadowOf(service).isStoppedBySelf)
        verify { streamingEngine.reportStreamStartFailure() }
        verify(exactly = 0) { chatBotController.onStreamStarted() }
        assertTrue(
            "ein behandelter Startfehler ist ein erwarteter Betriebszustand (Timber.w): $logs",
            logs.any {
                it.first == Log.WARN && it.second.startsWith("StreamingService: failed to start stream")
            },
        )
        assertTrue("kein Sentry-Event: $logs", logs.none { it.first >= Log.ERROR })
    }

    @Test
    fun `a denied startForeground logs a warning and stops instead of reporting an error`() {
        grantForegroundServicePermissions()
        shadowOf(service).setThrowInStartForeground(SecurityException("denied"))
        val logs = mutableListOf<Pair<Int, String>>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                logs += priority to message
            }
        }

        Timber.plant(tree)
        val result = try {
            service.onStartCommand(startIntent(listOf(TEST_URL)), 0, 1)
        } finally {
            Timber.uproot(tree)
        }

        assertEquals(Service.START_NOT_STICKY, result)
        assertNull("ein abgelehnter Foreground-Start darf keine Notification stehen lassen", shadowOf(service).lastForegroundNotification)
        assertTrue("der Service muss sich selbst beenden", shadowOf(service).isStoppedBySelf)
        verify { streamingEngine.reportStreamStartFailure() }
        verify(exactly = 0) { streamingEngine.startStream(any<List<String>>()) }
        assertTrue(
            "eine zwischen Go-Live und Start entzogene Berechtigung ist erwartet (Timber.w): $logs",
            logs.any {
                it.first == Log.WARN &&
                    it.second.startsWith("StreamingService: startForeground denied (FGS type permission?)")
            },
        )
        assertTrue("kein Sentry-Event: $logs", logs.none { it.first >= Log.ERROR })
    }

    @Test
    fun `stop stream stops the service without entering the foreground`() {
        service.onStartCommand(stopIntent(), 0, 1)

        assertNull("ein Stop startet keinen Foreground-Zustand", shadowOf(service).lastForegroundNotification)
        assertTrue("der Stop muss den Service beenden", shadowOf(service).isStoppedBySelf)
        verify { streamingEngine.stopStream() }
        verify { chatBotController.onStreamStopped() }
    }
}

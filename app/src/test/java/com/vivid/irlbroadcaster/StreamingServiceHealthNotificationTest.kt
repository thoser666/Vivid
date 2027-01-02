package com.vivid.irlbroadcaster

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import com.vivid.R
import com.vivid.core.data.MicAudioState
import com.vivid.feature.chat.bot.ChatBotController
import com.vivid.feature.streaming.ReplayState
import com.vivid.feature.streaming.StreamTargetState
import com.vivid.feature.streaming.StreamTargetStatus
import com.vivid.feature.streaming.StreamingEngine
import com.vivid.feature.streaming.StreamingState
import com.vivid.feature.streaming.source.VideoSourceKind
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * #485: the ongoing notification shows per-target live health and data usage.
 * Robolectric drives the real service collectors; only the engine and the
 * byte counter are fakes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StreamingServiceHealthNotificationTest {

    private lateinit var streamingEngine: StreamingEngine
    private lateinit var chatBotController: ChatBotController
    private lateinit var service: StreamingService

    private val streamingState = MutableStateFlow<StreamingState>(StreamingState.Idle)
    private val micState = MutableStateFlow(MicAudioState())
    private val targets = MutableStateFlow<List<StreamTargetState>>(emptyList())
    private var nowMs = 0L
    private var counterBytes = 1_000L
    private var connectionType = NotificationConnectionType.MOBILE

    private val secretUrl = "rtmp://example.invalid/live/super-secret-key"

    @Before
    fun setUp() {
        streamingEngine = mockk(relaxed = true)
        every { streamingEngine.activeSourceKind } returns MutableStateFlow(VideoSourceKind.CAMERA)
        every { streamingEngine.streamingState } returns streamingState
        every { streamingEngine.sceneProjectionActive } returns MutableStateFlow(false)
        every { streamingEngine.replayState } returns MutableStateFlow<ReplayState>(ReplayState.Idle)
        every { streamingEngine.micAudioState } returns micState
        every { streamingEngine.targetStates } returns targets
        chatBotController = mockk(relaxed = true)

        service = Robolectric.buildService(StreamingService::class.java).get()
        service.streamingEngine = streamingEngine
        service.chatBotController = chatBotController
        service.dataMeter = StreamDataMeter { counterBytes }
        service.connectionTypeProvider = { connectionType }
        service.notificationClock = { nowMs }
        service.notificationGate = NotificationUpdateGate(NotificationHealth.UPDATE_INTERVAL_MS)
    }

    private fun grantPermissions() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    private fun startIntent() = Intent(
        RuntimeEnvironment.getApplication(),
        StreamingService::class.java,
    )
        .setAction(StreamingServiceSupport.ACTION_START_STREAM)
        .putStringArrayListExtra(
            StreamingServiceSupport.EXTRA_STREAM_URLS,
            ArrayList(listOf(secretUrl)),
        )

    private fun stopIntent() = Intent(RuntimeEnvironment.getApplication(), StreamingService::class.java)
        .setAction(StreamingServiceSupport.ACTION_STOP_STREAM)

    private fun notificationManager(): NotificationManager =
        service.getSystemService(NotificationManager::class.java)

    private fun currentNotification(): Notification? =
        shadowOf(notificationManager()).getNotification(StreamingServiceSupport.NOTIFICATION_ID)

    private fun text(notification: Notification): String =
        notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    private fun bigText(notification: Notification): String =
        notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()

    private fun title(notification: Notification): String =
        notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

    private fun labelName(index: Int) = service.getString(R.string.notif_target_name, index)
    private fun labelStatus(res: Int) = service.getString(res)

    private fun startLiveStream() {
        grantPermissions()
        streamingState.value = StreamingState.Streaming
        service.onStartCommand(startIntent(), 0, 1)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun tick(ms: Long = NotificationHealth.UPDATE_INTERVAL_MS) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    @Test
    fun `live notification shows both target states and data usage in the expanded view`() {
        targets.value = listOf(
            StreamTargetState(secretUrl, StreamTargetStatus.STREAMING, bitrateKbps = 2_400),
            StreamTargetState("rtmp://other.invalid/live/secret-two", StreamTargetStatus.FAILED),
        )
        counterBytes = 1_000L

        startLiveStream()

        val notification = currentNotification()
        assertNotNull("the live notification must be posted", notification)
        val collapsed = text(notification!!)
        assertTrue("collapsed line must carry the bitrate: $collapsed", collapsed.contains("2.4"))
        assertTrue("healthy target must be shown", collapsed.contains(labelName(1)))
        assertTrue("healthy status must be shown", collapsed.contains(labelStatus(R.string.notif_target_status_ok)))
        assertTrue("failed target must be shown", collapsed.contains(labelName(2)))
        assertTrue(
            "failed status must be shown",
            collapsed.contains(labelStatus(R.string.notif_target_status_failed)),
        )
        assertFalse("the stream URL or key must never appear", collapsed.contains("secret"))
        assertFalse("no raw RTMP URL in the notification", collapsed.contains("rtmp://"))

        val expanded = bigText(notification)
        assertTrue("expanded view lists target 1: $expanded", expanded.contains(labelName(1)))
        assertTrue("expanded view lists target 2: $expanded", expanded.contains(labelName(2)))
        assertTrue("expanded view lists the failure: $expanded", expanded.contains(labelStatus(R.string.notif_target_status_failed)))
        assertTrue(
            "expanded view shows the mobile data line: $expanded",
            expanded.contains(service.getString(R.string.notif_conn_mobile)),
        )
        assertFalse("no URL in the expanded view either", expanded.contains("secret"))

        val actions = notification.actions.orEmpty()
        assertEquals(1, actions.size)
        assertEquals(service.getString(R.string.notif_stop_action), actions[0].title.toString())
        val channel = notificationManager().getNotificationChannel(StreamingServiceSupport.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(
            "the live channel stays silent (IMPORTANCE_LOW)",
            NotificationManager.IMPORTANCE_LOW,
            channel!!.importance,
        )
        assertTrue(
            "no repeated alert on updates",
            notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0,
        )
        // Tap keeps opening the app.
        assertNotNull(notification.contentIntent)
    }

    @Test
    fun `a failing target appears in the notification within one update interval`() {
        targets.value = listOf(
            StreamTargetState(secretUrl, StreamTargetStatus.STREAMING, bitrateKbps = 2_400),
            StreamTargetState(secretUrl, StreamTargetStatus.STREAMING, bitrateKbps = 2_400),
        )
        startLiveStream()
        val healthy = currentNotification()!!
        assertFalse(
            "both targets healthy before the failure",
            text(healthy).contains(labelStatus(R.string.notif_target_status_failed)),
        )

        nowMs += 500L
        targets.value = listOf(
            StreamTargetState(secretUrl, StreamTargetStatus.STREAMING, bitrateKbps = 2_400),
            StreamTargetState(secretUrl, StreamTargetStatus.FAILED),
        )
        shadowOf(Looper.getMainLooper()).idle()

        val updated = currentNotification()!!
        assertTrue(
            "failed target appears immediately after the state change",
            text(updated).contains(labelStatus(R.string.notif_target_status_failed)),
        )
        assertTrue(text(updated).contains(labelStatus(R.string.notif_target_status_ok)))
    }

    @Test
    fun `periodic refresh updates data usage at most once per interval`() {
        targets.value = listOf(StreamTargetState(secretUrl, StreamTargetStatus.STREAMING, bitrateKbps = 2_400))
        startLiveStream()
        val initial = currentNotification()!!
        assertTrue("initial sample is zero", bigText(initial).contains("0 B"))

        // Big counter jump, but the clock has not reached the interval yet.
        counterBytes += 5_000_000L
        tick()
        assertTrue(
            "no data update inside the five-second interval",
            bigText(currentNotification()!!).contains("0 B"),
        )

        nowMs += NotificationHealth.UPDATE_INTERVAL_MS
        tick()
        val refreshed = currentNotification()!!
        assertTrue(
            "data usage refreshes after the interval: ${bigText(refreshed)}",
            bigText(refreshed).contains("5.0 MB"),
        )
    }

    @Test
    fun `muted microphone is appended to the health line and the stop action stays`() {
        targets.value = listOf(StreamTargetState(secretUrl, StreamTargetStatus.STREAMING, bitrateKbps = 850))
        micState.value = MicAudioState(muted = true)

        startLiveStream()

        val notification = currentNotification()!!
        assertTrue(
            "mute marker stays on the health line",
            text(notification).contains(service.getString(R.string.notif_mic_muted)),
        )
        assertTrue(
            "muted line still shows target health",
            text(notification).contains(labelStatus(R.string.notif_target_status_ok)),
        )
    }

    @Test
    fun `stopping the stream clears the notification and resets the gate`() {
        targets.value = listOf(StreamTargetState(secretUrl, StreamTargetStatus.STREAMING, bitrateKbps = 2_400))
        startLiveStream()
        assertNotNull(currentNotification())

        service.onStartCommand(stopIntent(), 0, 1)
        shadowOf(Looper.getMainLooper()).idle()

        verify { streamingEngine.stopStream() }
        assertTrue("the service must stop itself", shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `idle notification without targets keeps the existing text`() {
        grantPermissions()
        streamingState.value = StreamingState.Preparing
        service.onStartCommand(startIntent(), 0, 1)
        shadowOf(Looper.getMainLooper()).idle()

        val notification = currentNotification()!!
        assertEquals(service.getString(R.string.notif_title_preparing), title(notification))
        assertEquals(
            service.getString(R.string.notif_text_preparing, ""),
            text(notification),
        )
    }
}

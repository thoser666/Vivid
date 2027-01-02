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
 * #483: a live stream with an unmuted microphone must warn the streamer when
 * the input level stays silent. The service polls the pure watchdog, posts a
 * high-priority notification after 10 s and removes it when the condition
 * clears or the stream stops.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StreamingServiceMicSilenceWatchdogTest {

    private lateinit var streamingEngine: StreamingEngine
    private lateinit var chatBotController: ChatBotController
    private lateinit var service: StreamingService

    private val streamingState = MutableStateFlow<StreamingState>(StreamingState.Idle)
    private val micState = MutableStateFlow(MicAudioState(levelDbfs = -120f))
    private var nowMs = 1_000L

    @Before
    fun setUp() {
        streamingEngine = mockk(relaxed = true)
        every { streamingEngine.activeSourceKind } returns MutableStateFlow(VideoSourceKind.CAMERA)
        every { streamingEngine.streamingState } returns streamingState
        every { streamingEngine.sceneProjectionActive } returns MutableStateFlow(false)
        every { streamingEngine.replayState } returns MutableStateFlow<ReplayState>(ReplayState.Idle)
        every { streamingEngine.micAudioState } returns micState
        every { streamingEngine.targetStates } returns MutableStateFlow(emptyList())
        chatBotController = mockk(relaxed = true)

        service = Robolectric.buildService(StreamingService::class.java).get()
        service.streamingEngine = streamingEngine
        service.chatBotController = chatBotController
        service.micSilenceClock = { nowMs }
    }

    private fun startIntent() = Intent(
        RuntimeEnvironment.getApplication(),
        StreamingService::class.java,
    )
        .setAction(StreamingServiceSupport.ACTION_START_STREAM)
        .putStringArrayListExtra(
            StreamingServiceSupport.EXTRA_STREAM_URLS,
            ArrayList(listOf("rtmp://localhost/live/stream")),
        )

    private fun stopIntent() = Intent(RuntimeEnvironment.getApplication(), StreamingService::class.java)
        .setAction(StreamingServiceSupport.ACTION_STOP_STREAM)

    private fun grantPermissions() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    private fun notificationManager(): NotificationManager =
        service.getSystemService(NotificationManager::class.java)

    private fun silenceNotification(): Notification? =
        shadowOf(notificationManager())
            .getNotification(StreamingServiceSupport.MIC_SILENCE_NOTIFICATION_ID)

    private fun startLiveStream() {
        grantPermissions()
        streamingState.value = StreamingState.Streaming
        service.onStartCommand(startIntent(), 0, 1)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun tick() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    @Test
    fun `silent unmuted live stream posts a high priority alert after ten seconds and clears when audio returns`() {
        startLiveStream()
        tick()
        assertNull("no alert before the hold duration", silenceNotification())

        nowMs += 9_900L
        tick()
        assertNull("no alert at 9.9 s of silence", silenceNotification())

        nowMs += 100L
        tick()
        val alert = silenceNotification()
        assertNotNull("alert must appear at 10 s of silence", alert)
        assertEquals(StreamingServiceSupport.MIC_SILENCE_CHANNEL_ID, alert!!.channelId)
        assertEquals(
            service.getString(R.string.notif_mic_silence_title),
            alert.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        assertEquals(
            service.getString(R.string.notif_mic_silence_text),
            alert.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        val channel = notificationManager()
            .getNotificationChannel(StreamingServiceSupport.MIC_SILENCE_CHANNEL_ID)
        assertNotNull("channel must be created", channel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel!!.importance)

        // Real input returns: the alert is removed on the next poll.
        nowMs += 500L
        micState.value = MicAudioState(levelDbfs = -24f)
        tick()
        assertNull("audio must clear the silence alert", silenceNotification())
    }

    @Test
    fun `muted microphone never posts a silence alert`() {
        micState.value = MicAudioState(levelDbfs = -120f, muted = true)
        startLiveStream()
        assertNull(silenceNotification())

        nowMs += 30_000L
        tick()
        assertNull("a muted microphone is the streamer's choice", silenceNotification())
    }

    @Test
    fun `unmeasured bypass paths never post a silence alert`() {
        micState.value = MicAudioState(
            levelDbfs = -120f,
            bypassReason = com.vivid.core.data.MicBypassReason.LEGACY_PATH,
        )
        startLiveStream()
        nowMs += 30_000L
        tick()
        assertNull("legacy path has no measured level", silenceNotification())
    }

    @Test
    fun `non-live stream states never post a silence alert`() {
        grantPermissions()
        streamingState.value = StreamingState.Preparing
        service.onStartCommand(startIntent(), 0, 1)
        shadowOf(Looper.getMainLooper()).idle()

        nowMs += 30_000L
        tick()
        assertNull("only a live stream alerts", silenceNotification())
    }

    @Test
    fun `stopping the stream clears an active silence alert`() {
        startLiveStream()
        nowMs += 10_000L
        tick()
        assertNotNull(silenceNotification())

        service.onStartCommand(stopIntent(), 0, 1)
        assertNull("stopping the stream must remove the alert", silenceNotification())
        verify { streamingEngine.stopStream() }
    }
}

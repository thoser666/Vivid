package com.vivid.feature.streaming

import com.vivid.core.data.MicAudioState
import com.vivid.core.data.MicBypassReason
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MicSilenceWatchdogTest {
    private val watchdog = MicSilenceWatchdog(holdMs = 10_000L)

    private fun silent(
        levelDbfs: Float = -120f,
        muted: Boolean = false,
        bypassReason: MicBypassReason? = null,
    ) = MicAudioState(levelDbfs = levelDbfs, muted = muted, bypassReason = bypassReason)

    @Test
    fun `alerts only after continuous silence reaches the hold duration`() {
        val mic = silent()
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 1_000L))
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 10_999L))
        assertTrue(watchdog.update(StreamingState.Streaming, mic, 11_000L))
        assertTrue(watchdog.isAlerting)
    }

    @Test
    fun `a short noise resets the silence timer`() {
        val mic = silent()
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 0L))
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 8_000L))
        // Audio returns briefly, then the microphone goes silent again.
        assertFalse(watchdog.update(StreamingState.Streaming, silent(levelDbfs = -40f), 9_000L))
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 10_000L))
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 19_999L))
        assertTrue(watchdog.update(StreamingState.Streaming, mic, 20_000L))
    }

    @Test
    fun `never alerts while the microphone is muted`() {
        val mic = silent(muted = true)
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 0L))
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 20_000L))
    }

    @Test
    fun `clears the alert when the microphone is muted or audio returns`() {
        val mic = silent()
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 0L))
        assertTrue(watchdog.update(StreamingState.Streaming, mic, 10_000L))

        assertFalse(watchdog.update(StreamingState.Streaming, mic.copy(muted = true), 10_500L))
        assertFalse(watchdog.isAlerting)

        assertFalse(watchdog.update(StreamingState.Streaming, mic, 11_000L))
        assertTrue(watchdog.update(StreamingState.Streaming, mic, 21_000L))
        assertFalse(watchdog.update(StreamingState.Streaming, silent(levelDbfs = -30f), 21_500L))
    }

    @Test
    fun `never alerts unless the stream is live`() {
        val mic = silent()
        for (state in listOf(
            StreamingState.Idle,
            StreamingState.Preparing,
            StreamingState.Failed("offline"),
        )) {
            assertFalse(watchdog.update(state, mic, 0L))
            assertFalse(watchdog.update(state, mic, 30_000L))
        }
        assertFalse(watchdog.isAlerting)
    }

    @Test
    fun `stopping the stream clears an active alert`() {
        val mic = silent()
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 0L))
        assertTrue(watchdog.update(StreamingState.Streaming, mic, 10_000L))
        assertFalse(watchdog.update(StreamingState.Idle, mic, 10_100L))
        assertFalse(watchdog.isAlerting)
    }

    @Test
    fun `ignores levels above the silence threshold and honors the boundary`() {
        assertFalse(watchdog.update(StreamingState.Streaming, silent(levelDbfs = -89f), 0L))
        assertFalse(watchdog.update(StreamingState.Streaming, silent(levelDbfs = -89f), 20_000L))
        assertFalse(watchdog.update(StreamingState.Streaming, silent(levelDbfs = -90f), 20_500L))
        assertTrue(watchdog.update(StreamingState.Streaming, silent(levelDbfs = -90f), 30_500L))
    }

    @Test
    fun `does not treat paths without a measured microphone level as silent`() {
        val unmeasured = listOf(
            MicBypassReason.LEGACY_PATH,
            MicBypassReason.NON_MIC_INPUT,
            MicBypassReason.UNSUPPORTED_SCHEMA,
            MicBypassReason.PROCESSING_ERROR,
        )
        for (reason in unmeasured) {
            val mic = silent(levelDbfs = -120f, bypassReason = reason)
            assertFalse(watchdog.update(StreamingState.Streaming, mic, 0L), "must ignore $reason")
            assertFalse(watchdog.update(StreamingState.Streaming, mic, 30_000L), "must ignore $reason")
        }
    }

    @Test
    fun `watches the microphone when the chain is disabled but the level is measured`() {
        val mic = silent(levelDbfs = -120f, bypassReason = MicBypassReason.CHAIN_DISABLED)
        assertFalse(watchdog.update(StreamingState.Streaming, mic, 0L))
        assertTrue(watchdog.update(StreamingState.Streaming, mic, 10_000L))
    }
}

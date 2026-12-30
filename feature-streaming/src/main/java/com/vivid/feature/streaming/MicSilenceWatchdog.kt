package com.vivid.feature.streaming

import com.vivid.core.data.MicAudioState
import com.vivid.core.data.MicBypassReason

/**
 * Detects a live stream whose microphone is not muted but has been silent for
 * [holdMs]. The watchdog is pure: the caller supplies monotonic time and polls
 * or feeds it state updates.
 *
 * Only states with a measured microphone level are considered. Paths that
 * cannot measure the microphone (legacy encoder path, file audio, an
 * unsupported schema or a processing error) never raise the alert.
 */
class MicSilenceWatchdog(
    private val holdMs: Long = DEFAULT_HOLD_MS,
    private val silenceThresholdDbfs: Float = DEFAULT_SILENCE_THRESHOLD_DBFS,
) {
    init {
        require(holdMs > 0) { "holdMs must be positive" }
        require(silenceThresholdDbfs in -120f..0f) { "silenceThresholdDbfs must be in -120..0" }
    }

    private var silentSinceMs: Long? = null

    /** True while the current continuous silence episode has reached [holdMs]. */
    var isAlerting: Boolean = false
        private set

    /**
     * Feeds one observation and returns true when the silence alert should be
     * shown. The alert clears immediately as soon as any condition no longer
     * holds.
     */
    fun update(streamState: StreamingState, mic: MicAudioState, nowMs: Long): Boolean {
        val measurableLevel = mic.bypassReason == null || mic.bypassReason == MicBypassReason.CHAIN_DISABLED
        val silent = streamState is StreamingState.Streaming &&
            !mic.muted &&
            measurableLevel &&
            mic.levelDbfs <= silenceThresholdDbfs
        if (!silent) {
            reset()
            return false
        }
        val started = silentSinceMs ?: nowMs.also { silentSinceMs = it }
        isAlerting = (nowMs - started).coerceAtLeast(0L) >= holdMs
        return isAlerting
    }

    fun reset() {
        silentSinceMs = null
        isAlerting = false
    }

    companion object {
        const val DEFAULT_HOLD_MS = 10_000L
        const val DEFAULT_SILENCE_THRESHOLD_DBFS = -90f
    }
}

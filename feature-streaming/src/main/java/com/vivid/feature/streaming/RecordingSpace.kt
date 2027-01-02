package com.vivid.feature.streaming

import java.io.File

/** Free-space state of the recording directory (#584). */
enum class RecordingSpaceStatus {
    /** Enough space for a longer recording. */
    OK,

    /** Starting is allowed, but the streamer should be warned before go-live. */
    LOW,

    /** Starting a recording is refused so the muxer cannot run out of space mid-recording. */
    CRITICAL,
}

/**
 * Pure free-space policy for local recordings. The thresholds are deliberately
 * generous because an IRL stream can record for a long time in the background.
 */
object RecordingSpace {
    /** Below this the preflight panel warns before go-live. */
    const val MIN_FREE_WARN_BYTES = 250L * 1024L * 1024L

    /** Below this a new local recording is not started. */
    const val MIN_FREE_START_BYTES = 50L * 1024L * 1024L

    fun statusOf(freeBytes: Long): RecordingSpaceStatus = when {
        freeBytes < MIN_FREE_START_BYTES -> RecordingSpaceStatus.CRITICAL
        freeBytes < MIN_FREE_WARN_BYTES -> RecordingSpaceStatus.LOW
        else -> RecordingSpaceStatus.OK
    }

    fun canStart(freeBytes: Long): Boolean = statusOf(freeBytes) != RecordingSpaceStatus.CRITICAL

    /**
     * Usable bytes of [directory] (or its nearest existing parent when the
     * recording folder does not exist yet). Unknown paths fail open with
     * [Long.MAX_VALUE] so a probe problem never blocks recording.
     */
    fun freeBytes(directory: File): Long {
        var target: File? = directory
        while (target != null && !target.exists()) target = target.parentFile
        val existing = target ?: return Long.MAX_VALUE
        return runCatching { existing.usableSpace.coerceAtLeast(0L) }.getOrDefault(Long.MAX_VALUE)
    }
}

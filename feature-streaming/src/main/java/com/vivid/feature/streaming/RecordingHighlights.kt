package com.vivid.feature.streaming

import java.io.File

/**
 * Pure highlight math for local recordings (#584).
 *
 * A mark is a timestamp relative to the start of a recording. A clip window
 * keeps [DEFAULT_BEFORE_MS] before and [DEFAULT_AFTER_MS] after the mark,
 * clamped to the recording length. Overlapping or touching windows are merged
 * so a burst of marks exports one clip instead of duplicates.
 */
object RecordingHighlights {
    const val DEFAULT_BEFORE_MS = 15_000L
    const val DEFAULT_AFTER_MS = 15_000L
    const val MAX_MARKS = 100

    fun clamp(atMs: Long, durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        return atMs.coerceIn(0L, durationMs)
    }

    /** Clip window around one mark, or null when nothing can be exported. */
    fun clipRange(
        markMs: Long,
        durationMs: Long,
        beforeMs: Long = DEFAULT_BEFORE_MS,
        afterMs: Long = DEFAULT_AFTER_MS,
    ): LongRange? {
        if (durationMs <= 0L) return null
        val mark = clamp(markMs, durationMs)
        val start = (mark - beforeMs.coerceAtLeast(0L)).coerceAtLeast(0L)
        val end = (mark + afterMs.coerceAtLeast(0L)).coerceAtMost(durationMs)
        if (end <= start) return null
        return start..end
    }

    /** Sorted clip windows for all marks, merged when they overlap or touch. */
    fun clipRanges(
        marks: List<Long>,
        durationMs: Long,
        beforeMs: Long = DEFAULT_BEFORE_MS,
        afterMs: Long = DEFAULT_AFTER_MS,
    ): List<LongRange> {
        val ranges = marks
            .mapNotNull { clipRange(it, durationMs, beforeMs, afterMs) }
            .sortedBy { it.first }
        val merged = mutableListOf<LongRange>()
        for (range in ranges) {
            val last = merged.lastOrNull()
            if (last != null && range.first <= last.last) {
                merged[merged.lastIndex] = last.first..maxOf(last.last, range.last)
            } else {
                merged += range
            }
        }
        return merged
    }
}

/**
 * Tracks mark timestamps relative to the running recording. The engine owns
 * one session and resets it whenever recording starts or stops.
 */
class HighlightSession(private val maxMarks: Int = RecordingHighlights.MAX_MARKS) {
    private var startedAtMs: Long? = null
    private val marks = mutableListOf<Long>()

    val isActive: Boolean get() = startedAtMs != null

    fun start(nowMs: Long) {
        startedAtMs = nowMs
        marks.clear()
    }

    /** Stores a mark relative to the recording start; false when no recording runs or the cap is reached. */
    fun mark(nowMs: Long): Boolean {
        val started = startedAtMs ?: return false
        if (marks.size >= maxMarks) return false
        marks += (nowMs - started).coerceAtLeast(0L)
        return true
    }

    fun current(): List<Long> = marks.toList()

    fun stop(): List<Long> {
        val result = marks.toList()
        marks.clear()
        startedAtMs = null
        return result
    }

    fun reset() {
        marks.clear()
        startedAtMs = null
    }
}

/**
 * Persists highlight marks in a line-based sidecar next to the recording.
 * The text format needs no Android or serialization dependency and tolerates
 * a corrupt sidecar by returning an empty list.
 */
class HighlightStore {

    fun save(recording: File, marks: List<Long>): Boolean = runCatching {
        val clean = marks.filter { it >= 0L }.distinct().sorted().take(RecordingHighlights.MAX_MARKS)
        val file = sidecarFor(recording)
        file.parentFile?.mkdirs()
        file.writeText(
            buildString {
                appendLine(HEADER)
                clean.forEach { appendLine(it) }
            },
        )
        true
    }.getOrDefault(false)

    fun load(recording: File): List<Long> = runCatching {
        val file = sidecarFor(recording)
        if (!file.isFile) return emptyList()
        val lines = file.readLines()
        if (lines.firstOrNull()?.trim() != HEADER) return emptyList()
        lines.drop(1)
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { it >= 0L }
            .distinct()
            .sorted()
    }.getOrDefault(emptyList())

    fun delete(recording: File): Boolean {
        val file = sidecarFor(recording)
        return !file.exists() || file.delete()
    }

    companion object {
        const val SIDECAR_SUFFIX = ".highlights.txt"
        private const val HEADER = "vivid-highlights-v1"

        fun sidecarFor(recording: File): File =
            File(recording.parentFile, recording.nameWithoutExtension + SIDECAR_SUFFIX)
    }
}

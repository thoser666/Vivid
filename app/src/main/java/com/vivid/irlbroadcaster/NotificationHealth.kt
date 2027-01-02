package com.vivid.irlbroadcaster

import com.vivid.R
import com.vivid.feature.streaming.StreamTargetState
import com.vivid.feature.streaming.StreamTargetStatus
import java.util.Locale

/** Connection type shown next to the live data figure in the expanded notification. */
enum class NotificationConnectionType { WIFI, MOBILE, OTHER, UNKNOWN }

/** Resolves a string resource with optional format arguments (service `getString`). */
typealias NotificationStringResolver = (Int, Array<Any>) -> String

/**
 * Pure mapping from [StreamTargetState]s and the data counter to notification
 * text (#485). No Android imports beyond the resource ids so every branch is
 * testable in plain JVM tests.
 *
 * Nothing here reads [StreamTargetState.url]: the notification must never show
 * a stream URL or key.
 */
object NotificationHealth {

    /** Periodic notification refresh interval while a stream is live. */
    const val UPDATE_INTERVAL_MS = 5_000L

    fun statusLabelRes(status: StreamTargetStatus): Int = when (status) {
        StreamTargetStatus.STREAMING -> R.string.notif_target_status_ok
        StreamTargetStatus.PREPARING -> R.string.notif_target_status_connecting
        StreamTargetStatus.FAILED -> R.string.notif_target_status_failed
        StreamTargetStatus.IDLE -> R.string.notif_target_status_disconnected
    }

    fun connectionLabelRes(type: NotificationConnectionType): Int = when (type) {
        NotificationConnectionType.WIFI -> R.string.notif_conn_wifi
        NotificationConnectionType.MOBILE -> R.string.notif_conn_mobile
        NotificationConnectionType.OTHER,
        NotificationConnectionType.UNKNOWN,
        -> R.string.notif_conn_other
    }

    /** Locale-aware data size with decimal units (1 kB = 1000 B), as used for mobile data. */
    fun formatDataSize(bytes: Long, locale: Locale): String = when {
        bytes <= 0L -> String.format(locale, "%d B", 0)
        bytes < 1_000L -> String.format(locale, "%d B", bytes)
        bytes < 1_000_000L -> String.format(locale, "%.1f kB", bytes / 1_000.0)
        bytes < 1_000_000_000L -> String.format(locale, "%.1f MB", bytes / 1_000_000.0)
        else -> String.format(locale, "%.2f GB", bytes / 1_000_000_000.0)
    }

    /** Formats a measured bitrate; zero or negative values mean "no measurement yet". */
    fun formatBitrate(
        kbps: Int,
        locale: Locale,
        resolve: NotificationStringResolver,
    ): String? {
        if (kbps <= 0) return null
        return if (kbps >= 1_000) {
            resolve(
                R.string.notif_health_bitrate_mbps,
                arrayOf(String.format(locale, "%.1f", kbps / 1_000.0)),
            )
        } else {
            resolve(R.string.notif_health_bitrate_kbps, arrayOf(kbps))
        }
    }

    /** Highest bitrate reported by a currently live target, or null. */
    fun liveBitrateKbps(states: List<StreamTargetState>): Int? =
        states.filter { it.status == StreamTargetStatus.STREAMING }
            .mapNotNull { it.bitrateKbps }
            .maxOrNull()

    fun targetName(index: Int, resolve: NotificationStringResolver): String =
        resolve(R.string.notif_target_name, arrayOf(index + 1))

    /** One expanded row: generic target name (index, never the URL), status, bitrate. */
    fun targetRow(
        index: Int,
        state: StreamTargetState,
        locale: Locale,
        resolve: NotificationStringResolver,
    ): String {
        val details = buildList {
            add(resolve(statusLabelRes(state.status), emptyArray()))
            if (state.status == StreamTargetStatus.STREAMING) {
                state.bitrateKbps?.let { formatBitrate(it, locale, resolve) }?.let(::add)
            }
        }.joinToString(" · ")
        return resolve(
            R.string.notif_target_row,
            arrayOf(targetName(index, resolve), details),
        )
    }

    /**
     * Collapsed second line: live bitrate plus one short status per target,
     * e.g. `2.4 Mbit/s · Target 1 ok · Target 2 connecting…`.
     * Returns null when there is no target to report.
     */
    fun summaryLine(
        states: List<StreamTargetState>,
        locale: Locale,
        resolve: NotificationStringResolver,
    ): String? {
        if (states.isEmpty()) return null
        val parts = buildList {
            liveBitrateKbps(states)?.let { formatBitrate(it, locale, resolve) }?.let(::add)
            states.forEachIndexed { index, state ->
                add(
                    resolve(
                        R.string.notif_target_summary,
                        arrayOf(
                            targetName(index, resolve),
                            resolve(statusLabelRes(state.status), emptyArray()),
                        ),
                    ),
                )
            }
        }
        return parts.joinToString(" · ")
    }

    /**
     * Expanded notification lines: one row per target plus the live data usage
     * (bytes sent since stream start and the connection type) when available.
     */
    fun expandedLines(
        states: List<StreamTargetState>,
        dataBytes: Long?,
        connectionType: NotificationConnectionType,
        locale: Locale,
        resolve: NotificationStringResolver,
    ): List<String> = buildList {
        states.forEachIndexed { index, state ->
            add(targetRow(index, state, locale, resolve))
        }
        if (dataBytes != null && dataBytes >= 0L) {
            add(
                resolve(
                    R.string.notif_health_data_usage,
                    arrayOf(
                        formatDataSize(dataBytes, locale),
                        resolve(connectionLabelRes(connectionType), emptyArray()),
                    ),
                ),
            )
        }
    }

    /** True when at least one target is live; used to decide whether to show health text. */
    fun hasLiveTarget(states: List<StreamTargetState>): Boolean =
        states.any { it.status == StreamTargetStatus.STREAMING }
}

/**
 * Coalesces notification updates: meaningful key changes emit immediately,
 * periodic bitrate/data changes emit at most once per [intervalMs]. The
 * fingerprint suppresses a notify() call when the visible text did not change.
 */
class NotificationUpdateGate(
    private val intervalMs: Long = NotificationHealth.UPDATE_INTERVAL_MS,
) {
    data class Key(
        val title: String,
        val stateKey: String,
        val muted: Boolean,
        val statuses: List<StreamTargetStatus>,
    )

    private var lastKey: Key? = null
    private var lastFingerprint: String? = null
    private var lastEmitAtMs: Long = Long.MIN_VALUE

    fun shouldEmit(key: Key, fingerprint: String, nowMs: Long): Boolean {
        val keyChanged = key != lastKey
        val due = lastEmitAtMs == Long.MIN_VALUE || nowMs - lastEmitAtMs >= intervalMs
        if (!keyChanged && !due) return false
        if (!keyChanged && fingerprint == lastFingerprint) {
            // Nothing visible changed: remember the check, keep the notification quiet.
            lastEmitAtMs = nowMs
            return false
        }
        lastKey = key
        lastFingerprint = fingerprint
        lastEmitAtMs = nowMs
        return true
    }

    fun reset() {
        lastKey = null
        lastFingerprint = null
        lastEmitAtMs = Long.MIN_VALUE
    }
}

/**
 * Data usage meter for the streaming notification (#485).
 *
 * Wraps a monotonic byte counter for the app UID (Android: `TrafficStats`)
 * and tracks the delta since the current stream started. Callback-based so the
 * reset/clamp behaviour is testable without Android.
 */
class StreamDataMeter(private val readBytes: () -> Long) {
    private var baseline: Long = UNSTARTED
    private var accumulatedBytes: Long = 0L

    /** Starts a fresh measurement; a counter value < 0 marks the source as unsupported. */
    fun restart() {
        val now = readBytes()
        accumulatedBytes = 0L
        baseline = if (now >= 0L) now else UNSTARTED
    }

    /**
     * Samples the counter and returns the bytes sent since [restart], or null
     * when the platform counter is unavailable. A counter that goes backwards
     * (UID counter reset) is rebased instead of producing a negative value.
     */
    fun sample(): Long? {
        val now = readBytes()
        if (now < 0L) return null
        if (baseline == UNSTARTED) {
            baseline = now
            return accumulatedBytes
        }
        if (now >= baseline) {
            accumulatedBytes += now - baseline
            baseline = now
        } else {
            accumulatedBytes += now
            baseline = now
        }
        return accumulatedBytes
    }

    companion object {
        private const val UNSTARTED = -1L
    }
}

package com.vivid.irlbroadcaster

import com.vivid.R
import com.vivid.feature.streaming.StreamTargetState
import com.vivid.feature.streaming.StreamTargetStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * #485: pure notification text/row mapping, data-size formatting and the
 * update coalescing gate. No Android framework needed.
 */
class NotificationHealthTest {

    private val patterns: Map<Int, String> = mapOf(
        R.string.notif_target_name to "Target %1\$d",
        R.string.notif_target_row to "%1\$s: %2\$s",
        R.string.notif_target_summary to "%1\$s %2\$s",
        R.string.notif_target_status_ok to "ok",
        R.string.notif_target_status_connecting to "connecting…",
        R.string.notif_target_status_failed to "failed",
        R.string.notif_target_status_disconnected to "disconnected",
        R.string.notif_health_bitrate_mbps to "%1\$s Mbit/s",
        R.string.notif_health_bitrate_kbps to "%1\$d kbit/s",
        R.string.notif_health_data_usage to "Data: %1\$s · %2\$s",
        R.string.notif_conn_wifi to "Wi-Fi",
        R.string.notif_conn_mobile to "Mobile",
        R.string.notif_conn_other to "Network",
    )

    private val resolve: NotificationStringResolver = { id, args ->
        val pattern = patterns[id] ?: error("unmapped string resource $id")
        if (args.isEmpty()) pattern else String.format(Locale.US, pattern, *args)
    }

    private fun target(
        url: String = "rtmp://example.invalid/live/secret-key",
        status: StreamTargetStatus,
        kbps: Int? = null,
    ) = StreamTargetState(url = url, status = status, bitrateKbps = kbps)

    @Test
    fun `summary line lists both targets when one is healthy and one is reconnecting`() {
        val states = listOf(
            target(status = StreamTargetStatus.STREAMING, kbps = 2_400),
            target(status = StreamTargetStatus.PREPARING),
        )

        val line = NotificationHealth.summaryLine(states, Locale.US, resolve)

        assertEquals("2.4 Mbit/s · Target 1 ok · Target 2 connecting…", line)
    }

    @Test
    fun `summary line reports a failed target and never leaks the stream URL or key`() {
        val states = listOf(
            target(status = StreamTargetStatus.STREAMING, kbps = 850),
            target(status = StreamTargetStatus.FAILED),
        )

        val line = NotificationHealth.summaryLine(states, Locale.US, resolve)!!

        assertEquals("850 kbit/s · Target 1 ok · Target 2 failed", line)
        assertFalse("stream key must not appear", line.contains("secret-key"))
        assertFalse("stream URL must not appear", line.contains("rtmp://"))
    }

    @Test
    fun `summary line omits the bitrate when no live target reports one`() {
        val states = listOf(target(status = StreamTargetStatus.STREAMING, kbps = null))

        val line = NotificationHealth.summaryLine(states, Locale.US, resolve)

        assertEquals("Target 1 ok", line)
    }

    @Test
    fun `summary line is neutral for a single healthy target and null without targets`() {
        assertEquals(
            "Target 1 ok",
            NotificationHealth.summaryLine(listOf(target(status = StreamTargetStatus.STREAMING)), Locale.US, resolve),
        )
        assertNull(NotificationHealth.summaryLine(emptyList(), Locale.US, resolve))
    }

    @Test
    fun `expanded rows list every target with status and bitrate`() {
        val states = listOf(
            target(status = StreamTargetStatus.STREAMING, kbps = 2_400),
            target(status = StreamTargetStatus.FAILED),
            target(status = StreamTargetStatus.IDLE),
            target(status = StreamTargetStatus.PREPARING),
        )

        val rows = NotificationHealth.expandedLines(
            states = states,
            dataBytes = null,
            connectionType = NotificationConnectionType.WIFI,
            locale = Locale.US,
            resolve = resolve,
        )

        assertEquals(
            listOf(
                "Target 1: ok · 2.4 Mbit/s",
                "Target 2: failed",
                "Target 3: disconnected",
                "Target 4: connecting…",
            ),
            rows,
        )
    }

    @Test
    fun `expanded view adds data usage and connection type when the counter is available`() {
        val lines = NotificationHealth.expandedLines(
            states = listOf(target(status = StreamTargetStatus.STREAMING, kbps = 2_400)),
            dataBytes = 1_500_000_000L,
            connectionType = NotificationConnectionType.MOBILE,
            locale = Locale.GERMANY,
            resolve = resolve,
        )

        assertEquals(
            listOf(
                "Target 1: ok · 2,4 Mbit/s",
                "Data: 1,50 GB · Mobile",
            ),
            lines,
        )
    }

    @Test
    fun `expanded view hides the data line when the platform counter is unavailable`() {
        val lines = NotificationHealth.expandedLines(
            states = listOf(target(status = StreamTargetStatus.FAILED)),
            dataBytes = null,
            connectionType = NotificationConnectionType.UNKNOWN,
            locale = Locale.US,
            resolve = resolve,
        )

        assertEquals(listOf("Target 1: failed"), lines)
    }

    @Test
    fun `data size formatting is locale aware and switches units at decimal thresholds`() {
        assertEquals("0 B", NotificationHealth.formatDataSize(0, Locale.US))
        assertEquals("512 B", NotificationHealth.formatDataSize(512, Locale.US))
        assertEquals("1.5 kB", NotificationHealth.formatDataSize(1_500, Locale.US))
        assertEquals("2.4 MB", NotificationHealth.formatDataSize(2_400_000, Locale.US))
        assertEquals("2,4 MB", NotificationHealth.formatDataSize(2_400_000, Locale.GERMANY))
        assertEquals("1.50 GB", NotificationHealth.formatDataSize(1_500_000_000, Locale.US))
    }

    @Test
    fun `bitrate formatting uses kbit below one megabit and Mbit with one decimal above`() {
        assertEquals("850 kbit/s", NotificationHealth.formatBitrate(850, Locale.US, resolve))
        assertEquals("2.4 Mbit/s", NotificationHealth.formatBitrate(2_400, Locale.US, resolve))
        assertNull(NotificationHealth.formatBitrate(0, Locale.US, resolve))
        assertNull(NotificationHealth.formatBitrate(-5, Locale.US, resolve))
    }

    @Test
    fun `update gate coalesces repeated updates inside the interval`() {
        val gate = NotificationUpdateGate(intervalMs = 5_000)
        val key = NotificationUpdateGate.Key("Vivid is live", "live", false, listOf(StreamTargetStatus.STREAMING))

        assertTrue("first update always emits", gate.shouldEmit(key, "text-a", nowMs = 0))
        assertFalse("same content inside interval is dropped", gate.shouldEmit(key, "text-a", nowMs = 1_000))
        assertFalse("changed content inside interval is coalesced", gate.shouldEmit(key, "text-b", nowMs = 4_000))
        assertTrue("changed content at the interval boundary emits", gate.shouldEmit(key, "text-b", nowMs = 5_000))
        assertFalse("identical content at the next boundary stays quiet", gate.shouldEmit(key, "text-b", nowMs = 10_000))
    }

    @Test
    fun `update gate emits immediately on a meaningful key change`() {
        val gate = NotificationUpdateGate(intervalMs = 5_000)
        val healthy = NotificationUpdateGate.Key("Vivid is live", "live", false, listOf(StreamTargetStatus.STREAMING))
        val degraded = healthy.copy(statuses = listOf(StreamTargetStatus.STREAMING, StreamTargetStatus.FAILED))

        assertTrue(gate.shouldEmit(healthy, "a", nowMs = 0))
        assertTrue("status change emits without waiting", gate.shouldEmit(degraded, "b", nowMs = 500))
        val muted = degraded.copy(muted = true)
        assertTrue("mute change emits without waiting", gate.shouldEmit(muted, "c", nowMs = 600))
    }

    @Test
    fun `data meter accumulates deltas and resets on a new stream`() {
        var counter = 1_000L
        val meter = StreamDataMeter { counter }

        meter.restart()
        assertEquals(0L, meter.sample())
        counter = 11_000L
        assertEquals(10_000L, meter.sample())
        assertEquals(10_000L, meter.sample())

        meter.restart()
        assertEquals(0L, meter.sample())
        counter = 12_500L
        assertEquals(1_500L, meter.sample())
        counter = 15_000L
        assertEquals(4_000L, meter.sample())
    }

    @Test
    fun `data meter returns null when the platform counter is unsupported`() {
        val meter = StreamDataMeter { -1L }

        meter.restart()

        assertNull(meter.sample())
    }

    @Test
    fun `data meter rebases a counter that goes backwards instead of going negative`() {
        var counter = 5_000L
        val meter = StreamDataMeter { counter }

        meter.restart()
        counter = 6_000L
        assertEquals(1_000L, meter.sample())
        counter = 200L // UID counter reset
        assertEquals(1_200L, meter.sample())
        counter = 1_200L
        assertEquals(2_200L, meter.sample())
    }
}

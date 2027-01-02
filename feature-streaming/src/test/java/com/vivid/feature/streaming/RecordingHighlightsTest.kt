package com.vivid.feature.streaming

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class RecordingHighlightsTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `clip range keeps the window before and after a mark`() {
        assertEquals(45_000L..75_000L, RecordingHighlights.clipRange(60_000L, 120_000L))
    }

    @Test
    fun `clip range clamps at the recording start and end`() {
        assertEquals(0L..20_000L, RecordingHighlights.clipRange(5_000L, 120_000L))
        assertEquals(103_000L..120_000L, RecordingHighlights.clipRange(118_000L, 120_000L))
        assertEquals(0L..4_000L, RecordingHighlights.clipRange(1_000L, 4_000L))
    }

    @Test
    fun `clip range is null without a usable duration`() {
        assertNull(RecordingHighlights.clipRange(1_000L, 0L))
        assertNull(RecordingHighlights.clipRange(1_000L, -5L))
    }

    @Test
    fun `clip range with zero windows is null`() {
        assertNull(RecordingHighlights.clipRange(10_000L, 20_000L, beforeMs = 0, afterMs = 0))
    }

    @Test
    fun `clip ranges merge overlapping and touching windows`() {
        // Two close marks share one window; a far mark keeps its own clip.
        val ranges = RecordingHighlights.clipRanges(
            marks = listOf(60_000L, 10_000L, 70_000L, 110_000L),
            durationMs = 120_000L,
        )

        assertEquals(listOf(0L..25_000L, 45_000L..85_000L, 95_000L..120_000L), ranges)
    }

    @Test
    fun `touching clip windows merge into one clip`() {
        val ranges = RecordingHighlights.clipRanges(
            marks = listOf(20_000L, 50_000L),
            durationMs = 120_000L,
            beforeMs = 15_000L,
            afterMs = 15_000L,
        )

        assertEquals(listOf(5_000L..65_000L), ranges)
    }

    @Test
    fun `clip ranges are empty when the duration is unknown`() {
        assertTrue(RecordingHighlights.clipRanges(listOf(1_000L), 0L).isEmpty())
    }

    @Test
    fun `highlight session stores marks relative to the start`() {
        val session = HighlightSession()

        assertFalse(session.mark(5_000L))
        session.start(1_000L)
        assertTrue(session.mark(3_500L))
        assertTrue(session.mark(2_000L), "a clock that goes backwards clamps to zero")
        assertEquals(listOf(2_500L, 1_000L), session.current())

        val stopped = session.stop()
        assertEquals(listOf(2_500L, 1_000L), stopped)
        assertFalse(session.isActive)
        assertTrue(session.current().isEmpty())
        assertFalse(session.mark(9_000L))
    }

    @Test
    fun `highlight session caps the number of marks`() {
        val session = HighlightSession(maxMarks = 2)
        session.start(0L)

        assertTrue(session.mark(1L))
        assertTrue(session.mark(2L))
        assertFalse(session.mark(3L))
        assertEquals(2, session.current().size)
    }

    @Test
    fun `highlight store round-trips marks and deletes the sidecar`() {
        val recording = File(tempDir, "replay-1.mp4").apply { writeText("video") }
        val store = HighlightStore()

        assertTrue(store.save(recording, listOf(20_000L, 5_000L, 5_000L, -3L)))
        assertEquals(listOf(5_000L, 20_000L), store.load(recording))
        assertTrue(HighlightStore.sidecarFor(recording).isFile)

        assertTrue(store.delete(recording))
        assertFalse(HighlightStore.sidecarFor(recording).exists())
        assertTrue(store.load(recording).isEmpty())
    }

    @Test
    fun `highlight store tolerates a missing or corrupt sidecar`() {
        val recording = File(tempDir, "replay-2.mp4").apply { writeText("video") }
        val store = HighlightStore()

        assertTrue(store.load(recording).isEmpty())

        HighlightStore.sidecarFor(recording).writeText("not a valid sidecar\n5000\n")
        assertTrue(store.load(recording).isEmpty())
    }

    @Test
    fun `space status follows the warn and start thresholds`() {
        assertEquals(RecordingSpaceStatus.CRITICAL, RecordingSpace.statusOf(0L))
        assertEquals(RecordingSpaceStatus.CRITICAL, RecordingSpace.statusOf(RecordingSpace.MIN_FREE_START_BYTES - 1))
        assertEquals(RecordingSpaceStatus.LOW, RecordingSpace.statusOf(RecordingSpace.MIN_FREE_START_BYTES))
        assertEquals(RecordingSpaceStatus.LOW, RecordingSpace.statusOf(RecordingSpace.MIN_FREE_WARN_BYTES - 1))
        assertEquals(RecordingSpaceStatus.OK, RecordingSpace.statusOf(RecordingSpace.MIN_FREE_WARN_BYTES))
        assertFalse(RecordingSpace.canStart(10L * 1024L * 1024L))
        assertTrue(RecordingSpace.canStart(RecordingSpace.MIN_FREE_START_BYTES))
    }

    @Test
    fun `free space of a missing recording folder falls back to its existing parent`() {
        val futureFolder = File(tempDir, "missing/replays")

        assertTrue(RecordingSpace.freeBytes(futureFolder) > 0L)
    }

    @Test
    fun `recording controller refuses to start when free space is critical`() {
        val storage = ReplayStorage(tempDir, maxFiles = 2)
        val recorder = mockk<ReplayRecorder>()
        val controller = ReplayController(
            storage = storage,
            recorder = recorder,
            freeSpaceBytes = { 1L },
        )

        assertFalse(controller.start(nowMillis = 1_700_000_000_000L))
        assertEquals(ReplayState.Idle, controller.state.value)
        assertTrue(storage.list().isEmpty())
    }

    @Test
    fun `recording controller starts when free space is sufficient`() {
        val storage = ReplayStorage(tempDir, maxFiles = 2)
        val recorder = mockk<ReplayRecorder>()
        every { recorder.start(any()) } returns true
        val controller = ReplayController(
            storage = storage,
            recorder = recorder,
            freeSpaceBytes = { RecordingSpace.MIN_FREE_WARN_BYTES },
        )

        assertTrue(controller.start(nowMillis = 1_700_000_000_000L))
        assertTrue(controller.state.value is ReplayState.Recording)
    }

    @Test
    fun `pruning old recordings also removes their highlight sidecars`() {
        val storage = ReplayStorage(tempDir, maxFiles = 1)
        val old = File(tempDir, "replay-old.mp4").apply {
            writeText("old")
            setLastModified(1_000L)
        }
        val new = File(tempDir, "replay-new.mp4").apply {
            writeText("new")
            setLastModified(2_000L)
        }
        val store = HighlightStore()
        store.save(old, listOf(1_000L))
        store.save(new, listOf(2_000L))

        storage.prune()

        assertFalse(old.exists())
        assertFalse(HighlightStore.sidecarFor(old).exists())
        assertTrue(new.exists())
        assertTrue(HighlightStore.sidecarFor(new).exists())
    }
}

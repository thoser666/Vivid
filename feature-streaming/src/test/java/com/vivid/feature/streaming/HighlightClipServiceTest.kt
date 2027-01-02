package com.vivid.feature.streaming

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HighlightClipServiceTest {

    @TempDir
    lateinit var tempDir: File

    private val exporter = mockk<ClipExporter>()
    private val publisher = mockk<ClipPublisher>()
    private val durationReader = mockk<RecordingDurationReader>()
    private val highlights = HighlightStore()
    private val tempClips get() = File(tempDir, "clips")

    private fun service() = HighlightClipService(
        exporter = exporter,
        publisher = publisher,
        durationReader = durationReader,
        highlights = highlights,
        tempDir = tempClips,
    )

    private fun recording(marks: List<Long> = listOf(60_000L)): File =
        File(tempDir, "replay-demo.mp4").apply {
            writeText("fake-mp4")
            if (marks.isNotEmpty()) highlights.save(this, marks)
        }

    private fun acceptsExport() {
        every { exporter.export(any(), any(), any()) } answers {
            thirdArg<File>().writeText("clip")
            true
        }
        every { publisher.publish(any(), any()) } answers { "Movies/Vivid/" + secondArg<String>() }
    }

    @Test
    fun `export writes one clip per merged highlight window`() {
        acceptsExport()
        every { durationReader.durationMs(any()) } returns 120_000L
        val file = recording(listOf(60_000L, 62_000L, 110_000L))

        val result = service().export(file)

        // 60s and 62s share one window, 110s is a second window.
        assertEquals(2, result.exported.size)
        assertEquals(0, result.failed)
        verify(exactly = 2) { exporter.export(file, any(), any()) }
        verify(exactly = 1) { exporter.export(file, 45_000L..77_000L, any()) }
        verify(exactly = 1) { exporter.export(file, 95_000L..120_000L, any()) }
        verify(exactly = 2) { publisher.publish(any(), any()) }
        assertTrue(tempClips.listFiles().orEmpty().isEmpty(), "temporary clips are removed")
    }

    @Test
    fun `export names clips after the recording`() {
        acceptsExport()
        every { durationReader.durationMs(any()) } returns 120_000L
        val file = recording(listOf(60_000L))

        service().export(file)

        verify { publisher.publish(any(), "replay-demo-clip-1.mp4") }
    }

    @Test
    fun `a failed export counts as failed and publishes nothing`() {
        every { exporter.export(any(), any(), any()) } returns false
        every { durationReader.durationMs(any()) } returns 120_000L
        val file = recording()

        val result = service().export(file)

        assertEquals(0, result.exported.size)
        assertEquals(1, result.failed)
        verify(exactly = 0) { publisher.publish(any(), any()) }
    }

    @Test
    fun `a throwing exporter does not escape`() {
        every { exporter.export(any(), any(), any()) } throws IllegalStateException("corrupt file")
        every { durationReader.durationMs(any()) } returns 120_000L
        val file = recording()

        val result = service().export(file)

        assertEquals(0, result.exported.size)
        assertEquals(1, result.failed)
    }

    @Test
    fun `a failed publish counts as failed`() {
        acceptsExport()
        every { publisher.publish(any(), any()) } returns null
        every { durationReader.durationMs(any()) } returns 120_000L
        val file = recording()

        val result = service().export(file)

        assertEquals(0, result.exported.size)
        assertEquals(1, result.failed)
    }

    @Test
    fun `a recording without marks exports nothing`() {
        val file = recording(marks = emptyList())

        val result = service().export(file)

        assertEquals(0, result.total)
        verify(exactly = 0) { exporter.export(any(), any(), any()) }
    }

    @Test
    fun `an unreadable duration fails once per mark`() {
        every { durationReader.durationMs(any()) } returns null
        val file = recording(listOf(1_000L, 2_000L))

        val result = service().export(file)

        assertEquals(0, result.exported.size)
        assertEquals(2, result.failed)
    }

    @Test
    fun `a missing recording fails cleanly`() {
        val result = service().export(File(tempDir, "missing.mp4"))

        assertEquals(1, result.failed)
        verify(exactly = 0) { exporter.export(any(), any(), any()) }
    }
}

package com.vivid.feature.streaming

import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

@OptIn(ExperimentalCoroutinesApi::class)
class ReplayLibraryViewModelTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var storage: ReplayStorage
    private lateinit var library: ReplayLibrary
    private lateinit var streamingEngine: StreamingEngine
    private lateinit var clipService: HighlightClipService
    private lateinit var viewModel: ReplayLibraryViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        storage = ReplayStorage(tempDir, maxFiles = 3)
        library = ReplayLibrary(storage, highlights = HighlightStore())
        streamingEngine = mockk(relaxed = true)
        clipService = mockk(relaxed = true)
        viewModel = ReplayLibraryViewModel(
            library = library,
            thumbnails = mockk(),
            appContext = mockk {
                every { packageName } returns "com.vivid.test"
            },
            streamingEngine = streamingEngine,
            clipService = clipService,
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newFile(name: String, size: Long = 2048): File =
        File(tempDir, name).apply {
            writeText("x".repeat(size.toInt()))
        }

    @Test
    fun `refresh loads items newest first and clears loading`() = runTest {
        newFile("replay-a.mp4").setLastModified(1_000)
        newFile("replay-b.mp4").setLastModified(2_000)

        viewModel.refresh()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.loading)
        assertEquals(2, state.items.size)
        assertEquals("replay-b.mp4", state.items.first().name)
        assertTrue(state.items.first().sizeBytes > 0)
    }

    @Test
    fun `open and close manage the playing item`() = runTest {
        val file = newFile("replay-x.mp4")
        viewModel.refresh()
        advanceUntilIdle()
        val item = viewModel.uiState.value.items.first()

        viewModel.open(item)
        assertEquals(item, viewModel.uiState.value.playing)

        viewModel.close()
        assertNull(viewModel.uiState.value.playing)
        assertNotNull(file)
    }

    @Test
    fun `confirmDelete removes only the candidate file`() = runTest {
        val keep = newFile("replay-keep.mp4")
        newFile("replay-drop.mp4")
        viewModel.refresh()
        advanceUntilIdle()
        val drop = viewModel.uiState.value.items.first { it.name == "replay-drop.mp4" }

        viewModel.requestDelete(drop)
        assertEquals(drop, viewModel.uiState.value.deleteCandidate)

        viewModel.confirmDelete()
        advanceUntilIdle()

        assertFalse(File(tempDir, "replay-drop.mp4").exists())
        assertTrue(keep.exists())
        assertNull(viewModel.uiState.value.deleteCandidate)
        assertEquals(1, viewModel.uiState.value.items.size)
    }

    @Test
    fun `dismissDelete clears the candidate without deleting the file`() = runTest {
        val file = newFile("replay-dismiss.mp4")
        viewModel.refresh()
        advanceUntilIdle()
        val item = viewModel.uiState.value.items.first { it.name == "replay-dismiss.mp4" }

        viewModel.requestDelete(item)
        assertEquals(item, viewModel.uiState.value.deleteCandidate)

        viewModel.dismissDelete()
        assertTrue(file.exists())
        assertNull(viewModel.uiState.value.deleteCandidate)
    }

    @Test
    fun `confirmDelete without candidate is a no-op`() = runTest {
        viewModel.confirmDelete()
        advanceUntilIdle()
        assertEquals(emptyList<ReplayItem>(), viewModel.uiState.value.items)
    }

    @Test
    fun `confirmDeleteAll clears the library`() = runTest {
        newFile("replay-1.mp4")
        newFile("replay-2.mp4")
        newFile("keep.txt")
        viewModel.refresh()
        advanceUntilIdle()

        viewModel.confirmDeleteAll()
        advanceUntilIdle()

        assertEquals(0, viewModel.uiState.value.items.size)
        assertTrue(File(tempDir, "keep.txt").exists())
    }

    @Test
    fun `useAsSource delegates to the engine and records the confirmation`() = runTest {
        val file = newFile("replay-src.mp4")
        viewModel.refresh()
        advanceUntilIdle()
        val item = viewModel.uiState.value.items.first()
        every { streamingEngine.useReplayAsSource(item.file) } returns true

        val ok = viewModel.useAsSource(item)

        assertTrue(ok)
        assertEquals(item, viewModel.uiState.value.usedAsSource)
        verify(exactly = 1) { streamingEngine.useReplayAsSource(item.file) }

        viewModel.dismissUsedAsSource()
        assertNull(viewModel.uiState.value.usedAsSource)
    }

    @Test
    fun `useAsSource failure does not set the confirmation`() = runTest {
        val file = newFile("replay-fail.mp4")
        viewModel.refresh()
        advanceUntilIdle()
        val item = viewModel.uiState.value.items.first()
        every { streamingEngine.useReplayAsSource(item.file) } returns false

        val ok = viewModel.useAsSource(item)

        assertFalse(ok)
        assertNull(viewModel.uiState.value.usedAsSource)
    }

    @Test
    fun `shareIntent returns null for a missing file`() = runTest {
        val item = ReplayItem(file = File(tempDir, "gone.mp4"), name = "gone.mp4", sizeBytes = 1, lastModified = 0)

        assertNull(viewModel.shareIntent(item))
    }

    // Hinweis: Der shareIntent-Happy-Path (FileProvider-Uri + ACTION_SEND-Intent)
    // braucht android.content.Intent/Uri — android.jar-Systemklassen kann MockK
    // im JVM-Unit-Test nicht instrumentieren. Der Pfad ist Robolectric-
    // instrumentiertem Test vorbehalten (siehe PARITY-Log Coverage-Ausbau).

    @Test
    fun `delete rejects files outside the replay directory`() {
        val replayDir = File(tempDir, "replays").apply { mkdirs() }
        val library = ReplayLibrary(ReplayStorage(replayDir))
        val outsideDir = File(tempDir, "outside").apply { mkdirs() }
        val outsideFile = File(outsideDir, "evil.mp4").apply { writeText("x") }

        val result = library.delete(outsideFile)

        assertFalse(result)
        assertTrue(outsideFile.exists())
    }

    @Test
    fun `delete accepts a file inside the replay directory`() {
        val replayDir = File(tempDir, "replays").apply { mkdirs() }
        val library = ReplayLibrary(ReplayStorage(replayDir))
        val file = File(replayDir, "ok.mp4").apply { writeText("x") }

        assertTrue(library.delete(file))
        assertFalse(file.exists())
    }

    @Test
    fun `refresh loads the highlight count from the sidecar`() = runTest {
        val file = newFile("replay-marked.mp4")
        HighlightStore().save(file, listOf(5_000L, 30_000L))

        viewModel.refresh()
        advanceUntilIdle()

        val item = viewModel.uiState.value.items.single()
        assertEquals(2, item.highlightCount)
    }

    @Test
    fun `exportHighlights stores the exported count and clears the result`() = runTest {
        val file = newFile("replay-export.mp4")
        HighlightStore().save(file, listOf(5_000L))
        viewModel.refresh()
        advanceUntilIdle()
        val item = viewModel.uiState.value.items.single()
        every { clipService.export(file) } returns HighlightClipService.Result(listOf("a.mp4", "b.mp4"), 0)

        viewModel.exportHighlights(item)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.exporting)
        assertEquals(HighlightExportResult(exportedCount = 2, failed = false), viewModel.uiState.value.exportResult)

        viewModel.dismissExportResult()
        assertNull(viewModel.uiState.value.exportResult)
    }

    @Test
    fun `exportHighlights reports failures without throwing`() = runTest {
        val file = newFile("replay-broken.mp4")
        viewModel.refresh()
        advanceUntilIdle()
        val item = viewModel.uiState.value.items.single()
        every { clipService.export(file) } throws IllegalStateException("broken")

        viewModel.exportHighlights(item)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.exporting)
        assertEquals(HighlightExportResult(exportedCount = 0, failed = true), viewModel.uiState.value.exportResult)
    }

    @Test
    fun `confirmDelete also removes the highlight sidecar`() = runTest {
        val file = newFile("replay-with-marks.mp4")
        HighlightStore().save(file, listOf(1_000L))
        viewModel.refresh()
        advanceUntilIdle()
        val item = viewModel.uiState.value.items.single()

        viewModel.requestDelete(item)
        viewModel.confirmDelete()
        advanceUntilIdle()

        assertFalse(file.exists())
        assertFalse(HighlightStore.sidecarFor(file).exists())
    }

    @Test
    fun `library items are sorted newest first`() {
        val a = newFile("a.mp4").apply { setLastModified(1_000) }
        val b = newFile("b.mp4").apply { setLastModified(2_000) }

        assertEquals(listOf(b, a), library.items())
    }

    @Test
    fun `deleteAll returns the number of deleted files`() {
        newFile("a.mp4")
        newFile("b.mp4")
        newFile("c.mp4")

        assertEquals(3, library.deleteAll())
        assertEquals(0, library.items().size)
    }
}

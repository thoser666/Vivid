package com.vivid.feature.streaming

import com.vivid.core.data.AppSettings
import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.AudioChainIssue
import com.vivid.core.data.AudioChainRepository
import com.vivid.core.data.AudioChainState
import com.vivid.core.data.MicBypassReason
import com.vivid.core.data.PrivacyZone
import com.vivid.core.data.SceneRepository
import com.vivid.core.data.SceneVideoSource
import com.vivid.core.data.SettingsRepository
import com.vivid.core.data.StreamScene
import com.vivid.core.data.ZoneRepository
import com.vivid.feature.streaming.scene.AutoSceneSwitcher
import com.vivid.feature.streaming.scene.SceneController
import com.vivid.feature.streaming.source.VideoSourceKind
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingViewModelTest {

    @TempDir
    lateinit var tempDir: java.io.File

    private val engine = mockk<StreamingEngine>(relaxed = true) {
        every { streamingState } returns MutableStateFlow(StreamingState.Idle)
        every { sceneComposition } returns MutableStateFlow(null)
    }
    private val launcher = mockk<StreamingServiceLauncher>(relaxed = true)

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun repositoryWith(settings: AppSettings): SettingsRepository = mockk {
        every { appSettingsFlow } returns MutableStateFlow(settings)
    }

    // Achtung: Felder NICHT wie die Mock-Eigenschaften benennen (scenesFlow/...),
    // sonst schattiert der Klassen-Feldzugriff in `every { }` die Mock-Property.
    private val scenesState = MutableStateFlow<List<StreamScene>>(emptyList())
    private val activeSceneState = MutableStateFlow<String?>(null)
    private val sceneRepository = mockk<SceneRepository> {
        every { scenesFlow } returns scenesState
        every { activeSceneIdFlow } returns activeSceneState
        every { libraryInitializedFlow } returns MutableStateFlow(false)
        coEvery { saveScene(any()) } just Runs
        coEvery { deleteScene(any()) } just Runs
        coEvery { setActiveScene(any()) } just Runs
    }
    private val sceneController = mockk<SceneController> {
        coEvery { applyScene(any()) } just Runs
    }
    private val autoSceneSwitcher = mockk<AutoSceneSwitcher> {
        every { enabled } returns MutableStateFlow(false)
        every { intervalSeconds } returns MutableStateFlow(60L)
        every { setEnabled(any()) } just Runs
        every { setIntervalSeconds(any()) } just Runs
    }
    private val zoneRepository = mockk<ZoneRepository> {
        every { zonesFlow } returns MutableStateFlow(emptyList())
        every { privacyEnabledFlow } returns MutableStateFlow(false)
        every { faceBlurEnabledFlow } returns MutableStateFlow(false)
        every { fullFrameBlurEnabledFlow } returns MutableStateFlow(false)
        every { environmentBlurEnabledFlow } returns MutableStateFlow(false)
        coEvery { setZones(any()) } just Runs
        coEvery { setPrivacyEnabled(any()) } just Runs
        coEvery { setFullFrameBlurEnabled(any()) } just Runs
        coEvery { setEnvironmentBlurEnabled(any()) } just Runs
    }
    private val audioChainRepository = mockk<AudioChainRepository>(relaxed = true) {
        every { state } returns MutableStateFlow(AudioChainState())
    }

    private fun viewModel(
        repository: SettingsRepository = repositoryWith(AppSettings()),
        audioChainRepository: AudioChainRepository = this.audioChainRepository,
    ) = StreamingViewModel(engine, repository, launcher, sceneRepository, sceneController, autoSceneSwitcher, zoneRepository, StreamStartCoordinator(repository, engine, launcher, com.vivid.core.data.AndroidEncoderCapabilities()), audioChainRepository)

    private fun prepareEditor() {
        every { engine.sceneComposition } returns MutableStateFlow(null)
        every { engine.scenePreviewSize() } returns (720 to 1280)
        every { engine.currentSceneCameraId } returns "rear"
    }

    @Test
    fun `editor previews without saving and cancel restores composition lens and automatic switching`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        prepareEditor()
        every { autoSceneSwitcher.enabled } returns MutableStateFlow(true)
        val vm = viewModel()
        every { engine.isSceneEmpty() } returns true
        vm.openSceneEditor(StreamScene(SCENE_DRAFT_ID, SCENE_DRAFT_NAME))
        vm.editScene {
            rename(SCENE_CHANGED_NAME)
            duplicateSelected()
        }
        assertEquals(2, vm.sceneEditor.value!!.composition.layers.size)
        assertEquals(720, vm.sceneEditor.value!!.composition.canvasWidth)
        coVerify(exactly = 0) { sceneRepository.saveScene(any()) }
        vm.cancelSceneEditor()
        assertNull(vm.sceneEditor.value)
        verify {
            engine.setSceneComposition(null, animate = false)
            engine.selectLens("rear")
        }
        io.mockk.verifyOrder {
            engine.setSceneEmpty(false)
            engine.setSceneEmpty(true)
        }
        verify {
            autoSceneSwitcher.setEnabled(false)
            autoSceneSwitcher.setEnabled(true)
        }
    }

    @Test
    fun `editor reuses live source identities and canvas rather than migrating the saved legacy scene again`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        prepareEditor()
        val graph = com.vivid.core.data.SceneComposition(
            canvasWidth = 1920,
            canvasHeight = 1080,
            sources = listOf(com.vivid.core.data.SceneSource("consented-screen", com.vivid.core.data.SceneSourceType.SCREEN_CAPTURE)),
            layers = listOf(com.vivid.core.data.SceneLayer("screen-layer", "consented-screen")),
        )
        every { engine.sceneComposition } returns MutableStateFlow(graph)
        val vm = viewModel()
        vm.openSceneEditor(StreamScene(SCENE_DRAFT_ID, SCENE_DRAFT_NAME))
        assertEquals(graph, vm.sceneEditor.value!!.composition)
        vm.cancelSceneEditor()
        verify { engine.setSceneComposition(graph, animate = false) }
    }

    @Test
    fun `editor saves complete draft once and ignores further mutations while saving`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        prepareEditor()
        val vm = viewModel()
        vm.openSceneEditor(StreamScene(SCENE_DRAFT_ID, SCENE_DRAFT_NAME, streamKey = "keep"))
        vm.editScene {
            rename(SCENE_CHANGED_NAME)
            duplicateSelected()
        }
        val draft = vm.sceneEditor.value!!.scene
        vm.saveSceneEditor()
        vm.editScene { rename("Ignored") }
        vm.cancelSceneEditor()
        assertTrue(vm.sceneEditor.value!!.saving)
        advanceUntilIdle()
        coVerify(exactly = 1) { sceneRepository.saveScene(draft) }
        coVerify { sceneRepository.setActiveScene(SCENE_DRAFT_ID) }
        assertNull(vm.sceneEditor.value)
        assertEquals("keep", draft.streamKey)
    }

    @Test
    fun `failed editor save retains editable draft for retry`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        prepareEditor()
        coEvery { sceneRepository.saveScene(any()) } throws java.io.IOException("Disk unavailable")
        val vm = viewModel()
        vm.openSceneEditor(StreamScene(SCENE_DRAFT_ID, SCENE_DRAFT_NAME))
        vm.editScene { rename(SCENE_CHANGED_NAME) }
        vm.saveSceneEditor()
        advanceUntilIdle()
        assertTrue(vm.sceneEditor.value!!.saveFailed)
        assertEquals(SCENE_CHANGED_NAME, vm.sceneEditor.value!!.scene.name)
        vm.editScene { rename("Retry") }
        assertEquals("Retry", vm.sceneEditor.value!!.scene.name)
        vm.cancelSceneEditor()
        assertNull(vm.sceneEditor.value)
    }

    @Test
    fun `startStream uses saved url with appended stream key`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(streamUrl = "rtmp://live.example/app", streamKey = "key-1"),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify { launcher.startStreaming(listOf("rtmp://live.example/app/key-1")) }
        assertTrue(viewModel.configIssues.value.none { it.severity == ConfigIssueSeverity.ERROR })
    }

    @Test
    fun `startStream upgrades rtmp to rtmps when tls is enabled`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(
                streamUrl = "rtmp://live.twitch.tv/app",
                streamKey = "key-1",
                streamUseTls = true,
            ),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify { launcher.startStreaming(listOf("rtmps://live.twitch.tv/app/key-1")) }
        assertTrue(viewModel.configIssues.value.none { it.severity == ConfigIssueSeverity.ERROR })
    }

    @Test
    fun `startStream secures youtube ingest url when tls is enabled`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(
                streamUrl = "rtmp://a.rtmp.youtube.com/live2",
                streamKey = "key-1",
                streamUseTls = true,
            ),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify { launcher.startStreaming(listOf("rtmps://a.rtmp.youtube.com/live2/key-1")) }
        assertTrue(viewModel.configIssues.value.none { it.severity == ConfigIssueSeverity.ERROR })
    }

    @Test
    fun `startStream uses url as-is when key is already the trailing segment`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(streamUrl = "rtmp://live.example/app/key-1", streamKey = "key-1"),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify { launcher.startStreaming(listOf("rtmp://live.example/app/key-1")) }
    }

    @Test
    fun `startStream appends key even when it appears earlier in the url`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        // Regression: "live" erscheint in der URL, ist aber nicht das Key-Segment
        val repository = repositoryWith(
            AppSettings(streamUrl = "rtmp://live.example/app", streamKey = "live-key"),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify { launcher.startStreaming(listOf("rtmp://live.example/app/live-key")) }
    }

    @Test
    fun `startStream without stream key starts with plain url`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(streamUrl = "rtmp://live.example/app", streamKey = ""),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify { launcher.startStreaming(listOf("rtmp://live.example/app")) }
    }

    @Test
    fun `startStream with blank url sets error message and does not start`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(AppSettings())
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify(exactly = 0) { launcher.startStreaming(any()) }
        assertTrue(
            viewModel.configIssues.value.any {
                it.severity == ConfigIssueSeverity.ERROR && it.messageRes == R.string.stream_error_no_url
            },
        )
    }

    @Test
    fun `startStream with unsupported scheme shows error and does not start`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(streamUrl = "http://live.example/app", streamKey = "key-1"),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify(exactly = 0) { launcher.startStreaming(any()) }
        assertTrue(
            viewModel.configIssues.value.any {
                it.severity == ConfigIssueSeverity.ERROR &&
                    it.messageRes == R.string.stream_error_bad_scheme &&
                    it.formatArgs == listOf("http")
            },
        )
    }

    @Test
    fun `startStream with missing host shows error and does not start`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(streamUrl = "rtmp:///app", streamKey = "key-1"),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify(exactly = 0) { launcher.startStreaming(any()) }
        assertTrue(
            viewModel.configIssues.value.any {
                it.severity == ConfigIssueSeverity.ERROR && it.messageRes == R.string.stream_error_no_host
            },
        )
    }

    @Test
    fun `configIssues exposes warning for missing key but stream still starts`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(streamUrl = "rtmp://live.twitch.tv/app", streamKey = ""),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify { launcher.startStreaming(listOf("rtmp://live.twitch.tv/app")) }
        assertTrue(viewModel.configIssues.value.any { it.severity == ConfigIssueSeverity.WARNING })
        assertTrue(viewModel.configIssues.value.none { it.severity == ConfigIssueSeverity.ERROR })
    }

    @Test
    fun `configIssues is populated on init`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(AppSettings())
        val viewModel = viewModel(repository)

        advanceUntilIdle()

        assertTrue(viewModel.configIssues.value.any { it.severity == ConfigIssueSeverity.ERROR })
    }

    @Test
    fun `runConfigCheck revalidates after settings change`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val settingsFlow = MutableStateFlow(AppSettings())
        val repository = mockk<SettingsRepository> {
            every { appSettingsFlow } returns settingsFlow
        }
        val viewModel = viewModel(repository)
        advanceUntilIdle()
        assertTrue(viewModel.configIssues.value.any { it.severity == ConfigIssueSeverity.ERROR })

        settingsFlow.value = AppSettings(streamUrl = "rtmp://live.twitch.tv/app", streamKey = "key-1")
        viewModel.runConfigCheck()
        advanceUntilIdle()

        assertTrue(viewModel.configIssues.value.isEmpty())
    }

    @Test
    fun `stopStream delegates to the engine`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(AppSettings())
        val viewModel = viewModel(repository)

        viewModel.stopStream()

        verify { launcher.stopStreaming() }
    }

    // --- Multi-Streaming (primär + optional sekundär) ---

    @Test
    fun `startStream starts primary and secondary targets`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(
                streamUrl = "rtmp://live.example/app",
                streamKey = "key-1",
                secondaryStreamUrl = "rtmp://second.example/app",
                secondaryStreamKey = "key-2",
                secondaryStreamUseTls = true,
            ),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify {
            launcher.startStreaming(
                listOf(
                    "rtmp://live.example/app/key-1",
                    "rtmps://second.example/app/key-2",
                ),
            )
        }
        assertTrue(viewModel.configIssues.value.none { it.severity == ConfigIssueSeverity.ERROR })
    }

    @Test
    fun `startStream with blank secondary url starts only the primary`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(
                streamUrl = "rtmp://live.example/app",
                streamKey = "key-1",
                secondaryStreamUrl = "  ",
            ),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify { launcher.startStreaming(listOf("rtmp://live.example/app/key-1")) }
    }

    @Test
    fun `startStream with invalid secondary url blocks the start`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(
                streamUrl = "rtmp://live.example/app",
                streamKey = "key-1",
                secondaryStreamUrl = "http://second.example/app",
                secondaryStreamKey = "key-2",
            ),
        )
        val viewModel = viewModel(repository)

        viewModel.startStream()
        advanceUntilIdle()

        coVerify(exactly = 0) { launcher.startStreaming(any()) }
        assertTrue(
            viewModel.configIssues.value.any {
                it.severity == ConfigIssueSeverity.ERROR && it.prefixRes == R.string.stream_secondary_label
            },
        )
    }

    @Test
    fun `configIssues reports a warning for a secondary url without key`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(
                streamUrl = "rtmp://live.example/app",
                streamKey = "key-1",
                secondaryStreamUrl = "rtmp://second.example/app",
            ),
        )
        val viewModel = viewModel(repository)

        advanceUntilIdle()

        assertTrue(
            viewModel.configIssues.value.any {
                it.severity == ConfigIssueSeverity.WARNING && it.prefixRes == R.string.stream_secondary_label
            },
        )
    }

    @Test
    fun `buildStreamUrl returns null for blank url`() {
        assertNull(buildStreamUrl("  ", "key-1"))
        assertNull(buildStreamUrl("", ""))
    }

    @Test
    fun `buildStreamUrl keeps url when key is blank`() {
        assertEquals("rtmp://live.example/app", buildStreamUrl("rtmp://live.example/app", ""))
    }

    @Test
    fun `buildStreamUrl appends key without double slash`() {
        assertEquals("rtmp://live.example/app/key-1", buildStreamUrl("rtmp://live.example/app/", "key-1"))
    }

    @Test
    fun `buildStreamUrl does not duplicate an already embedded trailing key`() {
        assertEquals(
            "rtmp://live.example/app/key-1",
            buildStreamUrl("rtmp://live.example/app/key-1", "key-1"),
        )
    }

    @Test
    fun `buildStreamUrl leaves plain rtmp url unchanged when tls is off`() {
        assertEquals(
            "rtmp://live.example/app/key-1",
            buildStreamUrl("rtmp://live.example/app", "key-1", useTls = false),
        )
    }

    @Test
    fun `buildStreamUrl upgrades rtmp scheme to rtmps when tls is on`() {
        assertEquals(
            "rtmps://live.example/app/key-1",
            buildStreamUrl("rtmp://live.example/app", "key-1", useTls = true),
        )
    }

    @Test
    fun `buildStreamUrl does not duplicate rtmps scheme when tls is on`() {
        assertEquals(
            "rtmps://live.example/app/key-1",
            buildStreamUrl("rtmps://live.example/app", "key-1", useTls = true),
        )
    }

    @Test
    fun `buildStreamUrl leaves non-rtmp schemes untouched when tls is on`() {
        assertEquals(
            "srt://live.example:9000?streamid=key-1",
            buildStreamUrl("srt://live.example:9000?streamid=key-1", "key-1", useTls = true),
        )
    }

    @Test
    fun `buildStreamUrl rewrites standard rtmp port 1935 to 443 when tls is on`() {
        assertEquals(
            "rtmps://live.example.com:443/app/key-1",
            buildStreamUrl("rtmp://live.example.com:1935/app", "key-1", useTls = true),
        )
    }

    @Test
    fun `buildStreamUrl rewrites standard rtmp port 1935 without a path`() {
        assertEquals(
            "rtmps://live.example.com:443/key-1",
            buildStreamUrl("rtmp://live.example.com:1935", "key-1", useTls = true),
        )
    }

    @Test
    fun `buildStreamUrl keeps custom tls port when tls is on`() {
        assertEquals(
            "rtmps://live.example.com:8443/app/key-1",
            buildStreamUrl("rtmp://live.example.com:8443/app", "key-1", useTls = true),
        )
    }

    @Test
    fun `buildStreamUrl keeps standard port when tls is off`() {
        assertEquals(
            "rtmp://live.example.com:1935/app/key-1",
            buildStreamUrl("rtmp://live.example.com:1935/app", "key-1", useTls = false),
        )
    }

    @Test
    fun `buildStreamUrl does not rewrite already secure rtmps urls`() {
        assertEquals(
            "rtmps://live.example.com:1935/app/key-1",
            buildStreamUrl("rtmps://live.example.com:1935/app", "key-1", useTls = true),
        )
    }

    // --- Szenen (Basic Scenes) ---

    @Test
    fun `saveScene captures the current configuration as a scene`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repositoryWith(
            AppSettings(
                streamUrl = "rtmp://live.example/app",
                streamKey = "key-9",
                streamUseTls = true,
                widgetEnabled = true,
                widgetShowTime = false,
                widgetShowSpeed = false,
                widgetTemplate = "{time}",
            ),
        )
        every { engine.activeSourceKind } returns MutableStateFlow(VideoSourceKind.SCREEN_CAPTURE)
        val viewModel = viewModel(repository)

        viewModel.saveScene("Kamera B")
        advanceUntilIdle()

        coVerify(exactly = 1) {
            sceneRepository.saveScene(
                match {
                    it.name == "Kamera B" &&
                        it.videoSource == SceneVideoSource.SCREEN_CAPTURE &&
                        it.streamUrl == "rtmp://live.example/app" &&
                        it.streamKey == "key-9" &&
                        it.streamUseTls &&
                        it.widgetEnabled &&
                        !it.widgetShowTime &&
                        !it.widgetShowSpeed &&
                        it.widgetTemplate == "{time}"
                },
            )
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = [false, true])
    fun `new scene starts without widgets before or after library initialization`(initialized: Boolean) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        every { sceneRepository.libraryInitializedFlow } returns MutableStateFlow(initialized)
        every { engine.activeSourceKind } returns MutableStateFlow(VideoSourceKind.CAMERA)
        every { engine.activeReplayFile } returns null
        val active = StreamScene(
            "active",
            "Active",
            widgets = listOf(
                com.vivid.core.data.SceneWidget("score", x = 30f, y = 40f),
                com.vivid.core.data.SceneWidget("hidden", enabled = false),
            ),
        )
        scenesState.value = listOf(active)
        activeSceneState.value = active.id
        val viewModel = viewModel(repositoryWith(AppSettings(widgetEnabled = true, widgetTemplate = "1:0")))

        viewModel.saveScene("  New scene  ")
        advanceUntilIdle()

        coVerify(exactly = 1) {
            sceneRepository.saveScene(
                match {
                    it.id != active.id && it.name == "New scene" && it.widgets == emptyList<com.vivid.core.data.SceneWidget>()
                },
            )
        }
        assertEquals(listOf(active), scenesState.value)
        assertEquals(active.id, activeSceneState.value)
    }

    @Test
    fun `saveScene with a blank name is a no-op`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel()

        viewModel.saveScene("   ")
        advanceUntilIdle()

        coVerify(exactly = 0) { sceneRepository.saveScene(any()) }
    }

    @Test
    fun `applyScene delegates to the scene controller`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel()
        val scene = StreamScene(id = "1", name = "Szene 1")

        viewModel.applyScene(scene)
        advanceUntilIdle()

        coVerify(exactly = 1) { sceneController.applyScene(scene) }
    }

    @Test
    fun `deleteScene delegates to the scene repository`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel()

        viewModel.deleteScene("1")
        advanceUntilIdle()

        coVerify(exactly = 1) { sceneRepository.deleteScene("1") }
    }

    @Test
    fun `scenes and activeSceneId expose the repository flows`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel()

        scenesState.value = listOf(StreamScene(id = "1", name = "Szene 1"))
        advanceUntilIdle()

        assertEquals(listOf("1"), viewModel.scenes.first().map { it.id })
    }

    @Test
    fun `setAutoSwitchEnabled delegates to the auto scene switcher`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel()

        viewModel.setAutoSwitchEnabled(true)
        viewModel.setAutoSwitchIntervalSeconds(30)

        verify(exactly = 1) { autoSceneSwitcher.setEnabled(true) }
        verify(exactly = 1) { autoSceneSwitcher.setIntervalSeconds(30) }
    }

    @Test
    fun `saveScene with an active replay source records the replay path`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val replayFile = java.io.File(tempDir, "replay-1.mp4").apply { writeText("x") }
        every { engine.activeSourceKind } returns MutableStateFlow(VideoSourceKind.REPLAY)
        every { engine.activeReplayFile } returns replayFile
        val viewModel = viewModel()

        viewModel.saveScene("Replay-Szene")
        advanceUntilIdle()

        coVerify {
            sceneRepository.saveScene(
                match { scene ->
                    scene.videoSource == SceneVideoSource.REPLAY &&
                        scene.replayPath == replayFile.absolutePath
                },
            )
        }
    }

    @Test
    fun `saveScene with an active video player source falls back to camera`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        every { engine.activeSourceKind } returns MutableStateFlow(VideoSourceKind.VIDEO_PLAYER)
        every { engine.activeReplayFile } returns null
        val viewModel = viewModel()

        viewModel.saveScene("Player-Szene")
        advanceUntilIdle()

        coVerify {
            sceneRepository.saveScene(
                match { scene -> scene.videoSource == SceneVideoSource.CAMERA && scene.replayPath == null },
            )
        }
    }

    // --- Datenschutz-Anonymisierung (P1, Skizze §5) ---

    @Test
    fun `setPrivacyEnabled persists the toggle and forwards it to the engine`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel()

        viewModel.setPrivacyEnabled(true)
        advanceUntilIdle()

        coVerify(exactly = 1) { zoneRepository.setPrivacyEnabled(true) }
        verify(exactly = 1) { engine.setPrivacyEnabled(true) }
    }

    @Test
    fun `init applies persisted zones and toggle to the engine`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val zones = listOf(PrivacyZone(0.25f, 0.25f, 0.1f, 0.1f))
        val zoneRepositoryWithZones = mockk<ZoneRepository> {
            every { zonesFlow } returns MutableStateFlow(zones)
            every { privacyEnabledFlow } returns MutableStateFlow(true)
            every { faceBlurEnabledFlow } returns MutableStateFlow(false)
            every { fullFrameBlurEnabledFlow } returns MutableStateFlow(false)
            every { environmentBlurEnabledFlow } returns MutableStateFlow(false)
            coEvery { setZones(any()) } just Runs
            coEvery { setPrivacyEnabled(any()) } just Runs
        }
        every { engine.setPrivacyEnabled(any()) } returns true

        StreamingViewModel(
            engine,
            repositoryWith(AppSettings()),
            launcher,
            sceneRepository,
            sceneController,
            autoSceneSwitcher,
            zoneRepositoryWithZones,
            StreamStartCoordinator(repositoryWith(AppSettings()), engine, launcher, com.vivid.core.data.AndroidEncoderCapabilities()),
            audioChainRepository,
        )
        advanceUntilIdle()

        verify(exactly = 1) { engine.setPrivacyZones(zones) }
        verify(exactly = 1) { engine.setPrivacyEnabled(true) }
    }

    @Test
    fun `savePrivacyZones persists and forwards the new list`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel()
        val zones = listOf(PrivacyZone(0.5f, 0.5f, 0.2f, 0.15f))

        viewModel.savePrivacyZones(zones)
        advanceUntilIdle()

        coVerify(exactly = 1) { zoneRepository.setZones(zones) }
        verify(exactly = 1) { engine.setPrivacyZones(zones) }
    }

    // --- Datenschutz-Anonymisierung P2b: Ganzbild-Verpixelung ----------------

    @Test
    fun `setFullFrameBlurEnabled persists the toggle and forwards it to the engine`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel()

        viewModel.setFullFrameBlurEnabled(true)
        advanceUntilIdle()

        coVerify(exactly = 1) { zoneRepository.setFullFrameBlurEnabled(true) }
        verify(exactly = 1) { engine.setFullFramePrivacy(true) }
    }

    @Test
    fun `init restores a persisted full frame toggle`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val zoneRepositoryWithFullFrame = mockk<ZoneRepository> {
            every { zonesFlow } returns MutableStateFlow(emptyList())
            every { privacyEnabledFlow } returns MutableStateFlow(false)
            every { faceBlurEnabledFlow } returns MutableStateFlow(false)
            every { fullFrameBlurEnabledFlow } returns MutableStateFlow(true)
            every { environmentBlurEnabledFlow } returns MutableStateFlow(false)
            coEvery { setZones(any()) } just Runs
            coEvery { setPrivacyEnabled(any()) } just Runs
        }

        StreamingViewModel(
            engine,
            repositoryWith(AppSettings()),
            launcher,
            sceneRepository,
            sceneController,
            autoSceneSwitcher,
            zoneRepositoryWithFullFrame,
            StreamStartCoordinator(repositoryWith(AppSettings()), engine, launcher, com.vivid.core.data.AndroidEncoderCapabilities()),
            audioChainRepository,
        )
        advanceUntilIdle()

        // Der Toggle ist reiner Render-Zustand: er wird sofort übernommen,
        // auch wenn der Master-Toggle noch aus ist.
        verify(exactly = 1) { engine.setFullFramePrivacy(true) }
    }

    // --- Datenschutz-Anonymisierung P4.1: Umgebungs-Verpixelung --------------

    @Test
    fun `setEnvironmentBlurEnabled persists the toggle and forwards it to the engine`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel()

        viewModel.setEnvironmentBlurEnabled(true)
        advanceUntilIdle()

        coVerify(exactly = 1) { zoneRepository.setEnvironmentBlurEnabled(true) }
        verify(exactly = 1) { engine.setEnvironmentBlur(true) }
    }

    @Test
    fun `init restores a persisted environment toggle`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val zoneRepositoryWithEnvironment = mockk<ZoneRepository> {
            every { zonesFlow } returns MutableStateFlow(emptyList())
            every { privacyEnabledFlow } returns MutableStateFlow(false)
            every { faceBlurEnabledFlow } returns MutableStateFlow(false)
            every { fullFrameBlurEnabledFlow } returns MutableStateFlow(false)
            every { environmentBlurEnabledFlow } returns MutableStateFlow(true)
            coEvery { setZones(any()) } just Runs
            coEvery { setPrivacyEnabled(any()) } just Runs
        }

        StreamingViewModel(
            engine,
            repositoryWith(AppSettings()),
            launcher,
            sceneRepository,
            sceneController,
            autoSceneSwitcher,
            zoneRepositoryWithEnvironment,
            StreamStartCoordinator(repositoryWith(AppSettings()), engine, launcher, com.vivid.core.data.AndroidEncoderCapabilities()),
            audioChainRepository,
        )
        advanceUntilIdle()

        // Die Engine erzeugt die Maske beim Einschalten selbst; der Aufruf
        // darf nicht am noch ausgeschalteten Master-Toggle scheitern.
        verify(exactly = 1) { engine.setEnvironmentBlur(true) }
    }

    @Test
    fun `init applies the persisted audio chain to the engine`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val document = AudioChainDocument(
            chainEnabled = true,
            muted = true,
            presetId = com.vivid.core.data.AudioChainPresetId.QUIET_ROOM.key,
        )
        val audioRepository = mockk<AudioChainRepository>(relaxed = true) {
            every { state } returns MutableStateFlow(AudioChainState(document))
        }
        viewModel(audioChainRepository = audioRepository)
        advanceUntilIdle()

        verify(exactly = 1) { engine.configureAudioChain(document, null) }
    }

    @Test
    fun `future audio schema disables the chain with a visible diagnostic reason`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val state = AudioChainState(
            document = AudioChainDocument(),
            writable = false,
            issue = AudioChainIssue.FUTURE_SCHEMA,
        )
        val audioRepository = mockk<AudioChainRepository>(relaxed = true) {
            every { this@mockk.state } returns MutableStateFlow(state)
        }
        viewModel(audioChainRepository = audioRepository)
        advanceUntilIdle()

        verify(exactly = 1) {
            engine.configureAudioChain(state.document, MicBypassReason.UNSUPPORTED_SCHEMA)
        }
    }

    @Test
    fun `mic mute and preset selection persist through the audio repository`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel()
        viewModel.setMicMuted(true)
        viewModel.selectAudioPreset(com.vivid.core.data.AudioChainPresetId.LOUD_CROWD.key)
        advanceUntilIdle()

        coVerify(exactly = 1) { audioChainRepository.setMuted(true) }
        coVerify(exactly = 1) {
            audioChainRepository.selectPreset(com.vivid.core.data.AudioChainPresetId.LOUD_CROWD.key)
        }
    }
}

private const val SCENE_DRAFT_ID = "draft"
private const val SCENE_DRAFT_NAME = "Draft"
private const val SCENE_CHANGED_NAME = "Changed"

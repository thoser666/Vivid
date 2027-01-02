package com.vivid.feature.settings.ui

import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.AudioChainPresetId
import com.vivid.core.data.AudioChainRepository
import com.vivid.core.data.AudioChainState
import com.vivid.core.data.MicAudioState
import com.vivid.core.data.UserAudioPreset
import com.vivid.feature.streaming.StreamingEngine
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AudioChainSettingsViewModelTest {
    private val doc = AudioChainDocument(
        chainEnabled = true,
        presetId = AudioChainPresetId.QUIET_ROOM.key,
        parameters = AudioChainDocument().parameters,
    )
    private val chainState = MutableStateFlow(AudioChainState(doc))
    private val repository = mockk<AudioChainRepository>(relaxed = true) {
        every { this@mockk.state } returns chainState
        coEvery { setChainEnabled(any()) } returns true
        coEvery { setMuted(any()) } returns true
        coEvery { selectPreset(any()) } returns true
        coEvery { update(any()) } returns true
        coEvery { saveUserPreset(any()) } returns true
        coEvery { deleteUserPreset(any()) } returns true
    }
    private val micState = MutableStateFlow(MicAudioState())
    private val engine = mockk<StreamingEngine>(relaxed = true) {
        every { micAudioState } returns micState
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = AudioChainSettingsViewModel(repository, engine)

    @Test
    fun `toggles presets and deletes are forwarded to the repository`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val vm = viewModel()
        vm.setChainEnabled(false)
        vm.setMuted(true)
        vm.selectPreset(AudioChainPresetId.LOUD_CROWD.key)
        vm.deleteUserPreset("u1")
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.setChainEnabled(false) }
        coVerify(exactly = 1) { repository.setMuted(true) }
        coVerify(exactly = 1) { repository.selectPreset(AudioChainPresetId.LOUD_CROWD.key) }
        coVerify(exactly = 1) { repository.deleteUserPreset("u1") }
    }

    @Test
    fun `parameter changes select custom and keep the chain enabled`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val vm = viewModel()
        val slot = slot<(AudioChainDocument) -> AudioChainDocument>()
        coEvery { repository.update(capture(slot)) } returns true
        vm.updateParameters { it.copy(gate = it.gate.copy(thresholdDb = -41f)) }
        advanceUntilIdle()

        val next = slot.captured(doc.copy(chainEnabled = false, presetId = AudioChainPresetId.OFF.key))
        assertEquals(AudioChainPresetId.CUSTOM.key, next.presetId)
        assertTrue(next.chainEnabled)
        assertEquals(-41f, next.parameters.gate.thresholdDb)
    }

    @Test
    fun `saving a user preset takes current parameters and ignores blank names`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val vm = viewModel()
        val saved = slot<UserAudioPreset>()
        coEvery { repository.saveUserPreset(capture(saved)) } returns true
        vm.saveUserPreset("   ")
        vm.saveUserPreset("  Studio  ")
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.saveUserPreset(any()) }
        assertEquals("Studio", saved.captured.name)
        assertEquals(doc.parameters, saved.captured.parameters)
        assertTrue(saved.captured.id.isNotBlank())
        verify { engine.micAudioState }
    }

    @Test
    fun `sync offset update changes only the offset`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val vm = viewModel()
        val slot = slot<(AudioChainDocument) -> AudioChainDocument>()
        coEvery { repository.update(capture(slot)) } returns true
        vm.setSyncOffset(180)
        advanceUntilIdle()

        val next = slot.captured(
            doc.copy(chainEnabled = false, presetId = AudioChainPresetId.OFF.key, syncOffsetMs = 0),
        )
        assertEquals(180, next.syncOffsetMs)
        assertEquals(AudioChainPresetId.OFF.key, next.presetId)
        assertFalse(next.chainEnabled)
    }
}

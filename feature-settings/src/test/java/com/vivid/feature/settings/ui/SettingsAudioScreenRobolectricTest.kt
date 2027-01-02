package com.vivid.feature.settings.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.AudioChainIssue
import com.vivid.core.data.AudioChainPresetId
import com.vivid.core.data.AudioChainState
import com.vivid.core.data.MicAudioState
import com.vivid.core.data.MicBypassReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsAudioScreenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun render(
        state: AudioChainState,
        micState: MicAudioState = MicAudioState(bypassReason = MicBypassReason.CHAIN_DISABLED),
        onChainEnabledChange: (Boolean) -> Unit = {},
        onMutedChange: (Boolean) -> Unit = {},
        onSyncOffsetChange: (Int) -> Unit = {},
        onSelectPreset: (String) -> Unit = {},
        onSavePreset: (String) -> Unit = {},
        onDeletePreset: (String) -> Unit = {},
        onUpdateParameters: ((com.vivid.core.data.AudioChainParameters) -> com.vivid.core.data.AudioChainParameters) -> Unit = {},
        audioBusState: com.vivid.core.data.AudioBusMixState = com.vivid.core.data.AudioBusMixState(),
        onSelectBusPreset: (String) -> Unit = {},
        onUpdateBusStrip: (com.vivid.core.data.AudioBus, (com.vivid.core.data.AudioBusStrip) -> com.vivid.core.data.AudioBusStrip) -> Unit = { _, _ -> },
        onSaveBusPreset: (String) -> Unit = {},
        onDeleteBusPreset: (String) -> Unit = {},
    ) {
        composeRule.setContent {
            SettingsAudioScreen(
                state = state,
                micAudioState = micState,
                onBack = {},
                onChainEnabledChange = onChainEnabledChange,
                onMutedChange = onMutedChange,
                onSyncOffsetChange = onSyncOffsetChange,
                onSelectPreset = onSelectPreset,
                onSavePreset = onSavePreset,
                onDeletePreset = onDeletePreset,
                onUpdateParameters = onUpdateParameters,
                audioBusState = audioBusState,
                onSelectBusPreset = onSelectBusPreset,
                onUpdateBusStrip = onUpdateBusStrip,
                onSaveBusPreset = onSaveBusPreset,
                onDeleteBusPreset = onDeleteBusPreset,
            )
        }
    }

    @Test
    fun `chain toggle and presets forward changes and parameters start disabled while chain is off`() {
        var chainEnabled: Boolean? = null
        var selectedPreset: String? = null
        render(
            AudioChainState(AudioChainDocument()),
            onChainEnabledChange = { chainEnabled = it },
            onSelectPreset = { selectedPreset = it },
        )
        composeRule.onNodeWithTag("audio_chain_toggle").performClick()
        assertEquals(true, chainEnabled)
        composeRule.onNodeWithTag("audio_settings_preset_QUIET_ROOM").performScrollTo().performClick()
        assertEquals(AudioChainPresetId.QUIET_ROOM.key, selectedPreset)
        composeRule.onNodeWithTag("audio_gate_enabled").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("audio_gate_threshold").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `enabled chain exposes parameter controls and diagnostics`() {
        render(
            AudioChainState(AudioChainDocument(chainEnabled = true, presetId = AudioChainPresetId.QUIET_ROOM.key)),
            MicAudioState(levelDbfs = -12f, peakHoldDbfs = -3f, gateOpen = true, bypassReason = null),
        )
        composeRule.onNodeWithTag("audio_gate_enabled").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("audio_gate_threshold").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("audio_diag_gate").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Gate: open").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_diag_level").performScrollTo()
        composeRule.onNodeWithText("Level: -12.0 dBFS (peak hold -3.0 dBFS)").assertIsDisplayed()
    }

    @Test
    fun `sync offset slider is enabled without the chain and reports its value in diagnostics`() {
        var offset: Int? = null
        render(
            AudioChainState(AudioChainDocument(syncOffsetMs = 120)),
            onSyncOffsetChange = { offset = it },
        )
        composeRule.onNodeWithTag("audio_sync_offset").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithText("Audio delay").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("audio_sync_offset").performSemanticsAction(SemanticsActions.SetProgress) { it(150f) }
        assertEquals(150, offset)
        composeRule.onNodeWithTag("audio_diag_sync_offset").performScrollTo()
        composeRule.onNodeWithText("Sync offset: 120 ms").assertIsDisplayed()
    }

    @Test
    fun `bus section selects presets edits strips and shows bus diagnostics`() {
        var selectedBusPreset: String? = null
        var updatedBus: com.vivid.core.data.AudioBus? = null
        var updatedStrip: com.vivid.core.data.AudioBusStrip? = null
        render(
            AudioChainState(
                AudioChainDocument(
                    busPresetId = com.vivid.core.data.AudioBusPresetId.BALANCED.key,
                    userBusPresets = listOf(
                        com.vivid.core.data.AudioBusUserPreset(
                            id = "b1",
                            name = "Event",
                            mix = com.vivid.core.data.AudioBusMix(),
                        ),
                    ),
                ),
            ),
            audioBusState = com.vivid.core.data.AudioBusMixState(
                microphone = com.vivid.core.data.AudioBusMeter(levelDbfs = -9f, limiterActive = true),
            ),
            onSelectBusPreset = { selectedBusPreset = it },
            onUpdateBusStrip = { bus, transform ->
                updatedBus = bus
                updatedStrip = transform(com.vivid.core.data.AudioBusStrip())
            },
        )
        composeRule.onNodeWithTag("audio_bus_preset_MIC_PRIORITY").performScrollTo().performClick()
        assertEquals(com.vivid.core.data.AudioBusPresetId.MIC_PRIORITY.key, selectedBusPreset)
        composeRule.onNodeWithTag("audio_bus_user_preset_b1").performScrollTo().assertExists()
        composeRule.onNodeWithTag("audio_bus_mute_MICROPHONE").performScrollTo().performClick()
        assertEquals(com.vivid.core.data.AudioBus.MICROPHONE, updatedBus)
        assertEquals(true, updatedStrip?.muted)
        composeRule.onNodeWithTag("audio_diag_bus_MICROPHONE").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Microphone: -9.0 dBFS (limiter active)").assertIsDisplayed()
    }

    @Test
    fun `future schema shows diagnostic and disables every control`() {
        var called = false
        render(
            AudioChainState(
                document = AudioChainDocument(),
                writable = false,
                issue = AudioChainIssue.FUTURE_SCHEMA,
            ),
            onChainEnabledChange = { called = true },
            onMutedChange = { called = true },
            onSelectPreset = { called = true },
        )
        composeRule.onNodeWithTag("audio_chain_issue").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_chain_toggle").assertIsNotEnabled()
        composeRule.onNodeWithTag("audio_mute_toggle").assertIsNotEnabled()
        composeRule.onNodeWithTag("audio_sync_offset").assertIsNotEnabled()
        composeRule.onNodeWithTag("audio_settings_preset_QUIET_ROOM").assertIsNotEnabled()
        assertTrue(!called)
    }
}

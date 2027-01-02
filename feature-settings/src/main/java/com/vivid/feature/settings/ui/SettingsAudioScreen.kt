package com.vivid.feature.settings.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vivid.core.data.AudioBus
import com.vivid.core.data.AudioBusMixState
import com.vivid.core.data.AudioBusPresetId
import com.vivid.core.data.AudioBusStrip
import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.AudioChainIssue
import com.vivid.core.data.AudioChainParameters
import com.vivid.core.data.AudioChainPresetId
import com.vivid.core.data.AudioChainState
import com.vivid.core.data.MicAudioState
import com.vivid.core.data.MicBypassReason
import com.vivid.core.ui.theme.VividSpacing
import com.vivid.feature.settings.R
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsAudioRoute(
    onBack: () -> Unit,
    viewModel: AudioChainSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val micAudioState by viewModel.micAudioState.collectAsStateWithLifecycle(MicAudioState())
    val audioBusState by viewModel.audioBusState.collectAsStateWithLifecycle(AudioBusMixState())
    SettingsAudioScreen(
        state = state,
        micAudioState = micAudioState,
        onBack = onBack,
        onChainEnabledChange = viewModel::setChainEnabled,
        onMutedChange = viewModel::setMuted,
        onSyncOffsetChange = viewModel::setSyncOffset,
        onSelectPreset = viewModel::selectPreset,
        onSavePreset = viewModel::saveUserPreset,
        onDeletePreset = viewModel::deleteUserPreset,
        onUpdateParameters = viewModel::updateParameters,
        audioBusState = audioBusState,
        onSelectBusPreset = viewModel::selectBusPreset,
        onUpdateBusStrip = viewModel::updateBusStrip,
        onSaveBusPreset = viewModel::saveUserBusPreset,
        onDeleteBusPreset = viewModel::deleteUserBusPreset,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsAudioScreen(
    state: AudioChainState,
    micAudioState: MicAudioState,
    onBack: () -> Unit,
    onChainEnabledChange: (Boolean) -> Unit,
    onMutedChange: (Boolean) -> Unit,
    onSyncOffsetChange: (Int) -> Unit,
    onSelectPreset: (String) -> Unit,
    onSavePreset: (String) -> Unit,
    onDeletePreset: (String) -> Unit,
    onUpdateParameters: ((AudioChainParameters) -> AudioChainParameters) -> Unit,
    audioBusState: AudioBusMixState = AudioBusMixState(),
    onSelectBusPreset: (String) -> Unit = {},
    onUpdateBusStrip: (AudioBus, (AudioBusStrip) -> AudioBusStrip) -> Unit = { _, _ -> },
    onSaveBusPreset: (String) -> Unit = {},
    onDeleteBusPreset: (String) -> Unit = {},
) {
    val document = state.document
    val editable = state.writable
    var presetName by rememberSaveable { mutableStateOf("") }
    var busPresetName by rememberSaveable { mutableStateOf("") }
    SettingsSectionScaffold(
        title = stringResource(R.string.cat_audio_title),
        onBack = onBack,
        onSave = null,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(VividSpacing.x4),
            verticalArrangement = Arrangement.spacedBy(VividSpacing.x4),
        ) {
            state.issue?.let { issue ->
                Text(
                    text = stringResource(
                        when (issue) {
                            AudioChainIssue.CORRUPT -> R.string.audio_issue_corrupt
                            AudioChainIssue.FUTURE_SCHEMA -> R.string.audio_issue_future
                        },
                    ),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("audio_chain_issue"),
                )
            }

            AudioSectionTitle(R.string.audio_chain_title)
            AudioToggleRow(
                label = stringResource(R.string.audio_chain_enabled),
                checked = document.chainEnabled,
                enabled = editable,
                tag = "audio_chain_toggle",
                onCheckedChange = onChainEnabledChange,
            )
            Text(
                text = stringResource(R.string.audio_chain_enabled_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AudioToggleRow(
                label = stringResource(R.string.audio_mic_muted),
                checked = document.muted,
                enabled = editable,
                tag = "audio_mute_toggle",
                onCheckedChange = onMutedChange,
            )
            Text(
                text = stringResource(R.string.audio_mic_muted_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            AudioSectionTitle(R.string.audio_sync_title)
            AudioSliderRow(
                label = stringResource(R.string.audio_sync_offset),
                valueText = msText(document.syncOffsetMs.toFloat()),
                value = document.syncOffsetMs.toFloat(),
                range = 0f..AudioChainDocument.MAX_SYNC_OFFSET_MS.toFloat(),
                enabled = editable,
                tag = "audio_sync_offset",
                onCommit = { value -> onSyncOffsetChange(value.roundToInt()) },
            )
            Text(
                text = stringResource(R.string.audio_sync_offset_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            AudioSectionTitle(R.string.audio_presets_title)
            FlowRow(
                modifier = Modifier.fillMaxWidth().testTag("audio_preset_chips"),
                horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                verticalArrangement = Arrangement.spacedBy(VividSpacing.x2),
            ) {
                AudioChainPresetId.entries.forEach { preset ->
                    val selected = document.presetId == preset.key
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectPreset(preset.key) },
                        enabled = editable,
                        label = { Text(stringResource(presetLabelRes(preset))) },
                        modifier = Modifier
                            .testTag("audio_settings_preset_${preset.key}")
                            .semantics { if (selected) role = Role.RadioButton },
                    )
                }
                document.userPresets.forEach { preset ->
                    val key = "user:${preset.id}"
                    FilterChip(
                        selected = document.presetId == key,
                        onClick = { onSelectPreset(key) },
                        enabled = editable,
                        label = { Text(preset.name) },
                        modifier = Modifier.testTag("audio_settings_user_preset_${preset.id}"),
                    )
                }
            }

            AudioSectionTitle(R.string.audio_user_presets_title)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
            ) {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it.take(40) },
                    label = { Text(stringResource(R.string.audio_preset_name_label)) },
                    singleLine = true,
                    enabled = editable && document.userPresets.size < AudioChainDocument.MAX_USER_PRESETS,
                    modifier = Modifier.weight(1f).testTag("audio_preset_name"),
                )
                Button(
                    onClick = {
                        onSavePreset(presetName.trim())
                        presetName = ""
                    },
                    enabled = editable && presetName.isNotBlank() &&
                        document.userPresets.size < AudioChainDocument.MAX_USER_PRESETS,
                    modifier = Modifier.testTag("audio_preset_save"),
                ) {
                    Text(stringResource(R.string.audio_preset_save))
                }
            }
            if (document.userPresets.size >= AudioChainDocument.MAX_USER_PRESETS) {
                Text(
                    text = stringResource(R.string.audio_preset_limit, AudioChainDocument.MAX_USER_PRESETS),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            document.userPresets.forEach { preset ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = preset.name,
                        modifier = Modifier.weight(1f).testTag("audio_user_preset_name_${preset.id}"),
                    )
                    IconButton(
                        onClick = { onDeletePreset(preset.id) },
                        enabled = editable,
                        modifier = Modifier.testTag("audio_user_preset_delete_${preset.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.audio_preset_delete, preset.name),
                        )
                    }
                }
            }

            AudioSectionTitle(R.string.audio_gate_title)
            AudioToggleRow(
                label = stringResource(R.string.audio_gate_enabled),
                checked = document.parameters.gate.enabled,
                enabled = editable && document.chainEnabled,
                tag = "audio_gate_enabled",
                onCheckedChange = { checked ->
                    onUpdateParameters { it.copy(gate = it.gate.copy(enabled = checked)) }
                },
            )
            val gate = document.parameters.gate
            AudioSliderRow(
                label = stringResource(R.string.audio_gate_threshold),
                valueText = dbText(gate.thresholdDb, decimals = 0),
                value = gate.thresholdDb,
                range = -80f..0f,
                enabled = editable && document.chainEnabled && document.parameters.gate.enabled,
                tag = "audio_gate_threshold",
                onCommit = { value -> onUpdateParameters { it.copy(gate = it.gate.copy(thresholdDb = value)) } },
            )
            AudioSliderRow(
                label = stringResource(R.string.audio_gate_hysteresis),
                valueText = dbText(gate.hysteresisDb, decimals = 0),
                value = gate.hysteresisDb,
                range = 0f..24f,
                enabled = editable && document.chainEnabled && document.parameters.gate.enabled,
                tag = "audio_gate_hysteresis",
                onCommit = { value -> onUpdateParameters { it.copy(gate = it.gate.copy(hysteresisDb = value)) } },
            )
            AudioSliderRow(
                label = stringResource(R.string.audio_attack_ms),
                valueText = msText(gate.attackMs),
                value = gate.attackMs,
                range = 1f..200f,
                enabled = editable && document.chainEnabled && document.parameters.gate.enabled,
                tag = "audio_gate_attack",
                onCommit = { value -> onUpdateParameters { it.copy(gate = it.gate.copy(attackMs = value)) } },
            )
            AudioSliderRow(
                label = stringResource(R.string.audio_gate_hold),
                valueText = msText(gate.holdMs),
                value = gate.holdMs,
                range = 0f..2_000f,
                enabled = editable && document.chainEnabled && document.parameters.gate.enabled,
                tag = "audio_gate_hold",
                onCommit = { value -> onUpdateParameters { it.copy(gate = it.gate.copy(holdMs = value)) } },
            )
            AudioSliderRow(
                label = stringResource(R.string.audio_release_ms),
                valueText = msText(gate.releaseMs),
                value = gate.releaseMs,
                range = 5f..2_000f,
                enabled = editable && document.chainEnabled && document.parameters.gate.enabled,
                tag = "audio_gate_release",
                onCommit = { value -> onUpdateParameters { it.copy(gate = it.gate.copy(releaseMs = value)) } },
            )
            AudioSliderRow(
                label = stringResource(R.string.audio_gate_floor),
                valueText = dbText(gate.floorDb, decimals = 0),
                value = gate.floorDb,
                range = -60f..-6f,
                enabled = editable && document.chainEnabled && document.parameters.gate.enabled,
                tag = "audio_gate_floor",
                onCommit = { value -> onUpdateParameters { it.copy(gate = it.gate.copy(floorDb = value)) } },
            )

            AudioSectionTitle(R.string.audio_agc_title)
            AudioToggleRow(
                label = stringResource(R.string.audio_agc_enabled),
                checked = document.parameters.agc.enabled,
                enabled = editable && document.chainEnabled,
                tag = "audio_agc_enabled",
                onCheckedChange = { checked ->
                    onUpdateParameters { it.copy(agc = it.agc.copy(enabled = checked)) }
                },
            )
            val agc = document.parameters.agc
            AudioSliderRow(
                label = stringResource(R.string.audio_agc_target),
                valueText = dbText(agc.targetDb, decimals = 0),
                value = agc.targetDb,
                range = -40f..-6f,
                enabled = editable && document.chainEnabled && document.parameters.agc.enabled,
                tag = "audio_agc_target",
                onCommit = { value -> onUpdateParameters { it.copy(agc = it.agc.copy(targetDb = value)) } },
            )
            AudioSliderRow(
                label = stringResource(R.string.audio_agc_boost),
                valueText = dbText(agc.maxBoostDb, decimals = 0),
                value = agc.maxBoostDb,
                range = 0f..24f,
                enabled = editable && document.chainEnabled && document.parameters.agc.enabled,
                tag = "audio_agc_boost",
                onCommit = { value -> onUpdateParameters { it.copy(agc = it.agc.copy(maxBoostDb = value)) } },
            )
            AudioSliderRow(
                label = stringResource(R.string.audio_agc_cut),
                valueText = dbText(agc.maxCutDb, decimals = 0),
                value = agc.maxCutDb,
                range = 0f..24f,
                enabled = editable && document.chainEnabled && document.parameters.agc.enabled,
                tag = "audio_agc_cut",
                onCommit = { value -> onUpdateParameters { it.copy(agc = it.agc.copy(maxCutDb = value)) } },
            )
            AudioSliderRow(
                label = stringResource(R.string.audio_attack_ms),
                valueText = msText(agc.attackMs),
                value = agc.attackMs,
                range = 10f..2_000f,
                enabled = editable && document.chainEnabled && document.parameters.agc.enabled,
                tag = "audio_agc_attack",
                onCommit = { value -> onUpdateParameters { it.copy(agc = it.agc.copy(attackMs = value)) } },
            )
            AudioSliderRow(
                label = stringResource(R.string.audio_release_ms),
                valueText = msText(agc.releaseMs),
                value = agc.releaseMs,
                range = 10f..4_000f,
                enabled = editable && document.chainEnabled && document.parameters.agc.enabled,
                tag = "audio_agc_release",
                onCommit = { value -> onUpdateParameters { it.copy(agc = it.agc.copy(releaseMs = value)) } },
            )

            AudioSectionTitle(R.string.audio_limiter_title)
            AudioToggleRow(
                label = stringResource(R.string.audio_limiter_enabled),
                checked = document.parameters.limiter.enabled,
                enabled = editable && document.chainEnabled,
                tag = "audio_limiter_enabled",
                onCheckedChange = { checked ->
                    onUpdateParameters { it.copy(limiter = it.limiter.copy(enabled = checked)) }
                },
            )
            val limiter = document.parameters.limiter
            AudioSliderRow(
                label = stringResource(R.string.audio_limiter_ceiling),
                valueText = dbText(limiter.ceilingDb, decimals = 1),
                value = limiter.ceilingDb,
                range = -12f..0f,
                enabled = editable && document.chainEnabled && document.parameters.limiter.enabled,
                tag = "audio_limiter_ceiling",
                onCommit = { value -> onUpdateParameters { it.copy(limiter = it.limiter.copy(ceilingDb = value)) } },
            )
            AudioSliderRow(
                label = stringResource(R.string.audio_release_ms),
                valueText = msText(limiter.releaseMs),
                value = limiter.releaseMs,
                range = 5f..2_000f,
                enabled = editable && document.chainEnabled && document.parameters.limiter.enabled,
                tag = "audio_limiter_release",
                onCommit = { value -> onUpdateParameters { it.copy(limiter = it.limiter.copy(releaseMs = value)) } },
            )

            AudioSectionTitle(R.string.audio_buses_title)
            FlowRow(
                modifier = Modifier.fillMaxWidth().testTag("audio_bus_preset_chips"),
                horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                verticalArrangement = Arrangement.spacedBy(VividSpacing.x2),
            ) {
                AudioBusPresetId.entries.forEach { preset ->
                    val selected = document.busPresetId == preset.key
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectBusPreset(preset.key) },
                        enabled = editable,
                        label = { Text(stringResource(busPresetLabelRes(preset))) },
                        modifier = Modifier
                            .testTag("audio_bus_preset_${preset.key}")
                            .semantics { if (selected) role = Role.RadioButton },
                    )
                }
                document.userBusPresets.forEach { preset ->
                    val key = "user:${preset.id}"
                    FilterChip(
                        selected = document.busPresetId == key,
                        onClick = { onSelectBusPreset(key) },
                        enabled = editable,
                        label = { Text(preset.name) },
                        modifier = Modifier.testTag("audio_bus_user_preset_${preset.id}"),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
            ) {
                OutlinedTextField(
                    value = busPresetName,
                    onValueChange = { busPresetName = it.take(40) },
                    label = { Text(stringResource(R.string.audio_preset_name_label)) },
                    singleLine = true,
                    enabled = editable && document.userBusPresets.size < AudioChainDocument.MAX_USER_BUS_PRESETS,
                    modifier = Modifier.weight(1f).testTag("audio_bus_preset_name"),
                )
                Button(
                    onClick = {
                        onSaveBusPreset(busPresetName.trim())
                        busPresetName = ""
                    },
                    enabled = editable && busPresetName.isNotBlank() &&
                        document.userBusPresets.size < AudioChainDocument.MAX_USER_BUS_PRESETS,
                    modifier = Modifier.testTag("audio_bus_preset_save"),
                ) {
                    Text(stringResource(R.string.audio_preset_save))
                }
            }
            if (document.userBusPresets.size >= AudioChainDocument.MAX_USER_BUS_PRESETS) {
                Text(
                    text = stringResource(R.string.audio_preset_limit, AudioChainDocument.MAX_USER_BUS_PRESETS),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            document.userBusPresets.forEach { preset ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = preset.name,
                        modifier = Modifier.weight(1f).testTag("audio_bus_user_preset_name_${preset.id}"),
                    )
                    IconButton(
                        onClick = { onDeleteBusPreset(preset.id) },
                        enabled = editable,
                        modifier = Modifier.testTag("audio_bus_user_preset_delete_${preset.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.audio_preset_delete, preset.name),
                        )
                    }
                }
            }
            AudioBus.entries.forEach { bus ->
                AudioBusStripCard(
                    bus = bus,
                    strip = document.busMix.strip(bus),
                    editable = editable,
                    onUpdate = { transform -> onUpdateBusStrip(bus, transform) },
                )
            }

            AudioSectionTitle(R.string.audio_diagnostics_title)
            AudioDiagnostics(document, micAudioState, audioBusState)
        }
    }
}

@Composable
private fun AudioBusStripCard(
    bus: AudioBus,
    strip: AudioBusStrip,
    editable: Boolean,
    onUpdate: ((AudioBusStrip) -> AudioBusStrip) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("audio_bus_card_${bus.name}"),
        verticalArrangement = Arrangement.spacedBy(VividSpacing.x1),
    ) {
        Text(text = stringResource(busLabelRes(bus)), style = MaterialTheme.typography.titleMedium)
        AudioToggleRow(
            label = stringResource(R.string.audio_bus_muted),
            checked = strip.muted,
            enabled = editable,
            tag = "audio_bus_mute_${bus.name}",
            onCheckedChange = { checked -> onUpdate { it.copy(muted = checked) } },
        )
        AudioSliderRow(
            label = stringResource(R.string.audio_bus_gain),
            valueText = dbText(strip.gainDb, decimals = 0),
            value = strip.gainDb,
            range = AudioBusStrip.MIN_GAIN_DB..AudioBusStrip.MAX_GAIN_DB,
            enabled = editable,
            tag = "audio_bus_gain_${bus.name}",
            onCommit = { value -> onUpdate { it.copy(gainDb = value) } },
        )
        AudioToggleRow(
            label = stringResource(R.string.audio_limiter_enabled),
            checked = strip.limiter.enabled,
            enabled = editable,
            tag = "audio_bus_limiter_enabled_${bus.name}",
            onCheckedChange = { checked -> onUpdate { it.copy(limiter = it.limiter.copy(enabled = checked)) } },
        )
        AudioSliderRow(
            label = stringResource(R.string.audio_limiter_ceiling),
            valueText = dbText(strip.limiter.ceilingDb, decimals = 1),
            value = strip.limiter.ceilingDb,
            range = -12f..0f,
            enabled = editable && strip.limiter.enabled,
            tag = "audio_bus_limiter_ceiling_${bus.name}",
            onCommit = { value -> onUpdate { it.copy(limiter = it.limiter.copy(ceilingDb = value)) } },
        )
        AudioSliderRow(
            label = stringResource(R.string.audio_release_ms),
            valueText = msText(strip.limiter.releaseMs),
            value = strip.limiter.releaseMs,
            range = 5f..2_000f,
            enabled = editable && strip.limiter.enabled,
            tag = "audio_bus_limiter_release_${bus.name}",
            onCommit = { value -> onUpdate { it.copy(limiter = it.limiter.copy(releaseMs = value)) } },
        )
    }
}

@Composable
private fun AudioSectionTitle(@StringRes titleRes: Int) {
    Text(
        text = stringResource(titleRes),
        style = MaterialTheme.typography.titleLarge,
    )
}

@Composable
private fun AudioToggleRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    tag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.testTag(tag).semantics { role = Role.Switch },
        )
    }
}

@Composable
private fun AudioSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    tag: String,
    onCommit: (Float) -> Unit,
) {
    var draft by remember(value) { mutableStateOf(value.coerceIn(range.start, range.endInclusive)) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(text = valueText, style = MaterialTheme.typography.bodySmall)
        }
        Slider(
            value = draft,
            onValueChange = { draft = it },
            onValueChangeFinished = { onCommit(draft) },
            valueRange = range,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag(tag),
        )
    }
}

@Composable
private fun AudioDiagnostics(
    document: AudioChainDocument,
    state: MicAudioState,
    busState: AudioBusMixState = AudioBusMixState(),
) {
    val on = stringResource(R.string.audio_state_on)
    val off = stringResource(R.string.audio_state_off)
    val muted = stringResource(R.string.audio_state_muted)
    val live = stringResource(R.string.audio_state_live)
    val open = stringResource(R.string.audio_state_open)
    val closed = stringResource(R.string.audio_state_closed)
    val active = stringResource(R.string.audio_state_active)
    val inactive = stringResource(R.string.audio_state_inactive)
    val gateValue = when {
        !document.chainEnabled || !document.parameters.gate.enabled -> inactive
        state.gateOpen -> open
        else -> closed
    }
    val bypass = state.bypassReason?.let { reason ->
        stringResource(R.string.audio_diag_bypass, stringResource(bypassReasonRes(reason)))
    }
    Column(verticalArrangement = Arrangement.spacedBy(VividSpacing.x1)) {
        Text(
            text = stringResource(R.string.audio_diag_chain, if (document.chainEnabled) on else off),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("audio_diag_chain"),
        )
        Text(
            text = stringResource(R.string.audio_diag_mute, if (document.muted) muted else live),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("audio_diag_mute"),
        )
        Text(
            text = stringResource(
                R.string.audio_diag_sync_offset,
                stringResource(R.string.audio_value_ms, document.syncOffsetMs),
            ),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("audio_diag_sync_offset"),
        )
        Text(
            text = stringResource(R.string.audio_diag_gate, gateValue),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("audio_diag_gate"),
        )
        Text(
            text = stringResource(R.string.audio_diag_agc, decimal1(state.agcGainDb)),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("audio_diag_agc"),
        )
        Text(
            text = stringResource(R.string.audio_diag_limiter, if (state.limiterActive) active else inactive),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("audio_diag_limiter"),
        )
        Text(
            text = stringResource(
                R.string.audio_diag_level,
                decimal1(state.levelDbfs),
                decimal1(state.peakHoldDbfs),
            ),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("audio_diag_level"),
        )
        AudioBus.entries.forEach { bus ->
            val meter = busState.meter(bus)
            Text(
                text = stringResource(
                    R.string.audio_diag_bus,
                    stringResource(busLabelRes(bus)),
                    decimal1(meter.levelDbfs),
                    stringResource(if (meter.limiterActive) R.string.audio_state_active else R.string.audio_state_inactive),
                ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("audio_diag_bus_${bus.name}"),
            )
        }
        bypass?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("audio_diag_bypass"),
            )
        }
    }
}

@StringRes
private fun busLabelRes(bus: AudioBus): Int = when (bus) {
    AudioBus.MICROPHONE -> R.string.audio_bus_microphone
    AudioBus.MEDIA -> R.string.audio_bus_media
    AudioBus.CUES -> R.string.audio_bus_cues
}

@StringRes
private fun busPresetLabelRes(preset: AudioBusPresetId): Int = when (preset) {
    AudioBusPresetId.BALANCED -> R.string.audio_bus_preset_balanced
    AudioBusPresetId.MIC_PRIORITY -> R.string.audio_bus_preset_mic_priority
    AudioBusPresetId.MEDIA_PRIORITY -> R.string.audio_bus_preset_media_priority
    AudioBusPresetId.SILENCE -> R.string.audio_bus_preset_silence
    AudioBusPresetId.CUSTOM -> R.string.audio_preset_custom
}

@StringRes
private fun presetLabelRes(preset: AudioChainPresetId): Int = when (preset) {
    AudioChainPresetId.OFF -> R.string.audio_preset_off
    AudioChainPresetId.QUIET_ROOM -> R.string.audio_preset_quiet_room
    AudioChainPresetId.OUTDOORS_WIND -> R.string.audio_preset_outdoors_wind
    AudioChainPresetId.LOUD_CROWD -> R.string.audio_preset_loud_crowd
    AudioChainPresetId.CUSTOM -> R.string.audio_preset_custom
}

@StringRes
private fun bypassReasonRes(reason: MicBypassReason): Int = when (reason) {
    MicBypassReason.CHAIN_DISABLED -> R.string.audio_bypass_chain_disabled
    MicBypassReason.NON_MIC_INPUT -> R.string.audio_bypass_non_mic
    MicBypassReason.UNSUPPORTED_SCHEMA -> R.string.audio_bypass_unsupported_schema
    MicBypassReason.PROCESSING_ERROR -> R.string.audio_bypass_error
    MicBypassReason.LEGACY_PATH -> R.string.audio_bypass_legacy
}

@Composable
private fun dbText(value: Float, decimals: Int): String {
    val format = if (decimals <= 0) "%.0f" else "%.$decimals" + "f"
    return stringResource(R.string.audio_value_db, String.format(Locale.US, format, value))
}

@Composable
private fun msText(value: Float): String =
    stringResource(R.string.audio_value_ms, value.roundToInt())

private fun decimal1(value: Float): String =
    String.format(Locale.US, "%.1f", if (value.isFinite()) value else 0f)

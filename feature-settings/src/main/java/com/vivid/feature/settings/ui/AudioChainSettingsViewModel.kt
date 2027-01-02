package com.vivid.feature.settings.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vivid.core.data.AudioChainParameters
import com.vivid.core.data.AudioChainPresets
import com.vivid.core.data.AudioChainRepository
import com.vivid.core.data.AudioChainState
import com.vivid.core.data.MicAudioState
import com.vivid.core.data.UserAudioPreset
import com.vivid.feature.streaming.StreamingEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AudioChainSettingsViewModel @Inject constructor(
    private val repository: AudioChainRepository,
    streamingEngine: StreamingEngine,
) : ViewModel() {
    val state: StateFlow<AudioChainState> = repository.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AudioChainState())

    val micAudioState: StateFlow<MicAudioState> = streamingEngine.micAudioState

    fun setChainEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setChainEnabled(enabled) }
    }

    fun setMuted(muted: Boolean) {
        viewModelScope.launch { repository.setMuted(muted) }
    }

    fun setSyncOffset(syncOffsetMs: Int) {
        viewModelScope.launch { repository.update { it.copy(syncOffsetMs = syncOffsetMs) } }
    }

    fun selectPreset(key: String) {
        viewModelScope.launch { repository.selectPreset(key) }
    }

    fun updateParameters(transform: (AudioChainParameters) -> AudioChainParameters) {
        viewModelScope.launch {
            repository.update { document ->
                AudioChainPresets.withParameters(document, transform(document.parameters))
            }
        }
    }

    fun saveUserPreset(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val document = repository.state.first().document
            repository.saveUserPreset(
                UserAudioPreset(
                    id = AudioChainPresets.customPresetId(),
                    name = clean,
                    parameters = document.parameters,
                ),
            )
        }
    }

    fun deleteUserPreset(id: String) {
        viewModelScope.launch { repository.deleteUserPreset(id) }
    }
}

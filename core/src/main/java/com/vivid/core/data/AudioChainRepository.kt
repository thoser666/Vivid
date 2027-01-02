package com.vivid.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

enum class AudioChainIssue {
    /** Stored JSON could not be decoded; defaults are used and the raw value stays in place. */
    CORRUPT,

    /** Stored document was written by a newer app version; it is never overwritten. */
    FUTURE_SCHEMA,
}

data class AudioChainState(
    val document: AudioChainDocument = AudioChainDocument(),
    val writable: Boolean = true,
    val issue: AudioChainIssue? = null,
)

/** Result of resolving a scene's bus-preset reference on scene apply. */
enum class AudioBusPresetApplyResult { APPLIED, UNCHANGED, UNKNOWN }

/**
 * Own versioned DataStore namespace (`audio_chain_config`) for #583/#483,
 * independent of [AppSettings] and [StreamProfile].
 *
 * - Schema newer than [AudioChainDocument.CURRENT_SCHEMA_VERSION]: defaults,
 *   [AudioChainState.writable] = false, chain disabled, raw document retained.
 * - Older documents (schema 1 without `syncOffsetMs`, schema 2 without bus
 *   strips) load with defaults, are migrated in memory and written as the
 *   current schema on the next change.
 * - Corrupt JSON: defaults, [AudioChainIssue.CORRUPT], raw document retained
 *   until the user changes a setting.
 */
@Singleton
class AudioChainRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    val state: Flow<AudioChainState> = dataStore.data
        .map { prefs -> decode(prefs[PrefsKey]) }
        .distinctUntilChanged()

    private val _busPresetNotice = MutableStateFlow<String?>(null)

    /** Preset reference from the last scene that could not be resolved. */
    val busPresetNotice: StateFlow<String?> = _busPresetNotice.asStateFlow()

    fun dismissBusPresetNotice() {
        _busPresetNotice.value = null
    }

    suspend fun update(transform: (AudioChainDocument) -> AudioChainDocument): Boolean {
        var written = false
        dataStore.edit { prefs ->
            val current = decode(prefs[PrefsKey])
            if (!current.writable) return@edit
            val next = transform(current.document).normalized()
                .copy(schemaVersion = AudioChainDocument.CURRENT_SCHEMA_VERSION)
            val encoded = json.encodeToString(next)
            if (prefs[PrefsKey] != encoded) {
                prefs[PrefsKey] = encoded
                written = true
            }
        }
        return written
    }

    suspend fun setMuted(muted: Boolean): Boolean = update {
        it.copy(
            muted = muted,
            busMix = it.busMix.with(AudioBus.MICROPHONE, it.busMix.microphone.copy(muted = muted)),
        )
    }

    suspend fun setBusMix(mix: AudioBusMix): Boolean =
        update { AudioBusPresets.withBusMix(it, mix) }

    suspend fun setBusStrip(bus: AudioBus, strip: AudioBusStrip): Boolean =
        update { AudioBusPresets.withStrip(it, bus, strip) }

    suspend fun selectBusPreset(presetKey: String): Boolean =
        update { AudioBusPresets.applySelection(it, presetKey) }

    suspend fun saveUserBusPreset(preset: AudioBusUserPreset): Boolean =
        update { AudioBusPresets.upsertUserPreset(it, preset) }

    suspend fun deleteUserBusPreset(id: String): Boolean =
        update { AudioBusPresets.deleteUserPreset(it, id) }

    /** Applies a scene's `audioBusPresetId`; unknown references keep the mix and record a notice. */
    suspend fun applySceneBusPreset(reference: String?): AudioBusPresetApplyResult {
        val key = reference?.trim()?.takeIf { it.isNotEmpty() }
        if (key == null) {
            _busPresetNotice.value = null
            return AudioBusPresetApplyResult.UNCHANGED
        }
        val current = state.first()
        if (!current.writable) return AudioBusPresetApplyResult.UNCHANGED
        if (!AudioBusPresets.canSelect(current.document, key)) {
            _busPresetNotice.value = key
            return AudioBusPresetApplyResult.UNKNOWN
        }
        update { AudioBusPresets.applySelection(it, key) }
        _busPresetNotice.value = null
        return AudioBusPresetApplyResult.APPLIED
    }

    suspend fun setSyncOffset(syncOffsetMs: Int): Boolean =
        update { it.copy(syncOffsetMs = syncOffsetMs) }

    suspend fun setChainEnabled(enabled: Boolean): Boolean =
        update { AudioChainPresets.withChainEnabled(it, enabled) }

    suspend fun selectPreset(presetKey: String): Boolean =
        update { AudioChainPresets.applySelection(it, presetKey) }

    suspend fun setParameters(parameters: AudioChainParameters): Boolean =
        update { AudioChainPresets.withParameters(it, parameters) }

    suspend fun saveUserPreset(preset: UserAudioPreset): Boolean =
        update { AudioChainPresets.upsertUserPreset(it, preset) }

    suspend fun deleteUserPreset(id: String): Boolean =
        update { AudioChainPresets.deleteUserPreset(it, id) }

    internal fun decode(raw: String?): AudioChainState {
        if (raw.isNullOrBlank()) return AudioChainState()
        return try {
            val document = json.decodeFromString<AudioChainDocument>(raw)
            when {
                document.schemaVersion > AudioChainDocument.CURRENT_SCHEMA_VERSION -> {
                    Timber.w("Audio chain schema %d is newer; keeping document read-only", document.schemaVersion)
                    AudioChainState(
                        document = AudioChainDocument(),
                        writable = false,
                        issue = AudioChainIssue.FUTURE_SCHEMA,
                    )
                }
                document.schemaVersion < 1 -> throw IllegalArgumentException("Invalid audio chain schema")
                else -> {
                    val migrated = if (document.schemaVersion < AudioChainDocument.CURRENT_SCHEMA_VERSION) {
                        migrateBusMix(document)
                    } else {
                        document
                    }
                    AudioChainState(migrated.normalized(), writable = true)
                }
            }
        } catch (error: Exception) {
            Timber.w(error, "Audio chain configuration is unreadable; using defaults")
            AudioChainState(document = AudioChainDocument(), writable = true, issue = AudioChainIssue.CORRUPT)
        }
    }

    /** Schema 1 and 2 predate bus strips; the microphone mute becomes the microphone bus mute. */
    private fun migrateBusMix(document: AudioChainDocument): AudioChainDocument = document.copy(
        schemaVersion = AudioChainDocument.CURRENT_SCHEMA_VERSION,
        busMix = document.busMix.copy(
            microphone = document.busMix.microphone.copy(muted = document.muted),
        ),
        busPresetId = if (document.muted) {
            AudioBusPresetId.CUSTOM.key
        } else {
            AudioBusPresetId.BALANCED.key
        },
    )

    companion object {
        internal val PrefsKey = stringPreferencesKey("audio_chain_config")
    }
}

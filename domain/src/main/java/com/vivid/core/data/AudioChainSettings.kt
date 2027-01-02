package com.vivid.core.data

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * Versioned audio-chain configuration (#583), persisted separately from
 * [AppSettings]/[StreamProfile]. Stored values are authoritative; `presetId`
 * only marks the selected preset. A document with a newer schema version is
 * never overwritten by an older app.
 */
@Serializable
data class NoiseGateSettings(
    val enabled: Boolean = true,
    val thresholdDb: Float = -48f,
    val hysteresisDb: Float = 6f,
    val attackMs: Float = 5f,
    val holdMs: Float = 150f,
    val releaseMs: Float = 180f,
    val floorDb: Float = -30f,
) {
    fun normalized(): NoiseGateSettings = copy(
        thresholdDb = thresholdDb.finiteClamp(-80f, 0f),
        hysteresisDb = hysteresisDb.finiteClamp(0f, 24f),
        attackMs = attackMs.finiteClamp(1f, 500f),
        holdMs = holdMs.finiteClamp(0f, 2_000f),
        releaseMs = releaseMs.finiteClamp(5f, 2_000f),
        floorDb = floorDb.finiteClamp(-60f, -6f),
    )
}

@Serializable
data class AgcSettings(
    val enabled: Boolean = true,
    val targetDb: Float = -18f,
    /** Positive boost bound, applied as +[maxBoostDb]. */
    val maxBoostDb: Float = 12f,
    /** Positive cut bound, applied as -[maxCutDb]. */
    val maxCutDb: Float = 6f,
    val attackMs: Float = 200f,
    val releaseMs: Float = 800f,
) {
    fun normalized(): AgcSettings = copy(
        targetDb = targetDb.finiteClamp(-40f, -6f),
        maxBoostDb = maxBoostDb.finiteClamp(0f, 24f),
        maxCutDb = maxCutDb.finiteClamp(0f, 24f),
        attackMs = attackMs.finiteClamp(10f, 2_000f),
        releaseMs = releaseMs.finiteClamp(10f, 4_000f),
    )
}

@Serializable
data class LimiterSettings(
    val enabled: Boolean = true,
    val ceilingDb: Float = -1f,
    val releaseMs: Float = 80f,
) {
    fun normalized(): LimiterSettings = copy(
        ceilingDb = ceilingDb.finiteClamp(-12f, 0f),
        releaseMs = releaseMs.finiteClamp(5f, 2_000f),
    )
}

@Serializable
data class AudioChainParameters(
    val gate: NoiseGateSettings = NoiseGateSettings(),
    val agc: AgcSettings = AgcSettings(),
    val limiter: LimiterSettings = LimiterSettings(),
) {
    fun normalized(): AudioChainParameters = copy(
        gate = gate.normalized(),
        agc = agc.normalized(),
        limiter = limiter.normalized(),
    )
}

@Serializable
data class UserAudioPreset(
    val id: String,
    val name: String,
    val parameters: AudioChainParameters,
) {
    fun normalized(): UserAudioPreset = copy(
        id = id.trim().take(MAX_ID_LENGTH),
        name = name.trim().take(MAX_NAME_LENGTH),
        parameters = parameters.normalized(),
    )

    companion object {
        const val MAX_ID_LENGTH = 32
        const val MAX_NAME_LENGTH = 40
    }
}

/** Bus identity of the audio mixer; ordering is the mix order. */
enum class AudioBus { MICROPHONE, MEDIA, CUES }

/** Diagnostics for one bus; emitted at a low rate. */
data class AudioBusMeter(
    val levelDbfs: Float = FLOOR_DB,
    val peakHoldDbfs: Float = FLOOR_DB,
    val limiterActive: Boolean = false,
    val underrunCount: Long = 0,
    val overflowCount: Long = 0,
) {
    companion object {
        const val FLOOR_DB = -120f
    }
}

/** Derived diagnostics view of the three audio buses (#649). */
data class AudioBusMixState(
    val microphone: AudioBusMeter = AudioBusMeter(),
    val media: AudioBusMeter = AudioBusMeter(),
    val cues: AudioBusMeter = AudioBusMeter(),
) {
    fun meter(bus: AudioBus): AudioBusMeter = when (bus) {
        AudioBus.MICROPHONE -> microphone
        AudioBus.MEDIA -> media
        AudioBus.CUES -> cues
    }
}

@Serializable
data class AudioBusStrip(
    /** Bus gain in dB, clamped to [MIN_GAIN_DB]..[MAX_GAIN_DB]. */
    val gainDb: Float = 0f,
    val muted: Boolean = false,
    val limiter: LimiterSettings = LimiterSettings(),
) {
    fun normalized(): AudioBusStrip = copy(
        gainDb = gainDb.finiteClamp(MIN_GAIN_DB, MAX_GAIN_DB),
        limiter = limiter.normalized(),
    )

    companion object {
        const val MIN_GAIN_DB = -60f
        const val MAX_GAIN_DB = 12f
    }
}

@Serializable
data class AudioBusMix(
    val microphone: AudioBusStrip = AudioBusStrip(),
    val media: AudioBusStrip = AudioBusStrip(),
    val cues: AudioBusStrip = AudioBusStrip(),
) {
    fun strip(bus: AudioBus): AudioBusStrip = when (bus) {
        AudioBus.MICROPHONE -> microphone
        AudioBus.MEDIA -> media
        AudioBus.CUES -> cues
    }

    fun with(bus: AudioBus, strip: AudioBusStrip): AudioBusMix = when (bus) {
        AudioBus.MICROPHONE -> copy(microphone = strip)
        AudioBus.MEDIA -> copy(media = strip)
        AudioBus.CUES -> copy(cues = strip)
    }

    fun normalized(): AudioBusMix = AudioBusMix(
        microphone = microphone.normalized(),
        media = media.normalized(),
        cues = cues.normalized(),
    )
}

@Serializable
data class AudioBusUserPreset(
    val id: String,
    val name: String,
    val mix: AudioBusMix,
) {
    fun normalized(): AudioBusUserPreset = copy(
        id = id.trim().take(MAX_ID_LENGTH),
        name = name.trim().take(MAX_NAME_LENGTH),
        mix = mix.normalized(),
    )

    companion object {
        const val MAX_ID_LENGTH = 32
        const val MAX_NAME_LENGTH = 40
    }
}

/** Built-in bus presets. [CUSTOM] keeps the current mix. */
enum class AudioBusPresetId(val key: String, val mix: AudioBusMix?) {
    BALANCED("BALANCED", AudioBusMix()),
    MIC_PRIORITY(
        "MIC_PRIORITY",
        AudioBusMix(
            microphone = AudioBusStrip(gainDb = 3f),
            media = AudioBusStrip(gainDb = -6f),
            cues = AudioBusStrip(gainDb = -6f),
        ),
    ),
    MEDIA_PRIORITY(
        "MEDIA_PRIORITY",
        AudioBusMix(
            microphone = AudioBusStrip(gainDb = -3f),
            media = AudioBusStrip(gainDb = 3f),
            cues = AudioBusStrip(gainDb = 0f),
        ),
    ),
    SILENCE(
        "SILENCE",
        AudioBusMix(
            microphone = AudioBusStrip(muted = true),
            media = AudioBusStrip(muted = true),
            cues = AudioBusStrip(muted = true),
        ),
    ),
    CUSTOM("CUSTOM", null),
    ;

    companion object {
        fun fromKey(key: String?): AudioBusPresetId? =
            entries.firstOrNull { it.key == key?.trim() }
    }
}

/** Pure bus-preset transitions shared by app and settings UI. */
object AudioBusPresets {
    const val USER_PREFIX = "user:"

    fun canSelect(document: AudioChainDocument, presetKey: String): Boolean {
        val key = presetKey.trim()
        if (AudioBusPresetId.fromKey(key) != null) return true
        val userId = key.removePrefix(USER_PREFIX).takeIf { key.startsWith(USER_PREFIX) } ?: key
        return document.userBusPresets.any { it.id == userId }
    }

    fun applySelection(document: AudioChainDocument, presetKey: String): AudioChainDocument {
        val key = presetKey.trim()
        val builtIn = AudioBusPresetId.fromKey(key)
        if (builtIn != null) {
            return when (builtIn) {
                AudioBusPresetId.CUSTOM -> document.copy(busPresetId = builtIn.key)
                else -> {
                    val mix = requireNotNull(builtIn.mix).normalized()
                    document.copy(
                        busMix = mix,
                        muted = mix.microphone.muted,
                        busPresetId = builtIn.key,
                    )
                }
            }
        }
        val userId = key.removePrefix(USER_PREFIX).takeIf { key.startsWith(USER_PREFIX) } ?: key
        val user = document.userBusPresets.firstOrNull { it.id == userId } ?: return document
        val mix = user.mix.normalized()
        return document.copy(
            busMix = mix,
            muted = mix.microphone.muted,
            busPresetId = USER_PREFIX + user.id,
        )
    }

    fun withBusMix(document: AudioChainDocument, mix: AudioBusMix): AudioChainDocument {
        val normalized = mix.normalized()
        return document.copy(
            busMix = normalized,
            muted = normalized.microphone.muted,
            busPresetId = AudioBusPresetId.CUSTOM.key,
        )
    }

    fun withStrip(document: AudioChainDocument, bus: AudioBus, strip: AudioBusStrip): AudioChainDocument =
        withBusMix(document, document.busMix.with(bus, strip))

    fun upsertUserPreset(document: AudioChainDocument, preset: AudioBusUserPreset): AudioChainDocument {
        val clean = preset.normalized()
        if (clean.id.isBlank() || clean.name.isBlank()) return document
        val exists = document.userBusPresets.any { it.id == clean.id }
        if (!exists && document.userBusPresets.size >= AudioChainDocument.MAX_USER_BUS_PRESETS) return document
        val next = if (exists) {
            document.userBusPresets.map { if (it.id == clean.id) clean else it }
        } else {
            document.userBusPresets + clean
        }
        val mix = clean.mix.normalized()
        return document.copy(
            busMix = mix,
            muted = mix.microphone.muted,
            busPresetId = USER_PREFIX + clean.id,
            userBusPresets = next,
        )
    }

    fun deleteUserPreset(document: AudioChainDocument, id: String): AudioChainDocument {
        val next = document.userBusPresets.filterNot { it.id == id }
        if (next.size == document.userBusPresets.size) return document
        val selectedDeleted = document.busPresetId == USER_PREFIX + id || document.busPresetId == id
        return document.copy(
            userBusPresets = next,
            busPresetId = if (selectedDeleted) AudioBusPresetId.CUSTOM.key else document.busPresetId,
        )
    }

    fun customPresetId(): String = "b" + kotlin.random.Random.nextInt(100_000, 999_999)
}

@Serializable
data class AudioChainDocument(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val muted: Boolean = false,
    val chainEnabled: Boolean = false,
    /** Built-in key, `CUSTOM` or `user:<id>`. */
    val presetId: String = AudioChainPresetId.OFF.key,
    val parameters: AudioChainParameters = AudioChainParameters(),
    val userPresets: List<UserAudioPreset> = emptyList(),
    /** Delay of microphone audio relative to video, 0..[MAX_SYNC_OFFSET_MS] ms. */
    val syncOffsetMs: Int = 0,
    /** Gain, mute and limiter per audio bus (schema 3). */
    val busMix: AudioBusMix = AudioBusMix(),
    /** Built-in bus preset key, `CUSTOM` or `user:<id>`. */
    val busPresetId: String = AudioBusPresetId.BALANCED.key,
    val userBusPresets: List<AudioBusUserPreset> = emptyList(),
) {
    fun normalized(): AudioChainDocument {
        val cleanUsers = userPresets.asSequence()
            .map { it.normalized() }
            .filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .distinctBy { it.id }
            .take(MAX_USER_PRESETS)
            .toList()
        val selected = presetId.trim()
        val builtIn = AudioChainPresetId.fromKey(selected)
        val userKey = when {
            selected.startsWith(AudioChainPresets.USER_PREFIX) ->
                selected.removePrefix(AudioChainPresets.USER_PREFIX)
            cleanUsers.any { it.id == selected } -> selected
            else -> null
        }
        val resolvedPreset = when {
            builtIn != null -> builtIn.key
            userKey != null && cleanUsers.any { it.id == userKey } ->
                AudioChainPresets.USER_PREFIX + userKey
            chainEnabled -> AudioChainPresetId.QUIET_ROOM.key
            else -> AudioChainPresetId.OFF.key
        }
        val enabled = chainEnabled && resolvedPreset != AudioChainPresetId.OFF.key
        val cleanBusUsers = userBusPresets.asSequence()
            .map { it.normalized() }
            .filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .distinctBy { it.id }
            .take(MAX_USER_BUS_PRESETS)
            .toList()
        val selectedBus = busPresetId.trim()
        val builtInBus = AudioBusPresetId.fromKey(selectedBus)
        val busUserKey = when {
            selectedBus.startsWith(AudioBusPresets.USER_PREFIX) ->
                selectedBus.removePrefix(AudioBusPresets.USER_PREFIX)
            cleanBusUsers.any { it.id == selectedBus } -> selectedBus
            else -> null
        }
        val resolvedBusPreset = when {
            builtInBus != null -> builtInBus.key
            busUserKey != null && cleanBusUsers.any { it.id == busUserKey } ->
                AudioBusPresets.USER_PREFIX + busUserKey
            else -> AudioBusPresetId.CUSTOM.key
        }
        val cleanMix = busMix.normalized()
        return copy(
            schemaVersion = schemaVersion,
            muted = cleanMix.microphone.muted,
            chainEnabled = enabled,
            presetId = resolvedPreset,
            parameters = parameters.normalized(),
            userPresets = cleanUsers,
            syncOffsetMs = syncOffsetMs.coerceIn(0, MAX_SYNC_OFFSET_MS),
            busMix = cleanMix,
            busPresetId = resolvedBusPreset,
            userBusPresets = cleanBusUsers,
        )
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 3
        const val MAX_USER_PRESETS = 8
        const val MAX_USER_BUS_PRESETS = 8
        const val MAX_SYNC_OFFSET_MS = 500
    }
}

enum class AudioChainPresetId(val key: String) {
    OFF("OFF"),
    QUIET_ROOM("QUIET_ROOM"),
    OUTDOORS_WIND("OUTDOORS_WIND"),
    LOUD_CROWD("LOUD_CROWD"),
    CUSTOM("CUSTOM"),
    ;

    val parameters: AudioChainParameters
        get() = when (this) {
            OFF, CUSTOM -> AudioChainParameters()
            QUIET_ROOM -> AudioChainParameters()
            OUTDOORS_WIND -> AudioChainParameters(
                gate = NoiseGateSettings(
                    enabled = true,
                    thresholdDb = -38f,
                    hysteresisDb = 8f,
                    attackMs = 4f,
                    holdMs = 120f,
                    releaseMs = 160f,
                    floorDb = -24f,
                ),
                agc = AgcSettings(
                    enabled = true,
                    targetDb = -18f,
                    maxBoostDb = 9f,
                    maxCutDb = 9f,
                    attackMs = 150f,
                    releaseMs = 600f,
                ),
                limiter = LimiterSettings(enabled = true, ceilingDb = -1.5f, releaseMs = 80f),
            )
            LOUD_CROWD -> AudioChainParameters(
                gate = NoiseGateSettings(enabled = false),
                agc = AgcSettings(
                    enabled = true,
                    targetDb = -18f,
                    maxBoostDb = 3f,
                    maxCutDb = 12f,
                    attackMs = 80f,
                    releaseMs = 400f,
                ),
                limiter = LimiterSettings(enabled = true, ceilingDb = -1f, releaseMs = 60f),
            )
        }

    companion object {
        fun fromKey(key: String?): AudioChainPresetId? =
            entries.firstOrNull { it.key == key?.trim() }
    }
}

/** Pure preset and document transitions shared by app and settings UI. */
object AudioChainPresets {
    const val USER_PREFIX = "user:"

    fun applySelection(document: AudioChainDocument, presetKey: String): AudioChainDocument {
        val key = presetKey.trim()
        val builtIn = AudioChainPresetId.fromKey(key)
        if (builtIn != null) {
            return when (builtIn) {
                AudioChainPresetId.OFF -> document.copy(
                    chainEnabled = false,
                    presetId = AudioChainPresetId.OFF.key,
                )
                AudioChainPresetId.CUSTOM -> document.copy(
                    chainEnabled = true,
                    presetId = AudioChainPresetId.CUSTOM.key,
                )
                else -> document.copy(
                    chainEnabled = true,
                    presetId = builtIn.key,
                    parameters = builtIn.parameters.normalized(),
                )
            }
        }
        val userId = key.removePrefix(USER_PREFIX).takeIf { key.startsWith(USER_PREFIX) } ?: key
        val user = document.userPresets.firstOrNull { it.id == userId } ?: return document
        return document.copy(
            chainEnabled = true,
            presetId = USER_PREFIX + user.id,
            parameters = user.parameters.normalized(),
        )
    }

    fun withChainEnabled(document: AudioChainDocument, enabled: Boolean): AudioChainDocument =
        if (enabled && document.presetId == AudioChainPresetId.OFF.key) {
            document.copy(
                chainEnabled = true,
                presetId = AudioChainPresetId.QUIET_ROOM.key,
                parameters = AudioChainPresetId.QUIET_ROOM.parameters.normalized(),
            )
        } else {
            document.copy(chainEnabled = enabled)
        }

    fun withParameters(
        document: AudioChainDocument,
        parameters: AudioChainParameters,
    ): AudioChainDocument = document.copy(
        chainEnabled = true,
        presetId = AudioChainPresetId.CUSTOM.key,
        parameters = parameters.normalized(),
    )

    fun upsertUserPreset(document: AudioChainDocument, preset: UserAudioPreset): AudioChainDocument {
        val clean = preset.normalized()
        if (clean.id.isBlank() || clean.name.isBlank()) return document
        val exists = document.userPresets.any { it.id == clean.id }
        if (!exists && document.userPresets.size >= AudioChainDocument.MAX_USER_PRESETS) return document
        val next = if (exists) {
            document.userPresets.map { if (it.id == clean.id) clean else it }
        } else {
            document.userPresets + clean
        }
        return document.copy(
            chainEnabled = true,
            presetId = USER_PREFIX + clean.id,
            parameters = clean.parameters,
            userPresets = next,
        )
    }

    fun deleteUserPreset(document: AudioChainDocument, id: String): AudioChainDocument {
        val next = document.userPresets.filterNot { it.id == id }
        if (next.size == document.userPresets.size) return document
        val selectedDeleted = document.presetId == USER_PREFIX + id || document.presetId == id
        return document.copy(
            userPresets = next,
            presetId = if (selectedDeleted) {
                if (document.chainEnabled) AudioChainPresetId.QUIET_ROOM.key else AudioChainPresetId.OFF.key
            } else {
                document.presetId
            },
            parameters = if (selectedDeleted) {
                if (document.chainEnabled) AudioChainPresetId.QUIET_ROOM.parameters else document.parameters
            } else {
                document.parameters
            },
        )
    }

    fun customPresetId(): String = "u" + kotlin.random.Random.nextInt(100_000, 999_999)
}

private fun Float.finiteClamp(min: Float, max: Float): Float {
    val safe = if (isFinite()) this else if (this == Float.POSITIVE_INFINITY) max else min
    return safe.coerceIn(min, max)
}

/** Formats a dB value for compact diagnostics; NaN/infinity fall back to the floor. */
fun formatDbfs(value: Float): String {
    if (!value.isFinite()) return "-120.0 dB"
    return "${(value.coerceIn(-120f, 0f) * 10f).roundToInt() / 10f} dB"
}

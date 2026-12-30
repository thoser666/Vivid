package com.vivid.core.data

/** Why the microphone chain currently passes audio through unprocessed. */
enum class MicBypassReason {
    CHAIN_DISABLED,
    NON_MIC_INPUT,
    UNSUPPORTED_SCHEMA,
    PROCESSING_ERROR,
    LEGACY_PATH,
}

/**
 * Runtime state of the microphone processing path (#483/#583). [levelDbfs] and
 * [peakHoldDbfs] are measured after mute and before gate/AGC/limiter; silent
 * input reports the floor (-120 dB).
 */
data class MicAudioState(
    val muted: Boolean = false,
    val levelDbfs: Float = -120f,
    val peakHoldDbfs: Float = -120f,
    val gateOpen: Boolean = false,
    val agcGainDb: Float = 0f,
    val limiterActive: Boolean = false,
    val bypassReason: MicBypassReason? = MicBypassReason.CHAIN_DISABLED,
)

package com.vivid.core.data

/**
 * Battery- and thermal-aware streaming profiles (#589).
 *
 * [StreamingPowerMode] is the persisted user choice. [PowerStreamingProfile] is
 * the active profile the policy computes from a [PowerSnapshot]. Manual modes
 * override the automatic policy; [StreamingPowerMode.AUTO] uses thresholds with
 * hysteresis (recovery margins and hold times) so small sensor changes do not
 * flap the profile.
 */
enum class StreamingPowerMode {
    AUTO,
    MAX_QUALITY,
    BALANCED,
    SAVER,
    ;

    val manualProfile: PowerStreamingProfile?
        get() = when (this) {
            AUTO -> null
            MAX_QUALITY -> PowerStreamingProfile.MAX_QUALITY
            BALANCED -> PowerStreamingProfile.BALANCED
            SAVER -> PowerStreamingProfile.SAVER
        }

    companion object {
        fun fromName(name: String?): StreamingPowerMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: AUTO
    }
}

/** Active profile. [rank] orders the profiles from conservative to full quality. */
enum class PowerStreamingProfile(val rank: Int, val bitratePercent: Int, val maxFpsCap: Int?) {
    SAVER(0, 40, 24),
    BALANCED(1, 70, 30),
    MAX_QUALITY(2, 100, null),
}

/** Subset of Android's `PowerManager.THERMAL_STATUS_*` values; [UNKNOWN] is a safe fallback. */
enum class ThermalLevel { UNKNOWN, NONE, LIGHT, MODERATE, SEVERE, CRITICAL, EMERGENCY, SHUTDOWN }

enum class NetworkClass { UNKNOWN, WIFI, MOBILE, OFFLINE }

/**
 * Device state used by the policy. [batteryPercent] outside 0..100 means
 * unknown. Unknown thermal status and network type never lower the profile.
 */
data class PowerSnapshot(
    val batteryPercent: Int = UNKNOWN_BATTERY,
    val charging: Boolean = false,
    val thermal: ThermalLevel = ThermalLevel.UNKNOWN,
    val network: NetworkClass = NetworkClass.UNKNOWN,
) {
    val hasBattery: Boolean get() = batteryPercent in 0..100

    companion object {
        const val UNKNOWN_BATTERY = -1
        fun unknown() = PowerSnapshot()
    }
}

/** Effective caps for one start or live update. Never exceeds the configured values. */
data class PowerCaps(val maxBitrateKbps: Int, val maxFps: Int)

enum class PowerProfileReason {
    MANUAL,
    HEALTHY,
    LOW_BATTERY,
    CRITICAL_BATTERY,
    THERMAL_WARM,
    THERMAL_HOT,
    MOBILE_NETWORK,
}

data class PowerProfileDecision(
    val mode: StreamingPowerMode,
    val profile: PowerStreamingProfile,
    val reason: PowerProfileReason,
    val caps: PowerCaps,
    /** True when this evaluation selected a different profile than the previous one. */
    val changed: Boolean,
)

/** Caps for [profile] relative to the streamer's configured maximum. */
fun powerCapsFor(
    profile: PowerStreamingProfile,
    configuredBitrateKbps: Int,
    configuredFps: Int,
): PowerCaps {
    val bitrate = configuredBitrateKbps.coerceAtLeast(PowerProfilePolicy.MIN_BITRATE_KBPS)
    val fps = configuredFps.coerceAtLeast(1)
    val scaled = (bitrate * profile.bitratePercent / 100).coerceAtLeast(PowerProfilePolicy.MIN_BITRATE_KBPS)
    val cappedBitrate = minOf(bitrate, scaled)
    val cappedFps = minOf(fps, profile.maxFpsCap ?: fps)
    return PowerCaps(maxBitrateKbps = cappedBitrate, maxFps = cappedFps)
}

/**
 * Pure policy: maps [PowerSnapshot] and mode to a profile with caps.
 * All methods are synchronous and single-threaded; pass a monotonic time source.
 */
class PowerProfilePolicy(
    private val downgradeHoldMs: Long = DOWNGRADE_HOLD_MS,
    private val upgradeHoldMs: Long = UPGRADE_HOLD_MS,
) {
    var activeProfile: PowerStreamingProfile? = null
        private set

    private var lastReason: PowerProfileReason = PowerProfileReason.HEALTHY
    private var pendingProfile: PowerStreamingProfile? = null
    private var pendingSinceMs: Long = 0L
    private var lastEvaluationMs: Long = Long.MIN_VALUE

    /** Drops hysteresis state; the next evaluation selects immediately. */
    fun reset() {
        activeProfile = null
        lastReason = PowerProfileReason.HEALTHY
        pendingProfile = null
        pendingSinceMs = 0L
        lastEvaluationMs = Long.MIN_VALUE
    }

    fun evaluate(
        mode: StreamingPowerMode,
        snapshot: PowerSnapshot,
        nowMs: Long,
        configuredBitrateKbps: Int,
        configuredFps: Int,
    ): PowerProfileDecision {
        if (nowMs < lastEvaluationMs) {
            pendingProfile = null
            pendingSinceMs = 0L
        }
        lastEvaluationMs = nowMs
        val previous = activeProfile

        val manual = mode.manualProfile
        if (manual != null) {
            val profile = manual
            val reason = PowerProfileReason.MANUAL
            val changed = previous != profile
            activeProfile = profile
            lastReason = reason
            pendingProfile = null
            return decision(mode, profile, reason, configuredBitrateKbps, configuredFps, changed)
        }

        val raw = rawProfile(snapshot)
        if (previous == null) {
            activeProfile = raw
            lastReason = rawReason(raw, snapshot)
            pendingProfile = null
            return decision(mode, raw, lastReason, configuredBitrateKbps, configuredFps, changed = true)
        }

        if (raw == previous) {
            pendingProfile = null
            lastReason = rawReason(previous, snapshot)
            return decision(mode, previous, lastReason, configuredBitrateKbps, configuredFps, changed = false)
        }

        val upgrade = raw.rank > previous.rank
        if (upgrade && !recovered(previous, snapshot)) {
            pendingProfile = null
            return decision(mode, previous, lastReason, configuredBitrateKbps, configuredFps, changed = false)
        }

        if (pendingProfile != raw) {
            pendingProfile = raw
            pendingSinceMs = nowMs
            return decision(mode, previous, lastReason, configuredBitrateKbps, configuredFps, changed = false)
        }
        val holdMs = if (upgrade) upgradeHoldMs else downgradeHoldMs
        if (nowMs - pendingSinceMs < holdMs) {
            return decision(mode, previous, lastReason, configuredBitrateKbps, configuredFps, changed = false)
        }
        activeProfile = raw
        lastReason = rawReason(raw, snapshot)
        pendingProfile = null
        pendingSinceMs = 0L
        return decision(mode, raw, lastReason, configuredBitrateKbps, configuredFps, changed = true)
    }

    private fun decision(
        mode: StreamingPowerMode,
        profile: PowerStreamingProfile,
        reason: PowerProfileReason,
        configuredBitrateKbps: Int,
        configuredFps: Int,
        changed: Boolean,
    ) = PowerProfileDecision(
        mode = mode,
        profile = profile,
        reason = reason,
        caps = powerCapsFor(profile, configuredBitrateKbps, configuredFps),
        changed = changed,
    )

    private fun rawProfile(snapshot: PowerSnapshot): PowerStreamingProfile {
        val thermalHot = snapshot.thermal in THERMAL_HOT
        val thermalWarm = snapshot.thermal == ThermalLevel.MODERATE
        val batteryLow = snapshot.hasBattery && !snapshot.charging
        val saver = (batteryLow && snapshot.batteryPercent <= SAVER_BATTERY_ENTER) || thermalHot
        if (saver) return PowerStreamingProfile.SAVER
        val balanced = (batteryLow && snapshot.batteryPercent <= BALANCED_BATTERY_ENTER) ||
            thermalWarm || snapshot.network == NetworkClass.MOBILE
        return if (balanced) PowerStreamingProfile.BALANCED else PowerStreamingProfile.MAX_QUALITY
    }

    /** Recovery margins: leaving a lower profile needs better values than entering it. */
    private fun recovered(previous: PowerStreamingProfile, snapshot: PowerSnapshot): Boolean {
        val batteryMargin = when (previous) {
            PowerStreamingProfile.SAVER -> SAVER_BATTERY_EXIT
            PowerStreamingProfile.BALANCED -> BALANCED_BATTERY_EXIT
            PowerStreamingProfile.MAX_QUALITY -> 0
        }
        val batteryOk = snapshot.charging || !snapshot.hasBattery || snapshot.batteryPercent >= batteryMargin
        val thermalOk = when (previous) {
            PowerStreamingProfile.SAVER -> snapshot.thermal !in THERMAL_HOT
            PowerStreamingProfile.BALANCED -> snapshot.thermal !in THERMAL_WARM_OR_HOT
            PowerStreamingProfile.MAX_QUALITY -> true
        }
        return batteryOk && thermalOk
    }

    private fun rawReason(profile: PowerStreamingProfile, snapshot: PowerSnapshot): PowerProfileReason {
        val thermalHot = snapshot.thermal in THERMAL_HOT
        val thermalWarm = snapshot.thermal == ThermalLevel.MODERATE
        val batteryLow = snapshot.hasBattery && !snapshot.charging
        return when (profile) {
            PowerStreamingProfile.MAX_QUALITY -> PowerProfileReason.HEALTHY
            PowerStreamingProfile.BALANCED -> when {
                thermalWarm -> PowerProfileReason.THERMAL_WARM
                batteryLow && snapshot.batteryPercent <= BALANCED_BATTERY_ENTER -> PowerProfileReason.LOW_BATTERY
                snapshot.network == NetworkClass.MOBILE -> PowerProfileReason.MOBILE_NETWORK
                else -> PowerProfileReason.HEALTHY
            }
            PowerStreamingProfile.SAVER -> when {
                thermalHot -> PowerProfileReason.THERMAL_HOT
                batteryLow && snapshot.batteryPercent <= SAVER_BATTERY_ENTER -> PowerProfileReason.CRITICAL_BATTERY
                else -> PowerProfileReason.LOW_BATTERY
            }
        }
    }

    companion object {
        const val MIN_BITRATE_KBPS = 1_000
        const val SAVER_BATTERY_ENTER = 20
        const val SAVER_BATTERY_EXIT = 28
        const val BALANCED_BATTERY_ENTER = 45
        const val BALANCED_BATTERY_EXIT = 52
        val THERMAL_HOT = setOf(
            ThermalLevel.SEVERE,
            ThermalLevel.CRITICAL,
            ThermalLevel.EMERGENCY,
            ThermalLevel.SHUTDOWN,
        )
        val THERMAL_WARM_OR_HOT = THERMAL_HOT + ThermalLevel.MODERATE
        const val DOWNGRADE_HOLD_MS = 5_000L
        const val UPGRADE_HOLD_MS = 30_000L
    }
}

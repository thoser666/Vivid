package com.vivid.feature.streaming.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.vivid.core.data.PowerProfileDecision
import com.vivid.core.data.PowerProfileReason
import com.vivid.core.data.PowerStreamingProfile
import com.vivid.core.ui.theme.VividSpacing
import com.vivid.feature.streaming.R

/** Compact status chip: active battery/thermal profile, its reason, and the caps. */
@Composable
internal fun PowerProfileBadge(decision: PowerProfileDecision?, modifier: Modifier = Modifier) {
    if (decision == null) return
    val profile = stringResource(
        when (decision.profile) {
            PowerStreamingProfile.MAX_QUALITY -> R.string.streaming_power_max_quality
            PowerStreamingProfile.BALANCED -> R.string.streaming_power_balanced
            PowerStreamingProfile.SAVER -> R.string.streaming_power_saver
        },
    )
    val reason = stringResource(
        when (decision.reason) {
            PowerProfileReason.MANUAL -> R.string.streaming_power_reason_manual
            PowerProfileReason.HEALTHY -> R.string.streaming_power_reason_healthy
            PowerProfileReason.LOW_BATTERY -> R.string.streaming_power_reason_low_battery
            PowerProfileReason.CRITICAL_BATTERY -> R.string.streaming_power_reason_critical_battery
            PowerProfileReason.THERMAL_WARM -> R.string.streaming_power_reason_thermal_warm
            PowerProfileReason.THERMAL_HOT -> R.string.streaming_power_reason_thermal_hot
            PowerProfileReason.MOBILE_NETWORK -> R.string.streaming_power_reason_mobile_network
        },
    )
    Surface(
        modifier = modifier.testTag("power_profile_badge"),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = VividSpacing.x3, vertical = VividSpacing.x1),
            horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.streaming_power_profile, profile, reason),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.testTag("power_profile_label"),
            )
            Text(
                text = stringResource(
                    R.string.streaming_power_caps,
                    decision.caps.maxBitrateKbps,
                    decision.caps.maxFps,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("power_profile_caps"),
            )
        }
    }
}

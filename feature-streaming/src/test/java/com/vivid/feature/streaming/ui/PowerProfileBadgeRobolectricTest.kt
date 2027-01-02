package com.vivid.feature.streaming.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.vivid.core.data.PowerCaps
import com.vivid.core.data.PowerProfileDecision
import com.vivid.core.data.PowerProfileReason
import com.vivid.core.data.PowerStreamingProfile
import com.vivid.core.data.StreamingPowerMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PowerProfileBadgeRobolectricTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun `badge shows the active profile reason and caps`() {
        composeRule.setContent {
            MaterialTheme {
                PowerProfileBadge(
                    PowerProfileDecision(
                        mode = StreamingPowerMode.AUTO,
                        profile = PowerStreamingProfile.BALANCED,
                        reason = PowerProfileReason.LOW_BATTERY,
                        caps = PowerCaps(maxBitrateKbps = 4_200, maxFps = 30),
                        changed = false,
                    ),
                )
            }
        }
        composeRule.onNodeWithTag("power_profile_badge").assertIsDisplayed()
        composeRule.onNodeWithText("Balanced · Battery low").assertIsDisplayed()
        composeRule.onNodeWithText("max. 4200 kbit/s · 30 FPS").assertIsDisplayed()
    }

    @Test fun `no badge without a profile decision`() {
        composeRule.setContent { MaterialTheme { PowerProfileBadge(null) } }
        composeRule.onNodeWithTag("power_profile_badge").assertDoesNotExist()
    }
}

package com.vivid.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamPowerProfileTest {

    private val healthy = PowerSnapshot(90, charging = false, thermal = ThermalLevel.NONE, network = NetworkClass.WIFI)

    private fun PowerProfilePolicy.eval(
        mode: StreamingPowerMode = StreamingPowerMode.AUTO,
        snapshot: PowerSnapshot = healthy,
        now: Long = 0L,
        bitrate: Int = 6_000,
        fps: Int = 30,
    ) = evaluate(mode, snapshot, now, bitrate, fps)

    @Test
    fun `caps scale bitrate and frame rate and never exceed configured maximum`() {
        assertEquals(PowerCaps(6_000, 30), powerCapsFor(PowerStreamingProfile.MAX_QUALITY, 6_000, 30))
        assertEquals(PowerCaps(4_200, 30), powerCapsFor(PowerStreamingProfile.BALANCED, 6_000, 30))
        assertEquals(PowerCaps(2_400, 24), powerCapsFor(PowerStreamingProfile.SAVER, 6_000, 30))
        assertEquals(PowerCaps(1_000, 24), powerCapsFor(PowerStreamingProfile.SAVER, 2_000, 30))
        // A configured fps below a profile cap is kept; 60 fps is capped down.
        assertEquals(PowerCaps(4_200, 30), powerCapsFor(PowerStreamingProfile.BALANCED, 6_000, 60))
        assertEquals(PowerCaps(4_200, 24), powerCapsFor(PowerStreamingProfile.BALANCED, 6_000, 24))
        assertEquals(PowerCaps(9_600, 60), powerCapsFor(PowerStreamingProfile.MAX_QUALITY, 9_600, 60))
        assertTrue(powerCapsFor(PowerStreamingProfile.BALANCED, 6_000, 30).maxBitrateKbps <= 6_000)
    }

    @Test
    fun `auto picks max quality on a healthy wifi phone`() {
        val decision = PowerProfilePolicy().eval(snapshot = healthy)
        assertEquals(PowerStreamingProfile.MAX_QUALITY, decision.profile)
        assertEquals(PowerProfileReason.HEALTHY, decision.reason)
        assertEquals(StreamingPowerMode.AUTO, decision.mode)
        assertTrue(decision.changed)
    }

    @Test
    fun `battery thresholds treat charging as healthy and keep exact boundaries`() {
        val at46 = PowerProfilePolicy().eval(snapshot = healthy.copy(batteryPercent = 46))
        assertEquals(PowerStreamingProfile.MAX_QUALITY, at46.profile)

        val at45 = PowerProfilePolicy().eval(snapshot = healthy.copy(batteryPercent = 45))
        assertEquals(PowerStreamingProfile.BALANCED, at45.profile)
        assertEquals(PowerProfileReason.LOW_BATTERY, at45.reason)

        val at21 = PowerProfilePolicy().eval(snapshot = healthy.copy(batteryPercent = 21))
        assertEquals(PowerStreamingProfile.BALANCED, at21.profile)

        val at20 = PowerProfilePolicy().eval(snapshot = healthy.copy(batteryPercent = 20))
        assertEquals(PowerStreamingProfile.SAVER, at20.profile)
        assertEquals(PowerProfileReason.CRITICAL_BATTERY, at20.reason)

        val charging = PowerProfilePolicy().eval(snapshot = healthy.copy(batteryPercent = 5, charging = true))
        assertEquals(PowerStreamingProfile.MAX_QUALITY, charging.profile)
    }

    @Test
    fun `thermal levels and unknown states map safely`() {
        val light = PowerProfilePolicy().eval(snapshot = healthy.copy(thermal = ThermalLevel.LIGHT))
        assertEquals(PowerStreamingProfile.MAX_QUALITY, light.profile)

        val moderate = PowerProfilePolicy().eval(snapshot = healthy.copy(thermal = ThermalLevel.MODERATE))
        assertEquals(PowerStreamingProfile.BALANCED, moderate.profile)
        assertEquals(PowerProfileReason.THERMAL_WARM, moderate.reason)

        listOf(ThermalLevel.SEVERE, ThermalLevel.CRITICAL, ThermalLevel.EMERGENCY, ThermalLevel.SHUTDOWN).forEach {
            val hot = PowerProfilePolicy().eval(snapshot = healthy.copy(thermal = it))
            assertEquals("thermal=$it", PowerStreamingProfile.SAVER, hot.profile)
            assertEquals(PowerProfileReason.THERMAL_HOT, hot.reason)
        }

        val unknown = PowerProfilePolicy().eval(snapshot = PowerSnapshot.unknown())
        assertEquals(PowerStreamingProfile.MAX_QUALITY, unknown.profile)
    }

    @Test
    fun `mobile network selects balanced`() {
        val mobile = PowerProfilePolicy().eval(snapshot = healthy.copy(network = NetworkClass.MOBILE))
        assertEquals(PowerStreamingProfile.BALANCED, mobile.profile)
        assertEquals(PowerProfileReason.MOBILE_NETWORK, mobile.reason)
        // Offline/unknown do not lower the profile by themselves.
        assertEquals(PowerStreamingProfile.MAX_QUALITY, PowerProfilePolicy().eval(snapshot = healthy.copy(network = NetworkClass.OFFLINE)).profile)
        assertEquals(PowerStreamingProfile.MAX_QUALITY, PowerProfilePolicy().eval(snapshot = healthy.copy(network = NetworkClass.UNKNOWN)).profile)
    }

    @Test
    fun `saver recovery needs battery margin and upgrade hold time`() {
        val policy = PowerProfilePolicy()
        val saver = policy.eval(snapshot = healthy.copy(batteryPercent = 15), now = 0)
        assertEquals(PowerStreamingProfile.SAVER, saver.profile)

        // 27 % is below the recovery margin (28 %) and must not even start a pending upgrade.
        val belowMargin = policy.eval(snapshot = healthy.copy(batteryPercent = 27), now = 10_000)
        assertEquals(PowerStreamingProfile.SAVER, belowMargin.profile)

        // 28 % starts the upgrade timer; the profile stays until the hold time elapsed.
        val pending = policy.eval(snapshot = healthy.copy(batteryPercent = 28), now = 20_000)
        assertEquals(PowerStreamingProfile.SAVER, pending.profile)
        val stillPending = policy.eval(snapshot = healthy.copy(batteryPercent = 28), now = 49_999)
        assertEquals(PowerStreamingProfile.SAVER, stillPending.profile)
        val upgraded = policy.eval(snapshot = healthy.copy(batteryPercent = 28), now = 50_000)
        assertEquals(PowerStreamingProfile.BALANCED, upgraded.profile)
        assertTrue(upgraded.changed)
    }

    @Test
    fun `noisy battery around the saver threshold does not flap`() {
        val policy = PowerProfilePolicy()
        assertEquals(PowerStreamingProfile.SAVER, policy.eval(snapshot = healthy.copy(batteryPercent = 20), now = 0).profile)
        var now = 1_000L
        repeat(20) {
            now += 1_000
            val snap = healthy.copy(batteryPercent = if (it % 2 == 0) 27 else 20)
            assertEquals(PowerStreamingProfile.SAVER, policy.eval(snapshot = snap, now = now).profile)
        }
    }

    @Test
    fun `charging leaves saver after the upgrade hold`() {
        val policy = PowerProfilePolicy()
        assertEquals(PowerStreamingProfile.SAVER, policy.eval(snapshot = healthy.copy(batteryPercent = 10), now = 0).profile)
        assertEquals(PowerStreamingProfile.SAVER, policy.eval(snapshot = healthy.copy(batteryPercent = 10, charging = true), now = 5_000).profile)
        val upgraded = policy.eval(snapshot = healthy.copy(batteryPercent = 10, charging = true), now = 35_000)
        assertEquals(PowerStreamingProfile.MAX_QUALITY, upgraded.profile)
    }

    @Test
    fun `downgrade waits for the shorter hold time`() {
        val policy = PowerProfilePolicy()
        assertEquals(PowerStreamingProfile.MAX_QUALITY, policy.eval(snapshot = healthy, now = 0).profile)
        val pending = policy.eval(snapshot = healthy.copy(batteryPercent = 10), now = 10_000)
        assertEquals(PowerStreamingProfile.MAX_QUALITY, pending.profile)
        val early = policy.eval(snapshot = healthy.copy(batteryPercent = 10), now = 14_999)
        assertEquals(PowerStreamingProfile.MAX_QUALITY, early.profile)
        val downgraded = policy.eval(snapshot = healthy.copy(batteryPercent = 10), now = 15_000)
        assertEquals(PowerStreamingProfile.SAVER, downgraded.profile)
        assertEquals(PowerProfileReason.CRITICAL_BATTERY, downgraded.reason)
    }

    @Test
    fun `thermal recovery from saver needs a non-hot sensor`() {
        val policy = PowerProfilePolicy()
        assertEquals(PowerStreamingProfile.SAVER, policy.eval(snapshot = healthy.copy(thermal = ThermalLevel.SEVERE), now = 0).profile)
        // Still hot -> no upgrade even after the hold time.
        assertEquals(PowerStreamingProfile.SAVER, policy.eval(snapshot = healthy.copy(thermal = ThermalLevel.SEVERE), now = 60_000).profile)
        // Moderate is no longer hot; the upgrade hold starts now.
        assertEquals(PowerStreamingProfile.SAVER, policy.eval(snapshot = healthy.copy(thermal = ThermalLevel.MODERATE), now = 61_000).profile)
        val upgraded = policy.eval(snapshot = healthy.copy(thermal = ThermalLevel.MODERATE), now = 91_000)
        assertEquals(PowerStreamingProfile.BALANCED, upgraded.profile)
        assertEquals(PowerProfileReason.THERMAL_WARM, upgraded.reason)
    }

    @Test
    fun `manual modes override the automatic policy`() {
        val policy = PowerProfilePolicy()
        val saver = policy.eval(mode = StreamingPowerMode.SAVER, snapshot = healthy)
        assertEquals(PowerStreamingProfile.SAVER, saver.profile)
        assertEquals(PowerProfileReason.MANUAL, saver.reason)
        assertEquals(2_400, saver.caps.maxBitrateKbps)

        val balanced = policy.eval(mode = StreamingPowerMode.BALANCED, snapshot = healthy.copy(batteryPercent = 5))
        assertEquals(PowerStreamingProfile.BALANCED, balanced.profile)
        assertEquals(PowerProfileReason.MANUAL, balanced.reason)

        val max = policy.eval(mode = StreamingPowerMode.MAX_QUALITY, snapshot = healthy.copy(thermal = ThermalLevel.CRITICAL))
        assertEquals(PowerStreamingProfile.MAX_QUALITY, max.profile)
        assertEquals(PowerProfileReason.MANUAL, max.reason)
        assertEquals(6_000, max.caps.maxBitrateKbps)
    }

    @Test
    fun `reset lets auto select immediately again`() {
        val policy = PowerProfilePolicy()
        assertEquals(PowerStreamingProfile.SAVER, policy.eval(snapshot = healthy.copy(batteryPercent = 10), now = 0).profile)
        policy.reset()
        val decision = policy.eval(snapshot = healthy, now = 1_000)
        assertEquals(PowerStreamingProfile.MAX_QUALITY, decision.profile)
        assertTrue(decision.changed)
    }

    @Test
    fun `time going backwards resets pending timers without crashing`() {
        val policy = PowerProfilePolicy()
        policy.eval(snapshot = healthy, now = 100_000)
        policy.eval(snapshot = healthy.copy(batteryPercent = 10), now = 101_000)
        val decision = policy.eval(snapshot = healthy.copy(batteryPercent = 10), now = 500)
        assertEquals(PowerStreamingProfile.MAX_QUALITY, decision.profile)
    }
}

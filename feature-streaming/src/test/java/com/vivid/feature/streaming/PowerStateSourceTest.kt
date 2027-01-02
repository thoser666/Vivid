package com.vivid.feature.streaming

import com.vivid.core.data.NetworkClass
import com.vivid.core.data.ThermalLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PowerStateSourceTest {

    @Test
    fun `android thermal status maps to the pure levels and unknown values fall back`() {
        assertEquals(ThermalLevel.NONE, mapThermalStatus(0))
        assertEquals(ThermalLevel.LIGHT, mapThermalStatus(1))
        assertEquals(ThermalLevel.MODERATE, mapThermalStatus(2))
        assertEquals(ThermalLevel.SEVERE, mapThermalStatus(3))
        assertEquals(ThermalLevel.CRITICAL, mapThermalStatus(4))
        assertEquals(ThermalLevel.EMERGENCY, mapThermalStatus(5))
        assertEquals(ThermalLevel.SHUTDOWN, mapThermalStatus(6))
        assertEquals(ThermalLevel.UNKNOWN, mapThermalStatus(-1))
        assertEquals(ThermalLevel.UNKNOWN, mapThermalStatus(99))
    }

    @Test
    fun `network class prefers wifi over mobile`() {
        assertEquals(NetworkClass.WIFI, classifyNetwork(hasWifi = true, hasMobile = true))
        assertEquals(NetworkClass.WIFI, classifyNetwork(hasWifi = true, hasMobile = false))
        assertEquals(NetworkClass.MOBILE, classifyNetwork(hasWifi = false, hasMobile = true))
        assertEquals(NetworkClass.OFFLINE, classifyNetwork(hasWifi = false, hasMobile = false))
    }
}

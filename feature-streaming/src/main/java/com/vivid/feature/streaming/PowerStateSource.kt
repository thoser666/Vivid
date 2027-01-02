package com.vivid.feature.streaming

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.vivid.core.data.NetworkClass
import com.vivid.core.data.PowerSnapshot
import com.vivid.core.data.ThermalLevel

/** Pure mapping for Android's `PowerManager.THERMAL_STATUS_*` values (API 29+). */
internal fun mapThermalStatus(status: Int): ThermalLevel = when (status) {
    PowerManager.THERMAL_STATUS_NONE -> ThermalLevel.NONE
    PowerManager.THERMAL_STATUS_LIGHT -> ThermalLevel.LIGHT
    PowerManager.THERMAL_STATUS_MODERATE -> ThermalLevel.MODERATE
    PowerManager.THERMAL_STATUS_SEVERE -> ThermalLevel.SEVERE
    PowerManager.THERMAL_STATUS_CRITICAL -> ThermalLevel.CRITICAL
    PowerManager.THERMAL_STATUS_EMERGENCY -> ThermalLevel.EMERGENCY
    PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalLevel.SHUTDOWN
    else -> ThermalLevel.UNKNOWN
}

internal fun classifyNetwork(hasWifi: Boolean, hasMobile: Boolean): NetworkClass = when {
    hasWifi -> NetworkClass.WIFI
    hasMobile -> NetworkClass.MOBILE
    else -> NetworkClass.OFFLINE
}

/**
 * Reads battery, charging state, Android thermal status and active network.
 * Every lookup is defensive: a missing system service or an unsupported API
 * level yields unknown values and never lowers the profile.
 */
internal object AndroidPowerState {
    fun read(context: Context): PowerSnapshot = runCatching {
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val percent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.takeIf { it in 0..100 } ?: PowerSnapshot.UNKNOWN_BATTERY
        val charging = battery?.isCharging ?: false
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            power?.let { mapThermalStatus(it.currentThermalStatus) } ?: ThermalLevel.UNKNOWN
        } else {
            ThermalLevel.UNKNOWN
        }
        val network = readNetwork(context)
        PowerSnapshot(percent, charging, thermal, network)
    }.getOrDefault(PowerSnapshot.unknown())

    private fun readNetwork(context: Context): NetworkClass {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkClass.UNKNOWN
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return NetworkClass.OFFLINE
        return classifyNetwork(
            hasWifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            hasMobile = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
        )
    }
}

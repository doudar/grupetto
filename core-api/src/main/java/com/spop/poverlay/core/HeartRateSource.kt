package com.spop.poverlay.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Headless heart-rate source and inbound watch-HR sink shared between sensor and bridge modules.
 */
interface HeartRateSource {
    val heartRate: StateFlow<Int?>
    val hasConnectedDevice: StateFlow<Boolean>

    fun onExternalHeartRate(address: String, name: String?, bpm: Int)
    fun onExternalHeartRateDisconnected(address: String)

    companion object {
        val Empty: HeartRateSource = object : HeartRateSource {
            override val heartRate: StateFlow<Int?> = MutableStateFlow(null)
            override val hasConnectedDevice: StateFlow<Boolean> = MutableStateFlow(false)
            override fun onExternalHeartRate(address: String, name: String?, bpm: Int) = Unit
            override fun onExternalHeartRateDisconnected(address: String) = Unit
        }
    }
}

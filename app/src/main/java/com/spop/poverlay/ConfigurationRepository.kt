package com.spop.poverlay

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.spop.poverlay.control.ManualSimulationGuidance
import com.spop.poverlay.control.OfflineSimulationParameters
import com.spop.poverlay.overlay.OverlayLocation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun SharedPreferences.readOfflineSimulationParameters(): OfflineSimulationParameters {
    val defaults = OfflineSimulationParameters()
    return OfflineSimulationParameters(
        grade = getFloat(ConfigurationRepository.Preferences.OfflineSimulationGrade.key, defaults.grade),
        windMps = getFloat(ConfigurationRepository.Preferences.OfflineSimulationWind.key, defaults.windMps),
        rollingResistance = getFloat(ConfigurationRepository.Preferences.OfflineSimulationRolling.key, defaults.rollingResistance),
        dragArea = getFloat(ConfigurationRepository.Preferences.OfflineSimulationDragArea.key, defaults.dragArea),
        airDensity = getFloat(ConfigurationRepository.Preferences.OfflineSimulationAirDensity.key, defaults.airDensity),
        drivetrainEfficiency = getFloat(ConfigurationRepository.Preferences.OfflineSimulationEfficiency.key, defaults.drivetrainEfficiency),
        gravity = getFloat(ConfigurationRepository.Preferences.OfflineSimulationGravity.key, defaults.gravity),
    ).takeIf { it.isValid } ?: defaults
}

class ConfigurationRepository(context: Context, lifecycleOwner: LifecycleOwner, preferencesName: String = SharedPrefsName) : AutoCloseable {

    private val appContext: Context by lazy { runCatching { context.applicationContext }.getOrNull() ?: context }

    enum class Preferences(val key: String) {
        ShowTimerWhenMinimized("showTimerWhenMinimized"),
        ShowShifters("showShifters"),
        ShifterInset("shifterInset"),
        FtpWatts("ftpWatts"),
        ManualSimulationGuidance("manualSimulationGuidance"),
        ManualSimulationBaseline("manualSimulationBaseline"),
        ManualSimulationShowSpeed("manualSimulationShowSpeed"),
        ManualSimulationUseFlatRoad("manualSimulationUseFlatRoad"),
        OfflineSimulationGrade("offlineSimulationGrade"),
        OfflineSimulationWind("offlineSimulationWind"),
        OfflineSimulationRolling("offlineSimulationRolling"),
        OfflineSimulationDragArea("offlineSimulationDragArea"),
        OfflineSimulationAirDensity("offlineSimulationAirDensity"),
        OfflineSimulationEfficiency("offlineSimulationEfficiency"),
        OfflineSimulationGravity("offlineSimulationGravity"),
        ManualSimulationMassKg("manualSimulationMassKg"),
        ShowPowerZonesWhenExpanded("showPowerZonesWhenExpanded"),
        BleTxEnabled("bleTxEnabled"),
        DirConEnabled("dirConEnabled"),
        BleFtmsDeviceName("bleFtmsDeviceName"),
        OverlayHorizontalOffset("overlayHorizontalOffset"),
        OverlayLocation("overlayLocation"),
        OverlaySideOffset("overlaySideOffset"),
        OverlayMinimized("overlayMinimized"),
        AntPlusTxEnabled("antPlusTxEnabled"),
        AutoStartOnBoot("autoStartOnBoot"),
        SerialNumber("serialNumber")
    }

    companion object {
        const val SharedPrefsName = "configuration"
        // This workaround is required since SharedPreferences
        // only stores weak references to objects
        val SharedPreferenceListeners =
            mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    }

    private val mutableShowTimerWhenMinimized = MutableStateFlow(true)
    private val mutableOverlayMinimized = MutableStateFlow(false)
    val overlayMinimized = mutableOverlayMinimized.asStateFlow()
    /** What the overlay shows; see [OverlayItem]. */
    val overlayItems = MutableStateFlow(OverlayItem.defaults)
    val showShifters = MutableStateFlow(true)
    val shifterInset = MutableStateFlow(0f)
    private val mutableFtpWatts = MutableStateFlow<Int?>(null)
    val ftpWatts = mutableFtpWatts.asStateFlow()
    private val mutableManualSimulationGuidanceEnabled = MutableStateFlow(false)
    val manualSimulationGuidanceEnabled = mutableManualSimulationGuidanceEnabled.asStateFlow()
    private val mutableManualSimulationBaseline = MutableStateFlow(ManualSimulationGuidance.DEFAULT_BASELINE)
    val manualSimulationBaseline = mutableManualSimulationBaseline.asStateFlow()
    private val mutableManualSimulationShowSpeed = MutableStateFlow(true)
    val manualSimulationShowSpeed = mutableManualSimulationShowSpeed.asStateFlow()
    private val mutableManualSimulationUseFlatRoad = MutableStateFlow(false)
    val manualSimulationUseFlatRoad = mutableManualSimulationUseFlatRoad.asStateFlow()
    private val mutableOfflineSimulationParameters = MutableStateFlow(OfflineSimulationParameters())
    val offlineSimulationParameters = mutableOfflineSimulationParameters.asStateFlow()
    private val mutableManualSimulationMassKg = MutableStateFlow(ManualSimulationGuidance.DEFAULT_MASS_KG)
    val manualSimulationMassKg = mutableManualSimulationMassKg.asStateFlow()
    private val mutableShowPowerZonesWhenExpanded = MutableStateFlow(true)
    val showPowerZonesWhenExpanded = mutableShowPowerZonesWhenExpanded.asStateFlow()
    private val mutableBleTxEnabled = MutableStateFlow(true)
    private val mutableDirConEnabled = MutableStateFlow(true)
    private val mutableBleFtmsDeviceName = MutableStateFlow("Grupetto FTMS")
    private val mutableAntPlusTxEnabled = MutableStateFlow(false)
    private val mutableAutoStartOnBoot = MutableStateFlow(false)
    private val mutableSerialNumber = MutableStateFlow("")

    val showTimerWhenMinimized = mutableShowTimerWhenMinimized
    val bleTxEnabled = mutableBleTxEnabled
    val dirConEnabled = mutableDirConEnabled
    val bleFtmsDeviceName = mutableBleFtmsDeviceName
    val antPlusTxEnabled = mutableAntPlusTxEnabled
    val autoStartOnBoot = mutableAutoStartOnBoot
    val serialNumber = mutableSerialNumber

    private val sharedPreferences: SharedPreferences

    // Must be kept as reference, unowned lambda would be garbage collected
    private fun createSharedPreferencesListener() =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            updateFromSharedPrefs()
        }

    private val listener : SharedPreferences.OnSharedPreferenceChangeListener

    init {
        sharedPreferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        updateFromSharedPrefs()

        listener = createSharedPreferencesListener()
        SharedPreferenceListeners.add(listener)
        sharedPreferences.registerOnSharedPreferenceChangeListener(listener)
        lifecycleOwner.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                close()
            }
        })
    }

    fun setOverlayItem(item: OverlayItem, shown: Boolean) {
        overlayItems.value = if (shown) overlayItems.value + item else overlayItems.value - item
        sharedPreferences.edit { putBoolean(item.key, shown) }
    }

    fun setShowTimerWhenMinimized(isShown: Boolean) {
        mutableShowTimerWhenMinimized.value = isShown
        sharedPreferences.edit {
            putBoolean(Preferences.ShowTimerWhenMinimized.key, isShown)
        }
    }

    fun setShowPowerZonesWhenExpanded(shown: Boolean) {
        mutableShowPowerZonesWhenExpanded.value = shown
        sharedPreferences.edit { putBoolean(Preferences.ShowPowerZonesWhenExpanded.key, shown) }
    }

    fun setManualSimulationShowSpeed(shown: Boolean) {
        mutableManualSimulationShowSpeed.value = shown
        sharedPreferences.edit { putBoolean(Preferences.ManualSimulationShowSpeed.key, shown) }
    }

    fun setManualSimulationUseFlatRoad(enabled: Boolean) {
        mutableManualSimulationUseFlatRoad.value = enabled
        sharedPreferences.edit { putBoolean(Preferences.ManualSimulationUseFlatRoad.key, enabled) }
    }

    fun setOfflineSimulationParameters(parameters: OfflineSimulationParameters) {
        if (!parameters.isValid) return
        mutableOfflineSimulationParameters.value = parameters
        sharedPreferences.edit {
            putFloat(Preferences.OfflineSimulationGrade.key, parameters.grade)
            putFloat(Preferences.OfflineSimulationWind.key, parameters.windMps)
            putFloat(Preferences.OfflineSimulationRolling.key, parameters.rollingResistance)
            putFloat(Preferences.OfflineSimulationDragArea.key, parameters.dragArea)
            putFloat(Preferences.OfflineSimulationAirDensity.key, parameters.airDensity)
            putFloat(Preferences.OfflineSimulationEfficiency.key, parameters.drivetrainEfficiency)
            putFloat(Preferences.OfflineSimulationGravity.key, parameters.gravity)
        }
    }

    fun setManualSimulationMassKg(kg: Int) {
        val massKg = kg.coerceIn(ManualSimulationGuidance.MASS_RANGE_KG)
        mutableManualSimulationMassKg.value = massKg
        sharedPreferences.edit { putInt(Preferences.ManualSimulationMassKg.key, massKg) }
    }

    fun setManualSimulationBaseline(level: Int) {
        val baseline = level.coerceIn(0, 100)
        mutableManualSimulationBaseline.value = baseline
        sharedPreferences.edit { putInt(Preferences.ManualSimulationBaseline.key, baseline) }
    }

    fun setManualSimulationGuidanceEnabled(enabled: Boolean) {
        mutableManualSimulationGuidanceEnabled.value = enabled
        sharedPreferences.edit { putBoolean(Preferences.ManualSimulationGuidance.key, enabled) }
    }

    fun setFtpWatts(watts: Int?) {
        require(watts == null || watts > 0)
        mutableFtpWatts.value = watts
        sharedPreferences.edit {
            if (watts == null) remove(Preferences.FtpWatts.key)
            else putInt(Preferences.FtpWatts.key, watts)
        }
    }

    fun setShowShifters(shown: Boolean) {
        showShifters.value = shown
        sharedPreferences.edit { putBoolean(Preferences.ShowShifters.key, shown) }
    }

    fun setShifterInset(inset: Float) {
        val normalized = com.spop.poverlay.overlay.normalizedShifterInset(inset)
        shifterInset.value = normalized
        sharedPreferences.edit { putFloat(Preferences.ShifterInset.key, normalized) }
    }

    fun setBleTxEnabled(enabled: Boolean) {
        mutableBleTxEnabled.value = enabled
        sharedPreferences.edit {
            putBoolean(Preferences.BleTxEnabled.key, enabled)
        }
    }

    fun setDirConEnabled(enabled: Boolean) {
        mutableDirConEnabled.value = enabled
        sharedPreferences.edit {
            putBoolean(Preferences.DirConEnabled.key, enabled)
        }
    }

    fun setBleFtmsDeviceName(name: String) {
        mutableBleFtmsDeviceName.value = name
        sharedPreferences.edit {
            putString(Preferences.BleFtmsDeviceName.key, name)
        }
    }

    fun setAntPlusTxEnabled(enabled: Boolean) {
        mutableAntPlusTxEnabled.value = enabled
        sharedPreferences.edit {
            putBoolean(Preferences.AntPlusTxEnabled.key, enabled)
        }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        mutableAutoStartOnBoot.value = enabled
        sharedPreferences.edit {
            putBoolean(Preferences.AutoStartOnBoot.key, enabled)
        }
    }

    fun setSerialNumber(serial: String) {
        val normalized = serial.trim().uppercase()
        mutableSerialNumber.value = normalized
        sharedPreferences.edit {
            putString(Preferences.SerialNumber.key, normalized)
        }
    }

    val overlayHorizontalOffset: Float
        get() = sharedPreferences.getFloat(Preferences.OverlayHorizontalOffset.key, 0f)
            .takeIf { it.isFinite() } ?: 0f

    val overlayLocation: OverlayLocation
        get() = OverlayLocation.values().firstOrNull {
            it.name == sharedPreferences.getString(Preferences.OverlayLocation.key, null)
        } ?: OverlayLocation.Bottom

    /** Where a column docked at the left or right edge sits, from the screen's vertical centre (px); null until docked once. */
    val overlaySideOffset: Float?
        get() = sharedPreferences.getFloat(Preferences.OverlaySideOffset.key, Float.NaN)
            .takeIf { it.isFinite() }

    fun setOverlayPosition(horizontalOffset: Float, location: OverlayLocation, sideOffset: Float? = null) {
        sharedPreferences.edit {
            // A docked column keeps the bar's last horizontal place for when it goes back to the top or bottom.
            if (!location.isSide) putFloat(Preferences.OverlayHorizontalOffset.key, horizontalOffset)
            putString(Preferences.OverlayLocation.key, location.name)
            if (sideOffset != null) putFloat(Preferences.OverlaySideOffset.key, sideOffset)
        }
    }

    fun setOverlayMinimized(minimized: Boolean) {
        mutableOverlayMinimized.value = minimized
        sharedPreferences.edit { putBoolean(Preferences.OverlayMinimized.key, minimized) }
    }

    // A serial already stored is kept, so updating never renames the device. A new install
    // derives it from ANDROID_ID, so reinstalling the same build gives the same serial back.
    private fun generateSerialHex(): String = com.spop.poverlay.util.DeviceSerial.generate(appContext)

    private fun updateFromSharedPrefs() {
        mutableOverlayMinimized.value = sharedPreferences.getBoolean(Preferences.OverlayMinimized.key, false)
        mutableManualSimulationGuidanceEnabled.value =
            sharedPreferences.getBoolean(Preferences.ManualSimulationGuidance.key, false)
        mutableManualSimulationShowSpeed.value =
            sharedPreferences.getBoolean(Preferences.ManualSimulationShowSpeed.key, true)
        mutableManualSimulationUseFlatRoad.value =
            sharedPreferences.getBoolean(Preferences.ManualSimulationUseFlatRoad.key, false)
        mutableOfflineSimulationParameters.value = sharedPreferences.readOfflineSimulationParameters()
        mutableManualSimulationMassKg.value = sharedPreferences.getInt(
            Preferences.ManualSimulationMassKg.key, ManualSimulationGuidance.DEFAULT_MASS_KG,
        ).coerceIn(ManualSimulationGuidance.MASS_RANGE_KG)
        mutableManualSimulationBaseline.value = sharedPreferences.getInt(
            Preferences.ManualSimulationBaseline.key, ManualSimulationGuidance.DEFAULT_BASELINE,
        ).coerceIn(0, 100)
        mutableFtpWatts.value = sharedPreferences.getInt(Preferences.FtpWatts.key, 0).takeIf { it > 0 }
        mutableShowPowerZonesWhenExpanded.value =
            sharedPreferences.getBoolean(Preferences.ShowPowerZonesWhenExpanded.key, true)
        showShifters.value = sharedPreferences.getBoolean(Preferences.ShowShifters.key, true)
        shifterInset.value = com.spop.poverlay.overlay.normalizedShifterInset(
            sharedPreferences.getFloat(Preferences.ShifterInset.key, 0f))
        mutableShowTimerWhenMinimized.value =
            sharedPreferences
                .getBoolean(Preferences.ShowTimerWhenMinimized.key, true)
        overlayItems.value = OverlayItem.values()
            .filter { sharedPreferences.getBoolean(it.key, it.shownByDefault) }.toSet()

        mutableBleTxEnabled.value =
            sharedPreferences
                .getBoolean(Preferences.BleTxEnabled.key, true)

        mutableDirConEnabled.value =
            sharedPreferences
                .getBoolean(Preferences.DirConEnabled.key, true)

        mutableBleFtmsDeviceName.value =
            sharedPreferences
                .getString(Preferences.BleFtmsDeviceName.key, "Grupetto FTMS") ?: "Grupetto FTMS"

        mutableAntPlusTxEnabled.value =
            sharedPreferences
                .getBoolean(Preferences.AntPlusTxEnabled.key, false)

        mutableAutoStartOnBoot.value =
            sharedPreferences.getBoolean(Preferences.AutoStartOnBoot.key, false)

        // Ensure a serial number exists and keep it in memory
        val existingSerial = sharedPreferences.getString(Preferences.SerialNumber.key, null)
        val ensuredSerial = if (existingSerial.isNullOrEmpty()) {
            val sn = generateSerialHex()
            sharedPreferences.edit { putString(Preferences.SerialNumber.key, sn) }
            sn
        } else existingSerial
        mutableSerialNumber.value = ensuredSerial
    }

    override fun close() {
        sharedPreferences.unregisterOnSharedPreferenceChangeListener(listener)
        SharedPreferenceListeners.remove(listener)
    }
}

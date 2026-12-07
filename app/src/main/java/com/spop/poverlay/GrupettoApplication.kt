package com.spop.poverlay

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import com.spop.poverlay.antplus.AntPlusServer
import com.spop.poverlay.ble.BleServer
import com.spop.poverlay.sensor.SensorSelection
import com.spop.poverlay.sensor.interfaces.DummySensorInterface
import com.spop.poverlay.sensor.interfaces.PelotonBikePlusSensorInterface
import com.spop.poverlay.sensor.interfaces.PelotonBikeSensorInterfaceV1New
import com.spop.poverlay.sensor.interfaces.PelotonTreadSensorInterface
import com.spop.poverlay.sensor.interfaces.SensorInterface
import com.spop.poverlay.sensor.selectSensorForCurrentDevice
import com.spop.poverlay.util.readPelotonPlatform
import timber.log.Timber

class GrupettoApplication : Application() {
    val emulatedModel by lazy {
        val name = getSharedPreferences("developer", MODE_PRIVATE).getString("emulatedModel", null)
        com.spop.poverlay.sensor.interfaces.EmulatedModel.values().firstOrNull { it.name == name }
    }
    val configurationPreferencesName get() =
        if (emulatedModel == null) ConfigurationRepository.SharedPrefsName else "developer-preview-configuration"

    fun setEmulatedModel(model: com.spop.poverlay.sensor.interfaces.EmulatedModel?) {
        bikeCalibration.setEnabled(false)
        // The activity restarts the process so services and overlay share one immutable device selection.
        sensorInterface.bikeControl?.stop()
        bleServer.stop()
        bleServer.stopDirConOnly()
        antPlusServer.stop()
        powerMeterManager.stop()
        getSharedPreferences("developer", MODE_PRIVATE).edit().putString("emulatedModel", model?.name).commit()
    }
    // Use one detection result for both Bluetooth and every overlay instance.
    val sensorSelection by lazy { selectSensorForCurrentDevice(this) }
    val bikeServiceDiscovery by lazy { com.spop.poverlay.sensor.discovery.BikeServiceDiscovery(this) }
    lateinit var sensorInterface: SensorInterface
        private set

    lateinit var bleServer: BleServer
        private set

    lateinit var antPlusServer: AntPlusServer
        private set
    lateinit var powerMeterManager: com.spop.poverlay.sensor.power.PowerMeterManager
        private set
    lateinit var bikeCalibration: com.spop.poverlay.calibration.BikeCalibrationManager
        private set
    val boardCalibration by lazy { com.spop.poverlay.calibration.BoardWriteController(this, bikeCalibration) }
    val grupettoCalibration by lazy { com.spop.poverlay.calibration.GrupettoCalibrationManager(this) }
    private val sensorScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    val serialNameUpgradeNotice by lazy {
        SerialNameUpgradeNotice(getSharedPreferences("upgrade-notices", MODE_PRIVATE))
    }

    override fun onCreate() {
        super.onCreate()
        // Inspect the old preferences before the activity, overlay or BLE server can
        // generate a serial. This also keeps a boot-started upgrade notice pending.
        serialNameUpgradeNotice.initialize(
            !getSharedPreferences(ConfigurationRepository.SharedPrefsName, MODE_PRIVATE)
                .getString(ConfigurationRepository.Preferences.SerialNumber.key, null).isNullOrEmpty()
        )
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        powerMeterManager = com.spop.poverlay.sensor.power.PowerMeterManager(this)
        bikeCalibration = com.spop.poverlay.calibration.BikeCalibrationManager(this, powerMeterManager.reading,
            emulatedModel == null && bikeServiceDiscovery.selectedProfile() == null &&
                sensorSelection == SensorSelection.BikeV1 && readPelotonPlatform(this) == "v1", grupettoCalibration)
        val bike = createSensorInterface()
        sensorInterface = if (emulatedModel == null) com.spop.poverlay.sensor.power.ExternalPowerSensorInterface(
            bike, powerMeterManager.reading, sensorScope, android.os.SystemClock::elapsedRealtime
        ) else bike
        bleServer = BleServer(
            this, bluetoothManager, sensorInterface,
            manualSimulationGuidance = if (bike is PelotonBikeSensorInterfaceV1New) {
                val preferences = getSharedPreferences(configurationPreferencesName, MODE_PRIVATE)
                com.spop.poverlay.control.ManualSimulationGuidance(
                    initiallyEnabled = preferences.getBoolean(
                        ConfigurationRepository.Preferences.ManualSimulationGuidance.key, false,
                    ),
                    initialBaseline = preferences.getInt(
                        ConfigurationRepository.Preferences.ManualSimulationBaseline.key,
                        com.spop.poverlay.control.ManualSimulationGuidance.DEFAULT_BASELINE,
                    ),
                    initiallyShowSpeed = preferences.getBoolean(
                        ConfigurationRepository.Preferences.ManualSimulationShowSpeed.key, true,
                    ),
                    initiallyUseFlatRoad = preferences.getBoolean(
                        ConfigurationRepository.Preferences.ManualSimulationUseFlatRoad.key, false,
                    ),
                    initialOfflineParameters = preferences.readOfflineSimulationParameters(),
                    initialMassKg = preferences.getInt(
                        ConfigurationRepository.Preferences.ManualSimulationMassKg.key,
                        com.spop.poverlay.control.ManualSimulationGuidance.DEFAULT_MASS_KG,
                    ),
                )
            } else null,
        )
        // The native control interface supports both Titan and G700. Only Bike+ advertises FE-C.
        val trainer = bike.bikeControl.takeIf {
            bike is PelotonBikePlusSensorInterface && !com.spop.poverlay.util.isG700CrossTrainerModel(Build.MODEL)
        }
        antPlusServer = AntPlusServer(this, sensorInterface, fitnessControl = trainer)
    }

    private fun createSensorInterface(): SensorInterface {
        emulatedModel?.let { return com.spop.poverlay.sensor.interfaces.EmulatedSensorInterface(it) }
        bikeServiceDiscovery.selectedProfile()?.let { profile ->
            return com.spop.poverlay.sensor.discovery.DiscoveredBikeSensorInterface(this, profile,
                bikeServiceDiscovery::connectionStatus)
        }
        // Detection is synchronous and reads Settings.Global["peloton_platform"], the
        // value affernetservice writes from the mainboard USB VID/PID ("prism" = Tread,
        // "titan" = Bike+, "caesar" = Row). The tablet model string is NOT usable: Bike+,
        // Tread and Row all ship the Topaz tablet and report PLTN-TTR01. deviceType — and
        // thus the FTMS characteristic BleServer builds at start() — is therefore correct
        // and race-free from the first launch, with zero delay in Application.onCreate.
        // A bind-probe was also unreliable: AffernetService returns a non-null
        // ITreadInterface binder on a bike too.
        val selection = sensorSelection
        // Logged so device routing can be confirmed on hardware without starting the
        // overlay, and so a bug report from an unknown machine identifies itself.
        Timber.i(
            "Device detection: model=%s platform=%s -> %s",
            Build.MODEL, readPelotonPlatform(this), selection
        )
        return when (selection) {
            SensorSelection.Tread -> PelotonTreadSensorInterface(this)
            SensorSelection.BikePlus -> PelotonBikePlusSensorInterface(this,
                com.spop.poverlay.control.supportsBikeControl(Build.BRAND == "Peloton", readPelotonPlatform(this), Build.MODEL))
            SensorSelection.BikeV1 -> PelotonBikeSensorInterfaceV1New(this)
            SensorSelection.Dummy -> DummySensorInterface()
        }
    }
}

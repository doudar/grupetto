package com.spop.poverlay.sensor.interfaces

import android.os.SystemClock
import com.spop.poverlay.control.BikeControl
import com.spop.poverlay.control.BikeSample
import com.spop.poverlay.control.TreadGradeInterlock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

enum class EmulatedModel(val label: String) {
    Bike("Bike"), BikePlus("Bike+"), CrossTrainer("CrossTrainer"), Tread("Tread")
}

/** Explicit developer emulation. Never binds a Peloton service or writes a physical motor. */
class EmulatedSensorInterface(val model: EmulatedModel) : SensorInterface {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val deviceType = if (model == EmulatedModel.Tread) DeviceType.Tread else DeviceType.Bike
    override val power = MutableStateFlow(150f)
    override val cadence = MutableStateFlow(if (deviceType == DeviceType.Tread) 0f else 80f)
    override val resistance = MutableStateFlow(if (deviceType == DeviceType.Tread) 0f else 40f)
    override val speed = MutableStateFlow(if (deviceType == DeviceType.Tread) 6.2f else 19.5f)
    override val incline = MutableStateFlow(if (deviceType == DeviceType.Tread) 3f else 0f)
    private val gradeInterlock = TreadGradeInterlock(SystemClock::elapsedRealtime)
    override val treadInterlockStatus = gradeInterlock.status
    override val treadGradeControl = if (model == EmulatedModel.Tread)
        com.spop.poverlay.control.TreadGradeControl(maxTenths = 125, stepTenths = 5) { tenths ->
            gradeInterlock.submit {
                incline.value = tenths / 10f
                true
            }
        } else null
    override val bikeControl = if (model == EmulatedModel.BikePlus || model == EmulatedModel.CrossTrainer)
        BikeControl(true, SystemClock::elapsedRealtime) { resistance.value = it.toFloat(); true } else null
    init {
        if (deviceType == DeviceType.Tread) gradeInterlock.sample(SystemClock.elapsedRealtime(), 0, 1)
        bikeControl?.acceptSample(BikeSample(power.value, cadence.value, resistance.value.toInt(), SystemClock.elapsedRealtime()))
        bikeControl?.localSimulation()
        scope.launch {
            var phase = 0f
            while (isActive) {
                phase += .1f
                val variation = kotlin.math.sin(phase)
                power.value = if (deviceType == DeviceType.Bike) resistance.value * 3.75f + variation else 150f + variation
                cadence.value = if (deviceType == DeviceType.Bike) 80f + variation else 0f
                speed.value = if (deviceType == DeviceType.Tread) 6.2f + variation * .01f else 19.5f + variation * .01f
                bikeControl?.acceptSample(BikeSample(power.value, cadence.value, resistance.value.toInt(), SystemClock.elapsedRealtime()))
                bikeControl?.tick()
                delay(200)
                if (deviceType == DeviceType.Tread) gradeInterlock.sample(SystemClock.elapsedRealtime(), 0, 1)
            }
        }
    }
    fun stop() {
        gradeInterlock.close()
        treadGradeControl?.endWorkout()
        bikeControl?.stop()
        scope.cancel()
    }
}

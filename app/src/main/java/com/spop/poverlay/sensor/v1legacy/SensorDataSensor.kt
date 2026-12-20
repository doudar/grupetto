package com.spop.poverlay.sensor.v1legacy

import android.os.IBinder
import com.spop.poverlay.sensor.interfaces.EquipmentReader
import com.spop.poverlay.sensor.interfaces.bikeFrame
import kotlin.math.roundToInt
import org.afferfree.client.AfferFree
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive

internal class SensorDataSensor(binder: IBinder) : EquipmentReader(), AutoCloseable {
    private val client = SensorDataClient(binder)
    private fun readings() = MutableSharedFlow<Float>(
        replay = 1, extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val mutablePower = readings()
    private val mutableCadence = readings()
    private val mutableResistance = readings()
    override val power = mutablePower.asSharedFlow()
    override val cadence = mutableCadence.asSharedFlow()
    override val resistance = mutableResistance.asSharedFlow()

    /** Poll locally instead of registering repeating commands that could outlive Grupetto. */
    suspend fun run() {
        while (currentCoroutineContext().isActive) {
            val cadence = client.read(SensorDataRead.Cadence)
            delay(100)
            val power = client.read(SensorDataRead.Power)
            delay(100)
            val resistance = client.read(SensorDataRead.Resistance)
            // A stream of partial replies must not keep a broken provider selected.
            if (cadence != null && power != null && resistance != null) {
                mutableCadence.emit(cadence)
                mutablePower.emit(power)
                mutableResistance.emit(resistance)
                publishFrame { bikeFrame(AfferFree.SENSOR_DATA, power, cadence.roundToInt(), resistance.roundToInt()) }
            }
            delay(100)
        }
    }

    override fun close() = client.close()
}

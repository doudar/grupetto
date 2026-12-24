package com.spop.poverlay.sensor.v2

import android.os.IBinder
import android.os.Parcel
import com.spop.poverlay.control.BikeSample
import com.spop.poverlay.sensor.readBikeCoreData
import com.spop.poverlay.sensor.interfaces.EquipmentReader
import com.spop.poverlay.sensor.interfaces.NATIVE_SOURCE
import com.spop.poverlay.sensor.interfaces.bikeFrame
import com.spop.poverlay.sensor.interfaces.flatironFrame
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private const val READ_DELAY = 200L

/**
 * Counts consecutive errors, and throws an exception if the limit is reached
 * This is used to stop the sensor if it is not responding.
 * While testing, the sensor would sometimes stop responding randomly, and this was a way to handle that
 * It is not a perfect solution, but it is better than nothing.
 */
class ConsecutiveErrorCounter(private val limit: Int = 5) {
    private var consecutiveErrors = 0

    fun increment() {
        consecutiveErrors++
        if (consecutiveErrors >= limit) {
            throw Exception("Too many consecutive errors")
        }
    }

    fun reset() {
        consecutiveErrors = 0
    }
}

class BikePlusCombinedSensor(
    private val binder: IBinder,
    private val flatiron: Boolean = false,
    private val onSample: (BikeSample?) -> Unit = {}
) : EquipmentReader() {

    /** ITitanInterface transaction from dwj300's PR #50. */
    fun setResistance(resistance: Int): Boolean =
        !flatiron && threadRunning.get() && writeBikeResistance(binder, resistance)

    private val mutablePower = MutableSharedFlow<Float>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val power = mutablePower.asSharedFlow()

    private val mutableCadence = MutableSharedFlow<Float>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val cadence = mutableCadence.asSharedFlow()

    private val mutableResistance = MutableSharedFlow<Float>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val resistance = mutableResistance.asSharedFlow()

    private val errorCounter = ConsecutiveErrorCounter()
    private val threadRunning = AtomicBoolean(false)

    fun start() {
        if (threadRunning.getAndSet(true)) return

        thread(name = "BikePlusSensorPoller") {
            Timber.i("Starting BikePlus polling thread")
            try {
                while (threadRunning.get()) {
                    val parcel = Parcel.obtain()
                    val parcel2 = Parcel.obtain()
                    try {
                        parcel.writeInterfaceToken(SERVICE_ACTION)
                        // Transact code 14 fetches the full BikeData
                        check(binder.transact(14, parcel, parcel2, 0)) { "Bike+ read transaction rejected" }
                        parcel2.readException()
                        check(parcel2.readInt() != 0) { "Bike+ returned no BikeData" }
                        
                        val bikeData = readBikeCoreData(parcel2)

                        if (flatiron) check(bikeData.rpm in 0L..250L && bikeData.power in 0L..250000L &&
                            bikeData.currentResistance in 0..100) { "Invalid FlatIron reading" }
                        publish(BikeSample(
                            bikeData.power.toFloat() / 100f, bikeData.rpm.toFloat(),
                            if (flatiron) bikeData.currentResistance else bikeData.targetResistance,
                            android.os.SystemClock.elapsedRealtime(),
                            actualResistance = bikeData.currentResistance,
                            motorPosition = if (flatiron || bikeData.motorPosition !in Int.MIN_VALUE..Int.MAX_VALUE)
                                null else bikeData.motorPosition.toInt(),
                        ))

                        errorCounter.reset()
                    } catch (e: Exception) {
                        try {
                            errorCounter.increment()
                        } catch (e: Exception) {
                            Timber.e(e, "BikePlusCombinedSensor stopped due to errors")
                            stop()
                            break
                        }
                    } finally {
                        parcel.recycle()
                        parcel2.recycle()
                    }
                    Thread.sleep(READ_DELAY)
                }
            } catch (e: Exception) {
                Timber.e(e, "BikePlusCombinedSensor thread crashed")
            } finally {
                stop()
                Timber.i("BikePlus polling thread stopped")
            }
        }
    }

    // An in-flight Binder read may return after the next provider has taken over. Neither
    // its sample nor the old thread's final disconnect may reach the shared trainer then.
    @Synchronized private fun publish(sample: BikeSample) {
        if (!threadRunning.get()) return
        mutablePower.tryEmit(sample.power)
        mutableCadence.tryEmit(sample.cadence)
        mutableResistance.tryEmit(sample.resistance.toFloat())
        onSample(sample)
        publishFrame {
            if (flatiron) flatironFrame(NATIVE_SOURCE, sample.power, sample.cadence.toInt(), sample.actualResistance,
                received = sample.timestamp)
            else bikeFrame(NATIVE_SOURCE, sample.power, sample.cadence.toInt(), sample.actualResistance,
                sample.targetResistance, sample.motorPosition, received = sample.timestamp)
        }
    }

    @Synchronized fun stop() {
        if (threadRunning.getAndSet(false)) onSample(null)
    }
}

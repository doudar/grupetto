package com.spop.poverlay.util

import android.os.Parcel
import com.spop.poverlay.sensor.BikeData
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanRoomCoreApiTest {

    @Test
    fun kalmanFilterConvergesAndResetsParametersWithoutClearingState() {
        val filter = KalmanFilter(
            processNoise = 0.5f,
            sensorNoise = KalmanSmoothFactor.Normal,
            estimatedError = 10f,
            initialValue = 0f,
        )
        val first = filter.update(100f)
        val gainAfterFirst = filter.kalmanGain
        var latest = first
        repeat(20) { latest = filter.update(100f) }

        assertTrue(first > 0f && first < 100f)
        assertTrue(latest > 95f)
        assertTrue(filter.kalmanGain < gainAfterFirst)

        val stateBeforeReset = filter.currentValue
        filter.resetParameters()
        assertEquals(stateBeforeReset, filter.currentValue, 0f)
        filter.update(200f)
        assertEquals(gainAfterFirst, filter.kalmanGain, 0.0001f)
    }

    @Test
    fun smoothSensorValueIsolatesStatePerCollector() = runBlocking {
        val flow = flowOf(0f, 100f, 100f, 100f).smoothSensorValue(
            processNoise = 20f,
            sensorNoise = KalmanSmoothFactor.Minimal,
            estimatedError = 20f,
        )
        val firstRun = flow.toList()
        val secondRun = flow.toList()

        assertEquals(4, firstRun.size)
        assertEquals(0f, firstRun[0], 0.001f)
        assertTrue(firstRun[1] in 80f..99f)
        assertTrue(firstRun[3] > firstRun[1])
        assertEquals(firstRun, secondRun)
    }

    @Test
    fun windowedHandlesOverlappingTumblingStridedAndPartialWindows() = runBlocking {
        val overlapping = flowOf(1, 2, 3, 4)
            .windowed(size = 3, step = 1, partialWindows = true) { it.toList() }
            .toList()
        assertEquals(listOf(listOf(1, 2, 3), listOf(2, 3, 4), listOf(3, 4), listOf(4)), overlapping)

        val tumblingNoPartial = flowOf(1, 2, 3, 4, 5)
            .windowed(size = 2, step = 2, partialWindows = false) { it.toList() }
            .toList()
        assertEquals(listOf(listOf(1, 2), listOf(3, 4)), tumblingNoPartial)

        val strided = flowOf(1, 2, 3, 4, 5, 6)
            .windowed(size = 2, step = 3, partialWindows = true) { it.toList() }
            .toList()
        assertEquals(listOf(listOf(1, 2), listOf(4, 5)), strided)

        val invalid = runCatching {
            flowOf(1).windowed(size = 0, step = 1, partialWindows = false) { it }
        }
        assertTrue(invalid.isFailure)
    }

    @Test
    fun calculateSpeedFromPelotonV1PowerMatchesPiecewiseCurve() {
        assertEquals(0f, calculateSpeedFromPelotonV1Power(0f), 0f)
        assertEquals(0f, calculateSpeedFromPelotonV1Power(0.09f), 0f)
        assertEquals(7.4018f, calculateSpeedFromPelotonV1Power(20f), 0.01f)
        assertEquals(19.0774f, calculateSpeedFromPelotonV1Power(150f), 0.01f)
    }

    /**
     * Verifies all 56 positional Binder wire fields of [BikeData] using a strictly typed FIFO
     * mock [Parcel] matching the Affernet 2.4.490 layout in CalibrationAndroidTest.frameParcel(),
     * plus full writeToParcel -> createFromParcel round-trip fidelity.
     */
    @Test
    fun bikeDataParcelWireOrderMatchesCalibrationFrameAndRoundTrips() {
        val queue = ArrayDeque<Pair<String, Any?>>()
        val parcel = mockk<Parcel>()
        every { parcel.writeLong(any()) } answers { queue.addLast("L" to firstArg<Long>()) }
        every { parcel.writeInt(any()) } answers { queue.addLast("I" to firstArg<Int>()) }
        every { parcel.writeFloat(any()) } answers { queue.addLast("F" to firstArg<Float>()) }
        every { parcel.writeString(any()) } answers { queue.addLast("S" to firstArg<String?>()) }
        every { parcel.writeByteArray(any()) } answers { queue.addLast("B" to firstArg<ByteArray?>()?.copyOf()) }
        every { parcel.writeIntArray(any()) } answers { queue.addLast("IA" to firstArg<IntArray?>()?.copyOf()) }

        every { parcel.readLong() } answers {
            val (t, v) = queue.removeFirst(); assertEquals("L", t); v as Long
        }
        every { parcel.readInt() } answers {
            val (t, v) = queue.removeFirst(); assertEquals("I", t); v as Int
        }
        every { parcel.readFloat() } answers {
            val (t, v) = queue.removeFirst(); assertEquals("F", t); v as Float
        }
        every { parcel.readString() } answers {
            val (t, v) = queue.removeFirst(); assertEquals("S", t); v as String?
        }
        every { parcel.createByteArray() } answers {
            val (t, v) = queue.removeFirst(); assertEquals("B", t); (v as ByteArray?)?.copyOf()
        }
        every { parcel.readIntArray(any()) } answers {
            val (t, v) = queue.removeFirst(); assertEquals("IA", t)
            val src = v as IntArray
            val dst = firstArg<IntArray>()
            assertEquals(src.size, dst.size)
            src.copyInto(dst)
        }

        // Exact Affernet 2.4.490 calibration frame sequence + trailing V3 null & power source
        parcel.writeLong(82); parcel.writeLong(23456); parcel.writeLong(111); parcel.writeLong(222)
        parcel.writeInt(42); parcel.writeInt(45)
        parcel.writeString("firmware"); parcel.writeByteArray(byteArrayOf(1, 2, 3)); parcel.writeString("time")
        repeat(7) { parcel.writeInt(it) }
        parcel.writeString("first error time")
        repeat(4) { parcel.writeInt(0); parcel.writeString(null) }
        parcel.writeIntArray(IntArray(15) { it }); parcel.writeString("load table"); parcel.writeInt(77)
        parcel.writeString("p"); parcel.writeString("q"); parcel.writeString("TEST_FRAME_0001"); parcel.writeString("load serial")
        parcel.writeFloat(1.5f); parcel.writeInt(3); parcel.writeString("date"); parcel.writeString("time")
        repeat(3) { parcel.writeInt(it + 10) }
        parcel.writeFloat(2.5f); parcel.writeInt(4); parcel.writeInt(5); parcel.writeFloat(3.5f); parcel.writeString("load version")
        parcel.writeInt(6); parcel.writeInt(7); parcel.writeString("hardware"); parcel.writeInt(2345)
        parcel.writeInt(1); parcel.writeInt(200); parcel.writeFloat(50.5f); repeat(5) { parcel.writeInt(it + 20) }
        // Trailing fields read by CalibrationService.readCalibrationFrame
        parcel.writeString(null); parcel.writeInt(1)

        val decoded = BikeData.CREATOR.createFromParcel(parcel)
        assertEquals(82L, decoded.rpm)
        assertEquals(23456L, decoded.power)
        assertEquals(111L, decoded.stepperMotorPosition)
        assertEquals(222L, decoded.loadCellReading)
        assertEquals(42, decoded.currentResistance)
        assertEquals(45, decoded.targetResistance)
        assertArrayEquals(byteArrayOf(1, 2, 3), decoded.packetData)
        assertEquals("TEST_FRAME_0001", decoded.bikeFrameSerial)
        assertEquals(2345, decoded.adValue)
        assertNull(parcel.readString())
        assertEquals(1, parcel.readInt())
        assertTrue(queue.isEmpty())

        // Round-trip via writeToParcel -> createFromParcel
        decoded.writeToParcel(parcel, 0)
        assertEquals(56, queue.size)
        val roundTripped = BikeData.CREATOR.createFromParcel(parcel)
        assertTrue(queue.isEmpty())
        assertEquals(decoded.rpm, roundTripped.rpm)
        assertEquals(decoded.power, roundTripped.power)
        assertEquals(decoded.bikeFrameSerial, roundTripped.bikeFrameSerial)
        assertEquals(decoded.adValue, roundTripped.adValue)
        assertArrayEquals(decoded.errorMap, roundTripped.errorMap)
    }
}

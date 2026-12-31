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

        // Exact Affernet 2.4.490 calibration frame sequence (all 56 distinct values) + trailing V3 fields
        parcel.writeLong(82L); parcel.writeLong(23456L); parcel.writeLong(111L); parcel.writeLong(222L)
        parcel.writeInt(42); parcel.writeInt(45)
        parcel.writeString("fw-1.2"); parcel.writeByteArray(byteArrayOf(1, 2, 3)); parcel.writeString("pkt-time")
        parcel.writeInt(100); parcel.writeInt(101); parcel.writeInt(102); parcel.writeInt(103); parcel.writeInt(104); parcel.writeInt(105)
        parcel.writeInt(201); parcel.writeString("err-t1")
        parcel.writeInt(202); parcel.writeString("err-t2")
        parcel.writeInt(203); parcel.writeString("err-t3")
        parcel.writeInt(204); parcel.writeString("err-t4")
        parcel.writeInt(205); parcel.writeString("err-t5")
        parcel.writeIntArray(IntArray(15) { it + 300 }); parcel.writeString("load-table"); parcel.writeInt(77)
        parcel.writeString("p-ser"); parcel.writeString("q-ser"); parcel.writeString("TEST_FRAME_0001"); parcel.writeString("lc-ser")
        parcel.writeFloat(1.5f); parcel.writeInt(3); parcel.writeString("write-date"); parcel.writeString("write-time")
        parcel.writeInt(10); parcel.writeInt(11); parcel.writeInt(12)
        parcel.writeFloat(2.5f); parcel.writeInt(4); parcel.writeInt(5); parcel.writeFloat(3.5f); parcel.writeString("lc-ver")
        parcel.writeInt(6); parcel.writeInt(7); parcel.writeString("hw-ver"); parcel.writeInt(2345)
        parcel.writeInt(1); parcel.writeInt(200); parcel.writeFloat(50.5f)
        parcel.writeInt(20); parcel.writeInt(21); parcel.writeInt(22); parcel.writeInt(23); parcel.writeInt(24)
        // Trailing fields read by CalibrationService.readCalibrationFrame
        parcel.writeString(null); parcel.writeInt(1)

        val decoded = BikeData.CREATOR.createFromParcel(parcel)
        assertNull(parcel.readString())
        assertEquals(1, parcel.readInt())
        assertTrue(queue.isEmpty())

        // Round-trip via writeToParcel -> createFromParcel and verify every single one of the 56 fields
        decoded.writeToParcel(parcel, 0)
        assertEquals(56, queue.size)
        val r = BikeData.CREATOR.createFromParcel(parcel)
        assertTrue(queue.isEmpty())
        assertEquals(82L, r.rpm); assertEquals(23456L, r.power)
        assertEquals(111L, r.stepperMotorPosition); assertEquals(222L, r.loadCellReading)
        assertEquals(42, r.currentResistance); assertEquals(45, r.targetResistance)
        assertEquals("fw-1.2", r.fwVersionNumber); assertArrayEquals(byteArrayOf(1, 2, 3), r.packetData)
        assertEquals("pkt-time", r.packetTime)
        assertEquals(100, r.stepperMotorStartPosition); assertEquals(101, r.stepperMotorEndPosition)
        assertEquals(102, r.calibrationState); assertEquals(103, r.encoderAngle)
        assertEquals(104, r.systemState); assertEquals(105, r.errorIndex)
        assertEquals(201, r.error1Code); assertEquals("err-t1", r.error1Time)
        assertEquals(202, r.error2Code); assertEquals("err-t2", r.error2Time)
        assertEquals(203, r.error3Code); assertEquals("err-t3", r.error3Time)
        assertEquals(204, r.error4Code); assertEquals("err-t4", r.error4Time)
        assertEquals(205, r.error5Code); assertEquals("err-t5", r.error5Time)
        assertArrayEquals(IntArray(15) { it + 300 }, r.errorMap)
        assertEquals("load-table", r.loadCellTable); assertEquals(77, r.loadCellTableCrc)
        assertEquals("p-ser", r.pSerial); assertEquals("q-ser", r.qSerial)
        assertEquals("TEST_FRAME_0001", r.bikeFrameSerial); assertEquals("lc-ser", r.loadCellSerial)
        assertEquals(1.5f, r.loadCellOffset, 0f); assertEquals(3, r.dataWriteCycle)
        assertEquals("write-date", r.dataWriteDate); assertEquals("write-time", r.dataWriteTime)
        assertEquals(10, r.loadCellZeroData); assertEquals(11, r.loadCellCalSpan); assertEquals(12, r.loadCellTempCount)
        assertEquals(2.5f, r.resistanceOffset, 0f); assertEquals(4, r.positionOffset); assertEquals(5, r.loadCellTableStatus)
        assertEquals(3.5f, r.v1Resistance, 0f); assertEquals("lc-ver", r.loadCellVersion)
        assertEquals(6, r.appliedPositionOffset); assertEquals(7, r.stallThreshold)
        assertEquals("hw-ver", r.hardwareVersion); assertEquals(2345, r.adValue)
        assertEquals(1, r.powerZoneAutoFollowEnabled); assertEquals(200, r.powerZoneAutoFollowPowerSetPoint)
        assertEquals(50.5f, r.powerZoneAutoFollowTargetResistance, 0f); assertEquals(20, r.powerZoneAutoFollowStatus)
        assertEquals(21, r.pzafRampUpRate); assertEquals(22, r.pzafRampDownRate)
        assertEquals(23, r.pzafMaxResistanceSetPoint); assertEquals(24, r.pzafMinUpdateRPM)

        // Reject invalid errorMap length up front
        assertTrue(runCatching { BikeData(errorMap = IntArray(14)) }.isFailure)
    }
}

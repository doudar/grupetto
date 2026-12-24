package org.afferfree

import com.spop.poverlay.sensor.interfaces.directMachine
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.afferfree.protocol.Transport
import org.junit.Assert.*
import org.junit.Test

class AfferFreeReaderTest {
    private class Port(vararg frames: ByteArray) : Transport {
        val writes = mutableListOf<ByteArray>()
        val replies = ArrayDeque(frames.toList())
        var closes = 0
        override fun write(request: ByteArray) { writes.add(request) }
        override fun read(buffer: ByteArray, timeoutMs: Int): Int {
            val frame = replies.removeFirstOrNull() ?: throw IOException("Detached")
            frame.copyInto(buffer)
            return frame.size
        }
        override fun close() { closes++ }
    }

    private fun hex(bytes: String) = bytes.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun titan() = ByteBuffer.allocate(256).put(hex("deadfeeddeadbeef")).putInt(24, 0x00050005).array()
    private fun bike() = ByteBuffer.allocate(256).put(hex("deadbeef")).putInt(32, 91)
        .putInt(36, 33).putInt(40, 35).putInt(68, 21025).putInt(252, 0xccddeeff.toInt()).array()

    @Test fun originalBikeReadsOneFullRoundAndClosesOnCancellation() = runBlocking {
        val port = Port(hex("f14103363830d3f6"), hex("f1440535393132303bf6"),
            hex("f14a043537363011f6"), hex("f14903343430d5f6"))
        val reader = AfferFreeReader(Machine.BIKE) { port }
        assertEquals(Reading(219.5f, 86f, 44, adc = 675), reader.events.first())
        assertEquals(listOf(0x41, 0x44, 0x4a, 0x49), port.writes.map { it[1].toInt() })
        assertFalse(reader.setResistance(20))
        assertEquals(1, port.closes)
    }

    @Test fun flatironUsesOnlyTheRideReadAndClosesOnCancellation() = runBlocking {
        val port = Port(hex("010304020a0650014a011301063b00"))
        val reader = AfferFreeReader(Machine.FLATIRON) { port }
        val sample = reader.events.onEach { assertFalse(reader.setResistance(60)) }.first()
        assertEquals(Reading(275f, 80f, 52, brakePosition = 330, systemState = 1), sample)
        assertEquals(64, port.writes.single().size)
        assertEquals(1, port.closes)
    }

    @Test fun diagnosticControllersNeverOpenUsb() = runBlocking {
        for (controller in Machine.entries.filter { it.diagnosticsOnly() }) {
            val reader = AfferFreeReader(controller) { error("unexpected USB open") }
            assertTrue(reader.events.first() is Waiting)
            assertFalse(reader.setResistance(30))
        }
    }

    @Test fun partialRoundDoesNotPublishBikeData() = runBlocking {
        val port = Port(hex("f14103363830d3f6"))
        assertEquals(Waiting("Detached"), AfferFreeReader(Machine.BIKE) { port }.events.first())
        assertEquals(1, port.closes)
    }

    @Test fun titanAcceptsResistanceOnlyDuringIdentifiedSessionWithFreshData() = runBlocking {
        val status = ByteBuffer.wrap(bike()).putInt(48, 2301).put(240, 0).putShort(241, 300).array()
        val port = Port(titan(), status.copyOfRange(0, 100), status.copyOfRange(100, 256))
        val reader = AfferFreeReader(Machine.PLUS, elapsedMs = { 1234L }) { port }
        assertFalse(reader.setResistance(55))
        val sample = reader.events.onEach {
            assertEquals(Reading(210.25f, 91f, 35, actualResistance = 33, motorPosition = 2301, receivedMs = 1234L), it)
            assertTrue(reader.setResistance(55))
        }.first()
        assertTrue(sample is Reading)
        assertFalse(reader.setResistance(55))
        assertEquals(1, port.closes)
        assertEquals(3, port.writes.size)
        assertArrayEquals(hex("f50026f6"), port.writes[0])
        assertArrayEquals(hex("f55259f6"), port.writes[1])
        assertArrayEquals(hex("f56459f637"), port.writes[2])
    }

    @Test fun titanPowerModeIsTelemetryOnlyAndPreservesTheOriginalSampleTime() = runBlocking {
        val id = ByteBuffer.wrap(titan()).putShort(26, 11).put(32, 2).put(48, 1)
            .putInt(252, 0xfeeddead.toInt()).array()
        id[251] = (0 until 251).sumOf { id[it].toInt() and 255 }.toByte()
        val status = ByteBuffer.wrap(bike()).putShort(12, 5).putShort(14, 11)
            .putInt(48, 2461).put(238, 3).put(240, 1).putShort(241, 315).putFloat(243, 34.75f).array()
        val port = Port(id, status)
        val reader = AfferFreeReader(Machine.PLUS, elapsedMs = { 641L }) { port }
        val sample = reader.events.onEach { assertFalse(reader.setResistance(55)) }.first()
        assertEquals(Reading(210.25f, 91f, 35, actualResistance = 33, motorPosition = 2461,
            receivedMs = 641L, targetWatts = 315, powerMode = 1, powerTargetResistance = 34.75f,
            motorDriverId = 1, loadCellId = 3), sample)
        assertEquals(2, port.writes.size)
    }

    @Test fun malformedStatusClosesTitanAndReconnectsWithoutReplayingWrites() = runBlocking {
        val broken = Port(titan(), bike(), ByteArray(256))
        val fresh = Port(titan(), bike())
        var opens = 0
        val reader = AfferFreeReader(Machine.PLUS, elapsedMs = { 1234L }) {
            if (++opens == 1) broken else fresh.also { assertEquals(1, broken.closes) }
        }
        val events = withTimeout(5_000) {
            reader.events.onEach {
                if (it is Reading && opens == 1) assertTrue(reader.setResistance(40))
                if (it is Waiting) assertFalse(reader.setResistance(40))
            }.take(3).toList()
        }
        assertTrue(events[1] is Waiting)
        assertEquals(events.first(), events.last())
        assertEquals(2, fresh.writes.size)
        assertEquals(1, fresh.closes)
    }

    @Test fun prismReadsCurrentAndTargetValuesAndNeverSendsMotionCommands() = runBlocking {
        val identity = ByteBuffer.allocate(256).put(hex("deadfeedc0ffeec0")).put(24, 22).put(26, 2).array()
        val frame = ByteBuffer.allocate(256).put(hex("c0eeffc0")).put(92, 65).put(93, 30)
            .put(94, 80).put(95, 40).array()
        val port = Port(identity, frame)
        val reader = AfferFreeReader(Machine.TREAD) { port }
        val sample = reader.events.first() as Reading
        assertEquals(65, sample.speedTenths)
        assertEquals(30, sample.inclineTenths)
        assertEquals(80, sample.tread?.targetSpeed)
        assertEquals(40, sample.tread?.targetIncline)
        assertFalse(reader.setResistance(50))
        assertEquals(2, port.writes.size)
        assertArrayEquals(hex("f50026f6"), port.writes[0])
        assertArrayEquals(hex("edfedec0f402f6f7"), port.writes[1].copyOf(8))
        assertEquals(1, port.closes)
    }

    @Test fun unknownOrDeniedDevicesNeverSupplySimulatedData() = runBlocking {
        assertTrue(AfferFreeReader(Machine.NONE) { error("unexpected open") }.events.first() is Waiting)
        val reader = AfferFreeReader(Machine.PLUS, elapsedMs = { 1234L }) { throw UsbPermissionRequired() }
        assertTrue((reader.events.first() as Waiting).needsPermission)
        val blocked = AfferFreeReader(Machine.PLUS, elapsedMs = { 1234L }) { throw SecurityException() }
        assertEquals(Waiting("USB access denied"), blocked.events.first())
    }

    @Test fun titanRechecksDenialThenResumesOnGrantWithoutRestartingTheReader() = runBlocking {
        val port = Port(titan(), bike(), bike())
        var granted = false
        var attempts = 0
        val reader = AfferFreeReader(Machine.PLUS, elapsedMs = { 1234L }) {
            attempts++
            if (!granted) throw UsbPermissionRequired()
            port
        }
        // Both results must wake the same collector before even the first 1 s retry.
        val events = withTimeout(900) {
            reader.events.onEach { event ->
                if (event is Waiting) {
                    assertTrue(event.needsPermission)
                    assertFalse(reader.setResistance(40))
                    launch {
                        granted = attempts == 2
                        reader.onUsbPermissionResult()
                    }
                } else {
                    reader.onUsbPermissionResult() // A late duplicate must not reopen a live port.
                }
            }.take(4).toList()
        }
        val sample = Reading(210.25f, 91f, 35, actualResistance = 33, motorPosition = 0, receivedMs = 1234L)
        assertEquals(listOf(sample, sample), events.drop(2))
        assertEquals(3, attempts)
        assertEquals(3, port.writes.size) // One identification and two polls.
        assertEquals(1, port.closes)
    }

    @Test fun missingPlatformOnlyAllowsAProbeOnASharedTabletAfterSuccessfulUsbEnumeration() {
        for (model in listOf("g700", "PLTN-ATR01")) {
            for (platform in listOf(null, "", "  ")) {
                assertTrue(canProbeG700Bike(model, platform, directMachine(platform) { Machine.NONE }))
                assertFalse(canProbeG700Bike(model, platform, directMachine(platform) { null }))
                for (device in listOf(Machine.usb(0x317e, 0xa005), Machine.TREAD, Machine.BIKE)) {
                    assertFalse(canProbeG700Bike(model, platform, directMachine(platform) { device }))
                }
            }
            for (platform in listOf("v1", "titan", "prism", "caesar", "aurora", "unknown")) {
                assertFalse(canProbeG700Bike(model, platform, Machine.NONE))
            }
        }
        for (model in listOf("PLTN-TTR01", "RB1VQ", "Pixel", "")) {
            assertFalse(canProbeG700Bike(model, null, Machine.NONE))
        }
    }

    @Test fun onlyRecognizedPlatformsOrIdentifiedControllersSelectAProtocol() {
        assertEquals(Machine.BIKE, directMachine("v1") { error("unexpected scan") })
        assertEquals(Machine.PLUS, directMachine("titan") { Machine.PLUS })
        assertEquals(Machine.PLUS, directMachine("titan") { null })
        assertEquals(Machine.PLUS, directMachine("titan") { Machine.NONE })
        assertEquals(Machine.FLATIRON, directMachine("titan") { Machine.usb(0x317e, 0xa00b) })
        assertEquals(Machine.TREAD, directMachine("prism-l") { error("unexpected scan") })
        assertEquals(Machine.CAESAR, directMachine("caesar") { error("unexpected scan") })
        assertEquals(Machine.PHOENIX, directMachine("Phoenix") { error("unexpected scan") })
        assertEquals(Machine.FLATIRON, directMachine(" FLATIRON ") { error("unexpected scan") })
        assertEquals(Machine.AURORA, directMachine(" AURORA-refresh ") { error("unexpected scan") })
        assertEquals(Machine.NONE, directMachine("other") { Machine.NONE })
        assertEquals(Machine.NONE, directMachine("unknown") { Machine.BIKE })
        assertEquals(Machine.AURORA, directMachine("unknown") { Machine.usb(0x317e, 0xa008) })
        assertEquals(Machine.TREAD, directMachine(null) { Machine.usb(0x317e, 0xa004) })
        assertEquals(Machine.PLUS, Machine.usb(0x317e, 0xa005))
        assertEquals(Machine.BIKE, Machine.usb(0x0403, 0x6015))
        assertEquals(Machine.NONE, Machine.usb(0x0403, 0x6014))
    }
}

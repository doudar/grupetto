package com.spop.poverlay.sensor.interfaces

import org.afferfree.Machine
import org.afferfree.canProbeG700Bike
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectMachineTest {
    @Test fun missingPlatformOnlyAllowsAProbeOnASharedTabletAfterSuccessfulUsbEnumeration() {
        for (model in listOf("g700", "PLTN-ATR01")) {
            for (platform in listOf(null, "", "  ")) {
                assertTrue(canProbeG700Bike(model, platform, directMachine(platform) { Machine.NONE }))
                assertFalse(canProbeG700Bike(model, platform, directMachine(platform) { null }))
                for (device in listOf(Machine.usb(0x317e, 0xa005), Machine.TREAD, Machine.BIKE)) {
                    assertFalse(canProbeG700Bike(model, platform, directMachine(platform) { device }))
                }
            }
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
    }
}

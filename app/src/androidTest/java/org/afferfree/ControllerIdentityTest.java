package org.afferfree;

import org.junit.Test;
import static org.junit.Assert.*;

public class ControllerIdentityTest {
    @Test public void stockParentAndVariantResolveBeforeUsbOrTabletFallback() {
        String name = Machine.readPlatform(key -> switch (key) {
            case "peloton_platform" -> "titan";
            case "peloton_platform_variant" -> " FlatIron ";
            default -> throw new AssertionError(key);
        });
        assertEquals(Machine.FLATIRON, Machine.platform(name));
        assertEquals(Machine.FLATIRON, Machine.controller(name, Machine.usb(0x317e, 0xa00b)));
        assertEquals(Machine.FLATIRON, Machine.controller("titan", Machine.usb(0x317e, 0xa00b)));
        assertEquals(Machine.PLUS, Machine.controller("titan", Machine.usb(0x317e, 0xa005)));
        assertEquals(Machine.UNSUPPORTED, Machine.controller(name, Machine.PLUS));
        assertEquals(Machine.AURORA, Machine.controller("aurora", Machine.BIKE));
        assertEquals("prism-l", Machine.readPlatform(k -> k.equals(Machine.PLATFORM) ? "prism" : "prism-l"));
        assertEquals("prism-b", Machine.readPlatform(k -> k.equals(Machine.PLATFORM) ? "prism" : "prism-b"));
        assertEquals("v1", Machine.readPlatform(k -> k.equals(Machine.PLATFORM) ? "v1" : "unknown"));
        assertEquals("aurora", Machine.readPlatform(k -> k.equals(Machine.PLATFORM) ? "aurora" : "titan"));
    }

    @Test public void deniedKeysAreIndependentAndDedicatedUsbCanStillIdentifyHardware() {
        String denied = Machine.readPlatform(key -> { throw new SecurityException(key); });
        assertNull(denied);
        assertEquals(Machine.PLUS, Machine.controller(denied, Machine.usb(0x317e, 0xa005)));
        assertEquals(Machine.TREAD, Machine.controller(denied, Machine.usb(0x317e, 0xa004)));
        assertEquals("flatiron", Machine.readPlatform(key -> {
            if (key.equals(Machine.PLATFORM)) throw new SecurityException();
            return "flatiron";
        }));
        assertEquals("v1", Machine.readPlatform(key -> {
            if (key.equals(Machine.VARIANT)) throw new SecurityException();
            return "v1";
        }));
    }

    @Test public void unknownPlatformDefersToDedicatedUsbIncludingBootloaders() {
        for (int pid : new int[]{0xa004, 0xa005, 0xa006, 0xa007, 0xa008, 0xa00b, 0xa00c, 0xa00d, 0xa00e, 0xa00f, 0xc008}) {
            Machine usb = Machine.usb(0x317e, pid);
            assertNotEquals(Machine.NONE, usb);
            assertEquals(usb, Machine.controller(" Unknown ", usb));
        }
        assertEquals(Machine.NONE, Machine.controller("unknown", Machine.BIKE));
    }

    @Test public void dedicatedIdsAndPlatformFamiliesAgree() {
        int[] ids = {0xa004, 0xa005, 0xa006, 0xa007, 0xa008, 0xa00b, 0xa00d, 0xa00e, 0xa00f};
        String[] names = {"prism", "titan", " Caesar ", "v3", "aurora-refresh", "FlatIron", "PHOENIX", "prism-l", "prism-b"};
        Machine[] types = {Machine.TREAD, Machine.PLUS, Machine.CAESAR, Machine.V3, Machine.AURORA,
                Machine.FLATIRON, Machine.PHOENIX, Machine.TREAD, Machine.TREAD};
        for (int i = 0; i < ids.length; i++) {
            assertEquals(types[i], Machine.usb(0x317e, ids[i]));
            assertEquals(types[i], Machine.platform(names[i]));
            assertEquals(Machine.NONE, Machine.usb(0x0403, ids[i]));
            assertTrue(Machine.platform(names[i].trim() + "-bootloader").diagnosticsOnly());
        }
        assertEquals(Machine.NONE, Machine.platform("phoenixx"));
        assertEquals(Machine.NONE, Machine.platform("flatirons"));
        assertEquals(Machine.NONE, Machine.usb(0x317e, 0xa009));
        for (int product : new int[]{0xa00c, 0xc003, 0xc006, 0xc007, 0xc008}) {
            assertEquals(Machine.UNSUPPORTED, Machine.usb(0x317e, product));
        }
        assertEquals(Machine.UNSUPPORTED, Machine.platform("aurora-refresh-sim"));
        assertEquals(Machine.UNSUPPORTED, Machine.platform("caesar-fake"));
    }
}

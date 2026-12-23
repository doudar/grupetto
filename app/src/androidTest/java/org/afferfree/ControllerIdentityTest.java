package org.afferfree;

import org.junit.Test;
import static org.junit.Assert.*;

public class ControllerIdentityTest {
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

package org.afferfree.protocol;

import org.junit.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;

import static org.junit.Assert.*;

public class ControllerTelemetryTest {
    // Independent synthetic packets. Split every transaction across multiple reads.
    private static class Replay implements Transport {
        private final ArrayDeque<byte[]> replies = new ArrayDeque<>();
        private ByteBuffer response;
        int writes;

        Replay(byte[]... packets) { replies.addAll(Arrays.asList(packets)); }
        @Override public void write(byte[] request) {
            byte[] expected = writes == 0 ? Prism.identify()
                    : request.length == Prism.poll().length ? Prism.poll() : Titan.poll();
            assertArrayEquals(expected, request);
            writes++;
            response = ByteBuffer.wrap(replies.remove());
        }
        @Override public int read(byte[] buffer, int timeout) {
            int count = Math.min(Math.min(buffer.length, 23), response.remaining());
            response.get(buffer, 0, count);
            return count;
        }
        @Override public void close() {}
    }

    private static int sum(byte[] bytes, int length) {
        int total = 0;
        for (int i = 0; i < length; i++) total += bytes[i] & 255;
        return total;
    }

    private static byte[] identity(boolean bike, int minor, int features, int driver) {
        ByteBuffer b = ByteBuffer.allocate(256);
        b.putInt(0xdeadfeed).putInt(bike ? 0xdeadbeef : 0xc0ffeec0).putInt(252, 0xfeeddead);
        if (bike) b.putShort(24, (short) 5).putShort(26, (short) minor).put(48, (byte) driver);
        else b.order(ByteOrder.LITTLE_ENDIAN).putShort(24, (short) minor).putShort(26, (short) 2);
        b.put(32, (byte) features).put(33, (byte) (features >> 8));
        b.put(251, (byte) sum(b.array(), 251));
        return b.array();
    }

    private static byte[] tread(int minor, int health, int lock) {
        ByteBuffer b = ByteBuffer.allocate(256).putInt(0xc0eeffc0).putInt(250, 0xefbeadde);
        b.order(ByteOrder.LITTLE_ENDIAN).putShort(108, (short) 2).putShort(110, (short) minor)
                .put(196, (byte) 199).put(197, (byte) 3).putShort(198, (short) 0x8123).put(200, (byte) 203)
                .putInt(201, health).put(205, (byte) lock);
        b.order(ByteOrder.BIG_ENDIAN).putShort(254, (short) sum(b.array(), 250));
        return b.array();
    }

    @Test public void originalPrismReportsFaultsSeparatelyFromLockAndCounters() throws Exception {
        for (int minor : new int[]{50, 74}) {
            for (int health : new int[]{0, 64, 128, 256, 384, 0x81000080}) {
                for (int lock : new int[]{0, 1, 255}) {
                    Replay port = new Replay(identity(false, minor, minor == 74 ? 0x1ff : 0xff, 0),
                            tread(minor, health, lock));
                    try (TreadSession s = new TreadSession(port)) {
                        assertEquals(minor == 74, s.connect().supports(Prism.DUAL_KNOB));
                        TreadStatus status = s.poll();
                        assertEquals(health, status.health);
                        assertEquals(lock, status.sleepLock());
                        assertEquals(199, status.eventCount);
                        assertEquals(3, status.logFlags);
                        assertTrue(status.logAvailable());
                        assertTrue(status.stopEvent());
                        assertEquals(0x8123, status.watchdogMaxIdle);
                        assertEquals(203, status.watchdogResets);
                        assertEquals(2, port.writes);
                    }
                }
            }
        }
    }

    @Test public void unknownOrMismatchedOriginalCannotReportUnlocked() throws Exception {
        for (int[] pair : new int[][]{{30, 30, 0x88}, {75, 75, 0xff}, {50, 74, 0xff}, {74, 74, 0x80}}) {
            Replay port = new Replay(identity(false, pair[0], pair[2], 0), tread(pair[1], 0, 0));
            try (TreadSession session = new TreadSession(port)) {
                session.connect();
                TreadStatus status = session.poll();
                assertEquals(-1, status.sleepLock());
                assertEquals(-1, status.eventCount);
                assertFalse(status.logAvailable());
                assertFalse(status.stopEvent());
            }
        }
        try (TreadSession s = new TreadSession(new Replay(identity(false, 74, 0x7f, 0), tread(74, 256, 0)))) {
            s.connect();
            TreadStatus status = s.poll();
            assertEquals(256, status.health);
            assertEquals(-1, status.sleepLock());
        }
    }

    private static byte[] bike(int minor, int supplier, int mode) {
        return ByteBuffer.allocate(256).putInt(0xdeadbeef).putShort(12, (short) 5).putShort(14, (short) minor)
                .putInt(36, 39).putInt(40, 42).putInt(48, 3064).put(238, (byte) supplier)
                .put(240, (byte) mode).putShort(241, (short) 315).putFloat(243, 40.75f)
                .putInt(252, 0xccddeeff).array();
    }

    @Test public void hardwareIdsAndFollowValuesRemainDistinct() throws Exception {
        for (int id : new int[]{0, 1, 2, 3, 9, 255}) {
            Replay port = new Replay(identity(true, 11, 0xff, id), bike(11, id, 1), bike(11, id, 0),
                    bike(11, id, 2));
            try (BikeSession s = new BikeSession(port)) {
                Titan t = s.connect();
                assertEquals(id, t.motorDriverId);
                assertEquals(id == 0 ? "L6470" : id == 1 ? "L9942" : "unknown", t.motorDriver());
                BikeStatus status = s.poll();
                assertEquals(id, status.motorDriverId);
                assertEquals(id, status.loadCellId);
                assertEquals(switch (id) {
                    case 1 -> "Charder";
                    case 2 -> "VPG";
                    case 3 -> "NMB";
                    default -> "unknown";
                }, status.loadCellSupplier());
                assertEquals(Integer.valueOf(315), status.targetWatts);
                assertEquals(40.75f, status.powerTargetResistance, 0f);
                assertEquals(39, status.resistance);
                assertEquals(42, status.target);
                assertEquals(3064, status.position);
                assertNull(s.poll().targetWatts);
                assertNull(s.poll().targetWatts);
            }
        }
    }

    @Test public void doNotApplyVerifiedLayoutToOtherVersionsOrOnIdentityMismatch() throws Exception {
        try (BikeSession s = new BikeSession(new Replay(identity(true, 10, 0xff, 1), bike(10, 1, 0)))) {
            assertEquals(-1, s.connect().motorDriverId);
            assertEquals(-1, s.poll().loadCellId);
        }
        for (int minor : new int[]{10, 11}) {
            Replay port = new Replay(identity(true, minor, 0xff, 0), bike(21 - minor, 1, 0));
            try (BikeSession s = new BikeSession(port)) {
                s.connect();
                assertThrows(IOException.class, s::poll);
                assertNull(s.snapshot());
                assertThrows(IOException.class, s::poll);
                assertEquals(2, port.writes);
            }
        }
    }

    @Test public void titan511RejectsDamagedIdentityBeforeAcceptingFeatures() throws Exception {
        for (int offset : new int[]{32, 48, 250, 251, 252, 255}) {
            byte[] broken = identity(true, 11, 0xff, 1);
            broken[offset] ^= 1;
            Replay port = new Replay(broken);
            try (BikeSession s = new BikeSession(port)) {
                assertThrows(IOException.class, s::connect);
                assertThrows(IOException.class, s::poll);
                assertEquals(1, port.writes);
            }
        }
        byte[] older = identity(true, 5, 0xff, 1);
        Arrays.fill(older, 251, 256, (byte) 0);
        assertEquals(5, new Titan(older).minor);
    }

    @Test public void checkedPowerModeCannotCompeteWithResistanceControl() throws Exception {
        for (int mode : new int[]{1, 2, 255}) {
            Replay port = new Replay(identity(true, 11, 0xff, 0), bike(11, 1, mode));
            try (BikeSession session = new BikeSession(port)) {
                session.connect();
                session.poll();
                assertThrows(IOException.class, () -> session.setResistance(20));
                assertEquals(2, port.writes);
            }
        }
    }

    @Test public void lbProductsDoNotInheritOriginalPrismCounters() throws Exception {
        for (int pid : new int[]{Prism.PRODUCT_L, Prism.PRODUCT_B}) {
            Replay port = new Replay(identity(false, 74, 0x1ff, 0), tread(74, 256, 1));
            try (TreadSession session = new TreadSession(port, pid)) {
                session.connect();
                TreadStatus status = session.poll();
                assertEquals(256, status.health);
                assertEquals(1, status.sleepLock());
                assertEquals(-1, status.eventCount);
            }
        }
    }
}

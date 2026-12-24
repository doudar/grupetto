package org.afferfree;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.afferfree.AuroraGuard.Step.*;
import static org.junit.Assert.*;

/** Only local Binder objects, synthetic status packets and a deterministic monotonic clock. */
public class AuroraGuardTest {
    private static final String ACTION = ControllerProbe.action(Machine.AURORA);

    private static final class Rig extends Binder {
        long now = 1_000;
        int count, speed = 31, grade = 20, targetSpeed = 31, targetGrade = 20;
        int key = 1, locked, person = 1, detect = 1;
        int change = -1, replace;
        boolean reject, freezeClock;
        final List<String> requests = new ArrayList<>();
        final AuroraGuard guard = ControllerProbe.directGuard(this, () -> now);
        final AuroraReader reader = new AuroraReader(() -> now);
        final ControllerCallback callback = new ControllerCallback(Machine.AURORA, 3000001, reader);

        Rig() {
            assertTrue(reader.attach(callback));
            reader.attachGuard(guard);
            callback.registered();
        }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            data.enforceInterface(ACTION);
            assertTrue(code == 5 || code == 6);
            assertEquals(IBinder.FLAG_ONEWAY, flags);
            assertNull(reply);
            requests.add(code + "=" + data.readInt());
            assertEquals(0, data.dataAvail());
            return !reject;
        }

        void lock(boolean value) throws RemoteException {
            Parcel msg = Parcel.obtain();
            try {
                msg.writeInterfaceToken(ACTION.replace("Interface", "Callback"));
                msg.writeInt(value ? 1 : 0);
                msg.writeInt(0);
                callback.transact(7, msg, null, IBinder.FLAG_ONEWAY);
            } finally {
                msg.recycle();
            }
        }

        private byte[] packet(int time) {
            ByteBuffer p = ByteBuffer.allocate(256);
            p.put(0, (byte) 0xaa).put(1, (byte) 5).putShort(2, (short) 107).putShort(4, (short) 86);
            p.put(57, (byte) 1).put(61, (byte) 255).putShort(164, (short) 16);
            p.putShort(172, (short) targetSpeed).putShort(174, (short) speed).putShort(178, (short) 125);
            p.putShort(180, (short) 1).putShort(182, (short) 1).putShort(192, (short) 42);
            p.putShort(194, (short) targetGrade).putShort(196, (short) grade).putShort(200, (short) 150);
            p.putShort(204, (short) 5).put(214, (byte) 1).putInt(223, time).putShort(241, (short) count);
            p.putInt(251, 0xdeadbeef);
            if (change >= 0 && change < 255) p.put(change, (byte) replace);
            byte sum = 0;
            for (int i = 0; i < 255; i++) sum += p.get(i);
            p.put(255, change == 255 ? (byte) ~sum : sum);
            return p.array();
        }

        void advance(int ticks) throws RemoteException {
            for (int n = 0; n < ticks; n++) {
                now += 200;
                ++count;
                int time = 40 + (freezeClock ? 1 : count / 5);
                Parcel msg = Parcel.obtain();
                try {
                    msg.writeInterfaceToken(ACTION.replace("Interface", "Callback"));
                    msg.writeInt(1);
                    for (int field = 1; field <= 76; field++) {
                        switch (ControllerProbeTest.TREAD.charAt(field - 1)) {
                            case 'S' -> msg.writeString(null);
                            case 'A' -> msg.writeIntArray(null);
                            case 'B' -> msg.writeByteArray(packet(time));
                            case 'L' -> msg.writeLong(time);
                            default -> msg.writeInt(switch (field) {
                                case 14 -> 125;
                                case 15 -> 150;
                                case 17 -> speed;
                                case 18 -> grade;
                                case 19 -> targetSpeed;
                                case 20 -> targetGrade;
                                case 21 -> person;
                                case 22 -> detect;
                                case 31 -> key;
                                case 65 -> locked;
                                default -> 0;
                            });
                        }
                    }
                    assertTrue(callback.transact(1, msg, null, IBinder.FLAG_ONEWAY));
                } finally {
                    msg.recycle();
                }
            }
        }

        void runSteadily() throws RemoteException {
            lock(false);
            advance(6);
            assertNotNull(reader.adjustments());
            assertNotNull(guard.offer());
        }
    }

    @Test public void oneStepNeedsConfirmationAndReadbackBeforeAnotherStep() throws Exception {
        Rig rig = new Rig();
        rig.runSteadily();
        var consent = rig.guard.offer();
        assertTrue(rig.guard.apply(consent, FASTER));
        assertFalse(rig.guard.apply(consent, FASTER));
        rig.advance(2);
        assertNull(rig.guard.offer());
        rig.targetSpeed = 32;
        rig.advance(2);
        assertNull(rig.guard.offer());
        rig.speed = 32;
        rig.advance(5);
        assertTrue(rig.guard.apply(rig.guard.offer(), LOWER));
        rig.targetGrade = rig.grade = 15;
        rig.advance(5);
        assertTrue(rig.guard.apply(rig.guard.offer(), HIGHER));
        rig.targetGrade = rig.grade = 20;
        rig.advance(5);
        assertTrue(rig.guard.apply(rig.guard.offer(), SLOWER));
        assertEquals(Arrays.asList("5=32", "6=15", "6=20", "5=31"), rig.requests);
    }

    @Test public void lockAndKeyAreIndependentAndUnknownMeansBlocked() throws Exception {
        Rig rig = new Rig();
        rig.advance(6);
        assertNull(rig.guard.offer());
        rig.runSteadily();
        var before = rig.guard.offer();
        rig.lock(true);
        assertFalse(rig.guard.apply(before, FASTER));
        rig.advance(6);
        assertNull(rig.guard.offer());
        rig.lock(false);
        rig.locked = 1;
        rig.advance(6);
        assertNull(rig.guard.offer());
        rig.locked = 0;
        rig.runSteadily();
        before = rig.guard.offer();
        rig.key = 0;
        rig.advance(1);
        assertFalse(rig.guard.apply(before, HIGHER));
        rig.key = 1;
        rig.advance(6);
        assertNull(rig.guard.offer());
        rig.runSteadily();
        rig.person = 0;
        rig.advance(1);
        assertNull(rig.guard.offer());
        rig.person = 1;
        rig.runSteadily();
        rig.detect = 0;
        rig.advance(6);
        assertNull(rig.guard.offer());
        assertTrue(rig.requests.isEmpty());
    }

    @Test public void rawStatusMustAgreeWithTheCallbackAndAllSafetyChecks() throws Exception {
        for (int[] mutation : new int[][]{{1, 3}, {1, 7}, {1, 8}, {1, 12}, {3, 99}, {5, 90}, {57, 0},
                {58, 1}, {59, 1}, {61, 0}, {62, 15}, {157, 1}, {159, 1}, {163, 1}, {165, 0},
                {173, 11}, {175, 11}, {183, 2}, {193, 0}, {197, 9}, {205, 10}, {214, 0}, {214, 255},
                {216, 1}, {226, 1}, {251, 1}, {255, 0}}) {
            Rig rig = new Rig();
            rig.runSteadily();
            var consent = rig.guard.offer();
            rig.change = mutation[0];
            rig.replace = mutation[1];
            rig.advance(1);
            assertFalse("field " + mutation[0], rig.guard.apply(consent, HIGHER));
            assertTrue(rig.requests.isEmpty());
        }
    }

    @Test public void noStartNoStopNoOutOfRangeAndNoConsentAcrossSessions() throws Exception {
        Rig rig = new Rig();
        rig.targetSpeed = rig.speed = 0;
        rig.lock(false);
        rig.advance(6);
        assertNull(rig.guard.offer());
        rig.targetSpeed = rig.speed = 1;
        rig.targetGrade = rig.grade = 0;
        rig.advance(5);
        var consent = rig.guard.offer();
        assertNotNull(consent);
        assertFalse(rig.guard.apply(consent, SLOWER));
        assertFalse(rig.guard.apply(consent, LOWER));
        rig.targetSpeed = rig.speed = 125;
        rig.targetGrade = rig.grade = 150;
        rig.advance(5);
        assertFalse(rig.guard.apply(consent, HIGHER));
        consent = rig.guard.offer();
        assertNotNull(consent);
        assertFalse(rig.guard.apply(consent, FASTER));
        assertFalse(rig.guard.apply(consent, HIGHER));
        rig.reader.cancel();
        assertNull(rig.reader.adjustments());
        assertFalse(rig.guard.apply(consent, SLOWER));
        Rig next = new Rig();
        next.runSteadily();
        assertFalse(next.guard.apply(consent, SLOWER));
        assertTrue(rig.requests.isEmpty() && next.requests.isEmpty());
    }

    @Test public void missedStaleOrDelayedFramesRevokeConsent() throws Exception {
        Rig rig = new Rig();
        rig.runSteadily();
        var consent = rig.guard.offer();
        rig.advance(26);
        assertFalse(rig.guard.apply(consent, FASTER));
        consent = rig.guard.offer();
        rig.now += 500;
        assertFalse(rig.guard.apply(consent, HIGHER));
        rig.advance(6);
        assertNull(rig.guard.offer());
        assertTrue(rig.requests.isEmpty());
        Rig gap = new Rig();
        gap.runSteadily();
        gap.count++;
        gap.advance(2);
        assertNull(gap.guard.offer());
        Rig frozen = new Rig();
        frozen.runSteadily();
        frozen.freezeClock = true;
        frozen.advance(8);
        assertNull(frozen.guard.offer());
    }

    @Test public void unknownFirmwareOrAnErrorCallbackKeepsTheReaderPassive() throws Exception {
        Rig unknown = new Rig();
        unknown.change = 3;
        unknown.replace = 108;
        unknown.advance(6);
        assertFalse(unknown.guard.supported());
        assertNotNull(unknown.reader.next());
        Rig rig = new Rig();
        rig.runSteadily();
        var consent = rig.guard.offer();
        Parcel event = Parcel.obtain();
        try {
            event.writeInterfaceToken(ACTION.replace("Interface", "Callback"));
            event.writeLong(1);
            rig.callback.transact(2, event, null, IBinder.FLAG_ONEWAY);
        } finally {
            event.recycle();
        }
        assertFalse(rig.guard.apply(consent, FASTER));
        assertFalse(rig.guard.supported());
        assertTrue(rig.requests.isEmpty());
    }

    @Test public void rejectionOrMissingFeedbackNeverRetriesAndRiderOverrideWins() throws Exception {
        for (int failure = 0; failure < 3; ++failure) {
            Rig rig = new Rig();
            rig.runSteadily();
            rig.reject = failure == 0;
            assertEquals(!rig.reject, rig.guard.apply(rig.guard.offer(), FASTER));
            if (failure == 1) rig.targetSpeed = 29;
            rig.advance(18);
            rig.targetSpeed = rig.speed = 32;
            rig.advance(6);
            assertNull(rig.guard.offer());
            assertEquals(Arrays.asList("5=32"), rig.requests);
        }
    }
}

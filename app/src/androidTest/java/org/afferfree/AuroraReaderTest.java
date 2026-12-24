package org.afferfree;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;

import org.afferfree.ControllerCallback.Aurora;
import org.afferfree.client.AfferFree;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class AuroraReaderTest {
    private static final String ACTION = ControllerProbe.action(Machine.AURORA);

    private static Aurora frame(long time, int speed, int grade, int target, int unit) {
        return new Aurora(3006002, 79, time, unit, 125, 150, speed, grade, target, 55);
    }

    private static void deliver(IBinder callback, int size, long time, int speed, int extra) throws Exception {
        Parcel p = Parcel.obtain();
        try {
            p.writeInterfaceToken(ACTION.replace("Interface", "Callback"));
            p.writeInt(1);
            for (int i = 1; i <= size; i++) {
                switch (ControllerProbeTest.TREAD.charAt(i - 1)) {
                    case 'L' -> p.writeLong(time);
                    case 'S' -> p.writeString("OMITTED");
                    case 'A' -> p.writeIntArray(null);
                    case 'B' -> p.writeByteArray(new byte[]{1, 2, 3});
                    case 'I' -> p.writeInt(switch (i) {
                        case 14 -> 125;
                        case 15 -> 150;
                        case 17 -> speed;
                        case 18 -> 37;
                        case 19 -> 65;
                        case 20 -> 55;
                        default -> 0;
                    });
                    default -> fail();
                }
            }
            if (extra > 0) p.writeInt(0);
            if (extra < 0) p.setDataSize(p.dataSize() - 4);
            assertTrue(callback.transact(1, p, null, IBinder.FLAG_ONEWAY));
        } finally {
            p.recycle();
        }
    }

    @Test public void verifiedRegistrationsStreamUntilClosedAndIgnoreLatePackets() throws Exception {
        int[] sizes = {68, 74, 76, 79, 79};
        int index = 0;
        for (int version : new int[]{2040444, 2040490, 3000001, 3004001, 3006002}) {
            int size = sizes[index++];
            AuroraReader reader = new AuroraReader(SystemClock::elapsedRealtime);
            ControllerCallback callback = new ControllerCallback(Machine.AURORA, version, reader);
            assertTrue(reader.attach(callback));
            List<Integer> codes = new ArrayList<>();
            CountDownLatch ready = new CountDownLatch(1);
            Binder stock = new Binder() {
                @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                    codes.add(code);
                    data.enforceInterface(ACTION);
                    assertSame(callback, data.readStrongBinder());
                    if (version != 2040444) assertEquals("reader.test", data.readString());
                    assertEquals(0, data.dataAvail());
                    assertTrue(code == 1 || code == 2);
                    reply.writeNoException();
                    ready.countDown();
                    return true;
                }
            };
            stock.attachInterface(null, ACTION);
            FutureTask<String> result = new FutureTask<>(() -> {
                try {
                    return ControllerProbe.observe(stock, Machine.AURORA, version, "reader.test", callback, 5000);
                } finally {
                    reader.detached();
                }
            });
            new Thread(result).start();
            try {
                assertTrue(ready.await(2, TimeUnit.SECONDS));
                deliver(callback, size, 100, 120, 0); // potentially cached
                for (int i = 1; i <= 24; i++) {
                    deliver(callback, size, 100 + i, 50 + i, 0);
                    AuroraReader.Sample sample = reader.next();
                    Aurora f = sample.frame();
                    assertEquals(size, f.fields());
                    assertEquals(version, f.version());
                    assertEquals(100 + i, f.packetTime());
                    assertEquals(50 + i, f.speed());
                    assertEquals(37, f.grade());
                    assertEquals(65, f.targetSpeed());
                    assertEquals(55, f.targetGrade());
                    assertFalse(reader.summary().contains("OMITTED"));
                }
                if (version == 3006002) callback.finish("Stock service disconnected");
            } finally {
                reader.close();
            }
            assertNotNull(result.get(1, TimeUnit.SECONDS));
            assertEquals(Arrays.asList(1, 2), codes);
            deliver(callback, size, 150, 100, 0);
            assertThrows(IOException.class, reader::next);
        }
    }

    @Test public void truncationAndExtensionsDiscardAnyPendingReadings() throws Exception {
        for (int extra : new int[]{-1, 1}) {
            AuroraReader reader = new AuroraReader(SystemClock::elapsedRealtime);
            ControllerCallback callback = new ControllerCallback(Machine.AURORA, 3004001, reader);
            callback.registered();
            deliver(callback, 79, 100, 1, 0);
            deliver(callback, 79, 101, 2, 0);
            deliver(callback, 79, 102, 3, extra);
            assertTrue(assertThrows(IOException.class, reader::next).getMessage().contains("unexpected"));
        }
    }

    @Test public void stalledControllerAndLateArrivalExpireWithoutWallClockSleeps() throws Exception {
        AtomicLong clock = new AtomicLong(9000);
        AuroraReader reader = new AuroraReader(clock::get);
        reader.onRegistered();
        reader.onReading(frame(1, 60, 50, 65, 0));
        reader.onReading(frame(2, 60, 50, 65, 0));
        assertEquals(9000, reader.next().receivedMs());
        clock.addAndGet(2000);
        reader.onReading(frame(2, 90, 50, 65, 0));
        clock.addAndGet(500);
        assertThrows(IOException.class, reader::next);
        reader.onReading(frame(3, 65, 55, 65, 0));
        assertThrows(IOException.class, reader::next);

        AuroraReader silent = new AuroraReader(clock::get);
        clock.addAndGet(5000);
        assertThrows(IOException.class, silent::next);
        assertFalse(silent.attach(new ControllerCallback(Machine.AURORA, 3004001, silent)));
    }

    @Test public void invalidMeasurementsAndBackwardsTimeClearTheQueue() {
        for (Aurora invalid : new Aurora[]{
                frame(9, 0, 0, 0, 0), frame(0, 0, 0, 0, 0), frame(12, 0, 0, 0, 1),
                frame(12, -1, 0, 0, 0), frame(12, 126, 0, 0, 0), frame(12, 1, 151, 0, 0),
                frame(12, 0, -1, 0, 0), frame(12, 0, 0, 32767, 0),
                new Aurora(3006002, 79, 12, 0, 60, 150, 61, 50, 60, 55),
                new Aurora(3006002, 79, 12, 0, 125, 150, 60, 50, 65, -1)}) {
            AuroraReader reader = new AuroraReader(SystemClock::elapsedRealtime);
            reader.onRegistered();
            reader.onReading(frame(10, 50, 50, 60, 0));
            reader.onReading(frame(11, 51, 50, 60, 0));
            reader.onReading(invalid);
            assertThrows(IOException.class, reader::next);
        }
    }

    @Test public void onlyFreshConsistentEquipmentBundlesPass() {
        AuroraReader.Sample reading = new AuroraReader.Sample(frame(75, 60, 50, 65, 0), SystemClock.elapsedRealtime());
        Bundle good = new Bundle();
        reading.writeTo(good);
        assertEquals(reading, AuroraReader.Sample.fromBundle(good));
        assertEquals(6.0, good.getDouble(AfferFree.SPEED_MPH), 0.0);
        assertEquals(5.0, good.getDouble(AfferFree.GRADE_PERCENT), 0.0);
        assertEquals(6.5, good.getDouble(AfferFree.TARGET_SPEED_MPH), 0.0);
        assertEquals(5.5, good.getDouble(AfferFree.TARGET_GRADE_PERCENT), 0.0);
        assertFalse(good.getBoolean(AfferFree.SPEED_UNIT_CONFIRMED, true));
        assertFalse(good.containsKey(AfferFree.SAFETY_KEY));
        assertFalse(good.containsKey(AfferFree.WATTS));
        for (String key : good.keySet()) {
            if (key.equals(AfferFree.MAX_SPEED_MPH) || key.equals(AfferFree.MAX_GRADE_PERCENT)) continue;
            Bundle missing = new Bundle(good);
            missing.remove(key);
            assertNull(key, AuroraReader.Sample.fromBundle(missing));
        }
        Bundle changed = new Bundle(good);
        changed.putInt(AfferFree.STOCK_VERSION, 3006003);
        assertNull(AuroraReader.Sample.fromBundle(changed));
        changed = new Bundle(good);
        changed.putDouble(AfferFree.SPEED_MPH, 6.5);
        assertNull(AuroraReader.Sample.fromBundle(changed));
        changed = new Bundle(good);
        changed.putLong(AfferFree.RECEIVED_MS, SystemClock.elapsedRealtime() - 3000);
        assertNull(AuroraReader.Sample.fromBundle(changed));
    }

    @Test public void stockActionsAndTabletNameCannotSubstituteForPlatformIdentity() {
        assertTrue(Machine.liveAurora(k -> k.equals(Machine.PLATFORM) ? " AURORA " : "aurora-refresh"));
        assertTrue(Machine.liveAurora(k -> k.equals(Machine.PLATFORM) ? null : "aurora"));
        for (String name : new String[]{null, "G700", "prism", "titan", "aurora-unknown", "aurora-refresh-sim",
                "aurora-bootloader", "aurora-bl", "aurora-fake", ACTION}) {
            assertFalse(name, Machine.liveAurora(k -> k.equals(Machine.PLATFORM) ? name : null));
        }
        assertFalse(Machine.liveAurora(k -> k.equals(Machine.PLATFORM) ? "aurora" : "aurora-refresh-sim"));
    }
}

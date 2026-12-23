package org.afferfree;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class ControllerProbeTest {
    // Ordered writes from the five comparison layouts. No production parcel writer is used.
    private static final String TREAD = "LSSSSIASISLIIIIIIIIIIILLSSSIALIIIIIIIIIIBIIISSIIIIIISSIIIIIIIIIIIIIIIIIISIIIIII";
    private static final String ROW = "IFFAIIFIFFISFSFBLFIFIIIFIFIIIFIFISIFIIIIIIIIIIIISSSIIIIIIIISIIIIIIIIIIIIIIIIIIFFIIII";

    private static void fixture(Parcel p, String fields) {
        for (int i = 0; i < fields.length(); i++) {
            switch (fields.charAt(i)) {
                case 'L' -> p.writeLong(100000000L);
                case 'F' -> p.writeFloat(123.5f);
                case 'I' -> p.writeInt(i + 1);
                case 'A' -> p.writeIntArray(new int[]{1, 2, 3});
                case 'B' -> p.writeByteArray(new byte[]{1, 2, 3});
                case 'S' -> p.writeString(i % 2 == 0 ? null : "PRIVATE");
                default -> fail();
            }
        }
    }

    private static void phoenix(Parcel p) {
        for (int i = 0; i < 2; i++) {
            p.writeInt(28);
            fixture(p, "IIFFFIF");
        }
    }

    private static String check(Machine machine, int version, Consumer<Parcel> data) throws Exception {
        String action = ControllerProbe.action(machine);
        List<Integer> transactions = new ArrayList<>();
        ControllerCallback listener = new ControllerCallback(machine, version);
        Binder service = new Binder() {
            @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) throws RemoteException {
                transactions.add(code);
                assertEquals(0, flags);
                in.enforceInterface(action);
                IBinder callback = in.readStrongBinder();
                assertSame(listener, callback);
                if (version != 2040444) assertEquals("test", in.readString());
                assertEquals(0, in.dataAvail());
                if (code == 1 && data != null) {
                    Parcel event = Parcel.obtain();
                    try {
                        event.writeInterfaceToken(action.replace("Interface", "Callback"));
                        event.writeInt(1);
                        data.accept(event);
                        assertTrue(callback.transact(1, event, null, IBinder.FLAG_ONEWAY));
                    } finally {
                        event.recycle();
                    }
                }
                out.writeNoException();
                return true;
            }
        };
        service.attachInterface(null, action);
        String report = ControllerProbe.observe(service, machine, version, "test", listener, 10);
        assertEquals(Arrays.asList(1, 2), transactions);
        assertFalse(report.contains("PRIVATE"));
        return report;
    }

    @Test public void auroraAndCaesarAcrossAllFiveBuilds() throws Exception {
        int[] fields = {68, 74, 76, 79, 79};
        int index = 0;
        for (int version : new int[]{2040444, 2040490, 3000001, 3004001, 3006002}) {
            String layout = TREAD.substring(0, fields[index++]);
            String treadmill = check(Machine.AURORA, version, p -> fixture(p, layout));
            assertTrue(treadmill, treadmill.contains(layout.length() + " fields · raw speed 17 · raw incline 18"));
            String row = check(Machine.CAESAR, version, p -> fixture(p, ROW));
            assertTrue(row, row.contains("84 fields · power 123.5 · stroke rate 25"));
        }
    }

    @Test public void phoenixHonorsTheLengthAndBothOptionalArrays() throws Exception {
        for (int version : new int[]{3004001, 3006002}) {
            assertTrue(check(Machine.PHOENIX, version, ControllerProbeTest::phoenix).contains("2 channels"));
        }
        assertTrue(check(Machine.PHOENIX, 3006002, p -> {
            phoenix(p);
            p.writeIntArray(null);
            p.writeIntArray(new int[]{42, 43});
        }).contains("array 1 null · array 2 [2]"));
        assertTrue(check(Machine.PHOENIX, 3006002, p -> {
            phoenix(p);
            p.writeIntArray(new int[]{7});
        }).contains("array 1 [1]"));
        assertTrue(check(Machine.PHOENIX, 3006002, p -> p.writeInt(32)).contains("unexpected"));
        assertTrue(check(Machine.PHOENIX, 3006002, p -> {
            phoenix(p);
            p.writeInt(Integer.MAX_VALUE);
        }).contains("unexpected"));
    }

    @Test public void silentMalformedAndUnverifiedServicesDoNotLeaveAListener() throws Exception {
        assertTrue(check(Machine.CAESAR, 3006002, null).contains("no data"));
        assertTrue(check(Machine.AURORA, 3006002, p -> fixture(p, TREAD.substring(0, 68))).contains("unexpected"));
        assertFalse(ControllerProbe.supported(Machine.CAESAR, 3006003));
        assertFalse(ControllerProbe.supported(Machine.PHOENIX, 3000001));
        assertFalse(ControllerProbe.supported(Machine.V3, 3006002));
        Binder wrong = new Binder() {
            @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
                fail("Unexpected transaction");
                return false;
            }
        };
        wrong.attachInterface(null, "wrong");
        assertTrue(ControllerProbe.observe(wrong, Machine.AURORA, 3006002, "test",
                new ControllerCallback(Machine.AURORA, 3006002), 10).contains("skipped"));
    }
}

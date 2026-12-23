package org.afferfree;

import android.os.Binder;
import android.os.Parcel;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Consume a single stock callback. Retain only field counts and non-identifying numeric readings. */
final class ControllerCallback extends Binder {
    private final Machine machine;
    private final int version;
    private final String descriptor;
    private final CountDownLatch ready = new CountDownLatch(1);
    private final AtomicReference<String> result = new AtomicReference<>();

    ControllerCallback(Machine machine, int version) {
        this.machine = machine;
        this.version = version;
        descriptor = ControllerProbe.action(machine).replace("Interface", "Callback");
        attachInterface(null, descriptor);
    }

    void finish(String value) {
        if (result.compareAndSet(null, value)) ready.countDown();
    }

    String await(long millis) throws InterruptedException {
        ready.await(millis, TimeUnit.MILLISECONDS);
        finish("Registered · no data callback");
        return result.get();
    }

    @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
        if (code == INTERFACE_TRANSACTION && out != null) {
            out.writeString(descriptor);
            return true;
        }
        if (code != FIRST_CALL_TRANSACTION) return false;
        in.enforceInterface(descriptor);
        if (result.get() != null) return true;
        try {
            require(in.dataAvail() <= 65536 && readInt(in) == 1);
            String summary = machine == Machine.PHOENIX ? phoenix(in) : equipment(in);
            require(in.dataAvail() == 0);
            finish("Received · " + summary);
        } catch (RuntimeException invalid) {
            finish("Received · unexpected callback layout");
        }
        return true;
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid callback");
    }

    private static int readInt(Parcel in) {
        require(in.dataAvail() >= 4);
        return in.readInt();
    }

    private static void skip(Parcel in, int bytes) {
        require(bytes >= 0 && bytes <= in.dataAvail());
        in.setDataPosition(in.dataPosition() + bytes);
    }

    // Skip variable-length fields in place, without allocating arrays or decoding identifiers.
    private static int array(Parcel in, int width, int terminator) {
        int count = readInt(in);
        if (count == -1) return count;
        require(count >= 0 && count <= 65536);
        skip(in, (count * width + terminator + 3) & ~3);
        return count;
    }

    private String phoenix(Parcel in) {
        for (int channel = 0; channel < 2; channel++) {
            // Byte count excludes its own word. Each channel is int, int, float x3, int, float.
            require(readInt(in) == 28);
            skip(in, 28);
        }
        String summary = "Phoenix · 2 channels";
        if (version == 3006002) {
            for (int i = 1; i <= 2 && in.dataAvail() > 0; i++) {
                int size = array(in, 4, 0);
                summary += " · array " + i + " " + (size == -1 ? "null" : "[" + size + "]");
            }
        }
        return summary;
    }

    private String equipment(Parcel in) {
        boolean row = machine == Machine.CAESAR;
        int fields = row ? 84 : switch (version) {
            case 2040444 -> 68;
            case 2040490 -> 74;
            case 3000001 -> 76;
            default -> 79;
        };
        int first = 0, second = 0;
        for (int field = 1; field <= fields; field++) {
            // All other fields occupy one word (int, float or boolean).
            if (row) {
                switch (field) {
                    case 4 -> array(in, 4, 0);
                    case 12, 14, 34, 49, 50, 51, 60 -> array(in, 2, 2);
                    case 16 -> array(in, 1, 0);
                    case 17 -> skip(in, 8);
                    case 18 -> first = readInt(in);
                    case 25 -> second = readInt(in);
                    default -> skip(in, 4);
                }
            } else {
                switch (field) {
                    case 1, 11, 23, 24, 30 -> skip(in, 8);
                    case 2, 3, 4, 5, 8, 10, 25, 26, 27, 45, 46, 53, 54, 73 -> array(in, 2, 2);
                    case 7, 29 -> array(in, 4, 0);
                    case 41 -> array(in, 1, 0);
                    case 17 -> first = readInt(in);
                    case 18 -> second = readInt(in);
                    default -> skip(in, 4);
                }
            }
        }
        if (row) {
            float power = Float.intBitsToFloat(first);
            require(!Float.isNaN(power) && !Float.isInfinite(power));
            return "Caesar · 84 fields · power " + power + " · stroke rate " + second;
        }
        return "Aurora · " + fields + " fields · raw speed " + first + " · raw incline " + second;
    }
}

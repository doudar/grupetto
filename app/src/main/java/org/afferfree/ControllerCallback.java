package org.afferfree;

import android.os.Binder;
import android.os.Parcel;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Parse the verified stock callbacks without retaining strings, identifiers or packet arrays. */
public final class ControllerCallback extends Binder {
    public record Aurora(int version, int fields, long packetTime, int unit, int maxSpeed, int maxGrade,
                         int speed, int grade, int targetSpeed, int targetGrade) {
        public String summary() {
            return "Aurora · " + fields + " fields · raw speed " + speed + " · raw incline " + grade;
        }
    }

    interface Listener {
        void onRegistered();
        void onReading(Aurora frame);
        void onEnd(String reason);
    }

    private final Listener listener;
    private final Machine machine;
    private final int version;
    private final String descriptor;
    private final CountDownLatch ready = new CountDownLatch(1);
    private final AtomicReference<String> result = new AtomicReference<>();

    ControllerCallback(Machine machine, int version) {
        this(machine, version, null);
    }

    ControllerCallback(Machine machine, int version, Listener listener) {
        this.listener = listener;
        this.machine = machine;
        this.version = version;
        descriptor = ControllerProbe.action(machine).replace("Interface", "Callback");
        attachInterface(null, descriptor);
    }

    void finish(String value) {
        if (result.compareAndSet(null, value)) {
            if (listener != null) listener.onEnd(value);
            ready.countDown();
        }
    }

    boolean finished() { return result.get() != null; }

    void registered() {
        if (listener != null && !finished()) listener.onRegistered();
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
            if (machine == Machine.AURORA) {
                Aurora frame = aurora(in);
                require(in.dataAvail() == 0);
                if (listener == null) finish("Received · " + frame.summary());
                else if (result.get() == null) listener.onReading(frame);
            } else {
                String summary = machine == Machine.PHOENIX ? phoenix(in) : row(in);
                require(in.dataAvail() == 0);
                finish("Received · " + summary);
            }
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

    static int auroraFields(int version) {
        return switch (version) {
            case 2040444 -> 68;
            case 2040490 -> 74;
            case 3000001 -> 76;
            case 3004001, 3006002 -> 79;
            default -> throw new IllegalArgumentException("Unknown Aurora layout");
        };
    }

    private Aurora aurora(Parcel in) {
        int fields = auroraFields(version);
        require(in.dataAvail() >= 8);
        long time = in.readLong();
        int unit = 0, maxSpeed = 0, maxGrade = 0, speed = 0, grade = 0, targetSpeed = 0, targetGrade = 0;
        for (int field = 2; field <= fields; field++) {
            switch (field) {
                case 11, 23, 24, 30 -> skip(in, 8);
                case 2, 3, 4, 5, 8, 10, 25, 26, 27, 45, 46, 53, 54, 73 -> array(in, 2, 2);
                case 7, 29 -> array(in, 4, 0);
                case 41 -> array(in, 1, 0);
                case 12 -> unit = readInt(in);
                case 14 -> maxSpeed = readInt(in);
                case 15 -> maxGrade = readInt(in);
                case 17 -> speed = readInt(in);
                case 18 -> grade = readInt(in);
                case 19 -> targetSpeed = readInt(in);
                case 20 -> targetGrade = readInt(in);
                default -> skip(in, 4);
            }
        }
        return new Aurora(version, fields, time, unit, maxSpeed, maxGrade, speed, grade, targetSpeed, targetGrade);
    }

    private String row(Parcel in) {
        int first = 0, second = 0;
        for (int field = 1; field <= 84; field++) {
            switch (field) {
                case 4 -> array(in, 4, 0);
                case 12, 14, 34, 49, 50, 51, 60 -> array(in, 2, 2);
                case 16 -> array(in, 1, 0);
                case 17 -> skip(in, 8);
                case 18 -> first = readInt(in);
                case 25 -> second = readInt(in);
                default -> skip(in, 4);
            }
        }
        float power = Float.intBitsToFloat(first);
        require(!Float.isNaN(power) && !Float.isInfinite(power));
        return "Caesar · 84 fields · power " + power + " · stroke rate " + second;
    }
}

package org.afferfree.protocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Peloton Tread (Prism) discovery and command framing. */
public final class Prism {
    public static final int VENDOR = 0x317e, PRODUCT = 0xa004, BAUD = 115200;
    public static final int PRODUCT_L = 0xa00e, PRODUCT_B = 0xa00f;
    public static final int SIZE = 256, LEGACY_SIZE = 206, INTERVAL_MS = 50, TIMEOUT_MS = 150;
    public static final int VALID_FOOTERS = 3, SLEEP_LOCK = 7, DUAL_KNOB = 8, ADC_CALIBRATION = 9;
    public final int major, minor, statusSize;
    private final byte[] features;

    public Prism(byte[] response) {
        ByteBuffer b = ByteBuffer.wrap(response);
        if (response.length != SIZE || b.getInt(0) != 0xdeadfeed || b.getInt(4) != 0xc0ffeec0) {
            throw new IllegalArgumentException("Expected a Prism platform reply");
        }
        // Prism reverses each version pair and encodes both shorts little-endian.
        b.order(ByteOrder.LITTLE_ENDIAN);
        major = b.getShort(26) & 0xffff;
        minor = b.getShort(24) & 0xffff;
        if (major == 0 || major > 99 || minor > 999) {
            throw new IllegalArgumentException("Invalid Prism firmware version");
        }
        statusSize = major > 2 || major == 2 && minor >= 22 ? SIZE : LEGACY_SIZE;
        features = major > 2 || major == 2 && minor >= 30
                ? Arrays.copyOfRange(response, 32, 48) : new byte[16];
        if (supports(VALID_FOOTERS) && (b.order(ByteOrder.BIG_ENDIAN).getInt(252) != 0xfeeddead
                || (byte) checksum(response, 251) != response[251])) {
            throw new IllegalArgumentException("Invalid Prism platform footer");
        }
    }

    public boolean supports(int bit) {
        return bit >= 0 && bit < 128 && (features[bit / 8] & (1 << (bit % 8))) != 0;
    }

    /** The original controller must identify itself consistently in two checked replies. */
    boolean checkedOriginalStatus(ByteBuffer status) {
        return supports(VALID_FOOTERS) && major == 2 && (minor == 50 || minor == 74)
                && Short.reverseBytes(status.getShort(108)) == major
                && Short.reverseBytes(status.getShort(110)) == minor;
    }

    public static byte[] identify() { return Titan.identify(); }

    /** A zero payload leaves the machine's inactivity timer alone. */
    public static byte[] poll() { return command(0xf7f602f4, 1, 0); }

    static short checksum(byte[] frame, int length) {
        int sum = 0;
        for (int i = 0; i < length; i++) sum += frame[i] & 255;
        return (short) sum;
    }

    private static byte[] command(int id, int size, int value) {
        ByteBuffer b = ByteBuffer.allocate(88).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0xc0defeed).putInt(id).putInt(size).putInt(2).put((byte) value);
        b.putShort(80, checksum(b.array(), 80));
        b.putInt(84, 0xdeadbeef);
        return b.array();
    }
}

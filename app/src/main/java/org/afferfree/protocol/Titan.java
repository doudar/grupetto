package org.afferfree.protocol;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Identification reply for a Bike+ in application mode. */
public final class Titan {
    public static final int VENDOR = 0x317e, PRODUCT = 0xa005, BAUD = 115200;
    public static final int SIZE = 256, INTERVAL_MS = 33, TIMEOUT_MS = 100;
    public static final int LOGS = 0, POWER_FOLLOW = 1, CRASH_LOG = 2, IMMERSIVE = 3,
            FORMAT_V2 = 4, HOMING_V2 = 5, INPUT_64 = 7;

    private final byte[] features;
    public final String serial;
    public final int major, minor, bootMajor, bootMinor;

    public Titan(byte[] response) {
        ByteBuffer b = ByteBuffer.wrap(response);
        if (response.length != SIZE || b.getInt(0) != 0xdeadfeed
                || b.getInt(4) != 0xdeadbeef || b.getInt(50) == 0xf1fff0f3) {
            throw new IllegalArgumentException("Expected a Titan platform reply");
        }
        serial = new String(response, 8, 16, StandardCharsets.ISO_8859_1).trim();
        major = b.getShort(24);
        minor = b.getShort(26);
        bootMajor = b.getShort(28);
        bootMinor = b.getShort(30);
        features = major > 5 || (major == 5 && minor >= 5)
                ? Arrays.copyOfRange(response, 32, 48) : new byte[16];
    }

    public boolean supports(int bit) {
        return bit >= 0 && bit < 128 && (features[bit / 8] & (1 << (bit % 8))) != 0;
    }

    public static byte[] identify() { return packet(0x0026); }
    public static byte[] poll() { return packet(0x5259); }

    // The two middle bytes are an ordered pair, not a computed checksum.
    static byte[] packet(int pair, byte... payload) {
        if (payload.length > 60) throw new IllegalArgumentException("Payload exceeds 60 bytes");
        byte[] data = new byte[4 + payload.length];
        data[0] = (byte) 0xf5;
        data[1] = (byte) (pair >>> 8);
        data[2] = (byte) pair;
        data[3] = (byte) 0xf6;
        System.arraycopy(payload, 0, data, 4, payload.length);
        return data;
    }
}

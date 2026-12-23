package org.afferfree.protocol;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;

/** FlatIron 317e:a00b. The only request implemented here is the ride-data read. */
public final class FlatironSession implements AutoCloseable {
    public static final int PRODUCT = 0xa00b, BAUD = 115200, INTERVAL_MS = 33;
    public static final int RESPONSE = 13;
    private static final int TIMEOUT_MS = 200, PACKET = 64;
    private static final int[] POSITION = {0, 10, 18, 51, 62, 104, 115, 154, 179, 204,
            220, 259, 308, 330, 420, 484, 524, 600, 639, 640};
    private static final float[] LEVEL = {0, 10, 10.5f, 14.3f, 17, 22.1f, 23.6f, 27.8f, 31.4f,
            34.7f, 37.3f, 41.9f, 48.6f, 51.9f, 63.7f, 71.7f, 77.8f, 90.7f, 99.2f, 100};

    public static final class Status {
        public final int rpm, brakePosition, watts, systemState, resistance;

        private final byte[] packet;

        public byte[] bytes() { return packet.clone(); }

        private Status(byte[] reply, int level) {
            packet = reply.clone();
            rpm = reply[5] & 255;
            brakePosition = word(reply, 6);
            watts = word(reply, 8);
            systemState = reply[10] & 255;
            resistance = level;
        }
    }

    private final Transport port;
    private final Exchange.Clock now;
    private final byte[] chunk = new byte[PACKET], encoded = new byte[RESPONSE + 1], reply = new byte[RESPONSE];
    private int sequence, level = -1;
    private long last;
    private double position;
    private boolean closed;

    public FlatironSession(Transport port) { this(port, System::nanoTime); }

    FlatironSession(Transport port, Exchange.Clock now) {
        this.port = port;
        this.now = now;
    }

    private static int word(byte[] data, int index) {
        return (data[index] & 255) << 8 | (data[index + 1] & 255);
    }

    // CRC-16/KERMIT, sent high byte first, over the unencoded header and payload.
    static int crc(byte[] data, int length) {
        int crc = 0;
        for (int i = 0; i < length; i++) {
            crc ^= data[i] & 255;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc >>> 1) ^ ((crc & 1) == 0 ? 0 : 0x8408);
            }
        }
        return crc;
    }

    /** One zero-terminated COBS message, padded to the controller's 64-byte write size. */
    static byte[] request(int sequence) {
        byte[] read = {(byte) sequence, 0, 2, 0, 0, 0, 0};
        int check = crc(read, 5);
        read[5] = (byte) (check >>> 8);
        read[6] = (byte) check;
        byte[] packet = new byte[PACKET];
        int code = 0;
        for (int i = 1; i <= read.length; i++) {
            if (read[i - 1] == 0) {
                packet[code] = (byte) (i - code);
                code = i;
            } else {
                packet[i] = read[i - 1];
            }
        }
        packet[code] = (byte) (read.length + 1 - code);
        return packet;
    }

    private void readMessage() throws IOException {
        int used = 0, total = 0;
        long deadline = now.getAsLong() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
        while (total < 2 * PACKET) {
            long left = deadline - now.getAsLong();
            int n = left <= 0 ? 0 : port.read(chunk, (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
            if (n <= 0) throw new SocketTimeoutException("FlatIron ride data timed out");
            if (n > chunk.length) throw new IOException("Oversized FlatIron packet");
            total += n;
            for (int i = 0; i < n; i++) {
                if (chunk[i] == 0) {
                    if (used == 0) continue; // FTDI may deliver the previous packet's zero padding separately.
                    if (used != encoded.length) throw new IOException("Short FlatIron reply");
                    for (; i < n; i++) if (chunk[i] != 0) throw new IOException("Unexpected FlatIron data");
                    return;
                }
                if (used == encoded.length) throw new IOException("Oversized FlatIron reply");
                encoded[used++] = chunk[i];
            }
        }
        throw new IOException("Missing FlatIron terminator");
    }

    private void decode(int expected) throws IOException {
        int code = 0;
        for (int i = 0; i < encoded.length; i++) {
            if (i == code) {
                code += encoded[i] & 255;
                if (i > 0) reply[i - 1] = 0;
            } else {
                reply[i - 1] = encoded[i];
            }
        }
        if (code != encoded.length) throw new IOException("Invalid FlatIron framing");
        validate(reply, expected);
    }

    /** A capture stores one decoded reply per reading. There are no timestamps for smoothing. */
    public static Status replay(byte[] frame) throws IOException {
        if (frame.length != RESPONSE) throw new IOException("Incomplete FlatIron reply");
        validate(frame, frame[0] & 255);
        return new Status(frame, (int) Math.round(interpolate(word(frame, 6))));
    }

    private static void validate(byte[] reply, int expected) throws IOException {
        if (crc(reply, 11) != word(reply, 11)) {
            throw new IOException("Invalid FlatIron framing or checksum");
        }
        if ((reply[0] & 255) != expected || reply[1] != 4 || reply[2] != 2 || reply[3] != 0 || reply[4] != 6) {
            throw new IOException("Unexpected FlatIron ride-data acknowledgement");
        }
        if ((reply[5] & 255) > 250 || word(reply, 8) > 2500 || word(reply, 6) > 640) {
            throw new IOException("FlatIron reading out of range");
        }
    }

    /** Session-local brake filter and 20-point resistance curve. Keep raw position and watts available. */
    private int resistance(int brake) {
        long time = now.getAsLong();
        double elapsed = Math.max(0, time - last) / 1e9;
        last = time;
        if (level < 0) position = brake;
        else position += (brake - position) * elapsed / (0.15 + elapsed);
        double value = interpolate(position);
        if (level < 0 || Math.abs(value - level) >= 0.75) level = (int) Math.round(value);
        return level;
    }

    private static double interpolate(double position) {
        int hi = 1;
        while (hi < POSITION.length - 1 && position > POSITION[hi]) hi++;
        int lo = hi - 1;
        double fraction = (position - POSITION[lo]) / (POSITION[hi] - POSITION[lo]);
        return LEVEL[lo] + fraction * (LEVEL[hi] - LEVEL[lo]);
    }

    public synchronized Status poll() throws IOException {
        if (closed) throw new IOException("Port closed");
        int expected = sequence;
        sequence = (sequence + 1) & 255;
        port.write(request(expected));
        readMessage();
        decode(expected);
        return new Status(reply, resistance(word(reply, 6)));
    }

    @Override public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            port.close();
        }
    }
}

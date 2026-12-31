package org.afferfree.protocol;

import java.io.IOException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/** Polls the original Bike in complete rounds. Never reuse a partial round after an I/O failure. */
public final class V1Session implements AutoCloseable {
    private final Transport port;
    private boolean closed;

    public V1Session(Transport port) { this.port = port; }

    /** Read a complete frame for a fixed sensor query, over serial or Android SensorData. */
    @FunctionalInterface
    public interface Reader {
        byte[] query(V1.Query query) throws IOException;
    }

    public static V1Status readRound(Reader reader) throws IOException {
        try {
            byte[] rpm = reader.query(V1.Query.RPM);
            if (rpm.length > 0 && (rpm[0] & 255) == 0xe1) return V1.combined(rpm);
            V1.Query.RPM.decode(rpm);
            byte[] power = reader.query(V1.Query.POWER);
            V1.Query.POWER.decode(power);
            byte[] adc = reader.query(V1.Query.ADC);
            V1.Query.ADC.decode(adc);
            return V1.sample(rpm, power, adc, reader.query(V1.Query.RESISTANCE));
        } catch (IllegalArgumentException e) {
            // A rejected frame does not imply the SensorData service disconnected.
            ProtocolException invalid = new ProtocolException(e.getMessage());
            invalid.initCause(e);
            throw invalid;
        }
    }

    public synchronized V1Status poll() throws IOException {
        if (closed) throw new IOException("Bike port closed");
        try {
            return readRound(this::query);
        } catch (IOException e) {
            try { close(); } catch (IOException suppressed) { e.addSuppressed(suppressed); }
            throw e;
        }
    }

    private byte[] query(V1.Query query) throws IOException {
        port.write(query.request());
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(V1.TIMEOUT_MS);
        byte[] frame = new byte[11], part = new byte[64];
        int used = 0;
        while (true) {
            long left = end - System.nanoTime();
            int n = left <= 0 ? 0 : port.read(part, (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
            if (n <= 0) throw new SocketTimeoutException("Bike timeout reading " + query);
            if (n > frame.length - used) throw new IOException("Oversized Bike reply");
            System.arraycopy(part, 0, frame, used, n);
            used += n;
            if (used < 3) continue;
            int expected = (frame[2] & 255) + 5;
            if (expected > frame.length || used > expected) throw new IOException("Invalid Bike reply size");
            if (used < expected) continue;
            return Arrays.copyOf(frame, used);
        }
    }

    @Override public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            port.close();
        }
    }
}

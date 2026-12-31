package org.afferfree.protocol;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** Serializes transactions on one connection. Reconnect with a fresh session after I/O failure. */
public final class BikeSession implements AutoCloseable {
    private final Transport port;
    private final Exchange.Clock now;
    private long received;
    private BikeStatus current;
    private Titan platform;
    private boolean closed;

    public BikeSession(Transport port) { this(port, System::nanoTime); }

    BikeSession(Transport port, Exchange.Clock now) {
        this.port = port;
        this.now = now;
    }

    public synchronized Titan connect() throws IOException {
        if (closed) throw new IOException("Port closed");
        platform = null;
        current = null;
        try {
            platform = new Titan(exchange(Titan.identify(), Titan.SIZE, Titan.IDENTIFY_TIMEOUT_MS));
            return platform;
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    public synchronized BikeStatus poll() throws IOException {
        requireConnected();
        current = null;
        byte[] frame = exchange(Titan.poll(), Titan.SIZE, Titan.TIMEOUT_MS);
        try {
            current = new BikeStatus(frame, platform);
            received = now.getAsLong();
            return current;
        } catch (IllegalArgumentException e) {
            platform = null;
            throw new IOException(e.getMessage(), e);
        }
    }

    public synchronized BikeStatus snapshot() {
        long age = now.getAsLong() - received;
        if (age < 0 || age > TimeUnit.MILLISECONDS.toNanos(500)) current = null;
        return current;
    }

    /** Only the resistance operation is exposed to Grupetto. No commands queue across a reconnect. */
    public synchronized void setResistance(int value) throws IOException {
        requireConnected();
        if (value < 0 || value > 100) throw new IllegalArgumentException("Resistance outside 0..100");
        if (snapshot() == null) throw new IOException("Waiting for fresh Bike+ data");
        if (current.targetWatts != null || (platform.is511() && current.powerMode != 0)) {
            throw new IOException("Stop Bike+ power mode before setting resistance");
        }
        exchange(Titan.packet(0x6459, (byte) value), 0, Titan.TIMEOUT_MS);
    }

    private void requireConnected() throws IOException {
        if (platform == null || closed) throw new IOException("No identified Titan controller");
    }

    private byte[] exchange(byte[] command, int size, int timeoutMs) throws IOException {
        try {
            return Exchange.request(port, command, size, timeoutMs, now);
        } catch (IOException e) {
            current = null;
            platform = null;
            throw e;
        }
    }

    @Override public synchronized void close() throws IOException {
        current = null;
        platform = null;
        if (!closed) {
            closed = true;
            port.close();
        }
    }
}

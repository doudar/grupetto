package org.afferfree.protocol;

import java.io.IOException;

/** Serialized Prism transactions. A failed request invalidates this connection. */
public final class TreadSession implements AutoCloseable {
    private final Transport port;
    private final Exchange.Clock now;
    private Prism platform;
    private boolean closed;

    public TreadSession(Transport port) { this(port, System::nanoTime); }

    TreadSession(Transport port, Exchange.Clock now) {
        this.port = port;
        this.now = now;
    }

    public synchronized Prism connect() throws IOException {
        if (closed) throw new IOException("Port closed");
        platform = null;
        try {
            platform = new Prism(Exchange.request(port, Prism.identify(), Prism.SIZE,
                    Prism.TIMEOUT_MS, now));
            return platform;
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    public synchronized TreadStatus poll() throws IOException {
        if (platform == null || closed) throw new IOException("No identified Prism controller");
        try {
            byte[] reply = Exchange.request(port, Prism.poll(), platform.statusSize, Prism.TIMEOUT_MS, now);
            return new TreadStatus(reply, platform.supports(Prism.VALID_FOOTERS));
        } catch (IOException | IllegalArgumentException e) {
            platform = null;
            throw new IOException(e.getMessage(), e);
        }
    }

    @Override public synchronized void close() throws IOException {
        platform = null;
        if (!closed) {
            closed = true;
            port.close();
        }
    }
}

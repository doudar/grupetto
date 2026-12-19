package org.afferfree.protocol;

import java.nio.ByteBuffer;

/** Only the fixed telemetry fields used by Grupetto. Both Titan layouts share this prefix. */
public final class BikeStatus {
    public final int rpm, powerRaw, resistance, target;

    BikeStatus(byte[] frame) {
        if (frame.length != Titan.SIZE) throw new IllegalArgumentException("Expected 256 bytes");
        ByteBuffer data = ByteBuffer.wrap(frame);
        if (data.getInt(0) != 0xdeadbeef || data.getInt(252) != 0xccddeeff) {
            throw new IllegalArgumentException("Bad status markers");
        }
        rpm = data.getInt(32);
        resistance = data.getInt(36);
        target = data.getInt(40);
        powerRaw = data.getInt(68);
        // Don't feed a clamped invalid measurement into resistance control.
        if (rpm < 0 || rpm > 250 || resistance < 0 || resistance > 100 ||
                target < 0 || target > 100 || powerRaw < 0 || powerRaw > 250000) {
            throw new IllegalArgumentException("Bike+ reading outside sensor range");
        }
    }
}

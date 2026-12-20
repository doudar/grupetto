package org.afferfree.protocol;

import java.nio.ByteBuffer;

/** Only the fixed telemetry fields used by Grupetto. Both Titan layouts share this prefix. */
public final class BikeStatus {
    public final int rpm, powerRaw, resistance, target, position;
    public final Integer targetWatts;

    BikeStatus(byte[] frame) {
        if (frame.length != Titan.SIZE) throw new Titan.InvalidReply("status-length");
        ByteBuffer data = ByteBuffer.wrap(frame);
        if (data.getInt(0) != 0xdeadbeef) throw new Titan.InvalidReply("status-header");
        if (data.getInt(252) != 0xccddeeff) throw new Titan.InvalidReply("status-trailer");
        rpm = data.getInt(32);
        resistance = data.getInt(36);
        target = data.getInt(40);
        position = data.getInt(48);
        powerRaw = data.getInt(68);
        targetWatts = frame[240] == 0 ? null : data.getShort(241) & 0xffff;
        // Don't feed a clamped invalid measurement into resistance control.
        if (rpm < 0 || rpm > 250 || resistance < 0 || resistance > 100 ||
                target < 0 || target > 100 || powerRaw < 0 || powerRaw > 250000) {
            throw new IllegalArgumentException("Bike+ reading outside sensor range");
        }
    }
}

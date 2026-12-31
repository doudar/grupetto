package org.afferfree.protocol;

import java.nio.ByteBuffer;

/** Only the fixed telemetry fields used by Grupetto. Both Titan layouts share this prefix. */
public final class BikeStatus {
    public final int rpm, powerRaw, resistance, target, position;
    public final int motorDriverId, loadCellId, powerMode;
    public final Integer targetWatts;
    public final float powerTargetResistance;

    BikeStatus(byte[] frame, Titan platform) {
        if (frame.length != Titan.SIZE) throw new Titan.InvalidReply("status-length");
        ByteBuffer data = ByteBuffer.wrap(frame);
        if (data.getInt(0) != 0xdeadbeef) throw new Titan.InvalidReply("status-header");
        if (data.getInt(252) != 0xccddeeff) throw new Titan.InvalidReply("status-trailer");
        platform.checkStatusVersion(data);
        motorDriverId = platform.motorDriverId;
        loadCellId = platform.is511() ? frame[238] & 255 : -1;
        rpm = data.getInt(32);
        resistance = data.getInt(36);
        target = data.getInt(40);
        position = data.getInt(48);
        powerRaw = data.getInt(68);
        powerMode = frame[240] & 255;
        targetWatts = powerMode == 1 ? data.getShort(241) & 0xffff : null;
        powerTargetResistance = data.getFloat(243);
        // Don't feed a clamped invalid measurement into resistance control.
        if (rpm < 0 || rpm > 250 || resistance < 0 || resistance > 100 ||
                target < 0 || target > 100 || powerRaw < 0 || powerRaw > 250000) {
            throw new IllegalArgumentException("Bike+ reading outside sensor range");
        }
    }

    public String loadCellSupplier() {
        return switch (loadCellId) {
            case 1 -> "Charder";
            case 2 -> "VPG";
            case 3 -> "NMB";
            default -> "unknown";
        };
    }
}

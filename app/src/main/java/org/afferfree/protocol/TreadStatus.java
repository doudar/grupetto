package org.afferfree.protocol;

import java.nio.ByteBuffer;

/** Direct Prism status report. Current speed and incline are both in tenths. */
public final class TreadStatus {
    public final int speed, incline, targetSpeed, targetIncline, maxSpeed, maxIncline;
    public final int person, key, rpm;

    TreadStatus(byte[] frame, boolean requireFooter) {
        if (frame.length != Prism.SIZE && frame.length != Prism.LEGACY_SIZE) {
            throw new IllegalArgumentException("Unexpected Prism packet length");
        }
        ByteBuffer data = ByteBuffer.wrap(frame);
        if (data.getInt(0) != 0xc0eeffc0) throw new IllegalArgumentException("Invalid Prism header");
        if (requireFooter && (frame.length != Prism.SIZE || data.getInt(250) != 0xefbeadde
                || data.getShort(254) != Prism.checksum(frame, 250))) {
            throw new IllegalArgumentException("Invalid Prism status footer or checksum");
        }
        maxSpeed = frame[89] & 255;
        maxIncline = frame[90] & 255;
        speed = frame[92] & 255;
        incline = frame[93] & 255;
        targetSpeed = frame[94] & 255;
        targetIncline = frame[95] & 255;
        person = frame[96] & 255;
        key = frame[134] & 255;
        rpm = frame[153] & 255;
    }
}

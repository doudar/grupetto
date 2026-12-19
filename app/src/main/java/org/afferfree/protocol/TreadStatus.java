package org.afferfree.protocol;

import java.nio.ByteBuffer;

/** Direct Prism status report. Current speed and incline are both in tenths. */
public final class TreadStatus {
    public final int speed, incline;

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
        speed = frame[92] & 255;
        incline = frame[93] & 255;
    }
}

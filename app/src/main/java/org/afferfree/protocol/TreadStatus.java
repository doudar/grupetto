package org.afferfree.protocol;

import java.nio.ByteBuffer;

/** Direct Prism status report. Current speed and incline are both in tenths. */
public final class TreadStatus {
    public final int speed, incline, targetSpeed, targetIncline, maxSpeed, maxIncline;
    public final int person, key, rpm;

    public final int health, eventCount, logFlags, watchdogMaxIdle, watchdogResets;
    public final boolean hasHealth;
    private final int lock;

    public int sleepLock() { return lock; }
    public boolean logAvailable() { return logFlags >= 0 && (logFlags & 1) != 0; }
    public boolean stopEvent() { return logFlags >= 0 && (logFlags & 2) != 0; }

    TreadStatus(byte[] frame, Prism platform, boolean variant) {
        boolean requireFooter = platform.supports(Prism.VALID_FOOTERS);
        boolean lockPresent = platform.supports(Prism.SLEEP_LOCK);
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
        boolean original = !variant && platform != null && platform.checkedOriginalStatus(data);
        hasHealth = variant || original;
        health = hasHealth ? Integer.reverseBytes(data.getInt(201)) : frame[201] & 127;
        lock = hasHealth && lockPresent ? frame[205] & 255 : -1;
        eventCount = original ? frame[196] & 255 : -1;
        logFlags = original ? frame[197] & 255 : -1;
        watchdogMaxIdle = original ? Short.reverseBytes(data.getShort(198)) & 0xffff : -1;
        watchdogResets = original ? frame[200] & 255 : -1;
    }
}

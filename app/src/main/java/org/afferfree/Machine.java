package org.afferfree;

import org.afferfree.protocol.Prism;
import org.afferfree.protocol.Titan;

/** Original Bike tablets also support the built-in SensorData reader. */
public enum Machine {
    NONE("equipment"), BIKE("Bike"), PLUS("Bike+"), TREAD("Tread");

    public final String label;
    Machine(String label) { this.label = label; }

    public static Machine usb(int vendor, int product) {
        if (vendor == Titan.VENDOR && product == Titan.PRODUCT) return PLUS;
        if (vendor == Prism.VENDOR && product == Prism.PRODUCT) return TREAD;
        if (vendor == 0x0403 && (product == 0x6001 || product == 0x6015)) return BIKE;
        return NONE;
    }
}

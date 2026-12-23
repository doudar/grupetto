package org.afferfree;

import org.afferfree.protocol.FlatironSession;
import org.afferfree.protocol.Prism;
import org.afferfree.protocol.Titan;

import java.util.Locale;

/** A controller identity need not have a USB driver. Generic FTDI devices are ambiguous. */
public enum Machine {
    NONE("equipment"), BIKE("Bike"), PLUS("Bike+"), TREAD("Tread"), FLATIRON("FlatIron"),
    AURORA("Tread+"), CAESAR("Row"), PHOENIX("Phoenix"), V3("V3"), UNSUPPORTED("Unsupported controller");

    public final String label;
    Machine(String label) { this.label = label; }

    public boolean diagnosticsOnly() {
        return this == AURORA || this == CAESAR || this == PHOENIX || this == V3 || this == UNSUPPORTED;
    }

    public boolean ftdi() { return this == BIKE || this == FLATIRON; }

    public static Machine platform(String name) {
        if (name == null) return NONE;
        String value = name.trim().toLowerCase(Locale.ROOT);
        if (value.endsWith("-bootloader") || value.endsWith("-fake") || value.endsWith("-bl")
                || value.equals("aurora-refresh-sim")) {
            return UNSUPPORTED;
        }
        int split = value.indexOf('-');
        String family = split < 0 ? value : value.substring(0, split);
        return switch (family) {
            case "v1" -> split < 0 ? BIKE : UNSUPPORTED;
            case "titan" -> split < 0 ? PLUS : UNSUPPORTED;
            case "prism" -> TREAD;
            case "flatiron" -> split < 0 ? FLATIRON : UNSUPPORTED;
            case "aurora" -> AURORA;
            case "caesar" -> CAESAR;
            case "phoenix" -> PHOENIX;
            case "v3" -> V3;
            default -> NONE;
        };
    }

    public static Machine usb(int vendor, int product) {
        if (vendor == 0x0403 && (product == 0x6001 || product == 0x6015)) return BIKE;
        if (vendor != Titan.VENDOR) return NONE;
        return switch (product) {
            case Titan.PRODUCT -> PLUS;
            case Prism.PRODUCT, Prism.PRODUCT_L, Prism.PRODUCT_B -> TREAD;
            case FlatironSession.PRODUCT -> FLATIRON;
            case 0xa006 -> CAESAR;
            case 0xa007 -> V3;
            case 0xa008 -> AURORA;
            case 0xa00c -> UNSUPPORTED; // Aurora Refresh simulator
            case 0xa00d -> PHOENIX;
            case 0xc003, 0xc006, 0xc007, 0xc008 -> UNSUPPORTED; // V3, Prism L/B and Phoenix bootloaders
            default -> NONE;
        };
    }
}

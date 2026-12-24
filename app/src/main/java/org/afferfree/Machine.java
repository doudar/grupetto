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

    public static final String PLATFORM = "peloton_platform";
    public static final String VARIANT = "peloton_platform_variant";

    public interface SettingsReader { String get(String key); }

    // Each key may be restricted independently. A denied read must not block dedicated hardware.
    private static String setting(SettingsReader reader, String key) {
        try {
            return reader.get(key);
        } catch (SecurityException denied) {
            return null;
        }
    }

    /** Affernet 3.x writes the parent family and the specific controller to different keys. */
    public static String readPlatform(SettingsReader reader) {
        String name = setting(reader, PLATFORM);
        String variant = setting(reader, VARIANT);
        Machine family = platform(name);
        Machine specific = platform(variant);
        if (specific == NONE || family.diagnosticsOnly()) return name;
        if (family == NONE || family == specific || (family == PLUS && specific == FLATIRON)
                || specific.diagnosticsOnly()) return variant;
        // A stale or unrelated variant cannot turn a known controller into a different bike.
        return name;
    }

    /** Only dedicated products can refine an unknown platform or distinguish FlatIron from Titan. */
    public static Machine controller(String name, Machine attached) {
        Machine family = platform(name);
        if (family.diagnosticsOnly() || attached == null || attached == NONE) return family;
        if (attached == BIKE) {
            return name == null || name.trim().isEmpty() ? BIKE : family;
        }
        if (family == NONE || family == attached || attached.diagnosticsOnly()) return attached;
        if (family == PLUS && attached == FLATIRON) return FLATIRON;
        return UNSUPPORTED;
    }

    /** Live stock telemetry needs an explicit platform. A tablet model or an action is insufficient. */
    public static boolean confirmedAurora(String name) {
        if (name == null) return false;
        String value = name.trim();
        return "aurora".equalsIgnoreCase(value) || "aurora-refresh".equalsIgnoreCase(value);
    }

    /** Do not resolve a conflicting or simulated variant into a live hardware identity. */
    static boolean liveAurora(SettingsReader reader) {
        String name = setting(reader, PLATFORM);
        String variant = setting(reader, VARIANT);
        boolean primary = name != null && !name.trim().isEmpty();
        boolean secondary = variant != null && !variant.trim().isEmpty();
        return (primary || secondary) && (!primary || confirmedAurora(name))
                && (!secondary || confirmedAurora(variant));
    }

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

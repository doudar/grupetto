package org.afferfree;

import android.os.Bundle;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;

import static org.afferfree.client.AfferFree.*;

/**
 * One complete Workout Services Tread+ update. The map contains current values, not
 * Affernet tenths. Keep the published units (or their absence) separate from that wire format.
 */
public record TreadMetrics(double speed, double incline, String speedUnit, String inclineUnit,
                           long receivedMs, long updates) {
    @SuppressWarnings("deprecation")
    private static Object field(Object object, String name) {
        if (object instanceof Map<?, ?> values) return values.get(name);
        if (object instanceof Bundle bundle) return bundle.get(name);
        return null;
    }

    private static String unit(Object metric) {
        Object first = field(metric, "unit");
        Object second = field(metric, "units");
        if (first != null && second != null && !first.equals(second)) return null;
        Object value = first != null ? first : second;
        if (value == null) return "";
        if (!(value instanceof String text) || text.length() > 12) return null;
        return switch (text.trim().toLowerCase(Locale.ROOT)) {
            case "mph" -> "mph";
            case "km/h", "kph" -> "km/h";
            case "m/s" -> "m/s";
            case "%", "percent" -> "%";
            default -> null;
        };
    }

    public boolean hasUnits() { return !speedUnit.isEmpty() && !inclineUnit.isEmpty(); }

    public boolean sameUnits(TreadMetrics other) {
        return speedUnit.equals(other.speedUnit) && inclineUnit.equals(other.inclineUnit);
    }

    public double mph() {
        return switch (speedUnit) {
            case "mph" -> speed;
            case "km/h" -> speed / 1.609344;
            case "m/s" -> speed * 3.6 / 1.609344;
            default -> Double.NaN;
        };
    }

    private boolean valid() {
        if (speedUnit == null || inclineUnit == null || receivedMs < 0 || updates < 1) return false;
        if (!(incline >= 0 && incline <= 15) || !(inclineUnit.isEmpty() || "%".equals(inclineUnit))) return false;
        // An unlabeled value is for comparison with the console only. It might be in km/h.
        return speed >= 0 && (speedUnit.isEmpty() ? speed <= 20.2 : mph() <= 12.51);
    }

    public static TreadMetrics decode(Object event, long received, long updates) {
        Object kind = field(event, "metrics_callback_type_name");
        if (kind != null && !"METRICS".equals(kind)) return null;
        Object map = field(event, "metrics_tread_map");
        Object speed = field(map, "speed"), incline = field(map, "incline");
        if (!(field(speed, "current") instanceof Number s) || !(field(incline, "current") instanceof Number i)) {
            return null;
        }
        TreadMetrics next = new TreadMetrics(s.doubleValue(), i.doubleValue(), unit(speed), unit(incline),
                received, updates);
        return next.valid() ? next : null;
    }

    /** The initial snapshot may be cached. Require a second event, never a change in speed. */
    public static final class Stream {
        private static final long OPENING_BURST_MS = 100;
        private TreadMetrics last;
        private long firstMs;

        public synchronized TreadMetrics receive(Object event, long received) throws IOException {
            if (last != null && received <= last.receivedMs) return null;
            TreadMetrics sample = decode(event, received, last == null ? 1 : last.updates + 1);
            if (sample == null) return null;
            if (last == null || received - last.receivedMs >= METRICS_MAX_AGE_MS) {
                firstMs = received;
            } else if (!sample.sameUnits(last)) {
                // A published mph/percent value must never survive a switch to unlabelled data.
                if (last.receivedMs - firstMs >= OPENING_BURST_MS) throw new IOException("MetricsService units changed");
                firstMs = received;
            }
            last = sample;
            // Ignore the opening burst of cached callbacks.
            return received - firstMs >= OPENING_BURST_MS ? sample : null;
        }

        public synchronized TreadMetrics last() { return last; }
    }

    public String summary() {
        return String.format(Locale.ROOT, "MetricsService · %d updates · speed %.3f %s · incline %.3f %s",
                updates, speed, speedUnit.isEmpty() ? "raw" : speedUnit, incline,
                inclineUnit.isEmpty() ? "raw" : inclineUnit);
    }

    public void writeTo(Bundle b) {
        b.putString(MACHINE, TREAD_PLUS);
        b.putString(SOURCE, METRICS_SERVICE);
        b.putLong(RECEIVED_MS, receivedMs);
        b.putLong(METRICS_UPDATES, updates);
        b.putDouble(METRICS_SPEED, speed);
        b.putDouble(METRICS_INCLINE, incline);
        b.putString(METRICS_SPEED_UNIT, speedUnit);
        b.putString(METRICS_INCLINE_UNIT, inclineUnit);
        b.putBoolean(SPEED_UNIT_CONFIRMED, !speedUnit.isEmpty());
        if (!speedUnit.isEmpty()) b.putDouble(SPEED_MPH, mph());
        if (!inclineUnit.isEmpty()) b.putDouble(GRADE_PERCENT, incline);
    }

    /** A remote provider must supply the complete pair and original monotonic receipt time. */
    public static TreadMetrics fromBundle(Bundle b) {
        if (!isFresh(b) || !TREAD_PLUS.equals(b.getString(MACHINE)) || !METRICS_SERVICE.equals(b.getString(SOURCE))
                || b.getLong(METRICS_UPDATES) < 2 || b.containsKey(CONTROLLER_TIME)
                || b.containsKey(TREAD_LOCKED) || b.containsKey(SAFETY_KEY) || b.containsKey(PERSON_PRESENT)
                || b.containsKey(TARGET_SPEED_MPH) || b.containsKey(TARGET_GRADE_PERCENT)) return null;
        TreadMetrics value = new TreadMetrics(b.getDouble(METRICS_SPEED, Double.NaN),
                b.getDouble(METRICS_INCLINE, Double.NaN), b.getString(METRICS_SPEED_UNIT),
                b.getString(METRICS_INCLINE_UNIT), b.getLong(RECEIVED_MS), b.getLong(METRICS_UPDATES));
        if (!value.valid()) return null;
        boolean speedLabeled = !value.speedUnit.isEmpty();
        boolean gradeLabeled = !value.inclineUnit.isEmpty();
        if (b.getBoolean(SPEED_UNIT_CONFIRMED, !speedLabeled) != speedLabeled
                || b.containsKey(SPEED_MPH) != speedLabeled || b.containsKey(GRADE_PERCENT) != gradeLabeled
                || (speedLabeled && b.getDouble(SPEED_MPH, Double.NaN) != value.mph())
                || (gradeLabeled && b.getDouble(GRADE_PERCENT, Double.NaN) != value.incline)) return null;
        return value;
    }
}

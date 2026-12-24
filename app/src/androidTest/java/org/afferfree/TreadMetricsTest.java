package org.afferfree;

import android.os.Bundle;
import android.os.SystemClock;

import org.afferfree.client.AfferFree;
import org.junit.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

/** Synthetic Workout Services fixtures, independent of production services and hardware. */
public class TreadMetricsTest {
    private static Map<String, Object> value(double current, String unit) {
        Map<String, Object> result = new HashMap<>();
        result.put("current", current);
        if (unit != null) result.put("unit", unit);
        return result;
    }

    private static Map<String, Object> pair(double speed, String speedUnit, double grade, String gradeUnit) {
        Map<String, Object> pair = new HashMap<>();
        pair.put("speed", value(speed, speedUnit));
        pair.put("incline", value(grade, gradeUnit));
        Map<String, Object> event = new HashMap<>();
        event.put("metrics_callback_type_name", "METRICS");
        event.put("metrics_tread_map", pair);
        return event;
    }

    @Test public void g700DoublePairDoesNotAssumeTenthsMphTargetsOrSafety() throws IOException {
        var event = pair(1.3, null, 0, null);
        TreadMetrics.Stream stream = new TreadMetrics.Stream();
        long now = SystemClock.elapsedRealtime();
        assertNull(stream.receive(event, now - 210));
        assertNull(stream.receive(event, now - 204));
        assertNull(stream.receive(event, now - 204));
        TreadMetrics live = stream.receive(event, now);
        assertEquals(1.3, live.speed(), 0);
        assertEquals(0, live.incline(), 0);
        assertEquals(3, live.updates());
        assertFalse(live.hasUnits());
        assertTrue(Double.isNaN(live.mph()));
        Bundle b = new Bundle();
        live.writeTo(b);
        assertEquals(AfferFree.METRICS_SERVICE, b.getString(AfferFree.SOURCE));
        assertFalse(b.getBoolean(AfferFree.SPEED_UNIT_CONFIRMED));
        assertEquals(live, TreadMetrics.fromBundle(b));
        assertNull(AuroraReader.Sample.fromBundle(b));
        for (String key : new String[]{AfferFree.SPEED_MPH, AfferFree.GRADE_PERCENT, AfferFree.CONTROLLER_TIME,
                AfferFree.TARGET_SPEED_MPH, AfferFree.TARGET_GRADE_PERCENT, AfferFree.SAFETY_KEY,
                AfferFree.TREAD_LOCKED, AfferFree.PERSON_PRESENT, AfferFree.WATTS}) assertFalse(key, b.containsKey(key));
        for (String key : new String[]{AfferFree.SAFETY_KEY, AfferFree.TREAD_LOCKED, AfferFree.PERSON_PRESENT}) {
            b.putBoolean(key, true);
            assertNull(TreadMetrics.fromBundle(b));
            b.remove(key);
        }
        b.remove(AfferFree.SPEED_UNIT_CONFIRMED);
        assertNull(TreadMetrics.fromBundle(b));
        b.putBoolean(AfferFree.SPEED_UNIT_CONFIRMED, false);
        b.putDouble(AfferFree.SPEED_MPH, 1.3);
        assertNull(TreadMetrics.fromBundle(b));
    }

    @Test public void explicitUnitsRoundTripAndStaleOrInconsistentBundlesAreRejected() {
        for (var row : new Object[][]{{6d, "mph"}, {9.656064, "km/h"}, {2.68224, "m/s"}}) {
            TreadMetrics sample = TreadMetrics.decode(pair((Double) row[0], (String) row[1], 4.5, "percent"),
                    SystemClock.elapsedRealtime(), 2);
            assertTrue(sample.hasUnits());
            Bundle b = new Bundle();
            sample.writeTo(b);
            assertEquals(6.0, b.getDouble(AfferFree.SPEED_MPH), 0.00001);
            assertEquals(4.5, b.getDouble(AfferFree.GRADE_PERCENT), 0);
            assertEquals(sample, TreadMetrics.fromBundle(b));
            b.putString(AfferFree.MACHINE, AfferFree.TREAD);
            assertNull(TreadMetrics.fromBundle(b));
            b.putString(AfferFree.MACHINE, AfferFree.TREAD_PLUS);
            b.putLong(AfferFree.RECEIVED_MS, SystemClock.elapsedRealtime() - 3500);
            assertNull(TreadMetrics.fromBundle(b));
            sample.writeTo(b);
            b.putDouble(AfferFree.GRADE_PERCENT, 12);
            assertNull(TreadMetrics.fromBundle(b));
        }
    }

    @Test public void aUnitChangeEndsThePublishedStreamAndRequiresAFreshPair() throws IOException {
        var stream = new TreadMetrics.Stream();
        var labeled = pair(6, "mph", 1, "%");
        var raw = pair(6, null, 1, null);
        assertNull(stream.receive(labeled, 100));
        assertNotNull(stream.receive(labeled, 250));
        assertThrows(IOException.class, () -> stream.receive(raw, 300));
        var next = new TreadMetrics.Stream();
        assertNull(next.receive(raw, 301));
        assertFalse(next.receive(raw, 500).hasUnits());
    }

    @Test public void partialWrongMachineAndInvalidPacketsNeverExtendAStream() throws IOException {
        var stream = new TreadMetrics.Stream();
        var idle = pair(0, "mph", 0, "%");
        assertNull(stream.receive(idle, 100));
        assertNotNull(stream.receive(idle, 210));
        var invalid = pair(1, null, 1, null);
        invalid.put("metrics_callback_type_name", "TARGET_METRICS");
        assertNull(stream.receive(invalid, 300));
        invalid = pair(1, null, 1, null);
        invalid.put("metrics_bike_map", invalid.remove("metrics_tread_map"));
        assertNull(stream.receive(invalid, 350));
        for (double value : new double[]{-0.01, Double.NaN, Double.POSITIVE_INFINITY, 500}) {
            assertNull(stream.receive(pair(value, "mph", 0, "%"), 400));
            assertNull(stream.receive(pair(1.0, "mph", value, "%"), 400));
        }
        assertNull(stream.receive(pair(1, "unknown", 1, "%"), 600));
        assertNull(stream.receive(pair(1, "mph", 1, "deg"), 601));
        assertNull(stream.receive(pair(12.6, "mph", 1, "%"), 602));
        assertNull(stream.receive(pair(1, "mph", 15.1, "%"), 603));
        assertEquals(210, stream.last().receivedMs());
        assertNull(stream.receive(idle, 210 + AfferFree.METRICS_MAX_AGE_MS));
        assertNull(stream.receive(pair(1, null, 1, null), 3000));
        assertNotNull(stream.receive(pair(1, null, 1, null), 3200));
    }
}

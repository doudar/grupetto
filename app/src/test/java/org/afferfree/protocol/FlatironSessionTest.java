package org.afferfree.protocol;

import org.junit.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Queue;
import static org.junit.Assert.*;

public class FlatironSessionTest {
    private static final String RIDE = "010304020a0650014a011301063b00";
    private static final HexFormat HEX = HexFormat.of();

    private static final class Port implements Transport {
        final Queue<byte[]> data = new ArrayDeque<>();
        byte[] sent;
        boolean closed;

        Port(String... frames) {
            for (String frame : frames) data.add(HEX.parseHex(frame));
        }
        @Override public void write(byte[] request) { sent = request; }
        @Override public int read(byte[] buffer, int timeoutMs) {
            assertTrue(timeoutMs > 0 && timeoutMs <= 200);
            if (data.isEmpty()) return 0;
            byte[] fragment = data.remove();
            System.arraycopy(fragment, 0, buffer, 0, fragment.length);
            return fragment.length;
        }
        @Override public void close() { closed = true; }
    }

    @Test public void readFramesAndFragmentedBigEndianReplies() throws Exception {
        assertEquals(0x2189, FlatironSession.crc("123456789".getBytes(StandardCharsets.US_ASCII), 9));
        Port port = new Port(RIDE.substring(0, 14), RIDE.substring(14) + "0000", "040104020206010101010103263a00");
        long[] time = {0};
        try (FlatironSession session = new FlatironSession(port, () -> time[0])) {
            var sample = session.poll();
            assertArrayEquals(Arrays.copyOf(HEX.parseHex("010102020103b5b800"), 64), port.sent);
            assertEquals(80, sample.rpm);
            assertEquals(330, sample.brakePosition);
            assertEquals(275, sample.watts);
            assertEquals(1, sample.systemState);
            assertEquals(52, sample.resistance);
            time[0] += 150_000_000;
            sample = session.poll();
            assertArrayEquals(Arrays.copyOf(HEX.parseHex("020102020103befc00"), 64), port.sent);
            assertEquals(0, sample.rpm);
            assertEquals(0, sample.watts);
            assertEquals(29, sample.resistance);
        }
        assertTrue(port.closed);
    }

    @Test public void newConnectionsStartWithNoFilterHistory() throws Exception {
        try (var low = new FlatironSession(new Port("01030402020601010101010373ab00"));
             var high = new FlatironSession(new Port("010304020506010280050101443700"))) {
            assertEquals(0, low.poll().resistance);
            assertEquals(100, high.poll().resistance);
        }
    }

    @Test public void malformedStaleOrWrongRepliesNeverBecomeReadings() throws Exception {
        for (String bad : new String[]{"", "0000", "010304", RIDE.substring(0, 28),
                "ff" + RIDE.substring(2), RIDE + "01", RIDE.replace("063b", "063a"),
                "040104020206010101010103263a00", "010305020a0650014a0113012a1c00",
                "010304090a0650014a011301aff600", "010304020506010281050101588c00"}) {
            try (var session = new FlatironSession(new Port(bad))) {
                assertThrows(bad, IOException.class, session::poll);
            }
        }
    }
}

package dev.samhb.sketches.streams;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.core.LongCodec;
import java.util.Iterator;
import org.junit.jupiter.api.Test;

class StreamSourceTest {
    @Test
    void streamReplaysIdentically_sameSeed() {
        assertReplayIdentical(new UniformStream(101L, 1_000_000L), 5_000);
        assertReplayIdentical(new ZipfianStream(202L, 10_000L, 1.0), 5_000);
        assertReplayIdentical(new SequentialStream(-10L), 1_000);
    }

    @Test
    void zipfTop1MassWithin5pct_theta0_8_1_0_1_2() {
        int universe = 1_000;
        int samples = 250_000;
        byte[] topKey = LongCodec.toBytes(0L);
        for (double theta : new double[] {0.8, 1.0, 1.2}) {
            double harmonic = 0.0;
            for (int k = 1; k <= universe; k++) {
                harmonic += Math.pow(k, -theta);
            }
            double theoreticalTop1 = 1.0 / harmonic;

            int passes = 0;
            int trials = 20;
            for (int t = 0; t < trials; t++) {
                ZipfianStream stream = new ZipfianStream(10_000L + t, universe, theta);
                Iterator<byte[]> it = stream.keys(samples);
                long top1Count = 0L;
                while (it.hasNext()) {
                    if (java.util.Arrays.equals(it.next(), topKey)) {
                        top1Count++;
                    }
                }
                double empirical = (double) top1Count / samples;
                double relErr = Math.abs(empirical - theoreticalTop1) / theoreticalTop1;
                if (relErr <= 0.05) {
                    passes++;
                }
            }
            assertTrue(passes >= 19, "theta=" + theta + " passes=" + passes + "/20");
        }
    }

    @Test
    void zipfianNoOverflow_universeAboveIntMax() {
        long hugeUniverse = (long) Integer.MAX_VALUE * 4L;
        ZipfianStream huge = new ZipfianStream(77L, hugeUniverse, 1.2);
        Iterator<byte[]> it = huge.keys(10_000);
        int count = 0;
        while (it.hasNext()) {
            byte[] k = it.next();
            assertEquals(8, k.length);
            long v = fromBigEndian(k);
            assertTrue(v >= 0L && v < hugeUniverse, "out-of-range key: " + v);
            count++;
        }
        assertEquals(10_000, count);

        ZipfianStream maxUniverse = new ZipfianStream(88L, Long.MAX_VALUE, 1.0);
        Iterator<byte[]> maxIt = maxUniverse.keys(1_000);
        while (maxIt.hasNext()) {
            long v = fromBigEndian(maxIt.next());
            assertTrue(v >= 0L, "overflowed negative key: " + v);
        }
    }

    @Test
    void invalidStreamParamsFailClosed() {
        assertThrows(IllegalArgumentException.class, () -> new UniformStream(1L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new UniformStream(1L, -5L));
        assertThrows(IllegalArgumentException.class, () -> new ZipfianStream(1L, 0L, 1.0));
        assertThrows(IllegalArgumentException.class, () -> new ZipfianStream(1L, 100L, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new ZipfianStream(1L, 100L, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new ZipfianStream(1L, 100L, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> new UniformStream(1L, 10L).keys(-1L));
        assertThrows(IllegalArgumentException.class, () -> new ZipfianStream(1L, 10L, 1.0).keys(-1L));
        assertThrows(IllegalArgumentException.class, () -> new SequentialStream(0L).keys(-1L));
    }

    private static void assertReplayIdentical(StreamSource source, long n) {
        Iterator<byte[]> a = source.keys(n);
        Iterator<byte[]> b = source.keys(n);
        long count = 0L;
        while (a.hasNext() && b.hasNext()) {
            assertArrayEquals(a.next(), b.next());
            count++;
        }
        assertEquals(n, count);
        assertEquals(false, a.hasNext());
        assertEquals(false, b.hasNext());
    }

    private static long fromBigEndian(byte[] b) {
        long v = 0L;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (b[i] & 0xFFL);
        }
        return v;
    }
}

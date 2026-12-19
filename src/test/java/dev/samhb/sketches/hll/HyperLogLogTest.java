package dev.samhb.sketches.hll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.hashing.XxHash64;
import dev.samhb.sketches.streams.UniformStream;
import java.util.Iterator;
import org.junit.jupiter.api.Test;

class HyperLogLogTest {
    @Test
    void addUpdatesRegisterWithLeadingZeroMax() {
        Hasher fixed = new Hasher() {
            @Override
            public long hash64(byte[] data, int off, int len) {
                // Top 4 bits = 0b0101 (idx 5); remaining 60 bits start with 0001... -> rho = 4
                return 0x5000_0000_0000_0000L | (1L << 56);
            }

            @Override
            public long[] hash128(byte[] data, int off, int len) {
                return new long[] {hash64(data, off, len), 0L};
            }

            @Override
            public Hasher reseed(long seed) {
                return this;
            }
        };
        HyperLogLog hll = new HyperLogLog(4, fixed);
        hll.add(new byte[] {1});
        assertEquals(4, hll.getRegister(5));
        for (int j = 0; j < 16; j++) {
            if (j != 5) {
                assertEquals(0, hll.getRegister(j));
            }
        }
    }

    @Test
    void rawEstimateUsesHarmonicMeanAndAlpha() {
        // p=4 (m=16), populate all 16 registers so zeros == 0 and raw estimate is used directly.
        HyperLogLog hll = new HyperLogLog(4, new Murmur3_128(1L));
        for (long i = 0; i < 500; i++) {
            hll.add(i);
        }
        double sum = 0.0;
        for (int j = 0; j < 16; j++) {
            int r = hll.getRegister(j);
            assertTrue(r > 0);
            sum += 1.0 / (1L << r);
        }
        double expected = Alpha.forM(16) * 16.0 * 16.0 / sum;
        assertEquals(expected, hll.estimateCardinality(), 1e-9);
    }

    @Test
    void switchesToLinearCountingBelowThreshold() {
        HyperLogLog hll = new HyperLogLog(10, new Murmur3_128(2L));
        assertEquals(0.0, hll.estimateCardinality(), 1e-12);
        for (long i = 0; i < 100; i++) {
            hll.add(i);
        }
        int zeros = 0;
        for (int j = 0; j < 1024; j++) {
            if (hll.getRegister(j) == 0) {
                zeros++;
            }
        }
        assertTrue(zeros > 0);
        assertEquals(LinearCounting.estimate(1024, zeros), hll.estimateCardinality(), 1e-9);
    }

    @Test
    void allocatesTwoToThePRegisters_p4_to_p18() {
        Hasher hasher = new Murmur3_128(0L);
        for (int p = 4; p <= 18; p++) {
            HyperLogLog hll = new HyperLogLog(p, hasher);
            long m = 1L << p;
            assertEquals(m, hll.sizeInBytes());
            HyperLogLog packed = HyperLogLog.of(p, "PACKED", hasher);
            long expectedPackedBytes = ((m * 6L + 63L) / 64L) * Long.BYTES;
            assertEquals(expectedPackedBytes, packed.sizeInBytes());
            assertTrue(p == 4 ? packed.sizeInBytes() == m : packed.sizeInBytes() < m);
        }
    }

    @Test
    void hllStandardErrorMatchesPredicted_across1024Buckets() {
        assertStandardErrorWithin15Pct(10, 20_000L, 120);
    }

    @Test
    void hllStandardErrorMatchesPredicted_across16384Buckets() {
        assertStandardErrorWithin15Pct(14, 100_000L, 100);
    }

    @Test
    void packedRegistersEqualByteRegisters_sameStream() {
        Hasher hasher = new XxHash64(99L);
        for (int p : new int[] {4, 10, 12}) {
            HyperLogLog byteHll = HyperLogLog.of(p, "BYTE", hasher);
            HyperLogLog packedHll = HyperLogLog.of(p, "PACKED", hasher);
            Iterator<byte[]> it = new UniformStream(42L, 1L << 20).keys(25_000);
            while (it.hasNext()) {
                byte[] k = it.next();
                byteHll.add(k);
                packedHll.add(k);
            }
            int m = 1 << p;
            for (int j = 0; j < m; j++) {
                assertEquals(byteHll.getRegister(j), packedHll.getRegister(j), "mismatch at j=" + j);
            }
            assertEquals(byteHll.estimateCardinality(), packedHll.estimateCardinality(), 1e-12);
        }
    }

    @Test
    void factorySelectsByteVsPackedBackend_identicalEstimates_andInvalidArgsFailClosed() {
        Hasher hasher = new Murmur3_128(5L);
        HyperLogLog b = HyperLogLog.of(8, "BYTE", hasher);
        HyperLogLog p = HyperLogLog.of(8, "PACKED", hasher);
        b.add(new byte[0]);
        p.add(new byte[0]);
        assertEquals(b.estimateCardinality(), p.estimateCardinality(), 1e-12);

        assertThrows(IllegalArgumentException.class, () -> new HyperLogLog(3, hasher));
        assertThrows(IllegalArgumentException.class, () -> new HyperLogLog(19, hasher));
        assertThrows(NullPointerException.class, () -> new HyperLogLog(8, null));
        assertThrows(NullPointerException.class, () -> HyperLogLog.of(8, null, hasher));
        assertThrows(IllegalArgumentException.class, () -> HyperLogLog.of(8, "SPARSE", hasher));
        assertThrows(NullPointerException.class, () -> b.add((byte[]) null));
    }

    @Test
    void mergeMatchesSinglePassUnion_acrossByteAndPacked_andValidatesArgs() {
        Hasher hasher = new Murmur3_128(19L);
        HyperLogLog union = HyperLogLog.of(10, "BYTE", hasher);
        HyperLogLog a = HyperLogLog.of(10, "BYTE", hasher);
        HyperLogLog b = HyperLogLog.of(10, "PACKED", hasher);

        for (long i = 0; i < 5_000; i++) {
            union.add(i);
            if (i < 3_000) {
                a.add(i);
            }
            if (i >= 2_000) {
                b.add(i);
            }
        }
        a.merge(b);
        for (int j = 0; j < (1 << 10); j++) {
            assertEquals(union.getRegister(j), a.getRegister(j), "mismatch at j=" + j);
        }
        assertEquals(union.estimateCardinality(), a.estimateCardinality(), 1e-12);

        // Self-merge is idempotent
        double before = a.estimateCardinality();
        a.merge(a);
        assertEquals(before, a.estimateCardinality(), 0.0);

        // Validation
        assertThrows(NullPointerException.class, () -> a.merge(null));
        HyperLogLog wrongP = HyperLogLog.of(8, "BYTE", hasher);
        assertThrows(IllegalArgumentException.class, () -> a.merge(wrongP));
    }

    private static void assertStandardErrorWithin15Pct(int p, long trueCardinality, int trials) {
        int m = 1 << p;
        double predicted = 1.04 / Math.sqrt(m);
        double[] relErrors = new double[trials];
        for (int t = 0; t < trials; t++) {
            HyperLogLog hll = new HyperLogLog(p, new Murmur3_128(1000L + t));
            for (long i = 0; i < trueCardinality; i++) {
                hll.add(i);
            }
            relErrors[t] = (hll.estimateCardinality() - trueCardinality) / trueCardinality;
        }
        double mean = 0.0;
        for (double e : relErrors) {
            mean += e;
        }
        mean /= trials;
        double sq = 0.0;
        for (double e : relErrors) {
            double d = e - mean;
            sq += d * d;
        }
        double stdDev = Math.sqrt(sq / (trials - 1));
        double relDiff = Math.abs(stdDev - predicted) / predicted;
        assertTrue(relDiff <= 0.15, "p=" + p + " stdDev=" + stdDev + " predicted=" + predicted);
    }
}

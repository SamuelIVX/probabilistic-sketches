package dev.samhb.sketches.cuckoo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import org.junit.jupiter.api.Test;

class CountingBloomFilterTest {
    @Test
    void zeroFalseNegatives_andFpRateNearTarget() {
        int n = 10_000;
        double targetFp = 0.01;
        CountingBloomFilter filter = new CountingBloomFilter(n, targetFp, new Murmur3_128(17L));
        for (long i = 0; i < n; i++) {
            filter.add(i);
        }
        for (long i = 0; i < n; i++) {
            assertTrue(filter.mightContain(LongCodec.toBytes(i)), "false negative at " + i);
        }

        int probes = 50_000;
        int fps = 0;
        for (long i = 100_000L; i < 100_000L + probes; i++) {
            if (filter.mightContain(LongCodec.toBytes(i))) {
                fps++;
            }
        }
        double measured = (double) fps / probes;
        assertTrue(measured <= 0.02, "measured FP rate too high: " + measured);
        assertTrue(measured > 0.0, "expected non-zero FP rate");
    }

    @Test
    void deleteRemovesInsertedKey_withoutUnderflowOrBreakingNeighbors() {
        CountingBloomFilter filter = new CountingBloomFilter(1_000, 0.01, new Murmur3_128(31L));
        byte[] a = LongCodec.toBytes(1L);
        byte[] b = LongCodec.toBytes(2L);
        byte[] absent = LongCodec.toBytes(999_999L);

        assertFalse(filter.delete(absent));
        filter.add(a);
        filter.add(a);
        filter.add(b);
        assertTrue(filter.delete(a));
        assertTrue(filter.mightContain(a));
        assertTrue(filter.delete(a));
        assertFalse(filter.mightContain(a));
        assertTrue(filter.mightContain(b));
        assertFalse(filter.delete(a));
    }

    @Test
    void mergeMatchesUnion_andOverflowFailsClosedAtomically() {
        Hasher hasher = new Murmur3_128(23L);
        CountingBloomFilter union = new CountingBloomFilter(1_000, 0.01, hasher);
        CountingBloomFilter a = new CountingBloomFilter(1_000, 0.01, hasher);
        CountingBloomFilter b = new CountingBloomFilter(1_000, 0.01, hasher);
        for (long i = 0; i < 400; i++) {
            union.add(i);
            if (i < 250) {
                a.add(i);
            }
            if (i >= 150) {
                b.add(i);
            }
        }
        a.merge(b);
        for (long i = 0; i < 400; i++) {
            assertTrue(a.mightContain(LongCodec.toBytes(i)));
        }
        for (long i = 10_000; i < 11_000; i++) {
            byte[] k = LongCodec.toBytes(i);
            assertEquals(union.mightContain(k), a.mightContain(k));
        }

        // Fail-closed add overflow
        CountingBloomFilter full = new CountingBloomFilter(64, 0.01, hasher);
        byte[] key = LongCodec.toBytes(42L);
        long[] h = hasher.hash128(key, 0, key.length);
        int lastPos = (int) Long.remainderUnsigned(h[0] + (long) (full.hashCount() - 1) * (h[1] | 1L), full.slotCount());
        int firstPos = (int) Long.remainderUnsigned(h[0], full.slotCount());
        full.setCounterForTest(lastPos, 255);
        assertThrows(ArithmeticException.class, () -> full.add(key));
        if (firstPos != lastPos) {
            assertEquals(0, full.getCounterForTest(firstPos));
        }

        // Fail-closed merge overflow
        CountingBloomFilter t = new CountingBloomFilter(64, 0.01, hasher);
        CountingBloomFilter s = new CountingBloomFilter(64, 0.01, hasher);
        t.setCounterForTest(0, 10);
        s.setCounterForTest(0, 5);
        t.setCounterForTest(5, 250);
        s.setCounterForTest(5, 10);
        assertThrows(ArithmeticException.class, () -> t.merge(s));
        assertEquals(10, t.getCounterForTest(0));

        // Validation
        assertThrows(NullPointerException.class, () -> a.merge(null));
        assertThrows(IllegalArgumentException.class, () -> a.merge(new CountingBloomFilter(5_000, 0.01, hasher)));
        assertThrows(IllegalArgumentException.class, () -> new CountingBloomFilter(0, 0.01, hasher));
        assertThrows(IllegalArgumentException.class, () -> new CountingBloomFilter(100, 0.0, hasher));
        assertThrows(IllegalArgumentException.class, () -> new CountingBloomFilter(100, 1.0, hasher));
        assertThrows(NullPointerException.class, () -> new CountingBloomFilter(100, 0.01, null));
        assertThrows(NullPointerException.class, () -> a.add((byte[]) null));
        assertThrows(NullPointerException.class, () -> a.mightContain(null));
        assertThrows(NullPointerException.class, () -> a.delete(null));
    }

    @Test
    void sizeInBytesIncludesCountersAndHashScratch() {
        CountingBloomFilter filter = new CountingBloomFilter(16_384, 0.01, new Murmur3_128(11L));
        assertEquals(
                (long) filter.slotCount()
                        + 2L * Long.BYTES
                        + (long) filter.hashCount() * Integer.BYTES,
                filter.sizeInBytes());
    }

    @Test
    void repeatedProbePositionsFailClosedBeforeWrapping255() {
        Hasher constant =
                new Hasher() {
                    @Override
                    public long hash64(byte[] data, int off, int len) {
                        return 0L;
                    }

                    @Override
                    public long[] hash128(byte[] data, int off, int len) {
                        return new long[] {0L, 815L};
                    }

                    @Override
                    public void hash128(byte[] data, int off, int len, long[] out) {
                        out[0] = 0L;
                        out[1] = 815L;
                    }

                    @Override
                    public Hasher reseed(long seed) {
                        return this;
                    }
                };
        // 100 items, fp=0.02 -> 815 slots, 6 probes; h2=815 sends every probe to slot 0
        CountingBloomFilter filter = new CountingBloomFilter(100, 0.02, constant);
        byte[] key = LongCodec.toBytes(1L);
        for (int i = 0; i < 42; i++) {
            filter.add(key);
        }
        int before = filter.getCounterForTest(0);
        assertEquals(252, before);
        assertThrows(ArithmeticException.class, () -> filter.add(key));
        assertEquals(252, filter.getCounterForTest(0));
        assertTrue(filter.mightContain(key));
    }
}

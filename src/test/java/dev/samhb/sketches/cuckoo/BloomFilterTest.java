package dev.samhb.sketches.cuckoo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import org.junit.jupiter.api.Test;

class BloomFilterTest {
    @Test
    void zeroFalseNegatives_andFpRateNearTarget() {
        int n = 10_000;
        double targetFp = 0.01;
        BloomFilter bloom = new BloomFilter(n, targetFp, new Murmur3_128(17L));
        for (long i = 0; i < n; i++) {
            bloom.add(i);
        }
        for (long i = 0; i < n; i++) {
            assertTrue(bloom.mightContain(LongCodec.toBytes(i)), "false negative at " + i);
        }

        int probes = 50_000;
        int fps = 0;
        for (long i = 100_000L; i < 100_000L + probes; i++) {
            if (bloom.mightContain(LongCodec.toBytes(i))) {
                fps++;
            }
        }
        double measured = (double) fps / probes;
        assertTrue(measured <= 0.02, "measured FP rate too high: " + measured);
        assertTrue(measured > 0.0, "expected non-zero FP rate");
    }

    @Test
    void deleteUnsupported_mergeMatchesUnion_andValidatesArgs() {
        Hasher hasher = new Murmur3_128(23L);
        BloomFilter union = new BloomFilter(1_000, 0.01, hasher);
        BloomFilter a = new BloomFilter(1_000, 0.01, hasher);
        BloomFilter b = new BloomFilter(1_000, 0.01, hasher);
        for (long i = 0; i < 600; i++) {
            union.add(i);
            if (i < 400) {
                a.add(i);
            }
            if (i >= 200) {
                b.add(i);
            }
        }
        a.merge(b);
        for (long i = 0; i < 600; i++) {
            assertTrue(a.mightContain(LongCodec.toBytes(i)));
        }
        for (long i = 10_000; i < 11_000; i++) {
            byte[] k = LongCodec.toBytes(i);
            assertEquals(union.mightContain(k), a.mightContain(k));
        }

        assertThrows(UnsupportedOperationException.class, () -> a.delete(LongCodec.toBytes(1L)));
        assertThrows(NullPointerException.class, () -> a.merge(null));
        assertThrows(IllegalArgumentException.class, () -> a.merge(new BloomFilter(5_000, 0.01, hasher)));
        assertThrows(IllegalArgumentException.class, () -> new BloomFilter(0, 0.01, hasher));
        assertThrows(IllegalArgumentException.class, () -> new BloomFilter(100, 0.0, hasher));
        assertThrows(IllegalArgumentException.class, () -> new BloomFilter(100, 1.0, hasher));
        assertThrows(NullPointerException.class, () -> new BloomFilter(100, 0.01, null));
        assertThrows(NullPointerException.class, () -> a.add((byte[]) null));
        assertThrows(NullPointerException.class, () -> a.mightContain(null));
    }

    @Test
    void sizeInBytesIncludesBitsetAndHashScratch() {
        BloomFilter bloom = new BloomFilter(16_384, 0.01, new Murmur3_128(11L));
        assertEquals(bloom.bitCount() / 8L + 2L * Long.BYTES, bloom.sizeInBytes());
        assertTrue(bloom.hashCount() >= 6 && bloom.hashCount() <= 8);
    }

    @Test
    void wordIndexAndBitMaskDoNotTruncateAbove32Bits() {
        assertEquals(0, BloomFilter.wordIndex(0L));
        assertEquals(0, BloomFilter.wordIndex(63L));
        assertEquals(1, BloomFilter.wordIndex(64L));
        assertEquals(1 << 25, BloomFilter.wordIndex(1L << 31));
        assertEquals(1 << 26, BloomFilter.wordIndex(1L << 32));
        assertEquals((1 << 26) + 1, BloomFilter.wordIndex((1L << 32) + 65L));
        assertEquals(1L << 1, BloomFilter.bitMask((1L << 32) + 65L));
        long maxBit = (long) Integer.MAX_VALUE * Long.SIZE - 1L;
        assertEquals(Integer.MAX_VALUE - 1, BloomFilter.wordIndex(maxBit));
        assertEquals(1L << 63, BloomFilter.bitMask(maxBit));
    }

    @Test
    void mergeRejectsIncompatibleHashersWithoutMutatingDestination() {
        BloomFilter dst = new BloomFilter(256, 0.01, new Murmur3_128(1L));
        BloomFilter sameSeed = new BloomFilter(256, 0.01, new Murmur3_128(1L));
        BloomFilter diffSeed = new BloomFilter(256, 0.01, new Murmur3_128(2L));
        byte[] key = LongCodec.toBytes(42L);
        sameSeed.add(key);
        diffSeed.add(LongCodec.toBytes(99L));

        dst.merge(sameSeed);
        assertTrue(dst.mightContain(key));

        assertThrows(IllegalArgumentException.class, () -> dst.merge(diffSeed));
        Hasher custom =
                new Hasher() {
                    @Override
                    public long hash64(byte[] data, int off, int len) {
                        return 0L;
                    }

                    @Override
                    public long[] hash128(byte[] data, int off, int len) {
                        return new long[] {0L, 1L};
                    }

                    @Override
                    public Hasher reseed(long seed) {
                        return this;
                    }
                };
        BloomFilter customFilter = new BloomFilter(256, 0.01, custom);
        assertThrows(IllegalArgumentException.class, () -> dst.merge(customFilter));
        assertTrue(dst.mightContain(key));
    }
}

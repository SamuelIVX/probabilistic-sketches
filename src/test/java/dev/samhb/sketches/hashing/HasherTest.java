package dev.samhb.sketches.hashing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.core.Sketch;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class HasherTest {
    @Test
    void hash64IsDeterministic_sameSeedSameInput() {
        byte[] msg = "probabilistic-sketches".getBytes(StandardCharsets.UTF_8);
        Hasher m1 = new Murmur3_128(42L);
        Hasher m2 = new Murmur3_128(42L);
        assertEquals(m1.hash64(msg, 0, msg.length), m2.hash64(msg, 0, msg.length));

        Hasher x1 = new XxHash64(42L);
        Hasher x2 = new XxHash64(42L);
        assertEquals(x1.hash64(msg, 0, msg.length), x2.hash64(msg, 0, msg.length));

        assertNotEquals(m1.hash64(msg, 0, msg.length), m1.reseed(43L).hash64(msg, 0, msg.length));
        assertNotEquals(x1.hash64(msg, 0, msg.length), x1.reseed(43L).hash64(msg, 0, msg.length));
    }

    @Test
    void hash128LanesAreDeterministic_murmur3() {
        byte[] msg = "deterministic-128-bit-lanes".getBytes(StandardCharsets.UTF_8);
        Hasher h = new Murmur3_128(99L);
        long[] first = h.hash128(msg, 0, msg.length);
        long[] second = h.hash128(msg, 0, msg.length);
        assertEquals(2, first.length);
        assertArrayEquals(first, second);
        assertEquals(first[0], h.hash64(msg, 0, msg.length));
        assertNotEquals(first[0], first[1]);
    }

    @Test
    void murmur3AndXxHash64_unalignedTailsAndMultiBlock() {
        Hasher m = new Murmur3_128(12345L);
        Hasher x = new XxHash64(12345L);
        for (int len = 0; len <= 72; len++) {
            byte[] buf = new byte[len + 4];
            for (int i = 0; i < buf.length; i++) {
                buf[i] = (byte) (i * 31 + 7);
            }
            assertEquals(m.hash64(buf, 2, len), m.hash64(Arrays.copyOfRange(buf, 2, 2 + len), 0, len));
            assertEquals(x.hash64(buf, 2, len), x.hash64(Arrays.copyOfRange(buf, 2, 2 + len), 0, len));
        }
    }

    @Test
    void longCodecProducesBigEndianAndHandlesSignBit() {
        byte[] encoded = LongCodec.toBytes(0x0102030405060708L);
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, encoded);
        byte[] negOne = LongCodec.toBytes(-1L);
        assertArrayEquals(new byte[] {-1, -1, -1, -1, -1, -1, -1, -1}, negOne);
    }

    @Test
    void avalancheWithinHalfPercent_murmur3_over100kInputs() {
        double[] probs = HashQuality.avalanche(new Murmur3_128(7L), 100_000);
        assertEquals(64, probs.length);
        for (int b = 0; b < 64; b++) {
            assertTrue(probs[b] >= 0.49 && probs[b] <= 0.51, "bit " + b + " prob=" + probs[b]);
        }
    }

    @Test
    void avalancheWithinHalfPercent_xxhash64_over100kInputs() {
        double[] probs = HashQuality.avalanche(new XxHash64(7L), 100_000);
        assertEquals(64, probs.length);
        for (int b = 0; b < 64; b++) {
            assertTrue(probs[b] >= 0.49 && probs[b] <= 0.51, "bit " + b + " prob=" + probs[b]);
        }
    }

    @Test
    void chiSquareNearUnity_murmur3_1mKeys_1024buckets() {
        double chi2 = HashQuality.chiSquare(new Murmur3_128(11L), 1_000_000L, 1024);
        assertTrue(chi2 >= 0.90 && chi2 <= 1.10, "murmur3 reduced chi2=" + chi2);
    }

    @Test
    void chiSquareNearUnity_xxhash64_1mKeys_1024buckets() {
        double chi2 = HashQuality.chiSquare(new XxHash64(11L), 1_000_000L, 1024);
        assertTrue(chi2 >= 0.90 && chi2 <= 1.10, "xxhash64 reduced chi2=" + chi2);
    }

    @Test
    void objectHashCodeFailsAvalanche_negativeControl() {
        Hasher weakObjectHash = new Hasher() {
            @Override
            public long hash64(byte[] data, int off, int len) {
                long v = 0L;
                for (int i = 0; i < len; i++) {
                    v = (v << 8) | (data[off + i] & 0xFFL);
                }
                return Long.hashCode(v);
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
        double[] probs = HashQuality.avalanche(weakObjectHash, 100_000);
        boolean anyOutside = false;
        for (double p : probs) {
            if (p < 0.49 || p > 0.51) {
                anyOutside = true;
                break;
            }
        }
        assertTrue(anyOutside, "Long.hashCode negative control must fail avalanche");
    }

    @Test
    void sketchRoutesThroughInjectedHasher_notObjectHashCode() {
        final long[] observed = new long[2];
        Sketch probeA = new StubSketch(new Murmur3_128(1L), observed, 0);
        Sketch probeB = new StubSketch(new XxHash64(1L), observed, 1);
        probeA.add(123456789L);
        probeB.add(123456789L);
        assertNotEquals(observed[0], observed[1]);
    }

    @Test
    void invalidInputsAndEmptySlicesFailClosedOrStayDeterministic() {
        Hasher m = new Murmur3_128(5L);
        Hasher x = new XxHash64(5L);
        byte[] empty = new byte[0];
        assertEquals(m.hash64(empty, 0, 0), m.hash64(new byte[4], 2, 0));
        assertEquals(x.hash64(empty, 0, 0), x.hash64(new byte[4], 2, 0));

        assertThrows(NullPointerException.class, () -> m.hash64(null, 0, 0));
        assertThrows(NullPointerException.class, () -> x.hash64(null, 0, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> m.hash64(new byte[4], -1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> m.hash64(new byte[4], 2, 3));
        assertThrows(IndexOutOfBoundsException.class, () -> x.hash64(new byte[4], 0, -1));
        assertThrows(IllegalArgumentException.class, () -> HashQuality.avalanche(m, 0));
        assertThrows(IllegalArgumentException.class, () -> HashQuality.chiSquare(m, 0, 16));
        assertThrows(IllegalArgumentException.class, () -> HashQuality.chiSquare(m, 100, 0));
    }

    @Test
    void longCodecWriteBytesMatchesToBytesAndValidatesBuffer() {
        byte[] buf = new byte[Long.BYTES];
        for (long v : new long[] {0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, 0x0102030405060708L}) {
            LongCodec.writeBytes(v, buf);
            assertArrayEquals(LongCodec.toBytes(v), buf);
        }
        assertThrows(IllegalArgumentException.class, () -> LongCodec.writeBytes(1L, null));
        assertThrows(IllegalArgumentException.class, () -> LongCodec.writeBytes(1L, new byte[7]));
    }

    @Test
    void hash128IntoOutAndHashLongMatchAllocatingPaths() {
        byte[] sample = "probabilistic-sketches-zero-alloc-check".getBytes(StandardCharsets.UTF_8);
        long[] out = new long[2];
        for (Hasher hasher : List.of(new Murmur3_128(42L), new XxHash64(42L))) {
            hasher.hash128(sample, 0, sample.length, out);
            assertArrayEquals(hasher.hash128(sample, 0, sample.length), out);
            assertThrows(IllegalArgumentException.class, () -> hasher.hash128(sample, 0, sample.length, null));
            assertThrows(IllegalArgumentException.class, () -> hasher.hash128(sample, 0, sample.length, new long[1]));

            for (long v : new long[] {0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, 0x0102030405060708L}) {
                assertEquals(hasher.hash64(LongCodec.toBytes(v), 0, 8), hasher.hashLong(v));
            }
        }
    }

    private record StubSketch(Hasher hasher, long[] sink, int slot) implements Sketch {
        @Override
        public void add(byte[] key) {
            sink[slot] = hasher.hash64(key, 0, key.length);
        }

        @Override
        public long sizeInBytes() {
            return 8L;
        }
    }
}

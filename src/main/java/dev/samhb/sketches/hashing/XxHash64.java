package dev.samhb.sketches.hashing;

import java.util.Objects;

/**
 * Yann Collet's xxHash64 implementation.
 *
 * <p>Thread-safe and stateless. {@link #hash128(byte[], int, int)} places {@link #hash64} in the
 * low lane and an independent mixed-seed hash in the high lane.
 */
public final class XxHash64 implements Hasher {
    private static final long PRIME64_1 = 0x9E3779B185EBCA87L;
    private static final long PRIME64_2 = 0xC2B2AE3D27D4EB4FL;
    private static final long PRIME64_3 = 0x165667B19E3779F9L;
    private static final long PRIME64_4 = 0x85EBCA77C2B2AE63L;
    private static final long PRIME64_5 = 0x27D4EB2F165667C5L;

    private final long seed;

    /**
     * Creates an xxHash64 hasher with the given 64-bit seed.
     *
     * @param seed hash seed
     */
    public XxHash64(long seed) {
        this.seed = seed;
    }

    @Override
    public long hash64(byte[] data, int off, int len) {
        return hashWithSeed(data, off, len, seed);
    }

    @Override
    public long[] hash128(byte[] data, int off, int len) {
        long[] out = new long[2];
        hash128(data, off, len, out);
        return out;
    }

    @Override
    public void hash128(byte[] data, int off, int len, long[] out) {
        if (out == null || out.length < 2) {
            throw new IllegalArgumentException("out must be non-null with length >= 2");
        }
        out[0] = hashWithSeed(data, off, len, seed);
        out[1] = hashWithSeed(data, off, len, seed ^ PRIME64_1);
    }

    @Override
    public long hashLong(long key) {
        long h64 = seed + PRIME64_5 + Long.BYTES;
        h64 ^= round(0L, Long.reverseBytes(key));
        h64 = Long.rotateLeft(h64, 27) * PRIME64_1 + PRIME64_4;
        h64 ^= h64 >>> 33;
        h64 *= PRIME64_2;
        h64 ^= h64 >>> 29;
        h64 *= PRIME64_3;
        h64 ^= h64 >>> 32;
        return h64;
    }

    @Override
    public HashIdentity identity() {
        return new HashIdentity("xxhash64", 1, seed, "le-blocks-be-long");
    }

    @Override
    public Hasher reseed(long newSeed) {
        return new XxHash64(newSeed);
    }

    private static long hashWithSeed(byte[] data, int off, int len, long seed) {
        Objects.requireNonNull(data, "data must not be null");
        Objects.checkFromIndexSize(off, len, data.length);

        int idx = off;
        int end = off + len;
        long h64;

        if (len >= 32) {
            int limit = end - 32;
            long v1 = seed + PRIME64_1 + PRIME64_2;
            long v2 = seed + PRIME64_2;
            long v3 = seed;
            long v4 = seed - PRIME64_1;

            do {
                v1 = round(v1, getLittleEndianLong(data, idx));
                v2 = round(v2, getLittleEndianLong(data, idx + 8));
                v3 = round(v3, getLittleEndianLong(data, idx + 16));
                v4 = round(v4, getLittleEndianLong(data, idx + 24));
                idx += 32;
            } while (idx <= limit);

            h64 = Long.rotateLeft(v1, 1)
                    + Long.rotateLeft(v2, 7)
                    + Long.rotateLeft(v3, 12)
                    + Long.rotateLeft(v4, 18);
            h64 = mergeRound(h64, v1);
            h64 = mergeRound(h64, v2);
            h64 = mergeRound(h64, v3);
            h64 = mergeRound(h64, v4);
        } else {
            h64 = seed + PRIME64_5;
        }

        h64 += len;

        while (end - idx >= 8) {
            long k1 = round(0L, getLittleEndianLong(data, idx));
            h64 ^= k1;
            h64 = Long.rotateLeft(h64, 27) * PRIME64_1 + PRIME64_4;
            idx += 8;
        }

        if (end - idx >= 4) {
            long k1 = ((long) getLittleEndianInt(data, idx)) & 0xFFFFFFFFL;
            h64 ^= k1 * PRIME64_1;
            h64 = Long.rotateLeft(h64, 23) * PRIME64_2 + PRIME64_3;
            idx += 4;
        }

        while (idx < end) {
            h64 ^= ((long) data[idx] & 0xFFL) * PRIME64_5;
            h64 = Long.rotateLeft(h64, 11) * PRIME64_1;
            idx++;
        }

        h64 ^= h64 >>> 33;
        h64 *= PRIME64_2;
        h64 ^= h64 >>> 29;
        h64 *= PRIME64_3;
        h64 ^= h64 >>> 32;
        return h64;
    }

    private static long round(long acc, long input) {
        acc += input * PRIME64_2;
        acc = Long.rotateLeft(acc, 31);
        return acc * PRIME64_1;
    }

    private static long mergeRound(long acc, long val) {
        val = round(0L, val);
        acc ^= val;
        return acc * PRIME64_1 + PRIME64_4;
    }

    private static long getLittleEndianLong(byte[] data, int idx) {
        return ((long) data[idx] & 0xFFL)
                | (((long) data[idx + 1] & 0xFFL) << 8)
                | (((long) data[idx + 2] & 0xFFL) << 16)
                | (((long) data[idx + 3] & 0xFFL) << 24)
                | (((long) data[idx + 4] & 0xFFL) << 32)
                | (((long) data[idx + 5] & 0xFFL) << 40)
                | (((long) data[idx + 6] & 0xFFL) << 48)
                | (((long) data[idx + 7] & 0xFFL) << 56);
    }

    private static int getLittleEndianInt(byte[] data, int idx) {
        return (data[idx] & 0xFF)
                | ((data[idx + 1] & 0xFF) << 8)
                | ((data[idx + 2] & 0xFF) << 16)
                | ((data[idx + 3] & 0xFF) << 24);
    }
}

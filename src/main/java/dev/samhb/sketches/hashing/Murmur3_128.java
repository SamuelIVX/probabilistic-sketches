package dev.samhb.sketches.hashing;

import java.util.Objects;

/**
 * Austin Appleby's MurmurHash3 x64 128-bit hash implementation.
 *
 * <p>Thread-safe and stateless. {@link #hash64(byte[], int, int)} returns the low 64-bit lane.
 */
public final class Murmur3_128 implements Hasher {
    private static final long C1 = 0x87c37b91114253d5L;
    private static final long C2 = 0x4cf5ad432745937fL;

    private final long seed;

    /**
     * Creates a Murmur3-128 hasher with the given 64-bit seed.
     *
     * @param seed hash seed
     */
    public Murmur3_128(long seed) {
        this.seed = seed;
    }

    @Override
    public long hash64(byte[] data, int off, int len) {
        Objects.requireNonNull(data, "data must not be null");
        Objects.checkFromIndexSize(off, len, data.length);
        return hashCore(data, off, len, null);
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
        Objects.requireNonNull(data, "data must not be null");
        Objects.checkFromIndexSize(off, len, data.length);
        hashCore(data, off, len, out);
    }

    @Override
    public long hashLong(long key) {
        long k1 = Long.reverseBytes(key);
        k1 *= C1;
        k1 = Long.rotateLeft(k1, 31);
        k1 *= C2;
        long h1 = (seed ^ k1) ^ 8L;
        long h2 = seed ^ 8L;
        h1 += h2;
        h2 += h1;
        h1 = fmix64(h1);
        h2 = fmix64(h2);
        return h1 + h2;
    }

    private long hashCore(byte[] data, int off, int len, long[] out) {

        long h1 = seed;
        long h2 = seed;
        int nblocks = len >>> 4;

        for (int i = 0; i < nblocks; i++) {
            int idx = off + (i << 4);
            long k1 = getLittleEndianLong(data, idx);
            long k2 = getLittleEndianLong(data, idx + 8);

            k1 *= C1;
            k1 = Long.rotateLeft(k1, 31);
            k1 *= C2;
            h1 ^= k1;
            h1 = Long.rotateLeft(h1, 27);
            h1 += h2;
            h1 = h1 * 5L + 0x52dce729L;

            k2 *= C2;
            k2 = Long.rotateLeft(k2, 33);
            k2 *= C1;
            h2 ^= k2;
            h2 = Long.rotateLeft(h2, 31);
            h2 += h1;
            h2 = h2 * 5L + 0x38495ab5L;
        }

        int tail = off + (nblocks << 4);
        int rem = len & 15;
        long k1 = 0L;
        long k2 = 0L;
        if (rem > 8) {
            for (int i = rem - 1; i >= 8; i--) {
                k2 ^= ((long) data[tail + i] & 0xFFL) << ((i - 8) << 3);
            }
            k2 *= C2;
            k2 = Long.rotateLeft(k2, 33);
            k2 *= C1;
            h2 ^= k2;
        }
        if (rem > 0) {
            int k1End = Math.min(rem, 8);
            for (int i = k1End - 1; i >= 0; i--) {
                k1 ^= ((long) data[tail + i] & 0xFFL) << (i << 3);
            }
            k1 *= C1;
            k1 = Long.rotateLeft(k1, 31);
            k1 *= C2;
            h1 ^= k1;
        }

        h1 ^= len;
        h2 ^= len;

        h1 += h2;
        h2 += h1;

        h1 = fmix64(h1);
        h2 = fmix64(h2);

        h1 += h2;
        h2 += h1;

        if (out != null) {
            out[0] = h1;
            out[1] = h2;
        }
        return h1;
    }

    @Override
    public HashIdentity identity() {
        return new HashIdentity("murmur3_128", 1, seed, "le-blocks-be-long");
    }

    @Override
    public Hasher reseed(long newSeed) {
        return new Murmur3_128(newSeed);
    }

    private static long fmix64(long k) {
        k ^= k >>> 33;
        k *= 0xff51afd7ed558ccdL;
        k ^= k >>> 33;
        k *= 0xc4ceb9fe1a85ec53L;
        k ^= k >>> 33;
        return k;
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
}

package dev.samhb.sketches.hashing;

import java.util.Objects;
import java.util.SplittableRandom;

/** Hash quality diagnostics (avalanche and chi-square uniformity checks). */
public final class HashQuality {
    private static final long QUALITY_SEED = 0x9E3779B97F4A7C15L;

    private HashQuality() {}

    /**
     * Measures single-input-bit avalanche across {@code trials} random 64-bit inputs.
     *
     * @param hasher non-null hasher under test
     * @param trials number of random trials (&gt; 0)
     * @return 64-element array where entry {@code b} is the flip probability of output bit {@code b}
     * @throws NullPointerException if {@code hasher} is null
     * @throws IllegalArgumentException if {@code trials <= 0}
     */
    public static double[] avalanche(Hasher hasher, int trials) {
        Objects.requireNonNull(hasher, "hasher must not be null");
        if (trials <= 0) {
            throw new IllegalArgumentException("trials must be positive: " + trials);
        }

        SplittableRandom rng = new SplittableRandom(QUALITY_SEED);
        int[] bitFlips = new int[64];
        byte[] input = new byte[8];

        for (int t = 0; t < trials; t++) {
            long x = rng.nextLong();
            int flipBit = t & 63;
            long xFlipped = x ^ (1L << flipBit);

            writeLongBigEndian(input, x);
            long h1 = hasher.hash64(input, 0, 8);
            writeLongBigEndian(input, xFlipped);
            long h2 = hasher.hash64(input, 0, 8);

            long diff = h1 ^ h2;
            while (diff != 0L) {
                int bit = Long.numberOfTrailingZeros(diff);
                bitFlips[bit]++;
                diff &= diff - 1L;
            }
        }

        double[] probs = new double[64];
        for (int b = 0; b < 64; b++) {
            probs[b] = (double) bitFlips[b] / trials;
        }
        return probs;
    }

    /**
     * Measures reduced chi-square uniformity across {@code n} distinct keys mapped into {@code buckets} bins.
     *
     * @param hasher non-null hasher under test
     * @param n number of distinct keys (&gt; 0)
     * @param buckets number of histogram buckets (&gt; 0)
     * @return reduced chi-square statistic (values near 1.0 indicate uniform distribution)
     * @throws NullPointerException if {@code hasher} is null
     * @throws IllegalArgumentException if {@code n <= 0} or {@code buckets <= 0}
     */
    public static double chiSquare(Hasher hasher, long n, int buckets) {
        Objects.requireNonNull(hasher, "hasher must not be null");
        if (n <= 0 || buckets <= 0) {
            throw new IllegalArgumentException("n and buckets must be positive");
        }

        long[] counts = new long[buckets];
        byte[] key = new byte[8];
        for (long i = 0; i < n; i++) {
            writeLongBigEndian(key, i);
            long h = hasher.hash64(key, 0, 8);
            int bucket = Long.remainderUnsigned(h, buckets) > Integer.MAX_VALUE
                    ? 0
                    : (int) Long.remainderUnsigned(h, buckets);
            counts[bucket]++;
        }

        double expected = (double) n / buckets;
        double chiSq = 0.0;
        for (long c : counts) {
            double diff = c - expected;
            chiSq += (diff * diff) / expected;
        }
        return buckets == 1 ? chiSq : chiSq / (buckets - 1);
    }

    private static void writeLongBigEndian(byte[] dst, long v) {
        dst[0] = (byte) (v >>> 56);
        dst[1] = (byte) (v >>> 48);
        dst[2] = (byte) (v >>> 40);
        dst[3] = (byte) (v >>> 32);
        dst[4] = (byte) (v >>> 24);
        dst[5] = (byte) (v >>> 16);
        dst[6] = (byte) (v >>> 8);
        dst[7] = (byte) v;
    }
}

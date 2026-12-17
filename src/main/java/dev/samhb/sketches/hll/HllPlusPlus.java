package dev.samhb.sketches.hll;

import dev.samhb.sketches.hashing.Hasher;

/**
 * Heule et al. (2013) HyperLogLog++ cardinality estimator: 64-bit hashing (no {@code 2^32}
 * large-range correction) plus empirical small-to-mid-range bias subtraction and Heule
 * linear-counting switchover thresholds.
 */
public final class HllPlusPlus extends HyperLogLog {
    /**
     * Creates an HLL++ sketch using the default {@code BYTE} register backend.
     *
     * @param p precision in {@code [4, 18]}
     * @param hasher non-null 64-bit hasher
     */
    public HllPlusPlus(int p, Hasher hasher) {
        super(p, Backend.BYTE, hasher);
    }

    private HllPlusPlus(int p, Backend backend, Hasher hasher) {
        super(p, backend, hasher);
    }

    /**
     * Factory selecting either {@code "BYTE"} or {@code "PACKED"} register storage.
     *
     * @param p precision in {@code [4, 18]}
     * @param backend {@code "BYTE"} or {@code "PACKED"}
     * @param hasher non-null 64-bit hasher
     * @return configured {@link HllPlusPlus} instance
     */
    public static HllPlusPlus of(int p, String backend, Hasher hasher) {
        return new HllPlusPlus(p, parseBackend(backend), hasher);
    }

    @Override
    public double estimateCardinality() {
        double sum = 0.0;
        int zeros = 0;
        for (int j = 0; j < m; j++) {
            int r = getRegister(j);
            sum += 1.0 / (1L << r);
            if (r == 0) {
                zeros++;
            }
        }
        double raw = Alpha.forM(m) * m * m / sum;
        double corrected = (raw <= 5.0 * m) ? Math.max(0.0, raw - BiasCorrection.bias(p, raw)) : raw;
        double h = (zeros != 0) ? LinearCounting.estimate(m, zeros) : corrected;
        return (h <= BiasCorrection.threshold(p)) ? h : corrected;
    }
}

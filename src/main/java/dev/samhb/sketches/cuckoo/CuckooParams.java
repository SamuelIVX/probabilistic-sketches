package dev.samhb.sketches.cuckoo;

/**
 * Cuckoo filter configuration parameters {@code (fingerprintBits, bucketSize)} derived from a
 * target false-positive rate {@code epsilon} and bucket size {@code b}.
 */
public record CuckooParams(int fingerprintBits, int bucketSize) {
    public static final int MAX_FINGERPRINT_BITS = 31;

    /** Validates fingerprint width in {@code [1, 31]} and positive bucket size. */
    public CuckooParams {
        if (fingerprintBits < 1 || fingerprintBits > MAX_FINGERPRINT_BITS) {
            throw new IllegalArgumentException(
                    "fingerprintBits must be in [1, 31]: " + fingerprintBits);
        }
        if (bucketSize <= 0) {
            throw new IllegalArgumentException("bucketSize must be positive: " + bucketSize);
        }
    }

    /**
     * Derives the smallest fingerprint bit width {@code f = ceil(log2(2b / epsilon))} achieving
     * full-load false-positive rate {@code <= epsilon}.
     *
     * @param epsilon target false-positive rate in {@code (0, 1)}
     * @param b slots per bucket (&gt; 0)
     * @return derived parameters
     * @throws IllegalArgumentException if arguments are invalid or require {@code f > 31}
     */
    public static CuckooParams forFalsePositiveRate(double epsilon, int b) {
        if (epsilon <= 0.0 || epsilon >= 1.0 || Double.isNaN(epsilon) || b <= 0) {
            throw new IllegalArgumentException("epsilon must be in (0, 1) and b > 0");
        }
        if ((2.0 * b) / (double) ((1L << MAX_FINGERPRINT_BITS) - 1L) > epsilon) {
            throw new IllegalArgumentException("target epsilon requires > 31 fingerprint bits");
        }
        int f = Math.max(1, (int) Math.ceil(Math.log((2.0 * b) / epsilon + 1.0) / Math.log(2.0) - 1e-12));
        while (f < MAX_FINGERPRINT_BITS && (2.0 * b) / (double) ((1L << f) - 1L) > epsilon) {
            f++;
        }
        return new CuckooParams(f, b);
    }

    /**
     * Returns the full-load approximate false-positive rate {@code 2b / (2^f - 1)} (accounting for
     * {@code 0} being reserved as the empty-slot sentinel). Approximation, not a strict bound.
     *
     * @return approximate predicted false-positive rate at full load
     */
    public double predictedFpRate() {
        return (2.0 * bucketSize) / (double) ((1L << fingerprintBits) - 1L);
    }

    /**
     * Returns the load-aware approximate false-positive rate {@code 2b * alpha / (2^f - 1)}
     * (accounting for {@code 0} being reserved as the empty-slot sentinel). Approximation, not a
     * strict bound.
     *
     * @param loadFactor current table occupancy in {@code [0, 1]}
     * @return load-adjusted approximate predicted false-positive rate
     */
    public double predictedFpRate(double loadFactor) {
        return (2.0 * bucketSize * loadFactor) / (double) ((1L << fingerprintBits) - 1L);
    }
}

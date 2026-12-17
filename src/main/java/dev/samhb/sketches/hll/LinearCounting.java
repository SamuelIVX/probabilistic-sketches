package dev.samhb.sketches.hll;

/** Small-range linear-counting estimator {@code m * ln(m / V)}. */
public final class LinearCounting {
    private LinearCounting() {}

    /**
     * Estimates cardinality from {@code m} total registers and {@code zeros} empty registers.
     *
     * @param m total register count (&gt; 0)
     * @param zeros count of zero registers (&gt; 0 and &lt;= m)
     * @return estimated cardinality (&gt;= 0.0)
     * @throws IllegalArgumentException if {@code m <= 0}, {@code zeros <= 0}, or {@code zeros > m}
     */
    public static double estimate(int m, int zeros) {
        if (m <= 0 || zeros <= 0 || zeros > m) {
            throw new IllegalArgumentException(
                    "invalid LinearCounting args: m=" + m + ", zeros=" + zeros);
        }
        return m * Math.log((double) m / zeros);
    }
}

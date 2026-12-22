package dev.samhb.sketches.oracle;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;

/** Exact quantile and CDF oracle backed by a growable {@code double[]} sorted lazily on query. */
public final class QuantileOracle {
    private double[] values = new double[16];
    private int size;
    private boolean sorted = true;

    /**
     * Ingests a single finite double sample.
     *
     * @param value finite sample value
     * @throws IllegalArgumentException if {@code value} is NaN or infinite
     */
    public void add(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("value must be finite: " + value);
        }
        if (size == values.length) {
            values = Arrays.copyOf(values, values.length << 1);
        }
        values[size++] = value;
        sorted = false;
    }

    /**
     * Returns the exact value at 1-based rank {@code max(1, ceil(q * n))}.
     *
     * @param q target quantile in {@code [0, 1]}
     * @return exact quantile value
     * @throws IllegalStateException if no values have been ingested
     * @throws IllegalArgumentException if {@code q} is NaN or outside {@code [0, 1]}
     */
    public double quantile(double q) {
        if (Double.isNaN(q) || q < 0.0 || q > 1.0) {
            throw new IllegalArgumentException("q must be in [0, 1]: " + q);
        }
        if (size == 0) {
            throw new IllegalStateException("QuantileOracle is empty");
        }
        ensureSorted();
        int ceilRank = BigDecimal.valueOf(q)
                .multiply(BigDecimal.valueOf(size))
                .setScale(0, RoundingMode.CEILING)
                .intValueExact();
        int rank = Math.max(1, ceilRank);
        return values[rank - 1];
    }

    /**
     * Returns the exact tie-inclusive cumulative fraction {@code (count <= x) / n}.
     *
     * @param x query threshold (non-NaN)
     * @return cumulative fraction in {@code [0, 1]} (0.0 if empty)
     * @throws IllegalArgumentException if {@code x} is NaN
     */
    public double cdf(double x) {
        if (Double.isNaN(x)) {
            throw new IllegalArgumentException("x must not be NaN");
        }
        if (size == 0) {
            return 0.0;
        }
        ensureSorted();
        int idx = upperBound(values, size, x);
        return (double) idx / size;
    }

    /**
     * Returns the exact strict-less cumulative fraction {@code (count < x) / n}, pairing with
     * {@link #cdf(double)} to form the empirical CDF interval {@code [F-(x), F+(x)]} under ties.
     *
     * @param x query threshold (non-NaN)
     * @return cumulative fraction in {@code [0, 1]} (0.0 if empty)
     * @throws IllegalArgumentException if {@code x} is NaN
     */
    public double cdfLower(double x) {
        if (Double.isNaN(x)) {
            throw new IllegalArgumentException("x must not be NaN");
        }
        if (size == 0) {
            return 0.0;
        }
        ensureSorted();
        int idx = lowerBound(values, size, x);
        return (double) idx / size;
    }

    /**
     * Returns the backing {@code double[]} storage footprint in bytes (including spare capacity).
     *
     * @return backing array size in bytes
     */
    public long sizeInBytes() {
        return (long) values.length * Double.BYTES;
    }

    private void ensureSorted() {
        if (!sorted) {
            Arrays.sort(values, 0, size);
            sorted = true;
        }
    }

    private static int lowerBound(double[] arr, int len, double target) {
        int lo = 0;
        int hi = len;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (arr[mid] < target) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private static int upperBound(double[] arr, int len, double target) {
        int lo = 0;
        int hi = len;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (arr[mid] <= target) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }
}

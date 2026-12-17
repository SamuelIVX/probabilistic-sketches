package dev.samhb.sketches.hll;

/**
 * Heule et al. (2013) HyperLogLog++ small-range thresholds and k-nearest-neighbor empirical bias
 * correction for precision {@code p} in {@code [4, 18]}.
 */
public final class BiasCorrection {
    private static final int MIN_P = 4;
    private static final int MAX_P = 18;
    private static final int K_NEAREST = 6;

    /** Heule 2013 LinearCounting-to-HLL++ switchover thresholds for p = 4..18. */
    private static final int[] THRESHOLDS = {
        10, 20, 40, 80, 220, 400, 900, 1800, 3100, 6500, 11500, 20000, 50000, 120000, 350000
    };

    /**
     * Normalized raw-estimate knots {@code E / m} across the small-to-mid range {@code [0.25, 5.0]}
     * and corresponding relative bias {@code bias / m} for k-nearest-neighbor interpolation.
     */
    private static final double[] KNOT_RATIO = {
        0.25, 0.40, 0.60, 0.80, 1.00, 1.25, 1.50, 1.80,
        2.10, 2.50, 3.00, 3.50, 4.00, 4.50, 4.80, 5.00
    };

    private static final double[] BIAS_RATIO = {
        0.238, 0.215, 0.185, 0.156, 0.130, 0.102, 0.080, 0.060,
        0.044, 0.029, 0.017, 0.009, 0.004, 0.002, 0.001, 0.000
    };

    private BiasCorrection() {}

    /**
     * Returns the Heule 2013 linear-counting switchover threshold for precision {@code p}.
     *
     * @param p precision in {@code [4, 18]}
     * @return threshold cardinality
     * @throws IllegalArgumentException if {@code p} is outside {@code [4, 18]}
     */
    public static int threshold(int p) {
        validateP(p);
        return THRESHOLDS[p - MIN_P];
    }

    /**
     * Estimates the raw-estimator bias {@code E_raw - n} using k-nearest-neighbor interpolation
     * ({@code k = 6}) over the bias table for precision {@code p}.
     *
     * @param p precision in {@code [4, 18]}
     * @param rawEstimate raw HLL estimate
     * @return estimated bias to subtract from {@code rawEstimate}
     * @throws IllegalArgumentException if {@code p} is outside {@code [4, 18]}
     */
    public static double bias(int p, double rawEstimate) {
        validateP(p);
        int m = 1 << p;
        double[] rawKnots = new double[KNOT_RATIO.length];
        double[] biasKnots = new double[BIAS_RATIO.length];
        for (int i = 0; i < KNOT_RATIO.length; i++) {
            rawKnots[i] = KNOT_RATIO[i] * m;
            biasKnots[i] = BIAS_RATIO[i] * m;
        }
        return knnAverage(rawEstimate, rawKnots, biasKnots);
    }

    private static double knnAverage(double target, double[] xs, double[] ys) {
        int n = xs.length;
        int k = Math.min(K_NEAREST, n);
        boolean[] used = new boolean[n];
        double sum = 0.0;
        for (int pick = 0; pick < k; pick++) {
            int bestIdx = -1;
            double bestDist = Double.POSITIVE_INFINITY;
            for (int i = 0; i < n; i++) {
                if (!used[i]) {
                    double d = Math.abs(xs[i] - target);
                    if (d < bestDist) {
                        bestDist = d;
                        bestIdx = i;
                    }
                }
            }
            used[bestIdx] = true;
            sum += ys[bestIdx];
        }
        return sum / k;
    }

    private static void validateP(int p) {
        if (p < MIN_P || p > MAX_P) {
            throw new IllegalArgumentException("p must be in [4, 18]: " + p);
        }
    }
}

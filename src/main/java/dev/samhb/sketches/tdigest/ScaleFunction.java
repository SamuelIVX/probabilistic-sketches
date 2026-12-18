package dev.samhb.sketches.tdigest;

/**
 * Dunning &amp; Ertl scale functions mapping quantile {@code q in [0, 1]} to scale index {@code k}
 * and back, controlling centroid resolution across the distribution.
 */
public interface ScaleFunction {
    /**
     * Maps quantile {@code q} in {@code [0, 1]} to scaled index {@code k}.
     *
     * @param q quantile in {@code [0, 1]}
     * @param compression compression parameter delta (&gt; 0)
     * @param totalWeight total sample weight (&gt; 0)
     * @return scaled index {@code k}
     */
    double k(double q, double compression, double totalWeight);

    /**
     * Inverse of {@link #k(double, double, double)}: maps scaled index {@code k} back to quantile
     * {@code q in [0, 1]}.
     *
     * @param k scaled index
     * @param compression compression parameter delta (&gt; 0)
     * @param totalWeight total sample weight (&gt; 0)
     * @return quantile {@code q in [0, 1]}
     */
    double q(double k, double compression, double totalWeight);

    /** Linear scale function (uniform resolution, weakest tail accuracy). */
    ScaleFunction K0 = new ScaleFunction() {
        @Override
        public double k(double q, double compression, double totalWeight) {
            return (compression * 0.5) * clampUnit(q);
        }

        @Override
        public double q(double k, double compression, double totalWeight) {
            return clampUnit((2.0 * k) / compression);
        }
    };

    /** Arcsin scale function (default): strong tail refinement near {@code q = 0} and {@code q = 1}. */
    ScaleFunction K1 = new ScaleFunction() {
        @Override
        public double k(double q, double compression, double totalWeight) {
            double clamped = clampUnit(2.0 * clampUnit(q) - 1.0, -1.0, 1.0);
            return (compression / (2.0 * Math.PI)) * Math.asin(clamped);
        }

        @Override
        public double q(double k, double compression, double totalWeight) {
            double maxK = compression / 4.0;
            double clampedK = clampUnit(k, -maxK, maxK);
            double x = Math.sin(2.0 * Math.PI * (clampedK / compression));
            return clampUnit(0.5 * (x + 1.0));
        }
    };

    /** Log-odds scale function: steepest tail refinement as {@code n / delta} grows. */
    ScaleFunction K2 = new ScaleFunction() {
        private static final double EPS = 1e-15;

        @Override
        public double k(double q, double compression, double totalWeight) {
            double qc = clampUnit(q, EPS, 1.0 - EPS);
            return (compression / denom(compression, totalWeight)) * Math.log(qc / (1.0 - qc));
        }

        @Override
        public double q(double k, double compression, double totalWeight) {
            if (k == 0.0) {
                return 0.5;
            }
            double z = (k / compression) * denom(compression, totalWeight);
            if (Double.isNaN(z)) {
                return 0.5;
            }
            if (z >= 0.0) {
                return clampUnit(1.0 / (1.0 + Math.exp(-z)));
            }
            double ez = Math.exp(z);
            return clampUnit(ez / (1.0 + ez));
        }

        private double denom(double compression, double totalWeight) {
            double logRatio = Math.max(0.0, Math.log(totalWeight) - Math.log(compression));
            return 4.0 * logRatio + 24.0;
        }
    };

    private static double clampUnit(double v) {
        return clampUnit(v, 0.0, 1.0);
    }

    private static double clampUnit(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}

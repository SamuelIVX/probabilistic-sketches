package dev.samhb.sketches.cms;

/**
 * Count-Min Sketch dimensions {@code (width, depth)} derived from target error parameters
 * {@code (epsilon, delta)}, with {@code width} rounded up to the next power of two.
 */
public record CmsDimensions(int width, int depth) {
    /** Validates that {@code width} is a positive power of two and {@code depth} is positive. */
    public CmsDimensions {
        if (width <= 0 || (width & (width - 1)) != 0 || depth <= 0) {
            throw new IllegalArgumentException(
                    "width must be a positive power of two and depth > 0: ("
                            + width
                            + ", "
                            + depth
                            + ")");
        }
    }

    /**
     * Derives {@code width = nextPow2(ceil(e / epsilon))} and {@code depth = ceil(-ln(delta))}.
     *
     * @param epsilon additive error factor in {@code (0, 1)}
     * @param delta failure probability in {@code (0, 1)}
     * @return derived dimensions
     * @throws IllegalArgumentException if {@code epsilon} or {@code delta} is outside {@code (0, 1)},
     *     non-finite, or requires {@code width > 2^30}
     */
    public static CmsDimensions of(double epsilon, double delta) {
        if (epsilon <= 0.0 || epsilon >= 1.0 || Double.isNaN(epsilon)
                || delta <= 0.0 || delta >= 1.0 || Double.isNaN(delta)) {
            throw new IllegalArgumentException(
                    "epsilon and delta must be in (0, 1): epsilon=" + epsilon + ", delta=" + delta);
        }
        double rawW = Math.ceil(Math.E / epsilon);
        if (rawW > (1 << 30)) {
            throw new IllegalArgumentException("epsilon too small for int power-of-two width: " + epsilon);
        }
        int ceilW = (int) rawW;
        int w = (ceilW <= 1) ? 1 : Integer.highestOneBit(ceilW - 1) << 1;
        int d = Math.max(1, (int) Math.ceil(-Math.log(delta)));
        return new CmsDimensions(w, d);
    }
}

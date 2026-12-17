package dev.samhb.sketches.hll;

/** Flajolet et al. (2007) bias-correction constants {@code alpha_m} for HyperLogLog. */
public final class Alpha {
    private Alpha() {}

    /**
     * Returns the {@code alpha_m} constant for {@code m = 2^p} registers.
     *
     * @param m number of registers (power of two &gt;= 16)
     * @return {@code alpha_m} constant
     * @throws IllegalArgumentException if {@code m < 16} or not a power of two
     */
    public static double forM(int m) {
        if (m < 16 || (m & (m - 1)) != 0) {
            throw new IllegalArgumentException("m must be a power of two >= 16: " + m);
        }
        return switch (m) {
            case 16 -> 0.673;
            case 32 -> 0.697;
            case 64 -> 0.709;
            default -> 0.7213 / (1.0 + 1.079 / m);
        };
    }
}

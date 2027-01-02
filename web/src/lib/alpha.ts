/** Flajolet et al. (2007) bias-correction constants {@code alpha_m} for HyperLogLog. */
export const Alpha = {
  /**
   * Returns the {@code alpha_m} constant for {@code m = 2^p} registers.
   *
   * @param m number of registers (power of two >= 16)
   */
  forM(m: number): number {
    if (!Number.isInteger(m) || m < 16 || (m & (m - 1)) !== 0) {
      throw new Error(`m must be a power of two >= 16: ${m}`);
    }
    switch (m) {
      case 16:
        return 0.673;
      case 32:
        return 0.697;
      case 64:
        return 0.709;
      default:
        return 0.7213 / (1.0 + 1.079 / m);
    }
  },
};

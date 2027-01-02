/** Small-range linear-counting estimator {@code m * ln(m / V)}. */
export const LinearCounting = {
  /**
   * Estimates cardinality from {@code m} total registers and {@code zeros} empty registers.
   *
   * @param m total register count (> 0)
   * @param zeros count of zero registers (> 0 and <= m)
   */
  estimate(m: number, zeros: number): number {
    if (!Number.isInteger(m) || !Number.isInteger(zeros) || m <= 0 || zeros <= 0 || zeros > m) {
      throw new Error(`invalid LinearCounting args: m=${m}, zeros=${zeros}`);
    }
    return m * Math.log(m / zeros);
  },
};

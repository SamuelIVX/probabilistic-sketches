/** Count-Min Sketch dimensions (width, depth) derived from target error (epsilon, delta). */
export class CmsDimensions {
  public readonly width: number;
  public readonly depth: number;

  constructor(width: number, depth: number) {
    if (width <= 0 || (width & (width - 1)) !== 0 || depth <= 0) {
      throw new Error(
        `width must be a positive power of two and depth > 0: (${width}, ${depth})`,
      );
    }
    this.width = width;
    this.depth = depth;
  }

  /**
   * Derives width = nextPow2(ceil(e / epsilon)) and depth = ceil(-ln(delta)).
   */
  static of(epsilon: number, delta: number): CmsDimensions {
    if (
      epsilon <= 0.0 ||
      epsilon >= 1.0 ||
      Number.isNaN(epsilon) ||
      delta <= 0.0 ||
      delta >= 1.0 ||
      Number.isNaN(delta)
    ) {
      throw new Error(
        `epsilon and delta must be in (0, 1): epsilon=${epsilon}, delta=${delta}`,
      );
    }
    const rawW = Math.ceil(Math.E / epsilon);
    if (rawW > 1 << 30) {
      throw new Error(`epsilon too small for int power-of-two width: ${epsilon}`);
    }
    const ceilW = rawW;
    const w = ceilW <= 1 ? 1 : (highestOneBit(ceilW - 1) << 1);
    const d = Math.max(1, Math.ceil(-Math.log(delta)));
    return new CmsDimensions(w, d);
  }
}

function highestOneBit(v: number): number {
  v |= v >>> 1;
  v |= v >>> 2;
  v |= v >>> 4;
  v |= v >>> 8;
  v |= v >>> 16;
  return v - (v >>> 1);
}

/**
 * Dunning & Ertl scale functions mapping quantile q in [0, 1] to scale index k and back.
 * Bit-exact port of Java ScaleFunction (K0, K1, K2).
 */
export interface ScaleFunction {
  readonly name: "K0" | "K1" | "K2";
  k(q: number, compression: number, totalWeight: number): number;
  q(k: number, compression: number, totalWeight: number): number;
}

function clamp(v: number, lo = 0.0, hi = 1.0): number {
  return Math.max(lo, Math.min(hi, v));
}

export const ScaleK0: ScaleFunction = {
  name: "K0",
  k(q, compression) {
    return compression * 0.5 * clamp(q);
  },
  q(k, compression) {
    return clamp((2.0 * k) / compression);
  },
};

export const ScaleK1: ScaleFunction = {
  name: "K1",
  k(q, compression) {
    const clamped = clamp(2.0 * clamp(q) - 1.0, -1.0, 1.0);
    return (compression / (2.0 * Math.PI)) * Math.asin(clamped);
  },
  q(k, compression) {
    const maxK = compression / 4.0;
    const clampedK = clamp(k, -maxK, maxK);
    const x = Math.sin(2.0 * Math.PI * (clampedK / compression));
    return clamp(0.5 * (x + 1.0));
  },
};

const K2_EPS = 1e-15;
function k2Denom(compression: number, totalWeight: number): number {
  const logRatio = Math.max(0.0, Math.log(totalWeight) - Math.log(compression));
  return 4.0 * logRatio + 24.0;
}

export const ScaleK2: ScaleFunction = {
  name: "K2",
  k(q, compression, totalWeight) {
    const qc = clamp(q, K2_EPS, 1.0 - K2_EPS);
    return (compression / k2Denom(compression, totalWeight)) * Math.log(qc / (1.0 - qc));
  },
  q(k, compression, totalWeight) {
    if (k === 0.0) {
      return 0.5;
    }
    const z = (k / compression) * k2Denom(compression, totalWeight);
    if (Number.isNaN(z)) {
      return 0.5;
    }
    if (z >= 0.0) {
      return clamp(1.0 / (1.0 + Math.exp(-z)));
    }
    const ez = Math.exp(z);
    return clamp(ez / (1.0 + ez));
  },
};

export const SCALE_FUNCTIONS: Record<"K0" | "K1" | "K2", ScaleFunction> = {
  K0: ScaleK0,
  K1: ScaleK1,
  K2: ScaleK2,
};

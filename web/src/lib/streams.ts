import { LongCodec } from "@/lib/long-codec";
import { asLong, ushr } from "@/lib/long-ops";

/** Deterministic, replayable stream of 8-byte big-endian keys. */
export interface StreamSource {
  /**
   * Returns an iterator emitting {@code n} deterministic keys for this stream's seed.
   *
   * @param n number of keys to emit (&gt;= 0)
   * @return iterator over {@code n} 8-byte keys
   * @throws Error if {@code n < 0}
   */
  keys(n: number): IterableIterator<Uint8Array>;

  /**
   * Returns the seed governing this stream.
   *
   * @return stream seed
   */
  seed(): number;
}

/**
 * Uniformly distributed stream of 64-bit keys in {@code [0, universe)}.
 * Bit-exact port of Java {@code UniformStream} using splitmix64 for determinism across seeds.
 */
export class UniformStream implements StreamSource {
  private readonly _seed: number;
  private readonly _universe: bigint;

  /**
   * Creates a uniform stream over {@code [0, universe)}.
   *
   * @param seed RNG seed
   * @param universe exclusive upper bound (&gt; 0)
   * @throws Error if {@code universe <= 0}
   */
  constructor(seed: number, universe: number) {
    if (universe <= 0) {
      throw new Error("universe must be positive: " + universe);
    }
    this._seed = seed;
    this._universe = BigInt(universe);
  }

  *keys(n: number): IterableIterator<Uint8Array> {
    if (n < 0) {
      throw new Error("n must be non-negative: " + n);
    }
    const rng = new SplittableRandom(this._seed);
    let remaining = n;
    while (remaining-- > 0) {
      const val = rng.nextLong(this._universe);
      yield LongCodec.toBytes(val);
    }
  }

  seed(): number {
    return this._seed;
  }
}

/**
 * Zipfian-distributed key stream over {@code [0, universe)} using O(1)-space Hörmann–Derflinger
 * rejection-inversion sampling. Supports universes up to {@link Number.MAX_SAFE_INTEGER}.
 *
 * Bit-exact port of Java {@code ZipfianStream}.
 */
export class ZipfianStream implements StreamSource {
  private readonly _seed: number;
  private readonly _universe: number;
  private readonly _theta: number;
  private readonly _hMax: number;
  private readonly _h0: number;

  /**
   * Creates a Zipfian stream over {@code [0, universe)} with skew {@code theta}.
   *
   * @param seed RNG seed
   * @param universe number of distinct ranks (&gt; 0)
   * @param theta Zipfian skew parameter (&gt; 0, finite)
   * @throws Error if {@code universe <= 0} or {@code theta <= 0} or non-finite
   */
  constructor(seed: number, universe: number, theta: number) {
    if (universe <= 0) {
      throw new Error("universe must be positive: " + universe);
    }
    if (theta <= 0.0 || !Number.isFinite(theta)) {
      throw new Error("theta must be finite and positive: " + theta);
    }
    this._seed = seed;
    this._universe = universe;
    this._theta = theta;
    this._hMax = hIntegral(universe + 0.5, theta);
    this._h0 = hIntegral(1.5, theta) - 1.0;
  }

  *keys(n: number): IterableIterator<Uint8Array> {
    if (n < 0) {
      throw new Error("n must be non-negative: " + n);
    }
    const rng = new SplittableRandom(this._seed);
    let remaining = n;
    while (remaining-- > 0) {
      const rank = this.sampleRankMinusOne(rng);
      yield LongCodec.toBytes(BigInt(rank));
    }
  }

  seed(): number {
    return this._seed;
  }

  private sampleRankMinusOne(rng: SplittableRandom): number {
    if (this._universe === 1) {
      return 0;
    }
    while (true) {
      const u = this._hMax - rng.nextDouble() * (this._hMax - this._h0);
      const x = hIntegralInverse(u, this._theta);
      let k = Math.floor(x + 0.5);
      if (k < 1) {
        k = 1;
      } else if (k > this._universe) {
        k = this._universe;
      }
      if (k === 1) {
        if (u <= this._h0 + 1.0) {
          return 0;
        }
      } else {
        const acceptThreshold = hIntegral(k + 0.5, this._theta) - Math.pow(k, -this._theta);
        if (u >= acceptThreshold) {
          return k - 1;
        }
      }
    }
  }
}

/** Sequential key stream starting at {@code start} (adversarial hash-clustering workload). */
export class SequentialStream implements StreamSource {
  private readonly _start: number;

  /**
   * Creates a sequential stream starting at {@code start}.
   *
   * @param start initial key value
   */
  constructor(start: number) {
    this._start = start;
  }

  *keys(n: number): IterableIterator<Uint8Array> {
    if (n < 0) {
      throw new Error("n must be non-negative: " + n);
    }
    let remaining = n;
    let current = BigInt(this._start);
    while (remaining-- > 0) {
      yield LongCodec.toBytes(current);
      current = current + BigInt(1);
    }
  }

  seed(): number {
    return this._start;
  }
}

/**
 * SplittableRandom-compatible generator using Java's splitmix64 internal. Mirrors Java's
 * SplittableRandom output for the same seed so Java and TS streams produce identical key
 * sequences.
 */
export class SplittableRandom {
  private static readonly GOLDEN_GAMMA = BigInt("0x9e3779b97f4a7c15");

  private seed: bigint;

  constructor(seed: number) {
    this.seed = asLong(BigInt(seed));
  }

  private nextLong64(): bigint {
    this.seed = asLong(this.seed + SplittableRandom.GOLDEN_GAMMA);
    let z = this.seed;
    z = asLong((z ^ ushr(z, 30)) * BigInt("0xbf58476d1ce4e5b9"));
    z = asLong((z ^ ushr(z, 27)) * BigInt("0x94d049bb133111eb"));
    return asLong(z ^ ushr(z, 31));
  }

  nextDouble(): number {
    const bits = ushr(this.nextLong64(), 11); // 53 bits of significance
    return Number(bits) / Number(BigInt("0x20000000000000")); // 2^53
  }

  nextLong(bound: bigint): bigint {
    if (bound <= BigInt(0)) {
      throw new Error("bound must be positive");
    }
    const m = bound - BigInt(1);
    if ((bound & m) === BigInt(0)) {
      return this.nextLong64() & m;
    }
    let u = ushr(this.nextLong64(), 1);
    let v = u % bound;
    while (asLong(u + m - v) < BigInt(0)) {
      u = ushr(this.nextLong64(), 1);
      v = u % bound;
    }
    return v;
  }
}

function hIntegral(x: number, theta: number): number {
  const logX = Math.log(x);
  if (Math.abs(1.0 - theta) < 1e-8) {
    return logX;
  }
  return Math.expm1((1.0 - theta) * logX) / (1.0 - theta);
}

function hIntegralInverse(y: number, theta: number): number {
  if (Math.abs(1.0 - theta) < 1e-8) {
    return Math.exp(y);
  }
  const t = (1.0 - theta) * y;
  if (t <= -1.0) {
    return 0.5;
  }
  return Math.exp(Math.log1p(t) / (1.0 - theta));
}

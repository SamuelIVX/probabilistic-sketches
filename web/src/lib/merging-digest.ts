import { ScaleFunction, ScaleK1 } from "@/lib/scale-function";

export interface Centroid {
  readonly mean: number;
  readonly weight: number;
}

function compareDouble(a: number, b: number): number {
  if (a < b) return -1;
  if (a > b) return 1;
  if (a === b) {
    if (a === 0) {
      const aNeg = Object.is(a, -0);
      const bNeg = Object.is(b, -0);
      return aNeg === bNeg ? 0 : aNeg ? -1 : 1;
    }
    return 0;
  }
  const aNaN = Number.isNaN(a);
  const bNaN = Number.isNaN(b);
  return aNaN === bNaN ? 0 : aNaN ? 1 : -1;
}

function compareIndex(a: number, b: number, keys: Float64Array): number {
  const cmp = compareDouble(keys[a], keys[b]);
  return cmp !== 0 ? cmp : a < b ? -1 : a > b ? 1 : 0;
}

function siftDown(order: Int32Array, keys: Float64Array, root: number, size: number): void {
  const value = order[root];
  const half = size >>> 1;
  while (root < half) {
    let child = (root << 1) + 1;
    const right = child + 1;
    let childIdx = order[child];
    if (right < size && compareIndex(order[right], childIdx, keys) > 0) {
      child = right;
      childIdx = order[right];
    }
    if (compareIndex(value, childIdx, keys) >= 0) {
      break;
    }
    order[root] = childIdx;
    root = child;
  }
  order[root] = value;
}

function sortByMean(order: Int32Array, keys: Float64Array, n: number): void {
  for (let i = (n >>> 1) - 1; i >= 0; i--) {
    siftDown(order, keys, i, n);
  }
  for (let end = n - 1; end > 0; end--) {
    const tmp = order[0];
    order[0] = order[end];
    order[end] = tmp;
    siftDown(order, keys, 0, end);
  }
}

function lerp(a: number, b: number, t: number): number {
  return (1.0 - t) * a + t * b;
}

function safeFraction(x: number, lo: number, hi: number): number {
  const denom = hi - lo;
  if (Number.isFinite(denom)) {
    return (x - lo) / denom;
  }
  return (0.5 * x - 0.5 * lo) / (0.5 * hi - 0.5 * lo);
}

/**
 * Merging t-digest (Dunning & Ertl) with selectable scale function (K0/K1/K2).
 * Bit-exact port of Java MergingDigest.
 */
export class MergingDigest {
  static readonly MAX_COMPRESSION = 1_000_000.0;

  private readonly _compression: number;
  private readonly _scale: ScaleFunction;

  private means: Float64Array;
  private weights: Float64Array;
  private _centroidCount = 0;

  private bufferMeans: Float64Array;
  private bufferWeights: Float64Array;
  private bufferUniform: Uint8Array;
  private bufferCount = 0;

  private allMeans: Float64Array;
  private allWeights: Float64Array;
  private splittable: Uint8Array;
  private order: Int32Array;
  private outMeans: Float64Array;
  private outWeights: Float64Array;

  private _totalWeight = 0.0;
  private mergedWeight = 0.0;
  private _min = Infinity;
  private _max = -Infinity;
  private uniformCollapsed = false;

  constructor(compression: number, scale: ScaleFunction = ScaleK1) {
    if (
      !Number.isFinite(compression) ||
      compression <= 0.0 ||
      compression > MergingDigest.MAX_COMPRESSION
    ) {
      throw new Error(
        `compression must be finite in (0, ${MergingDigest.MAX_COMPRESSION}]: ${compression}`,
      );
    }
    if (!scale) {
      throw new Error("scale must not be null");
    }
    this._compression = compression;
    this._scale = scale;

    const maxCentroids = Math.max(16, Math.ceil(compression) + 16);
    const bufferCap = Math.max(64, Math.ceil(5.0 * compression));
    this.means = new Float64Array(maxCentroids);
    this.weights = new Float64Array(maxCentroids);
    this.bufferMeans = new Float64Array(bufferCap);
    this.bufferWeights = new Float64Array(bufferCap);
    this.bufferUniform = new Uint8Array(bufferCap);

    const scratch = maxCentroids + bufferCap;
    this.allMeans = new Float64Array(scratch);
    this.allWeights = new Float64Array(scratch);
    this.splittable = new Uint8Array(scratch);
    this.order = new Int32Array(scratch);
    this.outMeans = new Float64Array(scratch);
    this.outWeights = new Float64Array(scratch);
  }

  add(value: number): void {
    if (!Number.isFinite(value)) {
      throw new Error(`value must be finite: ${value}`);
    }
    if (value < this._min) this._min = value;
    if (value > this._max) this._max = value;
    this.bufferMeans[this.bufferCount] = value;
    this.bufferWeights[this.bufferCount] = 1.0;
    this.bufferUniform[this.bufferCount] = 0;
    this.bufferCount++;
    this._totalWeight += 1.0;
    if (this.bufferCount === this.bufferMeans.length) {
      this.flush();
    }
  }

  merge(other: MergingDigest): void {
    if (!other) {
      throw new Error("other must not be null");
    }
    if (other === this) {
      if (this._totalWeight === 0.0) return;
      this.flush();
      const count = this._centroidCount;
      const snapMeans = this.means.slice(0, count);
      const snapWeights = this.weights.slice(0, count);
      const snapUniform = this.uniformCollapsed;
      for (let i = 0; i < count; i++) {
        this.addBuffered(snapMeans[i], snapWeights[i], snapUniform);
      }
      this.flush();
      return;
    }
    if (other._totalWeight === 0.0) return;
    if (this._scale !== other._scale) {
      throw new Error(`scale mismatch: this=${this._scale.name}, other=${other._scale.name}`);
    }
    if (compareDouble(this._compression, other._compression) !== 0) {
      throw new Error(
        `compression mismatch: this=${this._compression}, other=${other._compression}`,
      );
    }
    other.flush();
    if (other._min < this._min) this._min = other._min;
    if (other._max > this._max) this._max = other._max;
    for (let i = 0; i < other._centroidCount; i++) {
      this.addBuffered(other.means[i], other.weights[i], other.uniformCollapsed);
    }
    this.flush();
  }

  quantile(q: number): number {
    if (Number.isNaN(q) || q < 0.0 || q > 1.0) {
      throw new Error(`q must be in [0, 1]: ${q}`);
    }
    if (this._totalWeight === 0.0) {
      throw new Error("TDigest is empty");
    }
    this.flush();
    if (this._min === this._max) return this.means[0];
    if (q === 0.0) return this._min;
    if (q === 1.0) return this._max;

    const index = q * this._totalWeight;
    const halfFirst = this.weights[0] * 0.5;
    if (index < halfFirst) {
      return lerp(this._min, this.means[0], index / halfFirst);
    }

    let weightSoFar = halfFirst;
    for (let i = 0; i < this._centroidCount - 1; i++) {
      const dw = (this.weights[i] + this.weights[i + 1]) * 0.5;
      if (weightSoFar + dw > index) {
        return lerp(this.means[i], this.means[i + 1], (index - weightSoFar) / dw);
      }
      weightSoFar += dw;
    }

    const halfLast = this.weights[this._centroidCount - 1] * 0.5;
    const remaining = this._totalWeight - weightSoFar;
    if (halfLast <= 0.0 || remaining <= 0.0) {
      return this._max;
    }
    return lerp(this.means[this._centroidCount - 1], this._max, Math.min(1.0, (index - weightSoFar) / remaining));
  }

  cdf(x: number): number {
    if (Number.isNaN(x)) {
      throw new Error("x must not be NaN");
    }
    if (this._totalWeight === 0.0) return NaN;
    this.flush();
    if (x < this._min) return 0.0;
    if (x >= this._max) return 1.0;
    if (this._min === this._max) return 1.0;

    if (x < this.means[0]) {
      if (this.means[0] <= this._min) {
        return (this.weights[0] * 0.5) / this._totalWeight;
      }
      return (this.weights[0] * 0.5 * safeFraction(x, this._min, this.means[0])) / this._totalWeight;
    }

    let weightSoFar = this.weights[0] * 0.5;
    for (let i = 0; i < this._centroidCount - 1; i++) {
      const dw = (this.weights[i] + this.weights[i + 1]) * 0.5;
      if (x < this.means[i + 1]) {
        if (this.means[i + 1] <= this.means[i]) {
          return (weightSoFar + dw) / this._totalWeight;
        }
        return (weightSoFar + dw * safeFraction(x, this.means[i], this.means[i + 1])) / this._totalWeight;
      }
      weightSoFar += dw;
    }

    if (this._max <= this.means[this._centroidCount - 1]) {
      return 1.0;
    }
    const tailFrac = safeFraction(x, this.means[this._centroidCount - 1], this._max);
    const remaining = this._totalWeight - weightSoFar;
    return Math.min(1.0, (weightSoFar + remaining * tailFrac) / this._totalWeight);
  }

  compression(): number {
    return this._compression;
  }

  scale(): ScaleFunction {
    return this._scale;
  }

  min(): number {
    return this._min;
  }

  max(): number {
    return this._max;
  }

  totalWeight(): number {
    return this._totalWeight;
  }

  isUniformCollapsed(): boolean {
    return this.uniformCollapsed;
  }

  centroidCount(): number {
    this.flush();
    return this._centroidCount;
  }

  centroids(): Centroid[] {
    this.flush();
    const out: Centroid[] = [];
    for (let i = 0; i < this._centroidCount; i++) {
      out.push({ mean: this.means[i], weight: this.weights[i] });
    }
    return out;
  }

  static fromCentroids(
    compression: number,
    scale: ScaleFunction,
    min: number,
    max: number,
    totalWeight: number,
    uniformCollapsed: boolean,
    means: readonly number[],
    weights: readonly number[],
  ): MergingDigest {
    if (means.length !== weights.length) {
      throw new Error(`means/weights length mismatch: ${means.length} vs ${weights.length}`);
    }
    if (!Number.isFinite(totalWeight) || totalWeight < 0.0) {
      throw new Error(`invalid totalWeight: ${totalWeight}`);
    }
    const digest = new MergingDigest(compression, scale);
    if (means.length === 0) {
      if (totalWeight !== 0.0) {
        throw new Error("non-zero totalWeight with zero centroids");
      }
      return digest;
    }
    if (totalWeight <= 0.0) {
      throw new Error(`non-empty digest requires totalWeight > 0: ${totalWeight}`);
    }
    if (!Number.isFinite(min) || !Number.isFinite(max) || min > max) {
      throw new Error(`invalid min/max: min=${min}, max=${max}`);
    }
    let weightSum = 0.0;
    let prevMean = -Infinity;
    for (let i = 0; i < means.length; i++) {
      const m = means[i];
      const w = weights[i];
      if (!Number.isFinite(m) || m < min || m > max) {
        throw new Error(`centroid mean out of [${min}, ${max}] at ${i}: ${m}`);
      }
      if (m < prevMean) {
        throw new Error(`centroid means must be sorted non-decreasing at ${i}`);
      }
      if (!Number.isFinite(w) || w <= 0.0) {
        throw new Error(`centroid weight must be finite and > 0 at ${i}: ${w}`);
      }
      prevMean = m;
      weightSum += w;
    }
    const tol = Math.max(1e-9, Math.abs(totalWeight) * 1e-9);
    if (!Number.isFinite(weightSum) || Math.abs(weightSum - totalWeight) > tol) {
      throw new Error(`centroid weight sum mismatch: sum=${weightSum}, totalWeight=${totalWeight}`);
    }
    if (uniformCollapsed && (means.length !== 1 || min !== max || means[0] !== min)) {
      throw new Error("inconsistent uniformCollapsed metadata");
    }
    digest._min = min;
    digest._max = max;
    digest._totalWeight = totalWeight;
    digest.mergedWeight = totalWeight;
    digest.uniformCollapsed = uniformCollapsed;
    digest.means = Float64Array.from(means);
    digest.weights = Float64Array.from(weights);
    digest._centroidCount = means.length;
    digest.ensureScratchCapacity(digest._centroidCount + digest.bufferMeans.length);
    return digest;
  }

  sizeInBytes(): bigint {
    const doubleArrays =
      this.means.length +
      this.weights.length +
      this.bufferMeans.length +
      this.bufferWeights.length +
      this.allMeans.length +
      this.allWeights.length +
      this.outMeans.length +
      this.outWeights.length;
    const boolArrays = this.bufferUniform.length + this.splittable.length;
    const intArrays = this.order.length;
    return BigInt(doubleArrays) * BigInt(8) + BigInt(boolArrays) + BigInt(intArrays) * BigInt(4);
  }

  private addBuffered(mean: number, weight: number, uniform: boolean): void {
    this.bufferMeans[this.bufferCount] = mean;
    this.bufferWeights[this.bufferCount] = weight;
    this.bufferUniform[this.bufferCount] = uniform ? 1 : 0;
    this.bufferCount++;
    this._totalWeight += weight;
    if (this.bufferCount === this.bufferMeans.length) {
      this.flush();
    }
  }

  private flush(): void {
    if (this.bufferCount === 0) return;
    const n = this._centroidCount + this.bufferCount;
    this.ensureScratchCapacity(n);

    this.allMeans.set(this.means.subarray(0, this._centroidCount), 0);
    this.allWeights.set(this.weights.subarray(0, this._centroidCount), 0);
    this.splittable.fill(0, 0, this._centroidCount);
    if (this.uniformCollapsed && this._centroidCount === 1) {
      this.splittable[0] = 1;
    }
    this.allMeans.set(this.bufferMeans.subarray(0, this.bufferCount), this._centroidCount);
    this.allWeights.set(this.bufferWeights.subarray(0, this.bufferCount), this._centroidCount);
    this.splittable.set(this.bufferUniform.subarray(0, this.bufferCount), this._centroidCount);

    let newTotal = this.mergedWeight;
    for (let i = 0; i < this.bufferCount; i++) {
      newTotal += this.bufferWeights[i];
    }
    this._totalWeight = newTotal;
    this.mergedWeight = newTotal;
    this.bufferCount = 0;

    if (this._min === this._max) {
      this.ensureCentroidCapacity(1);
      this.means[0] = this._min;
      this.weights[0] = this._totalWeight;
      this._centroidCount = 1;
      this.uniformCollapsed = true;
      return;
    }
    this.uniformCollapsed = false;

    for (let i = 0; i < n; i++) {
      this.order[i] = i;
    }
    sortByMean(this.order, this.allMeans, n);

    const outCap = Math.max(n, Math.ceil(this._compression) + 16);
    this.ensureOutCapacity(outCap);
    let outCount = 0;

    let weightSoFar = 0.0;
    let kLeft = this._scale.k(0.0, this._compression, this._totalWeight);
    let curMean = 0.0;
    let curWeight = 0.0;

    for (let i = 0; i < n; i++) {
      const idx = this.order[i];
      const nextMean = this.allMeans[idx];
      let rem = this.allWeights[idx];
      const canSplit = this.splittable[idx] !== 0;

      if (!canSplit) {
        if (curWeight === 0.0) {
          curMean = nextMean;
          curWeight = rem;
        } else {
          const qRight = (weightSoFar + curWeight + rem) / this._totalWeight;
          const kRight = this._scale.k(qRight, this._compression, this._totalWeight);
          if (kRight - kLeft <= 1.0) {
            const combined = curWeight + rem;
            curMean = curMean * (curWeight / combined) + nextMean * (rem / combined);
            curWeight = combined;
          } else {
            if (outCount === this.outMeans.length) this.growOutCapacity();
            this.outMeans[outCount] = curMean;
            this.outWeights[outCount] = curWeight;
            outCount++;
            weightSoFar += curWeight;
            kLeft = this._scale.k(weightSoFar / this._totalWeight, this._compression, this._totalWeight);
            curMean = nextMean;
            curWeight = rem;
          }
        }
      } else {
        while (rem > 0.0) {
          const qNext = this._scale.q(kLeft + 1.0, this._compression, this._totalWeight);
          const maxTotalInCur = Math.max(1.0, Math.floor(qNext * this._totalWeight - weightSoFar));
          const room = maxTotalInCur - curWeight;
          if (room <= 0.0 && curWeight > 0.0) {
            if (outCount === this.outMeans.length) this.growOutCapacity();
            this.outMeans[outCount] = curMean;
            this.outWeights[outCount] = curWeight;
            outCount++;
            weightSoFar += curWeight;
            kLeft = this._scale.k(weightSoFar / this._totalWeight, this._compression, this._totalWeight);
            curMean = 0.0;
            curWeight = 0.0;
          } else {
            const chunk =
              curWeight === 0.0
                ? Math.min(rem, Math.max(1.0, maxTotalInCur))
                : Math.min(rem, room);
            if (curWeight === 0.0) {
              curMean = nextMean;
              curWeight = chunk;
            } else {
              const combined = curWeight + chunk;
              curMean = curMean * (curWeight / combined) + nextMean * (chunk / combined);
              curWeight = combined;
            }
            rem -= chunk;
          }
        }
      }
    }
    if (curWeight > 0.0) {
      if (outCount === this.outMeans.length) this.growOutCapacity();
      this.outMeans[outCount] = curMean;
      this.outWeights[outCount] = curWeight;
      outCount++;
    }

    this.ensureCentroidCapacity(outCount);
    this.means.set(this.outMeans.subarray(0, outCount), 0);
    this.weights.set(this.outWeights.subarray(0, outCount), 0);
    this._centroidCount = outCount;
  }

  private ensureScratchCapacity(needed: number): void {
    if (this.allMeans.length < needed) {
      const cap = Math.max(needed, this.allMeans.length << 1);
      this.allMeans = new Float64Array(cap);
      this.allWeights = new Float64Array(cap);
      this.splittable = new Uint8Array(cap);
      this.order = new Int32Array(cap);
    }
  }

  private ensureOutCapacity(needed: number): void {
    if (this.outMeans.length < needed) {
      const cap = Math.max(needed, this.outMeans.length << 1);
      this.outMeans = new Float64Array(cap);
      this.outWeights = new Float64Array(cap);
    }
  }

  private growOutCapacity(): void {
    const cap = this.outMeans.length << 1;
    const nm = new Float64Array(cap);
    const nw = new Float64Array(cap);
    nm.set(this.outMeans);
    nw.set(this.outWeights);
    this.outMeans = nm;
    this.outWeights = nw;
  }

  private ensureCentroidCapacity(needed: number): void {
    if (this.means.length < needed) {
      this.means = new Float64Array(needed);
      this.weights = new Float64Array(needed);
    }
  }
}

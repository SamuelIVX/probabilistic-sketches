/** Exact quantile and CDF oracle backed by a lazily-sorted Float64Array. */
export class QuantileOracle {
  private values = new Float64Array(16);
  private _size = 0;
  private sorted = true;

  add(value: number): void {
    if (!Number.isFinite(value)) {
      throw new Error(`value must be finite: ${value}`);
    }
    if (this._size === this.values.length) {
      const grown = new Float64Array(this.values.length << 1);
      grown.set(this.values);
      this.values = grown;
    }
    this.values[this._size++] = value;
    this.sorted = false;
  }

  quantile(q: number): number {
    if (Number.isNaN(q) || q < 0.0 || q > 1.0) {
      throw new Error(`q must be in [0, 1]: ${q}`);
    }
    if (this._size === 0) {
      throw new Error("QuantileOracle is empty");
    }
    this.ensureSorted();
    const rank = Math.max(1, Math.ceil(q * this._size));
    return this.values[rank - 1];
  }

  cdf(x: number): number {
    if (Number.isNaN(x)) {
      throw new Error("x must not be NaN");
    }
    if (this._size === 0) return 0.0;
    this.ensureSorted();
    return this.upperBound(x) / this._size;
  }

  cdfLower(x: number): number {
    if (Number.isNaN(x)) {
      throw new Error("x must not be NaN");
    }
    if (this._size === 0) return 0.0;
    this.ensureSorted();
    return this.lowerBound(x) / this._size;
  }

  sizeInBytes(): bigint {
    return BigInt(this.values.length) * BigInt(8);
  }

  private ensureSorted(): void {
    if (!this.sorted) {
      this.values.subarray(0, this._size).sort();
      this.sorted = true;
    }
  }

  private lowerBound(target: number): number {
    let lo = 0;
    let hi = this._size;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (this.values[mid] < target) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  }

  private upperBound(target: number): number {
    let lo = 0;
    let hi = this._size;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (this.values[mid] <= target) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  }
}

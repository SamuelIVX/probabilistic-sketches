import { Hasher, requireCompatibleHashers } from "@/lib/hasher";
import { CmsDimensions } from "@/lib/cms-dimensions";
import { HeavyHitters } from "@/lib/heavy-hitters";

const INT_MAX = 2147483647;
const LONG_MAX = BigInt("9223372036854775807");

export enum CmsBackend {
  LONG = "LONG",
  INT = "INT",
}

/**
 * Count-Min Sketch with selectable flat 1D LONG (bigint[]) and compact INT (number[]) counter
 * backends. Bit-exact port of Java {@code CountMinSketch}. Not thread-safe.
 */
export class CountMinSketch {
  public readonly w: number;
  public readonly d: number;
  public readonly mask: number;
  public readonly backend: CmsBackend;
  public readonly hasher: Hasher;
  public readonly top: HeavyHitters;
  private readonly longTable: bigint[] | null;
  private readonly intTable: number[] | null;
  private readonly hashOut: [bigint, bigint];

  constructor(
    dim: CmsDimensions,
    hasher: Hasher,
    topK: number,
    backend: CmsBackend = CmsBackend.LONG,
  ) {
    this.hasher = hasher;
    this.backend = backend;
    if (
      dim.width <= 0 ||
      (dim.width & (dim.width - 1)) !== 0 ||
      dim.depth <= 0
    ) {
      throw new Error(
        `width must be a positive power of two and depth > 0: ${dim}`,
      );
    }
    this.w = dim.width;
    this.d = dim.depth;
    this.mask = this.w - 1;
    this.top = new HeavyHitters(topK);
    const totalCells = this.d * this.w;
    if (backend === CmsBackend.LONG) {
      this.longTable = new Array(totalCells).fill(BigInt(0));
      this.intTable = null;
    } else {
      this.longTable = null;
      this.intTable = new Array(totalCells).fill(0);
    }
    this.hashOut = [BigInt(0), BigInt(0)];
  }

  static of(dim: CmsDimensions, hasher: Hasher, topK: number, backend: string): CountMinSketch {
    return new CountMinSketch(dim, hasher, topK, CountMinSketch.parseBackend(backend));
  }

  static parseBackend(backend: string): CmsBackend {
    switch (backend.toUpperCase()) {
      case "LONG":
        return CmsBackend.LONG;
      case "INT":
        return CmsBackend.INT;
      default:
        throw new Error(`unknown backend: ${backend}`);
    }
  }

  add(key: Uint8Array): void {
    if (key == null) {
      throw new Error("key must not be null");
    }
    this.hasher.hash128(key, 0, key.length, this.hashOut);
    const h1 = this.hashOut[0];
    const h2 = this.hashOut[1] | BigInt(1);

    if (this.backend === CmsBackend.INT) {
      // Fail closed before mutating if any target cell would overflow.
      for (let i = 0, base = 0; i < this.d; i++, base += this.w) {
        const col = Number((h1 + BigInt(i) * h2) & BigInt(this.mask));
        if (this.intTable![base + col] === INT_MAX) {
          throw new Error(`INT counter overflow at row ${i}`);
        }
      }
      let minAfter = LONG_MAX;
      for (let i = 0, base = 0; i < this.d; i++, base += this.w) {
        const idx = base + Number((h1 + BigInt(i) * h2) & BigInt(this.mask));
        const updated = this.intTable![idx] + 1;
        this.intTable![idx] = updated;
        if (BigInt(updated) < minAfter) {
          minAfter = BigInt(updated);
        }
      }
      this.top.offer(key, minAfter);
      return;
    }

    for (let i = 0, base = 0; i < this.d; i++, base += this.w) {
      const col = Number((h1 + BigInt(i) * h2) & BigInt(this.mask));
      if (this.longTable![base + col] === LONG_MAX) {
        throw new Error(`LONG counter overflow at row ${i}`);
      }
    }
    let minAfter = LONG_MAX;
    for (let i = 0, base = 0; i < this.d; i++, base += this.w) {
      const idx = base + Number((h1 + BigInt(i) * h2) & BigInt(this.mask));
      const updated = this.longTable![idx] + BigInt(1);
      this.longTable![idx] = updated;
      if (updated < minAfter) {
        minAfter = updated;
      }
    }
    this.top.offer(key, minAfter);
  }

  estimateCount(key: Uint8Array): bigint {
    if (key == null) {
      throw new Error("key must not be null");
    }
    this.hasher.hash128(key, 0, key.length, this.hashOut);
    const h1 = this.hashOut[0];
    const h2 = this.hashOut[1] | BigInt(1);
    let min = LONG_MAX;
    for (let i = 0; i < this.d; i++) {
      const col = Number((h1 + BigInt(i) * h2) & BigInt(this.mask));
      const val = this.getCell(i, col);
      if (val < min) {
        min = val;
      }
    }
    return min;
  }

  heavyHitters(): Array<[Uint8Array, bigint]> {
    return this.top.top();
  }

  sizeInBytes(): bigint {
    const bytesPerCell = this.backend === CmsBackend.LONG ? BigInt(8) : BigInt(4);
    return (
      BigInt(this.d) * BigInt(this.w) * bytesPerCell +
      BigInt(this.hashOut.length * 8) +
      this.top.sizeInBytes()
    );
  }

  width(): number {
    return this.w;
  }

  depth(): number {
    return this.d;
  }

  backendName(): CmsBackend {
    return this.backend;
  }

  cellAt(row: number, col: number): bigint {
    if (row < 0 || row >= this.d) {
      throw new RangeError(`row out of bounds: ${row}`);
    }
    if (col < 0 || col >= this.w) {
      throw new RangeError(`col out of bounds: ${col}`);
    }
    return this.getCell(row, col);
  }

  protected incrementCell(row: number, col: number, delta: bigint): void {
    const idx = row * this.w + col;
    if (this.backend === CmsBackend.INT) {
      const next = BigInt(this.intTable![idx]) + delta;
      if (next > BigInt(INT_MAX) || next < BigInt(-2147483648)) {
        throw new Error(`INT counter overflow at (${row}, ${col})`);
      }
      this.intTable![idx] = Number(next);
    } else {
      const next = this.longTable![idx] + delta;
      if (next > LONG_MAX || next < -LONG_MAX - BigInt(1)) {
        throw new Error(`LONG counter overflow at (${row}, ${col})`);
      }
      this.longTable![idx] = next;
    }
  }

  merge(other: CountMinSketch): void {
    if (!other) throw new Error("other must not be null");
    if (other.w !== this.w || other.d !== this.d) {
      throw new Error(
        `dimension mismatch: this=(${this.w}x${this.d}), other=(${other.w}x${other.d})`,
      );
    }
    requireCompatibleHashers(this.hasher, other.hasher);
    // Validate overflow before mutating any cell.
    for (let r = 0; r < this.d; r++) {
      for (let c = 0; c < this.w; c++) {
        const sum = this.getCell(r, c) + other.getCell(r, c);
        const max = this.backend === CmsBackend.INT ? BigInt(INT_MAX) : LONG_MAX;
        if (sum > max) {
          throw new Error(`CMS overflow on merge at (${r}, ${c})`);
        }
      }
    }
    for (let r = 0; r < this.d; r++) {
      for (let c = 0; c < this.w; c++) {
        this.incrementCell(r, c, other.getCell(r, c));
      }
    }
  }

  static fromCells(
    dim: CmsDimensions,
    backend: CmsBackend,
    hasher: Hasher,
    topK: number,
    cells: readonly bigint[],
  ): CountMinSketch {
    const cms = new CountMinSketch(dim, hasher, topK, backend);
    const total = dim.width * dim.depth;
    if (cells.length !== total) {
      throw new Error(`cell length mismatch: expected ${total}, got ${cells.length}`);
    }
    for (let r = 0; r < dim.depth; r++) {
      for (let c = 0; c < dim.width; c++) {
        const val = cells[r * dim.width + c];
        if (val < BigInt(0)) {
          throw new Error(`negative cell value at (${r}, ${c}): ${val}`);
        }
        cms.incrementCell(r, c, val);
      }
    }
    return cms;
  }

  private getCell(row: number, col: number): bigint {
    const idx = row * this.w + col;
    return this.backend === CmsBackend.LONG
      ? this.longTable![idx]
      : BigInt(this.intTable![idx]);
  }
}

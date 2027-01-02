import { Alpha } from "@/lib/alpha";
import { BiasCorrection } from "@/lib/bias-correction";
import { LinearCounting } from "@/lib/linear-counting";
import { Hasher, requireCompatibleHashers } from "@/lib/hasher";
import { HllBackend, HyperLogLog } from "@/lib/hyperloglog";

const INITIAL_SPARSE_CAPACITY = 16;
const RHO_BITS = 7;
const RHO_MASK = (1 << RHO_BITS) - 1;

function nextPow2(v: number): number {
  if (v <= 1) {
    return 1;
  }
  return 1 << (32 - Math.clz32(v - 1));
}

function mixIdx(idx: number): number {
  let h = idx | 0;
  h ^= h >>> 16;
  h = Math.imul(h, 0x7feb352d);
  h ^= h >>> 15;
  return h;
}

/**
 * Heule et al. (2013) HyperLogLog++ cardinality estimator with empirical bias subtraction,
 * linear-counting switchover thresholds, and optional {@code SPARSE}-to-{@code PACKED} storage.
 * Bit-exact port of Java {@code HllPlusPlus}.
 */
export class HllPlusPlus extends HyperLogLog {
  private sparse: boolean;
  private sparseTable: Int32Array | null = null;
  private sparseCount = 0;

  constructor(p: number, hasher: Hasher);
  constructor(p: number, backend: HllBackend, hasher: Hasher, sparse: boolean);
  constructor(
    p: number,
    backendOrHasher: HllBackend | Hasher,
    maybeHasher?: Hasher,
    sparse = false,
  ) {
    const isBackend = typeof backendOrHasher === "string";
    super(
      p,
      isBackend ? backendOrHasher : HllBackend.BYTE,
      isBackend ? maybeHasher! : backendOrHasher,
      isBackend ? !sparse : true,
    );
    this.sparse = isBackend ? sparse : false;
    if (this.sparse) {
      const maxSlots = Math.max(2, Math.floor(Number(this.denseRegisterBytes()) / 4));
      const initCap = Math.min(INITIAL_SPARSE_CAPACITY, nextPow2(maxSlots));
      if (BigInt(initCap) * BigInt(4) >= this.denseRegisterBytes()) {
        this.sparse = false;
        this.allocateDenseRegisters();
      } else {
        this.sparseTable = new Int32Array(initCap);
      }
    }
  }

  static override of(p: number, backend: string, hasher: Hasher): HllPlusPlus {
    if (!backend) {
      throw new Error("backend must not be null");
    }
    if (backend.toUpperCase() === "SPARSE") {
      return new HllPlusPlus(p, HllBackend.PACKED, hasher, true);
    }
    return new HllPlusPlus(p, HyperLogLog.parseBackend(backend), hasher, false);
  }

  isSparse(): boolean {
    return this.sparse;
  }

  override add(key: Uint8Array): void {
    if (!this.sparse) {
      super.add(key);
      return;
    }
    const [idx, rho] = this.computeIdxAndRho(key);
    this.putSparse(idx, rho);
  }

  override getRegister(idx: number): number {
    if (!this.sparse) {
      return super.getRegister(idx);
    }
    if (!Number.isInteger(idx) || idx < 0 || idx >= this.m) {
      throw new RangeError(`register index out of bounds [0, ${this.m}): ${idx}`);
    }
    const table = this.sparseTable!;
    const mask = table.length - 1;
    let slot = mixIdx(idx) & mask;
    while (true) {
      const entry = table[slot];
      if (entry === 0) {
        return 0;
      }
      if (entry >>> RHO_BITS === idx) {
        return entry & RHO_MASK;
      }
      slot = (slot + 1) & mask;
    }
  }

  override sizeInBytes(): bigint {
    if (!this.sparse) {
      return super.sizeInBytes();
    }
    return BigInt(this.sparseTable!.length) * BigInt(4);
  }

  override merge(other: HyperLogLog): void {
    if (!other) {
      throw new Error("other must not be null");
    }
    if (other.precision() !== this.p) {
      throw new Error(`precision mismatch: this p=${this.p}, other p=${other.precision()}`);
    }
    requireCompatibleHashers(this._hasher, other.hasher());
    if (other === this) {
      return;
    }
    if (other instanceof HllPlusPlus && other.sparse && other.sparseTable !== null) {
      const otherTable = other.sparseTable;
      for (let i = 0; i < otherTable.length; i++) {
        const entry = otherTable[i];
        if (entry !== 0) {
          const idx = entry >>> RHO_BITS;
          const rho = entry & RHO_MASK;
          if (this.sparse) {
            this.putSparse(idx, rho);
          } else if (rho > this.getDenseRegister(idx)) {
            this.setDenseRegister(idx, rho);
          }
        }
      }
      return;
    }
    if (this.sparse) {
      this.promoteToDense();
    }
    super.merge(other);
  }

  override estimateCardinality(): number {
    let sum: number;
    let zeros: number;
    if (!this.sparse) {
      sum = 0.0;
      zeros = 0;
      for (let j = 0; j < this.m; j++) {
        const r = this.getDenseRegister(j);
        sum += 1.0 / Number(BigInt(1) << BigInt(r));
        if (r === 0) {
          zeros++;
        }
      }
    } else {
      zeros = this.m - this.sparseCount;
      sum = zeros;
      const table = this.sparseTable!;
      for (let i = 0; i < table.length; i++) {
        const entry = table[i];
        if (entry !== 0) {
          const r = entry & RHO_MASK;
          sum += 1.0 / Number(BigInt(1) << BigInt(r));
        }
      }
    }
    const raw = (Alpha.forM(this.m) * this.m * this.m) / sum;
    const corrected = raw <= 5.0 * this.m ? Math.max(0.0, raw - BiasCorrection.bias(this.p, raw)) : raw;
    const h = zeros !== 0 ? LinearCounting.estimate(this.m, zeros) : corrected;
    return h <= BiasCorrection.threshold(this.p) ? h : corrected;
  }

  private putSparse(idx: number, rho: number): void {
    const table = this.sparseTable!;
    const mask = table.length - 1;
    let slot = mixIdx(idx) & mask;
    while (true) {
      const entry = table[slot];
      if (entry === 0) {
        table[slot] = ((idx << RHO_BITS) | rho) | 0;
        this.sparseCount++;
        if (this.sparseCount * 4 >= table.length * 3) {
          this.growOrPromote();
        }
        return;
      }
      if (entry >>> RHO_BITS === idx) {
        if (rho > (entry & RHO_MASK)) {
          table[slot] = ((idx << RHO_BITS) | rho) | 0;
        }
        return;
      }
      slot = (slot + 1) & mask;
    }
  }

  private growOrPromote(): void {
    const nextBytes = BigInt(this.sparseTable!.length) * BigInt(2) * BigInt(4);
    if (nextBytes >= this.denseRegisterBytes()) {
      this.promoteToDense();
      return;
    }
    const old = this.sparseTable!;
    const grown = new Int32Array(old.length << 1);
    const mask = grown.length - 1;
    for (let i = 0; i < old.length; i++) {
      const entry = old[i];
      if (entry !== 0) {
        const idx = entry >>> RHO_BITS;
        let slot = mixIdx(idx) & mask;
        while (grown[slot] !== 0) {
          slot = (slot + 1) & mask;
        }
        grown[slot] = entry;
      }
    }
    this.sparseTable = grown;
  }

  private promoteToDense(): void {
    this.allocateDenseRegisters();
    const table = this.sparseTable!;
    for (let i = 0; i < table.length; i++) {
      const entry = table[i];
      if (entry !== 0) {
        const idx = entry >>> RHO_BITS;
        const rho = entry & RHO_MASK;
        if (rho > this.getDenseRegister(idx)) {
          this.setDenseRegister(idx, rho);
        }
      }
    }
    this.sparseTable = null;
    this.sparse = false;
  }
}

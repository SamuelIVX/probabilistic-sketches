import { Alpha } from "@/lib/alpha";
import { LinearCounting } from "@/lib/linear-counting";
import { Hasher, requireCompatibleHashers } from "@/lib/hasher";
import { asLong, clz64, ushr } from "@/lib/long-ops";

const MASK64 = BigInt("0xffffffffffffffff");
const MASK6 = BigInt("0x3f");

export enum HllBackend {
  BYTE = "BYTE",
  PACKED = "PACKED",
}

/**
 * Flajolet et al. (2007) HyperLogLog cardinality estimator with selectable {@code BYTE} and
 * 6-bit {@code PACKED} register backends. Bit-exact port of Java {@code HyperLogLog}.
 */
export class HyperLogLog {
  static readonly MIN_P = 4;
  static readonly MAX_P = 18;

  protected readonly p: number;
  protected readonly m: number;
  protected readonly _hasher: Hasher;
  private readonly _backend: HllBackend;
  private byteRegisters: Uint8Array | null = null;
  private packedRegisters: BigInt64Array | null = null;

  constructor(p: number, hasher: Hasher);
  constructor(p: number, backend: HllBackend, hasher: Hasher, allocateDense?: boolean);
  constructor(
    p: number,
    backendOrHasher: HllBackend | Hasher,
    maybeHasher?: Hasher,
    allocateDense = true,
  ) {
    if (!Number.isInteger(p) || p < HyperLogLog.MIN_P || p > HyperLogLog.MAX_P) {
      throw new Error(`p must be in [4, 18]: ${p}`);
    }
    if (typeof backendOrHasher === "string") {
      if (!maybeHasher) {
        throw new Error("hasher must not be null");
      }
      this._backend = backendOrHasher;
      this._hasher = maybeHasher;
    } else {
      if (!backendOrHasher) {
        throw new Error("hasher must not be null");
      }
      this._backend = HllBackend.BYTE;
      this._hasher = backendOrHasher;
    }
    this.p = p;
    this.m = 1 << p;
    if (allocateDense) {
      this.allocateDenseRegisters();
    }
  }

  static of(p: number, backend: string, hasher: Hasher): HyperLogLog {
    return new HyperLogLog(p, HyperLogLog.parseBackend(backend), hasher);
  }

  protected static parseBackend(backend: string): HllBackend {
    if (!backend) {
      throw new Error("backend must not be null");
    }
    switch (backend.toUpperCase()) {
      case "BYTE":
        return HllBackend.BYTE;
      case "PACKED":
        return HllBackend.PACKED;
      default:
        throw new Error(`unknown backend: ${backend}`);
    }
  }

  protected allocateDenseRegisters(): void {
    if (this._backend === HllBackend.BYTE) {
      if (this.byteRegisters === null) {
        this.byteRegisters = new Uint8Array(this.m);
      }
    } else if (this.packedRegisters === null) {
      const numLongs = Math.floor((this.m * 6 + 63) / 64);
      this.packedRegisters = new BigInt64Array(numLongs);
    }
  }

  protected denseRegisterBytes(): bigint {
    if (this._backend === HllBackend.BYTE) {
      return BigInt(this.m);
    }
    return BigInt(Math.floor((this.m * 6 + 63) / 64)) * BigInt(8);
  }

  protected computeIdxAndRho(key: Uint8Array): [number, number] {
    if (!key) {
      throw new Error("key must not be null");
    }
    const h = this._hasher.hash64(key, 0, key.length);
    const idx = Number(ushr(h, 64 - this.p));
    const w = asLong((h << BigInt(this.p)) | (BigInt(1) << BigInt(this.p - 1)));
    const rho = clz64(w) + 1;
    return [idx, rho];
  }

  add(key: Uint8Array): void {
    const [idx, rho] = this.computeIdxAndRho(key);
    if (rho > this.getRegister(idx)) {
      this.setRegister(idx, rho);
    }
  }

  estimateCardinality(): number {
    let sum = 0.0;
    let zeros = 0;
    for (let j = 0; j < this.m; j++) {
      const r = this.getRegister(j);
      // 1L << r in Java: for r in [0, 61], safe in JS via Number(1n << BigInt(r))
      sum += 1.0 / Number(BigInt(1) << BigInt(r));
      if (r === 0) {
        zeros++;
      }
    }
    const e = (Alpha.forM(this.m) * this.m * this.m) / sum;
    if (e <= 2.5 * this.m && zeros !== 0) {
      return LinearCounting.estimate(this.m, zeros);
    }
    return e;
  }

  sizeInBytes(): bigint {
    if (this._backend === HllBackend.BYTE) {
      return BigInt(this.byteRegisters!.length);
    }
    return BigInt(this.packedRegisters!.length) * BigInt(8);
  }

  merge(other: HyperLogLog): void {
    if (!other) {
      throw new Error("other must not be null");
    }
    if (other.p !== this.p) {
      throw new Error(`precision mismatch: this p=${this.p}, other p=${other.p}`);
    }
    requireCompatibleHashers(this._hasher, other._hasher);
    if (
      this._backend === HllBackend.BYTE &&
      other._backend === HllBackend.BYTE &&
      this.byteRegisters !== null &&
      other.byteRegisters !== null
    ) {
      for (let j = 0; j < this.m; j++) {
        const b = other.byteRegisters[j];
        if (b > this.byteRegisters[j]) {
          this.byteRegisters[j] = b;
        }
      }
      return;
    }
    for (let j = 0; j < this.m; j++) {
      const a = this.getRegister(j);
      const b = other.getRegister(j);
      if (b > a) {
        this.setRegister(j, b);
      }
    }
  }

  getRegister(idx: number): number {
    if (!Number.isInteger(idx) || idx < 0 || idx >= this.m) {
      throw new RangeError(`register index out of bounds [0, ${this.m}): ${idx}`);
    }
    return this.getDenseRegister(idx);
  }

  protected getDenseRegister(idx: number): number {
    if (this._backend === HllBackend.BYTE) {
      return this.byteRegisters![idx] & 0xff;
    }
    const bitOffset = idx * 6;
    const wordIdx = bitOffset >>> 6;
    const bitInWord = bitOffset & 63;
    const w = this.packedRegisters![wordIdx];
    if (bitInWord <= 58) {
      return Number((ushr(w, bitInWord) & MASK6) & MASK64);
    }
    const loBits = 64 - bitInWord;
    const lo = ushr(w, bitInWord);
    const hi = asLong(this.packedRegisters![wordIdx + 1] << BigInt(loBits));
    return Number((lo | hi) & MASK6);
  }

  protected setRegister(idx: number, rho: number): void {
    this.setDenseRegister(idx, rho);
  }

  protected setDenseRegister(idx: number, rho: number): void {
    if (this._backend === HllBackend.BYTE) {
      this.byteRegisters![idx] = rho & 0xff;
      return;
    }
    const bitOffset = idx * 6;
    const wordIdx = bitOffset >>> 6;
    const bitInWord = bitOffset & 63;
    const val = BigInt(rho) & MASK6;
    if (bitInWord <= 58) {
      const mask = asLong(MASK6 << BigInt(bitInWord));
      this.packedRegisters![wordIdx] = asLong(
        (this.packedRegisters![wordIdx] & ~mask) | (val << BigInt(bitInWord)),
      );
      return;
    }
    const loBits = 64 - bitInWord;
    const hiBits = 6 - loBits;
    const loMask = asLong(MASK6 << BigInt(bitInWord));
    this.packedRegisters![wordIdx] = asLong(
      (this.packedRegisters![wordIdx] & ~loMask) | (val << BigInt(bitInWord)),
    );
    const hiMask = asLong((BigInt(1) << BigInt(hiBits)) - BigInt(1));
    this.packedRegisters![wordIdx + 1] = asLong(
      (this.packedRegisters![wordIdx + 1] & ~hiMask) | ushr(val, loBits),
    );
  }

  registerCount(): number {
    return this.m;
  }

  precision(): number {
    return this.p;
  }

  backend(): HllBackend {
    return this._backend;
  }

  hasher(): Hasher {
    return this._hasher;
  }

  static fromRegisters(
    p: number,
    backend: HllBackend,
    hasher: Hasher,
    registers: readonly number[],
  ): HyperLogLog {
    if (!registers) {
      throw new Error("registers must not be null");
    }
    const hll = new HyperLogLog(p, backend, hasher);
    if (registers.length !== hll.m) {
      throw new Error(`register length mismatch: expected ${hll.m}, got ${registers.length}`);
    }
    const maxRank = 65 - p;
    for (let j = 0; j < hll.m; j++) {
      const r = registers[j];
      if (!Number.isInteger(r) || r < 0 || r > maxRank) {
        throw new Error(`register value out of [0, ${maxRank}] at ${j}: ${r}`);
      }
      if (r !== 0) {
        hll.setDenseRegister(j, r);
      }
    }
    return hll;
  }
}

import { Hasher, requireCompatibleHashers } from "@/lib/hasher";
import { asLong } from "@/lib/long-ops";

const LN2 = Math.log(2.0);
const LN2_SQ = LN2 * LN2;
const MASK64 = BigInt("0xffffffffffffffff");
const MAX_COUNT = 255;

/**
 * Counting Bloom filter backed by unsigned 8-bit counters and Kirsch-Mitzenmacher double hashing.
 * Supports safe deletions and fail-closed overflow rollback. Bit-exact port of Java {@code CountingBloomFilter}.
 */
export class CountingBloomFilter {
  private readonly counters: Uint8Array;
  private readonly _slotCount: number;
  private readonly _hashCount: number;
  private readonly _hasher: Hasher;
  private readonly hashOut: [bigint, bigint] = [BigInt(0), BigInt(0)];

  constructor(expectedInsertions: number, targetFpRate: number, hasher: Hasher) {
    if (!Number.isFinite(expectedInsertions) || expectedInsertions <= 0) {
      throw new Error(`expectedInsertions must be positive: ${expectedInsertions}`);
    }
    if (!(targetFpRate > 0.0 && targetFpRate < 1.0)) {
      throw new Error(`targetFpRate must be in (0, 1): ${targetFpRate}`);
    }
    if (!hasher) {
      throw new Error("hasher must not be null");
    }
    this._hasher = hasher;
    const rawSlots = (-expectedInsertions * Math.log(targetFpRate)) / LN2_SQ;
    this._slotCount = Math.max(64, Math.ceil(rawSlots));
    this.counters = new Uint8Array(this._slotCount);
    this._hashCount = Math.max(1, Math.round((this._slotCount / expectedInsertions) * LN2));
  }

  add(key: Uint8Array): void {
    if (!key) throw new Error("key must not be null");
    this._hasher.hash128(key, 0, key.length, this.hashOut);
    const h1 = this.hashOut[0];
    const h2 = asLong(this.hashOut[1] | BigInt(1));
    const m = BigInt(this._slotCount);
    for (let i = 0; i < this._hashCount; i++) {
      const pos = Number((asLong(h1 + BigInt(i) * h2) & MASK64) % m);
      const cur = this.counters[pos];
      if (cur === MAX_COUNT) {
        for (let j = 0; j < i; j++) {
          const prev = Number((asLong(h1 + BigInt(j) * h2) & MASK64) % m);
          this.counters[prev] = this.counters[prev] - 1;
        }
        throw new Error(`CountingBloomFilter counter overflow at slot ${pos}`);
      }
      this.counters[pos] = cur + 1;
    }
  }

  mightContain(key: Uint8Array): boolean {
    if (!key) throw new Error("key must not be null");
    this._hasher.hash128(key, 0, key.length, this.hashOut);
    const h1 = this.hashOut[0];
    const h2 = asLong(this.hashOut[1] | BigInt(1));
    const m = BigInt(this._slotCount);
    for (let i = 0; i < this._hashCount; i++) {
      const pos = Number((asLong(h1 + BigInt(i) * h2) & MASK64) % m);
      if (this.counters[pos] === 0) {
        return false;
      }
    }
    return true;
  }

  delete(key: Uint8Array): boolean {
    if (!key) throw new Error("key must not be null");
    this._hasher.hash128(key, 0, key.length, this.hashOut);
    const h1 = this.hashOut[0];
    const h2 = asLong(this.hashOut[1] | BigInt(1));
    const m = BigInt(this._slotCount);
    for (let i = 0; i < this._hashCount; i++) {
      const pos = Number((asLong(h1 + BigInt(i) * h2) & MASK64) % m);
      const cur = this.counters[pos];
      if (cur === 0) {
        for (let j = 0; j < i; j++) {
          const prev = Number((asLong(h1 + BigInt(j) * h2) & MASK64) % m);
          this.counters[prev] = this.counters[prev] + 1;
        }
        return false;
      }
      this.counters[pos] = cur - 1;
    }
    return true;
  }

  merge(other: CountingBloomFilter): void {
    if (!other) throw new Error("other must not be null");
    if (other._slotCount !== this._slotCount || other._hashCount !== this._hashCount) {
      throw new Error(
        `dimension mismatch: this=(${this._slotCount} slots, k=${this._hashCount}), other=(${other._slotCount} slots, k=${other._hashCount})`,
      );
    }
    requireCompatibleHashers(this._hasher, other._hasher);
    for (let i = 0; i < this._slotCount; i++) {
      if (this.counters[i] + other.counters[i] > MAX_COUNT) {
        throw new Error(`CountingBloomFilter overflow on merge at slot ${i}`);
      }
    }
    for (let i = 0; i < this._slotCount; i++) {
      this.counters[i] += other.counters[i];
    }
  }

  slotCount(): number {
    return this._slotCount;
  }

  hashCount(): number {
    return this._hashCount;
  }

  counterAt(idx: number): number {
    return this.counters[idx];
  }

  sizeInBytes(): bigint {
    return BigInt(this.counters.length) + BigInt(this.hashOut.length * 8);
  }
}

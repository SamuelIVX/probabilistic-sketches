import { Hasher, requireCompatibleHashers } from "@/lib/hasher";
import { asLong, ushr } from "@/lib/long-ops";

const LN2 = Math.log(2.0);
const LN2_SQ = LN2 * LN2;
const MASK64 = BigInt("0xffffffffffffffff");
const MAX_HASH_COUNT = 1_000;

/**
 * Standard Bloom filter backed by a BigInt64Array bitset with Kirsch-Mitzenmacher double hashing.
 * Bit-exact port of Java {@code BloomFilter}.
 */
export class BloomFilter {
  private readonly words: BigInt64Array;
  private readonly _bitCount: bigint;
  private readonly _hashCount: number;
  private readonly _hasher: Hasher;
  private readonly hashOut: [bigint, bigint] = [BigInt(0), BigInt(0)];

  constructor(expectedInsertions: number, targetFpRate: number, hasher: Hasher);
  constructor(words: BigInt64Array, bitCount: bigint, hashCount: number, hasher: Hasher);
  constructor(
    wordsOrExpected: BigInt64Array | number,
    bitCountOrFp: bigint | number,
    hashCountOrHasher: number | Hasher,
    maybeHasher?: Hasher,
  ) {
    if (wordsOrExpected instanceof BigInt64Array) {
      this.words = wordsOrExpected;
      this._bitCount = bitCountOrFp as bigint;
      this._hashCount = hashCountOrHasher as number;
      this._hasher = maybeHasher!;
      return;
    }
    const expectedInsertions = wordsOrExpected;
    const targetFpRate = bitCountOrFp as number;
    const hasher = hashCountOrHasher as Hasher;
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
    const rawBits = (-expectedInsertions * Math.log(targetFpRate)) / LN2_SQ;
    const bits = Math.max(64, Math.ceil(rawBits));
    const numWords = Math.floor((bits - 1) / 64) + 1;
    this.words = new BigInt64Array(numWords);
    this._bitCount = BigInt(numWords) * BigInt(64);
    this._hashCount = Math.max(1, Math.round((Number(this._bitCount) / expectedInsertions) * LN2));
  }

  add(key: Uint8Array): void {
    if (!key) throw new Error("key must not be null");
    this._hasher.hash128(key, 0, key.length, this.hashOut);
    const h1 = this.hashOut[0];
    const h2 = asLong(this.hashOut[1] | BigInt(1));
    for (let i = 0; i < this._hashCount; i++) {
      const bit = (asLong(h1 + BigInt(i) * h2) & MASK64) % this._bitCount;
      const wordIdx = Number(ushr(bit, 6));
      const mask = asLong(BigInt(1) << (bit & BigInt(63)));
      this.words[wordIdx] = asLong(this.words[wordIdx] | mask);
    }
  }

  mightContain(key: Uint8Array): boolean {
    if (!key) throw new Error("key must not be null");
    this._hasher.hash128(key, 0, key.length, this.hashOut);
    const h1 = this.hashOut[0];
    const h2 = asLong(this.hashOut[1] | BigInt(1));
    for (let i = 0; i < this._hashCount; i++) {
      const bit = (asLong(h1 + BigInt(i) * h2) & MASK64) % this._bitCount;
      const wordIdx = Number(ushr(bit, 6));
      const mask = asLong(BigInt(1) << (bit & BigInt(63)));
      if ((this.words[wordIdx] & mask) === BigInt(0)) {
        return false;
      }
    }
    return true;
  }

  delete(_key: Uint8Array): boolean {
    void _key;
    throw new Error("BloomFilter does not support delete");
  }

  merge(other: BloomFilter): void {
    if (!other) throw new Error("other must not be null");
    if (other._bitCount !== this._bitCount || other._hashCount !== this._hashCount) {
      throw new Error(
        `dimension mismatch: this=(${this._bitCount} bits, k=${this._hashCount}), other=(${other._bitCount} bits, k=${other._hashCount})`,
      );
    }
    requireCompatibleHashers(this._hasher, other._hasher);
    for (let i = 0; i < this.words.length; i++) {
      this.words[i] = asLong(this.words[i] | other.words[i]);
    }
  }

  bitCount(): bigint {
    return this._bitCount;
  }

  hashCount(): number {
    return this._hashCount;
  }

  hasher(): Hasher {
    return this._hasher;
  }

  copyWords(): BigInt64Array {
    return this.words.slice();
  }

  sizeInBytes(): bigint {
    return BigInt(this.words.length) * BigInt(8) + BigInt(this.hashOut.length * 8);
  }

  static maxHashCount(bitCount: bigint): number {
    const fromBits = Math.max(1, Math.round(Number(bitCount) * LN2));
    return Math.min(MAX_HASH_COUNT, fromBits);
  }

  static fromWords(
    bitCount: bigint,
    hashCount: number,
    hasher: Hasher,
    words: BigInt64Array,
  ): BloomFilter {
    if (!hasher) throw new Error("hasher must not be null");
    if (!words || words.length === 0) throw new Error("words must not be empty");
    const expectedBits = BigInt(words.length) * BigInt(64);
    if (bitCount !== expectedBits) {
      throw new Error(`bitCount mismatch: expected ${expectedBits}, got ${bitCount}`);
    }
    const maxH = BloomFilter.maxHashCount(bitCount);
    if (!Number.isInteger(hashCount) || hashCount < 1 || hashCount > maxH) {
      throw new Error(`hashCount must be in [1, ${maxH}]: ${hashCount}`);
    }
    return new BloomFilter(words.slice(), bitCount, hashCount, hasher);
  }
}

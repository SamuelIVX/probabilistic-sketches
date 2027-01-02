import { Hasher } from "@/lib/hasher";
import { asLong, ushr } from "@/lib/long-ops";

const MASK64 = BigInt("0xffffffffffffffff");
const JAVA_LCG_MULT = BigInt("0x5deece66d");
const JAVA_LCG_ADD = BigInt("0xb");
const JAVA_LCG_MASK = (BigInt(1) << BigInt(48)) - BigInt(1);

/** Exact port of java.util.Random LCG for deterministic Cuckoo eviction parity with Java. */
class JavaRandom {
  private seed: bigint;

  constructor(seed: bigint) {
    this.seed = (seed ^ JAVA_LCG_MULT) & JAVA_LCG_MASK;
  }

  private next(bits: number): number {
    this.seed = (this.seed * JAVA_LCG_MULT + JAVA_LCG_ADD) & JAVA_LCG_MASK;
    return Number(this.seed >> BigInt(48 - bits));
  }

  nextBoolean(): boolean {
    return this.next(1) !== 0;
  }

  nextInt(bound: number): number {
    if ((bound & -bound) === bound) {
      return Number((BigInt(bound) * BigInt(this.next(31))) >> BigInt(31));
    }
    let bits: number;
    let val: number;
    do {
      bits = this.next(31);
      val = bits % bound;
    } while (bits - val + (bound - 1) < 0);
    return val;
  }
}

export class CuckooParams {
  static readonly MAX_FINGERPRINT_BITS = 31;

  readonly fingerprintBits: number;
  readonly bucketSize: number;

  constructor(fingerprintBits: number, bucketSize: number) {
    if (
      !Number.isInteger(fingerprintBits) ||
      fingerprintBits < 1 ||
      fingerprintBits > CuckooParams.MAX_FINGERPRINT_BITS
    ) {
      throw new Error(`fingerprintBits must be in [1, 31]: ${fingerprintBits}`);
    }
    if (!Number.isInteger(bucketSize) || bucketSize <= 0) {
      throw new Error(`bucketSize must be positive: ${bucketSize}`);
    }
    this.fingerprintBits = fingerprintBits;
    this.bucketSize = bucketSize;
  }

  static forFalsePositiveRate(epsilon: number, b: number): CuckooParams {
    if (!(epsilon > 0.0 && epsilon < 1.0) || !Number.isInteger(b) || b <= 0) {
      throw new Error("epsilon must be in (0, 1) and b > 0");
    }
    const maxDen = Number((BigInt(1) << BigInt(CuckooParams.MAX_FINGERPRINT_BITS)) - BigInt(1));
    if ((2.0 * b) / maxDen > epsilon) {
      throw new Error("target epsilon requires > 31 fingerprint bits");
    }
    let f = Math.max(1, Math.ceil(Math.log((2.0 * b) / epsilon + 1.0) / Math.log(2.0) - 1e-12));
    while (
      f < CuckooParams.MAX_FINGERPRINT_BITS &&
      (2.0 * b) / Number((BigInt(1) << BigInt(f)) - BigInt(1)) > epsilon
    ) {
      f++;
    }
    return new CuckooParams(f, b);
  }

  predictedFpRate(loadFactor = 1.0): number {
    return (
      (2.0 * this.bucketSize * loadFactor) /
      Number((BigInt(1) << BigInt(this.fingerprintBits)) - BigInt(1))
    );
  }
}

export class FingerprintTable {
  private readonly numBuckets: number;
  private readonly bucketSize: number;
  private readonly fBits: number;
  private readonly fpMask: bigint;
  private readonly words: BigInt64Array;

  constructor(numBuckets: number, bucketSize: number, fBits: number) {
    if (numBuckets <= 0 || bucketSize <= 0) {
      throw new Error(`numBuckets and bucketSize must be positive: ${numBuckets}, ${bucketSize}`);
    }
    if (fBits < 1 || fBits > CuckooParams.MAX_FINGERPRINT_BITS) {
      throw new Error(`fBits must be in [1, 31]: ${fBits}`);
    }
    this.numBuckets = numBuckets;
    this.bucketSize = bucketSize;
    this.fBits = fBits;
    this.fpMask = (BigInt(1) << BigInt(fBits)) - BigInt(1);
    const totalBits = numBuckets * bucketSize * fBits;
    const numLongs = Math.floor((totalBits - 1) / 64) + 1;
    this.words = new BigInt64Array(numLongs);
  }

  getSlot(bucket: number, slot: number): number {
    const bitOffset = (bucket * this.bucketSize + slot) * this.fBits;
    const wordIdx = Math.floor(bitOffset / 64);
    const bitInWord = bitOffset & 63;
    const w = this.words[wordIdx];
    if (bitInWord + this.fBits <= 64) {
      return Number(ushr(w, bitInWord) & this.fpMask);
    }
    const loBits = 64 - bitInWord;
    const lo = ushr(w, bitInWord);
    const hi = asLong(this.words[wordIdx + 1] << BigInt(loBits));
    return Number((lo | hi) & this.fpMask);
  }

  setSlot(bucket: number, slot: number, fp: number): void {
    const val = BigInt(fp) & this.fpMask;
    const bitOffset = (bucket * this.bucketSize + slot) * this.fBits;
    const wordIdx = Math.floor(bitOffset / 64);
    const bitInWord = bitOffset & 63;
    if (bitInWord + this.fBits <= 64) {
      const mask = asLong(this.fpMask << BigInt(bitInWord));
      this.words[wordIdx] = asLong((this.words[wordIdx] & ~mask) | (val << BigInt(bitInWord)));
      return;
    }
    const loBits = 64 - bitInWord;
    const hiBits = this.fBits - loBits;
    const loMask = asLong(this.fpMask << BigInt(bitInWord));
    this.words[wordIdx] = asLong((this.words[wordIdx] & ~loMask) | (val << BigInt(bitInWord)));
    const hiMask = asLong((BigInt(1) << BigInt(hiBits)) - BigInt(1));
    this.words[wordIdx + 1] = asLong((this.words[wordIdx + 1] & ~hiMask) | ushr(val, loBits));
  }

  swapSlot(bucket: number, slot: number, fp: number): number {
    const old = this.getSlot(bucket, slot);
    this.setSlot(bucket, slot, fp);
    return old;
  }

  tryInsert(bucket: number, fp: number): boolean {
    for (let s = 0; s < this.bucketSize; s++) {
      if (this.getSlot(bucket, s) === 0) {
        this.setSlot(bucket, s, fp);
        return true;
      }
    }
    return false;
  }

  contains(bucket: number, fp: number): boolean {
    for (let s = 0; s < this.bucketSize; s++) {
      if (this.getSlot(bucket, s) === fp) return true;
    }
    return false;
  }

  removeOne(bucket: number, fp: number): boolean {
    for (let s = 0; s < this.bucketSize; s++) {
      if (this.getSlot(bucket, s) === fp) {
        this.setSlot(bucket, s, 0);
        return true;
      }
    }
    return false;
  }

  sizeInBytes(): bigint {
    return BigInt(this.words.length) * BigInt(8);
  }
}

export class CuckooInsertionFailure extends Error {
  readonly loadFactor: number;

  constructor(loadFactor: number) {
    super(`Cuckoo filter insertion failed at loadFactor=${loadFactor}`);
    this.name = "CuckooInsertionFailure";
    this.loadFactor = loadFactor;
  }
}

/**
 * Fan et al. (2014) Cuckoo filter with deterministic seeded eviction and rollback on failure.
 * Bit-exact port of Java {@code CuckooFilter}.
 */
export class CuckooFilter {
  static readonly MAX_KICKS = 500;

  private readonly nb: number;
  private readonly b: number;
  private readonly mask: number;
  private readonly fBits: number;
  private readonly fpMask: bigint;
  private readonly table: FingerprintTable;
  private readonly hasher: Hasher;
  private readonly rng: JavaRandom;
  private readonly hashOut: [bigint, bigint] = [BigInt(0), BigInt(0)];
  private readonly kickBuckets = new Int32Array(CuckooFilter.MAX_KICKS);
  private readonly kickSlots = new Int32Array(CuckooFilter.MAX_KICKS);
  private readonly kickOldFps = new Int32Array(CuckooFilter.MAX_KICKS);
  private inserted = 0;

  constructor(capacity: number, params: CuckooParams, hasher: Hasher, evictionSeed = BigInt(0)) {
    if (!Number.isFinite(capacity) || capacity <= 0) {
      throw new Error(`capacity must be positive: ${capacity}`);
    }
    if (!params) throw new Error("params must not be null");
    if (!hasher) throw new Error("hasher must not be null");
    this.hasher = hasher;
    this.b = params.bucketSize;
    this.fBits = params.fingerprintBits;
    this.fpMask =
      this.fBits === 31 ? BigInt("0x7fffffff") : (BigInt(1) << BigInt(this.fBits)) - BigInt(1);

    const rawBuckets = Math.floor((capacity - 1) / this.b) + 1;
    const ceilBuckets = Math.max(1, rawBuckets);
    this.nb = ceilBuckets <= 1 ? 1 : 1 << (32 - Math.clz32(ceilBuckets - 1));
    this.mask = this.nb - 1;
    this.table = new FingerprintTable(this.nb, this.b, this.fBits);
    this.rng = new JavaRandom(evictionSeed);
  }

  add(key: Uint8Array): void {
    if (!key) throw new Error("key must not be null");
    this.hasher.hash128(key, 0, key.length, this.hashOut);
    let fp = this.fingerprintFromHash(this.hashOut[1]);
    const i1 = Number(this.hashOut[0] & BigInt(this.mask));
    const i2 = this.alternateBucket(i1, fp);

    if (this.table.tryInsert(i1, fp) || this.table.tryInsert(i2, fp)) {
      this.inserted++;
      return;
    }

    let i = this.rng.nextBoolean() ? i1 : i2;
    for (let n = 0; n < CuckooFilter.MAX_KICKS; n++) {
      const slot = this.rng.nextInt(this.b);
      this.kickBuckets[n] = i;
      this.kickSlots[n] = slot;
      this.kickOldFps[n] = this.table.getSlot(i, slot);
      fp = this.table.swapSlot(i, slot, fp);
      i = this.alternateBucket(i, fp);
      if (this.table.tryInsert(i, fp)) {
        this.inserted++;
        return;
      }
    }

    for (let n = CuckooFilter.MAX_KICKS - 1; n >= 0; n--) {
      this.table.setSlot(this.kickBuckets[n], this.kickSlots[n], this.kickOldFps[n]);
    }
    throw new CuckooInsertionFailure(this.loadFactor());
  }

  mightContain(key: Uint8Array): boolean {
    if (!key) throw new Error("key must not be null");
    this.hasher.hash128(key, 0, key.length, this.hashOut);
    const fp = this.fingerprintFromHash(this.hashOut[1]);
    const i1 = Number(this.hashOut[0] & BigInt(this.mask));
    const i2 = this.alternateBucket(i1, fp);
    return this.table.contains(i1, fp) || this.table.contains(i2, fp);
  }

  delete(key: Uint8Array): boolean {
    if (!key) throw new Error("key must not be null");
    this.hasher.hash128(key, 0, key.length, this.hashOut);
    const fp = this.fingerprintFromHash(this.hashOut[1]);
    const i1 = Number(this.hashOut[0] & BigInt(this.mask));
    const i2 = this.alternateBucket(i1, fp);
    if (this.table.removeOne(i1, fp) || this.table.removeOne(i2, fp)) {
      this.inserted--;
      return true;
    }
    return false;
  }

  loadFactor(): number {
    return this.inserted / (this.nb * this.b);
  }

  bucketCount(): number {
    return this.nb;
  }

  slotAt(bucket: number, slot: number): number {
    return this.table.getSlot(bucket, slot);
  }

  sizeInBytes(): bigint {
    const workspaceBytes = BigInt(this.hashOut.length * 8 + CuckooFilter.MAX_KICKS * 3 * 4);
    return this.table.sizeInBytes() + workspaceBytes;
  }

  private alternateBucket(bucket: number, fp: number): number {
    return bucket ^ Number(this.hasher.hashLong(BigInt(fp)) & BigInt(this.mask));
  }

  private fingerprintFromHash(lane: bigint): number {
    return Number((lane & MASK64) % this.fpMask) + 1;
  }
}

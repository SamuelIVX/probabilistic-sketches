/**
 * Austin Appleby's MurmurHash3 x64 128-bit hash implementation.
 *
 * <p>Thread-safe and stateless. {@link #hash64} returns the low 64-bit lane.
 *
 * Bit-exact port of Java {@code Murmur3_128}. All arithmetic uses {@link BigInt} with explicit
 * 64-bit wrapping to preserve Java {@code long} semantics that JavaScript {@code number} (53-bit)
 * cannot represent.
 */
import { Hasher, HasherIdentity } from "@/lib/hasher";
import { asLong, rotl, ushr } from "@/lib/long-ops";

export class Murmur3_128 implements Hasher {
  private static readonly C1 = BigInt("0x87c37b91114253d5");
  private static readonly C2 = BigInt("0x4cf5ad432745937f");

  private readonly seed: bigint;

  /**
   * Creates a Murmur3-128 hasher with the given 64-bit seed.
   *
   * @param seed hash seed
   */
  constructor(seed: bigint) {
    this.seed = asLong(seed);
  }

  hash64(data: Uint8Array, off: number, len: number): bigint {
    if (data == null) {
      throw new Error("data must not be null");
    }
    if (off < 0 || len < 0 || off + len > data.length) {
      throw new RangeError("off or len out of bounds");
    }
    return this.hashCore(data, off, len)[0];
  }

  hash128(data: Uint8Array, off: number, len: number): [bigint, bigint];
  hash128(
    data: Uint8Array,
    off: number,
    len: number,
    out: [bigint, bigint],
  ): void;
  hash128(
    data: Uint8Array,
    off: number,
    len: number,
    out?: [bigint, bigint],
  ): [bigint, bigint] | void {
    if (data == null) {
      throw new Error("data must not be null");
    }
    if (off < 0 || len < 0 || off + len > data.length) {
      throw new RangeError("off or len out of bounds");
    }
    if (out != null && out.length < 2) {
      throw new Error("out must be non-null with length >= 2");
    }
    const result = this.hashCore(data, off, len);
    if (out != null) {
      out[0] = result[0];
      out[1] = result[1];
      return;
    }
    return result;
  }

  hashLong(key: bigint): bigint {
    let k1 = asLong(reverseBytes(key) * Murmur3_128.C1);
    k1 = rotl(k1, 31);
    k1 = asLong(k1 * Murmur3_128.C2);
    let h1 = asLong((this.seed ^ k1) ^ BigInt(8));
    let h2 = asLong(this.seed ^ BigInt(8));
    h1 = asLong(h1 + h2);
    h2 = asLong(h2 + h1);
    h1 = fmix64(h1);
    h2 = fmix64(h2);
    return asLong(h1 + h2);
  }

  private hashCore(data: Uint8Array, off: number, len: number): [bigint, bigint] {
    let h1 = this.seed;
    let h2 = this.seed;
    const nblocks = len >>> 4;

    for (let i = 0; i < nblocks; i++) {
      const idx = off + (i << 4);
      let k1 = getLittleEndianLong(data, idx);
      let k2 = getLittleEndianLong(data, idx + 8);

      k1 = asLong(k1 * Murmur3_128.C1);
      k1 = rotl(k1, 31);
      k1 = asLong(k1 * Murmur3_128.C2);
      h1 = asLong(h1 ^ k1);
      h1 = rotl(h1, 27);
      h1 = asLong(h1 + h2);
      h1 = asLong(asLong(h1 * BigInt(5)) + BigInt("0x52dce729"));

      k2 = asLong(k2 * Murmur3_128.C2);
      k2 = rotl(k2, 33);
      k2 = asLong(k2 * Murmur3_128.C1);
      h2 = asLong(h2 ^ k2);
      h2 = rotl(h2, 31);
      h2 = asLong(h2 + h1);
      h2 = asLong(asLong(h2 * BigInt(5)) + BigInt("0x38495ab5"));
    }

    const tail = off + (nblocks << 4);
    const rem = len & 15;
    let k1 = BigInt(0);
    let k2 = BigInt(0);
    if (rem > 8) {
      for (let i = rem - 1; i >= 8; i--) {
        k2 ^= (BigInt(data[tail + i]) & BigInt("0xff")) << BigInt((i - 8) << 3);
      }
      k2 = asLong(k2 * Murmur3_128.C2);
      k2 = rotl(k2, 33);
      k2 = asLong(k2 * Murmur3_128.C1);
      h2 = asLong(h2 ^ k2);
    }
    if (rem > 0) {
      const k1End = Math.min(rem, 8);
      for (let i = k1End - 1; i >= 0; i--) {
        k1 ^= (BigInt(data[tail + i]) & BigInt("0xff")) << BigInt(i << 3);
      }
      k1 = asLong(k1 * Murmur3_128.C1);
      k1 = rotl(k1, 31);
      k1 = asLong(k1 * Murmur3_128.C2);
      h1 = asLong(h1 ^ k1);
    }

    h1 = asLong(h1 ^ BigInt(len));
    h2 = asLong(h2 ^ BigInt(len));

    h1 = asLong(h1 + h2);
    h2 = asLong(h2 + h1);

    h1 = fmix64(h1);
    h2 = fmix64(h2);

    h1 = asLong(h1 + h2);
    h2 = asLong(h2 + h1);

    return [h1, h2];
  }

  identity(): HasherIdentity {
    return {
      algorithm: "murmur3_128",
      version: 1,
      seed: Number(this.seed),
      keyEncoding: "le-blocks-be-long",
    };
  }

  isCompatibleWith(other: Hasher): boolean {
    if (other == null) {
      return false;
    }
    if (this === other) {
      return true;
    }
    const a = this.identity();
    const b = other.identity();
    return (
      a != null &&
      b != null &&
      a.algorithm === b.algorithm &&
      a.version === b.version &&
      a.seed === b.seed &&
      a.keyEncoding === b.keyEncoding
    );
  }

  reseed(newSeed: bigint): Hasher {
    return new Murmur3_128(newSeed);
  }
}

function fmix64(k: bigint): bigint {
  k = asLong(k ^ ushr(k, 33));
  k = asLong(k * BigInt("0xff51afd7ed558ccd"));
  k = asLong(k ^ ushr(k, 33));
  k = asLong(k * BigInt("0xc4ceb9fe1a85ec53"));
  k = asLong(k ^ ushr(k, 33));
  return k;
}

function reverseBytes(x: bigint): bigint {
  const u = BigInt.asUintN(64, x);
  return asLong(
    ((u & BigInt("0xff")) << BigInt(56)) |
      ((u & BigInt("0xff00")) << BigInt(40)) |
      ((u & BigInt("0xff0000")) << BigInt(24)) |
      ((u & BigInt("0xff000000")) << BigInt(8)) |
      ((u >> BigInt(8)) & BigInt("0xff000000")) |
      ((u >> BigInt(24)) & BigInt("0xff0000")) |
      ((u >> BigInt(40)) & BigInt("0xff00")) |
      ((u >> BigInt(56)) & BigInt("0xff")),
  );
}

function getLittleEndianLong(data: Uint8Array, idx: number): bigint {
  return asLong(
    (BigInt(data[idx]) & BigInt("0xff")) |
      ((BigInt(data[idx + 1]) & BigInt("0xff")) << BigInt(8)) |
      ((BigInt(data[idx + 2]) & BigInt("0xff")) << BigInt(16)) |
      ((BigInt(data[idx + 3]) & BigInt("0xff")) << BigInt(24)) |
      ((BigInt(data[idx + 4]) & BigInt("0xff")) << BigInt(32)) |
      ((BigInt(data[idx + 5]) & BigInt("0xff")) << BigInt(40)) |
      ((BigInt(data[idx + 6]) & BigInt("0xff")) << BigInt(48)) |
      ((BigInt(data[idx + 7]) & BigInt("0xff")) << BigInt(56)),
  );
}

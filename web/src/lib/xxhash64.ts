/**
 * Yann Collet's xxHash64 implementation.
 *
 * <p>Thread-safe and stateless. {@link #hash128} places {@link #hash64} in the low lane and an
 * independent mixed-seed hash in the high lane.
 *
 * Bit-exact port of Java {@code XxHash64}. All arithmetic uses {@link BigInt} with explicit 64-bit
 * wrapping to preserve Java {@code long} semantics that JavaScript {@code number} (53-bit) cannot
 * represent.
 */
import { Hasher, HasherIdentity } from "@/lib/hasher";
import { asLong, rotl, ushr } from "@/lib/long-ops";

export class XxHash64 implements Hasher {
  private static readonly PRIME64_1 = BigInt("0x9e3779b185ebca87");
  private static readonly PRIME64_2 = BigInt("0xc2b2ae3d27d4eb4f");
  private static readonly PRIME64_3 = BigInt("0x165667b19e3779f9");
  private static readonly PRIME64_4 = BigInt("0x85ebca77c2b2ae63");
  private static readonly PRIME64_5 = BigInt("0x27d4eb2f165667c5");

  private readonly seed: bigint;

  /**
   * Creates an xxHash64 hasher with the given 64-bit seed.
   *
   * @param seed hash seed
   */
  constructor(seed: bigint) {
    this.seed = asLong(seed);
  }

  hash64(data: Uint8Array, off: number, len: number): bigint {
    return XxHash64.hashWithSeed(data, off, len, this.seed);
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
    const low = XxHash64.hashWithSeed(data, off, len, this.seed);
    const high = XxHash64.hashWithSeed(
      data,
      off,
      len,
      asLong(this.seed ^ XxHash64.PRIME64_1),
    );
    if (out != null) {
      out[0] = low;
      out[1] = high;
      return;
    }
    return [low, high];
  }

  hashLong(key: bigint): bigint {
    let h64 = asLong(this.seed + XxHash64.PRIME64_5 + BigInt(8)); // Long.BYTES = 8
    h64 = asLong(h64 ^ XxHash64.round(BigInt(0), reverseBytes(key)));
    h64 = asLong(
      asLong(rotl(h64, 27) * XxHash64.PRIME64_1) + XxHash64.PRIME64_4,
    );
    h64 = asLong(h64 ^ ushr(h64, 33));
    h64 = asLong(h64 * XxHash64.PRIME64_2);
    h64 = asLong(h64 ^ ushr(h64, 29));
    h64 = asLong(h64 * XxHash64.PRIME64_3);
    h64 = asLong(h64 ^ ushr(h64, 32));
    return h64;
  }

  identity(): HasherIdentity {
    return {
      algorithm: "xxhash64",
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
    return new XxHash64(newSeed);
  }

  /* ======================== private static helpers ======================== */

  private static hashWithSeed(
    data: Uint8Array,
    off: number,
    len: number,
    seed: bigint,
  ): bigint {
    if (data == null) {
      throw new Error("data must not be null");
    }
    if (off < 0 || len < 0 || off + len > data.length) {
      throw new RangeError("off or len out of bounds");
    }

    let idx = off;
    const end = off + len;
    let h64: bigint;

    if (len >= 32) {
      const limit = end - 32;
      let v1 = asLong(seed + XxHash64.PRIME64_1 + XxHash64.PRIME64_2);
      let v2 = asLong(seed + XxHash64.PRIME64_2);
      let v3 = asLong(seed);
      let v4 = asLong(seed - XxHash64.PRIME64_1);

      do {
        v1 = XxHash64.round(v1, XxHash64.getLittleEndianLong(data, idx));
        v2 = XxHash64.round(v2, XxHash64.getLittleEndianLong(data, idx + 8));
        v3 = XxHash64.round(v3, XxHash64.getLittleEndianLong(data, idx + 16));
        v4 = XxHash64.round(v4, XxHash64.getLittleEndianLong(data, idx + 24));
        idx += 32;
      } while (idx <= limit);

      h64 = asLong(
        rotl(v1, 1) + rotl(v2, 7) + rotl(v3, 12) + rotl(v4, 18),
      );
      h64 = XxHash64.mergeRound(h64, v1);
      h64 = XxHash64.mergeRound(h64, v2);
      h64 = XxHash64.mergeRound(h64, v3);
      h64 = XxHash64.mergeRound(h64, v4);
    } else {
      h64 = asLong(seed + XxHash64.PRIME64_5);
    }

    h64 = asLong(h64 + BigInt(len));

    while (end - idx >= 8) {
      const k1 = XxHash64.round(BigInt(0), XxHash64.getLittleEndianLong(data, idx));
      h64 = asLong(h64 ^ k1);
      h64 = asLong(
        asLong(rotl(h64, 27) * XxHash64.PRIME64_1) + XxHash64.PRIME64_4,
      );
      idx += 8;
    }

    if (end - idx >= 4) {
      const k1 = BigInt(XxHash64.getLittleEndianInt(data, idx)) & BigInt("0xffffffff");
      h64 = asLong(h64 ^ asLong(k1 * XxHash64.PRIME64_1));
      h64 = asLong(
        asLong(rotl(h64, 23) * XxHash64.PRIME64_2) + XxHash64.PRIME64_3,
      );
      idx += 4;
    }

    while (idx < end) {
      const k1 = asLong((BigInt(data[idx]) & BigInt("0xff")) * XxHash64.PRIME64_5);
      h64 = asLong(h64 ^ k1);
      h64 = asLong(rotl(h64, 11) * XxHash64.PRIME64_1);
      idx++;
    }

    h64 = asLong(h64 ^ ushr(h64, 33));
    h64 = asLong(h64 * XxHash64.PRIME64_2);
    h64 = asLong(h64 ^ ushr(h64, 29));
    h64 = asLong(h64 * XxHash64.PRIME64_3);
    h64 = asLong(h64 ^ ushr(h64, 32));
    return h64;
  }

  private static round(acc: bigint, input: bigint): bigint {
    acc = asLong(acc + asLong(input * XxHash64.PRIME64_2));
    acc = rotl(acc, 31);
    return asLong(acc * XxHash64.PRIME64_1);
  }

  private static mergeRound(acc: bigint, val: bigint): bigint {
    val = XxHash64.round(BigInt(0), val);
    acc = asLong(acc ^ val);
    return asLong(asLong(acc * XxHash64.PRIME64_1) + XxHash64.PRIME64_4);
  }

  private static getLittleEndianLong(data: Uint8Array, idx: number): bigint {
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

  private static getLittleEndianInt(data: Uint8Array, idx: number): number {
    return (
      (data[idx] & 0xff) |
      ((data[idx + 1] & 0xff) << 8) |
      ((data[idx + 2] & 0xff) << 16) |
      ((data[idx + 3] & 0xff) << 24)
    );
  }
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

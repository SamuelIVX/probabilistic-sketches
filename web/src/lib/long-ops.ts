/**
 * Java {@code long} (signed 64-bit two's-complement) arithmetic helpers over {@link BigInt}.
 *
 * <p>JavaScript BigInt arithmetic is unbounded, whereas Java {@code long} wraps modulo 2^64 and
 * distinguishes arithmetic ({@code >>}) from logical ({@code >>>}) shifts. These helpers make the
 * Java semantics explicit so ports stay bit-exact.
 */
const MASK64 = BigInt("0xffffffffffffffff");

/** Reinterprets the low 64 bits of {@code x} as a signed Java {@code long}. */
export function asLong(x: bigint): bigint {
  return BigInt.asIntN(64, x);
}

/** Java unsigned right shift {@code x >>> n} for a 64-bit value. */
export function ushr(x: bigint, n: number): bigint {
  return asLong((x & MASK64) >> BigInt(n));
}

/** Java {@code Long.rotateLeft(x, n)}. */
export function rotl(x: bigint, n: number): bigint {
  const k = n & 63;
  const u = x & MASK64;
  if (k === 0) {
    return asLong(u);
  }
  return asLong((u << BigInt(k)) | (u >> BigInt(64 - k)));
}

/** Java {@code Long.numberOfLeadingZeros(x)} for a 64-bit value. */
export function clz64(x: bigint): number {
  const u = x & MASK64;
  if (u === BigInt(0)) {
    return 64;
  }
  const hi = Number((u >> BigInt(32)) & BigInt("0xffffffff"));
  if (hi !== 0) {
    return Math.clz32(hi);
  }
  const lo = Number(u & BigInt("0xffffffff"));
  return 32 + Math.clz32(lo);
}

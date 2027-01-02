/** Canonical primitive-to-bytes encoding shared by Sketch.add(long), hashLong, streams, and oracles. */
export class LongCodec {
  private constructor() {}

  /**
   * Encodes a 64-bit integer into an 8-byte big-endian array.
   *
   * @param key the value to encode
   * @return an 8-byte array in big-endian byte order
   */
  static toBytes(key: bigint): Uint8Array {
    const dst = new Uint8Array(8);
    this.writeBytes(key, dst);
    return dst;
  }

  /**
   * Encodes a 64-bit integer in big-endian byte order into {@code dst[0..7]} without allocating.
   *
   * @param key the value to encode
   * @param dst destination buffer of length at least 8
   * @throws Error if {@code dst} is null or shorter than 8 bytes
   */
  static writeBytes(key: bigint, dst: Uint8Array): void {
    if (dst == null || dst.length < 8) {
      throw new Error("dst must be non-null with length >= 8");
    }
    dst[0] = Number((key >> BigInt(56)) & BigInt("0xff"));
    dst[1] = Number((key >> BigInt(48)) & BigInt("0xff"));
    dst[2] = Number((key >> BigInt(40)) & BigInt("0xff"));
    dst[3] = Number((key >> BigInt(32)) & BigInt("0xff"));
    dst[4] = Number((key >> BigInt(24)) & BigInt("0xff"));
    dst[5] = Number((key >> BigInt(16)) & BigInt("0xff"));
    dst[6] = Number((key >> BigInt(8)) & BigInt("0xff"));
    dst[7] = Number(key & BigInt("0xff"));
  }
}

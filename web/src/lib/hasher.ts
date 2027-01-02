/** Strong non-cryptographic hash abstraction. Implementations: {@link Murmur3_128}, {@link XxHash64}. */
export interface Hasher {
  /**
   * Computes a 64-bit hash of {@code data[off .. off + len)}.
   *
   * @param data non-null input byte array
   * @param off starting offset (&gt;= 0)
   * @param len slice length (&gt;= 0, {@code off + len <= data.length})
   * @return 64-bit hash value
   * @throws Error if {@code data} is null
   * @throws RangeError if {@code off} or {@code len} are out of bounds
   */
  hash64(data: Uint8Array, off: number, len: number): bigint;

  /**
   * Computes a 128-bit hash {@code [low, high]} of {@code data[off .. off + len)}.
   *
   * @param data non-null input byte array
   * @param off starting offset (&gt;= 0)
   * @param len slice length (&gt;= 0, {@code off + len <= data.length})
   * @return 2-element array {@code [low64, high64]}
   * @throws Error if {@code data} is null
   * @throws RangeError if {@code off} or {@code len} are out of bounds
   */
  hash128(data: Uint8Array, off: number, len: number): [bigint, bigint];

  /**
   * Computes a 128-bit hash {@code [low, high]} of {@code data[off .. off + len)} into
   * caller-provided {@code out[0..1]} without allocating when supported by the implementation.
   *
   * @param data non-null input byte array
   * @param off starting offset (&gt;= 0)
   * @param len slice length (&gt;= 0, {@code off + len <= data.length})
   * @param out destination array of length at least 2
   * @throws Error if {@code data} is null
   * @throws RangeError if {@code off} or {@code len} are out of bounds
   * @throws Error if {@code out} is null or shorter than 2
   */
  hash128(data: Uint8Array, off: number, len: number, out: [bigint, bigint]): void;

  /**
   * Convenience helper for 64-bit integer keys using canonical big-endian encoding.
   *
   * @param key primitive 64-bit key
   * @return 64-bit hash of {@link LongCodec#toBytes(long)}
   */
  hashLong(key: bigint): bigint;

  /**
   * Immutable descriptor identifying a hasher's algorithm, version, seed, and key encoding so
   * mergeable sketches can fail closed when merging incompatible hash mappings.
   */
  identity(): HasherIdentity | null;

  /**
   * Returns {@code true} if {@code other} is the same instance or declares an equal {@link
   * HasherIdentity}.
   */
  isCompatibleWith(other: Hasher): boolean;

  /**
   * Returns an independent {@link Hasher} instance configured with {@code seed}.
   *
   * @param seed new 64-bit seed
   * @return reseeded hasher
   */
  reseed(seed: bigint): Hasher;
}

export interface HasherIdentity {
  algorithm: string;
  version: number;
  seed: bigint;
  keyEncoding: string;
}

/** Throws if two hashers are not compatible for merging sketches. */
export function requireCompatibleHashers(a: Hasher, b: Hasher): void {
  if (!a.isCompatibleWith(b)) {
    const ia = a.identity();
    const ib = b.identity();
    throw new Error(
      `incompatible hashers: ${ia ? `${ia.algorithm}:v${ia.version}:seed=${ia.seed}` : "unknown"} vs ${
        ib ? `${ib.algorithm}:v${ib.version}:seed=${ib.seed}` : "unknown"
      }`,
    );
  }
}

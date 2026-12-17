package dev.samhb.sketches.hashing;

import dev.samhb.sketches.core.LongCodec;

/** Strong non-cryptographic hash abstraction. Implementations: {@link Murmur3_128}, {@link XxHash64}. */
public interface Hasher {
    /**
     * Computes a 64-bit hash of {@code data[off .. off + len)}.
     *
     * @param data non-null input byte array
     * @param off starting offset (&gt;= 0)
     * @param len slice length (&gt;= 0, {@code off + len <= data.length})
     * @return 64-bit hash value
     * @throws NullPointerException if {@code data} is null
     * @throws IndexOutOfBoundsException if {@code off} or {@code len} are out of bounds
     */
    long hash64(byte[] data, int off, int len);

    /**
     * Computes a 128-bit hash {@code [low, high]} of {@code data[off .. off + len)}.
     *
     * @param data non-null input byte array
     * @param off starting offset (&gt;= 0)
     * @param len slice length (&gt;= 0, {@code off + len <= data.length})
     * @return 2-element array {@code [low64, high64]}
     * @throws NullPointerException if {@code data} is null
     * @throws IndexOutOfBoundsException if {@code off} or {@code len} are out of bounds
     */
    long[] hash128(byte[] data, int off, int len);

    /**
     * Convenience helper for 64-bit integer keys using canonical big-endian encoding.
     *
     * @param key primitive 64-bit key
     * @return 64-bit hash of {@link LongCodec#toBytes(long)}
     */
    default long hashLong(long key) {
        return hash64(LongCodec.toBytes(key), 0, 8);
    }

    /**
     * Returns an independent {@link Hasher} instance configured with {@code seed}.
     *
     * @param seed new 64-bit seed
     * @return reseeded hasher
     */
    Hasher reseed(long seed);
}

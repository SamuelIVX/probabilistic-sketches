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
     * Computes a 128-bit hash {@code [low, high]} of {@code data[off .. off + len)} into
     * caller-provided {@code out[0..1]} without allocating when supported by the implementation.
     *
     * @param data non-null input byte array
     * @param off starting offset (&gt;= 0)
     * @param len slice length (&gt;= 0, {@code off + len <= data.length})
     * @param out destination array of length at least 2
     * @throws IllegalArgumentException if {@code out} is null or shorter than 2
     */
    default void hash128(byte[] data, int off, int len, long[] out) {
        if (out == null || out.length < 2) {
            throw new IllegalArgumentException("out must be non-null with length >= 2");
        }
        long[] res = hash128(data, off, len);
        out[0] = res[0];
        out[1] = res[1];
    }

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
     * Immutable descriptor identifying a hasher's algorithm, version, seed, and key encoding so
     * mergeable sketches can fail closed when merging incompatible hash mappings.
     */
    record HashIdentity(String algorithm, int version, long seed, String keyEncoding) {}

    /**
     * Returns this hasher's immutable compatibility identity, or {@code null} for custom hashers
     * that do not declare one (which fail closed on cross-instance merges).
     */
    default HashIdentity identity() {
        return null;
    }

    /**
     * Returns {@code true} if {@code other} is the same instance or declares an equal {@link
     * HashIdentity}.
     */
    default boolean isCompatibleWith(Hasher other) {
        if (other == null) {
            return false;
        }
        if (this == other) {
            return true;
        }
        HashIdentity a = this.identity();
        HashIdentity b = other.identity();
        return a != null && a.equals(b);
    }

    /**
     * Fails closed with {@link IllegalArgumentException} if two hashers are incompatible for
     * merging.
     */
    static void requireCompatible(Hasher left, Hasher right) {
        if (!left.isCompatibleWith(right)) {
            throw new IllegalArgumentException(
                    "incompatible hashers: " + left.identity() + " vs " + right.identity());
        }
    }

    /**
     * Returns an independent {@link Hasher} instance configured with {@code seed}.
     *
     * @param seed new 64-bit seed
     * @return reseeded hasher
     */
    Hasher reseed(long seed);
}

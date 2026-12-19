package dev.samhb.sketches.core;

/** Canonical primitive-to-bytes encoding shared by Sketch.add(long), hashLong, streams, and oracles. */
public final class LongCodec {
    private LongCodec() {}

    /**
     * Encodes a 64-bit integer into an 8-byte big-endian array.
     *
     * @param key the value to encode
     * @return an 8-byte array in big-endian byte order
     */
    public static byte[] toBytes(long key) {
        byte[] dst = new byte[Long.BYTES];
        writeBytes(key, dst);
        return dst;
    }

    /**
     * Encodes a 64-bit integer in big-endian byte order into {@code dst[0..7]} without allocating.
     *
     * @param key the value to encode
     * @param dst destination buffer of length at least 8
     * @throws IllegalArgumentException if {@code dst} is null or shorter than 8 bytes
     */
    public static void writeBytes(long key, byte[] dst) {
        if (dst == null || dst.length < Long.BYTES) {
            throw new IllegalArgumentException("dst must be non-null with length >= 8");
        }
        dst[0] = (byte) (key >>> 56);
        dst[1] = (byte) (key >>> 48);
        dst[2] = (byte) (key >>> 40);
        dst[3] = (byte) (key >>> 32);
        dst[4] = (byte) (key >>> 24);
        dst[5] = (byte) (key >>> 16);
        dst[6] = (byte) (key >>> 8);
        dst[7] = (byte) key;
    }
}

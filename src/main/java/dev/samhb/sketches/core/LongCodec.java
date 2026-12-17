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
        return new byte[] {
            (byte) (key >>> 56),
            (byte) (key >>> 48),
            (byte) (key >>> 40),
            (byte) (key >>> 32),
            (byte) (key >>> 24),
            (byte) (key >>> 16),
            (byte) (key >>> 8),
            (byte) key
        };
    }
}

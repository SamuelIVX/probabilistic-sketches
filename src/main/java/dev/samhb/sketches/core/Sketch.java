package dev.samhb.sketches.core;

/** Base contract for streaming data structures that ingest byte-array keys. */
public interface Sketch {
    /**
     * Ingests a single byte-array key into the sketch.
     *
     * @param key non-null key bytes
     * @throws NullPointerException if {@code key} is null
     */
    void add(byte[] key);

    /**
     * Convenience overload that encodes {@code key} via {@link LongCodec#toBytes(long)}.
     *
     * @param key primitive key
     */
    default void add(long key) {
        add(LongCodec.toBytes(key));
    }

    /**
     * Returns the measured footprint of the backing arrays in bytes.
     *
     * @return backing storage size in bytes
     */
    long sizeInBytes();
}

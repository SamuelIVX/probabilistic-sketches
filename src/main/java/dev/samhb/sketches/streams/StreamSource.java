package dev.samhb.sketches.streams;

import java.util.Iterator;

/** Deterministic, replayable stream of 8-byte big-endian keys. */
public interface StreamSource {
    /**
     * Returns an iterator emitting {@code n} deterministic keys for this stream's seed.
     *
     * @param n number of keys to emit (&gt;= 0)
     * @return iterator over {@code n} 8-byte keys
     * @throws IllegalArgumentException if {@code n < 0}
     */
    Iterator<byte[]> keys(long n);

    /**
     * Returns the seed governing this stream.
     *
     * @return stream seed
     */
    long seed();
}

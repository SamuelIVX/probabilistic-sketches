package dev.samhb.sketches.streams;

import dev.samhb.sketches.core.LongCodec;
import java.util.Iterator;
import java.util.NoSuchElementException;

/** Sequential key stream starting at {@code start} (adversarial hash-clustering workload). */
public final class SequentialStream implements StreamSource {
    private final long start;

    /**
     * Creates a sequential stream starting at {@code start}.
     *
     * @param start initial key value
     */
    public SequentialStream(long start) {
        this.start = start;
    }

    @Override
    public Iterator<byte[]> keys(long n) {
        if (n < 0L) {
            throw new IllegalArgumentException("n must be non-negative: " + n);
        }
        return new Iterator<>() {
            private long remaining = n;
            private long current = start;

            @Override
            public boolean hasNext() {
                return remaining > 0L;
            }

            @Override
            public byte[] next() {
                if (remaining <= 0L) {
                    throw new NoSuchElementException();
                }
                remaining--;
                return LongCodec.toBytes(current++);
            }
        };
    }

    @Override
    public long seed() {
        return start;
    }
}

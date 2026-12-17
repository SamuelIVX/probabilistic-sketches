package dev.samhb.sketches.streams;

import dev.samhb.sketches.core.LongCodec;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.SplittableRandom;

/** Uniformly distributed stream of 64-bit keys in {@code [0, universe)}. */
public final class UniformStream implements StreamSource {
    private final long seed;
    private final long universe;

    /**
     * Creates a uniform stream over {@code [0, universe)}.
     *
     * @param seed RNG seed
     * @param universe exclusive upper bound (&gt; 0)
     * @throws IllegalArgumentException if {@code universe <= 0}
     */
    public UniformStream(long seed, long universe) {
        if (universe <= 0L) {
            throw new IllegalArgumentException("universe must be positive: " + universe);
        }
        this.seed = seed;
        this.universe = universe;
    }

    @Override
    public Iterator<byte[]> keys(long n) {
        if (n < 0L) {
            throw new IllegalArgumentException("n must be non-negative: " + n);
        }
        SplittableRandom rng = new SplittableRandom(seed);
        return new Iterator<>() {
            private long remaining = n;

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
                return LongCodec.toBytes(rng.nextLong(universe));
            }
        };
    }

    @Override
    public long seed() {
        return seed;
    }
}

package dev.samhb.sketches.streams;

import dev.samhb.sketches.core.LongCodec;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.SplittableRandom;

/**
 * Zipfian-distributed key stream over {@code [0, universe)} using O(1)-space Hörmann–Derflinger
 * rejection-inversion sampling. Supports universes up to {@link Long#MAX_VALUE}.
 */
public final class ZipfianStream implements StreamSource {
    private final long seed;
    private final long universe;
    private final double theta;
    private final double hMax;
    private final double h0;

    /**
     * Creates a Zipfian stream over {@code [0, universe)} with skew {@code theta}.
     *
     * @param seed RNG seed
     * @param universe number of distinct ranks (&gt; 0)
     * @param theta Zipfian skew parameter (&gt; 0, finite)
     * @throws IllegalArgumentException if {@code universe <= 0} or {@code theta <= 0} or non-finite
     */
    public ZipfianStream(long seed, long universe, double theta) {
        if (universe <= 0L) {
            throw new IllegalArgumentException("universe must be positive: " + universe);
        }
        if (theta <= 0.0 || !Double.isFinite(theta)) {
            throw new IllegalArgumentException("theta must be finite and positive: " + theta);
        }
        this.seed = seed;
        this.universe = universe;
        this.theta = theta;
        this.hMax = hIntegral(universe + 0.5, theta);
        this.h0 = hIntegral(1.5, theta) - 1.0;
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
                return LongCodec.toBytes(sampleRankMinusOne(rng));
            }
        };
    }

    @Override
    public long seed() {
        return seed;
    }

    private long sampleRankMinusOne(SplittableRandom rng) {
        if (universe == 1L) {
            return 0L;
        }
        while (true) {
            double u = hMax - rng.nextDouble() * (hMax - h0);
            double x = hIntegralInverse(u, theta);
            long k = (long) Math.floor(x + 0.5);
            if (k < 1L) {
                k = 1L;
            } else if (k > universe) {
                k = universe;
            }
            if (k == 1L) {
                if (u <= h0 + 1.0) {
                    return 0L;
                }
            } else {
                double acceptThreshold = hIntegral(k + 0.5, theta) - Math.pow(k, -theta);
                if (u >= acceptThreshold) {
                    return k - 1L;
                }
            }
        }
    }

    private static double hIntegral(double x, double theta) {
        double logX = Math.log(x);
        if (Math.abs(1.0 - theta) < 1e-8) {
            return logX;
        }
        return Math.expm1((1.0 - theta) * logX) / (1.0 - theta);
    }

    private static double hIntegralInverse(double y, double theta) {
        if (Math.abs(1.0 - theta) < 1e-8) {
            return Math.exp(y);
        }
        double t = (1.0 - theta) * y;
        if (t <= -1.0) {
            return 0.5;
        }
        return Math.exp(Math.log1p(t) / (1.0 - theta));
    }
}

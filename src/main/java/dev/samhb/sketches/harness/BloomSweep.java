package dev.samhb.sketches.harness;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.cuckoo.BloomFilter;
import dev.samhb.sketches.cuckoo.CountingBloomFilter;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.oracle.CardinalityOracle;
import java.util.Objects;

/**
 * Paired Bloom filter and Counting Bloom filter sweep over target false-positive rates
 * {@code {0.05, 0.01, 0.001}} at fixed capacity and probe count.
 */
public final class BloomSweep implements Sweep {
    public static final double[] FP_TARGETS = {0.05, 0.01, 0.001};
    public static final long DEFAULT_CAPACITY = 16_384L;
    public static final long DEFAULT_QUERY_COUNT = 50_000L;
    public static final int DEFAULT_TRIALS = 100;

    private final long baseSeed;
    private final double[] fpTargets;
    private final long capacity;
    private final long queryCount;
    private final int trials;

    /** Creates the default Bloom &amp; Counting Bloom sweep. */
    public BloomSweep(long baseSeed) {
        this(baseSeed, FP_TARGETS, DEFAULT_CAPACITY, DEFAULT_QUERY_COUNT, DEFAULT_TRIALS);
    }

    /** Creates a configurable Bloom &amp; Counting Bloom sweep. */
    public BloomSweep(
            long baseSeed, double[] fpTargets, long capacity, long queryCount, int trials) {
        if (trials <= 0 || capacity <= 0L || queryCount <= 0L) {
            throw new IllegalArgumentException("trials, capacity, and queryCount must be positive");
        }
        this.baseSeed = baseSeed;
        this.fpTargets = Objects.requireNonNull(fpTargets).clone();
        this.capacity = capacity;
        this.queryCount = queryCount;
        this.trials = trials;
    }

    @Override
    public String name() {
        return "bloom";
    }

    @Override
    public int trials() {
        return trials;
    }

    @Override
    public void run(CsvWriter out) {
        Objects.requireNonNull(out, "out must not be null");
        byte[] buf = new byte[Long.BYTES];

        CardinalityOracle oracle = new CardinalityOracle();
        long e0 = System.nanoTime();
        for (long i = 0; i < capacity; i++) {
            LongCodec.writeBytes(i, buf);
            oracle.add(buf);
        }
        double exactNs = Math.max(0.0, System.nanoTime() - e0);
        long exactBytes = oracle.sizeInBytes();

        long cellIdx = 0L;
        for (double targetFp : fpTargets) {
            String config = "fp=" + targetFp + ";n=" + capacity;
            for (int t = 0; t < trials; t++) {
                long seed = HllSweep.mixSeed(baseSeed, cellIdx, t);
                BloomFilter bloom = new BloomFilter(capacity, targetFp, new Murmur3_128(seed));
                CountingBloomFilter counting =
                        new CountingBloomFilter(capacity, targetFp, new Murmur3_128(seed));

                long b0 = System.nanoTime();
                for (long i = 0; i < capacity; i++) {
                    LongCodec.writeBytes(i, buf);
                    bloom.add(buf);
                }
                double bloomNs = Math.max(0.0, System.nanoTime() - b0);

                long c0 = System.nanoTime();
                for (long i = 0; i < capacity; i++) {
                    LongCodec.writeBytes(i, buf);
                    counting.add(buf);
                }
                double countingNs = Math.max(0.0, System.nanoTime() - c0);

                double bloomFp = measureBloomFp(bloom, queryCount, capacity, buf);
                double countingFp = measureCountingFp(counting, queryCount, capacity, buf);

                out.writeResult(
                        new TrialResult(
                                "bloom",
                                config,
                                seed,
                                t,
                                targetFp,
                                bloomFp,
                                Double.NaN,
                                bloom.sizeInBytes(),
                                exactBytes,
                                capacity,
                                bloomNs,
                                exactNs));
                out.writeResult(
                        new TrialResult(
                                "counting_bloom",
                                config,
                                seed,
                                t,
                                targetFp,
                                countingFp,
                                Double.NaN,
                                counting.sizeInBytes(),
                                exactBytes,
                                capacity,
                                countingNs,
                                exactNs));
            }
            cellIdx++;
        }
    }

    private static double measureBloomFp(
            BloomFilter filter, long queryCount, long probeBase, byte[] buf) {
        long fps = 0L;
        for (long q = 0; q < queryCount; q++) {
            LongCodec.writeBytes(probeBase + q, buf);
            if (filter.mightContain(buf)) {
                fps++;
            }
        }
        return (double) fps / queryCount;
    }

    private static double measureCountingFp(
            CountingBloomFilter filter, long queryCount, long probeBase, byte[] buf) {
        long fps = 0L;
        for (long q = 0; q < queryCount; q++) {
            LongCodec.writeBytes(probeBase + q, buf);
            if (filter.mightContain(buf)) {
                fps++;
            }
        }
        return (double) fps / queryCount;
    }
}

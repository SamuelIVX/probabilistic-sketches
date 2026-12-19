package dev.samhb.sketches.harness;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.cuckoo.CuckooFilter;
import dev.samhb.sketches.cuckoo.CuckooParams;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.oracle.CardinalityOracle;
import java.util.Objects;

/**
 * Cuckoo filter sweep over fingerprint lengths {@code f in {8, 12, 16}} at {@code b = 4} and load
 * factors from {@code 0.5} up to insertion failure.
 */
public final class CuckooSweep implements Sweep {
    public static final int[] F_VALUES = {8, 12, 16};
    public static final int BUCKET_SIZE = 4;
    public static final int DEFAULT_TRIALS = 100;
    private static final double[] LOAD_TARGETS = {0.5, 0.7, 0.85, 0.90, 0.95};

    private final long baseSeed;
    private final int[] fValues;
    private final long tableCapacity;
    private final long queryCount;
    private final int trials;

    /** Creates the full Spec 06 Cuckoo sweep. */
    public CuckooSweep(long baseSeed) {
        this(baseSeed, F_VALUES, 16_384L, 50_000L, DEFAULT_TRIALS);
    }

    /** Creates a configurable Cuckoo sweep. */
    public CuckooSweep(
            long baseSeed, int[] fValues, long tableCapacity, long queryCount, int trials) {
        if (trials <= 0 || tableCapacity <= 0L || queryCount <= 0L) {
            throw new IllegalArgumentException("trials, tableCapacity, and queryCount must be positive");
        }
        this.baseSeed = baseSeed;
        this.fValues = Objects.requireNonNull(fValues).clone();
        this.tableCapacity = tableCapacity;
        this.queryCount = queryCount;
        this.trials = trials;
    }

    @Override
    public String name() {
        return "cuckoo";
    }

    @Override
    public int trials() {
        return trials;
    }

    @Override
    public void run(CsvWriter out) {
        Objects.requireNonNull(out, "out must not be null");
        long cellIdx = 0L;
        for (int f : fValues) {
            CuckooParams params = new CuckooParams(f, BUCKET_SIZE);
            for (int t = 0; t < trials; t++) {
                long seed = HllSweep.mixSeed(baseSeed, cellIdx, t);
                long evictionSeed = HllSweep.mixSeed(seed, f, t + 1);
                CuckooFilter filter =
                        new CuckooFilter(tableCapacity, params, new Murmur3_128(seed), evictionSeed);
                long slots = (long) filter.bucketCount() * BUCKET_SIZE;

                long inserted = 0L;
                int nextTargetIdx = 0;
                double failureLoad = Double.NaN;
                double sketchNs = 0.0;
                double exactNs = 0.0;
                long maxAttempt = slots + 1_000L;

                CardinalityOracle oracle = new CardinalityOracle();

                for (long i = 0; i < maxAttempt; i++) {
                    byte[] k = LongCodec.toBytes(i);
                    long s0 = System.nanoTime();
                    try {
                        filter.add(k);
                        sketchNs += Math.max(0.0, System.nanoTime() - s0);
                        inserted++;
                        if (inserted <= 16_384L) {
                            long e0 = System.nanoTime();
                            oracle.add(k);
                            exactNs += Math.max(0.0, System.nanoTime() - e0);
                        }
                    } catch (CuckooFilter.InsertionFailure e) {
                        sketchNs += Math.max(0.0, System.nanoTime() - s0);
                        failureLoad = e.loadFactor();
                        double fpRate = measureFpRate(filter, queryCount, maxAttempt);
                        double predicted = params.predictedFpRate(failureLoad);
                        String config = "f=" + f + ";b=" + BUCKET_SIZE + ";alpha=failure";
                        out.writeResult(
                                new TrialResult(
                                        name(),
                                        config,
                                        seed,
                                        t,
                                        predicted,
                                        fpRate,
                                        failureLoad,
                                        filter.sizeInBytes(),
                                        oracle.sizeInBytes(),
                                        inserted,
                                        sketchNs,
                                        exactNs));
                        break;
                    }

                    double alpha = filter.loadFactor();
                    while (nextTargetIdx < LOAD_TARGETS.length && alpha >= LOAD_TARGETS[nextTargetIdx]) {
                        double fpRate = measureFpRate(filter, queryCount, maxAttempt);
                        double predicted = params.predictedFpRate(alpha);
                        String config = "f=" + f + ";b=" + BUCKET_SIZE + ";alpha=" + LOAD_TARGETS[nextTargetIdx];
                        out.writeResult(
                                new TrialResult(
                                        name(),
                                        config,
                                        seed,
                                        t,
                                        predicted,
                                        fpRate,
                                        Double.NaN,
                                        filter.sizeInBytes(),
                                        oracle.sizeInBytes(),
                                        inserted,
                                        sketchNs,
                                        exactNs));
                        nextTargetIdx++;
                    }
                }
            }
            cellIdx++;
        }
    }

    private static double measureFpRate(CuckooFilter filter, long queryCount, long probeBase) {
        long fps = 0L;
        for (long q = 0; q < queryCount; q++) {
            if (filter.mightContain(LongCodec.toBytes(probeBase + q))) {
                fps++;
            }
        }
        return (double) fps / queryCount;
    }
}

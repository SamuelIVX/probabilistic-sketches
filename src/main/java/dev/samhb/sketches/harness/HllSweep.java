package dev.samhb.sketches.harness;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.hll.HllPlusPlus;
import dev.samhb.sketches.hll.HyperLogLog;
import dev.samhb.sketches.oracle.CardinalityOracle;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** HyperLogLog parameter sweep over precision {@code p} and true cardinality {@code n}. */
public final class HllSweep implements Sweep {
    public static final int[] P_VALUES = {4, 6, 8, 10, 12, 14, 16};
    public static final long[] CARDINALITIES = {
        100L, 1_000L, 10_000L, 100_000L, 1_000_000L, 10_000_000L
    };
    public static final int DEFAULT_TRIALS = 1000;

    private final long baseSeed;
    private final int[] pValues;
    private final long[] cardinalities;
    private final int trials;

    /** Creates the full Spec 06 HLL sweep. */
    public HllSweep(long baseSeed) {
        this(baseSeed, P_VALUES, CARDINALITIES, DEFAULT_TRIALS);
    }

    /** Creates a configurable HLL sweep. */
    public HllSweep(long baseSeed, int[] pValues, long[] cardinalities, int trials) {
        if (trials <= 0) {
            throw new IllegalArgumentException("trials must be positive: " + trials);
        }
        this.baseSeed = baseSeed;
        this.pValues = Objects.requireNonNull(pValues, "pValues must not be null").clone();
        this.cardinalities =
                Objects.requireNonNull(cardinalities, "cardinalities must not be null").clone();
        this.trials = trials;
    }

    @Override
    public String name() {
        return "hll";
    }

    @Override
    public int trials() {
        return trials;
    }

    private record ExactCardinality(long distinctCount, long bytes, double nanos) {}

    @Override
    public void run(CsvWriter out) {
        Objects.requireNonNull(out, "out must not be null");
        Map<Long, ExactCardinality> exactCache = new HashMap<>();
        byte[] buf = new byte[Long.BYTES];
        long cellIdx = 0L;
        for (int p : pValues) {
            int m = 1 << p;
            for (long n : cardinalities) {
                String regime = regimeLabel(m, n);
                double predicted = predictedStdError(m, n);
                ExactCardinality exact =
                        (n <= 100_000L)
                                ? exactCache.computeIfAbsent(n, count -> measureExact(count, buf))
                                : new ExactCardinality(n, -1L, Double.NaN);
                for (String variant : new String[] {"hll", "hllpp"}) {
                    String config = "p=" + p + ";n=" + n + ";regime=" + regime + ";variant=" + variant;
                    for (int t = 0; t < trials; t++) {
                        long seed = mixSeed(baseSeed, cellIdx, t);
                        Hasher hasher = new Murmur3_128(seed);
                        HyperLogLog hll =
                                "hllpp".equals(variant)
                                        ? new HllPlusPlus(p, hasher)
                                        : new HyperLogLog(p, hasher);

                        long t0 = System.nanoTime();
                        for (long i = 0; i < n; i++) {
                            hll.add(i);
                        }
                        double est = hll.estimateCardinality();
                        double sketchNs = Math.max(0.0, System.nanoTime() - t0);

                        double relError = (est - exact.distinctCount()) / (double) exact.distinctCount();
                        out.writeResult(
                                new TrialResult(
                                        name(),
                                        config,
                                        seed,
                                        t,
                                        predicted,
                                        relError,
                                        Double.NaN,
                                        hll.sizeInBytes(),
                                        exact.bytes(),
                                        n,
                                        sketchNs,
                                        exact.nanos()));
                    }
                    cellIdx++;
                }
            }
        }
    }

    private static ExactCardinality measureExact(long n, byte[] buf) {
        CardinalityOracle oracle = new CardinalityOracle();
        long e0 = System.nanoTime();
        for (long i = 0; i < n; i++) {
            LongCodec.writeBytes(i, buf);
            oracle.add(buf);
        }
        double exactNs = Math.max(0.0, System.nanoTime() - e0);
        return new ExactCardinality(oracle.distinctCount(), oracle.sizeInBytes(), exactNs);
    }

    static double predictedStdError(int m, long n) {
        if (n <= 0.5 * m) {
            return 1.0 / Math.sqrt(2.0 * m);
        }
        return 1.04 / Math.sqrt(m);
    }

    static String regimeLabel(int m, long n) {
        if (n >= 5L * m) {
            return "hll";
        }
        if (n <= 0.5 * m) {
            return "linear_counting";
        }
        return "transition";
    }

    static long mixSeed(long baseSeed, long cellIdx, int trial) {
        long z = baseSeed + (cellIdx * 0x9E3779B97F4A7C15L) + ((long) trial * 0xBF58476D1CE4E5B9L);
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}

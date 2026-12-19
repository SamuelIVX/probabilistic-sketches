package dev.samhb.sketches.harness;

import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.hll.HyperLogLog;
import dev.samhb.sketches.oracle.CardinalityOracle;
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

    @Override
    public void run(CsvWriter out) {
        Objects.requireNonNull(out, "out must not be null");
        long cellIdx = 0L;
        for (int p : pValues) {
            int m = 1 << p;
            for (long n : cardinalities) {
                String regime = regimeLabel(m, n);
                double predicted = predictedStdError(m, n);
                String config = "p=" + p + ";n=" + n + ";regime=" + regime;
                for (int t = 0; t < trials; t++) {
                    long seed = mixSeed(baseSeed, cellIdx, t);
                    Hasher hasher = new Murmur3_128(seed);
                    HyperLogLog hll = new HyperLogLog(p, hasher);

                    long t0 = System.nanoTime();
                    for (long i = 0; i < n; i++) {
                        hll.add(i);
                    }
                    double est = hll.estimateCardinality();
                    double sketchNs = Math.max(0.0, System.nanoTime() - t0);

                    // Compute exact oracle cardinality, footprint, and timing on moderate cardinalities;
                    // mark unavailable timing as NaN (never misleading 0.0) when skipped for huge n.
                    long exactCount = n;
                    long exactBytes = -1L;
                    double exactNs = Double.NaN;
                    if (n <= 100_000L) {
                        CardinalityOracle oracle = new CardinalityOracle();
                        long e0 = System.nanoTime();
                        for (long i = 0; i < n; i++) {
                            oracle.add(dev.samhb.sketches.core.LongCodec.toBytes(i));
                        }
                        exactCount = oracle.distinctCount();
                        exactBytes = oracle.sizeInBytes();
                        exactNs = Math.max(0.0, System.nanoTime() - e0);
                    }

                    double relError = (est - exactCount) / (double) exactCount;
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
                                    exactBytes,
                                    n,
                                    sketchNs,
                                    exactNs));
                }
                cellIdx++;
            }
        }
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

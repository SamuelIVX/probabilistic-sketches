package dev.samhb.sketches.harness;

import dev.samhb.sketches.oracle.QuantileOracle;
import dev.samhb.sketches.tdigest.MergingDigest;
import java.util.Objects;
import java.util.Random;

/**
 * t-digest parameter sweep over compression {@code delta}, stream distribution, and quantile
 * {@code q}, emitting tie-aware rank-interval error against {@code [exactCdfLower(est), exactCdf(est)]}
 * alongside a companion equal-memory fixed-width <em>offline</em> histogram baseline (which uses
 * full-stream {@code min}/{@code max} before insertion).
 */
public final class TDigestSweep implements Sweep {
    public static final int[] COMPRESSION = {50, 100, 200, 500};
    public static final String[] DISTS = {"gaussian", "lognormal", "pareto"};
    public static final double[] QUANTILES = {0.50, 0.90, 0.99, 0.999};
    public static final long DEFAULT_N = 1_000_000L;
    public static final int DEFAULT_TRIALS = 100;

    private final long baseSeed;
    private final int[] compressions;
    private final String[] dists;
    private final long sampleCount;
    private final int trials;

    /** Creates the full Spec 06 t-digest sweep. */
    public TDigestSweep(long baseSeed) {
        this(baseSeed, COMPRESSION, DISTS, DEFAULT_N, DEFAULT_TRIALS);
    }

    /** Creates a configurable t-digest sweep. */
    public TDigestSweep(
            long baseSeed, int[] compressions, String[] dists, long sampleCount, int trials) {
        if (trials <= 0 || sampleCount <= 0L) {
            throw new IllegalArgumentException("trials and sampleCount must be positive");
        }
        this.baseSeed = baseSeed;
        this.compressions = Objects.requireNonNull(compressions).clone();
        this.dists = Objects.requireNonNull(dists).clone();
        this.sampleCount = sampleCount;
        this.trials = trials;
    }

    @Override
    public String name() {
        return "tdigest";
    }

    @Override
    public int trials() {
        return trials;
    }

    @Override
    public void run(CsvWriter out) {
        Objects.requireNonNull(out, "out must not be null");
        for (int distIdx = 0; distIdx < dists.length; distIdx++) {
            String dist = dists[distIdx];
            for (int t = 0; t < trials; t++) {
                long seed = HllSweep.mixSeed(baseSeed, distIdx, t);
                Random rng = new Random(seed);
                double[] samples = new double[(int) sampleCount];
                double min = Double.POSITIVE_INFINITY;
                double max = Double.NEGATIVE_INFINITY;
                for (int i = 0; i < sampleCount; i++) {
                    double v = sampleValue(rng, dist);
                    samples[i] = v;
                    if (v < min) min = v;
                    if (v > max) max = v;
                }

                QuantileOracle oracle = new QuantileOracle();
                long e0 = System.nanoTime();
                for (double v : samples) {
                    oracle.add(v);
                }
                double exactNs = Math.max(0.0, System.nanoTime() - e0);
                long exactBytes = oracle.sizeInBytes();

                for (int delta : compressions) {
                    MergingDigest digest = new MergingDigest(delta);
                    long t0 = System.nanoTime();
                    for (double v : samples) {
                        digest.add(v);
                    }
                    double sketchNs = Math.max(0.0, System.nanoTime() - t0);

                    long digestBytes = digest.sizeInBytes();
                    int bins = (int) Math.max(1L, digestBytes / Integer.BYTES);
                    int[] hist = new int[bins];
                    double width = (max > min) ? (max - min) / bins : 1.0;
                    long h0 = System.nanoTime();
                    for (double v : samples) {
                        int b = (max > min) ? Math.min(bins - 1, (int) ((v - min) / width)) : 0;
                        hist[b]++;
                    }
                    double histNs = Math.max(0.0, System.nanoTime() - h0);

                    for (double q : QUANTILES) {
                        double est = digest.quantile(q);
                        double rankErr = rankIntervalError(oracle, est, q);
                        String config = "delta=" + delta + ";dist=" + dist + ";q=" + q;
                        out.writeResult(
                                new TrialResult(
                                        "tdigest",
                                        config,
                                        seed,
                                        t,
                                        Double.NaN,
                                        rankErr,
                                        Double.NaN,
                                        digestBytes,
                                        exactBytes,
                                        sampleCount,
                                        sketchNs,
                                        exactNs));

                        double histEst = histogramQuantile(hist, min, width, (int) sampleCount, q);
                        double histRankErr = rankIntervalError(oracle, histEst, q);
                        out.writeResult(
                                new TrialResult(
                                        "histogram",
                                        config,
                                        seed,
                                        t,
                                        Double.NaN,
                                        histRankErr,
                                        Double.NaN,
                                        (long) bins * Integer.BYTES,
                                        exactBytes,
                                        sampleCount,
                                        histNs,
                                        exactNs));
                    }
                }
            }
        }
    }

    private static double sampleValue(Random rng, String dist) {
        return switch (dist) {
            case "gaussian" -> rng.nextGaussian();
            case "lognormal" -> Math.exp(rng.nextGaussian());
            case "pareto" -> Math.pow(Math.max(1e-9, rng.nextDouble()), -1.0 / 1.5);
            default -> throw new IllegalArgumentException("unknown distribution: " + dist);
        };
    }

    static double rankIntervalError(QuantileOracle oracle, double est, double q) {
        double lo = oracle.cdfLower(est);
        double hi = oracle.cdf(est);
        if (q < lo) {
            return lo - q;
        }
        if (q > hi) {
            return q - hi;
        }
        return 0.0;
    }

    private static double histogramQuantile(
            int[] hist, double min, double width, int n, double q) {
        double target = q * n;
        int cum = 0;
        for (int i = 0; i < hist.length; i++) {
            if (cum + hist[i] >= target) {
                double frac = hist[i] == 0 ? 0.0 : (target - cum) / hist[i];
                return min + (i + frac) * width;
            }
            cum += hist[i];
        }
        return min + hist.length * width;
    }
}

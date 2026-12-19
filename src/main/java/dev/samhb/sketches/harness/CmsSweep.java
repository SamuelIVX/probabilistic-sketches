package dev.samhb.sketches.harness;

import dev.samhb.sketches.cms.CmsDimensions;
import dev.samhb.sketches.cms.CountMinSketch;
import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.oracle.FrequencyOracle;
import dev.samhb.sketches.streams.ZipfianStream;
import java.util.Iterator;
import java.util.Objects;

/**
 * Count-Min Sketch parameter sweep over {@code (epsilon, delta, theta)} emitting one row per
 * {@code (config, trial, queried_key)} to preserve per-key over-count distributions.
 */
public final class CmsSweep implements Sweep {
    public static final double[] EPS = {0.1, 0.01, 0.001};
    public static final double[] DELTA = {0.1, 0.01};
    public static final double[] THETA = {0.8, 1.0, 1.2};
    public static final long DEFAULT_N = 1_000_000L;
    public static final int DEFAULT_TRIALS = 100;
    private static final long[] DEFAULT_QUERY_KEYS = {0L, 1L, 5L, 20L, 100L, 500L};

    private final long baseSeed;
    private final double[] epsValues;
    private final double[] deltaValues;
    private final double[] thetaValues;
    private final long streamLength;
    private final int trials;

    /** Creates the full Spec 06 CMS sweep. */
    public CmsSweep(long baseSeed) {
        this(baseSeed, EPS, DELTA, THETA, DEFAULT_N, DEFAULT_TRIALS);
    }

    /** Creates a configurable CMS sweep. */
    public CmsSweep(
            long baseSeed,
            double[] epsValues,
            double[] deltaValues,
            double[] thetaValues,
            long streamLength,
            int trials) {
        if (trials <= 0 || streamLength <= 0L) {
            throw new IllegalArgumentException("trials and streamLength must be positive");
        }
        this.baseSeed = baseSeed;
        this.epsValues = Objects.requireNonNull(epsValues).clone();
        this.deltaValues = Objects.requireNonNull(deltaValues).clone();
        this.thetaValues = Objects.requireNonNull(thetaValues).clone();
        this.streamLength = streamLength;
        this.trials = trials;
    }

    @Override
    public String name() {
        return "cms";
    }

    @Override
    public int trials() {
        return trials;
    }

    @Override
    public void run(CsvWriter out) {
        Objects.requireNonNull(out, "out must not be null");
        byte[][] queryKeyBytes = new byte[DEFAULT_QUERY_KEYS.length][];
        for (int q = 0; q < DEFAULT_QUERY_KEYS.length; q++) {
            queryKeyBytes[q] = LongCodec.toBytes(DEFAULT_QUERY_KEYS[q]);
        }
        long cellIdx = 0L;
        for (double theta : thetaValues) {
            long universe = 10_000L;
            byte[][] stream = new byte[(int) streamLength][];
            FrequencyOracle oracle = new FrequencyOracle();
            long e0 = System.nanoTime();
            Iterator<byte[]> it = new ZipfianStream(baseSeed ^ Double.doubleToLongBits(theta), universe, theta).keys(streamLength);
            for (int i = 0; i < streamLength; i++) {
                byte[] k = it.next();
                stream[i] = k;
                oracle.add(k);
            }
            double exactNs = Math.max(0.0, System.nanoTime() - e0);
            long exactBytes = oracle.sizeInBytes();

            for (double eps : epsValues) {
                for (double delta : deltaValues) {
                    CmsDimensions dim = CmsDimensions.of(eps, delta);
                    double bound = eps * streamLength;
                    for (int t = 0; t < trials; t++) {
                        long seed = HllSweep.mixSeed(baseSeed, cellIdx, t);
                        CountMinSketch cms = new CountMinSketch(dim, new Murmur3_128(seed), 0);

                        long t0 = System.nanoTime();
                        for (byte[] k : stream) {
                            cms.add(k);
                        }
                        double sketchNs = Math.max(0.0, System.nanoTime() - t0);

                        for (int q = 0; q < DEFAULT_QUERY_KEYS.length; q++) {
                            long keyId = DEFAULT_QUERY_KEYS[q];
                            byte[] kBytes = queryKeyBytes[q];
                            long overcount = cms.estimateCount(kBytes) - oracle.count(kBytes);
                            String config =
                                    "eps=" + eps + ";delta=" + delta + ";theta=" + theta + ";key=" + keyId;
                            out.writeResult(
                                    new TrialResult(
                                            name(),
                                            config,
                                            seed,
                                            t,
                                            bound,
                                            overcount,
                                            Double.NaN,
                                            cms.sizeInBytes(),
                                            exactBytes,
                                            streamLength,
                                            sketchNs,
                                            exactNs));
                        }
                    }
                    cellIdx++;
                }
            }
        }
    }
}

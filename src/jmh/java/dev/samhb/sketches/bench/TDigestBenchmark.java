package dev.samhb.sketches.bench;

import dev.samhb.sketches.tdigest.MergingDigest;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/** Throughput benchmark for MergingDigest ingestion across compression levels. */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class TDigestBenchmark {
    private static final int SAMPLE_COUNT = 1 << 16;

    @Param({"50", "100", "200"})
    public double compression;

    private MergingDigest digest;
    private double[] values;

    @Setup(Level.Trial)
    public void initValues() {
        values = new double[SAMPLE_COUNT];
        Random rng = new Random(123L);
        for (int i = 0; i < SAMPLE_COUNT; i++) {
            values[i] = rng.nextGaussian();
        }
    }

    @Setup(Level.Invocation)
    public void resetDigest() {
        digest = new MergingDigest(compression);
    }

    @Benchmark
    @OperationsPerInvocation(SAMPLE_COUNT)
    public void add(Blackhole bh) {
        MergingDigest d = digest;
        double[] vals = values;
        for (int i = 0; i < SAMPLE_COUNT; i++) {
            d.add(vals[i]);
        }
        bh.consume(d);
    }
}

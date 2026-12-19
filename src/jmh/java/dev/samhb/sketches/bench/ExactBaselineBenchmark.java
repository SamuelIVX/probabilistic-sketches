package dev.samhb.sketches.bench;

import dev.samhb.sketches.oracle.CardinalityOracle;
import dev.samhb.sketches.oracle.FrequencyOracle;
import dev.samhb.sketches.oracle.QuantileOracle;
import dev.samhb.sketches.streams.UniformStream;
import dev.samhb.sketches.streams.ZipfianStream;
import java.util.Iterator;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;

/** Apples-to-apples exact baseline throughput benchmark using the Spec 01 oracles. */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class ExactBaselineBenchmark {
    private static final int KEY_COUNT = 1 << 16;

    private CardinalityOracle cardinalityOracle;
    private FrequencyOracle frequencyOracle;
    private byte[][] keys;
    private byte[][] frequencyKeys;
    private int cursor;

    /** Per-invocation exact-quantile fixture so heap stays bounded at KEY_COUNT samples. */
    @State(Scope.Thread)
    public static class QuantileState {
        QuantileOracle oracle;
        double[] values;

        @Setup(Level.Trial)
        public void initValues() {
            values = new double[KEY_COUNT];
            Random rng = new Random(123L);
            for (int i = 0; i < KEY_COUNT; i++) {
                values[i] = rng.nextGaussian();
            }
        }

        @Setup(Level.Invocation)
        public void resetOracle() {
            oracle = new QuantileOracle();
        }
    }

    @Setup(Level.Iteration)
    public void setup() {
        cardinalityOracle = new CardinalityOracle();
        frequencyOracle = new FrequencyOracle();
        keys = new byte[KEY_COUNT][];
        frequencyKeys = new byte[KEY_COUNT][];
        Iterator<byte[]> it = new UniformStream(42L, 1L << 24).keys(KEY_COUNT);
        Iterator<byte[]> freqIt = new ZipfianStream(99L, 10_000L, 1.0).keys(KEY_COUNT);
        for (int i = 0; i < KEY_COUNT; i++) {
            keys[i] = it.next();
            frequencyKeys[i] = freqIt.next();
        }
        cursor = 0;
    }

    @Benchmark
    public void cardinalityAdd(Blackhole bh) {
        cardinalityOracle.add(keys[(cursor++) & (KEY_COUNT - 1)]);
        bh.consume(cardinalityOracle);
    }

    @Benchmark
    public void frequencyAdd(Blackhole bh) {
        frequencyOracle.add(frequencyKeys[(cursor++) & (KEY_COUNT - 1)]);
        bh.consume(frequencyOracle);
    }

    @Benchmark
    @OperationsPerInvocation(KEY_COUNT)
    public void quantileAdd(QuantileState state, Blackhole bh) {
        QuantileOracle oracle = state.oracle;
        double[] vals = state.values;
        for (int i = 0; i < KEY_COUNT; i++) {
            oracle.add(vals[i]);
        }
        bh.consume(oracle);
    }
}

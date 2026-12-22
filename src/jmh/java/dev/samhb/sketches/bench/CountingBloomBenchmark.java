package dev.samhb.sketches.bench;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.cuckoo.CountingBloomFilter;
import dev.samhb.sketches.hashing.Murmur3_128;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/**
 * Throughput benchmark for {@link CountingBloomFilter}. {@code add} inserts a bounded batch of
 * {@value #BATCH_SIZE} distinct keys into a fresh filter per invocation so 8-bit counters never
 * overflow at {@code 255}.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class CountingBloomBenchmark {
    private static final long CAPACITY = 1 << 14;
    private static final int BATCH_SIZE = 1 << 13;
    private static final int PROBE_COUNT = 1 << 14;

    private CountingBloomFilter lookupFilter;
    private byte[][] probes;
    private int cursor;

    /** Per-invocation fresh filter for bounded {@link #add} batching. */
    @State(Scope.Thread)
    public static class AddState {
        CountingBloomFilter filter;
        byte[][] insertKeys;

        @Setup(Level.Trial)
        public void initKeys() {
            insertKeys = new byte[BATCH_SIZE][];
            for (int i = 0; i < BATCH_SIZE; i++) {
                insertKeys[i] = LongCodec.toBytes(i);
            }
        }

        @Setup(Level.Invocation)
        public void resetFilter() {
            filter = new CountingBloomFilter(CAPACITY, 0.01, new Murmur3_128(11L));
        }
    }

    @Setup(Level.Iteration)
    public void setup() {
        lookupFilter = new CountingBloomFilter(CAPACITY, 0.01, new Murmur3_128(11L));
        long target = CAPACITY / 2L;
        for (long i = 0; i < target; i++) {
            lookupFilter.add(LongCodec.toBytes(i));
        }
        probes = new byte[PROBE_COUNT][];
        for (int i = 0; i < PROBE_COUNT; i++) {
            probes[i] = LongCodec.toBytes((i & 1) == 0 ? i % target : 10_000_000L + i);
        }
        cursor = 0;
    }

    @Benchmark
    public void mightContain(Blackhole bh) {
        bh.consume(lookupFilter.mightContain(probes[(cursor++) & (PROBE_COUNT - 1)]));
    }

    @Benchmark
    @OperationsPerInvocation(BATCH_SIZE)
    public void add(AddState state, Blackhole bh) {
        CountingBloomFilter f = state.filter;
        byte[][] keys = state.insertKeys;
        for (int i = 0; i < BATCH_SIZE; i++) {
            f.add(keys[i]);
        }
        bh.consume(f);
    }
}

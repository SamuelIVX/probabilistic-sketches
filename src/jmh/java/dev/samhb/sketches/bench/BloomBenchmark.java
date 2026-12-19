package dev.samhb.sketches.bench;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.cuckoo.BloomFilter;
import dev.samhb.sketches.hashing.Murmur3_128;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/** Throughput benchmark for the Bloom filter baseline on the same workload as {@link CuckooBenchmark}. */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class BloomBenchmark {
    private static final long CAPACITY = 1 << 14;
    private static final int PROBE_COUNT = 1 << 14;

    private BloomFilter filter;
    private byte[][] probes;
    private byte[][] insertKeys;
    private int cursor;

    @Setup(Level.Iteration)
    public void setup() {
        filter = new BloomFilter(CAPACITY, 0.01, new Murmur3_128(11L));
        long target = CAPACITY / 2L;
        for (long i = 0; i < target; i++) {
            filter.add(LongCodec.toBytes(i));
        }
        probes = new byte[PROBE_COUNT][];
        insertKeys = new byte[PROBE_COUNT][];
        for (int i = 0; i < PROBE_COUNT; i++) {
            probes[i] = LongCodec.toBytes((i & 1) == 0 ? i % target : 10_000_000L + i);
            insertKeys[i] = LongCodec.toBytes(target + i);
        }
        cursor = 0;
    }

    @Benchmark
    public void mightContain(Blackhole bh) {
        bh.consume(filter.mightContain(probes[(cursor++) & (PROBE_COUNT - 1)]));
    }

    @Benchmark
    public void add(Blackhole bh) {
        filter.add(insertKeys[(cursor++) & (PROBE_COUNT - 1)]);
        bh.consume(filter);
    }
}

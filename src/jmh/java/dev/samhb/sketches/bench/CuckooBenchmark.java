package dev.samhb.sketches.bench;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.cuckoo.CuckooFilter;
import dev.samhb.sketches.cuckoo.CuckooParams;
import dev.samhb.sketches.hashing.Murmur3_128;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;

/** Throughput benchmark for Cuckoo filter lookup and insertion at target load factors. */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class CuckooBenchmark {
    private static final long CAPACITY = 1 << 14;
    private static final int PROBE_COUNT = 1 << 14;

    @Param({"0.5", "0.9"})
    public double loadFactor;

    private CuckooFilter lookupFilter;
    private CuckooFilter insertFilter;
    private byte[][] probes;
    private long nextInsert;
    private int cursor;

    @Setup(Level.Iteration)
    public void setup() {
        CuckooParams params = new CuckooParams(12, 4);
        lookupFilter = new CuckooFilter(CAPACITY, params, new Murmur3_128(11L), 1L);
        insertFilter = new CuckooFilter(CAPACITY, params, new Murmur3_128(11L), 2L);
        long target = (long) (CAPACITY * loadFactor);
        for (long i = 0; i < target; i++) {
            byte[] k = LongCodec.toBytes(i);
            lookupFilter.add(k);
            insertFilter.add(k);
        }
        nextInsert = target;
        probes = new byte[PROBE_COUNT][];
        for (int i = 0; i < PROBE_COUNT; i++) {
            probes[i] = LongCodec.toBytes((i & 1) == 0 ? i % Math.max(1L, target) : 10_000_000L + i);
        }
        cursor = 0;
    }

    @Benchmark
    public void mightContain(Blackhole bh) {
        bh.consume(lookupFilter.mightContain(probes[(cursor++) & (PROBE_COUNT - 1)]));
    }

    @Benchmark
    public void add(Blackhole bh) {
        try {
            insertFilter.add(LongCodec.toBytes(nextInsert++));
        } catch (CuckooFilter.InsertionFailure ignored) {
            setup();
        }
        bh.consume(insertFilter);
    }
}

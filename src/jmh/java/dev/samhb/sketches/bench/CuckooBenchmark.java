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
    private byte[][] probes;
    private int cursor;

    /** Separate per-invocation state so insertion stays at the selected load factor. */
    @State(Scope.Thread)
    public static class InsertState {
        @Param({"0.5", "0.9"})
        public double loadFactor;

        CuckooFilter filter;
        byte[][] insertKeys;
        int insertCursor;
        byte[] lastInsertedKey;
        boolean lastInserted;

        @Setup(Level.Iteration)
        public void setup() {
            CuckooParams params = new CuckooParams(12, 4);
            filter = new CuckooFilter(CAPACITY, params, new Murmur3_128(11L), 2L);
            long target = (long) (CAPACITY * loadFactor);
            for (long i = 0; i < target; i++) {
                filter.add(LongCodec.toBytes(i));
            }
            insertKeys = new byte[PROBE_COUNT][];
            for (int i = 0; i < PROBE_COUNT; i++) {
                insertKeys[i] = LongCodec.toBytes(target + i);
            }
            insertCursor = 0;
            lastInsertedKey = null;
            lastInserted = false;
        }

        @TearDown(Level.Invocation)
        public void tearDownInvocation() {
            if (lastInserted) {
                filter.delete(lastInsertedKey);
                lastInsertedKey = null;
                lastInserted = false;
            }
        }
    }

    @Setup(Level.Iteration)
    public void setup() {
        CuckooParams params = new CuckooParams(12, 4);
        lookupFilter = new CuckooFilter(CAPACITY, params, new Murmur3_128(11L), 1L);
        long target = (long) (CAPACITY * loadFactor);
        for (long i = 0; i < target; i++) {
            lookupFilter.add(LongCodec.toBytes(i));
        }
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
    public void add(InsertState state, Blackhole bh) {
        byte[] key = state.insertKeys[(state.insertCursor++) & (PROBE_COUNT - 1)];
        state.lastInsertedKey = key;
        state.filter.add(key);
        state.lastInserted = true;
        bh.consume(state.filter);
    }
}

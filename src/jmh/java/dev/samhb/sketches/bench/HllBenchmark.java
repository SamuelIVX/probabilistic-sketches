package dev.samhb.sketches.bench;

import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.hll.HyperLogLog;
import dev.samhb.sketches.streams.UniformStream;
import java.util.Iterator;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/** Throughput benchmark comparing HyperLogLog BYTE and 6-bit PACKED register backends. */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class HllBenchmark {
    private static final int KEY_COUNT = 1 << 16;

    @Param({"12", "14"})
    public int p;

    @Param({"BYTE", "PACKED"})
    public String backend;

    private HyperLogLog sketch;
    private byte[][] keys;
    private int cursor;

    @Setup(Level.Iteration)
    public void setup() {
        sketch = HyperLogLog.of(p, backend, new Murmur3_128(0L));
        keys = new byte[KEY_COUNT][];
        Iterator<byte[]> it = new UniformStream(42L, 1L << 24).keys(KEY_COUNT);
        for (int i = 0; i < KEY_COUNT; i++) {
            keys[i] = it.next();
        }
        cursor = 0;
    }

    @Benchmark
    public void add(Blackhole bh) {
        sketch.add(keys[(cursor++) & (KEY_COUNT - 1)]);
        bh.consume(sketch);
    }
}

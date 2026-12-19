package dev.samhb.sketches.bench;

import dev.samhb.sketches.cms.CmsDimensions;
import dev.samhb.sketches.cms.ConservativeCountMin;
import dev.samhb.sketches.cms.CountMinSketch;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.streams.ZipfianStream;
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

/** Throughput benchmark comparing Count-Min Sketch LONG/INT backends and plain/conservative update. */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class CmsBenchmark {
    private static final int KEY_COUNT = 1 << 16;

    @Param({"LONG", "INT"})
    public String backend;

    @Param({"PLAIN", "CONSERVATIVE"})
    public String variant;

    private CountMinSketch sketch;
    private byte[][] keys;
    private int cursor;

    @Setup(Level.Iteration)
    public void setup() {
        CmsDimensions dim = CmsDimensions.of(0.01, 0.01);
        Murmur3_128 hasher = new Murmur3_128(7L);
        sketch =
                "CONSERVATIVE".equals(variant)
                        ? ConservativeCountMin.of(dim, hasher, 0, backend)
                        : CountMinSketch.of(dim, hasher, 0, backend);
        keys = new byte[KEY_COUNT][];
        Iterator<byte[]> it = new ZipfianStream(99L, 10_000L, 1.0).keys(KEY_COUNT);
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

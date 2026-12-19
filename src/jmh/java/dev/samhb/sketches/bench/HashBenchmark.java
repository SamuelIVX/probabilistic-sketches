package dev.samhb.sketches.bench;

import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.hashing.XxHash64;
import dev.samhb.sketches.streams.UniformStream;
import java.util.Iterator;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;

/** Throughput benchmark comparing Murmur3_128, XxHash64, and Long.hashCode(). */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class HashBenchmark {
    private static final int KEY_COUNT = 1 << 16;

    @Param({"MURMUR3", "XXHASH64", "OBJECT_HASHCODE"})
    public String algorithm;

    private Hasher hasher;
    private byte[][] keys;
    private int cursor;

    @Setup(Level.Iteration)
    public void setup() {
        hasher =
                switch (algorithm) {
                    case "MURMUR3" -> new Murmur3_128(0L);
                    case "XXHASH64" -> new XxHash64(0L);
                    default ->
                            new Hasher() {
                                @Override
                                public long hash64(byte[] data, int off, int len) {
                                    long v = 0L;
                                    for (int i = 0; i < len; i++) {
                                        v = (v << 8) | (data[off + i] & 0xFFL);
                                    }
                                    return Long.hashCode(v);
                                }

                                @Override
                                public long[] hash128(byte[] data, int off, int len) {
                                    return new long[] {hash64(data, off, len), 0L};
                                }

                                @Override
                                public Hasher reseed(long seed) {
                                    return this;
                                }
                            };
                };
        keys = new byte[KEY_COUNT][];
        Iterator<byte[]> it = new UniformStream(42L, 1L << 24).keys(KEY_COUNT);
        for (int i = 0; i < KEY_COUNT; i++) {
            keys[i] = it.next();
        }
        cursor = 0;
    }

    @Benchmark
    public void hash64(Blackhole bh) {
        byte[] k = keys[(cursor++) & (KEY_COUNT - 1)];
        bh.consume(hasher.hash64(k, 0, k.length));
    }
}

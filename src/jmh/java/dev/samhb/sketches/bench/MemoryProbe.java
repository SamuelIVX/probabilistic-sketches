package dev.samhb.sketches.bench;

import dev.samhb.sketches.cms.CmsDimensions;
import dev.samhb.sketches.cms.CountMinSketch;
import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.cuckoo.BloomFilter;
import dev.samhb.sketches.cuckoo.CountingBloomFilter;
import dev.samhb.sketches.cuckoo.CuckooFilter;
import dev.samhb.sketches.cuckoo.CuckooParams;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.hll.HyperLogLog;
import dev.samhb.sketches.oracle.CardinalityOracle;
import dev.samhb.sketches.oracle.FrequencyOracle;
import dev.samhb.sketches.oracle.QuantileOracle;
import dev.samhb.sketches.streams.UniformStream;
import dev.samhb.sketches.streams.ZipfianStream;
import dev.samhb.sketches.tdigest.MergingDigest;
import dev.samhb.sketches.tdigest.ScaleFunction;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.openjdk.jol.info.GraphLayout;

/** Fixed-workload retained-size probe comparing sketch footprints against exact oracles. */
public final class MemoryProbe {
    public static final int DEFAULT_ITEMS = 1 << 14;

    public record MemoryRow(
            String sketch,
            String config,
            int items,
            long sketchSizeBytes,
            long sketchRetainedBytes,
            long exactRetainedBytes,
            double ratioVsExact) {}

    private MemoryProbe() {}

    public static void main(String[] args) throws IOException {
        Path out = args.length > 0 ? Path.of(args[0]) : Path.of("results", "memory.csv");
        int items = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_ITEMS;
        List<MemoryRow> rows = measure(items);
        writeCsv(out, rows);
        System.out.println("Wrote " + rows.size() + " rows to " + out);
    }

    public static List<MemoryRow> measure(int items) {
        if (items <= 0) {
            throw new IllegalArgumentException("items must be positive: " + items);
        }
        List<MemoryRow> rows = new ArrayList<>();

        // Cardinality workload (shared by HLL and Cuckoo)
        CardinalityOracle cardOracle = new CardinalityOracle();
        HyperLogLog hllByte12 = HyperLogLog.of(12, "BYTE", new Murmur3_128(0L));
        HyperLogLog hllPacked12 = HyperLogLog.of(12, "PACKED", new Murmur3_128(0L));
        HyperLogLog hllByte14 = HyperLogLog.of(14, "BYTE", new Murmur3_128(0L));
        HyperLogLog hllPacked14 = HyperLogLog.of(14, "PACKED", new Murmur3_128(0L));
        CuckooFilter cuckoo =
                new CuckooFilter(Math.max(1L, items * 2L), new CuckooParams(12, 4), new Murmur3_128(11L), 1L);
        BloomFilter bloom = new BloomFilter(items, 0.01, new Murmur3_128(11L));
        CountingBloomFilter countingBloom =
                new CountingBloomFilter(items, 0.01, new Murmur3_128(11L));

        Iterator<byte[]> uniformIt = new UniformStream(42L, 1L << 24).keys(items);
        for (int i = 0; i < items; i++) {
            byte[] key = uniformIt.next();
            byte[] seq = LongCodec.toBytes(i);
            cardOracle.add(key);
            hllByte12.add(key);
            hllPacked12.add(key);
            hllByte14.add(key);
            hllPacked14.add(key);
            cuckoo.add(seq);
            bloom.add(seq);
            countingBloom.add(seq);
        }
        long cardExact = retainedBytes(cardOracle);
        rows.add(row("hll", "p=12,BYTE", items, hllByte12.sizeInBytes(), retainedBytes(hllByte12), cardExact));
        rows.add(row("hll", "p=12,PACKED", items, hllPacked12.sizeInBytes(), retainedBytes(hllPacked12), cardExact));
        rows.add(row("hll", "p=14,BYTE", items, hllByte14.sizeInBytes(), retainedBytes(hllByte14), cardExact));
        rows.add(row("hll", "p=14,PACKED", items, hllPacked14.sizeInBytes(), retainedBytes(hllPacked14), cardExact));
        rows.add(row("cuckoo", "f=12,b=4", items, cuckoo.sizeInBytes(), retainedBytes(cuckoo), cardExact));
        rows.add(row("bloom", "fp=0.01", items, bloom.sizeInBytes(), retainedBytes(bloom), cardExact));
        rows.add(row("counting_bloom", "fp=0.01", items, countingBloom.sizeInBytes(), retainedBytes(countingBloom), cardExact));

        // Frequency workload (Zipfian, matching CmsBenchmark)
        FrequencyOracle freqOracle = new FrequencyOracle();
        CmsDimensions dim = CmsDimensions.of(0.01, 0.01);
        CountMinSketch cmsLong = CountMinSketch.of(dim, new Murmur3_128(7L), 0, "LONG");
        CountMinSketch cmsInt = CountMinSketch.of(dim, new Murmur3_128(7L), 0, "INT");
        Iterator<byte[]> zipfIt = new ZipfianStream(99L, 10_000L, 1.0).keys(items);
        for (int i = 0; i < items; i++) {
            byte[] key = zipfIt.next();
            freqOracle.add(key);
            cmsLong.add(key);
            cmsInt.add(key);
        }
        long freqExact = retainedBytes(freqOracle);
        rows.add(row("cms", "eps=0.01,delta=0.01,LONG", items, cmsLong.sizeInBytes(), retainedBytes(cmsLong), freqExact));
        rows.add(row("cms", "eps=0.01,delta=0.01,INT", items, cmsInt.sizeInBytes(), retainedBytes(cmsInt), freqExact));

        // Quantile workload (Gaussian, matching TDigestBenchmark)
        QuantileOracle quantOracle = new QuantileOracle();
        MergingDigest td50 = new MergingDigest(50.0, ScaleFunction.K1);
        MergingDigest td100 = new MergingDigest(100.0, ScaleFunction.K1);
        MergingDigest td200 = new MergingDigest(200.0, ScaleFunction.K1);
        Random rng = new Random(123L);
        for (int i = 0; i < items; i++) {
            double v = rng.nextGaussian();
            quantOracle.add(v);
            td50.add(v);
            td100.add(v);
            td200.add(v);
        }
        long quantExact = retainedBytes(quantOracle);
        rows.add(row("tdigest", "compression=50", items, td50.sizeInBytes(), retainedBytes(td50), quantExact));
        rows.add(row("tdigest", "compression=100", items, td100.sizeInBytes(), retainedBytes(td100), quantExact));
        rows.add(row("tdigest", "compression=200", items, td200.sizeInBytes(), retainedBytes(td200), quantExact));

        return rows;
    }

    public static void writeCsv(Path path, List<MemoryRow> rows) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("sketch,config,items,sketch_size_bytes,sketch_retained_bytes,exact_retained_bytes,ratio_vs_exact\n");
        for (MemoryRow r : rows) {
            sb.append(r.sketch())
                    .append(',')
                    .append('"')
                    .append(r.config())
                    .append('"')
                    .append(',')
                    .append(r.items())
                    .append(',')
                    .append(r.sketchSizeBytes())
                    .append(',')
                    .append(r.sketchRetainedBytes())
                    .append(',')
                    .append(r.exactRetainedBytes())
                    .append(',')
                    .append(String.format(Locale.ROOT, "%.6f", r.ratioVsExact()))
                    .append('\n');
        }
        Files.writeString(path, sb.toString(), StandardCharsets.UTF_8);
    }

    private static MemoryRow row(
            String sketch, String config, int items, long sketchSizeBytes, long sketchRetained, long exactRetained) {
        double ratio = exactRetained == 0L ? Double.NaN : (double) sketchSizeBytes / exactRetained;
        return new MemoryRow(sketch, config, items, sketchSizeBytes, sketchRetained, exactRetained, ratio);
    }

    private static long retainedBytes(Object root) {
        return GraphLayout.parseInstance(root).totalSize();
    }
}

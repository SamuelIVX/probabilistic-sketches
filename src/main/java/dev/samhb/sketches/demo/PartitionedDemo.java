package dev.samhb.sketches.demo;

import dev.samhb.sketches.cms.CmsDimensions;
import dev.samhb.sketches.cms.CountMinSketch;
import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.core.SketchIO;
import dev.samhb.sketches.cuckoo.BloomFilter;
import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.hll.HyperLogLog;
import dev.samhb.sketches.oracle.CardinalityOracle;
import dev.samhb.sketches.oracle.FrequencyOracle;
import dev.samhb.sketches.oracle.QuantileOracle;
import dev.samhb.sketches.tdigest.MergingDigest;
import dev.samhb.sketches.tdigest.ScaleFunction;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;

/**
 * Local multi-worker partitioned aggregation demo: each worker owns thread-confined sketches,
 * serializes them with {@link SketchIO}, and the aggregator deserializes and merges them against
 * exact reference oracles.
 */
public final class PartitionedDemo {
    private static final int HLL_P = 12;
    private static final CmsDimensions CMS_DIM = CmsDimensions.of(0.01, 0.01);
    private static final double DIGEST_COMPRESSION = 100.0;

    /** Summary metrics comparing merged serialized worker sketches to exact oracles. */
    public record Report(
            long exactCardinality,
            double hllEstimate,
            long maxFreqUndercount,
            double exactP99,
            double digestP99,
            double digestTotalWeight,
            int bloomFalseNegatives,
            long serializedBytesTotal) {}

    private PartitionedDemo() {}

    /** Runs the partitioned aggregation pipeline and returns summary accuracy/size metrics. */
    public static Report run(int partitions, int itemsPerPartition, long seed) throws IOException {
        if (partitions <= 0 || itemsPerPartition <= 0) {
            throw new IllegalArgumentException("partitions and itemsPerPartition must be positive");
        }
        Hasher sharedHasher = new Murmur3_128(seed);
        long totalItems = (long) partitions * itemsPerPartition;

        CardinalityOracle exactCard = new CardinalityOracle();
        FrequencyOracle exactFreq = new FrequencyOracle();
        QuantileOracle exactQuant = new QuantileOracle();

        HyperLogLog mergedHll = new HyperLogLog(HLL_P, sharedHasher);
        CountMinSketch mergedCms = new CountMinSketch(CMS_DIM, sharedHasher, 0);
        MergingDigest mergedDigest = new MergingDigest(DIGEST_COMPRESSION, ScaleFunction.K1);
        BloomFilter mergedBloom = new BloomFilter(Math.max(16L, totalItems), 0.01, sharedHasher);

        long serializedBytes = 0L;
        byte[] keyBuf = new byte[Long.BYTES];
        for (int w = 0; w < partitions; w++) {
            Random rng = new Random(seed + w * 31L);
            HyperLogLog workerHll = new HyperLogLog(HLL_P, sharedHasher);
            CountMinSketch workerCms = new CountMinSketch(CMS_DIM, sharedHasher, 0);
            MergingDigest workerDigest = new MergingDigest(DIGEST_COMPRESSION, ScaleFunction.K1);
            BloomFilter workerBloom = new BloomFilter(Math.max(16L, totalItems), 0.01, sharedHasher);

            for (int i = 0; i < itemsPerPartition; i++) {
                long key = rng.nextInt((int) Math.max(10L, itemsPerPartition / 2L));
                double value = rng.nextGaussian();
                LongCodec.writeBytes(key, keyBuf);

                workerHll.add(keyBuf);
                workerCms.add(keyBuf);
                workerDigest.add(value);
                workerBloom.add(keyBuf);

                exactCard.add(keyBuf);
                exactFreq.add(keyBuf);
                exactQuant.add(value);
            }

            byte[] hllBytes = encode(out -> SketchIO.writeHll(workerHll, out));
            byte[] cmsBytes = encode(out -> SketchIO.writeCms(workerCms, out));
            byte[] tdBytes = encode(out -> SketchIO.writeTDigest(workerDigest, out));
            byte[] bloomBytes = encode(out -> SketchIO.writeBloom(workerBloom, out));
            serializedBytes += hllBytes.length + cmsBytes.length + tdBytes.length + bloomBytes.length;

            mergedHll.merge(SketchIO.readHll(new ByteArrayInputStream(hllBytes), sharedHasher));
            mergedCms.merge(SketchIO.readCms(new ByteArrayInputStream(cmsBytes), sharedHasher));
            mergedDigest.merge(SketchIO.readTDigest(new ByteArrayInputStream(tdBytes)));
            mergedBloom.merge(SketchIO.readBloom(new ByteArrayInputStream(bloomBytes), sharedHasher));
        }

        long maxUndercount = 0L;
        int bloomFn = 0;
        long maxKey = Math.max(10L, itemsPerPartition / 2L);
        for (long k = 0; k < maxKey; k++) {
            LongCodec.writeBytes(k, keyBuf);
            long truth = exactFreq.count(keyBuf);
            if (truth > 0L) {
                long est = mergedCms.estimateCount(keyBuf);
                if (est < truth) {
                    maxUndercount = Math.max(maxUndercount, truth - est);
                }
                if (!mergedBloom.mightContain(keyBuf)) {
                    bloomFn++;
                }
            }
        }

        return new Report(
                exactCard.distinctCount(),
                mergedHll.estimateCardinality(),
                maxUndercount,
                exactQuant.quantile(0.99),
                mergedDigest.quantile(0.99),
                mergedDigest.totalWeight(),
                bloomFn,
                serializedBytes);
    }

    @FunctionalInterface
    private interface Writer {
        void write(ByteArrayOutputStream out) throws IOException;
    }

    private static byte[] encode(Writer writer) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writer.write(out);
        return out.toByteArray();
    }

    /** Runs the default 4-partition demo and prints accuracy/size metrics. */
    public static void main(String[] args) throws IOException {
        Report r = run(4, 4_000, 42L);
        System.out.printf(
                "HLL: exact=%d est=%.1f | CMS maxUndercount=%d | t-digest p99: exact=%.4f est=%.4f (weight=%.0f) | Bloom FN=%d | serialized=%d B%n",
                r.exactCardinality(),
                r.hllEstimate(),
                r.maxFreqUndercount(),
                r.exactP99(),
                r.digestP99(),
                r.digestTotalWeight(),
                r.bloomFalseNegatives(),
                r.serializedBytesTotal());
    }
}

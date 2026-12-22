package dev.samhb.sketches.cms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.hashing.XxHash64;
import dev.samhb.sketches.oracle.FrequencyOracle;
import dev.samhb.sketches.streams.UniformStream;
import dev.samhb.sketches.streams.ZipfianStream;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CountMinSketchTest {
    @Test
    void dimensionsFromEpsilonDelta_wIsPow2CeilEOverEps_dIsCeilLnInvDelta() {
        CmsDimensions d1 = CmsDimensions.of(0.01, 0.01);
        // ceil(e / 0.01) = 272 -> next pow2 = 512; ceil(-ln(0.01)) = 5
        assertEquals(512, d1.width());
        assertEquals(5, d1.depth());

        // Exact power-of-two boundary check: epsilon = e / 64 -> ceil(64) = 64 -> width = 64 (not 128)
        CmsDimensions exactPow2 = CmsDimensions.of(Math.E / 64.0, 0.1);
        assertEquals(64, exactPow2.width());
        assertEquals(3, exactPow2.depth());

        // Tiny delta near Double.MIN_VALUE must not overflow 1.0/delta
        CmsDimensions tinyDelta = CmsDimensions.of(0.1, Double.MIN_VALUE);
        assertTrue(tinyDelta.depth() >= 744);
    }

    @Test
    void addIncrementsOneCounterPerRow_viaDoubleHashing_andUsesMask() {
        CmsDimensions dim = new CmsDimensions(16, 4);
        CountMinSketch cms = new CountMinSketch(dim, new Murmur3_128(1L), 5);
        byte[] key = LongCodec.toBytes(42L);
        cms.add(key);
        assertEquals(1L, cms.estimateCount(key));
        for (int row = 0; row < 4; row++) {
            long rowSum = 0L;
            for (int col = 0; col < 16; col++) {
                rowSum += cms.getCell(row, col);
            }
            assertEquals(1L, rowSum, "row " + row + " must have sum 1");
        }
    }

    @Test
    void estimateReturnsMinAcrossRows_andNeverUnderCounts() {
        CmsDimensions dim = CmsDimensions.of(0.05, 0.01);
        CountMinSketch cms = new CountMinSketch(dim, new Murmur3_128(7L), 10);
        FrequencyOracle oracle = new FrequencyOracle();

        Iterator<byte[]> it = new ZipfianStream(12L, 500L, 1.0).keys(10_000);
        while (it.hasNext()) {
            byte[] k = it.next();
            cms.add(k);
            oracle.add(k);
        }

        for (long i = 0; i < 500; i++) {
            byte[] k = LongCodec.toBytes(i);
            long est = cms.estimateCount(k);
            long truth = oracle.count(k);
            assertTrue(est >= truth, "under-count for key " + i + ": est=" + est + " truth=" + truth);
        }
    }

    @Test
    void cmsOvercountWithinEpsilonN_perKeyBinomialBound_zipfian() {
        double eps = 0.05;
        double delta = 0.05;
        int trials = 120;
        int n = 20_000;
        CmsDimensions dim = CmsDimensions.of(eps, delta);

        // Build fixed Zipfian stream and exact counts once
        byte[][] stream = new byte[n][];
        FrequencyOracle oracle = new FrequencyOracle();
        Iterator<byte[]> it = new ZipfianStream(42L, 1_000L, 1.0).keys(n);
        for (int i = 0; i < n; i++) {
            stream[i] = it.next();
            oracle.add(stream[i]);
        }

        long[] testKeys = {0L, 1L, 5L, 20L, 100L, 500L};
        int[] failures = new int[testKeys.length];
        double bound = eps * n;

        for (int t = 0; t < trials; t++) {
            CountMinSketch cms = new CountMinSketch(dim, new Murmur3_128(1000L + t), 0);
            for (byte[] k : stream) {
                cms.add(k);
            }
            for (int ki = 0; ki < testKeys.length; ki++) {
                byte[] k = LongCodec.toBytes(testKeys[ki]);
                long overcount = cms.estimateCount(k) - oracle.count(k);
                if (overcount > bound) {
                    failures[ki]++;
                }
            }
        }

        double maxFailRate = delta + 3.0 * Math.sqrt(delta * (1.0 - delta) / trials);
        for (int ki = 0; ki < testKeys.length; ki++) {
            double failRate = (double) failures[ki] / trials;
            assertTrue(
                    failRate <= maxFailRate,
                    "key=" + testKeys[ki] + " failRate=" + failRate + " max=" + maxFailRate);
        }
    }

    @Test
    void heavyHittersReturnsTopKByEstimate_andSizeIndependentOfDistinctKeys() {
        CmsDimensions dim = CmsDimensions.of(0.01, 0.01);
        CountMinSketch cms = new CountMinSketch(dim, new XxHash64(3L), 3);
        long initialBytes = cms.sizeInBytes();
        assertEquals(
                (long) dim.depth() * dim.width() * Long.BYTES
                        + 2L * Long.BYTES
                        + 3L * Integer.BYTES,
                initialBytes);

        for (int i = 0; i < 50; i++) cms.add(10L);
        for (int i = 0; i < 30; i++) cms.add(20L);
        for (int i = 0; i < 20; i++) cms.add(30L);
        for (int i = 0; i < 500; i++) cms.add(1000L + i);

        // Bounded by topK=3 entries of 8-byte keys (independent of 503 distinct keys)
        assertEquals(initialBytes + 3L * Long.BYTES, cms.sizeInBytes());
        List<Map.Entry<byte[], Long>> top = cms.heavyHitters();
        assertEquals(3, top.size());
        assertTrue(top.get(0).getValue() >= 50L);
        assertTrue(top.get(1).getValue() >= 30L);
        assertTrue(top.get(2).getValue() >= 20L);
    }

    @Test
    void intBackendEqualsLongBackend_sameStream_andFailsClosedOnOverflow() {
        CmsDimensions dim = CmsDimensions.of(0.05, 0.05);
        Hasher h = new Murmur3_128(9L);
        CountMinSketch longCms = CountMinSketch.of(dim, h, 5, "LONG");
        CountMinSketch intCms = CountMinSketch.of(dim, h, 5, "INT");
        long overheadBytes = 2L * Long.BYTES + 5L * Integer.BYTES;
        assertEquals((longCms.sizeInBytes() - overheadBytes) / 2L, intCms.sizeInBytes() - overheadBytes);

        Iterator<byte[]> it = new UniformStream(11L, 200L).keys(5_000);
        while (it.hasNext()) {
            byte[] k = it.next();
            longCms.add(k);
            intCms.add(k);
        }
        for (long i = 0; i < 200; i++) {
            assertEquals(longCms.estimateCount(LongCodec.toBytes(i)), intCms.estimateCount(LongCodec.toBytes(i)));
        }

        // Real INT overflow test: saturate a later row cell and assert fail-closed atomicity
        CountMinSketch overflowCms = CountMinSketch.of(new CmsDimensions(16, 4), h, 3, "INT");
        byte[] targetKey = LongCodec.toBytes(999L);
        long[] h128 = h.hash128(targetKey, 0, targetKey.length);
        int row3Col = (int) (h128[0] + 3L * (h128[1] | 1L)) & 15;
        overflowCms.setIntCellForTest(3, row3Col, Integer.MAX_VALUE);
        assertThrows(ArithmeticException.class, () -> overflowCms.add(targetKey));
        // Earlier rows must remain unmutated (0) and heavyHitters must remain empty
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 16; col++) {
                assertEquals(0L, overflowCms.getCell(row, col));
            }
        }
        assertTrue(overflowCms.heavyHitters().isEmpty());

        // Invalid params fail closed
        assertThrows(IllegalArgumentException.class, () -> CmsDimensions.of(0.0, 0.1));
        assertThrows(IllegalArgumentException.class, () -> CmsDimensions.of(1.0, 0.1));
        assertThrows(IllegalArgumentException.class, () -> CmsDimensions.of(1e-12, 0.1));
        assertThrows(IllegalArgumentException.class, () -> CmsDimensions.of(0.1, 0.0));
        assertThrows(IllegalArgumentException.class, () -> CmsDimensions.of(0.1, 1.0));
        assertThrows(IllegalArgumentException.class, () -> CountMinSketch.of(dim, h, -1, "INT"));
        assertThrows(IllegalArgumentException.class, () -> CountMinSketch.of(dim, h, 0, "SHORT"));
        assertThrows(NullPointerException.class, () -> longCms.add((byte[]) null));
        assertThrows(NullPointerException.class, () -> longCms.estimateCount(null));
    }

    @Test
    void mergeMatchesSinglePassUnion_acrossBackends_andFailsClosedOnOverflow() {
        CmsDimensions dim = CmsDimensions.of(0.05, 0.05);
        Hasher h = new Murmur3_128(21L);
        CountMinSketch union = CountMinSketch.of(dim, h, 0, "LONG");
        CountMinSketch a = CountMinSketch.of(dim, h, 0, "LONG");
        CountMinSketch b = CountMinSketch.of(dim, h, 0, "INT");

        for (long i = 0; i < 2_000; i++) {
            byte[] k = LongCodec.toBytes(i % 150);
            union.add(k);
            if ((i & 1) == 0) {
                a.add(k);
            } else {
                b.add(k);
            }
        }
        a.merge(b);
        for (long i = 0; i < 150; i++) {
            byte[] k = LongCodec.toBytes(i);
            assertEquals(union.estimateCount(k), a.estimateCount(k));
        }

        // Self-merge doubles counts
        byte[] probe = LongCodec.toBytes(7L);
        long before = b.estimateCount(probe);
        b.merge(b);
        assertEquals(before * 2L, b.estimateCount(probe));

        // Fail-closed INT overflow leaves target unmutated
        CountMinSketch target = CountMinSketch.of(new CmsDimensions(16, 4), h, 0, "INT");
        CountMinSketch src = CountMinSketch.of(new CmsDimensions(16, 4), h, 0, "INT");
        target.setIntCellForTest(0, 0, 10);
        src.setIntCellForTest(0, 0, 5);
        target.setIntCellForTest(3, 15, Integer.MAX_VALUE);
        src.setIntCellForTest(3, 15, 1);
        assertThrows(ArithmeticException.class, () -> target.merge(src));
        assertEquals(10L, target.getCell(0, 0));

        // Validation
        assertThrows(NullPointerException.class, () -> a.merge(null));
        CountMinSketch wrongDim = CountMinSketch.of(new CmsDimensions(16, 4), h, 0, "LONG");
        assertThrows(IllegalArgumentException.class, () -> a.merge(wrongDim));

        // C01: incompatible hash seed / algorithm rejected without mutation
        CountMinSketch diffSeed = CountMinSketch.of(dim, new Murmur3_128(99L), 0, "LONG");
        CountMinSketch diffAlgo = CountMinSketch.of(dim, new XxHash64(21L), 0, "LONG");
        assertThrows(IllegalArgumentException.class, () -> a.merge(diffSeed));
        assertThrows(IllegalArgumentException.class, () -> a.merge(diffAlgo));

        // C04: merge clears candidate heavy-hitters cache so stale counts are never exposed
        CountMinSketch dstTop = CountMinSketch.of(new CmsDimensions(16, 4), h, 3, "LONG");
        CountMinSketch srcTop = CountMinSketch.of(new CmsDimensions(16, 4), new Murmur3_128(21L), 3, "LONG");
        dstTop.add(1L);
        srcTop.add(2L);
        assertEquals(1, dstTop.heavyHitters().size());
        dstTop.merge(srcTop);
        assertTrue(dstTop.heavyHitters().isEmpty());

        // C03: LONG overflow in later row fails atomically without mutating earlier rows
        CountMinSketch longOverflow = CountMinSketch.of(new CmsDimensions(16, 4), h, 2, "LONG");
        byte[] targetKey = LongCodec.toBytes(333L);
        long[] h128 = h.hash128(targetKey, 0, targetKey.length);
        int row3Col = (int) (h128[0] + 3L * (h128[1] | 1L)) & 15;
        longOverflow.setLongCellForTest(3, row3Col, Long.MAX_VALUE);
        assertThrows(ArithmeticException.class, () -> longOverflow.add(targetKey));
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 16; col++) {
                assertEquals(0L, longOverflow.getCell(row, col));
            }
        }
        assertTrue(longOverflow.heavyHitters().isEmpty());

        // C12: CmsDimensions compact constructor rejects invalid dimensions directly
        assertThrows(IllegalArgumentException.class, () -> new CmsDimensions(0, 4));
        assertThrows(IllegalArgumentException.class, () -> new CmsDimensions(3, 4));
        assertThrows(IllegalArgumentException.class, () -> new CmsDimensions(16, 0));
    }
}

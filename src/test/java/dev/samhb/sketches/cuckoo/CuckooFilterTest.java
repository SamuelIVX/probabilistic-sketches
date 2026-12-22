package dev.samhb.sketches.cuckoo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CuckooFilterTest {
    @Test
    void fingerprintLengthFromTargetFpRate() {
        // b=4, eps=0.032 -> 2*4/(2^8 - 1) = 8/255 ≈ 0.03137 <= 0.032 -> f = 8
        CuckooParams p8 = CuckooParams.forFalsePositiveRate(0.032, 4);
        assertEquals(8, p8.fingerprintBits());
        assertEquals(4, p8.bucketSize());
        assertEquals(8.0 / 255.0, p8.predictedFpRate(), 1e-12);

        // Zero-excluded non-zero fingerprint count: eps=0.5, b=1 requires f=3 (2/7 <= 0.5 < 2/3)
        CuckooParams p3 = CuckooParams.forFalsePositiveRate(0.5, 1);
        assertEquals(3, p3.fingerprintBits());

        // Exact boundary near 31 bits (2 / (2^31 - 1) fits in f = 31)
        CuckooParams p31 = CuckooParams.forFalsePositiveRate(2.0 / ((1L << 31) - 1L), 1);
        assertEquals(31, p31.fingerprintBits());

        assertThrows(
                IllegalArgumentException.class,
                () -> CuckooParams.forFalsePositiveRate(Math.scalb(1.0, -31), 1));
        assertThrows(
                IllegalArgumentException.class, () -> CuckooParams.forFalsePositiveRate(0.0, 4));
        assertThrows(
                IllegalArgumentException.class, () -> CuckooParams.forFalsePositiveRate(1.0, 4));
        assertThrows(
                IllegalArgumentException.class, () -> CuckooParams.forFalsePositiveRate(0.01, 0));
    }

    @Test
    void insertPlacesInOneOfTwoCandidateBuckets_andEvictsOnCollision() {
        CuckooFilter filter = new CuckooFilter(1_000, new CuckooParams(12, 4), new Murmur3_128(1L), 7L);
        for (long i = 0; i < 900; i++) {
            filter.add(i);
        }
        for (long i = 0; i < 900; i++) {
            assertTrue(filter.mightContain(LongCodec.toBytes(i)), "missing key " + i);
        }
    }

    @Test
    void insertionFailureReportsLoadFactor_noCorruption_andRollbackPreservesAllInserted() {
        CuckooFilter filter = new CuckooFilter(64, new CuckooParams(12, 4), new Murmur3_128(9L), 13L);
        List<Long> insertedKeys = new ArrayList<>();
        CuckooFilter.InsertionFailure failure = null;
        for (long i = 0; i < 200; i++) {
            try {
                filter.add(i);
                insertedKeys.add(i);
            } catch (CuckooFilter.InsertionFailure e) {
                failure = e;
                break;
            }
        }
        assertTrue(failure != null, "expected InsertionFailure when overfilling small filter");
        assertEquals(filter.loadFactor(), failure.loadFactor(), 1e-12);
        // Zero false negatives for every successfully inserted key after rollback
        for (long k : insertedKeys) {
            assertTrue(filter.mightContain(LongCodec.toBytes(k)), "corrupted key after rollback: " + k);
        }
    }

    @Test
    void deleteRemovesOneFingerprint_othersIntact_andDecrementsLoadFactor() {
        CuckooFilter filter = new CuckooFilter(256, new CuckooParams(16, 4), new Murmur3_128(3L), 1L);
        assertFalse(filter.delete(LongCodec.toBytes(999L)));
        assertEquals(0.0, filter.loadFactor(), 1e-12);

        byte[] k = LongCodec.toBytes(42L);
        filter.add(k);
        filter.add(k);
        double loadWithTwo = filter.loadFactor();
        assertTrue(loadWithTwo > 0.0);

        assertTrue(filter.delete(k));
        assertTrue(filter.mightContain(k), "duplicate copy must remain");
        assertEquals(loadWithTwo / 2.0, filter.loadFactor(), 1e-12);

        assertTrue(filter.delete(k));
        assertEquals(0.0, filter.loadFactor(), 1e-12);
        assertFalse(filter.delete(k));
        assertEquals(0.0, filter.loadFactor(), 1e-12);
    }

    @Test
    void measuredFpRateMatchesLoadAwarePrediction_f8_f12_f16_b4() {
        int b = 4;
        long insertCount = 100_000L;
        long queryCount = 100_000L;
        int trials = 10;

        for (int f : new int[] {8, 12, 16}) {
            CuckooParams params = new CuckooParams(f, b);
            long totalFp = 0L;
            double totalLoad = 0.0;
            for (int t = 0; t < trials; t++) {
                CuckooFilter filter =
                        new CuckooFilter(insertCount + 10_000L, params, new Murmur3_128(100L + t), t);
                for (long i = 0; i < insertCount; i++) {
                    filter.add(i);
                }
                double alpha = filter.loadFactor();
                totalLoad += alpha;
                long trialFp = 0L;
                for (long i = 0; i < queryCount; i++) {
                    if (filter.mightContain(LongCodec.toBytes(10_000_000L + i))) {
                        trialFp++;
                    }
                }
                totalFp += trialFp;
            }
            double avgAlpha = totalLoad / trials;
            double measuredRate = (double) totalFp / ((double) trials * queryCount);
            double predictedRate = params.predictedFpRate(avgAlpha);
            double relErr = Math.abs(measuredRate - predictedRate) / predictedRate;
            assertTrue(
                    relErr <= 0.20,
                    "f=" + f + " measured=" + measuredRate + " predicted=" + predictedRate);
        }
    }

    @Test
    void achievesAtLeast90PercentLoadBeforeFailure_b4() {
        CuckooFilter filter = new CuckooFilter(16_384, new CuckooParams(12, 4), new Murmur3_128(17L), 5L);
        double failLoad = 0.0;
        for (long i = 0; i < 20_000; i++) {
            try {
                filter.add(i);
            } catch (CuckooFilter.InsertionFailure e) {
                failLoad = e.loadFactor();
                break;
            }
        }
        assertTrue(failLoad >= 0.90, "failLoad=" + failLoad);
    }

    @Test
    void alternateBucketIsXorReversible_andZeroFingerprintGuarded_andPow2Buckets() {
        Hasher hasher = new Murmur3_128(21L);
        CuckooFilter filter = new CuckooFilter(100, new CuckooParams(12, 4), hasher, 1L);
        // ceil(100 / 4) = 25 -> next pow2 = 32
        assertEquals(32, filter.bucketCount());

        for (int fp = 1; fp <= 100; fp++) {
            int i1 = (fp * 7) & (filter.bucketCount() - 1);
            int i2 = filter.alternateBucket(i1, fp);
            assertEquals(i1, filter.alternateBucket(i2, fp));
        }
        // fingerprintFromHash(0) must never return 0 (empty-slot sentinel)
        assertEquals(1, filter.fingerprintFromHash(0L));

        assertThrows(IllegalArgumentException.class, () -> new CuckooFilter(0, new CuckooParams(8, 4), hasher));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CuckooFilter(Long.MAX_VALUE, new CuckooParams(8, 4), hasher));
        assertThrows(
                IllegalArgumentException.class,
                () -> new FingerprintTable(1532540863, 859764727, 7));
        assertThrows(NullPointerException.class, () -> new CuckooFilter(16, null, hasher));
        assertThrows(NullPointerException.class, () -> new CuckooFilter(16, new CuckooParams(8, 4), null));
        assertThrows(NullPointerException.class, () -> filter.add((byte[]) null));
        assertThrows(NullPointerException.class, () -> filter.mightContain(null));
        assertThrows(NullPointerException.class, () -> filter.delete(null));
    }

    @Test
    void fingerprintTableCrossWordPacking_f12() {
        FingerprintTable table = new FingerprintTable(16, 4, 12);
        for (int bucket = 0; bucket < 16; bucket++) {
            for (int slot = 0; slot < 4; slot++) {
                int fp = ((bucket * 4 + slot) * 53 + 1) & 0xFFF;
                if (fp == 0) fp = 1;
                table.setSlot(bucket, slot, fp);
            }
        }
        for (int bucket = 0; bucket < 16; bucket++) {
            for (int slot = 0; slot < 4; slot++) {
                int expected = ((bucket * 4 + slot) * 53 + 1) & 0xFFF;
                if (expected == 0) expected = 1;
                assertEquals(expected, table.getSlot(bucket, slot));
            }
        }
    }

    @Test
    void deterministicEvictionSeedReproducesIdenticalFailureLoad() {
        double loadA = fillUntilFailure(42L);
        double loadB = fillUntilFailure(42L);
        assertEquals(loadA, loadB, 0.0);
    }

    @Test
    void sizeInBytesIncludesRetainedWorkspaceArrays() {
        CuckooFilter filter = new CuckooFilter(16, new CuckooParams(12, 4), new Murmur3_128(1L), 0L);
        FingerprintTable table = new FingerprintTable(filter.bucketCount(), 4, 12);
        long workspaceBytes = 2L * Long.BYTES + 3L * CuckooFilter.MAX_KICKS * Integer.BYTES;
        assertEquals(table.sizeInBytes() + workspaceBytes, filter.sizeInBytes());
    }

    private static double fillUntilFailure(long evictionSeed) {
        CuckooFilter filter =
                new CuckooFilter(512, new CuckooParams(8, 4), new Murmur3_128(11L), evictionSeed);
        for (long i = 0; i < 1_000; i++) {
            try {
                filter.add(i);
            } catch (CuckooFilter.InsertionFailure e) {
                return e.loadFactor();
            }
        }
        return filter.loadFactor();
    }
}

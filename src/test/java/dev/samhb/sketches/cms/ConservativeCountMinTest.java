package dev.samhb.sketches.cms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.oracle.FrequencyOracle;
import dev.samhb.sketches.streams.ZipfianStream;
import java.util.Iterator;
import org.junit.jupiter.api.Test;

class ConservativeCountMinTest {
    @Test
    void conservativeUpdateLowersMeanOvercount_vsPlainCms() {
        CmsDimensions dim = CmsDimensions.of(0.02, 0.01);
        Hasher h = new Murmur3_128(55L);
        CountMinSketch plain = new CountMinSketch(dim, h, 0);
        ConservativeCountMin conservative = new ConservativeCountMin(dim, h, 0);
        FrequencyOracle oracle = new FrequencyOracle();

        Iterator<byte[]> it = new ZipfianStream(77L, 2_000L, 1.0).keys(50_000);
        while (it.hasNext()) {
            byte[] k = it.next();
            plain.add(k);
            conservative.add(k);
            oracle.add(k);
        }

        double plainOvercountSum = 0.0;
        double conservativeOvercountSum = 0.0;
        for (long i = 0; i < 2_000L; i++) {
            byte[] k = LongCodec.toBytes(i);
            long truth = oracle.count(k);
            long plainEst = plain.estimateCount(k);
            long consEst = conservative.estimateCount(k);
            assertTrue(consEst >= truth, "conservative under-counted key " + i);
            plainOvercountSum += (plainEst - truth);
            conservativeOvercountSum += (consEst - truth);
        }
        assertTrue(
                conservativeOvercountSum <= plainOvercountSum,
                "conservative=" + conservativeOvercountSum + " plain=" + plainOvercountSum);
    }

    @Test
    void conservativeIntBackendMatchesLongBackend() {
        CmsDimensions dim = CmsDimensions.of(0.05, 0.05);
        Hasher h = new Murmur3_128(13L);
        ConservativeCountMin longCms = ConservativeCountMin.of(dim, h, 3, "LONG");
        ConservativeCountMin intCms = ConservativeCountMin.of(dim, h, 3, "INT");

        for (long i = 0; i < 1_000; i++) {
            long key = i % 50;
            longCms.add(key);
            intCms.add(key);
        }
        for (long i = 0; i < 50; i++) {
            assertEquals(
                    longCms.estimateCount(LongCodec.toBytes(i)),
                    intCms.estimateCount(LongCodec.toBytes(i)));
        }

        // Saturated non-minimum cell allows updates to smaller cells; saturated minimum rejects
        ConservativeCountMin overflowCms = ConservativeCountMin.of(new CmsDimensions(16, 4), h, 2, "INT");
        byte[] key = LongCodec.toBytes(77L);
        long[] h128 = h.hash128(key, 0, key.length);
        int col0 = (int) h128[0] & 15;
        int col3 = (int) (h128[0] + 3L * (h128[1] | 1L)) & 15;
        overflowCms.setIntCellForTest(3, col3, Integer.MAX_VALUE);
        overflowCms.add(key);
        assertEquals(1L, overflowCms.getCell(0, col0));
        assertEquals(Integer.MAX_VALUE, overflowCms.getCell(3, col3));

        for (int row = 0; row < 4; row++) {
            int col = (int) (h128[0] + (long) row * (h128[1] | 1L)) & 15;
            overflowCms.setIntCellForTest(row, col, Integer.MAX_VALUE);
        }
        org.junit.jupiter.api.Assertions.assertThrows(
                ArithmeticException.class, () -> overflowCms.add(key));

        // C03: LONG conservative overflow at Long.MAX_VALUE minimum fails closed
        ConservativeCountMin longOverflow =
                ConservativeCountMin.of(new CmsDimensions(16, 4), h, 0, "LONG");
        for (int row = 0; row < 4; row++) {
            int col = (int) (h128[0] + (long) row * (h128[1] | 1L)) & 15;
            longOverflow.setLongCellForTest(row, col, Long.MAX_VALUE);
        }
        org.junit.jupiter.api.Assertions.assertThrows(
                ArithmeticException.class, () -> longOverflow.add(key));
    }

    @Test
    void sizeInBytesIncludesRetainedScratchColsAndHashOut() {
        CmsDimensions dim = new CmsDimensions(16, 4);
        ConservativeCountMin cms = new ConservativeCountMin(dim, new Murmur3_128(1L), 0);
        long expected = (long) dim.depth() * dim.width() * Long.BYTES + 2L * Long.BYTES + (long) dim.depth() * Integer.BYTES;
        assertEquals(expected, cms.sizeInBytes());
    }
}

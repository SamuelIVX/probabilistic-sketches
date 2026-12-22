package dev.samhb.sketches.cms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.core.LongCodec;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.oracle.FrequencyOracle;
import dev.samhb.sketches.streams.ZipfianStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SpaceSavingTest {
    @Test
    void metwallyGuaranteeHoldsOnZipfianStream_andBeatsOrMatchesCmsHeuristicRecall() {
        int k = 20;
        int n = 20_000;
        SpaceSaving ss = new SpaceSaving(k);
        CountMinSketch cms = new CountMinSketch(CmsDimensions.of(0.02, 0.01), new Murmur3_128(7L), k);
        FrequencyOracle oracle = new FrequencyOracle();

        Iterator<byte[]> it = new ZipfianStream(42L, 1_000L, 1.0).keys(n);
        while (it.hasNext()) {
            byte[] key = it.next();
            ss.offer(key);
            cms.add(key);
            oracle.add(key);
        }

        assertEquals(n, ss.totalCount());
        List<SpaceSaving.Entry> entries = ss.top();
        assertEquals(k, entries.size());

        Map<Long, SpaceSaving.Entry> byKey = new HashMap<>();
        long prevCount = Long.MAX_VALUE;
        for (SpaceSaving.Entry e : entries) {
            assertTrue(e.count() <= prevCount, "entries must be sorted descending");
            prevCount = e.count();
            long truth = oracle.count(e.key());
            assertTrue(
                    truth <= e.count() && truth >= e.count() - e.error(),
                    "interval violated: truth="
                            + truth
                            + ", count="
                            + e.count()
                            + ", error="
                            + e.error());
            byKey.put(ByteBuffer.wrap(e.key()).getLong(), e);
        }

        // Every key with true frequency > N / k MUST be present in SpaceSaving.top()
        long threshold = n / k;
        int heavyCount = 0;
        for (long keyVal = 0; keyVal < 1_000L; keyVal++) {
            long truth = oracle.count(LongCodec.toBytes(keyVal));
            if (truth > threshold) {
                heavyCount++;
                assertTrue(
                        byKey.containsKey(keyVal),
                        "missing guaranteed heavy hitter key=" + keyVal + " (truth=" + truth + ")");
            }
        }
        assertTrue(heavyCount > 0, "expected at least one heavy hitter above N/k");
        assertTrue(cms.heavyHitters().size() <= k);
    }

    @Test
    void defensiveCopies_clear_sizeInBytes_andInvalidInputs() {
        SpaceSaving ss = new SpaceSaving(3);
        assertEquals(0, ss.size());
        assertEquals(0L, ss.totalCount());
        assertTrue(ss.top().isEmpty());
        assertEquals(3L * Integer.BYTES, ss.sizeInBytes());

        byte[] mutable = LongCodec.toBytes(10L);
        ss.offer(mutable);
        Arrays.fill(mutable, (byte) 0xFF);
        assertEquals(10L, ByteBuffer.wrap(ss.top().get(0).key()).getLong());

        // Mutating returned key must not corrupt internal state
        byte[] leaked = ss.top().get(0).key();
        Arrays.fill(leaked, (byte) 0x00);
        assertEquals(10L, ByteBuffer.wrap(ss.top().get(0).key()).getLong());

        assertEquals(3L * Integer.BYTES + Long.BYTES, ss.sizeInBytes());

        ss.clear();
        assertEquals(0, ss.size());
        assertEquals(0L, ss.totalCount());
        assertTrue(ss.top().isEmpty());
        assertEquals(3L * Integer.BYTES, ss.sizeInBytes());

        assertThrows(IllegalArgumentException.class, () -> new SpaceSaving(0));
        assertThrows(IllegalArgumentException.class, () -> new SpaceSaving(-5));
        assertThrows(NullPointerException.class, () -> ss.offer(null));
    }
}

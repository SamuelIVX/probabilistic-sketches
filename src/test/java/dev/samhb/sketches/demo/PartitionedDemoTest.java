package dev.samhb.sketches.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class PartitionedDemoTest {
    @Test
    void partitionedSerializedMergeMatchesExactInvariants() throws IOException {
        PartitionedDemo.Report r = PartitionedDemo.run(4, 2_000, 42L);
        assertEquals(0L, r.maxFreqUndercount());
        assertEquals(0, r.bloomFalseNegatives());
        assertEquals(8_000.0, r.digestTotalWeight(), 1e-9);
        assertTrue(Math.abs(r.hllEstimate() - r.exactCardinality()) / r.exactCardinality() < 0.08);
        assertTrue(r.serializedBytesTotal() > 0L);
    }
}

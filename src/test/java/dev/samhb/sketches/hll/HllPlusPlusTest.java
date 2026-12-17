package dev.samhb.sketches.hll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import org.junit.jupiter.api.Test;

class HllPlusPlusTest {
    @Test
    void hllPlusPlusAppliesNoLargeRangeCorrection_64bit() {
        // Set all registers to 21 to exercise the > 2^32 regime without billions of additions.
        Hasher hasher = new Murmur3_128(7L);
        HllPlusPlus hllpp = HllPlusPlus.of(12, "PACKED", hasher);
        int m = 1 << 12;
        for (int j = 0; j < m; j++) {
            hllpp.setRegister(j, 21);
        }
        double expectedRaw = Alpha.forM(m) * m * m / (m * (1.0 / (1L << 21)));
        assertTrue(expectedRaw > (1L << 32), "expectedRaw should exceed 2^32");
        assertEquals(expectedRaw, hllpp.estimateCardinality(), 1e-6);
    }

    @Test
    void hllPlusPlusSubtractsHeuleBias_smallToMidRange() {
        // For p=12 (m=4096), threshold is 3100 and 5*m = 20480.
        // At n=12000 (mid-range above 2.5*m=10240), HllPlusPlus subtracts BiasCorrection.bias.
        Hasher hasher = new Murmur3_128(19L);
        HyperLogLog orig = new HyperLogLog(12, hasher);
        HllPlusPlus plus = new HllPlusPlus(12, hasher);
        for (long i = 0; i < 12_000; i++) {
            orig.add(i);
            plus.add(i);
        }
        assertTrue(plus.estimateCardinality() <= orig.estimateCardinality());

        // Calibration point from Heule 2013 p=12 table: rawEstimate 5387.8312 -> bias ~1308 -> ~4080
        double biasAtCalib = BiasCorrection.bias(12, 5387.8312);
        assertEquals(1308.0, biasAtCalib, 20.0);
        assertEquals(4080.0, 5387.8312 - biasAtCalib, 20.0);
    }

    @Test
    void hllPlusPlusUnder5pctError_from10_to_1e7_p12() {
        long[] cardinalities = {
            10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L, 10_000_000L
        };
        int trials = 40;
        for (long n : cardinalities) {
            int under5Pct = 0;
            for (int t = 0; t < trials; t++) {
                HllPlusPlus plus = new HllPlusPlus(12, new Murmur3_128(500L + t));
                for (long i = 0; i < n; i++) {
                    plus.add(i);
                }
                double relErr = Math.abs(plus.estimateCardinality() - n) / n;
                if (relErr < 0.05) {
                    under5Pct++;
                }
            }
            assertTrue(
                    under5Pct >= (int) Math.ceil(trials * 0.95),
                    "n=" + n + " under5Pct=" + under5Pct + "/" + trials);
        }
    }

    @Test
    void originalVsPlusPlusDivergeInSmallRange() {
        // At p=10 (m=1024), threshold is 900 whereas 2.5*m = 2560.
        // At n=2800 (above 2.5*m), original HLL uses unadjusted raw estimate while HLL++ applies
        // bias correction (or LC if below threshold), producing a measurable divergence.
        Hasher hasher = new Murmur3_128(33L);
        HyperLogLog orig = new HyperLogLog(10, hasher);
        HllPlusPlus plus = new HllPlusPlus(10, hasher);
        for (long i = 0; i < 2_800; i++) {
            orig.add(i);
            plus.add(i);
        }
        assertNotEquals(orig.estimateCardinality(), plus.estimateCardinality(), 1e-6);
        assertEquals(0.0, new HllPlusPlus(10, hasher).estimateCardinality(), 1e-12);
    }
}

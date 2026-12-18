package dev.samhb.sketches.tdigest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ScaleFunctionTest {
    @Test
    void scaleFunctionsAreMonotonicAndInvertible_k0_k1_k2() {
        double compression = 100.0;
        double totalWeight = 1_000_000.0;
        for (ScaleFunction sf : new ScaleFunction[] {ScaleFunction.K0, ScaleFunction.K1, ScaleFunction.K2}) {
            double prevK = Double.NEGATIVE_INFINITY;
            for (int i = 0; i <= 100; i++) {
                double q = i / 100.0;
                double k = sf.k(q, compression, totalWeight);
                assertTrue(Double.isFinite(k), "non-finite k at q=" + q);
                assertTrue(k >= prevK, "non-monotonic k at q=" + q);
                prevK = k;

                if (i > 0 && i < 100) {
                    double recoveredQ = sf.q(k, compression, totalWeight);
                    assertEquals(q, recoveredQ, 1e-9, "inverse mismatch at q=" + q);
                }
            }
        }
    }

    @Test
    void k1AndK2ClampedAtEndpoints_noNaN() {
        for (ScaleFunction sf : new ScaleFunction[] {ScaleFunction.K0, ScaleFunction.K1, ScaleFunction.K2}) {
            double k0 = sf.k(0.0, 100.0, 1_000.0);
            double k1 = sf.k(1.0, 100.0, 1_000.0);
            assertTrue(Double.isFinite(k0));
            assertTrue(Double.isFinite(k1));
            assertTrue(k1 > k0);

            assertEquals(0.0, sf.q(sf.k(-0.5, 100.0, 1_000.0), 100.0, 1_000.0), 1e-9);
            assertEquals(1.0, sf.q(sf.k(1.5, 100.0, 1_000.0), 100.0, 1_000.0), 1e-9);
        }

        // Extreme compression boundary tests (no NaN)
        assertEquals(1.0, ScaleFunction.K1.q(Double.MAX_VALUE / 4.0, Double.MAX_VALUE, 1.0), 1e-9);
        assertEquals(0.5, ScaleFunction.K2.q(0.0, Double.MIN_VALUE, 1.0), 1e-9);
    }
}

package dev.samhb.sketches.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class OracleTest {
    @Test
    void cardinalityOracleMatchesHashSet_andCopiesInputBytes() {
        CardinalityOracle oracle = new CardinalityOracle();
        assertEquals(0L, oracle.distinctCount());

        Set<String> exact = new HashSet<>();
        byte[] mutable = "alpha".getBytes(StandardCharsets.UTF_8);
        oracle.add(mutable);
        exact.add("alpha");

        // Mutate caller's array after add; oracle must retain original "alpha" bytes.
        Arrays.fill(mutable, (byte) 'z');
        oracle.add("alpha".getBytes(StandardCharsets.UTF_8));
        oracle.add("very-long-arbitrary-byte-key-above-8-bytes".getBytes(StandardCharsets.UTF_8));
        exact.add("very-long-arbitrary-byte-key-above-8-bytes");

        assertEquals(exact.size(), oracle.distinctCount());
        assertThrows(NullPointerException.class, () -> oracle.add(null));
    }

    @Test
    void frequencyOracleMatchesHashMap_andTotalMass() {
        FrequencyOracle oracle = new FrequencyOracle();
        assertEquals(0L, oracle.totalMass());
        assertEquals(0L, oracle.count(new byte[] {1, 2, 3}));

        Map<String, Long> exact = new HashMap<>();
        SplittableRandom rng = new SplittableRandom(77L);
        for (int i = 0; i < 1_000; i++) {
            String keyStr = "key-" + rng.nextInt(25) + "-longer-than-8-bytes";
            byte[] key = keyStr.getBytes(StandardCharsets.UTF_8);
            oracle.add(key);
            exact.merge(keyStr, 1L, Long::sum);
        }

        assertEquals(1_000L, oracle.totalMass());
        for (Map.Entry<String, Long> e : exact.entrySet()) {
            assertEquals(e.getValue(), oracle.count(e.getKey().getBytes(StandardCharsets.UTF_8)));
        }
        assertThrows(NullPointerException.class, () -> oracle.add(null));
        assertThrows(NullPointerException.class, () -> oracle.count(null));
    }

    @Test
    void quantileOracleMatchesSortedRank_p50_p99_p999_andCdfWithTies() {
        QuantileOracle empty = new QuantileOracle();
        assertThrows(IllegalStateException.class, () -> empty.quantile(0.5));
        assertEquals(0.0, empty.cdf(10.0));

        QuantileOracle oracle = new QuantileOracle();
        double[] data = new double[1_000];
        for (int i = 0; i < data.length; i++) {
            data[i] = 1_000.0 - i;
            oracle.add(data[i]);
        }
        Arrays.sort(data);

        assertEquals(data[0], oracle.quantile(0.0));
        assertEquals(data[499], oracle.quantile(0.50));
        assertEquals(data[989], oracle.quantile(0.99));
        assertEquals(data[998], oracle.quantile(0.999));
        assertEquals(data[999], oracle.quantile(1.0));

        // Decimal quantile exactness: 0.07 * 100 == 7.0 (not 7.000000000000001 -> rank 8)
        QuantileOracle decimal = new QuantileOracle();
        for (int i = 1; i <= 100; i++) {
            decimal.add(i);
        }
        assertEquals(7.0, decimal.quantile(0.07));

        // Tie-inclusive CDF and strict-less cdfLower interval check
        QuantileOracle ties = new QuantileOracle();
        ties.add(1.0);
        ties.add(2.0);
        ties.add(2.0);
        ties.add(4.0);
        assertEquals(0.0, ties.cdf(0.5));
        assertEquals(0.25, ties.cdf(1.0));
        assertEquals(0.75, ties.cdf(2.0));
        assertEquals(1.0, ties.cdf(4.0));
        assertEquals(0.0, ties.cdfLower(1.0));
        assertEquals(0.25, ties.cdfLower(2.0));
        assertEquals(0.75, ties.cdfLower(4.0));
        assertEquals(1.0, ties.cdfLower(5.0));
        assertEquals(0.0, empty.cdfLower(10.0));
        assertThrows(IllegalArgumentException.class, () -> oracle.cdfLower(Double.NaN));

        assertThrows(IllegalArgumentException.class, () -> oracle.add(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> oracle.add(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> oracle.quantile(-0.01));
        assertThrows(IllegalArgumentException.class, () -> oracle.quantile(1.01));
        assertThrows(IllegalArgumentException.class, () -> oracle.quantile(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> oracle.cdf(Double.NaN));
    }
}

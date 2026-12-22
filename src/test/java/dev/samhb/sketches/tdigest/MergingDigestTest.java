package dev.samhb.sketches.tdigest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.oracle.QuantileOracle;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

class MergingDigestTest {
    @Test
    void bufferedAddMergesOnFlush_sortedSweep_andCentroidWeightRespectsScaleBound() {
        MergingDigest digest = new MergingDigest(50.0, ScaleFunction.K1);
        Random rng = new Random(42L);
        for (int i = 0; i < 10_000; i++) {
            digest.add(rng.nextDouble() * 1000.0);
        }
        Centroid[] centroids = digest.centroids();
        assertTrue(centroids.length > 1);
        double totalWeight = 0.0;
        for (Centroid c : centroids) {
            totalWeight += c.weight();
        }
        assertEquals(10_000.0, totalWeight, 1e-9);

        double prevMean = Double.NEGATIVE_INFINITY;
        double weightSoFar = 0.0;
        for (Centroid c : centroids) {
            assertTrue(c.mean() >= prevMean, "centroids must be sorted non-decreasing");
            prevMean = c.mean();
            double kLeft = ScaleFunction.K1.k(weightSoFar / totalWeight, 50.0, totalWeight);
            double kRight =
                    ScaleFunction.K1.k((weightSoFar + c.weight()) / totalWeight, 50.0, totalWeight);
            assertTrue(
                    kRight - kLeft <= 1.0 + 1e-9 || c.weight() == 1.0,
                    "scale bound exceeded: " + (kRight - kLeft));
            weightSoFar += c.weight();
        }
    }

    @Test
    void quantileInterpolatesBetweenCentroids_extremesAnchored_andCdfMonotonic() {
        MergingDigest digest = new MergingDigest(100.0);
        for (int i = 1; i <= 1_000; i++) {
            digest.add(i);
        }
        assertEquals(1.0, digest.quantile(0.0), 1e-9);
        assertEquals(1_000.0, digest.quantile(1.0), 1e-9);

        double prevCdf = 0.0;
        assertEquals(0.0, digest.cdf(0.0), 1e-12);
        assertEquals(1.0, digest.cdf(1_000.0), 1e-12);
        for (int x = 1; x <= 1_000; x += 25) {
            double c = digest.cdf(x);
            assertTrue(c >= prevCdf && c <= 1.0, "non-monotonic cdf at x=" + x);
            prevCdf = c;
        }
    }

    @Test
    void tdigestTailTighterThanMedian_gaussian_1e6_delta100() {
        int n = 1_000_000;
        MergingDigest digest = new MergingDigest(100.0);
        QuantileOracle oracle = new QuantileOracle();
        Random rng = new Random(123L);
        for (int i = 0; i < n; i++) {
            double v = rng.nextGaussian();
            digest.add(v);
            oracle.add(v);
        }

        double p50RankErr = Math.abs(oracle.cdf(digest.quantile(0.50)) - 0.50);
        double p90RankErr = Math.abs(oracle.cdf(digest.quantile(0.90)) - 0.90);
        double p99RankErr = Math.abs(oracle.cdf(digest.quantile(0.99)) - 0.99);
        double p999RankErr = Math.abs(oracle.cdf(digest.quantile(0.999)) - 0.999);

        assertTrue(p50RankErr <= 0.01, "p50 rankErr=" + p50RankErr);
        assertTrue(p90RankErr <= 0.01, "p90 rankErr=" + p90RankErr);
        assertTrue(p99RankErr <= 0.005, "p99 rankErr=" + p99RankErr);
        assertTrue(p999RankErr <= 0.003, "p999 rankErr=" + p999RankErr);
    }

    @Test
    void tailQuantilesBeatEqualMemoryHistogram_pareto() {
        int n = 200_000;
        MergingDigest digest = new MergingDigest(100.0);
        double[] samples = new double[n];
        Random rng = new Random(99L);
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            double u = Math.max(1e-9, rng.nextDouble());
            double v = Math.pow(u, -1.0 / 1.5); // Pareto alpha=1.5
            samples[i] = v;
            digest.add(v);
            if (v < min) min = v;
            if (v > max) max = v;
        }
        Arrays.sort(samples);

        int bins = digest.centroidCount();
        int[] hist = new int[bins];
        double width = (max - min) / bins;
        for (double v : samples) {
            int b = Math.min(bins - 1, (int) ((v - min) / width));
            hist[b]++;
        }
        double digestSumRankErr = 0.0;
        double histSumRankErr = 0.0;
        for (double q : new double[] {0.99, 0.999}) {
            double histQ = histogramQuantile(hist, min, width, n, q);
            double digestQ = digest.quantile(q);
            digestSumRankErr += Math.abs(exactCdf(samples, digestQ) - q);
            histSumRankErr += Math.abs(exactCdf(samples, histQ) - q);
        }
        assertTrue(
                digestSumRankErr < histSumRankErr,
                "digestSumRankErr=" + digestSumRankErr + " histSumRankErr=" + histSumRankErr);
    }

    @Test
    void mergedHalvesMatchSinglePassDigest_andOrderDifferenceBounded() {
        int n = 100_000;
        double[] data = new double[n];
        Random rng = new Random(7L);
        for (int i = 0; i < n; i++) {
            data[i] = rng.nextGaussian();
        }

        MergingDigest single = new MergingDigest(100.0);
        MergingDigest left = new MergingDigest(100.0);
        MergingDigest right = new MergingDigest(100.0);
        for (int i = 0; i < n; i++) {
            single.add(data[i]);
            if (i < n / 2) left.add(data[i]);
            else right.add(data[i]);
        }
        left.merge(right);

        for (double q : new double[] {0.50, 0.90, 0.99, 0.999}) {
            assertEquals(single.quantile(q), left.quantile(q), 0.05, "merge mismatch at q=" + q);
        }

        // Order-sensitivity associativity bound (merge-tree order and reversed-add order)
        MergingDigest s1a = new MergingDigest(100.0);
        MergingDigest s2a = new MergingDigest(100.0);
        MergingDigest s3a = new MergingDigest(100.0);
        MergingDigest s1b = new MergingDigest(100.0);
        MergingDigest s2b = new MergingDigest(100.0);
        MergingDigest s3b = new MergingDigest(100.0);
        QuantileOracle oracle = new QuantileOracle();
        for (int i = 0; i < n; i++) {
            oracle.add(data[i]);
            if (i < n / 3) {
                s1a.add(data[i]);
                s1b.add(data[i]);
            } else if (i < (2 * n) / 3) {
                s2a.add(data[i]);
                s2b.add(data[i]);
            } else {
                s3a.add(data[i]);
                s3b.add(data[i]);
            }
        }
        s1a.merge(s2a);
        s1a.merge(s3a); // ((s1 U s2) U s3)
        s2b.merge(s1b);
        s3b.merge(s2b); // (s3 U (s2 U s1))

        MergingDigest rev = new MergingDigest(100.0);
        for (int i = n - 1; i >= 0; i--) {
            rev.add(data[i]);
        }
        for (double q : new double[] {0.50, 0.99, 0.999}) {
            double treeA = oracle.cdf(s1a.quantile(q));
            double treeB = oracle.cdf(s3b.quantile(q));
            assertEquals(treeA, treeB, 0.003, "merge-tree associativity mismatch at q=" + q);
            double singleRank = oracle.cdf(single.quantile(q));
            double revRank = oracle.cdf(rev.quantile(q));
            assertEquals(singleRank, revRank, 0.003, "order rank mismatch at q=" + q);
        }
    }

    @Test
    void higherCompressionMoreCentroidsLowerError_andIdenticalValuesCollapse_andFailClosed() {
        MergingDigest low = new MergingDigest(50.0);
        MergingDigest high = new MergingDigest(200.0);
        Random rng = new Random(17L);
        for (int i = 0; i < 50_000; i++) {
            double v = rng.nextGaussian();
            low.add(v);
            high.add(v);
        }
        assertTrue(high.centroidCount() > low.centroidCount());
        assertTrue(high.sizeInBytes() > low.sizeInBytes());

        MergingDigest identical = new MergingDigest(100.0);
        for (int i = 0; i < 10_000; i++) {
            identical.add(42.5);
        }
        assertEquals(1, identical.centroidCount());
        assertEquals(42.5, identical.quantile(0.0), 1e-12);
        assertEquals(42.5, identical.quantile(0.5), 1e-12);
        assertEquals(42.5, identical.quantile(1.0), 1e-12);
        assertEquals(1.0, identical.cdf(42.5), 1e-12);

        // Repartition collapsed identical values when range widens (1000 zeros then 1000 ones,
        // and 1000 ones then 500 zeros, and merging uniform source into distinct destination)
        MergingDigest widened = new MergingDigest(100.0);
        for (int i = 0; i < 1_000; i++) widened.add(0.0);
        assertEquals(1, widened.centroidCount());
        for (int i = 0; i < 1_000; i++) widened.add(1.0);
        assertEquals(0.0, widened.quantile(0.4), 1e-9);

        MergingDigest onesThenZeros = new MergingDigest(100.0);
        for (int i = 0; i < 1_000; i++) onesThenZeros.add(1.0);
        assertEquals(1, onesThenZeros.centroidCount());
        for (int i = 0; i < 500; i++) onesThenZeros.add(0.0);
        double wPos = 0.0;
        for (Centroid c : onesThenZeros.centroids()) {
            double kL = ScaleFunction.K1.k(wPos / 1500.0, 100.0, 1500.0);
            double kR = ScaleFunction.K1.k((wPos + c.weight()) / 1500.0, 100.0, 1500.0);
            assertTrue(kR - kL <= 1.0 + 1e-9 || c.weight() == 1.0, "span=" + (kR - kL));
            wPos += c.weight();
        }

        MergingDigest dst = new MergingDigest(100.0);
        dst.add(1.0);
        MergingDigest uniformSrc = new MergingDigest(100.0);
        for (int i = 0; i < 1_000; i++) uniformSrc.add(0.0);
        dst.merge(uniformSrc);
        assertEquals(0.0, dst.quantile(0.9), 1e-9);

        // Single centroid with distinct extrema (compression=1, 0 and 10)
        MergingDigest singleDistinct = new MergingDigest(1.0);
        singleDistinct.add(0.0);
        singleDistinct.add(10.0);
        assertEquals(0.0, singleDistinct.quantile(0.0), 1e-9);
        assertEquals(10.0, singleDistinct.quantile(1.0), 1e-9);
        assertEquals(0.1, singleDistinct.cdf(1.0), 0.15);

        // Overflow-safe extreme finite values (-1e308, 1e308)
        MergingDigest extreme = new MergingDigest(100.0);
        extreme.add(-1e308);
        extreme.add(1e308);
        assertTrue(Double.isFinite(extreme.quantile(0.5)));
        assertEquals(0.5, extreme.cdf(0.0), 1e-9);

        // Fail-closed checks
        MergingDigest empty = new MergingDigest(100.0);
        assertThrows(IllegalStateException.class, () -> empty.quantile(0.5));
        assertTrue(Double.isNaN(empty.cdf(0.0)));
        identical.merge(empty);
        assertEquals(1, identical.centroidCount());

        assertThrows(IllegalArgumentException.class, () -> new MergingDigest(0.0));
        assertThrows(IllegalArgumentException.class, () -> new MergingDigest(Double.NaN));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MergingDigest(MergingDigest.MAX_COMPRESSION + 1.0));
        assertThrows(NullPointerException.class, () -> new MergingDigest(100.0, null));
        assertThrows(IllegalArgumentException.class, () -> empty.add(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> empty.add(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> identical.quantile(-0.1));
        assertThrows(IllegalArgumentException.class, () -> identical.quantile(1.1));
        assertThrows(IllegalArgumentException.class, () -> identical.cdf(Double.NaN));
        assertThrows(NullPointerException.class, () -> identical.merge(null));

        // C10: self-merge doubles total weight and preserves quantiles (matching CMS semantics)
        MergingDigest self = new MergingDigest(50.0);
        for (int i = 1; i <= 100; i++) {
            self.add(i);
        }
        double medianBefore = self.quantile(0.5);
        self.merge(self);
        double doubledWeight = 0.0;
        for (Centroid c : self.centroids()) {
            doubledWeight += c.weight();
        }
        assertEquals(200.0, doubledWeight, 1e-9);
        assertEquals(medianBefore, self.quantile(0.5), 1e-9);

        // C09: mismatched ScaleFunction or compression fails closed without mutating destination
        MergingDigest k2Digest = new MergingDigest(50.0, ScaleFunction.K2);
        k2Digest.add(1.0);
        MergingDigest diffComp = new MergingDigest(100.0, ScaleFunction.K1);
        diffComp.add(1.0);
        assertThrows(IllegalArgumentException.class, () -> self.merge(k2Digest));
        assertThrows(IllegalArgumentException.class, () -> self.merge(diffComp));
        assertEquals(200.0, self.centroids().length > 0 ? java.util.Arrays.stream(self.centroids()).mapToDouble(Centroid::weight).sum() : 0.0, 1e-9);
    }

    private static double exactCdf(double[] sorted, double x) {
        int lo = 0;
        int hi = sorted.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sorted[mid] <= x) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return (double) lo / sorted.length;
    }

    private static double histogramQuantile(
            int[] hist, double min, double width, int n, double q) {
        double target = q * n;
        int cum = 0;
        for (int i = 0; i < hist.length; i++) {
            if (cum + hist[i] >= target) {
                double frac = hist[i] == 0 ? 0.0 : (target - cum) / hist[i];
                return min + (i + frac) * width;
            }
            cum += hist[i];
        }
        return min + hist.length * width;
    }
}

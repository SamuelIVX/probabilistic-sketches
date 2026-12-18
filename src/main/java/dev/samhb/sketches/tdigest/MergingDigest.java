package dev.samhb.sketches.tdigest;

import java.util.Arrays;
import java.util.Objects;

/**
 * Merging t-digest (Dunning &amp; Ertl): buffers incoming samples and merges them left-to-right with
 * existing centroids in sorted order under a {@link ScaleFunction} bound.
 */
public final class MergingDigest implements TDigest {
    private final double compression;
    private final ScaleFunction scale;

    private double[] means;
    private double[] weights;
    private int centroidCount;

    private double[] bufferMeans;
    private double[] bufferWeights;
    private int bufferCount;

    private double totalWeight;
    private double mergedWeight;
    private double min = Double.POSITIVE_INFINITY;
    private double max = Double.NEGATIVE_INFINITY;
    private boolean uniformCollapsed;

    /**
     * Creates a merging t-digest with default {@link ScaleFunction#K1}.
     *
     * @param compression compression parameter {@code delta > 0}
     */
    public MergingDigest(double compression) {
        this(compression, ScaleFunction.K1);
    }

    /**
     * Creates a merging t-digest with the given compression and scale function.
     *
     * @param compression compression parameter {@code delta > 0}
     * @param scale non-null {@link ScaleFunction}
     */
    public MergingDigest(double compression, ScaleFunction scale) {
        if (compression <= 0.0 || !Double.isFinite(compression)) {
            throw new IllegalArgumentException("compression must be finite and positive: " + compression);
        }
        this.scale = Objects.requireNonNull(scale, "scale must not be null");
        this.compression = compression;
        int maxCentroids = Math.max(16, (int) Math.ceil(compression) + 16);
        int bufferCap = Math.max(64, (int) Math.ceil(5.0 * compression));
        this.means = new double[maxCentroids];
        this.weights = new double[maxCentroids];
        this.bufferMeans = new double[bufferCap];
        this.bufferWeights = new double[bufferCap];
    }

    @Override
    public void add(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("value must be finite: " + value);
        }
        if (value < min) {
            min = value;
        }
        if (value > max) {
            max = value;
        }
        bufferMeans[bufferCount] = value;
        bufferWeights[bufferCount] = 1.0;
        bufferCount++;
        totalWeight += 1.0;
        if (bufferCount == bufferMeans.length) {
            flush();
        }
    }

    @Override
    public void merge(TDigest other) {
        Objects.requireNonNull(other, "other must not be null");
        if (other == this) {
            return;
        }
        if (!(other instanceof MergingDigest md)) {
            throw new IllegalArgumentException("unsupported TDigest implementation: " + other.getClass());
        }
        if (md.totalWeight == 0.0) {
            return;
        }
        md.flush();
        if (md.min < this.min) {
            this.min = md.min;
        }
        if (md.max > this.max) {
            this.max = md.max;
        }
        for (int i = 0; i < md.centroidCount; i++) {
            addCentroidToBuffer(md.means[i], md.weights[i]);
        }
        flush();
    }

    @Override
    public double quantile(double q) {
        if (Double.isNaN(q) || q < 0.0 || q > 1.0) {
            throw new IllegalArgumentException("q must be in [0, 1]: " + q);
        }
        if (totalWeight == 0.0) {
            throw new IllegalStateException("TDigest is empty");
        }
        flush();
        if (min == max) {
            return means[0];
        }
        if (q == 0.0) {
            return min;
        }
        if (q == 1.0) {
            return max;
        }

        double index = q * totalWeight;
        if (index < weights[0] * 0.5) {
            double halfFirst = weights[0] * 0.5;
            return lerp(min, means[0], index / halfFirst);
        }

        double weightSoFar = weights[0] * 0.5;
        for (int i = 0; i < centroidCount - 1; i++) {
            double dw = (weights[i] + weights[i + 1]) * 0.5;
            if (weightSoFar + dw > index) {
                double frac = (index - weightSoFar) / dw;
                return lerp(means[i], means[i + 1], frac);
            }
            weightSoFar += dw;
        }

        double halfLast = weights[centroidCount - 1] * 0.5;
        double remaining = totalWeight - weightSoFar;
        if (halfLast <= 0.0 || remaining <= 0.0) {
            return max;
        }
        double frac = (index - weightSoFar) / remaining;
        return lerp(means[centroidCount - 1], max, Math.min(1.0, frac));
    }

    @Override
    public double cdf(double x) {
        if (Double.isNaN(x)) {
            throw new IllegalArgumentException("x must not be NaN");
        }
        if (totalWeight == 0.0) {
            return 0.0;
        }
        flush();
        if (x < min) {
            return 0.0;
        }
        if (x >= max) {
            return 1.0;
        }
        if (min == max) {
            return 1.0;
        }

        if (x < means[0]) {
            if (means[0] <= min) {
                return (weights[0] * 0.5) / totalWeight;
            }
            return ((weights[0] * 0.5) * safeFraction(x, min, means[0])) / totalWeight;
        }

        double weightSoFar = weights[0] * 0.5;
        for (int i = 0; i < centroidCount - 1; i++) {
            double dw = (weights[i] + weights[i + 1]) * 0.5;
            if (x < means[i + 1]) {
                if (means[i + 1] <= means[i]) {
                    return (weightSoFar + dw) / totalWeight;
                }
                double frac = safeFraction(x, means[i], means[i + 1]);
                return (weightSoFar + dw * frac) / totalWeight;
            }
            weightSoFar += dw;
        }

        if (max <= means[centroidCount - 1]) {
            return 1.0;
        }
        double tailFrac = safeFraction(x, means[centroidCount - 1], max);
        double remaining = totalWeight - weightSoFar;
        return Math.min(1.0, (weightSoFar + remaining * tailFrac) / totalWeight);
    }

    @Override
    public int centroidCount() {
        flush();
        return centroidCount;
    }

    @Override
    public long sizeInBytes() {
        return (long) (means.length + weights.length + bufferMeans.length + bufferWeights.length)
                * Double.BYTES;
    }

    /** Returns an array copy of current sorted centroids (for testing/inspection). */
    Centroid[] centroids() {
        flush();
        Centroid[] out = new Centroid[centroidCount];
        for (int i = 0; i < centroidCount; i++) {
            out[i] = new Centroid(means[i], weights[i]);
        }
        return out;
    }

    private void addCentroidToBuffer(double mean, double weight) {
        bufferMeans[bufferCount] = mean;
        bufferWeights[bufferCount] = weight;
        bufferCount++;
        totalWeight += weight;
        if (bufferCount == bufferMeans.length) {
            flush();
        }
    }

    private void flush() {
        if (bufferCount == 0) {
            return;
        }
        int n = centroidCount + bufferCount;
        double[] allMeans = new double[n];
        double[] allWeights = new double[n];
        System.arraycopy(means, 0, allMeans, 0, centroidCount);
        System.arraycopy(weights, 0, allWeights, 0, centroidCount);
        System.arraycopy(bufferMeans, 0, allMeans, centroidCount, bufferCount);
        System.arraycopy(bufferWeights, 0, allWeights, centroidCount, bufferCount);

        Integer[] order = null;

        double newTotal = mergedWeight;
        for (int i = 0; i < bufferCount; i++) {
            newTotal += bufferWeights[i];
        }
        totalWeight = newTotal;
        mergedWeight = newTotal;
        bufferCount = 0;

        if (min == max) {
            ensureCentroidCapacity(1);
            means[0] = min;
            weights[0] = totalWeight;
            centroidCount = 1;
            uniformCollapsed = true;
            return;
        }

        if (uniformCollapsed && centroidCount == 1) {
            // Repartition collapsed uniform mass into unit-sized or scale-bounded chunks before
            // sweeping with newly arrived distinct values.
            double uMean = allMeans[0];
            double uWeight = allWeights[0];
            int extra = bufferCountFromOldArrays(n);
            double[] expandedMeans = new double[n + (int) Math.min(uWeight, Math.ceil(compression) + 4)];
            double[] expandedWeights = new double[expandedMeans.length];
            int expCount = 0;
            double rem = uWeight;
            double wPos = 0.0;
            while (rem > 0.0) {
                double kL = scale.k(wPos / totalWeight, compression, totalWeight);
                double qNext = scale.q(kL + 1.0, compression, totalWeight);
                double maxChunk = Math.max(1.0, Math.floor(qNext * totalWeight - wPos));
                double chunk = Math.min(rem, maxChunk);
                if (expCount == expandedMeans.length) {
                    expandedMeans = Arrays.copyOf(expandedMeans, expandedMeans.length << 1);
                    expandedWeights = Arrays.copyOf(expandedWeights, expandedWeights.length << 1);
                }
                expandedMeans[expCount] = uMean;
                expandedWeights[expCount] = chunk;
                expCount++;
                wPos += chunk;
                rem -= chunk;
            }
            int tailCount = extra;
            if (expCount + tailCount > expandedMeans.length) {
                expandedMeans = Arrays.copyOf(expandedMeans, expCount + tailCount);
                expandedWeights = Arrays.copyOf(expandedWeights, expCount + tailCount);
            }
            System.arraycopy(allMeans, 1, expandedMeans, expCount, tailCount);
            System.arraycopy(allWeights, 1, expandedWeights, expCount, tailCount);
            allMeans = expandedMeans;
            allWeights = expandedWeights;
            n = expCount + tailCount;
        }
        uniformCollapsed = false;

        final double[] sortMeans = allMeans;
        order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Double.compare(sortMeans[a], sortMeans[b]));

        double[] outMeans = new double[n];
        double[] outWeights = new double[n];
        int outCount = 0;

        double weightSoFar = 0.0;
        double kLeft = scale.k(0.0, compression, totalWeight);
        double curMean = allMeans[order[0]];
        double curWeight = allWeights[order[0]];

        for (int i = 1; i < n; i++) {
            int idx = order[i];
            double nextMean = allMeans[idx];
            double nextWeight = allWeights[idx];
            double qRight = (weightSoFar + curWeight + nextWeight) / totalWeight;
            double kRight = scale.k(qRight, compression, totalWeight);
            if (kRight - kLeft <= 1.0) {
                double combined = curWeight + nextWeight;
                curMean = curMean * (curWeight / combined) + nextMean * (nextWeight / combined);
                curWeight = combined;
            } else {
                outMeans[outCount] = curMean;
                outWeights[outCount] = curWeight;
                outCount++;
                weightSoFar += curWeight;
                kLeft = scale.k(weightSoFar / totalWeight, compression, totalWeight);
                curMean = nextMean;
                curWeight = nextWeight;
            }
        }
        outMeans[outCount] = curMean;
        outWeights[outCount] = curWeight;
        outCount++;

        ensureCentroidCapacity(outCount);
        System.arraycopy(outMeans, 0, means, 0, outCount);
        System.arraycopy(outWeights, 0, weights, 0, outCount);
        centroidCount = outCount;
    }

    private static int bufferCountFromOldArrays(int n) {
        return n - 1;
    }

    private static double lerp(double a, double b, double t) {
        return (1.0 - t) * a + t * b;
    }

    private static double safeFraction(double x, double lo, double hi) {
        double denom = hi - lo;
        if (Double.isFinite(denom)) {
            return (x - lo) / denom;
        }
        return (0.5 * x - 0.5 * lo) / (0.5 * hi - 0.5 * lo);
    }

    private void ensureCentroidCapacity(int needed) {
        if (means.length < needed) {
            means = new double[needed];
            weights = new double[needed];
        }
    }
}

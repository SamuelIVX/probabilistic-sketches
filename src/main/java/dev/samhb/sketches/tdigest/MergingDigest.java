package dev.samhb.sketches.tdigest;

import java.util.Arrays;
import java.util.Objects;

/**
 * Merging t-digest (Dunning &amp; Ertl): buffers incoming samples and merges them left-to-right with
 * existing centroids in sorted order under a {@link ScaleFunction} bound.
 *
 * <p>Not thread-safe; {@link #quantile(double)}, {@link #cdf(double)}, and {@link #merge(TDigest)}
 * may flush and mutate internal state (including the source digest during {@code merge}).
 */
public final class MergingDigest implements TDigest {
    public static final double MAX_COMPRESSION = 1_000_000.0;
    private final double compression;
    private final ScaleFunction scale;

    private double[] means;
    private double[] weights;
    private int centroidCount;

    private double[] bufferMeans;
    private double[] bufferWeights;
    private boolean[] bufferUniform;
    private int bufferCount;

    // Reusable scratch arrays for flush() to eliminate per-flush allocations and Integer boxing.
    private double[] allMeans;
    private double[] allWeights;
    private boolean[] splittable;
    private int[] order;
    private double[] outMeans;
    private double[] outWeights;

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
        if (compression <= 0.0 || !Double.isFinite(compression) || compression > MAX_COMPRESSION) {
            throw new IllegalArgumentException(
                    "compression must be finite in (0, " + MAX_COMPRESSION + "]: " + compression);
        }
        this.scale = Objects.requireNonNull(scale, "scale must not be null");
        this.compression = compression;
        int maxCentroids = Math.max(16, (int) Math.ceil(compression) + 16);
        int bufferCap = Math.max(64, (int) Math.ceil(5.0 * compression));
        this.means = new double[maxCentroids];
        this.weights = new double[maxCentroids];
        this.bufferMeans = new double[bufferCap];
        this.bufferWeights = new double[bufferCap];
        this.bufferUniform = new boolean[bufferCap];
        int initialScratch = maxCentroids + bufferCap;
        this.allMeans = new double[initialScratch];
        this.allWeights = new double[initialScratch];
        this.splittable = new boolean[initialScratch];
        this.order = new int[initialScratch];
        this.outMeans = new double[initialScratch];
        this.outWeights = new double[initialScratch];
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
        bufferUniform[bufferCount] = false;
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
            if (this.totalWeight == 0.0) {
                return;
            }
            flush();
            int count = this.centroidCount;
            double[] snapMeans = Arrays.copyOf(this.means, count);
            double[] snapWeights = Arrays.copyOf(this.weights, count);
            boolean snapUniform = this.uniformCollapsed;
            for (int i = 0; i < count; i++) {
                addBuffered(snapMeans[i], snapWeights[i], snapUniform);
            }
            flush();
            return;
        }
        if (!(other instanceof MergingDigest md)) {
            throw new IllegalArgumentException("unsupported TDigest implementation: " + other.getClass());
        }
        if (md.totalWeight == 0.0) {
            return;
        }
        if (this.scale != md.scale) {
            throw new IllegalArgumentException(
                    "scale mismatch: this=" + this.scale + ", other=" + md.scale);
        }
        if (Double.compare(this.compression, md.compression) != 0) {
            throw new IllegalArgumentException(
                    "compression mismatch: this=" + this.compression + ", other=" + md.compression);
        }
        md.flush();
        if (md.min < this.min) {
            this.min = md.min;
        }
        if (md.max > this.max) {
            this.max = md.max;
        }
        for (int i = 0; i < md.centroidCount; i++) {
            addBuffered(md.means[i], md.weights[i], md.uniformCollapsed);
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
            return Double.NaN;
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

    /** Returns the configured compression parameter. */
    public double compression() {
        return compression;
    }

    /** Returns the configured {@link ScaleFunction}. */
    public ScaleFunction scale() {
        return scale;
    }

    /** Returns the minimum observed value ({@code +Infinity} if empty). */
    public double min() {
        return min;
    }

    /** Returns the maximum observed value ({@code -Infinity} if empty). */
    public double max() {
        return max;
    }

    /** Returns the total ingested weight. */
    public double totalWeight() {
        return totalWeight;
    }

    /** Returns whether all samples have been identical and collapsed into one centroid. */
    public boolean isUniformCollapsed() {
        return uniformCollapsed;
    }

    /**
     * Reconstructs a {@link MergingDigest} from flushed centroid snapshot arrays.
     */
    public static MergingDigest fromCentroids(
            double compression,
            ScaleFunction scale,
            double min,
            double max,
            double totalWeight,
            boolean uniformCollapsed,
            double[] means,
            double[] weights) {
        Objects.requireNonNull(means, "means must not be null");
        Objects.requireNonNull(weights, "weights must not be null");
        if (means.length != weights.length) {
            throw new IllegalArgumentException(
                    "means/weights length mismatch: " + means.length + " vs " + weights.length);
        }
        if (!Double.isFinite(totalWeight) || totalWeight < 0.0) {
            throw new IllegalArgumentException("invalid totalWeight: " + totalWeight);
        }
        MergingDigest digest = new MergingDigest(compression, scale);
        if (means.length == 0) {
            if (totalWeight != 0.0) {
                throw new IllegalArgumentException("non-zero totalWeight with zero centroids");
            }
            return digest;
        }
        if (totalWeight <= 0.0) {
            throw new IllegalArgumentException("non-empty digest requires totalWeight > 0: " + totalWeight);
        }
        if (!Double.isFinite(min) || !Double.isFinite(max) || min > max) {
            throw new IllegalArgumentException("invalid min/max: min=" + min + ", max=" + max);
        }
        double weightSum = 0.0;
        double prevMean = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < means.length; i++) {
            double m = means[i];
            double w = weights[i];
            if (!Double.isFinite(m) || m < min || m > max) {
                throw new IllegalArgumentException(
                        "centroid mean out of [" + min + ", " + max + "] at " + i + ": " + m);
            }
            if (m < prevMean) {
                throw new IllegalArgumentException("centroid means must be sorted non-decreasing at " + i);
            }
            if (!Double.isFinite(w) || w <= 0.0) {
                throw new IllegalArgumentException("centroid weight must be finite and > 0 at " + i + ": " + w);
            }
            prevMean = m;
            weightSum += w;
        }
        double tol = Math.max(1e-9, Math.abs(totalWeight) * 1e-9);
        if (!Double.isFinite(weightSum) || Math.abs(weightSum - totalWeight) > tol) {
            throw new IllegalArgumentException(
                    "centroid weight sum mismatch: sum=" + weightSum + ", totalWeight=" + totalWeight);
        }
        if (uniformCollapsed && (means.length != 1 || min != max || means[0] != min)) {
            throw new IllegalArgumentException("inconsistent uniformCollapsed metadata");
        }
        digest.min = min;
        digest.max = max;
        digest.totalWeight = totalWeight;
        digest.mergedWeight = totalWeight;
        digest.uniformCollapsed = uniformCollapsed;
        digest.means = Arrays.copyOf(means, means.length);
        digest.weights = Arrays.copyOf(weights, weights.length);
        digest.centroidCount = means.length;
        int scratch = digest.centroidCount + digest.bufferMeans.length;
        if (digest.allMeans.length < scratch) {
            digest.allMeans = new double[scratch];
            digest.allWeights = new double[scratch];
            digest.splittable = new boolean[scratch];
            digest.order = new int[scratch];
            digest.outMeans = new double[scratch];
            digest.outWeights = new double[scratch];
        }
        return digest;
    }

    @Override
    public int centroidCount() {
        flush();
        return centroidCount;
    }

    @Override
    public long sizeInBytes() {
        long doubleArrays =
                (long) means.length
                        + weights.length
                        + bufferMeans.length
                        + bufferWeights.length
                        + allMeans.length
                        + allWeights.length
                        + outMeans.length
                        + outWeights.length;
        long boolArrays = (long) bufferUniform.length + splittable.length;
        long intArrays = order.length;
        return doubleArrays * Double.BYTES + boolArrays + intArrays * Integer.BYTES;
    }

    /** Returns a flushed snapshot of current sorted centroids. */
    public Centroid[] centroids() {
        flush();
        Centroid[] out = new Centroid[centroidCount];
        for (int i = 0; i < centroidCount; i++) {
            out[i] = new Centroid(means[i], weights[i]);
        }
        return out;
    }

    private void addBuffered(double mean, double weight, boolean uniform) {
        bufferMeans[bufferCount] = mean;
        bufferWeights[bufferCount] = weight;
        bufferUniform[bufferCount] = uniform;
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
        ensureScratchCapacity(n);
        double[] allMeans = this.allMeans;
        double[] allWeights = this.allWeights;
        boolean[] splittable = this.splittable;
        System.arraycopy(means, 0, allMeans, 0, centroidCount);
        System.arraycopy(weights, 0, allWeights, 0, centroidCount);
        Arrays.fill(splittable, 0, centroidCount, false);
        if (uniformCollapsed && centroidCount == 1) {
            splittable[0] = true;
        }
        System.arraycopy(bufferMeans, 0, allMeans, centroidCount, bufferCount);
        System.arraycopy(bufferWeights, 0, allWeights, centroidCount, bufferCount);
        System.arraycopy(bufferUniform, 0, splittable, centroidCount, bufferCount);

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
        uniformCollapsed = false;

        int[] order = this.order;
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        sortByMean(order, allMeans, n);

        int outCap = Math.max(n, (int) Math.ceil(compression) + 16);
        ensureOutCapacity(outCap);
        double[] outMeans = this.outMeans;
        double[] outWeights = this.outWeights;
        int outCount = 0;

        double weightSoFar = 0.0;
        double kLeft = scale.k(0.0, compression, totalWeight);
        double curMean = 0.0;
        double curWeight = 0.0;

        for (int i = 0; i < n; i++) {
            int idx = order[i];
            double nextMean = allMeans[idx];
            double rem = allWeights[idx];
            boolean canSplit = splittable[idx];

            if (!canSplit) {
                if (curWeight == 0.0) {
                    curMean = nextMean;
                    curWeight = rem;
                } else {
                    double qRight = (weightSoFar + curWeight + rem) / totalWeight;
                    double kRight = scale.k(qRight, compression, totalWeight);
                    if (kRight - kLeft <= 1.0) {
                        double combined = curWeight + rem;
                        curMean = curMean * (curWeight / combined) + nextMean * (rem / combined);
                        curWeight = combined;
                    } else {
                        if (outCount == outMeans.length) {
                            growOutCapacity();
                            outMeans = this.outMeans;
                            outWeights = this.outWeights;
                        }
                        outMeans[outCount] = curMean;
                        outWeights[outCount] = curWeight;
                        outCount++;
                        weightSoFar += curWeight;
                        kLeft = scale.k(weightSoFar / totalWeight, compression, totalWeight);
                        curMean = nextMean;
                        curWeight = rem;
                    }
                }
            } else {
                while (rem > 0.0) {
                    double qNext = scale.q(kLeft + 1.0, compression, totalWeight);
                    double maxTotalInCur = Math.max(1.0, Math.floor(qNext * totalWeight - weightSoFar));
                    double room = maxTotalInCur - curWeight;
                    if (room <= 0.0 && curWeight > 0.0) {
                        if (outCount == outMeans.length) {
                            growOutCapacity();
                            outMeans = this.outMeans;
                            outWeights = this.outWeights;
                        }
                        outMeans[outCount] = curMean;
                        outWeights[outCount] = curWeight;
                        outCount++;
                        weightSoFar += curWeight;
                        kLeft = scale.k(weightSoFar / totalWeight, compression, totalWeight);
                        curMean = 0.0;
                        curWeight = 0.0;
                    } else {
                        double chunk = (curWeight == 0.0)
                                ? Math.min(rem, Math.max(1.0, maxTotalInCur))
                                : Math.min(rem, room);
                        if (curWeight == 0.0) {
                            curMean = nextMean;
                            curWeight = chunk;
                        } else {
                            double combined = curWeight + chunk;
                            curMean = curMean * (curWeight / combined) + nextMean * (chunk / combined);
                            curWeight = combined;
                        }
                        rem -= chunk;
                    }
                }
            }
        }
        if (curWeight > 0.0) {
            if (outCount == outMeans.length) {
                growOutCapacity();
                outMeans = this.outMeans;
                outWeights = this.outWeights;
            }
            outMeans[outCount] = curMean;
            outWeights[outCount] = curWeight;
            outCount++;
        }

        ensureCentroidCapacity(outCount);
        System.arraycopy(outMeans, 0, means, 0, outCount);
        System.arraycopy(outWeights, 0, weights, 0, outCount);
        centroidCount = outCount;
    }

    private void ensureScratchCapacity(int needed) {
        if (allMeans.length < needed) {
            int newCap = Math.max(needed, allMeans.length << 1);
            allMeans = new double[newCap];
            allWeights = new double[newCap];
            splittable = new boolean[newCap];
            order = new int[newCap];
        }
    }

    private void ensureOutCapacity(int needed) {
        if (outMeans.length < needed) {
            int newCap = Math.max(needed, outMeans.length << 1);
            outMeans = new double[newCap];
            outWeights = new double[newCap];
        }
    }

    private void growOutCapacity() {
        int newCap = outMeans.length << 1;
        outMeans = Arrays.copyOf(outMeans, newCap);
        outWeights = Arrays.copyOf(outWeights, newCap);
    }

    /** Zero-allocation in-place heapsort of {@code order[0..n)} ordered by {@code keys[order[i]]}. */
    private static void sortByMean(int[] order, double[] keys, int n) {
        for (int i = (n >>> 1) - 1; i >= 0; i--) {
            siftDown(order, keys, i, n);
        }
        for (int end = n - 1; end > 0; end--) {
            int tmp = order[0];
            order[0] = order[end];
            order[end] = tmp;
            siftDown(order, keys, 0, end);
        }
    }

    private static void siftDown(int[] order, double[] keys, int root, int size) {
        int value = order[root];
        int half = size >>> 1;
        while (root < half) {
            int child = (root << 1) + 1;
            int right = child + 1;
            int childIdx = order[child];
            if (right < size && compareIndex(order[right], childIdx, keys) > 0) {
                child = right;
                childIdx = order[right];
            }
            if (compareIndex(value, childIdx, keys) >= 0) {
                break;
            }
            order[root] = childIdx;
            root = child;
        }
        order[root] = value;
    }

    private static int compareIndex(int a, int b, double[] keys) {
        int cmp = Double.compare(keys[a], keys[b]);
        return (cmp != 0) ? cmp : Integer.compare(a, b);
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

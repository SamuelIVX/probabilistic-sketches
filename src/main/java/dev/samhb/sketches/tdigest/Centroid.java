package dev.samhb.sketches.tdigest;

/** Weighted summary cluster representing a mean value and sample count. */
public final class Centroid {
    double mean;
    double weight;

    /**
     * Creates a centroid with the given {@code mean} and positive {@code weight}.
     *
     * @param mean cluster mean
     * @param weight cluster weight (&gt; 0)
     */
    public Centroid(double mean, double weight) {
        if (!Double.isFinite(mean)) {
            throw new IllegalArgumentException("mean must be finite: " + mean);
        }
        if (weight <= 0.0 || !Double.isFinite(weight)) {
            throw new IllegalArgumentException("weight must be finite and positive: " + weight);
        }
        this.mean = mean;
        this.weight = weight;
    }

    /**
     * Returns the centroid's mean.
     *
     * @return cluster mean
     */
    public double mean() {
        return mean;
    }

    /**
     * Returns the centroid's weight.
     *
     * @return cluster weight
     */
    public double weight() {
        return weight;
    }
}

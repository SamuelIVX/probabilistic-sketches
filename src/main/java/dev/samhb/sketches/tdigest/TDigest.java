package dev.samhb.sketches.tdigest;

import dev.samhb.sketches.core.QuantileSketch;

/** Mergeable streaming quantile sketch interface. */
public interface TDigest extends QuantileSketch {
    /**
     * Merges all samples/centroids from {@code other} into this digest.
     *
     * @param other non-null digest to merge
     */
    void merge(TDigest other);

    /**
     * Returns the current number of merged centroids (after flushing any buffered samples).
     *
     * @return centroid count
     */
    int centroidCount();

    /**
     * Returns the backing storage footprint in bytes.
     *
     * @return size in bytes
     */
    long sizeInBytes();
}

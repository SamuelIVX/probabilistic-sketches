package dev.samhb.sketches.core;

/** Streaming distinct-element estimator. */
public interface CardinalitySketch extends Sketch {
    /**
     * Returns the estimated number of distinct keys ingested so far.
     *
     * @return estimated cardinality (&gt;= 0.0)
     */
    double estimateCardinality();
}

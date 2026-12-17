package dev.samhb.sketches.core;

/** Value-typed streaming quantile estimator. */
public interface QuantileSketch {
    /**
     * Ingests a single finite double sample.
     *
     * @param value sample value
     */
    void add(double value);

    /**
     * Estimates the value at quantile {@code q} in {@code [0, 1]}.
     *
     * @param q target quantile in {@code [0, 1]}
     * @return estimated quantile value
     */
    double quantile(double q);

    /**
     * Estimates the cumulative fraction of ingested mass {@code <= x}.
     *
     * @param x query threshold
     * @return estimated cumulative probability in {@code [0, 1]}
     */
    double cdf(double x);
}

package dev.samhb.sketches.core;

import java.util.List;
import java.util.Map;

/** Streaming approximate frequency estimator with bounded top-k heavy-hitter tracking. */
public interface FrequencySketch extends Sketch {
    /**
     * Estimates the frequency of {@code key}.
     *
     * @param key non-null key bytes
     * @return estimated occurrence count
     * @throws NullPointerException if {@code key} is null
     */
    long estimateCount(byte[] key);

    /**
     * Returns the top-k heavy hitters tracked since construction (k is fixed at construction time).
     *
     * @return list of (key, estimatedCount) entries
     */
    List<Map.Entry<byte[], Long>> heavyHitters();
}

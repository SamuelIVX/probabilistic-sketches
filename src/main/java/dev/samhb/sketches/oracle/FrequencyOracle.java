package dev.samhb.sketches.oracle;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Exact frequency oracle backed by a content-keyed {@link HashMap}. */
public final class FrequencyOracle {
    private final Map<ByteKey, Long> counts = new HashMap<>();
    private long totalMass;

    /**
     * Increments the exact count for {@code key} (defensively copied on first insert).
     *
     * @param key non-null key bytes
     * @throws NullPointerException if {@code key} is null
     */
    public void add(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        ByteKey lookup = new ByteKey(key, false);
        Long prev = counts.get(lookup);
        if (prev == null) {
            counts.put(new ByteKey(key, true), 1L);
        } else {
            counts.put(lookup, prev + 1L);
        }
        totalMass++;
    }

    /**
     * Returns the exact number of times {@code key} was ingested.
     *
     * @param key non-null key bytes
     * @return exact count (0 if never seen)
     * @throws NullPointerException if {@code key} is null
     */
    public long count(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        return counts.getOrDefault(new ByteKey(key, false), 0L);
    }

    /**
     * Returns the total number of ingested elements across all keys.
     *
     * @return total mass
     */
    public long totalMass() {
        return totalMass;
    }

    /**
     * Returns the estimated retained memory footprint in bytes based on distinct entry count.
     *
     * @return estimated retained bytes (64 bytes per distinct entry)
     */
    public long sizeInBytes() {
        return (long) counts.size() * 64L;
    }
}

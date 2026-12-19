package dev.samhb.sketches.oracle;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/** Exact distinct-element oracle backed by a content-keyed {@link HashSet}. */
public final class CardinalityOracle {
    private final Set<ByteKey> seen = new HashSet<>();

    /**
     * Records a key (defensively copied) into the exact set.
     *
     * @param key non-null key bytes
     * @throws NullPointerException if {@code key} is null
     */
    public void add(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        seen.add(new ByteKey(key, true));
    }

    /**
     * Returns the exact number of distinct keys ingested.
     *
     * @return distinct key count
     */
    public long distinctCount() {
        return seen.size();
    }

    /**
     * Returns the estimated retained memory footprint in bytes based on current entry count.
     *
     * @return estimated retained bytes (48 bytes per distinct entry)
     */
    public long sizeInBytes() {
        return (long) seen.size() * 48L;
    }
}

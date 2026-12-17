package dev.samhb.sketches.core;

/** Approximate set membership filter supporting insertions and deletions. */
public interface MembershipFilter extends Sketch {
    /**
     * Returns {@code true} if {@code key} may be present in the filter (never false negatives for
     * inserted and undeleted keys).
     *
     * @param key non-null key bytes
     * @return {@code true} if possibly present, {@code false} if definitely absent
     */
    boolean mightContain(byte[] key);

    /**
     * Removes one matching fingerprint for a key known to be present.
     *
     * @param key non-null key bytes
     * @return {@code true} if a matching fingerprint was removed
     */
    boolean delete(byte[] key);
}

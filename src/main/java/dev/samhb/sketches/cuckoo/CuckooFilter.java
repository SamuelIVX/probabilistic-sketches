package dev.samhb.sketches.cuckoo;

import dev.samhb.sketches.core.MembershipFilter;
import dev.samhb.sketches.hashing.Hasher;
import java.util.Objects;
import java.util.Random;

/**
 * Fan et al. (2014) Cuckoo filter supporting approximate membership tests, deletions (for
 * known-present keys), and deterministic seeded eviction with rollback on insertion failure.
 */
public final class CuckooFilter implements MembershipFilter {
    public static final int MAX_KICKS = 500;

    /** Thrown when an insertion exceeds {@link #MAX_KICKS} relocations without finding a free slot. */
    public static final class InsertionFailure extends RuntimeException {
        private final double loadFactor;

        /**
         * Creates an insertion-failure exception recording the occupancy at failure.
         *
         * @param loadFactor current table load factor
         */
        public InsertionFailure(double loadFactor) {
            super("Cuckoo filter insertion failed at loadFactor=" + loadFactor);
            this.loadFactor = loadFactor;
        }

        /**
         * Returns the table load factor when insertion failed.
         *
         * @return load factor in {@code [0, 1]}
         */
        public double loadFactor() {
            return loadFactor;
        }
    }

    private final int nb;
    private final int b;
    private final int mask;
    private final int fBits;
    private final int fpMask;
    private final FingerprintTable table;
    private final Hasher hasher;
    private final Random rng;
    private final long[] hashOut = new long[2];
    private final int[] kickBuckets = new int[MAX_KICKS];
    private final int[] kickSlots = new int[MAX_KICKS];
    private final int[] kickOldFps = new int[MAX_KICKS];
    private long inserted;

    /**
     * Creates a Cuckoo filter with a default eviction seed.
     *
     * @param capacity target item capacity (&gt; 0)
     * @param params non-null fingerprint/bucket parameters
     * @param hasher non-null 128-bit hasher
     */
    public CuckooFilter(long capacity, CuckooParams params, Hasher hasher) {
        this(capacity, params, hasher, 0L);
    }

    /**
     * Creates a Cuckoo filter with an explicit seed for deterministic eviction choices.
     *
     * @param capacity target item capacity (&gt; 0)
     * @param params non-null fingerprint/bucket parameters
     * @param hasher non-null 128-bit hasher
     * @param evictionSeed RNG seed controlling eviction choices
     */
    public CuckooFilter(long capacity, CuckooParams params, Hasher hasher, long evictionSeed) {
        if (capacity <= 0L) {
            throw new IllegalArgumentException("capacity must be positive: " + capacity);
        }
        Objects.requireNonNull(params, "params must not be null");
        this.hasher = Objects.requireNonNull(hasher, "hasher must not be null");
        this.b = params.bucketSize();
        this.fBits = params.fingerprintBits();
        this.fpMask = (fBits == 31) ? 0x7FFF_FFFF : ((1 << fBits) - 1);

        long rawBuckets = (capacity - 1L) / b + 1L;
        if (rawBuckets > (1L << 30)) {
            throw new IllegalArgumentException("capacity requires > 2^30 buckets: " + capacity);
        }
        int ceilBuckets = (int) Math.max(1L, rawBuckets);
        this.nb = (ceilBuckets <= 1) ? 1 : (Integer.highestOneBit(ceilBuckets - 1) << 1);
        this.mask = this.nb - 1;
        this.table = new FingerprintTable(this.nb, this.b, this.fBits);
        this.rng = new Random(evictionSeed);
    }

    @Override
    public void add(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        hasher.hash128(key, 0, key.length, hashOut);
        int fp = fingerprintFromHash(hashOut[1]);
        int i1 = (int) hashOut[0] & mask;
        int i2 = alternateBucket(i1, fp);

        if (table.tryInsert(i1, fp) || table.tryInsert(i2, fp)) {
            inserted++;
            return;
        }

        int i = rng.nextBoolean() ? i1 : i2;

        for (int n = 0; n < MAX_KICKS; n++) {
            int slot = rng.nextInt(b);
            kickBuckets[n] = i;
            kickSlots[n] = slot;
            kickOldFps[n] = table.getSlot(i, slot);
            fp = table.swapSlot(i, slot, fp);
            i = alternateBucket(i, fp);
            if (table.tryInsert(i, fp)) {
                inserted++;
                return;
            }
        }

        for (int n = MAX_KICKS - 1; n >= 0; n--) {
            table.setSlot(kickBuckets[n], kickSlots[n], kickOldFps[n]);
        }
        throw new InsertionFailure(loadFactor());
    }

    @Override
    public boolean mightContain(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        hasher.hash128(key, 0, key.length, hashOut);
        int fp = fingerprintFromHash(hashOut[1]);
        int i1 = (int) hashOut[0] & mask;
        int i2 = alternateBucket(i1, fp);
        return table.contains(i1, fp) || table.contains(i2, fp);
    }

    /**
     * Deletes one occurrence of a <strong>known-present</strong> key.
     *
     * <p><strong>Precondition:</strong> Deleting a key that was never inserted (or deleting more
     * times than it was inserted) can remove a colliding key's fingerprint and introduce false
     * negatives. Duplicate inserts consume separate slots (multiset semantics). Not thread-safe.
     *
     * @param key non-null key previously inserted and not yet deleted
     * @return {@code true} if a matching fingerprint was removed
     */
    @Override
    public boolean delete(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        hasher.hash128(key, 0, key.length, hashOut);
        int fp = fingerprintFromHash(hashOut[1]);
        int i1 = (int) hashOut[0] & mask;
        int i2 = alternateBucket(i1, fp);
        if (table.removeOne(i1, fp) || table.removeOne(i2, fp)) {
            inserted--;
            return true;
        }
        return false;
    }

    /**
     * Returns the current table load factor {@code inserted / (nb * b)}.
     *
     * @return occupancy in {@code [0, 1]}
     */
    public double loadFactor() {
        return (double) inserted / ((long) nb * b);
    }

    /**
     * Returns the power-of-two bucket count.
     *
     * @return bucket count {@code nb}
     */
    public int bucketCount() {
        return nb;
    }

    @Override
    public long sizeInBytes() {
        long workspaceBytes =
                (long) hashOut.length * Long.BYTES
                        + ((long) kickBuckets.length + kickSlots.length + kickOldFps.length)
                                * Integer.BYTES;
        return table.sizeInBytes() + workspaceBytes;
    }

    /**
     * Computes the XOR-reversible alternate bucket. Note: when the masked hash of {@code fp} is
     * {@code 0}, this returns {@code bucket} itself (single-bucket degeneracy, preserving XOR
     * reversibility).
     */
    int alternateBucket(int bucket, int fp) {
        return bucket ^ ((int) hasher.hashLong(fp) & mask);
    }

    int fingerprintFromHash(long lane) {
        // Uniformly map onto [1, 2^f - 1] (0 is reserved as the empty-slot sentinel).
        return (int) Long.remainderUnsigned(lane, fpMask) + 1;
    }
}

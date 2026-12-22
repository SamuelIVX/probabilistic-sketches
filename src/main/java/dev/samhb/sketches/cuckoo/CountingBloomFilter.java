package dev.samhb.sketches.cuckoo;

import dev.samhb.sketches.core.MembershipFilter;
import dev.samhb.sketches.hashing.Hasher;
import java.util.Objects;

/**
 * Counting Bloom filter backed by unsigned 8-bit ({@code byte[]}) counters and
 * Kirsch-Mitzenmacher double hashing. Supports safe deletions and fail-closed overflow checks.
 */
public final class CountingBloomFilter implements MembershipFilter {
    private static final double LN2 = Math.log(2.0);
    private static final double LN2_SQ = LN2 * LN2;
    private static final int MAX_COUNT = 255;

    private final byte[] counters;
    private final int slotCount;
    private final int hashCount;
    private final Hasher hasher;
    private final long[] hashOut = new long[2];

    /**
     * Creates a Counting Bloom filter sized for {@code expectedInsertions} at target
     * false-positive rate {@code targetFpRate}.
     *
     * @param expectedInsertions expected distinct keys (&gt; 0)
     * @param targetFpRate target false-positive probability in {@code (0, 1)}
     * @param hasher non-null 128-bit hasher
     */
    public CountingBloomFilter(long expectedInsertions, double targetFpRate, Hasher hasher) {
        if (expectedInsertions <= 0L) {
            throw new IllegalArgumentException(
                    "expectedInsertions must be positive: " + expectedInsertions);
        }
        if (!(targetFpRate > 0.0 && targetFpRate < 1.0)) {
            throw new IllegalArgumentException(
                    "targetFpRate must be in (0, 1): " + targetFpRate);
        }
        this.hasher = Objects.requireNonNull(hasher, "hasher must not be null");

        double rawSlots = -expectedInsertions * Math.log(targetFpRate) / LN2_SQ;
        long slots = Math.max(64L, (long) Math.ceil(rawSlots));
        if (slots > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "required counter array exceeds max array length: " + slots);
        }
        this.slotCount = (int) slots;
        this.counters = new byte[this.slotCount];
        this.hashCount = Math.max(1, (int) Math.round(((double) this.slotCount / expectedInsertions) * LN2));
    }

    @Override
    public void add(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        hasher.hash128(key, 0, key.length, hashOut);
        long h1 = hashOut[0];
        long h2 = hashOut[1] | 1L;
        long m = slotCount;
        for (int i = 0; i < hashCount; i++) {
            int pos = (int) Long.remainderUnsigned(h1 + (long) i * h2, m);
            int cur = counters[pos] & 0xFF;
            if (cur == MAX_COUNT) {
                for (int j = 0; j < i; j++) {
                    int prev = (int) Long.remainderUnsigned(h1 + (long) j * h2, m);
                    counters[prev] = (byte) ((counters[prev] & 0xFF) - 1);
                }
                throw new ArithmeticException("CountingBloomFilter counter overflow at slot " + pos);
            }
            counters[pos] = (byte) (cur + 1);
        }
    }

    @Override
    public boolean mightContain(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        hasher.hash128(key, 0, key.length, hashOut);
        long h1 = hashOut[0];
        long h2 = hashOut[1] | 1L;
        long m = slotCount;
        for (int i = 0; i < hashCount; i++) {
            int pos = (int) Long.remainderUnsigned(h1 + (long) i * h2, m);
            if (counters[pos] == 0) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean delete(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        hasher.hash128(key, 0, key.length, hashOut);
        long h1 = hashOut[0];
        long h2 = hashOut[1] | 1L;
        long m = slotCount;
        for (int i = 0; i < hashCount; i++) {
            int pos = (int) Long.remainderUnsigned(h1 + (long) i * h2, m);
            int cur = counters[pos] & 0xFF;
            if (cur == 0) {
                for (int j = 0; j < i; j++) {
                    int prev = (int) Long.remainderUnsigned(h1 + (long) j * h2, m);
                    counters[prev] = (byte) ((counters[prev] & 0xFF) + 1);
                }
                return false;
            }
            counters[pos] = (byte) (cur - 1);
        }
        return true;
    }

    /**
     * Merges {@code other} into this filter via element-wise counter addition. Both filters must
     * share identical slot count, hash count, hash function, and seed. Fails closed before
     * mutating any counter if any sum would exceed {@code 255}.
     *
     * @param other non-null Counting Bloom filter with matching dimensions, hash function, and seed
     */
    public void merge(CountingBloomFilter other) {
        Objects.requireNonNull(other, "other must not be null");
        if (other.slotCount != this.slotCount || other.hashCount != this.hashCount) {
            throw new IllegalArgumentException(
                    "dimension mismatch: this=("
                            + this.slotCount
                            + " slots, k="
                            + this.hashCount
                            + "), other=("
                            + other.slotCount
                            + " slots, k="
                            + other.hashCount
                            + ")");
        }
        Hasher.requireCompatible(this.hasher, other.hasher);
        for (int i = 0; i < slotCount; i++) {
            if ((this.counters[i] & 0xFF) + (other.counters[i] & 0xFF) > MAX_COUNT) {
                throw new ArithmeticException("CountingBloomFilter overflow on merge at slot " + i);
            }
        }
        for (int i = 0; i < slotCount; i++) {
            this.counters[i] = (byte) ((this.counters[i] & 0xFF) + (other.counters[i] & 0xFF));
        }
    }

    /** Returns the number of 8-bit counter slots allocated. */
    public int slotCount() {
        return slotCount;
    }

    /** Returns the number of double-hashed probes {@code k} per key. */
    public int hashCount() {
        return hashCount;
    }

    @Override
    public long sizeInBytes() {
        return (long) counters.length + (long) hashOut.length * Long.BYTES;
    }

    int getCounterForTest(int idx) {
        return counters[idx] & 0xFF;
    }

    void setCounterForTest(int idx, int value) {
        counters[idx] = (byte) value;
    }
}

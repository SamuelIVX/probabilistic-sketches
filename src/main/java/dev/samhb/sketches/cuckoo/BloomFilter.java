package dev.samhb.sketches.cuckoo;

import dev.samhb.sketches.core.MembershipFilter;
import dev.samhb.sketches.hashing.Hasher;
import java.util.Objects;

/**
 * Standard Bloom filter baseline backed by a primitive {@code long[]} bitset with
 * Kirsch-Mitzenmacher double hashing. Paired with {@link CuckooFilter} for space, lookup, and
 * deletion comparisons.
 */
public final class BloomFilter implements MembershipFilter {
    private static final double LN2 = Math.log(2.0);
    private static final double LN2_SQ = LN2 * LN2;

    private final long[] words;
    private final long bitCount;
    private final int hashCount;
    private final Hasher hasher;
    private final long[] hashOut = new long[2];

    /**
     * Creates a Bloom filter sized for {@code expectedInsertions} at target false-positive rate
     * {@code targetFpRate}.
     *
     * @param expectedInsertions expected distinct keys (&gt; 0)
     * @param targetFpRate target false-positive probability in {@code (0, 1)}
     * @param hasher non-null 128-bit hasher
     */
    public BloomFilter(long expectedInsertions, double targetFpRate, Hasher hasher) {
        if (expectedInsertions <= 0L) {
            throw new IllegalArgumentException(
                    "expectedInsertions must be positive: " + expectedInsertions);
        }
        if (!(targetFpRate > 0.0 && targetFpRate < 1.0)) {
            throw new IllegalArgumentException(
                    "targetFpRate must be in (0, 1): " + targetFpRate);
        }
        this.hasher = Objects.requireNonNull(hasher, "hasher must not be null");

        double rawBits = -expectedInsertions * Math.log(targetFpRate) / LN2_SQ;
        long bits = Math.max(64L, (long) Math.ceil(rawBits));
        long numWords = (bits - 1L) / Long.SIZE + 1L;
        if (numWords > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "required bitset exceeds max array length: " + numWords);
        }
        this.words = new long[(int) numWords];
        this.bitCount = (long) words.length * Long.SIZE;
        this.hashCount = Math.max(1, (int) Math.round(((double) this.bitCount / expectedInsertions) * LN2));
    }

    @Override
    public void add(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        hasher.hash128(key, 0, key.length, hashOut);
        long h1 = hashOut[0];
        long h2 = hashOut[1] | 1L;
        for (int i = 0; i < hashCount; i++) {
            long bit = Long.remainderUnsigned(h1 + (long) i * h2, bitCount);
            words[wordIndex(bit)] |= bitMask(bit);
        }
    }

    @Override
    public boolean mightContain(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        hasher.hash128(key, 0, key.length, hashOut);
        long h1 = hashOut[0];
        long h2 = hashOut[1] | 1L;
        for (int i = 0; i < hashCount; i++) {
            long bit = Long.remainderUnsigned(h1 + (long) i * h2, bitCount);
            if ((words[wordIndex(bit)] & bitMask(bit)) == 0L) {
                return false;
            }
        }
        return true;
    }

    static int wordIndex(long bitIndex) {
        return (int) (bitIndex >>> 6);
    }

    static long bitMask(long bitIndex) {
        return 1L << bitIndex;
    }

    /**
     * Standard Bloom filters cannot delete items safely without risking false negatives.
     *
     * @throws UnsupportedOperationException always
     */
    @Override
    public boolean delete(byte[] key) {
        throw new UnsupportedOperationException("BloomFilter does not support delete");
    }

    /**
     * Merges {@code other} into this filter via bitwise OR. Both filters must share identical bit
     * count, hash count, and compatible hash identity/seed. Single-threaded; do not mutate
     * concurrently.
     *
     * @param other non-null Bloom filter with matching dimensions and compatible hasher
     */
    public void merge(BloomFilter other) {
        Objects.requireNonNull(other, "other must not be null");
        if (other.bitCount != this.bitCount || other.hashCount != this.hashCount) {
            throw new IllegalArgumentException(
                    "dimension mismatch: this=("
                            + this.bitCount
                            + " bits, k="
                            + this.hashCount
                            + "), other=("
                            + other.bitCount
                            + " bits, k="
                            + other.hashCount
                            + ")");
        }
        Hasher.requireCompatible(this.hasher, other.hasher);
        for (int i = 0; i < words.length; i++) {
            this.words[i] |= other.words[i];
        }
    }

    /** Returns the total number of bits allocated (rounded up to 64-bit words). */
    public long bitCount() {
        return bitCount;
    }

    /** Returns the number of double-hashed bit probes {@code k} per key. */
    public int hashCount() {
        return hashCount;
    }

    /** Returns the configured {@link Hasher} instance. */
    public Hasher hasher() {
        return hasher;
    }

    /** Returns a defensive copy of the backing {@code long[]} bitset words. */
    public long[] copyWords() {
        return words.clone();
    }

    private static final int MAX_HASH_COUNT = 1_000;

    /** Maximum valid probe count {@code k} for a Bloom filter with {@code bitCount} bits. */
    public static int maxHashCount(long bitCount) {
        long fromBits = Math.max(1L, Math.round((double) bitCount * LN2));
        return (int) Math.min(MAX_HASH_COUNT, fromBits);
    }

    /**
     * Reconstructs a {@link BloomFilter} from a raw {@code long[]} bitset snapshot.
     */
    public static BloomFilter fromWords(
            long bitCount, int hashCount, Hasher hasher, long[] words) {
        Objects.requireNonNull(hasher, "hasher must not be null");
        Objects.requireNonNull(words, "words must not be null");
        if (words.length == 0) {
            throw new IllegalArgumentException("words must not be empty");
        }
        if (bitCount != (long) words.length * Long.SIZE) {
            throw new IllegalArgumentException(
                    "bitCount mismatch: expected "
                            + ((long) words.length * Long.SIZE)
                            + ", got "
                            + bitCount);
        }
        int maxHashes = maxHashCount(bitCount);
        if (hashCount < 1 || hashCount > maxHashes) {
            throw new IllegalArgumentException(
                    "hashCount must be in [1, " + maxHashes + "]: " + hashCount);
        }
        return new BloomFilter(words.clone(), bitCount, hashCount, hasher);
    }

    private BloomFilter(long[] words, long bitCount, int hashCount, Hasher hasher) {
        this.words = words;
        this.bitCount = bitCount;
        this.hashCount = hashCount;
        this.hasher = hasher;
    }

    @Override
    public long sizeInBytes() {
        return (long) words.length * Long.BYTES + (long) hashOut.length * Long.BYTES;
    }
}

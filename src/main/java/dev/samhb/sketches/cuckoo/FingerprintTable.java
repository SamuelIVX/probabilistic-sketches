package dev.samhb.sketches.cuckoo;

import java.util.Objects;

/**
 * Bit-packed table storing {@code numBuckets * bucketSize} fingerprints of {@code fBits} bits each
 * (with {@code 0} reserved to denote an empty slot) in a primitive {@code long[]}.
 */
public final class FingerprintTable {
    private final int numBuckets;
    private final int bucketSize;
    private final int fBits;
    private final long fpMask;
    private final long[] words;

    /**
     * Allocates a zero-initialized (all empty) packed fingerprint table.
     *
     * @param numBuckets number of buckets (&gt; 0)
     * @param bucketSize slots per bucket (&gt; 0)
     * @param fBits fingerprint bit width in {@code [1, 31]}
     */
    public FingerprintTable(int numBuckets, int bucketSize, int fBits) {
        if (numBuckets <= 0 || bucketSize <= 0) {
            throw new IllegalArgumentException(
                    "numBuckets and bucketSize must be positive: " + numBuckets + ", " + bucketSize);
        }
        if (fBits < 1 || fBits > CuckooParams.MAX_FINGERPRINT_BITS) {
            throw new IllegalArgumentException("fBits must be in [1, 31]: " + fBits);
        }
        long totalBits = Math.multiplyExact(Math.multiplyExact((long) numBuckets, bucketSize), fBits);
        long numLongs = (totalBits - 1L) / 64L + 1L;
        if (numLongs > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("table exceeds addressable array size");
        }
        this.numBuckets = numBuckets;
        this.bucketSize = bucketSize;
        this.fBits = fBits;
        this.fpMask = (1L << fBits) - 1L;
        this.words = new long[(int) numLongs];
    }

    /**
     * Reads the fingerprint stored at {@code (bucket, slot)}. Returns {@code 0} if empty.
     *
     * @param bucket bucket index in {@code [0, numBuckets)}
     * @param slot slot index in {@code [0, bucketSize)}
     * @return stored fingerprint (0 denotes empty)
     */
    public int getSlot(int bucket, int slot) {
        Objects.checkIndex(bucket, numBuckets);
        Objects.checkIndex(slot, bucketSize);
        long bitOffset = (((long) bucket * bucketSize) + slot) * fBits;
        int wordIdx = (int) (bitOffset >>> 6);
        int bitInWord = (int) (bitOffset & 63L);
        if (bitInWord + fBits <= 64) {
            return (int) ((words[wordIdx] >>> bitInWord) & fpMask);
        }
        int loBits = 64 - bitInWord;
        long lo = words[wordIdx] >>> bitInWord;
        long hi = words[wordIdx + 1] << loBits;
        return (int) ((lo | hi) & fpMask);
    }

    /**
     * Writes {@code fp} into {@code (bucket, slot)}.
     *
     * @param bucket bucket index in {@code [0, numBuckets)}
     * @param slot slot index in {@code [0, bucketSize)}
     * @param fp fingerprint value masked to {@code fBits}
     */
    public void setSlot(int bucket, int slot, int fp) {
        Objects.checkIndex(bucket, numBuckets);
        Objects.checkIndex(slot, bucketSize);
        long val = ((long) fp) & fpMask;
        long bitOffset = (((long) bucket * bucketSize) + slot) * fBits;
        int wordIdx = (int) (bitOffset >>> 6);
        int bitInWord = (int) (bitOffset & 63L);
        if (bitInWord + fBits <= 64) {
            long mask = fpMask << bitInWord;
            words[wordIdx] = (words[wordIdx] & ~mask) | (val << bitInWord);
            return;
        }
        int loBits = 64 - bitInWord;
        int hiBits = fBits - loBits;
        long loMask = fpMask << bitInWord;
        words[wordIdx] = (words[wordIdx] & ~loMask) | (val << bitInWord);
        long hiMask = (1L << hiBits) - 1L;
        words[wordIdx + 1] = (words[wordIdx + 1] & ~hiMask) | (val >>> loBits);
    }

    /**
     * Swaps {@code fp} into {@code (bucket, slot)} and returns the previously stored fingerprint.
     *
     * @param bucket bucket index
     * @param slot slot index
     * @param fp new non-zero fingerprint
     * @return evicted fingerprint
     */
    public int swapSlot(int bucket, int slot, int fp) {
        int old = getSlot(bucket, slot);
        setSlot(bucket, slot, fp);
        return old;
    }

    /**
     * Inserts {@code fp} into the first empty slot of {@code bucket}.
     *
     * @param bucket bucket index
     * @param fp non-zero fingerprint
     * @return {@code true} if placed into an empty slot, {@code false} if bucket is full
     */
    public boolean tryInsert(int bucket, int fp) {
        for (int s = 0; s < bucketSize; s++) {
            if (getSlot(bucket, s) == 0) {
                setSlot(bucket, s, fp);
                return true;
            }
        }
        return false;
    }

    /**
     * Returns {@code true} if {@code fp} is present in any slot of {@code bucket}.
     *
     * @param bucket bucket index
     * @param fp non-zero fingerprint
     * @return {@code true} if found
     */
    public boolean contains(int bucket, int fp) {
        for (int s = 0; s < bucketSize; s++) {
            if (getSlot(bucket, s) == fp) {
                return true;
            }
        }
        return false;
    }

    /**
     * Removes one occurrence of {@code fp} from {@code bucket}.
     *
     * @param bucket bucket index
     * @param fp non-zero fingerprint
     * @return {@code true} if a matching slot was cleared
     */
    public boolean removeOne(int bucket, int fp) {
        for (int s = 0; s < bucketSize; s++) {
            if (getSlot(bucket, s) == fp) {
                setSlot(bucket, s, 0);
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the backing storage footprint in bytes.
     *
     * @return backing {@code long[]} size in bytes
     */
    public long sizeInBytes() {
        return (long) words.length * Long.BYTES;
    }
}

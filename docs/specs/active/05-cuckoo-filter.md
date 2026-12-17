# Spec: Cuckoo Filter Approximate Membership

## Objective
Implement a Cuckoo filter: a bucketed table of short fingerprints using partial-key cuckoo hashing
(two candidate buckets per item, the second derivable from the first and the fingerprint alone),
supporting insert with random eviction, lookup, and — unlike a Bloom filter — delete. The measured
false-positive rate must track the prediction ε ≈ 2b/2^f from fingerprint length f and bucket size
b, and the achievable load factor before insertion failure must be measured, not assumed. The
harness (06) verifies both.

## Scope
- Package / Module: `probabilistic-sketches` / `src/main/java/dev/samhb/sketches/cuckoo`
- Modifies (creates):
  - `src/main/java/dev/samhb/sketches/cuckoo/CuckooFilter.java`
  - `src/main/java/dev/samhb/sketches/cuckoo/FingerprintTable.java` (packed fingerprint storage)
  - `src/main/java/dev/samhb/sketches/cuckoo/CuckooParams.java` (target ε → f, b)
  - `src/test/java/dev/samhb/sketches/cuckoo/CuckooFilterTest.java`
- Off-limits: `01-sketch-foundations-and-hashing.md` owns `Hasher`, `MembershipFilter`, and the
  streams — consume, do not modify. `06-experimental-harness.md` owns the f/load-factor FP-rate
  sweep; `07-jmh-benchmark-suite.md` owns the lookup-throughput benchmark. A standard Bloom filter
  for head-to-head comparison is a shortlist stretch goal, NOT part of this spec.

## Non-Goals
- No counting cuckoo filter or dynamic resizing on insertion failure (report failure + measured load).
- No Bloom filter here (stretch goal, separate).
- No concurrent/thread-safe variant.

## Invariants
1. Bucket count `nb` is always a power of two $\ge 1$, and every stored fingerprint is strictly non-zero (`fp != 0`, since `0` denotes an empty slot).
2. Partial-key XOR symmetry holds for all buckets and fingerprints: $i_2 = i_1 \oplus \text{index}(\text{fp})$ and $i_1 = i_2 \oplus \text{index}(\text{fp})$.
3. For every successfully inserted and not-yet-deleted key, at least one matching fingerprint resides in bucket $i_1$ or bucket $i_2$ (zero false negatives), provided `delete(key)` is only invoked on keys known to have been inserted (deleting an absent key that collides in fingerprint and bucket can evict an inserted key's fingerprint).
4. Failed insertions (`InsertionFailure` after `MAX_KICKS`) never alter `inserted` count or corrupt existing entries (a displaced fingerprint is never dropped on failure; either rollback or stash-free atomic/restorable eviction).

## Requirements
1. WHEN `CuckooParams.forFalsePositiveRate(epsilon, b)` is called, THE SYSTEM SHALL choose fingerprint length f = ⌈log2(2b/ε)⌉ bits and report the predicted ε ≈ 2b/2^f for that f.
2. WHEN an item is inserted, THE SYSTEM SHALL compute a fingerprint and two candidate buckets i1 = hash(key) mod nb and i2 = i1 XOR (hash(fingerprint) mod nb), placing the fingerprint in whichever candidate has a free slot.
3. WHEN both candidate buckets are full on insert, THE SYSTEM SHALL evict a random fingerprint from one candidate, relocate it to its alternate bucket, and repeat up to a max-kick cap (default 500).
4. WHEN the max-kick cap is reached, THE SYSTEM SHALL report insertion failure and record the load factor at which it occurred, without corrupting existing entries.
5. WHEN `mightContain(key)` is queried, THE SYSTEM SHALL return true iff the key's fingerprint is present in either candidate bucket, and SHALL never return false for a key that was successfully inserted and not deleted (no false negatives).
6. WHEN a key known to be present is deleted, THE SYSTEM SHALL remove exactly one matching fingerprint from a candidate bucket and subsequent `mightContain` for that key SHALL depend only on remaining duplicate fingerprints (callers MUST NOT invoke `delete` on absent keys because fingerprint/bucket collisions cannot be distinguished without exact state).
7. WHEN 10^6 distinct keys are inserted into a filter sized for target load α ∈ [0.85, 0.95] (or at recorded load α) and 10^6 never-inserted keys are queried across ≥ 10 seeded trials (pooled ≥ 10^7 queries), THE SYSTEM SHALL exhibit a pooled measured false-positive rate within ±20% of the load-aware prediction 2bα/2^f (and each single 10^6-query trial within its 99% binomial confidence interval), across f ∈ {8,12,16} at b = 4.
8. WHEN insertions proceed, THE SYSTEM SHALL achieve a load factor of at least 0.90 before insertion failure at b = 4 (target ~0.95), and SHALL report the actual failure load.
9. WHEN i2 is computed from i1 and the fingerprint, THE SYSTEM SHALL recover i1 from i2 by the same XOR (partial-key symmetry), so relocation needs only the stored fingerprint, not the original key.
10. WHEN the number of buckets nb is set, THE SYSTEM SHALL round nb up to a power of two so the XOR-based alternate-bucket computation stays within range.

## Failure Modes & Edge Cases
1. WHEN `CuckooParams.forFalsePositiveRate(epsilon, b)` is called with `epsilon <= 0.0 || epsilon >= 1.0 || Double.isNaN(epsilon)` or `b <= 0` or when the derived `f = ⌈log2(2b/ε)⌉` exceeds `31` bits (the `int` fingerprint bound), THE SYSTEM SHALL throw `IllegalArgumentException`.
2. WHEN `CuckooFilter` is constructed with `capacity <= 0`, `params == null`, or `hasher == null`, or when `add`/`mightContain`/`delete` receives `null`, THE SYSTEM SHALL throw `IllegalArgumentException` or `NullPointerException`.
3. WHEN `fingerprint(key)` masks down to `0`, THE SYSTEM SHALL force it non-zero (e.g. `fp == 0 ? 1 : fp`) so an inserted item is never indistinguishable from an empty slot.
4. WHEN `delete(key)` is called on an empty filter or for a non-colliding absent key, THE SYSTEM SHALL return `false` without modifying any bucket or decrementing `inserted` (callers MUST only invoke `delete` on keys known to be present, since a colliding absent key cannot be distinguished from a stored fingerprint).
5. WHEN `add(key)` hits `MAX_KICKS` without finding a free slot, THE SYSTEM SHALL throw `InsertionFailure(loadFactor())` and preserve all previously inserted keys (zero false negatives on existing keys).

## Acceptance Criteria
- **AC1 (R1, R10):** `CuckooParams.forFalsePositiveRate(epsilon, b)` computes $f = \lceil \log_2(2b/\varepsilon) \rceil$ and `nb` rounds up to a power of two.
- **AC2 (R2–R4, R9):** `i2 = i1 ^ index(fpBytes(fp))` is involutive, eviction relocates up to `MAX_KICKS = 500`, and `InsertionFailure` reports failure load without losing existing keys.
- **AC3 (R5–R6):** Zero false negatives across all inserted-and-not-deleted keys (assuming `delete(key)` is only called on keys known to be present); `delete(key)` removes at most one matching fingerprint, decrements `inserted`, and preserves duplicate/other keys.
- **AC4 (R7–R8):** Across $f \in \{8, 12, 16\}$ at $b = 4$ and recorded load $\alpha$ (e.g. $\alpha \in [0.85, 0.95]$), pooled measured FP-rate across $\ge 10$ trials ($\ge 10^7$ queries) is within $\pm 20\%$ of $2b\alpha / 2^f$ (with single-trial rates within the 99% binomial CI), and achievable load factor before failure is $\ge 0.90$.
- **AC5 (FM1–FM5):** Invalid parameters and `null` keys fail closed; `fp == 0` is prevented; `delete` on absent keys returns `false`.

## Design
```java
package dev.samhb.sketches.cuckoo;

public record CuckooParams(int fingerprintBits, int bucketSize) {
    public static CuckooParams forFalsePositiveRate(double epsilon, int b) {
        if (epsilon <= 0.0 || epsilon >= 1.0 || Double.isNaN(epsilon) || b <= 0) {
            throw new IllegalArgumentException("epsilon must be in (0, 1) and b > 0");
        }
        if ((2.0 * b) / (double) (1L << 31) > epsilon) {
            throw new IllegalArgumentException("target epsilon requires > 31 fingerprint bits");
        }
        int f = Math.max(1, (int) Math.ceil(Math.log((2.0 * b) / epsilon) / Math.log(2) - 1e-12)); // R1
        while (f < 31 && (2.0 * b) / (double) (1L << f) > epsilon) f++;
        return new CuckooParams(f, b);
    }
    public double predictedFpRate() { return (2.0 * bucketSize) / (1L << fingerprintBits); }
}

public final class CuckooFilter implements MembershipFilter {
    private final int nb;              // bucket count, power of two (R10)
    private final int b;               // slots per bucket
    private final int fBits;
    private final FingerprintTable table;
    private final Hasher hasher;
    private final java.util.Random rng; // seeded from evictionSeed (or default)
    private long inserted;
    private static final int MAX_KICKS = 500;

    public CuckooFilter(long capacity, CuckooParams params, Hasher hasher);
    public CuckooFilter(long capacity, CuckooParams params, Hasher hasher, long evictionSeed); // deterministic eviction for reproducible trials

    @Override public void add(byte[] key) {                     // insert; may throw on R4
        int fp = fingerprint(key);
        int i1 = index(key);
        int i2 = i1 ^ index(fpBytes(fp));                       // R2, R9
        if (table.tryInsert(i1, fp) || table.tryInsert(i2, fp)) { inserted++; return; }
        int i = rng.nextBoolean() ? i1 : i2;
        int[] kickBuckets = new int[MAX_KICKS];
        int[] kickSlots   = new int[MAX_KICKS];
        int[] kickOldFps  = new int[MAX_KICKS];
        for (int n = 0; n < MAX_KICKS; n++) {                   // R3
            int slot = rng.nextInt(b);
            kickBuckets[n] = i;
            kickSlots[n]   = slot;
            kickOldFps[n]  = table.getSlot(i, slot);
            fp = table.swapSlot(i, slot, fp);
            i  = i ^ index(fpBytes(fp));                        // alternate bucket (R9)
            if (table.tryInsert(i, fp)) { inserted++; return; }
        }
        for (int n = MAX_KICKS - 1; n >= 0; n--) {              // R4: rollback chain before failing
            table.setSlot(kickBuckets[n], kickSlots[n], kickOldFps[n]);
        }
        throw new InsertionFailure(loadFactor());               // R4
    }

    @Override public boolean mightContain(byte[] key) {         // R5
        int fp = fingerprint(key), i1 = index(key), i2 = i1 ^ index(fpBytes(fp));
        return table.contains(i1, fp) || table.contains(i2, fp);
    }

    @Override public boolean delete(byte[] key) {               // R6 (known-present keys only)
        int fp = fingerprint(key), i1 = index(key), i2 = i1 ^ index(fpBytes(fp));
        if (table.removeOne(i1, fp) || table.removeOne(i2, fp)) {
            inserted--;
            return true;
        }
        return false;
    }

    public double loadFactor() { return (double) inserted / ((long) nb * b); }
}

/** Packs nb·b fingerprints of fBits each into a long[] (or int[]) with shift/mask access. */
public final class FingerprintTable {
    boolean tryInsert(int bucket, int fp);
    boolean contains(int bucket, int fp);
    boolean removeOne(int bucket, int fp);
    int     getSlot(int bucket, int slot);
    void    setSlot(int bucket, int slot, int fp);
    int     swapSlot(int bucket, int slot, int fp); // returns evicted fingerprint
}
```
`index(...)` reduces a 64-bit hash to `[0, nb)` via mask (R10). Fingerprint is the low `fBits` of
a separate hash lane, forced non-zero (zero denotes an empty slot).

## Current State
- Nothing exists in `.../cuckoo`. [verified] Greenfield.
- Spec 01's `Hasher`, `MembershipFilter`, and streams are consumed contracts. [assumed] Depends on 01.
- ε ≈ 2b/2^f, partial-key cuckoo hashing (i2 = i1 XOR hash(fp)), b=4 reaching ~95% load, and delete support are from Fan et al. 2014. [verified]
- The exact achievable failure-load at b=4 varies with hash quality and eviction policy; R8's 0.90 floor is a conservative target, the true value is [unverified] until measured.

## Tests
- `fingerprintLengthFromTargetFpRate (R1)`
- `insertPlacesInOneOfTwoCandidateBuckets (R2)`
- `insertEvictsAndRelocatesOnCollision (R3)`
- `insertionFailureReportsLoadFactor_noCorruption (R4)`
- `noFalseNegativesForInsertedKeys (R5)`
- `deleteRemovesOneFingerprint_othersIntact (R6)`
- `measuredFpRateMatchesPredicted_f8_f12_f16_b4 (R7)`
- `achievesAtLeast90PercentLoadBeforeFailure_b4 (R8)`
- `alternateBucketIsXorReversible_partialKeySymmetry (R9)`
- `bucketCountRoundedToPowerOfTwo (R10)`
- **High-risk mutants to kill:**
  - Non-zero fingerprint guard `fp == 0 ? 1 : fp` removal (silently drops items as empty slots) on (R5)
  - Alternate bucket XOR `i1 ^ index(fpBytes(fp))` using `i1` instead of current bucket `i` inside kick loop on (R3, R9)
  - `FingerprintTable` bit-packing shift/mask across `long[]` word boundaries for $f = 12$ and $f = 16$ on (R5, R6)
  - `delete` decrementing `inserted` when `removeOne` returns `false`, or removing from both `i1` and `i2` instead of `||` short-circuit on (R6)

## Constraints
- Dependencies: `01-sketch-foundations-and-hashing.md` must merge first. Independent of specs 02, 03, 04 — buildable in parallel.
- Backward compatibility: n/a (new module). Do not alter 01's `MembershipFilter` contract here.
- Oracle Contract: Validates zero-false-negative membership and delete behavior against an exact `HashSet<Long>` / `CardinalityOracle` reference in tests.

## Context
- Fan, Andersen, Kaminsky, Mitzenmacher, **"Cuckoo Filter: Practically Better Than Bloom" (2014)** — fingerprints, partial-key cuckoo hashing, load factor vs FP-rate (R1, R2, R7–R9).
- Broder & Mitzenmacher, **"Network Applications of Bloom Filters: A Survey" (2003/2004)** — the one-sided-error / FP-rate grounding and the Bloom baseline the stretch goal would compare against.
- Shortlist §1, §2 (Phase 4), §4 (insertion-failure handling) — scope and pitfalls.

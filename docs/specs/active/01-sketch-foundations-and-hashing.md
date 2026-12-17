# Spec: Sketch Interfaces, Strong Hashing, Stream Sources, and Exact Oracles

## Objective
Establish the shared foundation every sketch and every experiment depends on: a common `Sketch`
interface, a strong non-cryptographic hash abstraction (murmur3/xxhash — never `Object.hashCode()`),
a set of seeded, replayable stream generators (uniform, Zipfian, sequential), and exact ground-truth
oracles for cardinality, frequency, and quantiles. Nothing here estimates anything; it is the
substrate the estimators are measured against.

## Scope
- Package / Module: `probabilistic-sketches` / `src/main/java/dev/samhb/sketches/core`,
  `.../hashing`, `.../streams`, `.../oracle`
- Modifies (creates):
  - `src/main/java/dev/samhb/sketches/core/Sketch.java`
  - `src/main/java/dev/samhb/sketches/core/CardinalitySketch.java`
  - `src/main/java/dev/samhb/sketches/core/FrequencySketch.java`
  - `src/main/java/dev/samhb/sketches/core/QuantileSketch.java`
  - `src/main/java/dev/samhb/sketches/core/MembershipFilter.java`
  - `src/main/java/dev/samhb/sketches/core/LongCodec.java` (canonical long→byte[] encoding)
  - `src/main/java/dev/samhb/sketches/hashing/Hasher.java`
  - `src/main/java/dev/samhb/sketches/hashing/Murmur3_128.java`
  - `src/main/java/dev/samhb/sketches/hashing/XxHash64.java`
  - `src/main/java/dev/samhb/sketches/hashing/HashQuality.java` (avalanche/χ² spot check)
  - `src/main/java/dev/samhb/sketches/streams/StreamSource.java`
  - `src/main/java/dev/samhb/sketches/streams/UniformStream.java`
  - `src/main/java/dev/samhb/sketches/streams/ZipfianStream.java`
  - `src/main/java/dev/samhb/sketches/streams/SequentialStream.java`
  - `src/main/java/dev/samhb/sketches/oracle/CardinalityOracle.java`
  - `src/main/java/dev/samhb/sketches/oracle/FrequencyOracle.java`
  - `src/main/java/dev/samhb/sketches/oracle/QuantileOracle.java`
  - `src/test/java/dev/samhb/sketches/hashing/HasherTest.java`
  - `src/test/java/dev/samhb/sketches/streams/StreamSourceTest.java`
  - `src/test/java/dev/samhb/sketches/oracle/OracleTest.java`
- Off-limits: the sketch implementations themselves — `02-hyperloglog.md` owns
  `.../hll/**`, `03-count-min-sketch.md` owns `.../cms/**`, `04-t-digest.md` owns
  `.../tdigest/**`, `05-cuckoo-filter.md` owns `.../cuckoo/**`. The sweep driver and CSV
  emission belong to `06-experimental-harness.md` (`.../harness/**`); JMH code belongs to
  `07-jmh-benchmark-suite.md`. Do not create any of those here.

## Non-Goals
- No estimation logic (no registers, no counters, no centroids, no fingerprints).
- No plotting; the harness (06) emits CSV and Python plots.
- No cryptographic hashing — these hashes are for distribution quality and speed, not security.
- No streaming I/O from files; streams are generated in-process from a seed.

## Invariants
1. `LongCodec.toBytes(long)` produces an 8-byte big-endian representation consistently across `Sketch.add(long)`, `Hasher.hashLong(long)`, streams, and oracles.
2. Any `Hasher` instance is pure and stateless with respect to `hash64` / `hash128` calls: identical `(data, off, len, seed)` inputs always yield identical outputs.
3. `StreamSource.keys(n)` yields a deterministic, replayable sequence of exactly `n` 8-byte keys for a given seed and never mutates prior emitted arrays.
4. Exact oracles (`CardinalityOracle`, `FrequencyOracle`, `QuantileOracle`) never drop, approximate, or merge distinct keys; `CardinalityOracle` and `FrequencyOracle` distinguish keys by complete byte content (defensively copied on `add`) rather than `long` truncation, and `FrequencyOracle.totalMass()` always equals total `add` invocations.
5. `Object.hashCode()` is never used by any `Hasher`, stream, oracle, or `Sketch` contract.

## Requirements
1. WHEN a `Hasher` implementation hashes the same `byte[]` twice with the same seed, THE SYSTEM SHALL return identical 64-bit (and, for murmur3, 128-bit) output on both calls (determinism).
2. WHEN `HashQuality.avalanche(hasher, trials)` flips a single input bit across at least 100,000 random inputs, THE SYSTEM SHALL report a mean output-bit flip probability within [0.49, 0.51] for each of the 64 output bits.
3. WHEN `HashQuality.chiSquare(hasher, n, buckets)` distributes n ≥ 1,000,000 distinct keys into `buckets` bins by hash, THE SYSTEM SHALL report a reduced χ² statistic within [0.90, 1.10] of 1.0.
4. WHEN a `StreamSource` is constructed with seed `s` and asked for `n` elements twice, THE SYSTEM SHALL emit byte-identical element sequences on both runs (replayability).
5. WHEN a `ZipfianStream` with skew `θ` and universe `U` emits `n` elements such that expected top-1 count `n / H_{U,θ} >= 10_000` (e.g. `U <= 100_000` and `n >= 1_000_000`), THE SYSTEM SHALL produce a rank-frequency distribution whose top-1 relative frequency is within 5% of the theoretical Zipf mass 1/(H_{U,θ}) for `θ` in {0.8, 1.0, 1.2} across ≥ 95% of seeded trials (e.g., 100 trials).
6. WHEN `CardinalityOracle.distinctCount()` is queried after ingesting a stream, THE SYSTEM SHALL return the exact count of distinct elements (matching a reference `HashSet.size()`).
7. WHEN `FrequencyOracle.count(key)` is queried, THE SYSTEM SHALL return the exact number of times `key` was ingested, and `totalMass()` SHALL equal the total element count N.
8. WHEN `QuantileOracle.quantile(q)` is queried for q ∈ [0,1] after ingesting values, THE SYSTEM SHALL return the exact value at 1-based rank `max(1, ⌈q·n⌉)` from a fully sorted copy of the ingested data, and `QuantileOracle.cdf(x)` SHALL return `(count of ingested values <= x) / (double) n` (inclusive of ties).
9. WHEN any `Sketch` receives `add(byte[])`, THE SYSTEM SHALL route the input through an injected `Hasher` rather than `Object.hashCode()`, so that hash strategy is swappable without changing sketch code.
10. WHEN a `StreamSource` is asked for a `long`-typed universe larger than `Integer.MAX_VALUE`, THE SYSTEM SHALL still emit keys without integer overflow in index arithmetic.

## Failure Modes & Edge Cases
1. WHEN `Hasher.hash64` or `hash128` receives `null` `data`, negative `off`/`len`, or `off + len > data.length`, THE SYSTEM SHALL fail closed by throwing `NullPointerException` or `IndexOutOfBoundsException` with no partial state mutation.
2. WHEN `Hasher.hash64` or `hash128` receives an empty slice (`len == 0` on non-null `data`), THE SYSTEM SHALL return the deterministic seeded empty-input hash rather than throwing.
3. WHEN `HashQuality.avalanche` or `chiSquare` receives `trials <= 0`, `n <= 0`, or `buckets <= 0`, THE SYSTEM SHALL throw `IllegalArgumentException`.
4. WHEN `UniformStream` or `ZipfianStream` is constructed with `universe <= 0`, or `ZipfianStream` with `theta <= 0` or non-finite `theta`, or `keys(n)` is called with `n < 0`, THE SYSTEM SHALL throw `IllegalArgumentException`.
5. WHEN `QuantileOracle.quantile(q)` is called on an empty oracle or with `q < 0.0 || q > 1.0 || Double.isNaN(q)`, THE SYSTEM SHALL throw `IllegalStateException` (empty) or `IllegalArgumentException` (out-of-range `q`); `CardinalityOracle.distinctCount()` and `FrequencyOracle.count(key)` on empty or unseen keys SHALL return `0`.
6. WHEN `Sketch.add(null)` or oracle `add(null)` is called, THE SYSTEM SHALL throw `NullPointerException`.

## Acceptance Criteria
- **AC1 (R1):** `Murmur3_128` and `XxHash64` produce identical `hash64` and `hash128` outputs across repeated calls on empty, 1-byte, unaligned-tail (1–7 bytes), and multi-block inputs.
- **AC2 (R2–R3):** `HashQuality.avalanche(..., 100_000)` reports every output bit's flip probability in `[0.49, 0.51]` and `HashQuality.chiSquare(..., 1_000_000, 1024)` reports reduced $\chi^2 \in [0.90, 1.10]$ for both hashers, while `Object.hashCode()` fails the avalanche check as a negative control.
- **AC3 (R4–R5, R10):** Replaying any `StreamSource` twice with the same seed yields byte-identical sequences; `ZipfianStream` top-1 relative frequency is within 5% of $1/H_{U,\theta}$ for $\theta \in \{0.8, 1.0, 1.2\}$; universes up to `Long.MAX_VALUE` emit in $O(1)$ space without $O(U)$ precomputation or overflow.
- **AC4 (R6–R8):** `CardinalityOracle`, `FrequencyOracle`, and `QuantileOracle` match `HashSet`, `HashMap`, exact `max(1, ⌈q·n⌉)` sorted-array rank, and tie-inclusive `cdf(x)` on all test streams, including `q = 0.0` and `q = 1.0` boundaries.
- **AC5 (R9):** Swapping the injected `Hasher` on a test `Sketch` changes its hash routing without modifying sketch code.
- **AC6 (FM1–FM6):** All invalid arguments, null inputs, and empty-quantile queries fail closed with the specified exceptions, and empty-slice hashing is deterministic.

## Design
```java
package dev.samhb.sketches.hashing;

/** Strong non-cryptographic hash. Implementations: murmur3-128, xxHash64. */
public interface Hasher {
    /** 64-bit hash of the given bytes under this hasher's fixed seed. */
    long hash64(byte[] data, int off, int len);
    /** Full 128-bit hash (low, high). murmur3 fills both; xxhash64 may pack 64 into low. */
    long[] hash128(byte[] data, int off, int len);
    /** Convenience for primitive keys used by the streams/oracles. */
    default long hashLong(long key) { return hash64(LongCodec.toBytes(key), 0, 8); } // big-endian encode + hash64
    /** A new independent hasher for CMS's d rows / double-hashing base. */
    Hasher reseed(long seed);
}

public final class Murmur3_128 implements Hasher { /* Appleby MurmurHash3 x64 128 */ }
public final class XxHash64   implements Hasher { /* Collet xxHash64 */ }

public final class HashQuality {
    public static double[] avalanche(Hasher h, int trials);   // per-output-bit flip prob
    public static double   chiSquare(Hasher h, long n, int buckets);
}
```

```java
package dev.samhb.sketches.core;

/** Canonical primitive→bytes encoding shared by Sketch.add(long), hashLong, streams, and oracles. */
public final class LongCodec {
    /** 8-byte big-endian encoding of key (matches the stream key encoding). */
    public static byte[] toBytes(long key);
}

/** Base for anything that ingests a stream of byte-array keys. */
public interface Sketch {
    void add(byte[] key);
    default void add(long key)   { add(LongCodec.toBytes(key)); }
    long   sizeInBytes();        // measured footprint of the backing arrays
}

public interface CardinalitySketch extends Sketch { double estimateCardinality(); }

public interface FrequencySketch extends Sketch {
    long estimateCount(byte[] key);
    /** Returns the top-k heavy hitters tracked since construction. k is fixed at construction time
     *  (the backing min-heap is sized then); this method returns whatever has been collected. */
    java.util.List<Map.Entry<byte[],Long>> heavyHitters();
}

public interface QuantileSketch {              // value-typed, not byte-keyed
    void add(double value);
    double quantile(double q);                 // q in [0,1]
    double cdf(double x);
}

public interface MembershipFilter extends Sketch {
    boolean mightContain(byte[] key);          // no false negatives
    boolean delete(byte[] key);
}
```

```java
package dev.samhb.sketches.streams;

public interface StreamSource {
    /** Deterministic given the seed; emits exactly n keys. */
    java.util.Iterator<byte[]> keys(long n);
    long seed();
}

public final class UniformStream    implements StreamSource { UniformStream(long seed, long universe); }
public final class ZipfianStream     implements StreamSource { ZipfianStream(long seed, long universe, double theta); }
public final class SequentialStream  implements StreamSource { SequentialStream(long start); } // adversarial hash test
```

```java
package dev.samhb.sketches.oracle;

public final class CardinalityOracle { void add(byte[] k); long distinctCount(); }   // HashSet
public final class FrequencyOracle   { void add(byte[] k); long count(byte[] k); long totalMass(); } // HashMap
public final class QuantileOracle    { void add(double v); double quantile(double q); double cdf(double x); } // sorted array
```

Data-structure choices: `Murmur3_128` implements the x64 128-bit variant (two 64-bit lanes,
constants `c1=0x87c37b91114253d5L`, `c2=0x4cf5ad432745937fL`); `hash64` returns the low lane.
Streams encode keys as 8-byte big-endian `long`s so the sketches see raw bytes. `ZipfianStream`
uses $O(1)$-space rejection-inversion Zipfian sampling (Hörmann–Derflinger) so universes up to
`Long.MAX_VALUE` never require $O(U)$ cumulative-weight tables. Oracles use `HashSet<ByteKey>` /
`HashMap<ByteKey, Long>` (defensively copying `byte[]` on `add` so caller mutations cannot alias
stored keys) and a growable `double[]` sorted on query.

## Current State
- Nothing exists. [verified] Empty repo, greenfield.
- Java build tooling assumed Gradle or Maven with a `src/main/java` + `src/test/java` layout and JUnit 5. [assumed] Falsified if the repo is later standardized on a different layout/test framework — adjust paths then.
- MurmurHash3 x64 and xxHash64 are public-domain reference algorithms with fixed, citable constants. [verified] (Appleby SMHasher; Collet xxHash.)
- `Object.hashCode()` on boxed `Integer`/`Long` is identity/near-identity and fails avalanche. [verified] Documented pitfall in shortlist §4; motivates R9.

## Tests
- `hash64IsDeterministic_sameSeedSameInput` (R1)
- `hash128LanesAreDeterministic_murmur3` (R1)
- `avalancheWithinHalfPercent_murmur3_over100kInputs` (R2)
- `avalancheWithinHalfPercent_xxhash64_over100kInputs` (R2)
- `chiSquareNearUnity_murmur3_1mKeys_1024buckets` (R3)
- `objectHashCodeFailsAvalanche_negativeControl` (R2, R9 — proves the oracle test catches a weak hash)
- `streamReplaysIdentically_sameSeed` (R4)
- `zipfTop1MassWithin5pct_theta1_0` (R5)
- `cardinalityOracleMatchesHashSet` (R6)
- `frequencyOracleMatchesHashMap_andTotalMass` (R7)
- `quantileOracleMatchesSortedRank_p50_p99_p999` (R8)
- `sketchRoutesThroughInjectedHasher_notObjectHashCode` (R9)
- `zipfianNoOverflow_universeAboveIntMax` (R10)
- **High-risk mutants to kill:**
  - `LongCodec.toBytes` bit-shift/masking off-by-one (`>>> 56` vs `>>> 48`, signed `>>` vs `>>>`) and endianness inversion on (R1, R9)
  - `Murmur3_128` / `XxHash64` tail-byte `switch` fallthrough and `len & 7` / `len & 15` masking boundaries on (R1, R2)
  - `QuantileOracle.quantile(q)` rank boundary `⌈q·n⌉` (`<` vs `<=`, 0-based index `rank - 1` clamped at `0`) on (R8)
  - `ZipfianStream` `long` vs `int` cast truncation on `universe > Integer.MAX_VALUE` on (R10)

## Constraints
- Dependencies: none — this is the root spec; every other active spec depends on it.
- Backward compatibility: n/a (first code in the repo). Once merged, the `Hasher`, `Sketch`,
  and `*Oracle` signatures are frozen contracts; changing them forces coordinated edits in 02–07.
- Oracle Contract: Defines the exact ground-truth oracles (`CardinalityOracle`, `FrequencyOracle`, `QuantileOracle`) consumed by specs 02–06.

## Context
- Austin Appleby, **MurmurHash3** (SMHasher reference source) — the 128-bit x64 hash and its constants.
- Yann Collet, **xxHash64** reference source and the SMHasher hash-quality test suite — used for R2/R3 validation.
- Shortlist §3 ("what a hash function guarantees") and §4 ("weak hash functions silently destroy every guarantee") — the reason strong hashing is spec 01, not an implementation detail.
- Gray et al., "Quickly Generating Billion-Record Synthetic Databases" — the standard cumulative-weight Zipfian generation technique used by `ZipfianStream`.

# Spec: Count-Min Sketch Frequency Estimation

## Objective
Implement the Count-Min Sketch: a d×w table of counters whose dimensions are *derived* from a
target (ε, δ) via w = ⌈e/ε⌉ and d = ⌈ln(1/δ)⌉, with point queries returning the minimum across
rows (the tightest estimate, because the sketch only ever over-counts), a conservative-update
variant, and a heavy-hitters top-k query. The one-sided over-count guarantee (error ≤ ε·N with
probability ≥ 1−δ) is what the harness (06) verifies empirically.

## Scope
- Package / Module: `probabilistic-sketches` / `src/main/java/dev/samhb/sketches/cms`
- Modifies (creates):
  - `src/main/java/dev/samhb/sketches/cms/CountMinSketch.java` (hosts both the `long[][]` and the compact `int[][]` counter backends behind one class)
  - `src/main/java/dev/samhb/sketches/cms/CmsDimensions.java` (ε,δ → w,d)
  - `src/main/java/dev/samhb/sketches/cms/ConservativeCountMin.java`
  - `src/main/java/dev/samhb/sketches/cms/HeavyHitters.java` (top-k min-heap)
  - `src/test/java/dev/samhb/sketches/cms/CountMinSketchTest.java`
  - `src/test/java/dev/samhb/sketches/cms/ConservativeCountMinTest.java`
- Off-limits: `01-sketch-foundations-and-hashing.md` owns `Hasher`, `FrequencySketch`, the
  streams, and `FrequencyOracle` — consume, do not modify. `06-experimental-harness.md` owns the
  (ε,δ) sweep and the ε·N verification plot; `07-jmh-benchmark-suite.md` owns the throughput
  benchmark. Do not add sweep or JMH code here.

## Non-Goals
- No range queries or dyadic-interval heavy-hitters (point queries + a simple top-k heap only).
- No count-mean-min or other de-biasing variants beyond plain min and conservative update.
- No decrement/delete support (CMS point queries assume non-negative increments).

## Invariants
1. Width $w$ is always a power of two $\ge \lceil e / \varepsilon \rceil$ and depth $d = \lceil \ln(1/\delta) \rceil \ge 1$.
2. Every counter in `table` is monotonic non-decreasing ($\ge 0$); `estimateCount(key)` never under-counts the true frequency of `key`. On the `INT` backend, increments fail closed with `ArithmeticException` (e.g. `Math.addExact`) before exceeding `Integer.MAX_VALUE` rather than wrapping or saturating.
3. Every key addition increments at most one cell per row (`d` cells in plain CMS; only minimum-valued cells in `ConservativeCountMin`).
4. `heavyHitters()` returns at most `topK` entries, and `sizeInBytes()` depends only on $(d, w, \text{counter width})$, never on stream length or distinct key count.

## Requirements
1. WHEN `CmsDimensions.of(epsilon, delta)` is called, THE SYSTEM SHALL set w = ⌈e/ε⌉ and d = ⌈ln(1/δ)⌉, and round w up to the next power of two so indexing can use a mask.
2. WHEN a key is added, THE SYSTEM SHALL increment exactly one counter in each of the d rows, at column `(h1 + i·h2) & (w−1)` for row i, deriving h1 and h2 from a single 128-bit hash (double hashing).
3. WHEN `estimateCount(key)` is queried, THE SYSTEM SHALL return the minimum of the d counters the key maps to.
4. WHEN a key's true count is c, THE SYSTEM SHALL return an estimate ≥ c for every query (the estimator never under-counts).
5. WHEN a fixed Zipfian stream of total mass N is ingested into T ≥ 100 independently seeded sketches configured for (ε, δ), THE SYSTEM SHALL keep the point-query over-count ≤ ε·N such that for each tested key the observed failure rate does not exceed δ at the 99% one-sided binomial confidence level (e.g. `failures / T <= δ + 3 * sqrt(δ * (1 - δ) / T)`).
6. WHEN `ConservativeCountMin` adds a key, THE SYSTEM SHALL increment only those of the d counters equal to the current per-key minimum, and its measured mean over-count SHALL be ≤ that of plain CMS on the same stream.
7. WHEN `heavyHitters()` is queried, THE SYSTEM SHALL return the top-k keys with the largest estimated counts observed during ingestion, where k is fixed at construction time via the `topK` parameter and the backing min-heap is bounded to that size.
8. WHEN `sizeInBytes()` is queried, THE SYSTEM SHALL report d·w·(bytes per counter) plus fixed overhead, independent of the number of distinct keys.
9. WHEN two counters would collide within the same row, THE SYSTEM SHALL still increment (collisions add — this is the source of the one-sided error), never allocate a new cell.
10. WHEN w is a power of two, THE SYSTEM SHALL index columns with a bit-mask `& (w−1)` rather than a modulo operation.
11. WHEN `CountMinSketch.of(dim, hasher, topK, "LONG")` or `CountMinSketch.of(dim, hasher, topK, "INT")` is called, THE SYSTEM SHALL return an instance backed by `long[][]` or compact `int[][]` counters respectively, and both SHALL return identical `estimateCount(key)` results on any stream whose per-cell counts stay within `int` range (the `INT` backend is a pure space optimization selected via this factory).

## Failure Modes & Edge Cases
1. WHEN `CmsDimensions.of(epsilon, delta)` is called with `epsilon <= 0.0 || epsilon >= 1.0 || Double.isNaN(epsilon)` or `delta <= 0.0 || delta >= 1.0 || Double.isNaN(delta)` or when `Math.ceil(Math.E / epsilon)` exceeds `1 << 30` (unsupported `int` power-of-two width), THE SYSTEM SHALL throw `IllegalArgumentException`.
2. WHEN `topK < 0`, `hasher == null`, `dim == null`, `add(null)`, `estimateCount(null)`, or an unknown `backend` string is passed, THE SYSTEM SHALL throw `IllegalArgumentException` or `NullPointerException`.
3. WHEN `topK == 0`, THE SYSTEM SHALL operate normally and return an empty list from `heavyHitters()`.
4. WHEN `estimateCount(key)` is queried on an empty sketch or an unseen key, THE SYSTEM SHALL return `0` (empty) or a non-negative colliding estimate $\ge 0$.
5. WHEN `hash128` is used for double hashing, `h2 = h[1] | 1L` SHALL force an odd step so `(h1 + i * h2) & (w - 1)` never degenerates to a zero-stride repeat.
6. WHEN the `INT` backend would increment a counter past `Integer.MAX_VALUE`, THE SYSTEM SHALL fail closed by throwing `ArithmeticException` (preserving the no-undercount invariant; `INT`/`LONG` equivalence applies only while per-cell counts stay within `int` range).

## Acceptance Criteria
- **AC1 (R1, R10):** `CmsDimensions.of(epsilon, delta)` sets $w$ to the next power of two $\ge \lceil e/\varepsilon \rceil$ and $d = \lceil \ln(1/\delta) \rceil$, and column indexing uses `& (w - 1)`.
- **AC2 (R2–R4, R9):** `add` updates one cell per row via double hashing (collisions add, never allocate), `estimateCount` returns the row-wise minimum, and `estimateCount(k) >= FrequencyOracle.count(k)` for every key.
- **AC3 (R5–R6):** Over T ≥ 100 independently seeded sketches on a Zipfian stream, each tested key's over-count failure fraction satisfies `failures / T <= δ + 3 * sqrt(δ * (1 - δ) / T)` (99% one-sided binomial bound against `p_fail <= δ`), and `ConservativeCountMin` achieves mean over-count ≤ plain CMS on the same stream.
- **AC4 (R7–R8, R11):** `heavyHitters()` returns up to `topK` highest-estimate keys, `sizeInBytes()` is constant wrt distinct keys, and `INT` and `LONG` backends return identical estimates when cell counts fit in `int`.
- **AC5 (FM1–FM5):** Out-of-range $(\varepsilon, \delta)$, negative `topK`, `null` inputs, and invalid backends fail closed with exceptions.

## Design
```java
package dev.samhb.sketches.cms;

public record CmsDimensions(int width, int depth) {
    public static CmsDimensions of(double epsilon, double delta) {
        if (epsilon <= 0.0 || epsilon >= 1.0 || Double.isNaN(epsilon)
                || delta <= 0.0 || delta >= 1.0 || Double.isNaN(delta)) {
            throw new IllegalArgumentException("epsilon and delta must be in (0, 1)");
        }
        double rawW = Math.ceil(Math.E / epsilon);
        if (rawW > (1 << 30)) throw new IllegalArgumentException("epsilon too small for int width");
        int ceilW = (int) rawW;
        int w = (ceilW <= 1) ? 1 : Integer.highestOneBit(ceilW - 1) << 1; // next pow2 (R1,R10)
        int d = Math.max(1, (int) Math.ceil(-Math.log(delta)));           // avoids 1.0/delta overflow
        return new CmsDimensions(w, d);
    }
}

public class CountMinSketch implements FrequencySketch {
    protected final int w, d, mask;
    protected final long[][] table;      // d rows × w counters
    protected final Hasher hasher;
    protected final HeavyHitters top;

    public CountMinSketch(CmsDimensions dim, Hasher hasher, int topK);   // LONG backend (default)

    /** Counter-backend selector, owned here and consumed by the JMH suite (07). */
    public enum Backend { LONG, INT }
    /** backend ∈ {"LONG","INT"}: "LONG" -> long[][] counters; "INT" -> compact int[][] counters. */
    public static CountMinSketch of(CmsDimensions dim, Hasher hasher, int topK, String backend);

    @Override public void add(byte[] key) {
        long[] h = hasher.hash128(key, 0, key.length);  // PRECONDITION: hasher must fill both lanes independently
        long h1 = h[0], h2 = h[1] | 1L;                    // h1=low64, h2=high64|1 (odd for full-period stepping)
        for (int i = 0; i < d; i++) {
            int col = (int) ((h1 + (long) i * h2)) & mask;  // R2, R10
            table[i][col]++;                                // R9 (collisions add)
        }
        top.offer(key, estimateCount(key));                 // R7
    }

    @Override public long estimateCount(byte[] key) {
        long[] h = hasher.hash128(key, 0, key.length);
        long h1 = h[0], h2 = h[1] | 1L, min = Long.MAX_VALUE;
        for (int i = 0; i < d; i++) min = Math.min(min, table[i][(int)(h1 + i*h2) & mask]); // R3
        return min;
    }
}

public final class ConservativeCountMin extends CountMinSketch {
    @Override public void add(byte[] key) {                 // R6: increment only the minima
        // compute per-row cells + current min m; write m+1 only to cells currently == m
    }
}

public final class HeavyHitters {   // bounded min-heap of size k over (key, estCount)
    void offer(byte[] key, long est);
    List<Map.Entry<byte[],Long>> top();
}
```
Counter width: the correctness default is `long[][]`. A compact `int[][]` counter backend for the
memory/throughput table is **owned here** (not deferred), selected via the static factory
`CountMinSketch.of(CmsDimensions dim, Hasher hasher, int topK, String backend)` where
`backend ∈ {"LONG","INT"}`; the three-arg constructor `CountMinSketch(dim, hasher, topK)` is the
`LONG` default. Both backends share the identical increment/query logic and MUST return identical
`estimateCount(key)` results on any stream whose per-cell counts stay within `int` range (the
`INT` backend is a pure space optimization). Spec `07-jmh-benchmark-suite.md` consumes this factory
to benchmark `LONG` vs `INT`; it does not define the backend. Derivation rationale for R1 is
Markov's inequality on per-row over-count expectation (E[overcount] ≤ N/w ⇒ w=e/ε bounds it to
ε·N; d=ln(1/δ) rows drive the failure probability below δ).

## Current State
- Nothing exists in `.../cms`. [verified] Greenfield.
- Spec 01's `Hasher.hash128`, `FrequencySketch`, `ZipfianStream`, and `FrequencyOracle` are consumed contracts. [assumed] Depends on 01; falsified if 01 signatures change.
- The w=⌈e/ε⌉, d=⌈ln(1/δ)⌉ derivation and the min-estimate/one-sided-error properties are from Cormode & Muthukrishnan 2005. [verified]
- Conservative update lowering error at no space cost is an empirical property (Estan & Varghese lineage); direction of improvement is asserted but the magnitude is [unverified] until measured by the harness.

## Tests
- `dimensionsFromEpsilonDelta_wIsPow2CeilEOverEps_dIsCeilLnInvDelta (R1)`
- `addIncrementsOneCounterPerRow_viaDoubleHashing (R2)`
- `estimateReturnsMinAcrossRows (R3)`
- `estimateNeverUnderCounts_overRandomKeys (R4)`
- `cmsOvercountWithinEpsilonN_withProb1MinusDelta_zipfian (R5)`
- `conservativeUpdateLowersMeanOvercount_vsPlainCms (R6)`
- `heavyHittersReturnsTopKByEstimate (R7)`
- `sizeIndependentOfDistinctKeyCount (R8)`
- `collisionsAddNotAllocate (R9)`
- `columnIndexUsesMaskNotModulo_pow2Width (R10)`
- `intBackendEqualsLongBackend_sameStream (R11)`
- **High-risk mutants to kill:**
  - `CmsDimensions.of` next-power-of-two edge case when `Math.ceil(Math.E / epsilon)` is already an exact power of two (`- 1` before `highestOneBit`) on (R1)
  - `Math.min` vs `Math.max` in `estimateCount` and initial sentinel `Long.MAX_VALUE` on (R3, R4)
  - `ConservativeCountMin` incrementing `<= min` vs `== min` (or incrementing `min + 1` instead of `min`) on (R6)
  - `h2 = h[1] | 1L` parity bit removal and `mask = w - 1` off-by-one on (R2, R10)

## Constraints
- Dependencies: `01-sketch-foundations-and-hashing.md` must merge first. Independent of specs 02, 04, 05 — buildable in parallel with them.
- Backward compatibility: n/a (new module). Do not alter 01's `FrequencySketch` contract here.
- Oracle Contract: Validates frequency counts and over-count bounds against `FrequencyOracle` from `01-sketch-foundations-and-hashing.md`.

## Context
- Cormode & Muthukrishnan, **"An Improved Data Stream Summary: The Count-Min Sketch and its Applications" (2005)** — the (ε, δ) guarantee and w = e/ε, d = ln(1/δ) (R1, R3–R5).
- Shortlist §3 (randomized (ε,δ) guarantees, one-sided error) and §6 (conservative update, power-of-two width) — R6, R10.
- Enhanced double-hashing h_i = h1 + i·h2 from one 128-bit hash — shortlist §6 and Kirsch & Mitzenmacher, "Less Hashing, Same Performance."
- **Double-hashing safety**: the scheme requires h1 and h2 to be derived from *independent* halves of
  a 128-bit hash output (h1 = low 64 bits, h2 = high 64 bits). If a `Hasher.hash128` implementation
  packs all entropy into only one lane (as spec 01 notes xxHash64 may do — "xxhash64 may pack 64 into
  low"), h2 collapses toward a constant and all d rows hash to nearly the same bucket, destroying the
  independence the (ε, δ) guarantee depends on. **Requirement**: CMS MUST be constructed only with a
  `Hasher` whose `hash128` distributes entropy across both lanes (Murmur3_128 satisfies this; XxHash64
  does NOT unless extended to produce a true 128-bit output). The factory and constructor should
  document this precondition. [verified] Murmur3 x64 128-bit fills both lanes independently by design.

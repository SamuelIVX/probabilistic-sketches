# Spec: t-digest Approximate Quantiles

## Objective
Implement the merging t-digest: a set of weighted centroids kept deliberately fine near the tails
and coarse in the middle via a scale function, supporting `quantile(q)` and `cdf(x)` by
interpolation and a mergeable digest-to-digest union. Tail quantiles (p99, p999) must come out
far more accurate than a fixed-bucket histogram of equal memory — the property the harness (06)
verifies against the exact sorted-array oracle.

## Scope
- Package / Module: `probabilistic-sketches` / `src/main/java/dev/samhb/sketches/tdigest`
- Modifies (creates):
  - `src/main/java/dev/samhb/sketches/tdigest/TDigest.java`
  - `src/main/java/dev/samhb/sketches/tdigest/MergingDigest.java`
  - `src/main/java/dev/samhb/sketches/tdigest/Centroid.java`
  - `src/main/java/dev/samhb/sketches/tdigest/ScaleFunction.java` (k0/k1/k2 variants)
  - `src/test/java/dev/samhb/sketches/tdigest/MergingDigestTest.java`
  - `src/test/java/dev/samhb/sketches/tdigest/ScaleFunctionTest.java`
- Off-limits: `01-sketch-foundations-and-hashing.md` owns `QuantileSketch` and `QuantileOracle` —
  consume, do not modify. This sketch is value-typed (`add(double)`), so it does not use `Hasher`
  or the byte-keyed streams. `06-experimental-harness.md` owns the compression/distribution sweep
  and the tail-accuracy-vs-histogram plot; `07-jmh-benchmark-suite.md` owns the ingest-throughput
  benchmark. Do not add those here.

## Non-Goals
- No AVL-tree ("clustering") t-digest variant — the merging digest only.
- No KLL/GK quantile sketch (that is a shortlist stretch goal, separate).
- No serialization/wire format beyond in-memory merge.

## Invariants
1. Centroid means are sorted in non-decreasing order after any flush/merge (equal means are permitted when high-multiplicity values must split across adjacent centroids to respect the scale bound), and every centroid has strictly positive weight (`weight > 0`).
2. `totalWeight` equals the exact sum of all buffered sample weights plus all merged centroid weights (no mass is lost or duplicated on flush or `merge`).
3. Every merged centroid respects the active scale-function bound $k(q_{\text{right}}) - k(q_{\text{left}}) \le 1$, except for (a) single-point clusters whose individual weight forces a singleton, and (b) equal-valued streams where all samples collapse into a single centroid (R10).
4. `cdf(x)` is monotonically non-decreasing in `x` with range `[0.0, 1.0]`, and `quantile(q)` is monotonically non-decreasing in `q` with `quantile(0.0) == min` and `quantile(1.0) == max`.

## Requirements
1. WHEN a value is added, THE SYSTEM SHALL buffer it and, when the buffer fills, sort the buffer with existing centroids and merge left-to-right into new centroids under the active scale function.
2. WHEN merging, THE SYSTEM SHALL cap each centroid's accumulated weight so that its size respects the scale-function bound k(q_right) − k(q_left) ≤ 1, where q is the cumulative-weight quantile position.
3. WHEN `quantile(q)` is called for q ∈ [0,1], THE SYSTEM SHALL return a value interpolated between adjacent centroid means using their cumulative weights, with the min and max singleton centroids anchoring the extremes exactly.
4. WHEN `cdf(x)` is called, THE SYSTEM SHALL return the interpolated cumulative fraction of mass ≤ x, monotonically non-decreasing in x.
5. WHEN estimating p50, p90, p99, and p999 on a Gaussian stream of ≥10^6 samples at compression δ=100, THE SYSTEM SHALL match the exact sorted-array quantile within a relative rank error of 1% at the median and 0.3% at p999 (tails tighter than the middle).
6. WHEN estimating tail quantiles on a heavy-tailed (log-normal or Pareto) stream, THE SYSTEM SHALL achieve smaller p99/p999 error than a fixed-width histogram allocated the same number of bins as the digest has centroids.
7. WHEN two digests built from disjoint halves of a stream are merged, THE SYSTEM SHALL yield quantiles within the R5 tolerance of a single digest built from the whole stream (mergeability).
8. WHEN the same multiset is fed in two different merge orders, THE SYSTEM SHALL yield quantile estimates that differ by no more than a documented small order-dependence bound (associativity test), and the test SHALL assert that bound rather than exact equality.
9. WHEN compression parameter δ increases, THE SYSTEM SHALL use more centroids (bounded by O(δ)) and reduce quantile error, and `sizeInBytes()` SHALL scale linearly with the centroid count.
10. WHEN all added values are identical, THE SYSTEM SHALL collapse them into a single centroid and return that value for every quantile query without division-by-zero.

## Failure Modes & Edge Cases
1. WHEN `add(value)` receives `Double.NaN` or `Double.isInfinite(value)`, THE SYSTEM SHALL fail closed by throwing `IllegalArgumentException` without mutating buffer or centroids.
2. WHEN `MergingDigest` is constructed with `compression <= 0.0 || Double.isNaN(compression) || Double.isInfinite(compression)` or `scale == null`, THE SYSTEM SHALL throw `IllegalArgumentException` or `NullPointerException`.
3. WHEN `quantile(q)` is called with `q < 0.0 || q > 1.0 || Double.isNaN(q)`, THE SYSTEM SHALL throw `IllegalArgumentException`; WHEN `quantile(q)` or `cdf(x)` is called on an empty digest, THE SYSTEM SHALL return `Double.NaN` (or throw `IllegalStateException` if `quantile` is called empty—consistent with `QuantileOracle` contract) and `cdf(Double.NaN)` SHALL throw `IllegalArgumentException`.
4. WHEN `merge(null)` is called, THE SYSTEM SHALL throw `NullPointerException`; WHEN `merge(emptyDigest)` is called, THE SYSTEM SHALL be a no-op.
5. WHEN `add` or `merge` is called on a digest with a single unique value (`min == max`), `quantile(q)` SHALL return that value for all $q \in [0, 1]$ without division-by-zero.

## Acceptance Criteria
- **AC1 (R1–R2, R9):** Buffered values flush via sorted left-to-right merge respecting $k(q_{\text{right}}) - k(q_{\text{left}}) \le 1$, centroid count stays $O(\delta)$, and `sizeInBytes()` scales linearly with centroid count.
- **AC2 (R3–R4, R10):** `quantile(q)` interpolates between adjacent centroids with min/max singletons anchored, `cdf(x)` is monotonic non-decreasing in `[0, 1]`, and identical-value streams collapse to one centroid cleanly.
- **AC3 (R5–R6):** At $\delta=100$ on $\ge 10^6$ Gaussian samples, relative rank error is $\le 1\%$ at $p50$ and $\le 0.3\%$ at $p999$; on Pareto/log-normal streams, `p99`/`p999` error beats an equal-memory fixed-width histogram.
- **AC4 (R7–R8):** Merging two half-stream digests matches a single-pass digest within R5 tolerances, and different merge orders stay within the documented associativity bound.
- **AC5 (FM1–FM5):** `NaN`/infinite inputs, invalid compression, out-of-range `q`, and `null` merge targets fail closed; empty merges are safe no-ops.

## Design
```java
package dev.samhb.sketches.tdigest;

public final class Centroid {
    double mean;
    double weight;      // count of points this centroid summarizes
}

public interface ScaleFunction {                 // Dunning's k-scale variants
    double k(double q, double compression, double totalWeight);   // quantile -> scaled index
    double q(double k, double compression, double totalWeight);   // inverse
    ScaleFunction K1 = /* k1: asin-based, strong tail refinement */;
    ScaleFunction K2 = /* k2: log-based */;
    ScaleFunction K0 = /* k0: linear, simplest, weakest tails */;
}

public interface TDigest extends QuantileSketch {
    void   add(double value);
    void   merge(TDigest other);
    double quantile(double q);
    double cdf(double x);
    int    centroidCount();
    long   sizeInBytes();
}

public final class MergingDigest implements TDigest {
    private final double compression;      // δ
    private final ScaleFunction scale;
    private double[] buffer;               // unmerged incoming values
    private double[] means;                // sorted centroid means
    private double[] weights;
    private double totalWeight;

    public MergingDigest(double compression, ScaleFunction scale);

    // R1: buffer -> sort(buffer ∪ centroids) -> single left-to-right sweep,
    //     opening a new centroid whenever adding the next point would push the
    //     current centroid's right-edge k beyond left-edge k + 1 (R2).
    private void mergeBuffer() { /* ... */ }

    // R3: locate q·totalWeight in cumulative weights, interpolate between neighbor means;
    //     first/last centroids treated as singletons pinning min/max.
    @Override public double quantile(double q) { /* ... */ }
}
```
Merge discipline (the crux, per shortlist §4 on order-sensitivity): always sort the union of the
incoming buffer and current centroids before the sweep, and process in a consistent direction, so
that order-dependence is bounded and reproducible rather than arbitrary. Default scale function
K1; K0/K2 selectable for the harness to compare tail behavior.

## Current State
- Nothing exists in `.../tdigest`. [verified] Greenfield.
- Spec 01's `QuantileSketch` and `QuantileOracle` are the consumed contracts. [assumed] Depends on 01.
- The merging-digest algorithm, scale functions (k0/k1/k2), and tail-accuracy claims are from Dunning & Ertl's t-digest write-up and the `tdunning/t-digest` reference. [verified] concept; exact scale-function formulas must be transcribed and unit-checked — [unverified] until `ScaleFunctionTest` passes.
- Merge-order sensitivity is inherent, not a bug (shortlist §4). [verified] — hence R8 asserts a bound, not equality.

## Tests
- `bufferedAddMergesOnFlush_sortedSweep (R1)`
- `centroidWeightRespectsScaleFunctionBound (R2)`
- `quantileInterpolatesBetweenCentroids_extremesAnchored (R3)`
- `cdfIsMonotonicNonDecreasing (R4)`
- `tdigestTailTighterThanMedian_gaussian_1e6_delta100 (R5)`
- `tailQuantilesBeatEqualMemoryHistogram_pareto (R6)`
- `mergedHalvesMatchSinglePassDigest (R7)`
- `mergeOrderDifferenceWithinDocumentedBound (R8)`
- `higherCompressionMoreCentroidsLowerError (R9)`
- `allIdenticalValuesCollapseToOneCentroid_noNaN (R10)`
- **High-risk mutants to kill:**
  - `ScaleFunction.K1` / `K2` boundary clamping at $q = 0$ and $q = 1$ (`asin` argument outside `[-1, 1]` producing `NaN`) on (R2, R3)
  - Centroid merge condition `k(qRight) - k(qLeft) <= 1.0` (`<` vs `<=`, `qLeft` reset vs preserved across centroid split) on (R1, R2)
  - `quantile(q)` singleton extreme branches (`q == 0.0` vs `q == 1.0`, `totalWeight == 1`) and linear interpolation denominator `w1 + w2` on (R3, R10)
  - `merge(other)` forgetting to flush `this` or `other` buffer before combining centroids on (R7)

## Constraints
- Dependencies: `01-sketch-foundations-and-hashing.md` must merge first. Independent of specs 02, 03, 05 — buildable in parallel. This is the hardest of the four sketches (shortlist estimate: 4–5 days).
- Backward compatibility: n/a (new module). Do not alter 01's `QuantileSketch` contract here.
- Oracle Contract: Validates quantile accuracy against `QuantileOracle` from `01-sketch-foundations-and-hashing.md`.

## Context
- Dunning & Ertl, **"Computing Extremely Accurate Quantiles Using t-Digests"** (arXiv + reference write-up) — scale functions, merging discipline, tail accuracy (R1–R6).
- Ted Dunning, **`tdunning/t-digest`** reference implementation and its test suite — engineering detail and the associativity/merge-order tests (R7, R8).
- Shortlist §1, §2 (Phase 3), §4 (merge-order sensitivity), §6 (buffering) — scope and pitfalls.

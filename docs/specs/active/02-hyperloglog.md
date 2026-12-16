# Spec: HyperLogLog and HLL++ Cardinality Estimation

## Objective
Implement HyperLogLog cardinality estimation from scratch: a register array fed by leading-zero
counts, a harmonic-mean estimator with the α_m bias constant, the small-range linear-counting
correction, and the HyperLogLog++ (Heule 2013) improvements — 64-bit hashing and the empirical
bias-correction table. The divergence between the original 2007 estimator and HLL++ in the
small-cardinality regime is a headline plot the harness (06) will produce.

## Scope
- Package / Module: `probabilistic-sketches` / `src/main/java/dev/samhb/sketches/hll`
- Modifies (creates):
  - `src/main/java/dev/samhb/sketches/hll/HyperLogLog.java`
  - `src/main/java/dev/samhb/sketches/hll/HllPlusPlus.java`
  - `src/main/java/dev/samhb/sketches/hll/Alpha.java` (α_m constants)
  - `src/main/java/dev/samhb/sketches/hll/BiasCorrection.java` (Heule empirical table + interpolation)
  - `src/main/java/dev/samhb/sketches/hll/LinearCounting.java` (small-range estimator)
  - `src/test/java/dev/samhb/sketches/hll/HyperLogLogTest.java`
  - `src/test/java/dev/samhb/sketches/hll/HllPlusPlusTest.java`
- Off-limits: `01-sketch-foundations-and-hashing.md` owns the `Hasher`, `CardinalitySketch`, the
  streams, and `CardinalityOracle` — consume them, do not modify. The 6-bit packed register
  representation **and** the `HyperLogLog.of(int p, String backend, Hasher hasher)` backend
  selector are implemented and owned here (behind the same class, only after the `byte[]` version
  passes — see R10/R11); do not add JMH annotations here. `07-jmh-benchmark-suite.md` consumes and
  benchmarks these backends but does not define them, and it — not this spec — owns the single
  carve-out under `.../hll/`: the JMH-side retest file
  `src/test/java/dev/samhb/sketches/hll/PackedRegisterEquivalenceTest.java` (07 R5). Every other
  file under `.../hll/**` (production plus the `HyperLogLogTest`/`HllPlusPlusTest` files) is owned
  here. Sweep plots belong to `06-experimental-harness.md`.

## Non-Goals
- No merging/union of two HLLs (that is a stretch goal, tracked separately if pursued).
- No CPC or Linear-Counting-as-a-standalone-sketch beyond the internal small-range switch.
- No plotting; the harness consumes `estimateCardinality()`.

## Invariants
1. Register count is always $m = 2^p$ for $4 \le p \le 18$, and every register value is monotonic non-decreasing in $[0, 65 - p]$.
2. `HyperLogLog.of(p, "BYTE", hasher)` and `HyperLogLog.of(p, "PACKED", hasher)` maintain identical logical register values at every index $0 \le j < m$ for any input sequence.
3. Every `add(byte[])` routes through the injected `Hasher.hash64`, never `Object.hashCode()`.
4. `estimateCardinality()` returns a finite, non-negative value (`>= 0.0`) on any valid state, including an empty sketch (`0.0`).

## Requirements
1. WHEN an element is added, THE SYSTEM SHALL compute a 64-bit hash, use the top `p` bits (m = 2^p) to select a register, and store in that register the maximum of its current value and (number of leading zeros in the remaining 64−p bits) + 1.
2. WHEN `estimateCardinality()` is called with all registers in the mid-range, THE SYSTEM SHALL return the raw HLL estimate E = α_m · m² / Σ 2^(−register[j]).
3. WHEN the raw estimate E ≤ 2.5·m and at least one register is zero, THE SYSTEM SHALL instead return the linear-counting estimate m·ln(m/V), where V is the count of zero registers.
4. WHEN `p` is chosen in the supported range 4 ≤ p ≤ 18, THE SYSTEM SHALL allocate exactly m = 2^p registers and report `sizeInBytes()` proportional to m.
5. WHEN cardinality is measured over ≥100 seeded trials at a fixed true cardinality in the HLL regime (raw estimate E > 2.5·m or zero registers V = 0), THE SYSTEM SHALL exhibit a relative-error standard deviation within ±15% of the predicted standard error 1.04/√m (e.g. ≈3.25% at m=1024, ≈0.81% at m=16384); in the low-occupancy linear-counting regime (E ≤ 2.5·m and V > 0), variance follows linear counting.
6. WHEN `HllPlusPlus` is used, THE SYSTEM SHALL hash to 64 bits and SHALL NOT apply any large-range (2^32) correction, because 64-bit hashing removes the collision regime the correction addressed.
7. WHEN `HllPlusPlus` produces a raw estimate within the empirically-biased small-to-mid range, THE SYSTEM SHALL subtract the interpolated bias from the Heule 2013 bias table for the matching `p`.
8. WHEN true cardinality ranges from 10 to 10^7 on uniform/independent keys under a strong 64-bit `Hasher`, THE SYSTEM SHALL keep HLL++ relative error under 5% for p ≥ 12 across ≥ 95% of seeded trials (e.g., ≥ 100 trials per cardinality).
9. WHEN the same stream is estimated by the original HLL and by HLL++, THE SYSTEM SHALL expose both estimates so the harness can plot the original estimator's small-range bias against HLL++ correcting it.
10. WHEN the 6-bit packed register backend is enabled, THE SYSTEM SHALL return, for every register index, the identical value the `byte[]` backend returns for the same input stream (packed/unpacked equivalence).
11. WHEN `HyperLogLog.of(p, "BYTE", hasher)` or `HyperLogLog.of(p, "PACKED", hasher)` is called, THE SYSTEM SHALL return an instance backed by `byte[]` registers or 6-bit-packed `long[]` registers respectively, and both SHALL expose identical `estimateCardinality()` results for the same stream (the backend is a pure optimization selected via this factory).

## Failure Modes & Edge Cases
1. WHEN `p < 4` or `p > 18` is passed to `HyperLogLog` or `HllPlusPlus`, THE SYSTEM SHALL throw `IllegalArgumentException`.
2. WHEN `hasher` is `null`, `add(null)` is called, or `backend` is `null` or not in `{"BYTE", "PACKED"}`, THE SYSTEM SHALL fail closed by throwing `NullPointerException` or `IllegalArgumentException`.
3. WHEN `estimateCardinality()` is called on an empty sketch (all registers `0`, $V = m$), THE SYSTEM SHALL return `0.0` via linear counting ($m \ln(m/m) = 0$) without division-by-zero or `NaN`.
4. WHEN an input key is empty (`new byte[0]`), THE SYSTEM SHALL hash and ingest it normally as a valid distinct element.
5. WHEN `add` sees a hash whose remaining $64 - p$ bits are all zero, THE SYSTEM SHALL clamp `rho` via the guard bit (`(h << p) | (1L << (p - 1))`) so `rho` never exceeds $65 - p$ and fits in 6 bits.

## Acceptance Criteria
- **AC1 (R1–R4):** `HyperLogLog` allocates $2^p$ registers for $p \in [4, 18]$, updates `registers[idx]` only when `rho > registers[idx]`, applies $\alpha_m m^2 / \sum 2^{-r_j}$ in mid-range, and switches to linear counting when $E \le 2.5m$ and $V > 0$.
- **AC2 (R5):** Over $\ge 100$ seeded trials at $m=1024$ and $m=16384$, empirical relative-error standard deviation is within $\pm 15\%$ of $1.04/\sqrt{m}$.
- **AC3 (R6–R9):** `HllPlusPlus` uses 64-bit hashing with no $2^{32}$ large-range correction, applies interpolated Heule bias correction when $E \le 5m$, keeps relative error $< 5\%$ across $[10, 10^7]$ for $p \ge 12$, and diverges cleanly from original HLL in the small-range regime.
- **AC4 (R10–R11):** `BYTE` and `PACKED` backends return identical per-index register values and identical `estimateCardinality()` on the same stream.
- **AC5 (FM1–FM5):** Out-of-range `p`, `null` inputs, and unknown backend strings throw immediately; empty sketches return `0.0`.

## Design
```java
package dev.samhb.sketches.hll;

public class HyperLogLog implements CardinalitySketch {
    protected final int p;            // precision; m = 1<<p
    protected final int m;
    protected final Hasher hasher;
    protected byte[] registers;       // register[j] = max leading-zero-run+1 seen; packed variant swaps this

    public HyperLogLog(int p, Hasher hasher);   // BYTE backend (default)

    /** Register-backend selector, owned here and consumed by the JMH suite (07). */
    public enum Backend { BYTE, PACKED }
    /** backend ∈ {"BYTE","PACKED"}: "BYTE" -> byte[m] registers; "PACKED" -> 6-bit long[] registers. */
    public static HyperLogLog of(int p, String backend, Hasher hasher);

    protected int getRegister(int idx) { return registers[idx] & 0xFF; }
    protected void setRegister(int idx, int rho) { registers[idx] = (byte) rho; }

    @Override public void add(byte[] key) {
        long h  = hasher.hash64(key, 0, key.length);
        int  idx = (int) (h >>> (64 - p));                 // top p bits -> register
        long w   = (h << p) | (1L << (p - 1));             // remaining bits, guard low bit
        int  rho = Long.numberOfLeadingZeros(w) + 1;       // leading-zero count on 64-bit word
        if (rho > getRegister(idx)) setRegister(idx, rho);
    }

    @Override public double estimateCardinality() {
        double sum = 0; int zeros = 0;
        for (int j = 0; j < m; j++) {
            int r = getRegister(j);
            sum += 1.0 / (1L << r);
            if (r == 0) zeros++;
        }
        double e = Alpha.forM(m) * m * m / sum;            // R2
        if (e <= 2.5 * m && zeros != 0)                    // R3
            return LinearCounting.estimate(m, zeros);
        return e;
    }
}

public final class HllPlusPlus extends HyperLogLog {
    // 64-bit hash (inherited), no large-range correction (R6),
    // bias-corrected small-to-mid range (R7):
    @Override public double estimateCardinality() {
        double e = rawEstimate();
        double eCorrected = (e <= 5 * m) ? e - BiasCorrection.bias(p, e) : e;
        double h = (zeroRegisters() != 0)
                 ? LinearCounting.estimate(m, zeroRegisters()) : eCorrected;
        return (h <= BiasCorrection.threshold(p)) ? h : eCorrected;
    }
}

public final class Alpha {
    static double forM(int m) {                            // Flajolet 2007 constants
        switch (m) { case 16: return 0.673; case 32: return 0.697; case 64: return 0.709;
                     default: return 0.7213 / (1.0 + 1.079 / m); }
    }
}

public final class LinearCounting { static double estimate(int m, int zeros){ return m*Math.log((double)m/zeros); } }
```

Register backend: start with `byte[m]` (one register per byte). The packed backend stores 6-bit
registers in a `long[]` (`ceil(6m/64)` longs) with get/set via shift+mask; a 64-bit hash bounds
rho ≤ 50 < 64, so 6 bits suffice. The two backends are selected via the static factory
`HyperLogLog.of(int p, String backend, Hasher hasher)` (`backend ∈ {"BYTE","PACKED"}`); the
one-arg constructor `HyperLogLog(int p, Hasher hasher)` is the BYTE default. The `PACKED` register
representation is implemented and owned here (behind the same class) and must be behaviorally
identical to `BYTE` (R10). `BiasCorrection` ships the Heule per-`p` `rawEstimateData` and
`biasData` arrays and does k-nearest interpolation on the raw estimate.

## Current State
- Nothing exists in `.../hll`. [verified] Greenfield.
- Spec 01's `Hasher.hash64`, `CardinalitySketch`, `UniformStream`, and `CardinalityOracle` are the consumed contracts. [assumed] Falsified if 01's signatures change before this merges; depends on 01.
- The α_m constants (0.673, 0.697, 0.709, 0.7213/(1+1.079/m)) and 1.04/√m standard error are from Flajolet 2007. [verified]
- The Heule bias-correction and 64-bit-hash-removes-large-range-correction claims are from Heule 2013. [verified] The empirical bias table values must be transcribed from the paper's appendix / Google's published data — [unverified] until transcribed and checked against the paper.

## Tests
- `addUpdatesRegisterWithLeadingZeroMax (R1)`
- `rawEstimateUsesHarmonicMeanAndAlpha (R2)`
- `switchesToLinearCountingBelowThreshold (R3)`
- `allocatesTwoToThePRegisters_p4_to_p18 (R4)`
- `hllStandardErrorMatchesPredicted_across1024Buckets (R5)`
- `hllStandardErrorMatchesPredicted_across16384Buckets (R5)`
- `hllPlusPlusAppliesNoLargeRangeCorrection_64bit (R6)`
- `hllPlusPlusSubtractsHeuleBias_smallToMidRange (R7)`
- `hllPlusPlusUnder5pctError_from10_to_1e7 (R8)`
- `originalVsPlusPlusDivergeInSmallRange (R9)`
- `packedRegistersEqualByteRegisters_sameStream (R10)`
- `factorySelectsByteVsPackedBackend_identicalEstimates (R11)`
- **High-risk mutants to kill:**
  - `Long.numberOfLeadingZeros(w) + 1` off-by-one (`+ 0` or missing guard bit `1L << (p - 1)`) on (R1)
  - `idx = (int) (h >>> (64 - p))` signed `>>` vs unsigned `>>>` or `64 - p` off-by-one on (R1)
  - Linear-counting threshold `e <= 2.5 * m && zeros != 0` (`<` vs `<=`, `||` vs `&&`) on (R3)
  - 6-bit packed register cross-word boundary (`bitOffset % 64 > 58`) shift/mask truncation on (R10)

## Constraints
- Dependencies: `01-sketch-foundations-and-hashing.md` must merge first.
- Backward compatibility: n/a (new module). The `CardinalitySketch` contract from 01 must not be altered here; if a signature gap appears, fix it in 01 in the same revision, not by diverging locally.
- Oracle Contract: Validates cardinality estimates against `CardinalityOracle` from `01-sketch-foundations-and-hashing.md`.

## Context
- Flajolet, Fusy, Gandouet, Meunier, **"HyperLogLog: the analysis of a near-optimal cardinality estimation algorithm" (2007)** — source of α_m, 1.04/√m, and the small/large-range corrections.
- Heule, Nunkesser, Hall, **"HyperLogLog in Practice" (2013)** — HLL++: 64-bit hashing, sparse representation, empirical bias correction (R6, R7).
- Redis HyperLogLog implementation notes (Antirez) — practical dense-vs-sparse and 6-bit register packing (R10), referenced by shortlist §6.
- Shortlist §1 and §2 (Phase 1) — the original-vs-HLL++ small-range divergence as the headline plot.

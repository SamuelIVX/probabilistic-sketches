# Spec: Experimental Harness — Measured-vs-Predicted Error (the deliverable)

## Objective
Build the driver that turns four working sketches into the project's actual deliverable: parameter
sweeps run over many seeded trials, ground truth from the exact oracles, CSV emission, and Python
plots that overlay each sketch's *empirical* error on its *theoretical* prediction with an honest
variance band. This spec is not an afterthought — it is the reason the project exists (the bounds
are empirically verified), so it specifies the exact sweep ranges, trial counts, and the predicted-
error formula each structure is checked against.

## Scope
- Package / Module: `probabilistic-sketches` / `src/main/java/dev/samhb/sketches/harness`, plus `analysis/`
  (Python) at repo root
- Modifies (creates):
  - `src/main/java/dev/samhb/sketches/harness/Sweep.java` (sweep definition + runner)
  - `src/main/java/dev/samhb/sketches/harness/TrialResult.java`
  - `src/main/java/dev/samhb/sketches/harness/CsvWriter.java`
  - `src/main/java/dev/samhb/sketches/harness/HllSweep.java`
  - `src/main/java/dev/samhb/sketches/harness/CmsSweep.java`
  - `src/main/java/dev/samhb/sketches/harness/TDigestSweep.java`
  - `src/main/java/dev/samhb/sketches/harness/CuckooSweep.java`
  - `src/main/java/dev/samhb/sketches/harness/HarnessMain.java` (one command runs all)
  - `analysis/plot_hll.py`, `analysis/plot_cms.py`, `analysis/plot_tdigest.py`,
    `analysis/plot_cuckoo.py`, `analysis/plot_common.py`
  - `src/test/java/dev/samhb/sketches/harness/SweepTest.java`
- Off-limits: the sketch internals — `02-hyperloglog.md` … `05-cuckoo-filter.md` own their
  `.../hll|cms|tdigest|cuckoo` packages; the harness consumes their public APIs and must not reach
  into their internals. Spec 01 owns the streams and oracles — consume them. JMH throughput/memory
  microbenchmarks belong to `07-jmh-benchmark-suite.md`; the harness measures *statistical error*,
  not JIT-warmed throughput, so do not add `@Benchmark` here (a coarse wall-clock column is fine).

## Non-Goals
- No JMH-grade timing (that is spec 07); the harness may record coarse wall-clock only.
- No new estimation logic; the harness only orchestrates sketches, oracles, and streams.
- No interactive dashboard; output is CSV + static matplotlib PNGs.

## Invariants
1. Every independently seeded trial cell receives a deterministic, distinct seed derived from the base seed (including the `CuckooFilter(..., evictionSeed)` RNG). Multiple emitted observations from the same trial cell intentionally share that trial's seed for paired comparisons: CMS shares a seed across queried keys, Cuckoo shares a seed across load targets, and t-digest shares a seed across both quantiles and compression values for the same `(dist, trial)`. Re-running `HarnessMain` with the same base seed yields byte-identical deterministic CSV columns (excluding `wallclock_ns`, which measures host runtime).
2. All four CSVs share the exact schema `sketch,config,seed,trial,predicted_error,measured_error,failure_load,size_bytes,exact_size_bytes,ops_count,wallclock_ns,exact_wallclock_ns` (with `failure_load` set to `NaN` for non-Cuckoo sweeps and `predicted_error` set to `NaN` for t-digest, which compares against the histogram baseline).
3. Every plot script renders a variance band (mean/median + spread from the trial population) alongside the theoretical prediction—never a bare single-trial line.
4. The harness consumes only public sketch and oracle APIs without mutating sketch internals.

## Requirements

1. WHEN a sweep runs, THE SYSTEM SHALL execute every independently seeded trial cell with a recorded deterministic, distinct seed (paired observations from the same trial cell intentionally share that seed: CMS across queried keys, Cuckoo across load targets, and t-digest across quantiles and compression values for the same `(dist, trial)`), and re-running the sweep with the same base seed SHALL reproduce byte-identical deterministic CSV columns (excluding `wallclock_ns`).
2. WHEN the HLL sweep runs, THE SYSTEM SHALL sweep precision p over {4,6,8,10,12,14,16} (m = 2^p from 16 to 65536) crossed with true cardinalities {10^2,10^3,10^4,10^5,10^6,10^7}, at ≥1000 trials per cell, and record relative error per trial.
3. WHEN the HLL sweep is plotted, THE SYSTEM SHALL overlay the empirical **standard deviation of relative error** (with a 99% bootstrap/$\chi^2$ confidence band from the trial population) against the predicted standard-error curve **1.04/√m** in the pure HLL regime ($n \ge 5m$, where $E > 2.5m$ across trials) and the occupancy-aware linear-counting standard error in the low-occupancy regime ($n \le 0.5m$, e.g. $\approx 1/\sqrt{2m}$ at $p=16, n=100$) — HLL is unbiased, so its *mean* relative error is ≈0 while 1.04/√m is the *spread*, and the two must not be conflated — and the applicable theoretical prediction SHALL fall within the 99% empirical confidence interval (and within $\pm 20\%$ point-estimate tolerance for $T \ge 1000$ trials) in both pure regimes (cells in the $0.5m < n < 5m$ HLL/LC transition zone, such as $p=12, n=10^4$, are plotted with their empirical band and annotated as mixed-regime).
4. WHEN the CMS sweep runs, THE SYSTEM SHALL sweep (ε, δ) over ε ∈ {0.1, 0.01, 0.001} and δ ∈ {0.1, 0.01} (deriving w=⌈e/ε⌉, d=⌈ln(1/δ)⌉) on Zipfian streams (θ ∈ {0.8,1.0,1.2}) of total mass N=10^6, at T ≥ 100 independently seeded sketches per cell, recording one row per `(config, trial, queried_key)` to preserve per-key over-count distributions.
5. WHEN the CMS sweep is plotted, THE SYSTEM SHALL verify per tested key across the T ≥ 100 independently seeded sketches that its over-count failure rate does not exceed δ at the 99% one-sided binomial confidence level (`failures / T <= δ + 3 * sqrt(δ * (1 - δ) / T)`), plotting empirical over-count distribution against the ε·N line.
6. WHEN the Cuckoo sweep runs, THE SYSTEM SHALL sweep fingerprint length f ∈ {8,12,16} and bucket size b=4 across load factors α from 0.5 to failure, recording measured false-positive rate and the load factor at insertion failure, at ≥100 trials per cell.
7. WHEN the Cuckoo sweep is plotted, THE SYSTEM SHALL overlay measured FP-rate against the load-aware predicted curve **ε(α) ≈ 2bα/2^f** (which reduces to $2b/2^f$ at full load $\alpha \to 1$) and plot achievable load factor vs f.
8. WHEN the t-digest sweep runs, THE SYSTEM SHALL sweep compression δ ∈ {50,100,200,500} across stream distributions {Gaussian, log-normal, Pareto} of ≥10^6 samples, at ≥100 trials per cell, recording quantile error at {p50,p90,p99,p999} against the exact `QuantileOracle`.
9. WHEN the t-digest sweep is plotted, THE SYSTEM SHALL show quantile error shrinking toward the tails (p999 tighter than p50) and beating an equal-memory fixed-bucket histogram, with error measured in rank space as `|exactCdf(estimated) - q|` against the exact `QuantileOracle` since t-digest has no closed-form scalar bound.
10. WHEN every sweep completes, THE SYSTEM SHALL emit, per sketch, a memory-vs-exact table (sketch `sizeInBytes()` vs the oracle's exact footprint) and a coarse throughput-vs-exact column, and the plots SHALL render the empirical curve **overlaying** the predicted curve for all four sketches.
11. WHEN a sweep cell reports a single trial rather than an aggregate, THE SYSTEM SHALL still render the variance band from the trial population and SHALL NOT collapse the distribution to a bare mean line (the band is mandatory — a single lucky trial must be indistinguishable from correct only if the band is shown).

## Failure Modes & Edge Cases
1. WHEN `HarnessMain` or `CsvWriter` receives a `null` output directory, unwritable path, or non-positive base trial count, THE SYSTEM SHALL fail closed by throwing `IllegalArgumentException` or `UncheckedIOException` before starting sweeps.
2. WHEN a Python plot script (`analysis/plot_*.py`) receives a missing, empty, or schema-mismatched CSV, THE SYSTEM SHALL exit with a non-zero status code and a diagnostic message rather than emitting a blank/partial PNG.
3. WHEN a Cuckoo sweep cell hits `InsertionFailure` before reaching the target load factor, THE SYSTEM SHALL record the failure load factor cleanly in `TrialResult` without aborting remaining trials or leaving unclosed CSV streams.
4. WHEN `exactSizeBytes` or `wallClockNanos` is recorded, THE SYSTEM SHALL report positive values (clamping zero-nanosecond clock granularity only as recorded, never fabricating negative durations).

## Acceptance Criteria
- **AC1 (R1, R10):** Running `HarnessMain` twice with the same base seed produces byte-identical CSVs across all deterministic columns (`sketch,config,seed,trial,predicted_error,measured_error,failure_load,size_bytes,exact_size_bytes,ops_count`), while `wallclock_ns` and `exact_wallclock_ns` record non-negative elapsed times for throughput comparison separately from the determinism check.
- **AC2 (R2–R3):** HLL sweep runs $p \in \{4,6,8,10,12,14,16\} \times \{10^2..10^7\}$ at $\ge 1000$ trials/cell; `plot_hll.py` renders 99% bootstrap/$\chi^2$ confidence bands containing $1.04/\sqrt{m}$ in the pure HLL regime ($n \ge 5m$) and the linear-counting prediction in the low-occupancy regime ($n \le 0.5m$), and annotates $0.5m < n < 5m$ transition cells (e.g. $p=12, n=10^4$).
- **AC3 (R4–R5):** CMS sweep runs $(\varepsilon, \delta) \times \theta \in \{0.8, 1.0, 1.2\}$ at $T \ge 100$ independently seeded sketches/cell, emits per-key rows, and verifies per tested key that `failures / T <= δ + 3 * sqrt(δ * (1 - δ) / T)` (99% one-sided binomial bound against `p_fail <= δ`).
- **AC4 (R6–R7):** Cuckoo sweep runs $f \in \{8, 12, 16\}$ at $b=4$ ($\ge 100$ trials/cell) and overlays measured FP-rate against the load-aware prediction $\varepsilon(\alpha) \approx 2b\alpha / 2^f$ plus `failure_load`.
- **AC5 (R8–R9, R11):** t-digest sweep runs $\delta \in \{50, 100, 200, 500\}$ across Gaussian/log-normal/Pareto ($\ge 100$ trials/cell), measures rank error `|exactCdf(estimated) - q|` showing tail error beating an equal-memory histogram, and all plots render variance bands.
- **AC6 (FM1–FM4):** Invalid paths/trial counts and malformed CSVs fail closed; Cuckoo `InsertionFailure` is captured per-trial without aborting the sweep.

## Design
```java
package dev.samhb.sketches.harness;

/** One sweep = a cartesian product of parameter axes, each cell run for `trials` seeded runs. */
public interface Sweep {
    String name();
    int    trials();
    void   run(CsvWriter out);          // writes one row per (config, trial)
}

public record TrialResult(
    String sketch, String config, long seed, int trial,
    double predictedError, double measuredError, double failureLoad,
    long sizeBytes, long exactSizeBytes, long opsCount,
    double wallClockNanos, double exactWallClockNanos) {}

public final class CsvWriter implements AutoCloseable {
    void header(String... cols);
    void row(Object... values);
}

public final class HllSweep implements Sweep {
    static final int[]  P_VALUES     = {4,6,8,10,12,14,16};                 // R2
    static final long[] CARDINALITIES= {100,1_000,10_000,100_000,1_000_000,10_000_000};
    static final int    TRIALS       = 1000;                                // R2
    // predictedError(m) = 1.04 / Math.sqrt(m)                              // R3
}

public final class CmsSweep implements Sweep {
    static final double[] EPS   = {0.1, 0.01, 0.001};                       // R4
    static final double[] DELTA = {0.1, 0.01};
    static final double[] THETA = {0.8, 1.0, 1.2};
    static final long     N     = 1_000_000;
    static final int      TRIALS= 100;
    // predictedBound = eps * N                                            // R5
}

public final class CuckooSweep implements Sweep {
    static final int[] F   = {8,12,16};   static final int B = 4;           // R6
    static final int   TRIALS = 100;
    // predictedFp(f, alpha) = (2.0 * B * alpha) / (1L << f)                  // R7
}

public final class TDigestSweep implements Sweep {
    static final int[]    COMPRESSION = {50,100,200,500};                   // R8
    static final String[] DISTS = {"gaussian","lognormal","pareto"};
    static final double[] QUANTILES = {0.50,0.90,0.99,0.999};
    static final int      TRIALS = 100;
    // no closed-form scalar bound: predictedError = Double.NaN,            // R9
    // measuredError = |exactCdf(estimated) - q| (rank error), compared against
    // equal-memory histogram rank error emitted in a companion baseline series
}
```
CSV columns (uniform across sweeps): `sketch,config,seed,trial,predicted_error,measured_error,
failure_load,size_bytes,exact_size_bytes,ops_count,wallclock_ns,exact_wallclock_ns`. Python `plot_common.py` provides `overlay(df,
predicted_col, measured_col)` drawing the mean line + ±1σ shaded band + the predicted curve on one
axis. `HarnessMain` runs all four sweeps and writes `results/<sketch>.csv`; the plot scripts read
those and write `results/<sketch>.png`.

## Current State
- Nothing exists in `.../harness` or `analysis/`. [verified] Greenfield.
- Consumes the public APIs of specs 01–05. [assumed] Depends on all of them; a sweep for a given sketch is runnable as soon as that sketch merges, but the full deliverable needs 02–05.
- 1.04/√m (HLL), ε·N (CMS), 2b/2^f (Cuckoo) are the exact predicted-error formulas from the source papers. [verified] t-digest has no closed-form scalar bound, so it is checked against the exact oracle and an equal-memory histogram. [verified] (shortlist §2 Phase 5, §4 "confusing standard error with a worst-case bound").
- ≥1000 trials for HLL / ≥100 for the others is the shortlist's stated minimum to reveal variance rather than a lucky single run. [verified] (shortlist §4 "too few trials to see the variance").

## Tests
- `sweepReproducesIdenticalCsv_sameBaseSeed (R1)`
- `hllSweepCoversAllPAndCardinalityCells (R2)`
- `hllEmpiricalSigmaWithinBandOfPredicted_1_04overSqrtM (R3)`
- `cmsSweepDerivesWidthDepthFromEpsilonDelta (R4)`
- `cmsFractionWithinEpsilonN_atLeast1MinusDelta (R5)`
- `cuckooSweepRecordsFpRateAndFailureLoad (R6)`
- `cuckooMeasuredFpOverlaysPredicted_2bOver2f (R7)`
- `tdigestSweepMeasuresQuantileErrorAgainstOracle (R8)`
- `tdigestTailErrorTighterAndBeatsHistogram (R9)`
- `emitsMemoryAndThroughputTables_allFourSketches (R10)`
- `plotsRenderVarianceBandNotBareMean (R11)`
- **High-risk mutants to kill:**
  - Seed derivation reusing the same seed across `trial` or `config` axes (collapsing variance to 0) on (R1, R11)
  - HLL error aggregation computing `mean(relError)` instead of `stddev(relError)` when comparing against $1.04/\sqrt{m}$ on (R3)
  - CMS `(1 - delta)` fraction boundary (`>=` vs `>`, strict `< eps * N` vs `<= eps * N`) on (R5)
  - `CsvWriter` flushing/closing omission leaving truncated trailing rows on (R1, FM3)

## Constraints
- Dependencies: `01`–`05` must merge first for the complete run; incrementally, each sketch's sweep depends only on `01` + that sketch's spec.
- Backward compatibility: n/a (new module). The CSV column contract, once set, is consumed by the Python plot scripts — changing it requires updating `analysis/*.py` in the same revision.
- Oracle Contract: Consumes `CardinalityOracle`, `FrequencyOracle`, and `QuantileOracle` from `01-sketch-foundations-and-hashing.md` as ground truth for every sweep cell.

## Context
- Shortlist §2 (Phase 5, "the actual deliverable"), §4 (trial counts, standard-error-is-not-a-worst-case-bound), §6 — the design basis for this spec.
- Flajolet 2007 (1.04/√m), Cormode & Muthukrishnan 2005 (ε·N), Fan 2014 (2b/2^f), Dunning & Ertl (t-digest tail accuracy) — the predicted-error formulas each sweep verifies.
- The evidence artifact defined in `README.md` "Definition of done" — empirical overlaying predicted with a variance band.

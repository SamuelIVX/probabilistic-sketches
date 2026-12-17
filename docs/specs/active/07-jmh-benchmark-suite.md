# Spec: JMH Benchmark Suite and Optimized Backends

## Objective
Measure the memory footprint and throughput of each sketch against its exact baseline using JMH
(Java Microbenchmark Harness) done correctly — warmup, `Blackhole` consumption, `@State`-fed
non-constant inputs — so the throughput-vs-exact table in the deliverable is trustworthy rather
than an order of magnitude off. This spec **benchmarks and retests** the performance-oriented
optimized backends — the 6-bit-packed HLL registers (owned by `02`), the `int[][]` CMS counters
(owned by `03`), and the primitive-array Cuckoo table (owned by `05`) — proving each still matches
its correctness reference. It does **not** define or land those backends; it consumes each owning
spec's backend selector.

## Scope
- Package / Module: `probabilistic-sketches` / `src/jmh/java/dev/samhb/sketches/bench` (JMH source set)
- Modifies (creates):
  - `src/jmh/java/dev/samhb/sketches/bench/HllBenchmark.java`
  - `src/jmh/java/dev/samhb/sketches/bench/CmsBenchmark.java`
  - `src/jmh/java/dev/samhb/sketches/bench/TDigestBenchmark.java`
  - `src/jmh/java/dev/samhb/sketches/bench/CuckooBenchmark.java`
  - `src/jmh/java/dev/samhb/sketches/bench/ExactBaselineBenchmark.java` (HashSet/HashMap/sorted)
  - `src/jmh/java/dev/samhb/sketches/bench/HashBenchmark.java` (murmur3 vs xxhash vs Object.hashCode)
  - `build.gradle` JMH plugin config (or `pom.xml` jmh profile) — build-tooling edit only
  - `src/test/java/dev/samhb/sketches/hll/PackedRegisterEquivalenceTest.java`
- Off-limits: the correctness specs and their WHEN/SHALL contracts — `02`–`05` own the sketches'
  observable behavior **and their optimized backends**: the packed-HLL register backend and its
  `HyperLogLog.of(int p, String backend, Hasher hasher)` selector are owned by `02` (R10/R11); the
  compact `int[][]` CMS counter backend and its
  `CountMinSketch.of(CmsDimensions dim, Hasher hasher, int topK, String backend)` selector are
  owned by `03` (R11); the primitive-array Cuckoo table is owned by `05`. This spec consumes and
  benchmarks those selectors and re-asserts equivalence (e.g. the packed-HLL equivalence is R10 of
  `02`, retested here); it must NOT add a new backend or change any estimation result.
  `06-experimental-harness.md` owns the statistical error sweeps and their CSVs — do not put
  `@Benchmark` methods in the harness or statistical assertions here.

## Non-Goals
- No SIMD/Vector API work (JDK Vector API is a possible far-future note, not in scope).
- No new sketches or new estimators.
- No changing the public API of any sketch (optimized backends are selected through each owning spec's factory: `02`'s `HyperLogLog.of` and `03`'s `CountMinSketch.of`).

## Invariants
1. All `@Benchmark` methods consume results via `Blackhole` (or return a non-trivial value) and pull inputs from pre-allocated `@State` fields so dead-code elimination and constant-folding are prevented.
2. Setup and input generation occur exclusively in `@Setup` methods, never inside timed `@Benchmark` methods.
3. Exact baseline benchmarks (`ExactBaselineBenchmark`) process the exact same `UniformStream`/`ZipfianStream` workload sizes as the corresponding sketch benchmarks.
4. Optimized backends (`PACKED` HLL, `INT` CMS) never alter observable estimation semantics relative to their reference backends (`BYTE` HLL, `LONG` CMS) within their supported counter range (`<= Integer.MAX_VALUE` for `INT` CMS).

## Requirements
1. WHEN a throughput benchmark runs, THE SYSTEM SHALL use ≥5 warmup iterations and ≥5 measurement iterations so the JIT has compiled the hot path before measurement.
2. WHEN a benchmark produces a result, THE SYSTEM SHALL consume it via a `Blackhole` (or return it) so dead-code elimination cannot delete the sketch call under test.
3. WHEN benchmark inputs are supplied, THE SYSTEM SHALL feed non-constant keys from a `@State` object so the JIT cannot constant-fold the hashed value.
4. WHEN the HLL add-throughput benchmark runs, THE SYSTEM SHALL report ops/sec for both the `byte[]` and 6-bit-packed register backends at p ∈ {12,14}.
5. WHEN the packed-register HLL backend is benchmarked, THE SYSTEM SHALL first pass an equivalence test asserting identical register values vs the `byte[]` backend on the same stream (guarding that the packed backend is a pure optimization).
6. WHEN memory is reported, THE SYSTEM SHALL record each sketch's `sizeInBytes()` and the exact baseline's measured retained size for a fixed workload, producing the memory-vs-exact ratio.
7. WHEN the CMS benchmark runs, THE SYSTEM SHALL compare `long[][]` vs `int[][]` counter backends and plain vs conservative update throughput.
8. WHEN the hash benchmark runs, THE SYSTEM SHALL report throughput of murmur3-128, xxHash64, and `Object.hashCode()`, documenting that the strong hashes are used despite any speed gap because weak hashing voids the error bounds (cross-referencing `01`).
9. WHEN the Cuckoo benchmark runs, THE SYSTEM SHALL measure both `mightContain` and `add` (insertion) throughput at load factors {0.5, 0.9} to expose eviction-chain cost near capacity.
10. WHEN any benchmark measures against the exact baseline, THE SYSTEM SHALL use the same input stream and workload size as the sketch so the comparison is apples-to-apples, and SHALL NOT time setup/allocation inside the measured method.

## Failure Modes & Edge Cases
1. WHEN `HllBenchmark` or `CmsBenchmark` receives an unsupported `@Param` backend string, THE SYSTEM SHALL fail fast in `@Setup` via the owning factory's `IllegalArgumentException`.
2. WHEN the `keys` array index `i++` advances past `keys.length`, THE SYSTEM SHALL wrap cleanly via bit-mask `& (keys.length - 1)` (requiring `keys.length` to be a power of two) without `ArrayIndexOutOfBoundsException`.
3. WHEN `ExactBaselineBenchmark` or memory probing runs on large cardinalities, THE SYSTEM SHALL ensure JVM heap/fork flags are sufficient or fail visibly rather than silently truncating workloads.
4. WHEN the JMH smoke test runs in CI (`warmup=0, measurement=1`), THE SYSTEM SHALL execute at least one operation per `@Benchmark` class without timing assertions so wiring regressions are caught deterministically.

## Acceptance Criteria
- **AC1 (R1–R3, R10):** All JMH benchmarks configure $\ge 5$ warmup and $\ge 5$ measurement iterations, feed non-constant `@State` keys, consume outputs via `Blackhole`/return, and exclude setup from timed methods.
- **AC2 (R4–R5, R7):** `HllBenchmark` reports ops/sec for `BYTE` vs `PACKED` at $p \in \{12, 14\}$ after passing `PackedRegisterEquivalenceTest`; `CmsBenchmark` compares `LONG` vs `INT` and plain vs conservative update.
- **AC3 (R6, R8–R9):** Memory probe emits non-zero retained sizes (`results/memory.csv`), `HashBenchmark` covers `Murmur3_128`, `XxHash64`, and `Object.hashCode()`, and `CuckooBenchmark` measures both `mightContain` and `add` at load factors `{0.5, 0.9}`.
- **AC4 (FM1–FM4):** Smoke test executes all `@Benchmark` classes cleanly, and index wraparound handles arbitrary iteration counts without out-of-bounds errors.

## Design
```java
package dev.samhb.sketches.bench;

@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)            // R1
@Measurement(iterations = 5, time = 1)       // R1
@Fork(1)
@State(Scope.Thread)
public class HllBenchmark {
    @Param({"12","14"}) int p;               // R4
    @Param({"BYTE","PACKED"}) String backend;
    private HyperLogLog sketch;
    private byte[][] keys;                    // R3: precomputed non-constant inputs
    private int i;

    @Setup(Level.Iteration) public void setup() {
        sketch = HyperLogLog.of(p, backend, new Murmur3_128(0));
        keys   = precompute(new UniformStream(42, 1L<<24), 1<<20); // R10: setup outside timed method
        i = 0;
    }

    @Benchmark public void add(Blackhole bh) { // R2, R3
        sketch.add(keys[(i++) & (keys.length-1)]);
        bh.consume(sketch);
    }
}
```
`ExactBaselineBenchmark` benchmarks `HashSet.add`/`HashSet.size`, `HashMap.merge`, and full-sort
quantiles under the identical `@State` workload. `CmsBenchmark` `@Param`s over
`{"LONG","INT"}` and selects the counter backend via `03`'s factory
`CountMinSketch.of(CmsDimensions dim, Hasher hasher, int topK, String backend)` (R7); `HllBenchmark`
selects registers via `02`'s `HyperLogLog.of(int p, String backend, Hasher hasher)` over
`{"BYTE","PACKED"}` (R4). `HashBenchmark` `@Param`s over the three hashers.
Memory (R6) is measured with a retained-size probe (`java.lang.instrument` agent or JOL
`GraphLayout`) recorded to `results/memory.csv`, joined with the harness memory column offline.

## Current State
- Nothing exists in `src/jmh`. [verified] Greenfield; JMH source set must be added to the build.
- Consumes specs 01–05 public APIs and their optimized backends, selected through the owning
  specs' factories: `HyperLogLog.of(int p, String backend, Hasher hasher)` with `{"BYTE","PACKED"}`
  (`02` R11), `CountMinSketch.of(CmsDimensions dim, Hasher hasher, int topK, String backend)` with
  `{"LONG","INT"}` (`03` R11), and the Cuckoo primitive table (`05`). [assumed] Depends on those;
  falsified if any of those factory signatures change before this merges. The equivalence of each
  optimized backend is proven under its owning spec (e.g. `02` R10/R11, `03` R11) and retested here
  (R5).
- JMH's warmup/`Blackhole`/`@State` requirements are from the official JMH samples. [verified] (shortlist §6 "benchmark correctly with JMH — do not roll your own timing loop").
- Retained-size measurement via JOL `GraphLayout` is standard. [unverified] until the build dependency is added and a probe runs.

## Tests
- `packedRegistersEqualByteRegisters_sameStream (R5)` — the pure-optimization guard (also `02` R10)
- Benchmarks are validated by `-prof gc` and result sanity, not JUnit assertions; a smoke test
  `benchmarksCompileAndRunOneOp (R1,R2,R3)` runs each `@Benchmark` once via the JMH runner API to
  confirm wiring (warmup=0, measurement=1) without asserting timing.
- `memoryProbeReportsNonZeroRetainedSize (R6)`
- `hashBenchmarkIncludesAllThreeHashers (R8)`
- **High-risk mutants to kill:**
  - `PackedRegisterEquivalenceTest` skipping cross-word 6-bit boundaries (`bitOffset % 64 > 58`) on (R5)
  - `keys[(i++) & (keys.length - 1)]` index mask off-by-one (`keys.length` not power of two) on (R3, FM2)
  - `bh.consume(...)` removal or constant key reuse in `@Benchmark` methods on (R2, R3)

## Constraints
- Dependencies: `01`–`05` must merge first; specifically needs the optimized-backend selectors introduced under `02`/`03`/`05`. Independent of `06` (harness) — the two can be built in parallel and share only the `results/` output directory conventions.
- Backward compatibility: MUST NOT change any sketch's observable estimation behavior; optimized backends are internal and selected through the owning specs' factory backend flags, defaulting to the correctness backend. If a backend diverges, that is a bug in the owning spec (`02`/`03`/`05`), not a spec change introduced here.
- Oracle Contract: n/a (microbenchmarking and pure-optimization equivalence retesting only; statistical correctness is owned by `06-experimental-harness.md`).

## Context
- **JMH (Java Microbenchmark Harness)** official `JMHSample_*` sources — the canonical warmup/`@Benchmark`/`Blackhole`/`@State` patterns (R1–R3).
- Shortlist §6 — "primitive arrays, never boxed types", 6-bit register packing, CMS conservative update, "benchmark correctly with JMH — do not roll your own timing loop", cache-friendly power-of-two layout.
- JOL (Java Object Layout, `openjdk/jol`) — retained-size measurement for the memory-vs-exact table (R6).
- Cross-reference `01-sketch-foundations-and-hashing.md` R2/R9 for why the strong hashes are kept despite any throughput gap (R8).

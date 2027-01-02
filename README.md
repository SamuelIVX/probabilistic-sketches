# probabilistic-sketches

**Live interactive dashboard:** [samuelivx.github.io/probabilistic-sketches](https://samuelivx.github.io/probabilistic-sketches/) — bit-exact TypeScript/Next.js port with real-time parameter tuning, error-vs-bound charts, and `PSK1`/JSON snapshot import & export (`web/`).

## The problem

Counting unique users, tracking heavy hitters, computing tail latency, and checking set membership are easy when you can keep every item in memory. On a real stream, exact structures grow without bound. A `HashSet` holding 16,384 keys already retains 1.44 MB in Java. Under JMH, our exact quantile oracle (`QuantileOracle`, backed by a growable `double[]`) threw `OutOfMemoryError` in about two seconds.

## What this project solves and proves

Every sketch in this repo trades a bounded amount of error for fixed, tiny memory, and every claim is verified empirically against exact ground truth:

- **HyperLogLog & HLL++** (`hll`): estimates distinct counts using `BYTE` or 6-bit `PACKED` registers, linear counting, and Heule (2013) bias correction. HLL++ adds a `SPARSE`-to-`PACKED` storage mode (same `p`-bit register index, not the paper's 25-bit sparse encoding) for small cardinalities and enforces hash-identity compatibility on `merge()`.
- **Count-Min Sketch, Conservative Update & Space-Saving** (`cms`): estimates item frequencies on flat 1D `LONG` or `INT` counter arrays with fail-closed overflow checks on both `add()` and `merge()`, a bounded indexed-heap `HeavyHitters` tracker for heuristic candidate top-K (cleared on `merge()` so stale counts are never exposed), and `SpaceSaving` (Metwally et al. 2005) with formal `[count - error, count]` interval bounds and guaranteed recall for keys with frequency `> N/k`. Note that conservative update is nonlinear: merging sums counters element-wise (preserving the no-undercount upper bound, not single-pass conservative equality).
- **t-digest** (`tdigest`): merging digest (`K0`/`K1`/`K2` scale functions) that keeps centroid resolution tight at the tails (`p99`, `p99.9`) while staying mergeable. Self-merge doubles weight to match CMS multiset semantics; mismatched `ScaleFunction` or `compression` fails closed (empty-source merges remain a no-op).
- **Cuckoo Filter, Bloom Filter & Counting Bloom Filter** (`cuckoo`): bucketed fingerprint table with **known-present, multiset** deletion and deterministic rollback on eviction failure, paired with standard `BloomFilter` (`long[]` bitset, `long` bit indexing up to `Integer.MAX_VALUE` words, bounded `maxHashCount`) and `CountingBloomFilter` (`byte[]` counters, single-pass `O(k)` optimistic updates with rollback, safe deletion) baselines to compare space, speed, and delete support. Both Bloom variants enforce hash-identity compatibility on `merge()`.
- **Foundations, Serialization & Demo** (`core`, `hashing`, `streams`, `oracle`, `demo`): `Murmur3_128` and `XxHash64` (zero-allocation via `hash64`, `hashLong`, and `hash128(data, off, len, out)`; immutable `HashIdentity` for safe merges), `SketchIO` (`PSK1` v1 binary serialization with `64 MiB` restore cap and subclass guards), `PartitionedDemo` (4-worker thread-confined aggregation via `SketchIO` vs exact oracles), seeded uniform/Zipfian streams, and exact `HashSet`/`HashMap`/sorted-array oracles.

> **Concurrency contract:** All sketches and filters are **single-threaded** (reusable scratch buffers, mutable registers/tables, and RNG state). `MergingDigest.quantile()`, `cdf()`, and `merge(other)` may flush and mutate internal state (including the source digest on `merge`). Confine each instance to one thread and merge per-worker sketches when aggregating in parallel.

## Verified results

Measured on macOS (Apple Silicon, arm64), Temurin JDK 25, JMH 1.37 (`-wi 5 -i 5 -f 2 -prof gc`), and JOL 0.17.

### Explore retained memory offline

Run `python3 analysis/explorer.py` from the repository root and open the printed
file URL. Select a task and configuration to compare retained bytes with the exact
baseline. The CSV's `ratio_vs_exact` column uses the smaller payload measurement.
Run `python3 -m unittest discover -s analysis` to check the explorer.

### Memory vs exact oracle (16,384 items)

From [docs/results/memory.csv](docs/results/memory.csv) (includes retained workspace arrays for Cuckoo, CMS, Bloom, Counting Bloom, and `MergingDigest`):

- `HLL p=12, PACKED`: **3.1 KB** (3.2 KB retained) vs 1.44 MB exact (**0.21%**)
- `HLL p=14, PACKED`: **12.3 KB** (12.4 KB retained) vs 1.44 MB exact (**0.85%**)
- `Bloom` (`fp=0.01`): **19.6 KB** (19.7 KB retained, no delete) vs 1.44 MB exact (**1.36%**)
- `CMS INT` (`ε=0.01, δ=0.01`): **10.3 KB** (10.5 KB retained) vs 339.8 KB exact (**3.02%**)
- `Cuckoo` (`f=12, b=4`): **55.2 KB** (55.4 KB retained, incl. 6 KB workspace, supports delete) vs 1.44 MB exact (**3.83%**)
- `CMS LONG` (`ε=0.01, δ=0.01`): **20.5 KB** (20.8 KB retained) vs 339.8 KB exact (**6.03%**)
- `Counting Bloom` (`fp=0.01`): **157.1 KB** (157.2 KB retained, supports delete — **2.85× larger than Cuckoo**) vs 1.44 MB exact (**10.90%**)
- `t-digest` (`compression=50`): **17.0 KB** (17.3 KB retained, incl. `bufferUniform` + zero-alloc flush scratch) vs 131.1 KB exact (**12.96%**)

### Optimization progression (throughput)

After the initial baseline ([docs/results/jmh.csv](docs/results/jmh.csv)), we removed per-call allocations in hot loops (`hash128(..., out)`, `hashLong` via `Long.reverseBytes`, reusable Cuckoo rollback buffers, reusable CMS scratch columns), flattened CMS to 1D arrays, dropped redundant `Math.addExact` after the `INT` overflow pre-check, batched the quantile JMH benchmarks at 65,536 samples, added `BloomFilter` and `CountingBloomFilter` baselines, and added fail-closed `Long.MAX_VALUE` preflighting to `CMS` `LONG` (explaining `0.76×` on `LONG, PLAIN`, now matching `INT, PLAIN`):

| Benchmark | Baseline (`jmh.csv`) | Latest (`final-jmh.csv`, `after-pr16.csv`, `counting-bloom-opt.csv`, `tdigest-p03.csv`) | Change | Alloc / op |
|---|---:|---:|---:|---:|
| `CuckooBenchmark.add` (`0.9` load) | 4.83M ops/s | **13.42M ops/s** | **2.78×** | 0.18 B/op |
| `CuckooBenchmark.add` (`0.5` load) | 32.32M ops/s | **42.30M ops/s** | **1.31×** | 0.08 B/op |
| `CuckooBenchmark.mightContain` (`0.5` load) | 36.77M ops/s | **49.85M ops/s** | **1.36×** | 0.014 B/op |
| `CuckooBenchmark.mightContain` (`0.9` load) | 35.56M ops/s | **44.17M ops/s** | **1.24×** | 0.019 B/op |
| `BloomBenchmark.add` | — | **70.18M ops/s** | Baseline (no delete) | 0.016 B/op |
| `BloomBenchmark.mightContain` | — | **66.78M ops/s** | Baseline (no delete) | 0.017 B/op |
| `CountingBloomBenchmark.add` | — | **62.89M ops/s** | Supports delete (batch=8,192) | 19.20 B/op |
| `CountingBloomBenchmark.mightContain` | — | **67.20M ops/s** | Supports delete (2.85× Cuckoo RAM) | 0.012 B/op |
| `CmsBenchmark.add` (`LONG, CONSERVATIVE`) | 25.33M ops/s | **43.06M ops/s** | **1.70×** | 0.043 B/op |
| `CmsBenchmark.add` (`INT, CONSERVATIVE`) | 27.17M ops/s | **42.84M ops/s** | **1.58×** | 0.043 B/op |
| `CmsBenchmark.add` (`INT, PLAIN`) | 52.51M ops/s | **65.07M ops/s** | **1.24×** | 0.028 B/op |
| `CmsBenchmark.add` (`LONG, PLAIN`) | 86.15M ops/s | **65.50M ops/s** | 0.76× | 0.028 B/op |
| `HllBenchmark.add` (`BYTE, p=12`) | 114.00M ops/s | **156.81M ops/s** | **1.38×** | 0.012 B/op |
| `HllBenchmark.add` (`BYTE, p=14`) | 106.15M ops/s | **153.93M ops/s** | **1.45×** | 0.012 B/op |
| `HllBenchmark.add` (`PACKED, p=12`) | 98.41M ops/s | **128.86M ops/s** | **1.31×** | 0.014 B/op |
| `HllBenchmark.add` (`PACKED, p=14`) | 93.42M ops/s | **124.71M ops/s** | **1.33×** | 0.015 B/op |
| `HashBenchmark.hash64` (`MURMUR3`) | 140.14M ops/s | **197.91M ops/s** | **1.41×** | 0.009 B/op |
| `HashBenchmark.hash64` (`XXHASH64`) | 233.07M ops/s | **287.30M ops/s** | **1.23×** | 0.006 B/op |
| `TDigestBenchmark.add` (`compression=50`) | 11.64M ops/s | **17.06M ops/s** | **1.47×** (alloc: 54.5→0.26 B/op) | 0.264 B/op |
| `TDigestBenchmark.add` (`compression=100`) | 10.87M ops/s | **15.20M ops/s** | **1.40×** (alloc: 60.2→0.51 B/op) | 0.511 B/op |
| `TDigestBenchmark.add` (`compression=200`) | 10.16M ops/s | **13.96M ops/s** | **1.37×** (alloc: 62.4→1.00 B/op) | 1.004 B/op |
| `TDigestBenchmark.addAndQuery` (`c=50/100/200`) | — | **16.91M / 15.09M / 13.78M ops/s** | Ingest + flush + 4 quantiles | 0.264–1.004 B/op |
| `TDigestBenchmark.queryOnly` (`c=50/100/200`) | — | **29.36M / 13.76M / 5.70M ops/s** | 4 quantiles (0 GC pauses) | 0.0002–0.0012 B/op |
| `ExactBaselineBenchmark.quantileAdd` | OOM (>3.2 GB) | **783.81M ops/s** | Fixed (batch=65,536) | 16.0 B/op |

### Empirical error plots

Generated from a quick single-threaded run (`HarnessMain results 42 --trials 20 --max-n 10000`) via `analysis/plot_*.py`:

![HyperLogLog empirical error vs 1.04/sqrt(m)](docs/results/hll.png)
![Count-Min Sketch over-count distribution](docs/results/cms.png)
![Cuckoo filter false-positive rate vs load factor](docs/results/cuckoo.png)
![t-digest rank error vs offline equal-memory histogram](docs/results/tdigest.png)

## How to run

Requires **Java 25** (Gradle wrapper is included). Plotting requires Python with `matplotlib`.

```bash
# Build, compile JMH benchmarks, and run all unit tests
./gradlew check --no-daemon

# Measure retained heap footprint -> results/memory.csv
./gradlew memoryProbe --no-daemon

# Run JMH benchmarks (pass any org.openjdk.jmh.Main flags)
./gradlew jmh --no-daemon --args="-wi 5 -i 5 -f 2 -prof gc -rf csv -rff results/final-jmh.csv"

# Run the experimental error harness (single-threaded)
java -cp build/classes/java/main dev.samhb.sketches.harness.HarnessMain results 42 --trials 20 --max-n 10000

# Run the partitioned serialization demo (4 workers -> SketchIO -> merge)
java -cp build/classes/java/main dev.samhb.sketches.demo.PartitionedDemo

# Plot generated CSVs (using a venv with pinned matplotlib)
python3 -m venv .venv && .venv/bin/pip install -r analysis/requirements.txt
.venv/bin/python analysis/plot_hll.py results/hll.csv results/hll.png
.venv/bin/python analysis/plot_cms.py results/cms.csv results/cms.png
.venv/bin/python analysis/plot_cuckoo.py results/cuckoo.csv results/cuckoo.png
.venv/bin/python analysis/plot_tdigest.py results/tdigest.csv results/tdigest.png
```

## Layout

- `src/main/java/dev/samhb/sketches/` — sketches, `SketchIO`, hashing, streams, exact oracles, `harness/`, and `demo/`
- `src/jmh/java/dev/samhb/sketches/bench/` — JMH throughput benchmarks and `MemoryProbe`
- `src/test/java/dev/samhb/sketches/` — JUnit 5 correctness, equivalence, smoke, and memory tests
- `analysis/` — matplotlib scripts and `requirements.txt` for HLL, CMS, Cuckoo, and t-digest CSVs
- `docs/results/` — published benchmark CSVs and empirical error plots
- `docs/specs/active/` — design specs `01`–`07`

## License

MIT — see [LICENSE](LICENSE).

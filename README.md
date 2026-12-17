---
project: probabilistic-sketches
category: A
language: Java
specs: 7
estimate: 3–4 wk
status: planned (greenfield)
role: lowest risk, Java warm-up
risk: low — evidence deliverable is spec 06; final spec 07 optional
---

# probabilistic-sketches

Four streaming/probabilistic data structures — HyperLogLog, Count-Min Sketch, t-digest, and
Cuckoo filter — implemented from scratch in Java, each paired with the error guarantee it claims
**and an experiment that proves the implementation actually hits that guarantee**. The deliverable
is not "I coded HyperLogLog"; it is a set of measured-error-vs-predicted-error plots where the
empirical curve overlays the theoretical one, plus memory and throughput tables against an exact
baseline. Because the whole point is that the bounds are empirically verified, the experimental
harness is a first-class deliverable with its own spec (06), not an afterthought.

Repo module root: `src/main/java/dev/samhb/sketches`. Plotting is Python/matplotlib reading CSVs
the harness emits; the sketches themselves are pure Java with primitive-array internals.

## Specs (dependency order)

| Spec | Title | One line |
|------|-------|----------|
| `docs/specs/active/01-sketch-foundations-and-hashing.md` | Sketch interfaces, strong hashing, stream sources, exact oracles | Shared `Sketch` API, a murmur3/xxhash `Hasher` (never `Object.hashCode()`), seeded uniform/Zipfian/sequential stream generators, and the `HashSet`/`HashMap`/sorted-array ground-truth oracle. |
| `docs/specs/active/02-hyperloglog.md` | HyperLogLog + HLL++ | Register array with harmonic-mean estimator, α_m correction, small-range linear counting, and the Heule 2013 64-bit + bias-correction improvements. Standard error 1.04/√m. |
| `docs/specs/active/03-count-min-sketch.md` | Count-Min Sketch | d×w counter table with w=⌈e/ε⌉, d=⌈ln(1/δ)⌉, min-estimate point queries, conservative update, and a heavy-hitters top-k. One-sided (ε,δ) over-count guarantee. |
| `docs/specs/active/04-t-digest.md` | t-digest | Merging t-digest with a scale function that keeps centroids fine at the tails; quantile(q), cdf(x), and mergeable digest-to-digest union. |
| `docs/specs/active/05-cuckoo-filter.md` | Cuckoo filter | Bucketed fingerprint table with partial-key cuckoo hashing, insert/lookup/delete, and measured false-positive rate ε ≈ 2b/2^f. |
| `docs/specs/active/06-experimental-harness.md` | Experimental harness (the deliverable) | Parameter sweeps, ≥100–1000 seeded trials, CSV emission, and measured-vs-predicted error with a variance band for every structure. |
| `docs/specs/active/07-jmh-benchmark-suite.md` | JMH benchmark suite | Correct warmup/`Blackhole`/`@State` microbenchmarks measuring throughput and memory of each sketch vs its exact baseline. |

## Dependency graph

```
                        01-sketch-foundations-and-hashing
                                     │
        ┌───────────────┬───────────┴───────┬───────────────┐
        │               │                   │               │
   02-hyperloglog  03-count-min-sketch  04-t-digest   05-cuckoo-filter
        │               │                   │               │
        └───────────────┴─────────┬─────────┴───────────────┘
                                   │
                    ┌──────────────┴──────────────┐
                    │                              │
           06-experimental-harness        07-jmh-benchmark-suite
```

- **01 is the foundation** every other spec depends on (the `Sketch`/`Hasher` interfaces, the
  stream sources, and the exact oracles).
- **02, 03, 04, 05 are mutually independent** and can be built in parallel or in any order once 01
  merges. 04 (t-digest) is the hardest of the four; 02 and 03 are the quickest.
- **06 (harness)** depends on 01 plus whichever sketches it plots — it can begin plotting a sketch
  as soon as that sketch merges, but the full deliverable needs all four.
- **07 (JMH)** depends on 01 plus the sketches it benchmarks; independent of 06.

## Total time estimate

~3–4 weeks part-time for specs 01–06 (the shortlist estimate), plus ~3–4 days for spec 07
(optional but high-value). Rough per-phase: 01 ≈ 2–3 days, 02 ≈ 4–5 days, 03 ≈ 2–3 days,
04 ≈ 4–5 days, 05 ≈ 3–4 days, 06 ≈ 4–6 days, 07 ≈ 3–4 days.

## Definition of done

For every sketch there is at least one plot where the **empirical error curve overlays the
theoretical prediction** within the trial-count noise band — matching each prediction to the right
empirical statistic: HLL's 1.04/√m is a *standard error* in the HLL regime (while low-occupancy cells follow linear-counting variance), so it overlays the empirical standard
deviation of relative error (HLL is unbiased; its mean error is ≈0); CMS's ε·N is a one-sided
*worst-case over-count bound*, so the plot verifies per tested key across ≥100 seeded sketches that ≥(1−δ) of trials fall under it; Cuckoo's
load-aware ε(α) ≈ 2bα/2^f (reducing to 2b/2^f at full load) overlays the measured false-positive rate; t-digest has no closed-form scalar bound and
is checked against the exact-quantile tolerance. Each is accompanied by a memory-vs-exact and
throughput-vs-exact table. The overlay of measured on predicted — with an honest variance band,
not a single lucky trial — is the repo's evidence artifact.

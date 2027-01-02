# Web Dashboard & TypeScript Port Plan

## Goal
Port the Java `probabilistic-sketches` library to TypeScript under `web/` with **bit-exact parity** to the Java implementation, build an interactive Next.js dashboard around it, and deploy to GitHub Pages.

## Hard Constraints
- **Bit-exact parity:** Java `long` semantics reproduced with `BigInt` + 64-bit wrapping (`asLong` / `ushr` / `rotl`), verified against Java-generated golden vectors (not just TS determinism).
- **TypeScript target:** `ES2017` — no `BigInt` literals; always use `BigInt(...)` / `BigInt("0x...")`.
- **Hosting:** GitHub Pages project site → `basePath`/`assetPrefix: "/probabilistic-sketches"`; `output: "export"` only when `NODE_ENV === "production"` so `npm run dev` works normally.
- **Dependencies:** `npm install --legacy-peer-deps`.
- **Theme:** Custom `ThemeProvider` (`localStorage` + class on `<html>`); `next-themes` removed due to hydration errors.
- **PR strategy:** One PR per phase on stacked branches; merge all at the end.
- **Deploy:** Only after all phases are complete and after explicit user approval.
- **Import:** Phase 5 — JSON + `PSK1` binary import/export (Java `SketchIO` CLI generates `PSK1` binaries locally).

## Phases
1. **Phase 0 — Scaffold.** Next.js 16 + React 19 + TypeScript + Tailwind 4 + shadcn/ui + Recharts + Vitest/jsdom/Playwright; custom theme provider/toggle; `vitest.config.mts` with `@` alias; conditional static-export config. **Done.**
2. **Phase 1 — Core primitives.** `long-ops`, `long-codec`, Murmur3-128, xxHash64 (incl. `hashLong` and out-param `hash128`), `SplittableRandom`, `UniformStream`, `ZipfianStream`, `SequentialStream`, `Hasher` interface; golden-vector tests. **Done.**
3. **Phase 2 — Count-Min Sketch.** `CmsDimensions` (`w=⌈e/ε⌉`, `d=⌈ln(1/δ)⌉`), `CountMinSketch` (`LONG`/`INT` flat 1D), `HeavyHitters` min-heap; dashboard wired to CMS (stream controls, ε/δ sliders, error-vs-bound chart, internals heatmap, stats cards). **Done.**
4. **Phase 3 — HyperLogLog / HLL++.** `Alpha`, `LinearCounting`, Heule 2013 bias correction (`p=4..18`), `HyperLogLog` (`BYTE`/`PACKED`, merge), `HllPlusPlus` (`BYTE`/`PACKED`/`SPARSE→PACKED`); error-vs-bound plots (`1.04/√m`); Java golden-vector tests. **Next.**
5. **Phase 4 — t-digest.** `MergingDigest`, scale functions `K0`/`K1`/`K2`, quantile/cdf/merge, rank-interval error vs exact `QuantileOracle`; dashboard integration. **Pending.**
6. **Phase 5 — Filters + import/export.** `CuckooFilter` (`FingerprintTable`, deterministic eviction), `BloomFilter`, `CountingBloomFilter`; JSON export/import + `PSK1` binary import/export; all sketch families selectable in dashboard; deploy only after explicit OK. **Pending.**

## Deferred / Open Items
- `CountMinSketch.merge` / `fromCells` / `incrementCell` (needed for `PSK1` import in Phase 5).
- `HasherIdentity.seed` typed as `number` (lossy for seeds > `2^53`; Java uses `long`).
- Update `~/context/repos/probabilistic-sketches/probabilistic-sketches.md` for `web/` once complete.

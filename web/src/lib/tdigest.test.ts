import { describe, it, expect } from "vitest";
import { MergingDigest } from "@/lib/merging-digest";
import { QuantileOracle } from "@/lib/quantile-oracle";
import { ScaleK0, ScaleK1, ScaleK2 } from "@/lib/scale-function";
import { SplittableRandom } from "@/lib/streams";

describe("MergingDigest & ScaleFunction (bit-exact parity with Java)", () => {
  it("matches Java golden vectors for K0, K1, and K2", () => {
    const cases = [
      {
        sf: ScaleK0,
        cc: 59,
        q50: 497.7974293768117,
        q95: 951.9637952946516,
        q99: 989.2744921419514,
        cdf500: 0.5021231176213469,
      },
      {
        sf: ScaleK1,
        cc: 60,
        q50: 496.3576058811303,
        q95: 952.196563064527,
        q99: 990.3987456490693,
        cdf500: 0.503812264917417,
      },
      {
        sf: ScaleK2,
        cc: 56,
        q50: 497.3092022499836,
        q95: 952.1594577781478,
        q99: 990.3363688509521,
        cdf500: 0.5027281714184736,
      },
    ];

    for (const c of cases) {
      const d = new MergingDigest(100.0, c.sf);
      const rng = new SplittableRandom(42);
      for (let i = 0; i < 5000; i++) {
        d.add(rng.nextDouble() * 1000.0);
      }
      expect(d.centroidCount()).toBe(c.cc);
      expect(d.quantile(0.5)).toBe(c.q50);
      expect(d.quantile(0.95)).toBe(c.q95);
      expect(d.quantile(0.99)).toBe(c.q99);
      expect(d.cdf(500.0)).toBe(c.cdf500);
    }
  });

  it("matches Java golden vector for merge", () => {
    const a = new MergingDigest(100.0, ScaleK1);
    const b = new MergingDigest(100.0, ScaleK1);
    const rng = new SplittableRandom(7);
    for (let i = 0; i < 1000; i++) a.add(rng.nextDouble() * 500.0);
    for (let i = 0; i < 1000; i++) b.add(500.0 + rng.nextDouble() * 500.0);
    a.merge(b);
    expect(a.centroidCount()).toBe(78);
    expect(a.quantile(0.5)).toBe(499.3819354408805);
    expect(a.quantile(0.99)).toBe(983.087616925417);
    expect(a.cdf(750.0)).toBe(0.7579107760269652);
  });

  it("achieves tight rank-interval error vs QuantileOracle", () => {
    const d = new MergingDigest(100.0, ScaleK1);
    const oracle = new QuantileOracle();
    const rng = new SplittableRandom(99);
    for (let i = 0; i < 5000; i++) {
      const v = rng.nextDouble() * 100.0;
      d.add(v);
      oracle.add(v);
    }
    for (const q of [0.01, 0.1, 0.5, 0.9, 0.99]) {
      const est = d.quantile(q);
      const lo = oracle.cdfLower(est);
      const hi = oracle.cdf(est);
      const dist = q < lo ? lo - q : q > hi ? q - hi : 0;
      expect(dist).toBeLessThan(0.02);
    }
  });

  it("handles uniform collapse and validates inputs", () => {
    const d = new MergingDigest(50.0, ScaleK1);
    for (let i = 0; i < 200; i++) d.add(42.0);
    expect(d.centroidCount()).toBe(1);
    expect(d.isUniformCollapsed()).toBe(true);
    expect(d.quantile(0.5)).toBe(42.0);
    expect(d.cdf(42.0)).toBe(1.0);
    expect(d.cdf(41.9)).toBe(0.0);

    expect(() => new MergingDigest(0)).toThrow();
    expect(() => d.add(NaN)).toThrow();
    expect(() => d.quantile(1.5)).toThrow();
    expect(() => new MergingDigest(100, ScaleK1).quantile(0.5)).toThrow();
    const otherScale = new MergingDigest(100, ScaleK0);
    otherScale.add(1.0);
    expect(() => d.merge(otherScale)).toThrow();
  });
});

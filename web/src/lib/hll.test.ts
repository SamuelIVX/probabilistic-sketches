import { describe, it, expect } from "vitest";
import { Alpha } from "@/lib/alpha";
import { BiasCorrection } from "@/lib/bias-correction";
import { HllPlusPlus } from "@/lib/hll-plus-plus";
import { HllBackend, HyperLogLog } from "@/lib/hyperloglog";
import { LinearCounting } from "@/lib/linear-counting";
import { LongCodec } from "@/lib/long-codec";
import { Murmur3_128 } from "@/lib/murmur3-128";
import { UniformStream, ZipfianStream } from "@/lib/streams";
import { XxHash64 } from "@/lib/xxhash64";

describe("HyperLogLog & HllPlusPlus (bit-exact parity with Java)", () => {
  it("matches Java Alpha, LinearCounting, and BiasCorrection constants", () => {
    expect(Alpha.forM(16)).toBe(0.673);
    expect(Alpha.forM(32)).toBe(0.697);
    expect(Alpha.forM(64)).toBe(0.709);
    expect(Alpha.forM(1024)).toBe(0.7205407583220416);
    expect(LinearCounting.estimate(1024, 500)).toBe(734.0684361495156);
    expect(BiasCorrection.bias(10, 1500.0)).toBe(262.15970000000004);
    expect(BiasCorrection.threshold(10)).toBe(900);
    expect(BiasCorrection.threshold(14)).toBe(11500);
  });

  it("matches Java golden vector: HyperLogLog BYTE and PACKED p=10", () => {
    const hllB = HyperLogLog.of(10, "BYTE", new Murmur3_128(BigInt(7)));
    const hllP = HyperLogLog.of(10, "PACKED", new Murmur3_128(BigInt(7)));
    for (const key of new UniformStream(11, 50_000).keys(5000)) {
      hllB.add(key);
      hllP.add(key);
    }

    expect(hllB.estimateCardinality()).toBe(4633.916688902771);
    expect(hllP.estimateCardinality()).toBe(4633.916688902771);
    expect(hllB.sizeInBytes()).toBe(BigInt(1024));
    expect(hllP.sizeInBytes()).toBe(BigInt(768));

    let regSum = 0;
    for (let i = 0; i < 1024; i++) {
      expect(hllP.getRegister(i)).toBe(hllB.getRegister(i));
      regSum += hllB.getRegister(i) * (i + 1);
    }
    expect(regSum).toBe(1896592);
  });

  it("matches Java golden vector: HllPlusPlus SPARSE staying sparse", () => {
    const ppS = HllPlusPlus.of(12, "SPARSE", new XxHash64(BigInt(99)));
    for (const key of new UniformStream(5, 10_000).keys(100)) {
      ppS.add(key);
    }
    expect(ppS.isSparse()).toBe(true);
    expect(ppS.sizeInBytes()).toBe(BigInt(1024));
    expect(ppS.estimateCardinality()).toBe(98.16702104586427);
  });

  it("matches Java golden vector: HllPlusPlus SPARSE -> PACKED promotion", () => {
    const ppP = HllPlusPlus.of(10, "SPARSE", new Murmur3_128(BigInt(42)));
    const ppD = HllPlusPlus.of(10, "PACKED", new Murmur3_128(BigInt(42)));
    for (const key of new ZipfianStream(12, 5000, 1.0).keys(4000)) {
      ppP.add(key);
      ppD.add(key);
    }
    expect(ppP.isSparse()).toBe(false);
    expect(ppP.sizeInBytes()).toBe(BigInt(768));
    expect(ppP.estimateCardinality()).toBe(1293.7620934476768);
    expect(ppD.estimateCardinality()).toBe(1293.7620934476768);
  });

  it("matches Java golden vector: cross-backend HyperLogLog merge", () => {
    const m1 = HyperLogLog.of(8, "BYTE", new Murmur3_128(BigInt(3)));
    const m2 = HyperLogLog.of(8, "PACKED", new Murmur3_128(BigInt(3)));
    let idx = 0;
    for (const key of new UniformStream(1, 10_000).keys(1000)) {
      if ((idx++ & 1) === 0) {
        m1.add(key);
      } else {
        m2.add(key);
      }
    }
    m1.merge(m2);
    expect(m1.estimateCardinality()).toBe(865.285471759583);
  });

  it("merges HllPlusPlus sparse into sparse and rejects incompatible merges", () => {
    const a = HllPlusPlus.of(12, "SPARSE", new Murmur3_128(BigInt(5)));
    const b = HllPlusPlus.of(12, "SPARSE", new Murmur3_128(BigInt(5)));
    const both = HllPlusPlus.of(12, "SPARSE", new Murmur3_128(BigInt(5)));
    for (let i = 0; i < 40; i++) {
      const k = LongCodec.toBytes(BigInt(i));
      a.add(k);
      both.add(k);
    }
    for (let i = 30; i < 70; i++) {
      const k = LongCodec.toBytes(BigInt(i));
      b.add(k);
      both.add(k);
    }
    a.merge(b);
    expect(a.isSparse()).toBe(true);
    expect(a.estimateCardinality()).toBe(both.estimateCardinality());

    const diffP = HyperLogLog.of(10, "BYTE", new Murmur3_128(BigInt(5)));
    const diffSeed = HyperLogLog.of(12, "BYTE", new Murmur3_128(BigInt(6)));
    expect(() => a.merge(diffP)).toThrow();
    expect(() => a.merge(diffSeed)).toThrow();
  });

  it("round-trips fromRegisters and validates bounds", () => {
    const h = new Murmur3_128(BigInt(11));
    const orig = HyperLogLog.of(6, "BYTE", h);
    for (let i = 0; i < 200; i++) {
      orig.add(LongCodec.toBytes(BigInt(i)));
    }
    const regs = Array.from({ length: 64 }, (_, i) => orig.getRegister(i));
    const rebuilt = HyperLogLog.fromRegisters(6, HllBackend.PACKED, h, regs);
    expect(rebuilt.estimateCardinality()).toBe(orig.estimateCardinality());

    expect(() => Alpha.forM(12)).toThrow();
    expect(() => LinearCounting.estimate(10, 0)).toThrow();
    expect(() => BiasCorrection.bias(3, 10)).toThrow();
    expect(() => HyperLogLog.of(3, "BYTE", h)).toThrow();
    expect(() => HyperLogLog.of(6, "UNKNOWN", h)).toThrow();
    expect(() => HyperLogLog.fromRegisters(6, HllBackend.BYTE, h, [1, 2, 3])).toThrow();
  });
});

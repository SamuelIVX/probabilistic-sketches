import { describe, it, expect } from "vitest";
import { CmsDimensions } from "@/lib/cms-dimensions";
import { CountMinSketch } from "@/lib/count-min-sketch";
import { Murmur3_128 } from "@/lib/murmur3-128";
import { XxHash64 } from "@/lib/xxhash64";
import { LongCodec } from "@/lib/long-codec";
import { UniformStream, ZipfianStream } from "@/lib/streams";

function bytesToBigInt(bytes: Uint8Array): bigint {
  let v = BigInt(0);
  for (let i = 0; i < bytes.length; i++) {
    v = (v << BigInt(8)) | BigInt(bytes[i]);
  }
  return v;
}

function addAll(cms: CountMinSketch, keys: IterableIterator<Uint8Array>): void {
  for (const key of keys) {
    cms.add(key);
  }
}

describe("CountMinSketch (port of Java CountMinSketchTest)", () => {
  describe("CmsDimensions.of", () => {
    it("derives width=nextPow2(ceil(e/epsilon)) and depth=ceil(-ln(delta))", () => {
      const d1 = CmsDimensions.of(0.01, 0.01);
      expect([d1.width, d1.depth]).toEqual([512, 5]);

      const exactPow2 = CmsDimensions.of(Math.E / 64.0, 0.1);
      expect([exactPow2.width, exactPow2.depth]).toEqual([64, 3]);

      const tinyDelta = CmsDimensions.of(0.1, Number.MIN_VALUE);
      expect(tinyDelta.depth).toBeGreaterThanOrEqual(744);
    });

    it("rejects invalid parameters", () => {
      expect(() => CmsDimensions.of(0.0, 0.1)).toThrow();
      expect(() => CmsDimensions.of(1.0, 0.1)).toThrow();
      expect(() => CmsDimensions.of(1e-12, 0.1)).toThrow();
      expect(() => CmsDimensions.of(0.1, 0.0)).toThrow();
      expect(() => CmsDimensions.of(0.1, 1.0)).toThrow();
      expect(() => CmsDimensions.of(Number.NaN, 0.1)).toThrow();
    });

    it("constructor rejects non-power-of-two width or non-positive depth", () => {
      expect(() => new CmsDimensions(0, 4)).toThrow();
      expect(() => new CmsDimensions(3, 4)).toThrow();
      expect(() => new CmsDimensions(16, 0)).toThrow();
    });
  });

  it("add increments one counter per row via double hashing and uses mask", () => {
    const dim = new CmsDimensions(16, 4);
    const cms = new CountMinSketch(dim, new Murmur3_128(BigInt(1)), 5);
    const key = LongCodec.toBytes(BigInt(42));
    cms.add(key);
    expect(cms.estimateCount(key)).toBe(BigInt(1));

    const hits: Array<[number, number]> = [];
    for (let row = 0; row < 4; row++) {
      let rowSum = BigInt(0);
      for (let col = 0; col < 16; col++) {
        const cell = cms.cellAt(row, col);
        rowSum += cell;
        if (cell !== BigInt(0)) {
          hits.push([row, col]);
        }
      }
      expect(rowSum).toBe(BigInt(1));
    }
    expect(hits).toEqual([
      [0, 14],
      [1, 1],
      [2, 4],
      [3, 7],
    ]);
  });

  it("matches Java golden vector: Zipfian stream + Murmur3_128(7)", () => {
    const dim = CmsDimensions.of(0.05, 0.05);
    expect([dim.width, dim.depth]).toEqual([64, 3]);
    const cms = new CountMinSketch(dim, new Murmur3_128(BigInt(7)), 3);
    expect(cms.sizeInBytes()).toBe(BigInt(1564));

    addAll(cms, new ZipfianStream(12, 500, 1.0).keys(1000));

    expect(cms.sizeInBytes()).toBe(BigInt(1588));
    const estimates = [0, 1, 2, 3, 4].map((i) =>
      cms.estimateCount(LongCodec.toBytes(BigInt(i))).toString(),
    );
    expect(estimates).toEqual(["141", "72", "44", "48", "40"]);

    const top = cms.heavyHitters().map(([key, count]) => [
      bytesToBigInt(key).toString(),
      count.toString(),
    ]);
    expect(top).toEqual([
      ["0", "141"],
      ["1", "72"],
      ["3", "48"],
    ]);

    let checksum = BigInt(0);
    for (let r = 0; r < dim.depth; r++) {
      for (let col = 0; col < dim.width; col++) {
        checksum += cms.cellAt(r, col) * BigInt(r * dim.width + col + 1);
      }
    }
    expect(checksum).toBe(BigInt(287435));
  });

  it("matches Java golden vector: INT backend over UniformStream", () => {
    const cms = CountMinSketch.of(
      new CmsDimensions(16, 4),
      new Murmur3_128(BigInt(9)),
      5,
      "INT",
    );
    addAll(cms, new UniformStream(11, 200).keys(500));

    const estimates = [0, 1, 2, 3, 4].map((i) =>
      cms.estimateCount(LongCodec.toBytes(BigInt(i))).toString(),
    );
    expect(estimates).toEqual(["23", "18", "11", "31", "19"]);
    expect(cms.sizeInBytes()).toBe(BigInt(332));
  });

  it("never under-counts on Zipfian input (estimate >= exact)", () => {
    const cms = new CountMinSketch(
      CmsDimensions.of(0.05, 0.01),
      new Murmur3_128(BigInt(7)),
      10,
    );
    const exact = new Map<string, bigint>();
    for (const key of new ZipfianStream(12, 500, 1.0).keys(10000)) {
      cms.add(key);
      const k = bytesToBigInt(key).toString();
      exact.set(k, (exact.get(k) ?? BigInt(0)) + BigInt(1));
    }
    for (let i = 0; i < 500; i++) {
      const key = LongCodec.toBytes(BigInt(i));
      const truth = exact.get(BigInt(i).toString()) ?? BigInt(0);
      expect(cms.estimateCount(key)).toBeGreaterThanOrEqual(truth);
    }
  });

  it("heavyHitters returns top-k by estimate and memory is independent of distinct keys", () => {
    const dim = CmsDimensions.of(0.01, 0.01);
    const cms = new CountMinSketch(dim, new XxHash64(BigInt(3)), 3);
    const initialBytes =
      BigInt(dim.depth) * BigInt(dim.width) * BigInt(8) +
      BigInt(2 * 8) +
      BigInt(3 * 4);
    expect(cms.sizeInBytes()).toBe(initialBytes);

    for (let i = 0; i < 50; i++) cms.add(LongCodec.toBytes(BigInt(10)));
    for (let i = 0; i < 30; i++) cms.add(LongCodec.toBytes(BigInt(20)));
    for (let i = 0; i < 20; i++) cms.add(LongCodec.toBytes(BigInt(30)));
    for (let i = 0; i < 500; i++) cms.add(LongCodec.toBytes(BigInt(1000 + i)));

    expect(cms.sizeInBytes()).toBe(initialBytes + BigInt(3 * 8));
    const top = cms.heavyHitters();
    expect(top).toHaveLength(3);
    expect(top[0][1]).toBeGreaterThanOrEqual(BigInt(50));
    expect(top[1][1]).toBeGreaterThanOrEqual(BigInt(30));
    expect(top[2][1]).toBeGreaterThanOrEqual(BigInt(20));
  });

  it("INT and LONG backends produce identical estimates", () => {
    const dim = CmsDimensions.of(0.05, 0.05);
    const h = new Murmur3_128(BigInt(9));
    const longCms = CountMinSketch.of(dim, h, 5, "LONG");
    const intCms = CountMinSketch.of(dim, h, 5, "INT");
    const overhead = BigInt(2 * 8 + 5 * 4);
    expect(
      (longCms.sizeInBytes() - overhead) / BigInt(2),
    ).toBe(intCms.sizeInBytes() - overhead);

    const keys = Array.from(new UniformStream(11, 200).keys(5000));
    for (const k of keys) {
      longCms.add(k);
      intCms.add(k);
    }
    for (let i = 0; i < 200; i++) {
      const k = LongCodec.toBytes(BigInt(i));
      expect(intCms.estimateCount(k)).toBe(longCms.estimateCount(k));
    }
  });

  it("validates inputs and backend names fail closed", () => {
    const dim = new CmsDimensions(16, 4);
    const h = new Murmur3_128(BigInt(1));
    expect(() => CountMinSketch.of(dim, h, -1, "INT")).toThrow();
    expect(() => CountMinSketch.of(dim, h, 0, "SHORT")).toThrow();
    const cms = new CountMinSketch(dim, h, 0);
    expect(() => cms.add(null as unknown as Uint8Array)).toThrow();
    expect(() => cms.estimateCount(null as unknown as Uint8Array)).toThrow();
    expect(() => cms.cellAt(-1, 0)).toThrow();
    expect(() => cms.cellAt(0, 16)).toThrow();
  });
});

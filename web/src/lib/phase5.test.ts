import { describe, expect, it } from "vitest";
import { BloomFilter } from "@/lib/bloom-filter";
import { CmsDimensions } from "@/lib/cms-dimensions";
import { CmsBackend, CountMinSketch } from "@/lib/count-min-sketch";
import { CountingBloomFilter } from "@/lib/counting-bloom-filter";
import { CuckooFilter, CuckooParams } from "@/lib/cuckoo-filter";
import { HyperLogLog } from "@/lib/hyperloglog";
import { LongCodec } from "@/lib/long-codec";
import { MergingDigest } from "@/lib/merging-digest";
import { Murmur3_128 } from "@/lib/murmur3-128";
import { SCALE_FUNCTIONS } from "@/lib/scale-function";
import { decodeBase64, detectPsk1Kind, encodeBase64, SketchIO } from "@/lib/sketch-io";

// Java golden vectors produced by Phase5Oracle.java
const PSK1_BLOOM =
  "UFNLMQAAAAEEAQALbXVybXVyM18xMjgAAAABAAAAAAAAAAcAEWxlLWJsb2Nrcy1iZS1sb25nAAAAAAAAA8AAAAAHAAAAD2oEQIQUQCIUCTjBskBIgJDEoFADDNhjKCTYQrABxA3LZzXJAAiWSYoFYheLABMpCBwFJwCrMAMYUIpEIBQkFkrELCCIGiBQACMCAAEhACyBBARADlzCLwNzWSBBBIRgiVRoBxgYsrRACahFsIGAIBJVTPoIrqUyUA==";
const PSK1_HLL =
  "UFNLMQAAAAEBAQALbXVybXVyM18xMjgAAAABAAAAAAAAAAcAEWxlLWJsb2Nrcy1iZS1sb25nAAAABgEBAQgCAgQBAgECAgYABgAEAgEIAwcBAgEABAEDAAECCAIBAAMCAQEBAgIBAgEAAQABAAIDAAEIBQEAAQACAgIF";
const PSK1_CMS =
  "UFNLMQAAAAECAQALbXVybXVyM18xMjgAAAABAAAAAAAAAAcAEWxlLWJsb2Nrcy1iZS1sb25nAAAAEAAAAAQAAAAAAAAAAAUAAAAAAAAABQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFAAAAAAAAAAUAAAAAAAAAAAAAAAAAAAAFAAAAAAAAAAAAAAAAAAAABQAAAAAAAAAAAAAAAAAAAAUAAAAAAAAAAAAAAAAAAAAKAAAAAAAAAAUAAAAAAAAAAAAAAAAAAAAUAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFAAAAAAAAAAAAAAAAAAAABQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFAAAAAAAAAAAAAAAAAAAACgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA8AAAAAAAAABQAAAAAAAAAFAAAAAAAAAAoAAAAAAAAABQAAAAAAAAAAAAAAAAAAAAoAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAUAAAAAAAAABQAAAAAAAAAAAAAAAAAAAAUAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAADwAAAAAAAAAFAAAAAAAAAAUAAAAAAAAABQAAAAAAAAAFAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
const PSK1_TD =
  "UFNLMQAAAAEDAEBJAAAAAAAAAAJLMQAAAAAAAAAAQHKoAAAAAABAaQAAAAAAAAAAAAAbAAAAAAAAAAA/8AAAAAAAAEACAAAAAAAAQAAAAAAAAABAGAAAAAAAAEAIAAAAAAAAQCgAAAAAAABAFAAAAAAAAEA0QAAAAAAAQBgAAAAAAABAPgAAAAAAAEAcAAAAAAAAQESgAAAAAABAIAAAAAAAAEBK////////QCIAAAAAAABAURAAAAAAAEAkAAAAAAAAQFT///////5AJgAAAAAAAEBZIAAAAAAAQCYAAAAAAABAXW///////0AoAAAAAAAAQGD4AAAAAABAKAAAAAAAAEBjOAAAAAAAQCgAAAAAAABAZXgAAAAAAEAoAAAAAAAAQGe4AAAAAABAKAAAAAAAAEBp4AAAAAAAQCYAAAAAAABAa9gAAAAAAEAkAAAAAAAAQG24AAAAAABAJAAAAAAAAEBvf///////QCIAAAAAAABAcIAAAAAAAEAcAAAAAAAAQHEcAAAAAABAGAAAAAAAAEBxoAAAAAAAQBQAAAAAAABAcgwAAAAAAEAQAAAAAAAAQHJgAAAAAABACAAAAAAAAEBykAAAAAAAP/AAAAAAAABAcqgAAAAAAD/wAAAAAAAA";

describe("Phase 5 — Filters & SketchIO PSK1", () => {
  it("matches Java BloomFilter golden vectors and PSK1 bytes byte-for-byte", () => {
    const hasher = new Murmur3_128(BigInt(7));
    const bf = new BloomFilter(100, 0.01, hasher);
    for (let i = 0; i < 50; i++) bf.add(LongCodec.toBytes(BigInt(i)));

    let fp = 0;
    for (let i = 1000; i < 2000; i++) {
      if (bf.mightContain(LongCodec.toBytes(BigInt(i)))) fp++;
    }
    for (let i = 0; i < 50; i++) {
      expect(bf.mightContain(LongCodec.toBytes(BigInt(i)))).toBe(true);
    }

    expect(bf.bitCount()).toBe(BigInt(960));
    expect(bf.hashCount()).toBe(7);
    expect(fp).toBe(0);

    const bytes = SketchIO.writeBloom(bf);
    expect(encodeBase64(bytes)).toBe(PSK1_BLOOM);
    expect(detectPsk1Kind(bytes)).toBe("bloom");

    const decoded = SketchIO.readBloom(decodeBase64(PSK1_BLOOM), hasher);
    expect(decoded.bitCount()).toBe(BigInt(960));
    expect(decoded.hashCount()).toBe(7);
    expect(decoded.mightContain(LongCodec.toBytes(BigInt(12)))).toBe(true);
    expect(decoded.mightContain(LongCodec.toBytes(BigInt(1500)))).toBe(false);
  });

  it("matches Java CountingBloomFilter golden vectors including delete", () => {
    const hasher = new Murmur3_128(BigInt(7));
    const cbf = new CountingBloomFilter(100, 0.01, hasher);
    for (let i = 0; i < 50; i++) cbf.add(LongCodec.toBytes(BigInt(i)));
    for (let i = 0; i < 20; i++) cbf.delete(LongCodec.toBytes(BigInt(i)));

    let fp = 0;
    for (let i = 1000; i < 2000; i++) {
      if (cbf.mightContain(LongCodec.toBytes(BigInt(i)))) fp++;
    }
    for (let i = 20; i < 50; i++) {
      expect(cbf.mightContain(LongCodec.toBytes(BigInt(i)))).toBe(true);
    }
    expect(cbf.slotCount()).toBe(959);
    expect(cbf.hashCount()).toBe(7);
    expect(fp).toBe(0);
  });

  it("matches Java CuckooFilter golden vectors with deterministic eviction seed", () => {
    const cp = CuckooParams.forFalsePositiveRate(0.01, 4);
    const cf = new CuckooFilter(128, cp, new Murmur3_128(BigInt(13)), BigInt(42));
    for (let i = 0; i < 100; i++) cf.add(LongCodec.toBytes(BigInt(i)));

    let fp = 0;
    for (let i = 1000; i < 2000; i++) {
      if (cf.mightContain(LongCodec.toBytes(BigInt(i)))) fp++;
    }
    for (let i = 0; i < 100; i++) {
      expect(cf.mightContain(LongCodec.toBytes(BigInt(i)))).toBe(true);
    }

    expect(cp.fingerprintBits).toBe(10);
    expect(cf.bucketCount()).toBe(32);
    expect(cf.loadFactor()).toBe(0.78125);
    expect(fp).toBe(6);

    expect(cf.delete(LongCodec.toBytes(BigInt(10)))).toBe(true);
    expect(cf.delete(LongCodec.toBytes(BigInt(99999)))).toBe(false);
  });

  it("round-trips Java PSK1 HLL byte-for-byte", () => {
    const hasher = new Murmur3_128(BigInt(7));
    const hll = HyperLogLog.of(6, "PACKED", hasher);
    for (let i = 0; i < 100; i++) hll.add(LongCodec.toBytes(BigInt(i)));

    const bytes = SketchIO.writeHll(hll);
    expect(encodeBase64(bytes)).toBe(PSK1_HLL);
    expect(detectPsk1Kind(bytes)).toBe("hll");

    const decoded = SketchIO.readHll(decodeBase64(PSK1_HLL), hasher);
    expect(decoded.precision()).toBe(6);
    expect(decoded.estimateCardinality()).toBeCloseTo(hll.estimateCardinality(), 12);
  });

  it("round-trips Java PSK1 CMS byte-for-byte and supports merge/fromCells", () => {
    const hasher = new Murmur3_128(BigInt(7));
    const cms = new CountMinSketch(new CmsDimensions(16, 4), hasher, 0, CmsBackend.LONG);
    for (let i = 0; i < 50; i++) cms.add(LongCodec.toBytes(BigInt(i % 10)));

    const bytes = SketchIO.writeCms(cms);
    expect(encodeBase64(bytes)).toBe(PSK1_CMS);
    expect(detectPsk1Kind(bytes)).toBe("cms");

    const decoded = SketchIO.readCms(decodeBase64(PSK1_CMS), hasher);
    expect(decoded.width()).toBe(16);
    expect(decoded.depth()).toBe(4);
    expect(decoded.estimateCount(LongCodec.toBytes(BigInt(3)))).toBe(
      cms.estimateCount(LongCodec.toBytes(BigInt(3))),
    );

    const merged = new CountMinSketch(new CmsDimensions(16, 4), hasher, 0, CmsBackend.LONG);
    merged.merge(decoded);
    merged.merge(cms);
    expect(merged.estimateCount(LongCodec.toBytes(BigInt(3)))).toBe(
      cms.estimateCount(LongCodec.toBytes(BigInt(3))) * BigInt(2),
    );
  });

  it("round-trips Java PSK1 TDigest byte-for-byte", () => {
    const td = new MergingDigest(50.0, SCALE_FUNCTIONS.K1);
    for (let i = 0; i < 200; i++) td.add(i * 1.5);

    const bytes = SketchIO.writeTDigest(td);
    expect(encodeBase64(bytes)).toBe(PSK1_TD);
    expect(detectPsk1Kind(bytes)).toBe("tdigest");

    const decoded = SketchIO.readTDigest(decodeBase64(PSK1_TD));
    expect(decoded.compression()).toBe(50.0);
    expect(decoded.centroidCount()).toBe(td.centroidCount());
    expect(decoded.quantile(0.5)).toBeCloseTo(td.quantile(0.5), 12);
    expect(decoded.quantile(0.99)).toBeCloseTo(td.quantile(0.99), 12);
  });

  it("fails closed on bad magic, wrong tag, wrong seed, and truncated PSK1", () => {
    const h7 = new Murmur3_128(BigInt(7));
    const h8 = new Murmur3_128(BigInt(8));
    const bloomBytes = decodeBase64(PSK1_BLOOM);

    const badMagic = bloomBytes.slice();
    badMagic[0] = 0x00;
    expect(() => detectPsk1Kind(badMagic)).toThrow(/magic/i);
    expect(() => SketchIO.readBloom(badMagic, h7)).toThrow(/magic/i);

    // Wrong tag: reading bloom bytes as HLL
    expect(() => SketchIO.readHll(bloomBytes, h7)).toThrow(/tag mismatch/i);

    // Wrong hasher seed
    expect(() => SketchIO.readBloom(bloomBytes, h8)).toThrow(/identity mismatch/i);

    // Truncated stream
    expect(() => SketchIO.readBloom(bloomBytes.slice(0, 20), h7)).toThrow(/truncated/i);
  });
});

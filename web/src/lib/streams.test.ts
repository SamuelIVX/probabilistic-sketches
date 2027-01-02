import { describe, it, expect } from "vitest";
import { Murmur3_128 } from "@/lib/murmur3-128";
import { SequentialStream, UniformStream, ZipfianStream } from "@/lib/streams";
import { XxHash64 } from "@/lib/xxhash64";

function toBigInt(bytes: Uint8Array): bigint {
  let v = BigInt(0);
  for (let i = 0; i < bytes.length; i++) {
    v = (v << BigInt(8)) | BigInt(bytes[i]);
  }
  return v;
}

function firstKeys(stream: { keys(n: number): IterableIterator<Uint8Array> }, n: number): bigint[] {
  const out: bigint[] = [];
  for (const key of stream.keys(n)) {
    out.push(toBigInt(key));
  }
  return out;
}

describe("Streams bit-exactness (Java golden vectors)", () => {
  it("UniformStream(seed=42, universe=1000) first 5 keys", () => {
    expect(firstKeys(new UniformStream(42, 1000), 5)).toEqual([
      BigInt("0x2c2"),
      BigInt("0x91"),
      BigInt("0x3a1"),
      BigInt("0x372"),
      BigInt("0x271"),
    ]);
  });

  it("ZipfianStream(seed=42, universe=1000, theta=1.2) first 5 keys", () => {
    expect(firstKeys(new ZipfianStream(42, 1000, 1.2), 5)).toEqual([
      BigInt("0x1"),
      BigInt("0x6d"),
      BigInt("0x21"),
      BigInt("0x13"),
      BigInt("0x21a"),
    ]);
  });

  it("SequentialStream(start=10) first 3 keys", () => {
    expect(firstKeys(new SequentialStream(10), 3)).toEqual([
      BigInt(10),
      BigInt(11),
      BigInt(12),
    ]);
  });

  it("UniformStream(seed=42, universe=8) power-of-two bound matches Java", () => {
    expect(firstKeys(new UniformStream(42, 8), 5)).toEqual([
      BigInt(5),
      BigInt(3),
      BigInt(2),
      BigInt(4),
      BigInt(2),
    ]);
  });

  it("SequentialStream increments beyond MAX_SAFE_INTEGER as bigint", () => {
    expect(firstKeys(new SequentialStream(9007199254740991), 4)).toEqual([
      BigInt("9007199254740991"),
      BigInt("9007199254740992"),
      BigInt("9007199254740993"),
      BigInt("9007199254740994"),
    ]);
  });

  it("HasherIdentity preserves full 64-bit bigint seed", () => {
    const s1 = BigInt("9007199254740992");
    const s2 = BigInt("9007199254740993");
    const m1 = new Murmur3_128(s1);
    const m2 = new Murmur3_128(s2);
    expect(m1.identity().seed).toBe(s1);
    expect(m2.identity().seed).toBe(s2);
    expect(m1.isCompatibleWith(m2)).toBe(false);

    const x1 = new XxHash64(s1);
    const x2 = new XxHash64(s2);
    expect(x1.identity().seed).toBe(s1);
    expect(x2.identity().seed).toBe(s2);
    expect(x1.isCompatibleWith(x2)).toBe(false);
  });
});

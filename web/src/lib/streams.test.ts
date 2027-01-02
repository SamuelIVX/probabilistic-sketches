import { describe, it, expect } from "vitest";
import { SequentialStream, UniformStream, ZipfianStream } from "@/lib/streams";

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
});

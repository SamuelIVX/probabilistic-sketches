import { describe, it, expect } from "vitest";
import { Murmur3_128 } from "@/lib/murmur3-128";
import { XxHash64 } from "@/lib/xxhash64";
import { LongCodec } from "@/lib/long-codec";

const utf8 = (s: string): Uint8Array => new TextEncoder().encode(s);

describe("Hasher bit-exactness (port of Java HasherTest)", () => {
  describe("Java golden vectors (seed=42, msg=\"probabilistic-sketches\")", () => {
    const msg = utf8("probabilistic-sketches");
    const seed = BigInt(42);
    const hex = (v: bigint): string =>
      BigInt.asUintN(64, v).toString(16).padStart(16, "0");

    it("Murmur3_128 hash64 / hash128", () => {
      const h = new Murmur3_128(seed);
      expect(hex(h.hash64(msg, 0, msg.length))).toBe("6eb20def0d4e2884");
      const [lo, hi] = h.hash128(msg, 0, msg.length);
      expect(hex(lo)).toBe("6eb20def0d4e2884");
      expect(hex(hi)).toBe("2f67ff9254d51b62");
    });

    it("XxHash64 hash64 / hash128", () => {
      const h = new XxHash64(seed);
      expect(hex(h.hash64(msg, 0, msg.length))).toBe("8dba265035690ae2");
      const [lo, hi] = h.hash128(msg, 0, msg.length);
      expect(hex(lo)).toBe("8dba265035690ae2");
      expect(hex(hi)).toBe("6b07a81212a73d09");
    });

    it("hashLong matches Java (key=123456789)", () => {
      expect(hex(new Murmur3_128(seed).hashLong(BigInt(123456789)))).toBe(
        "646a88e29e7a0c21",
      );
      expect(hex(new XxHash64(seed).hashLong(BigInt(123456789)))).toBe(
        "b5f6a154b9f89dbc",
      );
    });

    it("hash128 out-parameter overload fills the same lanes", () => {
      const out: [bigint, bigint] = [BigInt(0), BigInt(0)];
      new Murmur3_128(seed).hash128(msg, 0, msg.length, out);
      expect(hex(out[0])).toBe("6eb20def0d4e2884");
      expect(hex(out[1])).toBe("2f67ff9254d51b62");
      new XxHash64(seed).hash128(msg, 0, msg.length, out);
      expect(hex(out[0])).toBe("8dba265035690ae2");
      expect(hex(out[1])).toBe("6b07a81212a73d09");
    });
  });

  describe("determinism", () => {
    it("Murmur3: same seed + same input => same hash64", () => {
      const msg = utf8("probabilistic-sketches");
      expect(new Murmur3_128(BigInt(42)).hash64(msg, 0, msg.length)).toBe(
        new Murmur3_128(BigInt(42)).hash64(msg, 0, msg.length),
      );
    });

    it("XxHash64: same seed + same input => same hash64", () => {
      const msg = utf8("probabilistic-sketches");
      expect(new XxHash64(BigInt(42)).hash64(msg, 0, msg.length)).toBe(
        new XxHash64(BigInt(42)).hash64(msg, 0, msg.length),
      );
    });

    it("reseeding changes output", () => {
      const messages = [
        utf8("probabilistic-sketches"),
        utf8("a"),
        utf8("abcdefgh"),
        utf8("deterministic-128-bit-lanes"),
      ];
      const mm42 = messages.map((m) => new Murmur3_128(BigInt(42)).hash64(m, 0, m.length));
      const mm43 = messages.map((m) => new Murmur3_128(BigInt(42)).reseed(BigInt(43)).hash64(m, 0, m.length));
      expect(mm42.some((v, i) => v !== mm43[i])).toBe(true);

      const xx42 = messages.map((m) => new XxHash64(BigInt(42)).hash64(m, 0, m.length));
      const xx43 = messages.map((m) => new XxHash64(BigInt(42)).reseed(BigInt(43)).hash64(m, 0, m.length));
      expect(xx42.some((v, i) => v !== xx43[i])).toBe(true);
    });
  });

  describe("hash128 lanes", () => {
    it("Murmur3: hash128 returns [low, high], low == hash64", () => {
      const msg = utf8("deterministic-128-bit-lanes");
      const h = new Murmur3_128(BigInt(99));
      const [low, high] = h.hash128(msg, 0, msg.length);
      expect(low).toBe(h.hash64(msg, 0, msg.length));
      const [low2, high2] = h.hash128(msg, 0, msg.length);
      expect(low).toBe(low2);
      expect(high).toBe(high2);
    });

    it("XxHash64: hash128 low == hash64(seed), high == hash64(seed ^ PRIME64_1)", () => {
      const msg = utf8("deterministic-128-bit-lanes");
      const h = new XxHash64(BigInt(99));
      const [low, high] = h.hash128(msg, 0, msg.length);
      expect(low).toBe(h.hash64(msg, 0, msg.length));
      const h2 = new XxHash64(BigInt("0x9e3779b185ebca87") ^ BigInt(99));
      expect(high).toBe(h2.hash64(msg, 0, msg.length));
    });
  });

  describe("slice consistency (unaligned tails + multi-block)", () => {
    it("Murmur3: slice offset matches subarray", () => {
      const m = new Murmur3_128(BigInt(12345));
      for (let len = 0; len <= 72; len++) {
        const buf = new Uint8Array(len + 4);
        for (let i = 0; i < buf.length; i++) {
          buf[i] = (i * 31 + 7) & 0xff;
        }
        expect(m.hash64(buf, 2, len)).toBe(
          m.hash64(buf.slice(2, 2 + len), 0, len),
        );
      }
    });

    it("XxHash64: slice offset matches subarray", () => {
      const x = new XxHash64(BigInt(12345));
      for (let len = 0; len <= 72; len++) {
        const buf = new Uint8Array(len + 4);
        for (let i = 0; i < buf.length; i++) {
          buf[i] = (i * 31 + 7) & 0xff;
        }
        expect(x.hash64(buf, 2, len)).toBe(
          x.hash64(buf.slice(2, 2 + len), 0, len),
        );
      }
    });
  });

  describe("LongCodec", () => {
    it("produces big-endian bytes and handles sign bit", () => {
      expect(Array.from(LongCodec.toBytes(BigInt("0x0102030405060708")))).toEqual([
        1, 2, 3, 4, 5, 6, 7, 8,
      ]);
      expect(Array.from(LongCodec.toBytes(BigInt(-1)))).toEqual([
        0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
      ]);
      expect(Array.from(LongCodec.toBytes(BigInt(0)))).toEqual([
        0, 0, 0, 0, 0, 0, 0, 0,
      ]);
    });

    it("writeBytes matches toBytes for edge values", () => {
      const buf = new Uint8Array(8);
      const vals = [BigInt(0), BigInt(1), BigInt(-1), BigInt("-9223372036854775808"), BigInt("9223372036854775807"), BigInt("0x0102030405060708")];
      for (const v of vals) {
        LongCodec.writeBytes(v, buf);
        expect(Array.from(LongCodec.toBytes(v))).toEqual(Array.from(buf));
      }
    });
  });

  describe("hashLong == hash64(LongCodec.toBytes(key))", () => {
    const keys: bigint[] = [
      BigInt(0),
      BigInt(1),
      BigInt(-1),
      BigInt("-9223372036854775808"), // Long.MIN_VALUE
      BigInt("9223372036854775807"), // Long.MAX_VALUE
      BigInt("0x0102030405060708"),
    ];
    for (const H of [new Murmur3_128(BigInt(42)), new XxHash64(BigInt(42))]) {
      it(`${H.constructor.name}: hashLong matches hash64 of encoded key`, () => {
        for (const k of keys) {
          expect(H.hash64(LongCodec.toBytes(k), 0, 8)).toBe(H.hashLong(k));
        }
      });
    }
  });

  describe("fail-closed inputs", () => {
    it("empty slices are deterministic", () => {
      const m = new Murmur3_128(BigInt(5));
      const x = new XxHash64(BigInt(5));
      const empty = new Uint8Array(0);
      expect(m.hash64(empty, 0, 0)).toBe(m.hash64(new Uint8Array(4).slice(2, 2), 0, 0));
      expect(x.hash64(empty, 0, 0)).toBe(x.hash64(new Uint8Array(4).slice(2, 2), 0, 0));
    });

    it("null data throws", () => {
      const m = new Murmur3_128(BigInt(5));
      const x = new XxHash64(BigInt(5));
      expect(() => m.hash64(null as unknown as Uint8Array, 0, 0)).toThrow();
      expect(() => x.hash64(null as unknown as Uint8Array, 0, 0)).toThrow();
    });

    it("out-of-bounds throws", () => {
      const m = new Murmur3_128(BigInt(5));
      const buf = new Uint8Array(4);
      expect(() => m.hash64(buf, -1, 1)).toThrow(RangeError);
      expect(() => m.hash64(buf, 2, 3)).toThrow(RangeError);
      expect(() => m.hash64(buf, 0, -1)).toThrow(RangeError);
    });

    it("LongCodec writeBytes validates buffer", () => {
      expect(() => LongCodec.writeBytes(BigInt(1), null as unknown as Uint8Array)).toThrow();
      expect(() => LongCodec.writeBytes(BigInt(1), new Uint8Array(7))).toThrow();
    });
  });
});

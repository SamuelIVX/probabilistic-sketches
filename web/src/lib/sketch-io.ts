import { BloomFilter } from "@/lib/bloom-filter";
import { CmsDimensions } from "@/lib/cms-dimensions";
import { CmsBackend, CountMinSketch } from "@/lib/count-min-sketch";
import { Hasher, HasherIdentity } from "@/lib/hasher";
import { HllBackend, HyperLogLog } from "@/lib/hyperloglog";
import { MergingDigest } from "@/lib/merging-digest";
import { SCALE_FUNCTIONS, ScaleFunction } from "@/lib/scale-function";

const MAGIC = [0x50, 0x53, 0x4b, 0x31]; // "PSK1"
const FORMAT_VERSION = 1;
const TAG_HLL = 1;
const TAG_CMS = 2;
const TAG_TDIGEST = 3;
const TAG_BLOOM = 4;
const MAX_CENTROIDS = 1_000_000;
export const MAX_SNAPSHOT_BYTES = 64 * 1024 * 1024;

const utf8Enc = new TextEncoder();
const utf8Dec = new TextDecoder("utf-8", { fatal: true });

class ByteWriter {
  private buf = new Uint8Array(256);
  private view = new DataView(this.buf.buffer);
  private pos = 0;

  private ensure(extra: number): void {
    if (this.pos + extra <= this.buf.length) return;
    let cap = this.buf.length;
    while (cap < this.pos + extra) cap <<= 1;
    const next = new Uint8Array(cap);
    next.set(this.buf);
    this.buf = next;
    this.view = new DataView(this.buf.buffer);
  }

  writeBytes(bytes: readonly number[]): void {
    this.ensure(bytes.length);
    for (let i = 0; i < bytes.length; i++) this.buf[this.pos++] = bytes[i];
  }

  writeByte(v: number): void {
    this.ensure(1);
    this.view.setUint8(this.pos++, v & 0xff);
  }

  writeBoolean(v: boolean): void {
    this.writeByte(v ? 1 : 0);
  }

  writeInt(v: number): void {
    this.ensure(4);
    this.view.setInt32(this.pos, v, false);
    this.pos += 4;
  }

  writeLong(v: bigint): void {
    this.ensure(8);
    this.view.setBigInt64(this.pos, BigInt.asIntN(64, v), false);
    this.pos += 8;
  }

  writeDouble(v: number): void {
    this.ensure(8);
    this.view.setFloat64(this.pos, v, false);
    this.pos += 8;
  }

  writeUTF(s: string): void {
    const bytes = utf8Enc.encode(s);
    if (bytes.length > 65535) throw new Error(`UTF string too long: ${bytes.length}`);
    this.ensure(2 + bytes.length);
    this.view.setUint16(this.pos, bytes.length, false);
    this.pos += 2;
    this.buf.set(bytes, this.pos);
    this.pos += bytes.length;
  }

  toUint8Array(): Uint8Array {
    return this.buf.slice(0, this.pos);
  }
}

class ByteReader {
  private readonly view: DataView;
  private pos = 0;

  constructor(private readonly buf: Uint8Array) {
    this.view = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  }

  private need(n: number): void {
    if (this.pos + n > this.buf.byteLength) {
      throw new Error("truncated PSK1 stream");
    }
  }

  readByte(): number {
    this.need(1);
    return this.view.getUint8(this.pos++);
  }

  readBoolean(): boolean {
    const b = this.readByte();
    if (b !== 0 && b !== 1) throw new Error(`invalid boolean byte: ${b}`);
    return b === 1;
  }

  readInt(): number {
    this.need(4);
    const v = this.view.getInt32(this.pos, false);
    this.pos += 4;
    return v;
  }

  readLong(): bigint {
    this.need(8);
    const v = this.view.getBigInt64(this.pos, false);
    this.pos += 8;
    return v;
  }

  readDouble(): number {
    this.need(8);
    const v = this.view.getFloat64(this.pos, false);
    this.pos += 8;
    return v;
  }

  readUTF(): string {
    this.need(2);
    const len = this.view.getUint16(this.pos, false);
    this.pos += 2;
    this.need(len);
    const str = utf8Dec.decode(this.buf.subarray(this.pos, this.pos + len));
    this.pos += len;
    return str;
  }

  readMagic(): void {
    this.need(4);
    for (let i = 0; i < 4; i++) {
      if (this.buf[this.pos + i] !== MAGIC[i]) {
        throw new Error("invalid SketchIO magic bytes");
      }
    }
    this.pos += 4;
  }
}

function writeHeader(w: ByteWriter, tag: number, id: HasherIdentity | null): void {
  w.writeBytes(MAGIC);
  w.writeInt(FORMAT_VERSION);
  w.writeByte(tag);
  if (tag !== TAG_TDIGEST && !id) {
    throw new Error("hasher must declare a non-null HashIdentity for SketchIO");
  }
  w.writeBoolean(id !== null);
  if (id !== null) {
    w.writeUTF(id.algorithm);
    w.writeInt(id.version);
    w.writeLong(BigInt(id.seed));
    w.writeUTF(id.keyEncoding);
  }
}

function readAndValidateHeader(r: ByteReader, expectedTag: number, expectedHasher: Hasher | null): void {
  r.readMagic();
  const version = r.readInt();
  if (version !== FORMAT_VERSION) {
    throw new Error(`unsupported SketchIO format version: ${version}`);
  }
  const tag = r.readByte();
  if (tag !== expectedTag) {
    throw new Error(`sketch type tag mismatch: expected ${expectedTag}, got ${tag}`);
  }
  const hasIdentity = r.readBoolean();
  if (expectedHasher === null) {
    if (hasIdentity) throw new Error("unexpected hash identity in header");
    return;
  }
  if (!hasIdentity) throw new Error("missing hash identity in header");
  const algorithm = r.readUTF();
  const hashVersion = r.readInt();
  const seed = r.readLong();
  const keyEncoding = r.readUTF();
  const exp = expectedHasher.identity();
  if (!exp) throw new Error("expected hasher must declare a non-null HashIdentity");
  if (
    exp.algorithm !== algorithm ||
    exp.version !== hashVersion ||
    BigInt(exp.seed) !== seed ||
    exp.keyEncoding !== keyEncoding
  ) {
    throw new Error(
      `hash identity mismatch: expected (${exp.algorithm}, v${exp.version}, seed=${exp.seed}, ${exp.keyEncoding}), got (${algorithm}, v${hashVersion}, seed=${seed}, ${keyEncoding})`,
    );
  }
}

export type SketchKind = "hll" | "cms" | "tdigest" | "bloom";

export function detectPsk1Kind(bytes: Uint8Array): SketchKind {
  if (bytes.byteLength < 9) throw new Error("PSK1 payload too short");
  const r = new ByteReader(bytes);
  r.readMagic();
  const version = r.readInt();
  if (version !== FORMAT_VERSION) {
    throw new Error(`unsupported SketchIO format version: ${version}`);
  }
  const tag = r.readByte();
  switch (tag) {
    case TAG_HLL:
      return "hll";
    case TAG_CMS:
      return "cms";
    case TAG_TDIGEST:
      return "tdigest";
    case TAG_BLOOM:
      return "bloom";
    default:
      throw new Error(`unknown PSK1 sketch tag: ${tag}`);
  }
}

function parseScale(name: string): ScaleFunction {
  if (name === "K0" || name === "K1" || name === "K2") {
    return SCALE_FUNCTIONS[name];
  }
  throw new Error(`unknown ScaleFunction: ${name}`);
}

export const SketchIO = {
  writeHll(hll: HyperLogLog): Uint8Array {
    const w = new ByteWriter();
    writeHeader(w, TAG_HLL, hll.hasher().identity());
    w.writeInt(hll.precision());
    w.writeByte(hll.backend() === HllBackend.BYTE ? 0 : 1);
    const m = 1 << hll.precision();
    for (let j = 0; j < m; j++) w.writeByte(hll.getRegister(j));
    return w.toUint8Array();
  },

  readHll(bytes: Uint8Array, hasher: Hasher): HyperLogLog {
    const r = new ByteReader(bytes);
    readAndValidateHeader(r, TAG_HLL, hasher);
    const p = r.readInt();
    if (p < HyperLogLog.MIN_P || p > HyperLogLog.MAX_P) {
      throw new Error(`invalid HLL precision: ${p}`);
    }
    const ord = r.readByte();
    if (ord !== 0 && ord !== 1) throw new Error(`invalid HLL backend ordinal: ${ord}`);
    const backend = ord === 0 ? HllBackend.BYTE : HllBackend.PACKED;
    const m = 1 << p;
    const maxRank = 65 - p;
    const regs = new Array<number>(m);
    for (let j = 0; j < m; j++) {
      const reg = r.readByte();
      if (reg > maxRank) throw new Error(`HLL register rank out of [0, ${maxRank}] at ${j}: ${reg}`);
      regs[j] = reg;
    }
    return HyperLogLog.fromRegisters(p, backend, hasher, regs);
  },

  writeCms(cms: CountMinSketch): Uint8Array {
    const w = new ByteWriter();
    writeHeader(w, TAG_CMS, cms.hasher.identity());
    w.writeInt(cms.width());
    w.writeInt(cms.depth());
    w.writeByte(cms.backendName() === CmsBackend.LONG ? 0 : 1);
    for (let row = 0; row < cms.depth(); row++) {
      for (let col = 0; col < cms.width(); col++) {
        if (cms.backendName() === CmsBackend.INT) {
          w.writeInt(Number(cms.cellAt(row, col)));
        } else {
          w.writeLong(cms.cellAt(row, col));
        }
      }
    }
    return w.toUint8Array();
  },

  readCms(bytes: Uint8Array, hasher: Hasher): CountMinSketch {
    const r = new ByteReader(bytes);
    readAndValidateHeader(r, TAG_CMS, hasher);
    const width = r.readInt();
    const depth = r.readInt();
    const dim = new CmsDimensions(width, depth);
    const ord = r.readByte();
    if (ord !== 0 && ord !== 1) throw new Error(`invalid CMS backend ordinal: ${ord}`);
    const backend = ord === 0 ? CmsBackend.LONG : CmsBackend.INT;
    const total = width * depth;
    const payloadBytes = total * (backend === CmsBackend.INT ? 4 : 8);
    if (payloadBytes > MAX_SNAPSHOT_BYTES) {
      throw new Error(`CMS snapshot exceeds MAX_SNAPSHOT_BYTES: ${payloadBytes}`);
    }
    const cells = new Array<bigint>(total);
    for (let i = 0; i < total; i++) {
      cells[i] = backend === CmsBackend.INT ? BigInt(r.readInt()) : r.readLong();
    }
    return CountMinSketch.fromCells(dim, backend, hasher, 0, cells);
  },

  writeTDigest(digest: MergingDigest): Uint8Array {
    const cents = digest.centroids();
    const w = new ByteWriter();
    writeHeader(w, TAG_TDIGEST, null);
    w.writeDouble(digest.compression());
    w.writeUTF(digest.scale().name);
    w.writeDouble(digest.min());
    w.writeDouble(digest.max());
    w.writeDouble(digest.totalWeight());
    w.writeBoolean(digest.isUniformCollapsed());
    w.writeInt(cents.length);
    for (const c of cents) {
      w.writeDouble(c.mean);
      w.writeDouble(c.weight);
    }
    return w.toUint8Array();
  },

  readTDigest(bytes: Uint8Array): MergingDigest {
    const r = new ByteReader(bytes);
    readAndValidateHeader(r, TAG_TDIGEST, null);
    const compression = r.readDouble();
    const scale = parseScale(r.readUTF());
    const min = r.readDouble();
    const max = r.readDouble();
    const totalWeight = r.readDouble();
    const uniformCollapsed = r.readBoolean();
    const count = r.readInt();
    if (count < 0 || count > MAX_CENTROIDS) {
      throw new Error(`invalid centroid count: ${count}`);
    }
    const means = new Array<number>(count);
    const weights = new Array<number>(count);
    for (let i = 0; i < count; i++) {
      means[i] = r.readDouble();
      weights[i] = r.readDouble();
      if (!Number.isFinite(means[i]) || !Number.isFinite(weights[i]) || weights[i] < 0.0) {
        throw new Error(`invalid centroid at index ${i}`);
      }
    }
    return MergingDigest.fromCentroids(
      compression,
      scale,
      min,
      max,
      totalWeight,
      uniformCollapsed,
      means,
      weights,
    );
  },

  writeBloom(bloom: BloomFilter): Uint8Array {
    const words = bloom.copyWords();
    const w = new ByteWriter();
    writeHeader(w, TAG_BLOOM, bloom.hasher().identity());
    w.writeLong(bloom.bitCount());
    w.writeInt(bloom.hashCount());
    w.writeInt(words.length);
    for (let i = 0; i < words.length; i++) w.writeLong(words[i]);
    return w.toUint8Array();
  },

  readBloom(bytes: Uint8Array, hasher: Hasher): BloomFilter {
    const r = new ByteReader(bytes);
    readAndValidateHeader(r, TAG_BLOOM, hasher);
    const bitCount = r.readLong();
    const hashCount = r.readInt();
    const numWords = r.readInt();
    if (numWords <= 0 || numWords * 8 > MAX_SNAPSHOT_BYTES) {
      throw new Error(`invalid Bloom word count: ${numWords}`);
    }
    if (bitCount !== BigInt(numWords) * BigInt(64)) {
      throw new Error("Bloom bitCount mismatch");
    }
    const words = new BigInt64Array(numWords);
    for (let i = 0; i < numWords; i++) words[i] = r.readLong();
    return BloomFilter.fromWords(bitCount, hashCount, hasher, words);
  },
};

export interface JsonSketchExport {
  format: "probabilistic-sketches-json";
  version: 1;
  type: SketchKind;
  summary: Record<string, string | number | boolean>;
  psk1Base64: string;
}

export function encodeBase64(bytes: Uint8Array): string {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin);
}

export function decodeBase64(b64: string): Uint8Array {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

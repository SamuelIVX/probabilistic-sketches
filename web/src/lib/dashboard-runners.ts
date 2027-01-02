import { BloomFilter } from "@/lib/bloom-filter";
import { CmsDimensions } from "@/lib/cms-dimensions";
import { CmsBackend, CountMinSketch } from "@/lib/count-min-sketch";
import { CountingBloomFilter } from "@/lib/counting-bloom-filter";
import { CuckooFilter, CuckooParams } from "@/lib/cuckoo-filter";
import { HllPlusPlus } from "@/lib/hll-plus-plus";
import { HyperLogLog } from "@/lib/hyperloglog";
import { MergingDigest } from "@/lib/merging-digest";
import { Murmur3_128 } from "@/lib/murmur3-128";
import { QuantileOracle } from "@/lib/quantile-oracle";
import { SCALE_FUNCTIONS } from "@/lib/scale-function";
import {
  SequentialStream,
  SplittableRandom,
  UniformStream,
  ZipfianStream,
} from "@/lib/streams";

export const sketches = [
  { value: "cms", label: "Count-Min Sketch", family: "Frequency" },
  { value: "hll", label: "HyperLogLog", family: "Cardinality" },
  { value: "hllpp", label: "HyperLogLog++", family: "Cardinality" },
  { value: "tdigest", label: "t-digest", family: "Quantiles" },
  { value: "bloom", label: "Bloom Filter", family: "Membership" },
  { value: "cbf", label: "Counting Bloom Filter", family: "Membership" },
  { value: "cuckoo", label: "Cuckoo Filter", family: "Membership" },
] as const;

export type SketchValue = (typeof sketches)[number]["value"];
export type HllBackendChoice = "BYTE" | "PACKED" | "SPARSE";
export type ScaleChoice = "K0" | "K1" | "K2";
export type BucketChoice = "2" | "4" | "8";
export type StreamSourceType = "uniform" | "zipfian" | "sequential";

export const MAX_ITEMS = 1_000_000;

export interface FilterSpecItem {
  label: string;
  value: string;
  note: string;
}

export interface FilterChartDatum {
  label: string;
  count: number;
  note: string;
  highlight?: boolean;
}

export interface FilterChartState {
  title: string;
  subtitle: string;
  data: FilterChartDatum[];
}

export interface HeavyHitterRow {
  rank: number;
  keyHex: string;
  estimate: string;
}

export interface RunMeta {
  streamType: StreamSourceType;
  streamSeed: number;
  hllM: number;
  fpRate: number;
  tdScale: ScaleChoice;
  tdCompression: number;
  topK: number;
}

export function bytesToHex(bytes: Uint8Array): string {
  let hex = "";
  for (let i = 0; i < bytes.length; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return hex;
}

export function hexToBytes(hex: string): Uint8Array {
  const bytes = new Uint8Array(hex.length / 2);
  for (let i = 0; i < hex.length; i += 2) {
    bytes[i / 2] = parseInt(hex.slice(i, i + 2), 16);
  }
  return bytes;
}

export function formatBytes(bytes: bigint | number): string {
  const n = typeof bytes === "bigint" ? Number(bytes) : bytes;
  if (n < 1024) return `${n.toLocaleString()} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(2)} MB`;
}

export function formatSpaceRatio(ratio: number): string {
  if (ratio >= 1) return `${ratio.toFixed(1)}× smaller`;
  return `${(1 / ratio).toFixed(1)}× larger`;
}

export function formatBound(value: number): string {
  return value.toLocaleString(undefined, { maximumFractionDigits: 3 });
}

export function formatKeyShort(hex: string): string {
  if (hex.length <= 16) return `0x${hex}`;
  return `0x${hex.slice(0, 6)}…${hex.slice(-6)}`;
}

export function countSetBits64(v: bigint): number {
  let x = v & BigInt("0xffffffffffffffff");
  let count = 0;
  while (x !== BigInt(0)) {
    x &= x - BigInt(1);
    count++;
  }
  return count;
}

export function buildBloomDensity(
  bf: BloomFilter,
  totalBits: number,
  subtitle: string,
): { setBits: number; unsetBits: number; fillPct: number; chart: FilterChartState } {
  const words = bf.copyWords();
  let setBits = 0;
  for (let i = 0; i < words.length; i++) setBits += countSetBits64(words[i]);
  const unsetBits = Math.max(0, totalBits - setBits);
  const fillPct = totalBits > 0 ? (setBits / totalBits) * 100 : 0;
  return {
    setBits,
    unsetBits,
    fillPct,
    chart: {
      title: "Bit-array density (1s vs 0s)",
      subtitle,
      data: [
        { label: "Set (1)", count: setBits, note: `${fillPct.toFixed(1)}% of bit array`, highlight: true },
        { label: "Unset (0)", count: unsetBits, note: `${(100 - fillPct).toFixed(1)}% remaining` },
      ],
    },
  };
}

export function runFilterSketch(opts: {
  sketchType: "bloom" | "cbf" | "cuckoo";
  inserted: number;
  fpRate: number;
  cuckooBucketSize: BucketChoice;
  streamSeed: number;
  hasher: Murmur3_128;
}) {
  const { sketchType, inserted, fpRate, cuckooBucketSize, streamSeed, hasher } = opts;
  const probeCount = 2000;
  const encoder = new TextEncoder();

  if (sketchType === "bloom") {
    const bf = new BloomFilter(inserted, fpRate, hasher);
    for (let i = 0; i < inserted; i++) {
      bf.add(encoder.encode(`in-${streamSeed}-${i}`));
    }
    let fp = 0;
    for (let i = 0; i < probeCount; i++) {
      if (bf.mightContain(encoder.encode(`out-${streamSeed}-${i}`))) fp++;
    }
    const empPct = Number(((fp / probeCount) * 100).toFixed(3));
    const targetPct = Number((fpRate * 100).toFixed(3));
    const exactB = BigInt(inserted) * BigInt(16);
    const ratio = Number(exactB) / Math.max(1, Number(bf.sizeInBytes()));
    const totalBits = Number(bf.bitCount());
    const density = buildBloomDensity(
      bf,
      totalBits,
      `Near 50% fill maximizes information entropy across ${totalBits.toLocaleString()} bits`,
    );
    const theoreticalFpPct =
      Math.pow(1 - Math.exp((-bf.hashCount() * inserted) / Math.max(1, totalBits)), bf.hashCount()) * 100;
    return {
      bloom: bf,
      filterSeries: [
        { metric: "Empirical FP", pct: empPct },
        { metric: "Target FP", pct: targetPct },
      ],
      filterSpecs: [
        { label: "Bit fill ratio", value: `${density.fillPct.toFixed(1)}%`, note: `optimal ≈ 50% · ${density.setBits.toLocaleString()} set` },
        { label: "Hash functions", value: `k = ${bf.hashCount()}`, note: "Kirsch–Mitzenmacher" },
        { label: "Theoretical FP", value: `${theoreticalFpPct.toFixed(3)}%`, note: `${fp} / ${probeCount} neg probes` },
        { label: "Space ratio", value: formatSpaceRatio(ratio), note: `vs ${formatBytes(exactB)} modeled` },
      ],
      filterChart: density.chart,
      measuredError: empPct,
      predictedError: targetPct,
      distinctCount: inserted,
      totalIngested: inserted,
      sketchBytes: bf.sizeInBytes(),
      exactBytes: exactB,
    };
  }

  if (sketchType === "cbf") {
    const cbf = new CountingBloomFilter(inserted, fpRate, hasher);
    for (let i = 0; i < inserted; i++) {
      cbf.add(encoder.encode(`in-${streamSeed}-${i}`));
    }
    let fp = 0;
    for (let i = 0; i < probeCount; i++) {
      if (cbf.mightContain(encoder.encode(`out-${streamSeed}-${i}`))) fp++;
    }
    const empPct = Number(((fp / probeCount) * 100).toFixed(3));
    const targetPct = Number((fpRate * 100).toFixed(3));
    const exactB = BigInt(inserted) * BigInt(16);
    const ratio = Number(exactB) / Math.max(1, Number(cbf.sizeInBytes()));
    const totalSlots = cbf.slotCount();
    const buckets = [0, 0, 0, 0, 0, 0];
    let maxCounter = 0;
    let nonZeroSlots = 0;
    for (let i = 0; i < totalSlots; i++) {
      const val = cbf.counterAt(i);
      if (val > 0) nonZeroSlots++;
      if (val > maxCounter) maxCounter = val;
      buckets[val >= 5 ? 5 : val]++;
    }
    const headroom = 255 - maxCounter;
    return {
      bloom: null,
      filterSeries: [
        { metric: "Empirical FP", pct: empPct },
        { metric: "Target FP", pct: targetPct },
      ],
      filterSpecs: [
        { label: "Active slots", value: `${((nonZeroSlots / Math.max(1, totalSlots)) * 100).toFixed(1)}%`, note: `${nonZeroSlots.toLocaleString()} / ${totalSlots.toLocaleString()} > 0` },
        { label: "Max counter", value: `${maxCounter} / 255`, note: `${headroom} before overflow` },
        { label: "Hash functions", value: `k = ${cbf.hashCount()}`, note: "8-bit delete-safe rollback" },
        { label: "Space ratio", value: formatSpaceRatio(ratio), note: `vs ${formatBytes(exactB)} modeled` },
      ],
      filterChart: {
        title: "Slot counter distribution",
        subtitle: `Counts per 8-bit slot across ${totalSlots.toLocaleString()} slots (overflow guard at 255)`,
        data: ["0", "1", "2", "3", "4", "5+"].map((lbl, idx) => ({
          label: `c = ${lbl}`,
          count: buckets[idx],
          note: `${((buckets[idx] / Math.max(1, totalSlots)) * 100).toFixed(1)}% of all slots`,
          highlight: idx > 0,
        })),
      },
      measuredError: empPct,
      predictedError: targetPct,
      distinctCount: inserted,
      totalIngested: inserted,
      sketchBytes: cbf.sizeInBytes(),
      exactBytes: exactB,
    };
  }

  const bucketSize = Number(cuckooBucketSize);
  const cp = CuckooParams.forFalsePositiveRate(fpRate, bucketSize);
  const cap = Math.max(inserted * 2, 64);
  const cf = new CuckooFilter(cap, cp, hasher, BigInt(streamSeed));
  let added = 0;
  for (let i = 0; i < inserted; i++) {
    try {
      cf.add(encoder.encode(`in-${streamSeed}-${i}`));
      added++;
    } catch {
      break;
    }
  }
  let fp = 0;
  for (let i = 0; i < probeCount; i++) {
    if (cf.mightContain(encoder.encode(`out-${streamSeed}-${i}`))) fp++;
  }
  const empPct = Number(((fp / probeCount) * 100).toFixed(3));
  const targetPct = Number((fpRate * 100).toFixed(3));
  const exactB = BigInt(added) * BigInt(16);
  const ratio = Number(exactB) / Math.max(1, Number(cf.sizeInBytes()));
  const totalSlots = cf.bucketCount() * bucketSize;
  const freeSlots = Math.max(0, totalSlots - added);
  const predictedAtLoadPct = cp.predictedFpRate(cf.loadFactor()) * 100;
  return {
    bloom: null,
    filterSeries: [
      { metric: "Empirical FP", pct: empPct },
      { metric: "Target FP", pct: targetPct },
    ],
    filterSpecs: [
      { label: "Fingerprint", value: `f = ${cp.fingerprintBits}-bit`, note: `${cf.bucketCount().toLocaleString()} × ${bucketSize} slots` },
      { label: "Load factor", value: `${(cf.loadFactor() * 100).toFixed(1)}%`, note: `${added.toLocaleString()} / ${totalSlots.toLocaleString()} slots` },
      { label: "Predicted FP", value: `${predictedAtLoadPct.toFixed(3)}%`, note: `${fp} / ${probeCount} neg probes` },
      { label: "Space ratio", value: formatSpaceRatio(ratio), note: `vs ${formatBytes(exactB)} modeled` },
    ],
    filterChart: {
      title: "Bucket slot occupancy",
      subtitle: `Used vs free slots across ${cf.bucketCount().toLocaleString()} buckets (${bucketSize} slots/bucket, delete-safe)`,
      data: [
        { label: "Occupied", count: added, note: `${(cf.loadFactor() * 100).toFixed(1)}% load factor`, highlight: true },
        { label: "Free", count: freeSlots, note: `${((freeSlots / Math.max(1, totalSlots)) * 100).toFixed(1)}% headroom` },
      ],
    },
    measuredError: empPct,
    predictedError: targetPct,
    distinctCount: added,
    totalIngested: added,
    sketchBytes: cf.sizeInBytes(),
    exactBytes: exactB,
  };
}

export function runTDigestSketch(opts: {
  compression: number;
  scale: ScaleChoice;
  streamCount: number;
  streamType: StreamSourceType;
  streamSeed: number;
}) {
  const { compression, scale, streamCount, streamType, streamSeed } = opts;
  const digest = new MergingDigest(compression, SCALE_FUNCTIONS[scale]);
  const oracle = new QuantileOracle();
  const rng = new SplittableRandom(streamSeed);

  for (let i = 0; i < streamCount; i++) {
    let v: number;
    if (streamType === "uniform") {
      v = rng.nextDouble() * 1000.0;
    } else if (streamType === "zipfian") {
      const u = Math.max(1e-9, rng.nextDouble());
      v = Math.pow(u, -0.5);
    } else {
      v = i;
    }
    digest.add(v);
    oracle.add(v);
  }

  const qs = [0.01, 0.05, 0.1, 0.25, 0.5, 0.75, 0.9, 0.95, 0.99, 0.999];
  let maxRankErr = 0;
  const tdSeries = qs.map((q) => {
    const est = digest.quantile(q);
    const lo = oracle.cdfLower(est);
    const hi = oracle.cdf(est);
    const dist = q < lo ? lo - q : q > hi ? q - hi : 0;
    if (dist > maxRankErr) maxRankErr = dist;
    return { q: `p${q * 100}`, rankErrPct: Number((dist * 100).toFixed(3)) };
  });
  const tdCentroids = digest.centroids().map((c) => ({
    mean: c.mean.toFixed(1),
    weight: Number(c.weight.toFixed(1)),
  }));

  return {
    digest,
    tdSeries,
    tdCentroids,
    tdCentroidCount: digest.centroidCount(),
    measuredError: Number((maxRankErr * 100).toFixed(3)),
    predictedError: 0,
    distinctCount: digest.centroidCount(),
    totalIngested: streamCount,
    sketchBytes: digest.sizeInBytes(),
    exactBytes: oracle.sizeInBytes(),
  };
}

function createKeyStream(streamType: StreamSourceType, streamSeed: number, streamCount: number) {
  if (streamType === "uniform") {
    return new UniformStream(streamSeed, 1_000_000).keys(streamCount);
  }
  if (streamType === "zipfian") {
    return new ZipfianStream(streamSeed, 1_000_000, 1.0).keys(streamCount);
  }
  return new SequentialStream(streamSeed).keys(streamCount);
}

export function runHllSketch(opts: {
  sketchType: "hll" | "hllpp";
  precision: number;
  backend: HllBackendChoice;
  stdErr: number;
  streamType: StreamSourceType;
  streamSeed: number;
  streamCount: number;
  hasher: Murmur3_128;
}) {
  const { sketchType, precision, backend, stdErr, streamType, streamSeed, streamCount, hasher } = opts;
  const effectiveBackend = sketchType === "hll" && backend === "SPARSE" ? "PACKED" : backend;
  const hll =
    sketchType === "hllpp"
      ? HllPlusPlus.of(precision, effectiveBackend, hasher)
      : HyperLogLog.of(precision, effectiveBackend, hasher);

  const seen = new Set<string>();
  const checkpoints = Math.max(1, Math.floor(streamCount / 16));
  const hllSeries: Array<{ step: string; relErrorPct: number; boundPct: number }> = [];
  const boundPct = Number((stdErr * 100).toFixed(2));
  let count = 0;

  for (const key of createKeyStream(streamType, streamSeed, streamCount)) {
    hll.add(key);
    seen.add(bytesToHex(key));
    count++;
    if (count % checkpoints === 0 || count === streamCount) {
      const est = hll.estimateCardinality();
      const relPct = seen.size > 0 ? Math.abs(est - seen.size) / seen.size : 0;
      hllSeries.push({
        step: count >= 1000 ? `${(count / 1000).toFixed(count % 1000 === 0 ? 0 : 1)}k` : String(count),
        relErrorPct: Number((relPct * 100).toFixed(2)),
        boundPct,
      });
    }
  }

  const finalEst = hll.estimateCardinality();
  const relErr = seen.size > 0 ? Math.abs(finalEst - seen.size) / seen.size : 0;
  const buckets = new Map<number, number>();
  const totalRegs = hll.registerCount();
  for (let i = 0; i < totalRegs; i++) {
    const r = hll.getRegister(i);
    if (r > 0) buckets.set(r, (buckets.get(r) ?? 0) + 1);
  }
  const hllHist = Array.from(buckets.entries())
    .sort((a, b) => a[0] - b[0])
    .map(([rho, cnt]) => ({
      rho: String(rho),
      count: cnt,
      sharePct: Number(((cnt / totalRegs) * 100).toFixed(2)),
    }));

  return {
    hll,
    hllEstimate: finalEst,
    hllSparse: hll instanceof HllPlusPlus && hll.isSparse(),
    hllSeries,
    hllHist,
    measuredError: Number((relErr * 100).toFixed(2)),
    predictedError: boundPct,
    distinctCount: seen.size,
    totalIngested: count,
    sketchBytes: hll.sizeInBytes(),
    exactBytes: BigInt(seen.size) * BigInt(8),
  };
}

export function runCmsSketch(opts: {
  dims: CmsDimensions;
  epsilon: number;
  topK: number;
  streamType: StreamSourceType;
  streamSeed: number;
  streamCount: number;
  hasher: Murmur3_128;
}) {
  const { dims, epsilon, topK, streamType, streamSeed, streamCount, hasher } = opts;
  const newSketch = new CountMinSketch(dims, hasher, topK, CmsBackend.LONG);
  const exact = new Map<string, number>();
  let count = 0;

  for (const key of createKeyStream(streamType, streamSeed, streamCount)) {
    newSketch.add(key);
    const hex = bytesToHex(key);
    exact.set(hex, (exact.get(hex) || 0) + 1);
    count++;
  }

  const bound = epsilon * streamCount;
  const bucketCount = 12;
  const keys = Array.from(exact.entries());
  const bucketSize = Math.max(1, Math.ceil(keys.length / bucketCount));
  const cmsSeries: Array<{ bucket: string; overCount: number; bound: number }> = [];
  let maxMeasured = 0;

  for (let i = 0; i < keys.length; i += bucketSize) {
    let bucketMax = 0;
    const slice = keys.slice(i, i + bucketSize);
    for (const [hex, act] of slice) {
      const est = Number(newSketch.estimateCount(hexToBytes(hex)));
      const over = est - act;
      if (over > maxMeasured) maxMeasured = over;
      if (over > bucketMax) bucketMax = over;
    }
    const idx = Math.floor(i / bucketSize) + 1;
    cmsSeries.push({ bucket: `B${idx}`, overCount: bucketMax, bound });
  }

  const heavyHitters: HeavyHitterRow[] = newSketch
    .heavyHitters()
    .sort((a, b) => (b[1] > a[1] ? 1 : b[1] < a[1] ? -1 : 0))
    .slice(0, 10)
    .map(([k, est], idx) => ({
      rank: idx + 1,
      keyHex: formatKeyShort(bytesToHex(k)),
      estimate: est.toString(),
    }));

  return {
    sketch: newSketch,
    cmsSeries,
    heavyHitters,
    measuredError: maxMeasured,
    predictedError: bound,
    distinctCount: exact.size,
    totalIngested: count,
    sketchBytes: newSketch.sizeInBytes(),
    exactBytes: BigInt(exact.size) * BigInt(16),
  };
}
